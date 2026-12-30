package dev.vexa.vpn.ui.settings

import dev.vexa.vpn.domain.config.LocalProxyAuth
import dev.vexa.vpn.domain.model.AppSettings

/**
 * Pure settings transforms behind every switch on the Privacy
 * page. Each one writes the same [AppSettings] field the
 * dedicated settings page writes, so both pages always show
 * one value; side effects (clearing the remembered home
 * country, generating credentials) match those pages exactly.
 * Defaults stay the secure ones already in [AppSettings];
 * nothing here weakens fail-closed / kill-switch behaviour --
 * turning a protection off remains the user's explicit tap.
 */
object PrivacyToggles {
    const val LAN_DEFAULT_USER = "vexa"
    const val LAN_PASSWORD_LENGTH = 16

    fun killSwitch(s: AppSettings, v: Boolean) = s.copy(killSwitch = v)

    fun blockScreenshots(s: AppSettings, v: Boolean) = s.copy(blockScreenshots = v)

    fun blockScreenshotsWholeApp(s: AppSettings, v: Boolean) =
        s.copy(blockScreenshotsWholeApp = v)

    fun localProxyAuth(s: AppSettings, v: Boolean): AppSettings {
        val next = s.copy(localProxyAuth = v)
        return if (v) LocalProxyAuth.withGeneratedCredentials(next) else next
    }

    /** Enabling LAN sharing generates credentials when blank, as the core page does. */
    fun proxySharing(s: AppSettings, v: Boolean, newToken: () -> String): AppSettings =
        if (v && (s.socksUsername.isBlank() || s.socksPassword.isBlank())) {
            s.copy(
                proxySharing = true,
                socksUsername = s.socksUsername.ifBlank { LAN_DEFAULT_USER },
                socksPassword = s.socksPassword.ifBlank { newToken() },
            )
        } else {
            s.copy(proxySharing = v)
        }

    fun lanShareAuth(s: AppSettings, v: Boolean, newToken: () -> String): AppSettings =
        if (v && (s.socksUsername.isBlank() || s.socksPassword.isBlank())) {
            s.copy(
                lanShareAuth = true,
                socksUsername = s.socksUsername.ifBlank { LAN_DEFAULT_USER },
                socksPassword = s.socksPassword.ifBlank { newToken() },
            )
        } else {
            s.copy(lanShareAuth = v)
        }

    fun enableIpv6(s: AppSettings, v: Boolean) = s.copy(enableIpv6 = v)

    fun localDns(s: AppSettings, v: Boolean) = s.copy(localDnsEnabled = v)

    fun strictRoute(s: AppSettings, v: Boolean) = s.copy(singBoxStrictRoute = v)

    /** Turning geolocation off also clears the remembered home country. */
    fun autoGeolocation(s: AppSettings, v: Boolean): AppSettings =
        if (v) s.copy(autoGeolocation = true)
        else s.copy(autoGeolocation = false, verifiedOriginCode = "", verifiedOriginLabel = "")

    fun detectServerLocation(s: AppSettings, v: Boolean) = s.copy(detectServerLocation = v)

    fun autoUpdateSubscriptions(s: AppSettings, v: Boolean) = s.copy(autoUpdateSubscriptions = v)

    fun reconnectOnNetworkChange(s: AppSettings, v: Boolean) = s.copy(reconnectOnNetworkChange = v)

    fun autoConnectOnBoot(s: AppSettings, v: Boolean) = s.copy(autoConnectOnBoot = v)

    fun blockAds(s: AppSettings, v: Boolean) = s.copy(blockAds = v)
}
