package dev.vexa.vpn.core

import android.content.Context
import dev.vexa.vpn.core.AppLog as Log
import dev.vexa.vpn.core.store.CoreIds
import dev.vexa.vpn.core.store.CoreLauncher
import dev.vexa.vpn.core.store.CoreStore
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * One official sing-box binary as a child process (store core
 * "sing-box", run through linker64). Used both as the main sing-box
 * engine (behind the app's TUN/hev bridge) and as a sidecar for
 * Xray configs that carry sing-box outbounds.
 *
 * The config file holds server credentials: owner-only, in
 * noBackupFilesDir, deleted on stop.
 */
class SingBoxProcess(
    private val context: Context,
    private val name: String,
    private val onLine: (String) -> Unit = { Log.i(TAG, it) },
    private val onUnexpectedExit: ((String?) -> Unit)? = null,
) {
    @Volatile private var process: Process? = null
    @Volatile private var configFile: File? = null
    @Volatile private var stopping = false

    @Volatile var lastError: String? = null
        private set

    @Volatile var socksPort: Int? = null
        private set

    @Volatile private var clashController: String? = null
    @Volatile private var clashSecret: String? = null

    val isRunning: Boolean
        get() = process?.let { p -> runCatching { p.exitValue(); false }.getOrDefault(true) } ?: false

    /**
     * Starts sing-box on [configJson]. [socksPort] is the loopback
     * SOCKS/mixed inbound the caller expects; start waits until it
     * accepts (or the process dies) so a config the official binary
     * rejects — e.g. an extended-only outbound type — fails here
     * with the core's own error line, not as a dead tunnel later.
     */
    @Synchronized
    fun start(configJson: String, socksPort: Int?, readyTimeoutMs: Long = 15_000): Boolean {
        stopLocked()
        stopping = false
        lastError = null
        this.socksPort = socksPort
        CoreStore.ensure(context)
        val binary = try {
            CoreStore.requireEntry(CoreIds.SING_BOX)
        } catch (e: Exception) {
            lastError = e.message
            Log.e(TAG, e.message.orEmpty())
            return false
        }
        parseClashApi(configJson)
        val dir = File(context.noBackupFilesDir, "sing-box").apply { mkdirs() }
        val file = File(dir, "$name-${System.nanoTime()}.json")
        return try {
            file.writeText(configJson, Charsets.UTF_8)
            file.setReadable(false, false); file.setReadable(true, true)
            file.setWritable(false, false); file.setWritable(true, true)
            configFile = file
            val workDir = File(context.filesDir, "sing-box").apply { mkdirs() }
            val builder = CoreLauncher.builderFor(
                binary,
                listOf("run", "-c", file.absolutePath, "-D", workDir.absolutePath),
                workDir = workDir,
                environment = mapOf("TMPDIR" to context.cacheDir.absolutePath),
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
                            onLine(trimmed.take(400))
                        }
                    }
                }
                val code = runCatching { started.waitFor() }.getOrDefault(-1)
                if (!stopping && process === started) {
                    val detail = synchronized(tail) { tail.lastOrNull() }
                    lastError = "sing-box exited ($code)" + (detail?.let { ": $it" } ?: "")
                    Log.e(TAG, lastError!!)
                    onUnexpectedExit?.invoke(lastError)
                }
            }, "sing-box-$name").apply { isDaemon = true }.start()

            if (socksPort != null && !awaitPort(socksPort, readyTimeoutMs)) {
                if (lastError == null) {
                    val detail = synchronized(tail) { tail.lastOrNull() }
                    lastError = "sing-box did not open its SOCKS port" +
                        (detail?.let { ": $it" } ?: "")
                }
                Log.e(TAG, lastError!!)
                stopLocked()
                return false
            }
            true
        } catch (e: Exception) {
            lastError = e.message?.takeIf { it.isNotBlank() } ?: e.toString()
            Log.e(TAG, "sing-box failed to start", e)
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
            runCatching { Thread.sleep(150) }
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
        configFile?.delete()
        configFile = null
    }

    private fun parseClashApi(configJson: String) {
        clashController = null
        clashSecret = null
        val root = runCatching { Json.parseToJsonElement(configJson) as? JsonObject }
            .getOrNull() ?: return
        val clash = (root["experimental"] as? JsonObject)?.get("clash_api") as? JsonObject
            ?: return
        clashController = (clash["external_controller"] as? JsonPrimitive)
            ?.contentOrNull?.takeIf { it.isNotBlank() }
        clashSecret = (clash["secret"] as? JsonPrimitive)?.contentOrNull
    }

    /**
     * Cumulative (down, up) totals + live connection records from the
     * clash API, or null when the config has no clash API. The
     * controller address comes from our own prepared config and is
     * loopback; anything else is refused.
     */
    fun clashSnapshot(): ClashSnapshot? {
        val controller = clashController ?: return null
        val host = controller.substringBeforeLast(':').trim('[', ']')
        if (host !in setOf("127.0.0.1", "localhost", "::1")) return null
        val body = runCatching {
            val connection = URL("http://$controller/connections")
                .openConnection() as HttpURLConnection
            connection.connectTimeout = 1_500
            connection.readTimeout = 2_500
            clashSecret?.takeIf { it.isNotBlank() }?.let {
                connection.setRequestProperty("Authorization", "Bearer $it")
            }
            try {
                if (connection.responseCode !in 200..299) return@runCatching null
                connection.inputStream.bufferedReader().use { it.readText() }
            } finally {
                connection.disconnect()
            }
        }.getOrNull() ?: return null
        val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }
            .getOrNull() ?: return null
        val down = (root["downloadTotal"] as? JsonPrimitive)?.longOrNull ?: 0
        val up = (root["uploadTotal"] as? JsonPrimitive)?.longOrNull ?: 0
        val records = (root["connections"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .map { connection ->
                val metadata = connection["metadata"] as? JsonObject
                fun meta(key: String) =
                    (metadata?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
                val chains = (connection["chains"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                ConnRecord(
                    time = System.currentTimeMillis(),
                    network = meta("network"),
                    host = meta("host").ifBlank { meta("destinationIP") },
                    port = meta("destinationPort").toIntOrNull() ?: 0,
                    inbound = meta("type"),
                    outbound = chains.lastOrNull().orEmpty(),
                    rule = (connection["rule"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    protocol = meta("network"),
                    app = meta("process"),
                )
            }
        return ClashSnapshot(down, up, records)
    }

    data class ClashSnapshot(
        val downloadTotal: Long,
        val uploadTotal: Long,
        val connections: List<ConnRecord>,
    )

    companion object {
        private const val TAG = "SingBoxProcess"
    }
}
