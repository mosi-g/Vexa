package dev.vexa.vpn.core.tor

import android.content.Context
import dev.vexa.vpn.core.AppLog as Log
import dev.vexa.vpn.core.store.CoreIds
import dev.vexa.vpn.core.store.CoreLauncher
import dev.vexa.vpn.core.store.CoreStore
import dev.vexa.vpn.domain.model.AppSettings
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class TorController(
    context: Context,
    private val settings: AppSettings,
    private val onBootstrapped: () -> Unit,
    private val onStopped: (String?) -> Unit,

    private val upstreamSocksPort: Int? = null,

    private val onProgress: (Int) -> Unit = {},

    // Internal socket token the authenticated proxy in front of
    // Tor's unix socket demands. Always required.
    private val localAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials,
    // Token for an authenticated upstream carrier, if any.
    private val upstreamAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials? = null,
) {
    /**
     * The authenticated proxy's loopback port (random per start).
     * Tor itself has no TCP listener: it serves a unix socket in
     * app-private storage behind [TorSocksProxy]. Valid after a
     * successful [start]; -1 before.
     */
    @Volatile
    var socksPort: Int = -1
        private set

    @Volatile
    private var proxy: TorSocksProxy? = null

    @Volatile
    private var unixSocketFile: File? = null
    // Application context only: retaining the service/activity
    // context would keep it alive as long as this controller is
    // referenced.
    private val context: Context = context.applicationContext

    private val active = AtomicBoolean(false)
    private var process: Process? = null
    private var reader: Thread? = null

    val isRunning: Boolean get() = active.get()

    fun start(): Boolean {
        if (active.get()) stop()
        // Tor and its pluggable transports are a downloaded store
        // core now; not installed fails closed, never direct.
        CoreStore.ensure(context)
        val binary = CoreStore.entryFile(CoreIds.TOR)
        if (binary == null) {
            val message = CoreLauncher.notInstalledMessage(context, CoreIds.TOR)
            Log.e(TAG, message)
            onStopped(message)
            return false
        }
        return try {
            val torDir = File(context.filesDir, "tor").apply { mkdirs() }
            extractAsset("geoip", torDir)
            extractAsset("geoip6", torDir)
            extractAsset("bridges_default.lst", torDir)

            val dataDir = File(context.filesDir, "tor_data").apply { mkdirs() }
            val coreDir = binary.parentFile!!
            // Transports exec through linker64 like every store core:
            // filesDir is noexec for direct execve.
            fun transport(name: String): String? =
                CoreStore.siblingFile(CoreIds.TOR, name)
                    ?.let { "${CoreLauncher.linker()} ${it.absolutePath}" }
            val transports = TorConfigBuilder.Transports(
                obfs = transport("libobfs4proxy.so"),
                snowflake = transport("libsnowflake.so"),
                conjure = transport("libconjure.so"),
            )
            if (settings.torBridgesMode != "none") {
                val needed = when (settings.torBridgeTransport) {
                    "snowflake" -> transports.snowflake
                    "conjure" -> transports.conjure
                    "vanilla" -> "vanilla"
                    else -> transports.obfs
                }
                check(needed != null) {
                    "tor transport ${settings.torBridgeTransport} is missing from " +
                        "the installed tor core; reinstall it from the Cores section"
                }
            }
            // Tor's only SOCKS listener: a unix socket in the
            // app-private tor directory. A stale socket file from
            // a killed run must go first or Tor cannot bind.
            val unixSocket = File(torDir, "s.sock")
            runCatching { unixSocket.delete() }
            unixSocketFile = unixSocket
            val torrc = File(torDir, "torrc").apply {
                writeText(
                    TorConfigBuilder.build(
                        settings, coreDir.absolutePath, torDir, dataDir,
                        upstreamSocksPort, transports = transports,
                        socksUnixPath = unixSocket.absolutePath,
                        upstreamSocksUser = upstreamAuth?.user,
                        upstreamSocksPass = upstreamAuth?.pass,
                    ),
                )
            }
            val bridge = TorSocksProxy(unixSocket.absolutePath, localAuth)
            val proxyPort = bridge.start()
            if (proxyPort <= 0) {
                onStopped("Tor authenticated proxy could not start")
                return false
            }
            proxy = bridge
            socksPort = proxyPort
            dev.vexa.vpn.domain.config.InternalSocketAuth
                .registerPort(proxyPort, localAuth)

            val cmd = CoreLauncher.command(
                binary,
                listOf(
                    "-f", torrc.absolutePath,
                    "--pidfile", File(dataDir, "tor.pid").absolutePath,
                ),
            ).toMutableList()

            val pb = ProcessBuilder(cmd)
            pb.environment()["LD_LIBRARY_PATH"] = coreDir.absolutePath
            pb.redirectErrorStream(true)
            val p = pb.start()
            process = p
            active.set(true)

            reader = Thread {
                var bootstrapped = false
                runCatching {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        Log.i(TAG, line)
                        BOOTSTRAP_PCT.find(line)?.groupValues?.get(1)?.toIntOrNull()
                            ?.let { pct -> runCatching { onProgress(pct) } }
                        if (!bootstrapped && line.contains("Bootstrapped 100%")) {
                            bootstrapped = true

                            Thread { runCatching { onBootstrapped() } }
                                .apply { isDaemon = true; start() }
                        }
                    }
                }

                if (active.compareAndSet(true, false)) {
                    val code = runCatching { p.waitFor() }.getOrDefault(-1)
                    Log.i(TAG, "tor exited ($code)")
                    onStopped(if (bootstrapped) null else "Tor exited before connecting")
                }
            }.apply { isDaemon = true; start() }
            true
        } catch (e: Exception) {
            active.set(false)
            // Never leave the authenticated proxy listening for a
            // Tor that never started.
            if (socksPort > 0) {
                dev.vexa.vpn.domain.config.InternalSocketAuth.unregisterPort(socksPort)
            }
            socksPort = -1
            proxy?.stop()
            proxy = null
            Log.e(TAG, "tor failed to start", e)
            onStopped(e.message ?: "Tor failed to start")
            false
        }
    }

    fun stop() {
        active.set(false)
        if (socksPort > 0) {
            dev.vexa.vpn.domain.config.InternalSocketAuth.unregisterPort(socksPort)
        }
        socksPort = -1
        proxy?.stop()
        proxy = null
        unixSocketFile?.let { runCatching { it.delete() } }
        unixSocketFile = null
        val running = process
        process = null
        reader = null
        if (running == null) return
        runCatching { running.destroy() }
        // Escalate like the other process controllers: a tor that
        // ignores SIGTERM must not linger as an orphan holding the
        // SOCKS port (and battery) after disconnect. On a daemon
        // thread so stop() never blocks its caller (it can run on
        // the main thread during a restart).
        Thread({
            runCatching {
                if (!running.waitFor(STOP_GRACE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    running.destroyForcibly()
                    running.waitFor(STOP_GRACE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
            }
        }, "tor-reaper").apply { isDaemon = true }.start()
    }

    private fun extractAsset(name: String, destDir: File) {
        val dest = File(destDir, name)
        if (dest.exists() && dest.length() > 0) return
        context.assets.open("tor/$name").use { input ->
            dest.outputStream().use { input.copyTo(it) }
        }
    }

    private companion object {
        const val TAG = "Tor"

        const val STOP_GRACE_MS = 2_000L

        val BOOTSTRAP_PCT = Regex("""Bootstrapped (\d{1,3})%""")

    }
}
