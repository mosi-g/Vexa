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

        val viaFile = configJson.length > INLINE_CONFIG_LIMIT
        val handoff = if (viaFile) {
            runCatching {
                java.io.File(context.filesDir, "pending-config.json").apply { writeText(configJson) }
            }.getOrNull()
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

    fun stop(context: Context) {
        if (!VpnManager.onStopping()) return
        val intent = Intent(context, VexaVpnService::class.java).apply {
            putExtra(VpnManager.EXTRA_COMMAND, VpnManager.CMD_STOP)
        }
        context.startService(intent)
    }
}
