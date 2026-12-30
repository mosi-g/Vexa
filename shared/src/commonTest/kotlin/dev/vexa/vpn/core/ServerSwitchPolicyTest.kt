package dev.vexa.vpn.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerSwitchPolicyTest {

    private fun canSwitch(
        liveSessionHasTun: Boolean = true,
        liveKind: String? = VpnManager.KIND_XRAY,
        ikev2Active: Boolean = false,
        targetSystemIkev2: Boolean = false,
        proxyOnlyMode: Boolean = false,
        vpnPermissionGranted: Boolean = true,
    ): Boolean = ServerSwitchPolicy.canSwitchWithoutGap(
        liveSessionHasTun = liveSessionHasTun,
        liveKind = liveKind,
        ikev2Active = ikev2Active,
        targetSystemIkev2 = targetSystemIkev2,
        proxyOnlyMode = proxyOnlyMode,
        vpnPermissionGranted = vpnPermissionGranted,
    )

    @Test
    fun liveTunSessionCanSwitchWithoutGap() {
        assertTrue(canSwitch())
        assertTrue(canSwitch(liveKind = VpnManager.KIND_OPENCONNECT))
        assertTrue(canSwitch(liveKind = VpnManager.KIND_CROSS_CHAIN))
    }

    @Test
    fun proxyOnlyLiveSessionFallsBackEvenIfSettingChanged() {
        // The setting may say VPN now; the live session still has no TUN.
        assertFalse(canSwitch(liveSessionHasTun = false, proxyOnlyMode = false))
        assertFalse(canSwitch(proxyOnlyMode = true))
    }

    @Test
    fun systemIkev2OnEitherSideFallsBack() {
        assertFalse(canSwitch(liveKind = VpnManager.KIND_IKEV2))
        assertFalse(canSwitch(ikev2Active = true))
        assertFalse(canSwitch(targetSystemIkev2 = true))
    }

    @Test
    fun missingVpnPermissionFallsBack() {
        assertFalse(canSwitch(vpnPermissionGranted = false))
    }
}
