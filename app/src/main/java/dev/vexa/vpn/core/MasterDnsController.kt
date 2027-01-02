package dev.vexa.vpn.core

import android.content.Context
import dev.vexa.vpn.core.AppLog as Log
import dev.vexa.vpn.core.store.CoreIds
import dev.vexa.vpn.core.store.CoreLauncher
import dev.vexa.vpn.core.store.CoreStore
import dev.vexa.vpn.domain.config.MasterDnsProfile
import dev.vexa.vpn.platform.InAppLog
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

class MasterDnsController(
    private val settings: MasterDnsProfile,
    private val context: Context,
    private val filesDir: File,
    private val listenPort: Int,

    private val maxListenPort: Int = listenPort + 9,
    private val listenHost: String = "127.0.0.1",

    /** Called with the encryption method that actually became
     *  ready when auto-try found a different one than stored. */
    private val onEncryptionMethodProven: ((Int) -> Unit)? = null,
) {
    @Volatile private var started = false
    @Volatile private var process: Process? = null
    @Volatile private var boundPort: Int = 0
    @Volatile private var ready = false
    private var logTail: Thread? = null
    @Volatile private var tailing = false
    @Volatile private var lastProbeAt = 0L
    @Volatile private var lastProbeOk = true

    val isRunning: Boolean
        get() {
            if (!started) return false
            val goAlive = process?.let { p ->
                runCatching { p.exitValue(); false }.getOrDefault(true)
            } ?: false
            if (!goAlive) return false
            if (!ready) return true

            val now = System.currentTimeMillis()
            if (now - lastProbeAt < PROBE_CACHE_MS) return lastProbeOk
            lastProbeAt = now
            lastProbeOk = portAccepts(listenHost, boundPort, timeoutMs = 800)
            return lastProbeOk
        }

    val isReady: Boolean get() = ready

    sealed interface Failure {
        data class NoUsableResolver(val tried: Int) : Failure

        data class SessionRefused(val usable: Int, val reason: String) : Failure

        data class Stalled(val checked: Int, val total: Int, val usable: Int) : Failure

        data class Other(val reason: String) : Failure
    }

    @Volatile var failure: Failure? = null
        private set

    @Volatile var stopped = false
        private set

    @Volatile private var scanChecked = 0
    @Volatile private var scanTotal = 0
    @Volatile private var scanUsable = 0
    @Volatile private var noUsableResolver = false
    @Volatile private var sessionFailures = 0
    @Volatile private var sessionError: String? = null
    @Volatile private var lastErrorLine: String? = null
    @Volatile private var lastActivityAt = 0L

    fun start(): Int {
        failure = null
        if (!settings.isValid) {
            fail("domains and key are required")
            return -1
        }
        if (MasterDnsProfile.splitResolvers(settings.resolvers).isEmpty()) {
            fail("no resolvers in this config: open it and add resolvers (scan button) first")
            return -1
        }
        val effective = prescreen(resolveResolverHosts(settings))
        return launch(effective)
    }

    /**
     * Encryption-method auto-try, same failure mode as CottenDNS:
     * a wrong DATA_ENCRYPTION_METHOD makes every resolver fail the
     * MTU tests (NoUsableResolver). Try the stored/manual method
     * first, then 5, then the rest; first ready wins and is
     * persisted via [onEncryptionMethodProven]. User stop cancels
     * the whole sequence. Returns the SOCKS port or -1.
     */
    fun startWithAutoMethod(idleTimeoutMs: Long, maxTimeoutMs: Long): Int {
        val stored = settings.encryptionMethod.coerceIn(0, 5)
        if (!settings.isValid) {
            fail("domains and key are required")
            return -1
        }
        if (MasterDnsProfile.splitResolvers(settings.resolvers).isEmpty()) {
            fail("no resolvers in this config: open it and add resolvers (scan button) first")
            return -1
        }
        // Resolver selection once; only the method changes per attempt.
        val base = prescreen(resolveResolverHosts(settings))
        val order = (listOf(stored, 5) + (0..5)).distinct()
        for ((index, method) in order.withIndex()) {
            if (stopped) return -1
            Log.i(TAG, "masterdns encryption-method attempt ${index + 1}/${order.size}: method=$method")
            failure = null
            val effective = base.copy(encryptionMethod = method)
            val port = launch(effective)
            if (port < 0) return -1
            if (awaitReady(idleTimeoutMs, maxTimeoutMs)) {
                if (method != stored) {
                    Log.i(TAG, "masterdns encryption-method $method proven (stored was $stored); persisting")
                    runCatching { onEncryptionMethodProven?.invoke(method) }
                }
                return port
            }
            if (stopped) return -1
            if (failure !is Failure.NoUsableResolver) return -1
            Log.w(TAG, "masterdns encryption-method $method: no usable resolver; trying next")
            teardownCore()
        }
        return -1
    }

    /** Stop the core between auto-try attempts without marking the
     *  controller user-stopped. */
    private fun teardownCore() {
        stopLogTail()
        killProcess()
        started = false
        ready = false
        boundPort = 0
        resetProgress()
    }

    @Synchronized
    private fun launch(effective: MasterDnsProfile): Int {
        if (stopped) return -1
        val invalid = MasterDnsProfile.invalidResolvers(effective.resolvers)
        if (MasterDnsProfile.splitResolvers(effective.resolvers).isEmpty() ||
            invalid.size == MasterDnsProfile.splitResolvers(effective.resolvers).size
        ) {
            fail("no usable resolvers (must be IP addresses): ${invalid.joinToString()}")
            return -1
        }
        if (invalid.isNotEmpty()) Log.w(TAG, "ignoring non-IP resolvers: ${invalid.joinToString()}")

        val port = firstFreePort(listenPort)
        if (port < 0) {
            fail("no free local port near $listenPort")
            return -1
        }
        return try {
            val dir = File(filesDir, "masterdns").apply { mkdirs() }
            val configFile = File(dir, "client_config.toml")
            val resolversFile = File(dir, "client_resolvers.txt")
            val logFile = File(dir, "client.log")
            configFile.writeText(effective.copy(listenPort = port).toToml(listenHost))
            // AUTO_SAVE_RANKED_RESOLVERS rewrites this file with the
            // proven-fastest resolvers first. Do not throw that away:
            // keep the previous order for resolvers still in the
            // profile, append any new ones after.
            val wanted = MasterDnsProfile.splitResolvers(effective.resolvers)
            val previous = runCatching {
                if (resolversFile.exists()) {
                    resolversFile.readLines().map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                } else {
                    emptyList()
                }
            }.getOrDefault(emptyList())
            val ordered = (previous.filter { it in wanted } + wanted).distinct()
            resolversFile.writeText(ordered.joinToString("\n"))
            runCatching { logFile.delete() }

            killProcess()
            resetProgress()
            startLogTail(logFile)

            // Upstream MasterDnsVPN client process from the core
            // store; it discovers client_config.toml /
            // client_resolvers.txt / client.log in its working
            // directory (the same file names the in-process wrapper
            // was handed explicitly).
            CoreStore.ensure(context)
            val binary = CoreStore.entryFile(CoreIds.MASTERDNS)
                ?: throw IllegalStateException(
                    CoreLauncher.notInstalledMessage(context, CoreIds.MASTERDNS),
                )
            val builder = CoreLauncher.builderFor(
                binary, emptyList(), workDir = dir,
                environment = mapOf("TMPDIR" to dir.absolutePath),
            )
            process = builder.start()
            Thread({
                runCatching {
                    process?.inputStream?.bufferedReader()?.forEachLine { line ->
                        if (line.isNotBlank()) mirror(line, android.os.Process.myPid())
                    }
                }
            }, "masterdns-stdout").apply { isDaemon = true }.start()
            started = true
            boundPort = port
            Log.i(TAG, "MasterDNS bootstrapped; SOCKS $port will open after MTU tests + session setup")
            port
        } catch (e: Throwable) {
            failure = Failure.Other(e.message ?: e.toString())
            Log.e(TAG, "MasterDNS start failed", e)
            killProcess()
            stopLogTail()
            started = false
            -1
        }
    }

    fun awaitReady(idleTimeoutMs: Long, maxTimeoutMs: Long): Boolean {
        val begin = System.currentTimeMillis()
        lastActivityAt = begin
        while (true) {
            if (stopped || !started) return false
            if (portAccepts(listenHost, boundPort, timeoutMs = 200)) {
                ready = true
                lastProbeAt = System.currentTimeMillis()
                lastProbeOk = true
                Log.i(TAG, "MasterDNS SOCKS ready on $boundPort")
                return true
            }
            if (process?.let { p -> runCatching { p.exitValue(); false }.getOrDefault(true) } != true) {
                failure = failure ?: Failure.Other(lastErrorLine ?: "client stopped during bootstrap")
                return false
            }

            if (noUsableResolver) {
                failure = Failure.NoUsableResolver(maxOf(scanTotal, scanChecked))
                return false
            }
            if (sessionFailures >= SESSION_FAILURES_TO_GIVE_UP) {
                failure = Failure.SessionRefused(scanUsable, sessionError.orEmpty())
                return false
            }
            val now = System.currentTimeMillis()
            if (now - lastActivityAt > idleTimeoutMs || now - begin > maxTimeoutMs) {
                failure = if (sessionFailures > 0) {
                    Failure.SessionRefused(scanUsable, sessionError.orEmpty())
                } else {
                    Failure.Stalled(scanChecked, scanTotal, scanUsable)
                }
                return false
            }
            try { Thread.sleep(100) } catch (_: InterruptedException) { return false }
        }
    }

    // Not @Synchronized: must interrupt a launching/awaiting core
    // immediately on user disconnect.
    fun stop() {
        stopped = true
        stopLogTail()

        killProcess()
        started = false
        ready = false
        lastProbeAt = 0L
        lastProbeOk = true

        if (boundPort > 0) {
            runCatching { Socket().use { it.connect(InetSocketAddress(listenHost, boundPort), 500) } }
            boundPort = 0
        }
    }

    private fun killProcess() {
        val running = process
        process = null
        if (running != null) {
            runCatching { running.destroy() }
            runCatching {
                if (!running.waitFor(1_500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    running.destroyForcibly()
                    running.waitFor(1_000, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
            }
        }
    }

    private fun prescreen(p: MasterDnsProfile): MasterDnsProfile {
        val all = MasterDnsProfile.splitResolvers(p.resolvers)

        if (all.any { '/' in it }) return p
        val domain = p.domains.split(',', '\n').map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        // Repeat connects skip prescreen entirely: the previous
        // ranking for this exact resolver list + domain is reused
        // for a few hours (network paths do not reshuffle hourly),
        // and the core's own background recheck still validates.
        prescreenCacheRead(all, domain)?.let { cached ->
            mirrorNote("reusing cached ranking of ${cached.size} resolvers (prescreen skipped)")
            return p.copy(resolvers = cached.joinToString(","))
        }
        mirrorNote("checking ${all.size} resolvers before the MTU scan…")
        // Every resolver in the list is tested (no 24/32 cap);
        // parallelism only bounds how many run at once. All that
        // answer go to the core's MTU scan, fastest first.
        val fastest = DnsProbe.fastest(
            all, count = all.size, tunnelDomain = domain,
            timeoutMs = p.resolverPingTimeoutMs.coerceIn(100, 10_000),
            concurrency = p.resolverParallelism.coerceIn(8, 1000),
        )
        if (fastest.isEmpty()) {
            mirrorNote("no resolver answered the quick check; the client will test all ${all.size}")
            return p
        }
        mirrorNote("${fastest.size} of ${all.size} resolvers answered; all of them go to the MTU scan")
        prescreenCacheWrite(all, domain, fastest)
        return p.copy(resolvers = fastest.joinToString(","))
    }

    private fun prescreenCacheFile() = File(filesDir, "masterdns/prescreen-cache.txt")

    private fun prescreenKey(all: List<String>, domain: String): String =
        (domain.lowercase() + "|all|" + settings.resolverParallelism + "|" +
            settings.resolverPingTimeoutMs + "|" +
            all.sorted().joinToString(",")).hashCode().toString()

    private fun prescreenCacheRead(all: List<String>, domain: String): List<String>? {
        val f = prescreenCacheFile()
        if (!f.exists()) return null
        val lines = runCatching { f.readLines() }.getOrNull() ?: return null
        if (lines.size < 3) return null
        if (lines[0] != prescreenKey(all, domain)) return null
        val at = lines[1].toLongOrNull() ?: return null
        if (System.currentTimeMillis() - at > PRESCREEN_CACHE_TTL_MS) return null
        val cached = lines.drop(2).map { it.trim() }.filter { it in all }
        return cached.takeIf { it.isNotEmpty() }
    }

    private fun prescreenCacheWrite(all: List<String>, domain: String, fastest: List<String>) {
        runCatching {
            val f = prescreenCacheFile()
            f.parentFile?.mkdirs()
            f.writeText(
                prescreenKey(all, domain) + "\n" +
                    System.currentTimeMillis() + "\n" +
                    fastest.joinToString("\n") + "\n",
            )
        }
    }

    private fun mirrorNote(message: String) {
        InAppLog.write('I', LOG_TAG, message, null, android.os.Process.myPid())
    }

    private fun resolveResolverHosts(p: MasterDnsProfile): MasterDnsProfile {
        if (p.resolvers.isBlank()) return p
        val out = MasterDnsProfile.splitResolvers(p.resolvers).map { entry ->
            if (MasterDnsProfile.isNumericResolver(entry)) return@map entry
            val ipv6 = entry.startsWith("[")
            val sep = if (ipv6) entry.indexOf("]:") else entry.lastIndexOf(':')
            val host = if (sep >= 0) (if (ipv6) entry.substring(1, sep) else entry.substring(0, sep))
            else entry.trim('[', ']')
            val portSuffix = if (sep >= 0) entry.substring(if (ipv6) sep + 1 else sep) else ""
            runCatching { InetAddress.getByName(host).hostAddress }.getOrNull()
                ?.let { "$it$portSuffix" } ?: entry
        }
        return p.copy(resolvers = out.joinToString(","))
    }

    private fun startLogTail(logFile: File) {
        stopLogTail()
        tailing = true
        val pid = android.os.Process.myPid()
        logTail = Thread {
            var pos = 0L
            while (tailing) {
                try {
                    if (logFile.exists() && logFile.length() < pos) pos = 0L
                    if (logFile.exists() && logFile.length() > pos) {
                        logFile.inputStream().use { ins ->
                            ins.skip(pos)
                            ins.bufferedReader().forEachLine { line ->
                                if (line.isNotBlank()) mirror(line, pid)
                            }
                        }
                        pos = logFile.length()
                    }
                    // Fast while bootstrapping (scan/session state
                    // is tracked from these lines); once ready the
                    // tail only feeds the log sheet, so poll slower
                    // instead of waking ~1.4x/s for the whole session.
                    Thread.sleep(if (ready) LOG_TAIL_READY_MS else LOG_TAIL_BOOT_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (_: Exception) {
                    try {
                        Thread.sleep(if (ready) LOG_TAIL_READY_MS else LOG_TAIL_BOOT_MS)
                    } catch (_: InterruptedException) { return@Thread }
                }
            }
        }.apply { isDaemon = true; start() }
    }

    private fun mirror(line: String, pid: Int) {
        val m = FILE_LINE.find(line)
        val level = when (m?.groupValues?.get(1)) {
            "DEBUG" -> 'D'
            "WARN" -> 'W'
            "ERROR" -> 'E'
            else -> 'I'
        }
        val message = m?.groupValues?.get(2) ?: line
        InAppLog.write(level, LOG_TAG, message, null, pid)
        track(level, message)
    }

    private fun track(level: Char, message: String) {
        lastActivityAt = System.currentTimeMillis()
        SCAN_PROGRESS.find(message)?.let { p ->
            scanChecked = p.groupValues[2].toInt()
            scanTotal = p.groupValues[3].toInt()
            scanUsable = p.groupValues[4].toInt()
        }
        when {
            message.contains("no valid connections", ignoreCase = true) -> noUsableResolver = true
            message.contains("Session Initialized Successfully") -> {
                sessionFailures = 0
                sessionError = null
            }
            else -> SESSION_FAILED.find(message)?.let {
                sessionFailures++
                sessionError = it.groupValues[1].trim().take(160)
            }
        }
        if (level == 'E') lastErrorLine = message.take(200)
    }

    private fun resetProgress() {
        scanChecked = 0
        scanTotal = 0
        scanUsable = 0
        noUsableResolver = false
        sessionFailures = 0
        sessionError = null
        lastErrorLine = null
        lastActivityAt = System.currentTimeMillis()
    }

    private fun fail(reason: String) {
        failure = Failure.Other(reason)
        Log.e(TAG, reason)
    }

    private fun stopLogTail() {
        tailing = false
        logTail?.interrupt()
        logTail = null
    }

    private fun firstFreePort(from: Int): Int {
        // from <= 0: kernel-assigned ephemeral port.
        if (from <= 0) return ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            .use { it.localPort }
        for (p in from..maxListenPort) {
            try {
                ServerSocket().use { it.bind(InetSocketAddress(listenHost, p)); return p }
            } catch (_: Exception) {  }
        }
        return -1
    }

    private fun portAccepts(host: String, port: Int, timeoutMs: Int): Boolean {
        if (port <= 0) return false
        return try {
            Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
            true
        } catch (_: Exception) {
            false
        }
    }

    private companion object {
        const val TAG = "MasterDnsController"

        const val LOG_TAG = "MasterDns"

        val FILE_LINE = Regex("""^\d{4}/\d{2}/\d{2} \d{2}:\d{2}:\d{2} \[(DEBUG|INFO|WARN|ERROR)] ?(.*)$""")

        val SCAN_PROGRESS = Regex("""(Accepted|Rejected) \((\d+)/(\d+)\).*?valid=(\d+)""")

        val SESSION_FAILED = Regex("""Session initialization failed:\s*(.*)$""")

        const val SESSION_FAILURES_TO_GIVE_UP = 3

        const val PRESCREEN_CACHE_TTL_MS = 6 * 60 * 60 * 1000L

        const val PROBE_CACHE_MS = 5_000L

        const val LOG_TAIL_BOOT_MS = 150L

        const val LOG_TAIL_READY_MS = 3_000L
    }
}
