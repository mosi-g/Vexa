package dev.vexa.vpn.core

import android.content.Context
import dev.vexa.vpn.core.AppLog as Log
import dev.vexa.vpn.core.store.CoreIds
import dev.vexa.vpn.core.store.CoreLauncher
import dev.vexa.vpn.core.store.CoreStore
import dev.vexa.vpn.domain.config.DnsTunnelProfile
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * DNS-tunnel engines as downloaded store process cores:
 * - dnstt: the upstream dnstt-client binary (bamsoftware.com),
 *   -udp/-dot/-doh resolver, one resolver, SOCKS5 on the listen port;
 * - cottendns: the CottenDNS client with the uniform argument
 *   contract --domain --resolvers --listen --pubkey --workdir.
 * A core that is not installed fails closed with
 * "core not installed: <id>"; there is no bundled fallback and the
 * tunnel never dials direct instead.
 *
 * Upstream dnstt-client has no resolver fan-out, no TCP-DNS
 * transport, no authoritative mode, no exit SOCKS auth and no
 * upstream-proxy chaining (the old in-process engine had all of
 * these); profiles asking for them fail closed with the reason
 * instead of silently changing the path.
 */
class DnsTunnelController(
    private val settings: DnsTunnelProfile,
    private val listenPort: Int,

    private val maxListenPort: Int = listenPort + 9,
    private val listenHost: String = "127.0.0.1",

    private val upstreamSocks: String? = null,
    private val upstreamSocksUser: String = "",
    private val upstreamSocksPass: String = "",

    /** App context for the core store; null = engines unavailable. */
    private val context: Context? = null,

    /** Scratch dir for process cores (generated configs); null = cache-less default. */
    private val workDir: File? = null,

    /** CottenDNS: called with the encryption method that actually
     *  opened SOCKS when auto-try found a different one than stored,
     *  so the caller can persist it on the profile. */
    private val onEncryptionMethodProven: ((Int) -> Unit)? = null,
) {
    @Volatile private var process: Process? = null
    @Volatile private var boundPort: Int = 0

    val isRunning: Boolean
        get() = process?.let { p -> runCatching { p.exitValue(); false }.getOrDefault(true) } == true

    @Volatile var lastError: String? = null

    /** Set by stop() from any thread; start() polls it so a user
     *  disconnect cancels a core still scanning/retrying at once
     *  instead of waiting out the ready timeout. */
    @Volatile private var cancelled = false

    /** CottenDNS MTU-failure rounds seen in core output (UDP, then
     *  TCP). Two rounds with no valid resolver means this encryption
     *  method does not match the server; abort the attempt instead
     *  of waiting out the core's retry loop / ready timeout. */
    @Volatile private var mtuFailureRounds = 0

    @Synchronized
    fun start(): Int {
        cancelled = false
        lastError = null
        val processCore = PROCESS_CORES[normalizeEngine(settings.engine)]
        if (!settings.isSupported) {
            lastError = "this tunnel engine is not supported"
            Log.e(TAG, lastError!!)
            return -1
        }
        if (settings.domain.isBlank() || settings.publicKey.isBlank()) {
            lastError = "domain and public key are required"
            Log.e(TAG, lastError!!)
            return -1
        }
        val port = firstFreePort(listenPort)
        if (port < 0) {
            lastError = "no free local port near $listenPort"
            Log.e(TAG, lastError!!)
            return -1
        }
        val listenAddr = "$listenHost:$port"

        // Resolvers are per-config: each profile carries its own list
        // (filled by hand or by the scanner's add-first-100). No pool,
        // no silent fallback: an empty list is an explicit failure.
        // The one exception is a tunnel dialing over a DoH transport,
        // which needs no resolver IPs at all.
        val configured = settings.resolvers.split(',', '\n')
            .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.distinct()
        if (configured.isEmpty() && settings.dnsTransport != DnsTunnelProfile.TRANSPORT_DOH) {
            lastError = "no resolvers in this config: open it and add resolvers (scan button) first"
            Log.e(TAG, lastError!!)
            return -1
        }
        val effective = if (configured.isNotEmpty() &&
            settings.dnsTransport != DnsTunnelProfile.TRANSPORT_DOH
        ) {
            // CottenDNS fans out over resolvers itself, so hand it a
            // wider verified slice; dnstt-client takes one resolver,
            // the fastest-ranked. The probe only ranks NOERROR
            // answers, so forged fast replies from filtering
            // resolvers cannot win the slice.
            val isCotten = normalizeEngine(settings.engine) == ENGINE_COTTENDNS
            // Merge the cached ranking with the current list every
            // connect (proven first, then everything else in the
            // list, including newly added resolvers) and probe the
            // whole merged set; the cache never replaces the list.
            val cacheFile = workDir?.let {
                File(it, normalizeEngine(settings.engine) + "/prescreen-cache.txt")
            }
            val cacheKey = ResolverRankCache.key(
                settings.domain, settings.resolverParallelism,
                settings.resolverPingTimeoutMs,
            )
            val cached = cacheFile?.let { ResolverRankCache.read(it, cacheKey) }.orEmpty()
            val merged = ResolverRankCache.merge(cached, configured)
            val proven = merged.count { it in cached }
            // CottenDNS: every resolver in the merged set is tested
            // and every one that answers goes to the core (no 24/32
            // cap); parallelism only bounds concurrency. dnstt
            // still probes all but keeps a short ranked list,
            // since its core takes a single resolver.
            val want = if (isCotten) merged.size else RESOLVERS_FOR_DNSTT
            // CottenDNS: rank only, never filter (see
            // DnsProbe.rankedAll) — non-answerers may be the real
            // tunnel resolvers. dnstt takes one resolver, so it
            // keeps the verified-fastest slice.
            val picked: List<String>
            if (isCotten) {
                val (ranked, answered) = DnsProbe.rankedAll(
                    merged,
                    tunnelDomain = settings.domain,
                    timeoutMs = settings.resolverPingTimeoutMs.coerceIn(100, 10_000),
                    concurrency = settings.resolverParallelism.coerceIn(8, 1000),
                )
                if (cacheFile != null && answered > 0) {
                    ResolverRankCache.write(cacheFile, cacheKey, ranked.take(answered))
                }
                picked = ranked
            } else {
                val fastest = DnsProbe.fastest(
                    merged,
                    count = want,
                    tunnelDomain = settings.domain,
                    timeoutMs = settings.resolverPingTimeoutMs.coerceIn(100, 10_000),
                    concurrency = settings.resolverParallelism.coerceIn(8, 1000),
                )
                if (cacheFile != null && fastest.isNotEmpty()) {
                    ResolverRankCache.write(cacheFile, cacheKey, fastest)
                }
                picked = fastest.ifEmpty { merged.take(want) }
            }
            Log.i(
                TAG,
                "config resolvers picked ${picked.size}/${merged.size} " +
                    "($proven cached, ${merged.size - proven} new from the list): " +
                    picked.joinToString(),
            )
            settings.copy(resolvers = picked.joinToString(","))
        } else settings.copy(resolvers = "")

        val dnsAddr = resolveResolverHosts(effective).dnsAddress()
        if (processCore == null) {
            lastError = "this tunnel engine is not supported"
            Log.e(TAG, lastError!!)
            return -1
        }
        return startProcessCore(processCore, listenAddr, port, dnsAddr)
    }

    /**
     * Upstream dnstt-client argv, or null with [lastError] set when
     * the profile asks for something it cannot do (fail closed).
     */
    private fun dnsttCommand(binary: File, listenAddr: String, dnsAddr: String): List<String>? {
        if (upstreamSocks != null) {
            lastError = "dnstt cannot run behind an upstream SOCKS (cross-chain inner); " +
                "the upstream dnstt-client has no upstream-proxy option"
            return null
        }
        if (settings.authoritative) {
            lastError = "dnstt authoritative mode is not supported by the upstream " +
                "dnstt-client; refusing to query a resolver instead"
            return null
        }
        if (settings.socksUser.isNotEmpty()) {
            lastError = "dnstt exit SOCKS auth is not supported by the upstream " +
                "dnstt-client; refusing to connect unauthenticated"
            return null
        }
        val resolver = dnsAddr.split(',').firstOrNull()?.trim().orEmpty()
        val transportArgs = when (settings.dnsTransport) {
            DnsTunnelProfile.TRANSPORT_DOH -> listOf(
                "-doh", settings.dohUrl.trim().ifBlank { "https://dns.google/dns-query" },
            )
            DnsTunnelProfile.TRANSPORT_DOT -> listOf(
                "-dot", resolver.removePrefix("tls://"),
            )
            DnsTunnelProfile.TRANSPORT_TCP -> {
                lastError = "dnstt over TCP DNS is not supported by the upstream " +
                    "dnstt-client (use UDP, DoT or DoH)"
                return null
            }
            else -> listOf("-udp", resolver)
        }
        if (dnsAddr.contains(',')) {
            Log.w(
                TAG,
                "dnstt-client takes one resolver; using $resolver " +
                    "(fan-out over ${dnsAddr.count { it == ',' } + 1} resolvers is unavailable)",
            )
        }
        return CoreLauncher.command(
            binary,
            transportArgs + listOf(
                "-pubkey", settings.publicKey.trim(),
                settings.domain.trim(),
                listenAddr,
            ),
        )
    }

    /**
     * Launches a native process core and waits for its SOCKS port.
     * CottenDNS opens the port only after its resolver scan + MTU tests,
     * hence the long budget; the other cores listen at once (their
     * tunnel handshake is lazy, so an open port is not proof of traffic).
     */
    private fun startProcessCore(coreFile: String, listenAddr: String, port: Int, dnsAddr: String): Int {
        val engine = normalizeEngine(settings.engine)
        if (engine != ENGINE_COTTENDNS) {
            return startProcessCoreAttempt(coreFile, listenAddr, port, dnsAddr, settings.encryptionMethod)
        }
        // CottenDNS encryption-method auto-try: the stored/manual
        // method first, then 5 (panel default), then the rest. A
        // method whose MTU tests find no valid resolver is aborted
        // early; the first that opens SOCKS wins and is persisted.
        val stored = settings.encryptionMethod.coerceIn(0, 5)
        // Panel default 5 first: a stored 1 is usually the old import
        // default, not a real choice, and trying it first wasted the
        // whole connect on a method the server drops.
        val order = (listOf(5, stored) + (0..5)).distinct()
        for ((index, method) in order.withIndex()) {
            if (cancelled) {
                lastError = "$engine start cancelled"
                Log.i(TAG, lastError!!)
                return -1
            }
            Log.i(TAG, "cottendns encryption-method attempt ${index + 1}/${order.size}: method=$method")
            val result = startProcessCoreAttempt(coreFile, listenAddr, port, dnsAddr, method)
            if (result >= 0) {
                if (method != stored) {
                    Log.i(TAG, "cottendns encryption-method $method proven (stored was $stored); persisting")
                    runCatching { onEncryptionMethodProven?.invoke(method) }
                }
                return result
            }
            if (cancelled) return -1
            // Only MTU/no-valid-resolver failure is a method mismatch
            // signal; other failures (core missing, launch error)
            // would repeat identically for every method.
            if (!lastAttemptMtuFailed) return -1
            Log.w(TAG, "cottendns encryption-method $method failed MTU tests; trying next")
        }
        lastError = "cottendns: no encryption method (tried ${order.joinToString()}) passed MTU tests; " +
            "check this config's resolvers and re-import the profile link"
        Log.e(TAG, lastError!!)
        return -1
    }

    @Volatile private var lastAttemptMtuFailed = false

    private fun startProcessCoreAttempt(
        coreFile: String,
        listenAddr: String,
        port: Int,
        dnsAddr: String,
        encryptionMethod: Int,
    ): Int {
        val engine = normalizeEngine(settings.engine)
        lastAttemptMtuFailed = false
        mtuFailureRounds = 0
        if (upstreamSocks != null) {
            // Process cores cannot chain through a SOCKS5; starting them
            // direct would bypass the cross-chain carrier, so refuse.
            lastError = "$engine cannot run behind an upstream SOCKS (cross-chain inner); " +
                "starting it direct would bypass the carrier"
            Log.e(TAG, lastError!!)
            return -1
        }
        val appContext = context?.applicationContext
        if (appContext == null) {
            lastError = "$engine core unavailable: no context"
            Log.e(TAG, lastError!!)
            return -1
        }
        CoreStore.ensure(appContext)
        val bin = CoreStore.entryFile(coreFile)
        if (bin == null) {
            lastError = CoreLauncher.notInstalledMessage(appContext, coreFile)
            Log.e(TAG, lastError!!)
            return -1
        }
        val dir = (workDir?.let { File(it, engine) } ?: File(System.getProperty("java.io.tmpdir"), "dnscore-$engine"))
            .apply { mkdirs() }
        if (engine == ENGINE_DNSTT) {
            val dnsttCmd = dnsttCommand(bin, listenAddr, dnsAddr)
            if (dnsttCmd == null) {
                Log.e(TAG, lastError!!)
                return -1
            }
            return launchProcess(dnsttCmd, dir, listenAddr, port, engine, encryptionMethod)
        }
        val cmd = CoreLauncher.command(
            bin,
            listOf(
                "--domain", settings.domain.trim(),
                "--resolvers", dnsAddr,
                "--listen", listenAddr,
                "--pubkey", settings.publicKey.trim(),
                "--workdir", dir.absolutePath,
            ),
        ).toMutableList()
        if (engine == ENGINE_COTTENDNS) {
            // Must match the server's DATA_ENCRYPTION_METHOD, carried
            // in the whitedns.profile encryption_method field.
            cmd += listOf(
                "--encryption-method",
                encryptionMethod.coerceIn(0, 5).toString(),
                "--resolver-parallelism",
                settings.resolverParallelism.coerceIn(8, 1000).toString(),
                "--resolver-ping-timeout-ms",
                settings.resolverPingTimeoutMs.coerceIn(100, 10_000).toString(),
            )
        }
        Log.i(TAG, "starting $engine core on $listenAddr (resolvers=$dnsAddr, domain=${settings.domain}" +
            (if (engine == ENGINE_COTTENDNS) ", encryption-method=$encryptionMethod" else "") + ")")
        return launchProcess(cmd, dir, listenAddr, port, engine, encryptionMethod)
    }

    /** Launches a DNS core process and waits for its SOCKS port. */
    private fun launchProcess(
        cmd: List<String>,
        dir: File,
        listenAddr: String,
        port: Int,
        engine: String,
        encryptionMethod: Int,
    ): Int {
        val tail = ArrayDeque<String>()
        val started = try {
            val pb = ProcessBuilder(cmd).directory(dir).redirectErrorStream(true)
            pb.environment()["TMPDIR"] = dir.absolutePath
            pb.environment()["HOME"] = dir.absolutePath
            // The loader must find any sibling .so in the store item.
            pb.environment()["LD_LIBRARY_PATH"] =
                File(cmd[1]).parentFile?.absolutePath.orEmpty()
            pb.start()
        } catch (e: Throwable) {
            lastError = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            Log.e(TAG, "$engine core failed to launch", e)
            return -1
        }
        process = started
        Thread({
            runCatching {
                started.inputStream.bufferedReader().forEachLine { line ->
                    if (line.isNotBlank()) {
                        synchronized(tail) {
                            tail.addLast(line.take(300))
                            while (tail.size > 8) tail.removeFirst()
                        }
                        if (line.contains("no valid connections", ignoreCase = true)) {
                            mtuFailureRounds++
                        }
                        Log.i(TAG, line.take(300))
                    }
                }
            }
        }, "$engine-reader").apply { isDaemon = true }.start()

        val deadline = System.currentTimeMillis() + CORE_READY_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (cancelled) {
                lastError = "$engine start cancelled"
                Log.i(TAG, lastError!!)
                killProcess()
                return -1
            }
            if (engine == ENGINE_COTTENDNS && mtuFailureRounds >= 2) {
                // UDP and TCP MTU rounds both found no valid
                // resolver: this encryption method does not match
                // the server. Abort now instead of the core's
                // endless retry / the 90s ready timeout.
                lastAttemptMtuFailed = true
                lastError = "$engine encryption-method $encryptionMethod: MTU tests found no valid resolver"
                Log.w(TAG, lastError!!)
                killProcess()
                return -1
            }
            if (!isRunning) {
                val detail = synchronized(tail) { tail.lastOrNull() }
                lastError = "$engine core exited during startup" + (detail?.let { ": $it" } ?: "")
                Log.e(TAG, lastError!!)
                killProcess()
                return -1
            }
            val ok = runCatching {
                Socket().use { it.connect(InetSocketAddress(listenHost, port), 200) }
                true
            }.getOrDefault(false)
            if (ok) {
                boundPort = port
                Log.i(TAG, "$engine core SOCKS listening on $listenAddr")
                return port
            }
            Thread.sleep(100)
        }
        lastError = "$engine core did not open its SOCKS port in ${CORE_READY_TIMEOUT_MS / 1000}s" +
            if (engine == ENGINE_COTTENDNS) {
                " (MTU tests found no valid resolver: check this config's resolvers" +
                    " and that encryption-method $encryptionMethod matches the server;" +
                    " re-import the profile link if it was created before the method was stored)"
            } else ""
        if (engine == ENGINE_COTTENDNS) lastAttemptMtuFailed = mtuFailureRounds > 0
        Log.e(TAG, lastError!!)
        killProcess()
        return -1
    }

    /** Kill the process core without marking the start cancelled
     *  (auto-try moves on to the next method). */
    private fun killProcess() {
        val p = process
        process = null
        boundPort = 0
        if (p != null) {
            runCatching { p.destroy() }
            runCatching {
                if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly()
            }
        }
    }

    // NOT @Synchronized: start() holds the monitor for up to the
    // ready timeout (CottenDNS scan+MTU), and stop() must interrupt
    // it immediately, not queue behind it for ~90s.
    fun stop() {
        cancelled = true
        val p = process
        process = null
        boundPort = 0

        if (p != null) {
            runCatching { p.destroy() }
            runCatching {
                if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly()
            }
        }
    }

    private fun resolveResolverHosts(p: DnsTunnelProfile): DnsTunnelProfile {
        if (p.dnsTransport == DnsTunnelProfile.TRANSPORT_DOH || p.resolvers.isBlank()) return p
        val resolved = p.resolvers.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.map { hp ->
            val ipv6 = hp.startsWith("[")
            val sep = if (ipv6) hp.indexOf("]:") else hp.lastIndexOf(':')
            val host = if (sep >= 0) (if (ipv6) hp.substring(1, sep) else hp.substring(0, sep)) else hp.trim('[', ']')
            val portSuffix = if (sep >= 0) hp.substring(if (ipv6) sep + 1 else sep) else ""
            if (isNumericHost(host)) hp
            else runCatching { java.net.InetAddress.getByName(host).hostAddress }.getOrNull()?.let { "$it$portSuffix" } ?: hp
        }
        return p.copy(resolvers = resolved.joinToString(","))
    }

    private fun isNumericHost(h: String): Boolean =
        h.isNotEmpty() && (h.all { it.isDigit() || it == '.' } || h.contains(':'))

    private fun firstFreePort(preferred: Int): Int {
        // preferred <= 0: kernel-assigned ephemeral port, so the
        // backend listener is not at a predictable address.
        if (preferred <= 0) return ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
            .use { it.localPort }
        if (!isPortInUse(preferred)) return preferred
        for (p in (preferred + 1)..maxListenPort) if (!isPortInUse(p)) return p
        return -1
    }

    private fun isPortInUse(port: Int): Boolean = try {
        ServerSocket().use { it.reuseAddress = true; it.bind(InetSocketAddress("127.0.0.1", port)); false }
    } catch (e: Exception) {
        true
    }

    companion object {
        private const val TAG = "DnsTunnel"

        // Engine ids for the process cores. The profile/UI layer owns
        // the user-facing list; these strings are the wire contract.
        const val ENGINE_COTTENDNS = "cottendns"
        const val ENGINE_DNSTT = "dnstt"

        /** Engine id -> core-store id. */
        val PROCESS_CORES: Map<String, String> = mapOf(
            ENGINE_COTTENDNS to CoreIds.COTTENDNS,
            ENGINE_DNSTT to CoreIds.DNSTT,
        )

        private const val RESOLVERS_FOR_DNSTT = 8
        private const val CORE_READY_TIMEOUT_MS = 90_000L

        /** Canonical engine id, accepting the aliases other apps use
         *  in share links (cotten/cottondns). */
        fun normalizeEngine(engine: String): String = when (engine.trim().lowercase()) {
            ENGINE_COTTENDNS, "cotten", "cotton", "cottondns" -> ENGINE_COTTENDNS
            else -> engine.trim().lowercase()
        }

    }
}
