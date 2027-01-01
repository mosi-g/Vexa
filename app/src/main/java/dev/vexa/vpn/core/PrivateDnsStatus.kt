package dev.vexa.vpn.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import dev.vexa.vpn.domain.config.PrivateDnsGate

/**
 * Android reader for [PrivateDnsGate] plus the session-only
 * confirmation. The confirmation lives only in this process's
 * memory: it is set by the in-app dialog for one connect session,
 * cleared when the user disconnects, and never written to
 * preferences — a tile/boot/always-on start after that cannot
 * inherit it.
 */
object PrivateDnsStatus {

    @Volatile
    private var confirmedForSession = false

    val isConfirmedForSession: Boolean get() = confirmedForSession

    fun confirmForSession() {
        confirmedForSession = true
    }

    fun clearConfirmation() {
        confirmedForSession = false
    }

    fun snapshot(context: Context): PrivateDnsGate.Snapshot {
        // Settings.Global has no public PRIVATE_DNS_* constants;
        // the underlying setting keys are these literals.
        val mode = PrivateDnsGate.parseMode(
            runCatching {
                Settings.Global.getString(
                    context.contentResolver,
                    "private_dns_mode",
                )
            }.getOrNull(),
        )
        val specifier = runCatching {
            Settings.Global.getString(
                context.contentResolver,
                "private_dns_specifier",
            )
        }.getOrNull()?.takeIf { it.isNotBlank() }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            // LinkProperties Private DNS accessors are API 28+;
            // the mode setting alone still gates strict mode.
            return PrivateDnsGate.Snapshot(mode, active = false, serverName = specifier)
        }
        val cm = context.getSystemService(ConnectivityManager::class.java)
        // The underlying (non-VPN) network is the one whose
        // resolver bypasses the TUN; while connected the active
        // network is our own VPN, so look past it.
        val underlying = runCatching {
            fun isUnderlying(network: android.net.Network?): Boolean {
                if (network == null || cm == null) return false
                val caps = cm.getNetworkCapabilities(network) ?: return false
                return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            }
            // Prefer the default network when it is not our VPN;
            // otherwise the first validated underlying network.
            val active = cm?.activeNetwork?.takeIf { isUnderlying(it) }
            @Suppress("DEPRECATION")
            active ?: cm?.allNetworks?.firstOrNull { network ->
                isUnderlying(network) &&
                    cm.getNetworkCapabilities(network)?.hasCapability(
                        NetworkCapabilities.NET_CAPABILITY_VALIDATED,
                    ) == true
            } ?: cm?.allNetworks?.firstOrNull { isUnderlying(it) }
        }.getOrNull()
        val link = underlying?.let { runCatching { cm?.getLinkProperties(it) }.getOrNull() }
        return PrivateDnsGate.Snapshot(
            mode = mode,
            active = link?.isPrivateDnsActive == true,
            serverName = link?.privateDnsServerName?.takeIf { it.isNotBlank() } ?: specifier,
        )
    }

    /** Gate decision for a session about to start or re-checked. */
    fun decide(context: Context, proxyOnly: Boolean): PrivateDnsGate.Decision =
        PrivateDnsGate.decide(snapshot(context), confirmedForSession, proxyOnly)
}
