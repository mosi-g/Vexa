package dev.vexa.vpn.core

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

object AndroidVpn {
    fun start(
        context: Context,
        configJson: String,
        remark: String,
        socksPort: Int,
        kind: String = VpnManager.KIND_XRAY,
        engine: String = dev.vexa.vpn.domain.config.VpnProfile.ENGINE_XRAY,
        proxyOnly: Boolean = false,
        chain: Boolean = false,
    ) {
        VpnManager.onStarting(remark)

        // A plaintext handoff file from an older build must not
        // linger once this build runs.
        runCatching { java.io.File(context.filesDir, "pending-config.json").delete() }

        val viaFile = configJson.length > INLINE_CONFIG_LIMIT
        val handoff = if (viaFile) {
            // Sealed (ks2:, AAD-bound) in noBackupFilesDir. On seal
            // failure the start is refused explicitly — the config
            // is never written plaintext and never silently rerouted
            // through the intent extra instead.
            try {
                pendingFile(context).also {
                    dev.vexa.vpn.platform.SealedFile.sealToFile(it, configJson, PENDING_CONTEXT)
                }
            } catch (e: dev.vexa.vpn.crypto.SealException) {
                AppLog.e(TAG, "could not seal pending config; refusing to start", e)
                VpnManager.onError(context.getString(dev.vexa.vpn.R.string.seal_failed_body))
                return
            }
        } else {
            null
        }
        val intent = Intent(context, VexaVpnService::class.java).apply {
            putExtra(VpnManager.EXTRA_COMMAND, VpnManager.CMD_START)
            if (handoff != null) putExtra(VpnManager.EXTRA_CONFIG_PATH, handoff.absolutePath)
            else putExtra(VpnManager.EXTRA_CONFIG, configJson)
            putExtra(VpnManager.EXTRA_REMARK, remark)
            putExtra(VpnManager.EXTRA_SOCKS_PORT, socksPort)
            putExtra(VpnManager.EXTRA_KIND, kind)
            putExtra(VpnManager.EXTRA_ENGINE, engine)
            putExtra(VpnManager.EXTRA_PROXY_ONLY, proxyOnly)
            putExtra(VpnManager.EXTRA_CHAIN, chain)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    /**
     * Switches the live session to the active profile. The service blocks
     * traffic while it plans, so nothing leaves direct in between. It
     * announces Starting only after the fresh blocking TUN exists, so a
     * switch that cannot start leaves the live session untouched.
     */
    fun switchActive(context: Context) {
        ContextCompat.startForegroundService(
            context,
            Intent(context, VexaVpnService::class.java)
                .putExtra(VpnManager.EXTRA_COMMAND, VpnManager.CMD_SWITCH_ACTIVE),
        )
    }

    private const val INLINE_CONFIG_LIMIT = 48 * 1024
    private const val TAG = "AndroidVpn"

    /** AAD slot for the sealed pending-config handoff file. */
    const val PENDING_CONTEXT = "pending-config"

    fun pendingFile(context: Context): java.io.File =
        java.io.File(context.noBackupFilesDir, "pending-config.ks2")

    fun stop(context: Context) {
        if (!VpnManager.onStopping()) return
        val intent = Intent(context, VexaVpnService::class.java).apply {
            putExtra(VpnManager.EXTRA_COMMAND, VpnManager.CMD_STOP)
        }
        context.startService(intent)
    }
}
