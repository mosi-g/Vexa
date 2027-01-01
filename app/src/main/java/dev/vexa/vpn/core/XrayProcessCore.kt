package dev.vexa.vpn.core

import android.content.Context
import dev.vexa.vpn.core.AppLog as Log
import dev.vexa.vpn.core.store.CoreIds
import dev.vexa.vpn.core.store.CoreLauncher
import dev.vexa.vpn.core.store.CoreStore
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * The official XTLS/Xray-core binary as a child process (store core
 * "xray", run through linker64), replacing the old in-process fork.
 * The app config is translated by [XrayConfigTransform]: autoselect
 * groups become balancers, sing-box outbounds become sing-box
 * sidecar processes. Local SOCKS inbound stays the front every
 * caller already expects.
 *
 * Traffic counters come from the StatsService API (`xray api
 * statsquery -reset`); connection records are tailed from the access
 * log file the transform points the core at.
 */
class XrayProcessCore(
    private val context: Context,
    private val name: String,
    private val onUnexpectedExit: () -> Unit = {},
) {
    @Volatile private var process: Process? = null
    @Volatile private var sidecars: List<SingBoxProcess> = emptyList()
    @Volatile private var configFile: File? = null
    @Volatile private var accessLog: File? = null
    @Volatile private var stopping = false

    @Volatile var lastError: String? = null
        private set

    @Volatile var socksPort: Int? = null
        private set

    @Volatile private var apiPort: Int? = null

    // Token securing this process's internal inbounds (probe,
    // sidecar detour). A probe core's inbound is measured with
    // it; the main front keeps its own pair.
    @Volatile
    private var internalAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials? = null

    @Volatile
    private var probeMode: Boolean = false

    val isRunning: Boolean
        get() = process?.let { p -> runCatching { p.exitValue(); false }.getOrDefault(true) } ?: false

    @Synchronized
    fun start(
        configJson: String,
        readyTimeoutMs: Long = 15_000,
        probeMode: Boolean = false,
        // Deliberate open user-facing front (proxy-only password
        // off); every other loopback inbound is token-secured.
        openInboundPort: Int? = null,
    ): Boolean {
        stopLocked()
        stopping = false
        lastError = null
        CoreStore.ensure(context)
        val binary = try {
            CoreStore.requireEntry(CoreIds.XRAY)
        } catch (e: Exception) {
            lastError = e.message
            Log.e(TAG, e.message.orEmpty())
            return false
        }
        val taken = HashSet<Int>()
        val allocate = {
            LocalPortPicker.pickRandom(taken).also { taken += it }
        }
        val dir = File(context.noBackupFilesDir, "xray").apply { mkdirs() }
        val access = File(dir, "$name-access.log")
        runCatching { access.delete() }
        accessOffset = 0
        accessSeq = 0
        val transformed = try {
            XrayConfigTransform.transform(
                configJson,
                allocatePort = allocate,
                accessLogPath = if (probeMode) null else access.absolutePath,
                withStatsApi = !probeMode,
                ensureSocksInbound = probeMode,
                // Probes run by the dozen in a ping sweep; cap
                // Xray + sidecar logging at warning there even
                // when debug is on for the main connection.
                logLevelOverride = if (probeMode) "warning" else null,
                internalAuth = dev.vexa.vpn.domain.config.InternalSocketAuth.fresh(),
                openInboundPort = openInboundPort,
            )
        } catch (e: Exception) {
            lastError = e.message?.takeIf { it.isNotBlank() } ?: e.toString()
            Log.e(TAG, "xray config cannot run on the official core: $lastError")
            return false
        }
        socksPort = transformed.socksPort
        apiPort = transformed.apiPort
        internalAuth = transformed.internalAuth
        this.probeMode = probeMode
        accessLog = access

        // Sidecars first: Xray's socks outbounds point at them, and a
        // sidecar the official sing-box rejects must fail the start
        // here, not blackhole traffic after the TUN is bridged.
        val startedSidecars = mutableListOf<SingBoxProcess>()
        for (sidecar in transformed.sidecars) {
            val proc = SingBoxProcess(context, "$name-${sidecar.tag}")
            if (!proc.start(sidecar.configJson, sidecar.socksPort)) {
                lastError = "sing-box sidecar for outbound ${sidecar.tag} failed: " +
                    (proc.lastError ?: "unknown error")
                Log.e(TAG, lastError!!)
                startedSidecars.forEach { it.stop() }
                return false
            }
            startedSidecars += proc
        }
        sidecars = startedSidecars

        val file = File(dir, "$name-${System.nanoTime()}.json")
        return try {
            file.writeText(transformed.configJson, Charsets.UTF_8)
            file.setReadable(false, false); file.setReadable(true, true)
            file.setWritable(false, false); file.setWritable(true, true)
            configFile = file
            val assets = File(context.filesDir, "assets").apply { mkdirs() }
            val builder = CoreLauncher.builderFor(
                binary,
                listOf("run", "-config", file.absolutePath),
                workDir = dir,
                environment = mapOf(
                    "XRAY_LOCATION_ASSET" to assets.absolutePath,
                    "TMPDIR" to context.cacheDir.absolutePath,
                ),
            )
            val started = builder.start()
            process = started
            val tail = ArrayDeque<String>()
            Thread({
                runCatching {
                    started.inputStream.bufferedReader().forEachLine { line ->
                        val trimmed = line.trim()
                        if (trimmed.isNotEmpty()) {
                            synchronized(tail) {
                                tail.addLast(trimmed.take(400))
                                while (tail.size > 8) tail.removeFirst()
                            }
                            Log.i(TAG, trimmed.take(400))
                        }
                    }
                }
                val code = runCatching { started.waitFor() }.getOrDefault(-1)
                if (!stopping && process === started) {
                    val detail = synchronized(tail) { tail.lastOrNull() }
                    lastError = "xray exited ($code)" + (detail?.let { ": $it" } ?: "")
                    Log.e(TAG, lastError!!)
                    onUnexpectedExit()
                }
            }, "xray-$name").apply { isDaemon = true }.start()

            val port = socksPort
            if (port != null && !awaitPort(port, readyTimeoutMs)) {
                if (lastError == null) {
                    val detail = synchronized(tail) { tail.lastOrNull() }
                    lastError = "xray did not open its SOCKS port" +
                        (detail?.let { ": $it" } ?: "")
                }
                Log.e(TAG, lastError!!)
                stopLocked()
                return false
            }
            true
        } catch (e: Exception) {
            lastError = e.message?.takeIf { it.isNotBlank() } ?: e.toString()
            Log.e(TAG, "xray failed to start", e)
            stopLocked()
            false
        }
    }

    private fun awaitPort(port: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!isRunning) return false
            val ok = runCatching {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300) }
                true
            }.getOrDefault(false)
            if (ok) return true
            runCatching { Thread.sleep(120) }
        }
        return false
    }

    @Synchronized
    fun stop() = stopLocked()

    private fun stopLocked() {
        stopping = true
        val running = process
        process = null
        if (running != null) {
            runCatching { running.destroy() }
            runCatching {
                if (!running.waitFor(1_500, TimeUnit.MILLISECONDS)) {
                    running.destroyForcibly()
                    running.waitFor(1_000, TimeUnit.MILLISECONDS)
                }
            }
        }
        sidecars.forEach { it.stop() }
        sidecars = emptyList()
        configFile?.delete()
        configFile = null
        socksPort = null
        apiPort = null
        internalAuth = null
        probeMode = false
    }

    /**
     * (down, up) bytes since the previous call, from StatsService
     * with -reset. Shells out to the same binary's `api` subcommand;
     * any failure reads as zero rather than breaking the stats loop.
     */
    fun readTrafficDelta(): Pair<Long, Long> {
        val port = apiPort ?: return 0L to 0L
        if (!isRunning) return 0L to 0L
        val binary = CoreStore.entryFile(CoreIds.XRAY) ?: return 0L to 0L
        val output = runCatching {
            val builder = CoreLauncher.builderFor(
                binary,
                listOf(
                    "api", "statsquery",
                    "--server=127.0.0.1:$port",
                    "-pattern", "outbound>>>",
                    "-reset",
                ),
            )
            val proc = builder.start()
            val text = proc.inputStream.bufferedReader().use { it.readText() }
            if (!proc.waitFor(3, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                return@runCatching null
            }
            text
        }.getOrNull() ?: return 0L to 0L
        return trafficDeltaOfStatsQuery(output)
    }

    /**
     * Real delay through this core's SOCKS front, or -1.
     * [attempts] GETs share this process: the first pays the cold
     * costs (WireGuard handshake over the carrier, cold DNS inside
     * the tunnel), later ones measure the warm path, and the
     * faster successful GET is reported — Xray's own two-GET
     * method. A single cold GET against a fixed socket timeout
     * read working over-Aether servers as Timeout (on-phone,
     * v28: connection verified, every real-delay ping timed out).
     * [timeoutMs] bounds each attempt; callers must budget
     * attempts × timeoutMs plus process start.
     */
    fun measureDelay(url: String, timeoutMs: Int = 8_000, attempts: Int = 1): Long {
        val port = socksPort ?: return -1L
        if (!isRunning) return -1L
        val credentials = if (probeMode) internalAuth
            else dev.vexa.vpn.domain.config.InternalSocketAuth.forPort(port)
                ?: dev.vexa.vpn.domain.config.LocalProxyAuth.current
        var best = -1L
        repeat(attempts.coerceIn(1, 3)) {
            val ms = SocksProbe.httpDelay(
                url, port, credentials?.user, credentials?.pass,
                timeoutMs = timeoutMs.coerceAtLeast(1_000),
            )
            if (ms > 0 && (best < 0 || ms < best)) best = ms
        }
        return best
    }

    // ---- access-log connection feed ----------------------------------

    @Volatile private var accessOffset = 0L
    @Volatile private var accessSeq = 0L

    /**
     * New access-log records after [after] as the JSON array
     * ConnectionFeed parses (ConnRecord serial names), or null when
     * there is nothing new. Access lines look like:
     * `2026/12/29 12:00:00 127.0.0.1:51000 accepted tcp:host:443 [socks-in -> proxy]`
     */
    @Synchronized
    fun accessRecords(after: Long): String? {
        val file = accessLog ?: return null
        if (!file.isFile) return null
        val length = file.length()
        if (length < accessOffset) accessOffset = 0
        if (length == accessOffset) return null
        val text = runCatching {
            file.inputStream().use { input ->
                input.skip(accessOffset)
                input.readBytes().toString(Charsets.UTF_8)
            }
        }.getOrNull() ?: return null
        // Only consume whole lines; a partial last line is re-read.
        val lastNewline = text.lastIndexOf('\n')
        if (lastNewline < 0) return null
        val complete = text.substring(0, lastNewline)
        accessOffset += complete.toByteArray(Charsets.UTF_8).size + 1
        val records = complete.lineSequence().mapNotNull { line ->
            val match = ACCESS_LINE.find(line) ?: return@mapNotNull null
            val network = match.groupValues[1]
            val destination = match.groupValues[2]
            val inbound = match.groupValues[3].trim()
            val outbound = match.groupValues[4].trim()
            val host: String
            val port: Int
            if (destination.startsWith("[")) {
                host = destination.substringBefore(']').trim('[', ']')
                port = destination.substringAfter("]:", "").toIntOrNull() ?: 0
            } else {
                host = destination.substringBeforeLast(':', destination)
                port = destination.substringAfterLast(':', "").toIntOrNull() ?: 0
            }
            accessSeq += 1
            buildJsonObject {
                put("s", accessSeq)
                put("t", System.currentTimeMillis())
                put("n", network)
                put("h", host)
                put("p", port)
                put("i", inbound)
                put("o", outbound)
                put("r", "")
                put("x", network)
                put("a", "")
            }
        }.filter { record ->
            ((record["s"] as? JsonPrimitive)?.longOrNull ?: 0) > after
        }.toList()
        if (records.isEmpty()) return null
        return buildJsonArray { records.forEach { add(it) } }.toString()
    }

    companion object {
        private const val TAG = "XrayProcess"

        private val ACCESS_LINE = Regex(
            """accepted (tcp|udp):(\S+) \[([^\]]*?)(?: -> ([^\]]*))?\]""",
        )

        /**
         * Parses `xray api statsquery` JSON:
         * {"stat":[{"name":"outbound>>>proxy>>>traffic>>>uplink","value":"123"}]}
         * into the (down, up) delta TrafficTags picks from.
         */
        fun trafficDeltaOfStatsQuery(output: String): Pair<Long, Long> {
            val root = runCatching { Json.parseToJsonElement(output) as? JsonObject }
                .getOrNull() ?: return 0L to 0L
            val stats = (root["stat"] as? JsonArray).orEmpty()
                .mapNotNull { it as? JsonObject }
            val byTag = HashMap<String, LongArray>()
            for (stat in stats) {
                val name = (stat["name"] as? JsonPrimitive)?.contentOrNull ?: continue
                val value = (stat["value"] as? JsonPrimitive)?.contentOrNull
                    ?.toLongOrNull() ?: continue
                val parts = name.split(">>>")
                if (parts.size != 4 || parts[0] != "outbound" || parts[2] != "traffic") continue
                val slot = byTag.getOrPut(parts[1]) { LongArray(2) }
                when (parts[3]) {
                    "downlink" -> slot[0] += value
                    "uplink" -> slot[1] += value
                }
            }
            return TrafficTags.pick(byTag)
        }
    }
}
