package dev.vexa.vpn.core

import android.content.Context
import android.net.VpnService
import dev.vexa.vpn.core.AppLog as Log
import dev.vexa.vpn.core.store.CoreIds
import dev.vexa.vpn.core.store.CoreLauncher
import dev.vexa.vpn.core.store.CoreStore
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Psiphon as a child process: the upstream psiphon-tunnel-core
 * ConsoleClient binary from the core store, run through linker64
 * with the same config JSON the in-process tunnel used. Notices on
 * stdout (ListeningSocksProxyPort / Tunnels / Exiting) drive the
 * callbacks; a traffic-proof watcher is the fallback if the notice
 * format ever changes. The child shares the app UID, which the VPN
 * builder excludes from the TUN, so its sockets dial direct like
 * every other process core — no protect() fd dance.
 *
 * Not installed = explicit "core not installed: psiphon" failure,
 * never a direct fallback.
 */
class PsiphonController(
    private val service: VpnService,
    private val configJson: String,
    private val onSocksPort: (Int) -> Unit,
    private val onEstablished: () -> Unit,
    private val onStopped: (String?) -> Unit,
) {
    private val active = AtomicBoolean(false)
    private val established = AtomicBoolean(false)
    @Volatile private var process: Process? = null
    @Volatile private var configFile: File? = null
    @Volatile private var socksPort: Int = 0

    val isRunning: Boolean get() = active.get()

    @Synchronized
    fun start(): Boolean {
        if (active.get()) stop()
        val context: Context = service.applicationContext
        CoreStore.ensure(context)
        val binary = try {
            CoreStore.requireEntry(CoreIds.PSIPHON)
        } catch (e: Exception) {
            Log.e(TAG, e.message.orEmpty())
            onStopped(e.message)
            return false
        }
        socksPort = dev.vexa.vpn.domain.config.PsiphonConfigBuilder
            .socksPortOf(configJson) ?: 0
        if (socksPort > 0) onSocksPort(socksPort)
        val dataDir = File(context.filesDir, "psiphon").apply { mkdirs() }
        val file = File(dataDir, "psiphon-${System.nanoTime()}.json")
        return try {
            file.writeText(configJson, Charsets.UTF_8)
            file.setReadable(false, false); file.setReadable(true, true)
            file.setWritable(false, false); file.setWritable(true, true)
            configFile = file
            val builder = CoreLauncher.builderFor(
                binary,
                listOf(
                    "-config", file.absolutePath,
                    "-dataRootDirectory", dataDir.absolutePath,
                ),
                workDir = dataDir,
                environment = mapOf("TMPDIR" to context.cacheDir.absolutePath),
            )
            val started = builder.start()
            process = started
            active.set(true)
            established.set(false)
            Thread({ readNotices(started) }, "psiphon-notices")
                .apply { isDaemon = true }.start()
            Thread({ watchEstablished() }, "psiphon-watch")
                .apply { isDaemon = true }.start()
            true
        } catch (e: Exception) {
            active.set(false)
            process = null
            file.delete()
            Log.e(TAG, "start failed", e)
            onStopped(e.message ?: "psiphon failed to start")
            false
        }
    }

    @Synchronized
    fun stop() {
        val running = process ?: return
        active.set(false)
        process = null
        runCatching { running.destroy() }
        runCatching {
            if (!running.waitFor(1_500, TimeUnit.MILLISECONDS)) {
                running.destroyForcibly()
                running.waitFor(1_000, TimeUnit.MILLISECONDS)
            }
        }
        configFile?.delete()
        configFile = null
    }

    private fun readNotices(started: Process) {
        runCatching {
            started.inputStream.bufferedReader().forEachLine { line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty()) return@forEachLine
                val notice = runCatching {
                    Json.parseToJsonElement(trimmed) as? JsonObject
                }.getOrNull()
                if (notice == null) {
                    Log.i(TAG, trimmed.take(300))
                    return@forEachLine
                }
                val type = (notice["noticeType"] as? JsonPrimitive)?.contentOrNull
                val data = notice["data"] as? JsonObject
                when (type) {
                    "ListeningSocksProxyPort" -> {
                        val port = (data?.get("port") as? JsonPrimitive)?.intOrNull
                        if (port != null && port > 0) {
                            socksPort = port
                            Log.i(TAG, "socks proxy on $port")
                            onSocksPort(port)
                        }
                    }
                    "ListeningHttpProxyPort" -> Unit
                    "Tunnels" -> {
                        val count = (data?.get("count") as? JsonPrimitive)?.intOrNull ?: 0
                        if (count > 0) markEstablished()
                    }
                    "ConnectedServerRegion" -> {
                        val region = (data?.get("region") as? JsonPrimitive)?.contentOrNull
                        Log.i(TAG, "region $region")
                    }
                    "SocksProxyPortInUse" -> fail("socks port already in use")
                    "UpstreamProxyError" -> fail(
                        "upstream proxy error: " +
                            ((data?.get("message") as? JsonPrimitive)?.contentOrNull ?: ""),
                    )
                    "Exiting" -> {
                        if (active.compareAndSet(true, false)) onStopped(null)
                    }
                    else -> Log.i(TAG, trimmed.take(300))
                }
            }
        }
        val code = runCatching { started.waitFor() }.getOrDefault(-1)
        if (active.compareAndSet(true, false)) {
            Log.i(TAG, "psiphon exited ($code)")
            onStopped(if (established.get()) null else "psiphon exited before connecting ($code)")
        }
    }

    /** Fallback establishment proof: real traffic through the SOCKS
     * port, in case notices are unavailable or change shape. */
    private fun watchEstablished() {
        while (active.get() && !established.get()) {
            val port = socksPort
            if (port > 0 && TunnelReadiness.verify(port, timeoutMs = 6_000)) {
                markEstablished()
                return
            }
            runCatching { Thread.sleep(2_000) }
        }
    }

    private fun markEstablished() {
        if (established.compareAndSet(false, true)) {
            Log.i(TAG, "tunnel established")
            onEstablished()
        }
    }

    private fun fail(message: String) {
        if (active.compareAndSet(true, false)) {
            Log.e(TAG, message)
            onStopped(message)
        }
    }

    private companion object {
        const val TAG = "Psiphon"
    }
}
