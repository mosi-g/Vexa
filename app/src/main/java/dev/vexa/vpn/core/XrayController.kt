package dev.vexa.vpn.core

import android.content.Context
import android.os.Build
import dev.vexa.vpn.core.AppLog as Log
import dev.vexa.vpn.core.store.CoreIds
import dev.vexa.vpn.core.store.CoreLauncher
import dev.vexa.vpn.core.store.CoreStore
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * The main Xray core: the official XTLS/Xray-core binary from the
 * core store, run as a child process (see [XrayProcessCore]). When
 * the core is not installed, start fails closed with
 * "core not installed: xray" — there is no bundled fallback.
 */
object XrayController {
    private const val TAG = "XrayController"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var core: XrayProcessCore? = null

    var onCoreShutdown: (() -> Unit)? = null

    @Volatile
    var lastError: String? = null
        private set

    /**
     * Cores are ARM-only (arm64-v8a / armeabi-v7a). On x86_64 devices (emulators,
     * Chromebooks) an ARM PIE cannot run; refuse instead of
     * crashing. This says nothing about installation — see
     * [isInstalled].
     */
    val coreSupported: Boolean
        get() = Build.SUPPORTED_ABIS.firstOrNull()?.startsWith("arm") == true

    fun isInstalled(context: Context): Boolean {
        rememberContext(context)
        return CoreLauncher.isInstalled(context, CoreIds.XRAY)
    }

    fun runtimeReport(limit: Int = 12): String {
        val context = appContext ?: return "unavailable: no context"
        if (!coreSupported) return "unavailable: x86_64 translation"
        val binary = CoreLauncher.entryOrNull(context, CoreIds.XRAY)
            ?: return CoreLauncher.notInstalledMessage(context, CoreIds.XRAY)
        return runCatching {
            val proc = CoreLauncher.builderFor(binary, listOf("version")).start()
            val text = proc.inputStream.bufferedReader().use { it.readText() }
            if (!proc.waitFor(3, TimeUnit.SECONDS)) proc.destroyForcibly()
            text.lineSequence().take(limit).joinToString("\n")
                .ifBlank { "xray (no version output)" }
        }.getOrElse { "unavailable: ${it.message}" }
    }

    /** The fork reported crypto acceleration; the official binary
     * has no such query. Empty keeps callers' display unchanged. */
    fun cryptoAcceleration(): String = ""

    @Synchronized
    fun init(context: Context) {
        rememberContext(context)
        CoreStore.ensure(context)
    }

    fun warmUp(context: Context) {
        // Nothing to warm up: the core is a process started on
        // connect. Just bind the store (runs crash quarantine).
        init(context)
    }

    fun rememberContext(context: Context) {
        appContext = context.applicationContext
    }

    /** True when a start/probe could run: context known, ABI ok,
     * core installed. */
    fun ensureInitialized(): Boolean {
        val context = appContext ?: return false
        if (!coreSupported) return false
        CoreStore.ensure(context)
        return CoreStore.isInstalled(CoreIds.XRAY)
    }

    val isInitialized: Boolean get() = appContext != null

    private fun core(): XrayProcessCore? {
        val context = appContext ?: return null
        return core ?: XrayProcessCore(context, "main") {
            onCoreShutdown?.invoke()
        }.also { core = it }
    }

    val isRunning: Boolean
        get() = core?.isRunning ?: false

    // Synchronised with stop(): one core, one owner.
    @Synchronized
    fun start(configJson: String, openInboundPort: Int? = null): Boolean {
        val context = appContext
        if (context == null) {
            lastError = "xray core has no context yet"
            return false
        }
        if (!coreSupported) {
            lastError = "Xray core is ARM-only and cannot run under x86_64 translation"
            Log.e(TAG, lastError!!)
            return false
        }
        CoreStore.ensure(context)
        val proc = core() ?: return false
        val ok = proc.start(configJson, openInboundPort = openInboundPort)
        lastError = if (ok) null else proc.lastError
        return ok
    }

    @Synchronized
    fun stop() {
        core?.stop()
    }

    fun readTrafficDelta(): Pair<Long, Long> =
        core?.readTrafficDelta() ?: (0L to 0L)

    fun measureDelay(url: String): Long =
        core?.measureDelay(url) ?: -1L

    fun measureDelayDetailed(url: String): CoreProbe.DelayOutcome {
        val proc = core
        if (proc == null || !proc.isRunning) {
            return CoreProbe.DelayOutcome(-1L, lastError)
        }
        val ms = proc.measureDelay(url)
        return if (ms > 0) {
            CoreProbe.DelayOutcome(ms, null)
        } else {
            CoreProbe.DelayOutcome(-1L, "delay probe through the xray SOCKS front failed")
        }
    }

    /**
     * Real-delay probe of a standalone outbound config: a temporary
     * Xray process with a loopback SOCKS inbound, [attempts] GETs
     * through it (first warms tunnel/DNS, faster one reported),
     * then teardown. [timeoutMs] bounds each GET. Bounded
     * concurrency — each probe is a process now, not an in-process
     * call. -1 on any failure, including "core not installed"
     * (never probe direct).
     */
    fun measureOutboundDelay(
        configJson: String,
        url: String,
        timeoutMs: Int = 8_000,
        attempts: Int = 2,
    ): Long {
        val context = appContext ?: return -1L
        if (!coreSupported) return -1L
        CoreStore.ensure(context)
        if (!CoreStore.isInstalled(CoreIds.XRAY)) return -1L
        if (!probePermits.tryAcquire(5, TimeUnit.SECONDS)) return -1L
        val probe = XrayProcessCore(context, "probe")
        try {
            if (!probe.start(configJson, readyTimeoutMs = 10_000, probeMode = true)) {
                Log.w(TAG, "probe core failed: ${probe.lastError}")
                return -1L
            }
            return probe.measureDelay(url, timeoutMs, attempts)
        } finally {
            probe.stop()
            probePermits.release()
        }
    }

    /** Connection-feed records from the access log (see
     * [XrayProcessCore.accessRecords]). */
    fun accessRecords(after: Long): String? = core?.accessRecords(after)

    /** The process core re-dials on its own after a network change;
     * there is no in-process state to move. Kept for callers. */
    fun networkChanged(): Long = 0L

    private val probePermits = Semaphore(6)
}
