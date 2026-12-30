package dev.vexa.vpn.ui.settings

import dev.vexa.vpn.domain.model.AppSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrivacyTogglesTest {
    private val base = AppSettings()

    @Test
    fun secureDefaultsUnchanged() {
        assertTrue(base.killSwitch)
        assertTrue(base.blockScreenshots)
        assertTrue(base.blockScreenshotsWholeApp)
        assertTrue(base.localProxyAuth)
        assertTrue(base.lanShareAuth)
        assertFalse(base.proxySharing)
        assertTrue(base.localDnsEnabled)
        assertTrue(base.singBoxStrictRoute)
        assertFalse(base.enableIpv6)
    }

    @Test
    fun eachToggleWritesItsOwnFieldOnly() {
        assertFalse(PrivacyToggles.killSwitch(base, false).killSwitch)
        assertFalse(PrivacyToggles.blockScreenshots(base, false).blockScreenshots)
        assertFalse(PrivacyToggles.blockScreenshotsWholeApp(base, false).blockScreenshotsWholeApp)
        // Whole-app toggle never touches the selective one.
        assertTrue(PrivacyToggles.blockScreenshotsWholeApp(base, false).blockScreenshots)
        assertTrue(PrivacyToggles.enableIpv6(base, true).enableIpv6)
        assertFalse(PrivacyToggles.localDns(base, false).localDnsEnabled)
        assertFalse(PrivacyToggles.strictRoute(base, false).singBoxStrictRoute)
        assertTrue(PrivacyToggles.autoUpdateSubscriptions(base, true).autoUpdateSubscriptions)
        assertFalse(PrivacyToggles.reconnectOnNetworkChange(base, false).reconnectOnNetworkChange)
        assertTrue(PrivacyToggles.autoConnectOnBoot(base, true).autoConnectOnBoot)
        assertTrue(PrivacyToggles.blockAds(base, true).blockAds)
        assertTrue(PrivacyToggles.detectServerLocation(base, true).detectServerLocation)
        // Neighbouring protections stay untouched.
        val off = PrivacyToggles.killSwitch(base, false)
        assertTrue(off.blockScreenshots && off.localProxyAuth && off.localDnsEnabled)
    }

    @Test
    fun localProxyAuthOnGeneratesCredentials() {
        val on = PrivacyToggles.localProxyAuth(base.copy(localProxyAuth = false), true)
        assertTrue(on.localProxyAuth)
        assertTrue(on.localProxyUsername.isNotBlank())
        assertTrue(on.localProxyPassword.isNotBlank())
        val off = PrivacyToggles.localProxyAuth(on, false)
        assertFalse(off.localProxyAuth)
        assertEquals(on.localProxyPassword, off.localProxyPassword)
    }

    @Test
    fun lanSharingOnGeneratesCredentialsWhenBlank() {
        val on = PrivacyToggles.proxySharing(base, true) { "tok123" }
        assertTrue(on.proxySharing)
        assertEquals(PrivacyToggles.LAN_DEFAULT_USER, on.socksUsername)
        assertEquals("tok123", on.socksPassword)
        val kept = PrivacyToggles.proxySharing(
            base.copy(socksUsername = "me", socksPassword = "pw"), true,
        ) { "other" }
        assertEquals("me", kept.socksUsername)
        assertEquals("pw", kept.socksPassword)
        assertFalse(PrivacyToggles.proxySharing(on, false) { "x" }.proxySharing)
    }

    @Test
    fun lanAuthOnGeneratesCredentialsWhenBlank() {
        val on = PrivacyToggles.lanShareAuth(base.copy(lanShareAuth = false), true) { "tok456" }
        assertTrue(on.lanShareAuth)
        assertEquals("tok456", on.socksPassword)
    }

    @Test
    fun geolocationOffClearsRememberedOrigin() {
        val withOrigin = base.copy(verifiedOriginCode = "IR", verifiedOriginLabel = "Iran")
        val off = PrivacyToggles.autoGeolocation(withOrigin, false)
        assertFalse(off.autoGeolocation)
        assertEquals("", off.verifiedOriginCode)
        assertEquals("", off.verifiedOriginLabel)
        assertTrue(PrivacyToggles.autoGeolocation(off, true).autoGeolocation)
    }
}
