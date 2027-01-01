package dev.vexa.vpn.core

import android.content.Context
import dev.vexa.vpn.core.store.CoreStore

/**
 * The routing front: a second Xray process (official binary from
 * the core store) that bridges engine SOCKS ports into the TUN with
 * the app's routing rules. Fails closed with "core not installed:
 * xray" when the store has no Xray core.
 */
object FrontCore {

    @Volatile
    private var core: XrayProcessCore? = null

    @Volatile
    var onLost: (() -> Unit)? = null

    @Volatile
    var lastError: String? = null
        private set

    val isRunning: Boolean
        get() = core?.isRunning ?: false

    @Synchronized
    fun start(
        context: Context,
        configJson: String,
        openInboundPort: Int? = null,
    ): Boolean {
        if (!XrayController.coreSupported) {
            lastError = "Xray core is ARM-only and cannot run under x86_64 translation"
            return false
        }
        CoreStore.ensure(context)
        val proc = core ?: XrayProcessCore(context.applicationContext, "front") {
            onLost?.invoke()
        }.also { core = it }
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

    fun accessRecords(after: Long): String? = core?.accessRecords(after)
}
