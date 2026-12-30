package dev.vexa.vpn.core

import dev.vexa.vpn.domain.config.AutoSelectIds
import dev.vexa.vpn.domain.config.AutoSelectTags
import dev.vexa.vpn.domain.config.DnsGuard
import dev.vexa.vpn.domain.config.LocalPorts
import dev.vexa.vpn.domain.model.ConnectionState
import dev.vexa.vpn.domain.power.PowerPolicy
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionLogicTest {

    @AfterTest
    fun resetVpnManager() {
        VpnManager.onDisconnected()
        VpnManager.setActiveKind(null)
    }

    @Test
    fun powerPolicyCadences() {
        val foreground = PowerPolicy.cadence(screenOn = true, appForeground = true)
        assertEquals(1_000L, foreground.tickMs)
        assertEquals(1, foreground.notifySeconds)

        // Screen on but app backgrounded: slower tick, notification
        // still refreshed every few seconds.
        val backgrounded = PowerPolicy.cadence(screenOn = true, appForeground = false)
        assertEquals(5_000L, backgrounded.tickMs)
        assertEquals(5, backgrounded.notifySeconds)
        assertTrue(backgrounded.autoPollSeconds > foreground.autoPollSeconds)

        val screenOff = PowerPolicy.cadence(screenOn = false, appForeground = false)
        assertEquals(10_000L, screenOff.tickMs)
        assertEquals(30, screenOff.notifySeconds)
        assertEquals(45, screenOff.autoPollSeconds)

        // Callers that cannot know foreground state keep the old
        // screen-on cadence.
        assertEquals(foreground, PowerPolicy.cadence(screenOn = true))
    }

    @Test
    fun trafficTagsPrefersAutoSelectMembers() {
        val moved = mapOf(
            "proxy@0" to longArrayOf(100, 10),
            "proxy@1" to longArrayOf(50, 5),
            "proxy" to longArrayOf(999, 999),
            "direct" to longArrayOf(5000, 5000),
        )
        assertEquals(150L to 15L, TrafficTags.pick(moved))
    }

    @Test
    fun trafficTagsFallsBackToGroupThenBusiest() {
        assertEquals(
            999L to 999L,
            TrafficTags.pick(mapOf("proxy" to longArrayOf(999, 999), "direct" to longArrayOf(5, 5))),
        )
        assertEquals(
            300L to 30L,
            TrafficTags.pick(
                mapOf(
                    "some-outbound" to longArrayOf(300, 30),
                    "dns-out" to longArrayOf(9000, 9000),
                    "block" to longArrayOf(8000, 8000),
                ),
            ),
        )
        assertEquals(0L to 0L, TrafficTags.pick(emptyMap()))
        assertEquals(0L to 0L, TrafficTags.pick(mapOf("direct" to longArrayOf(1, 1))))
    }

    @Test
    fun autoSelectIdsRoundTrip() {
        assertEquals(AutoSelectIds.ALL, AutoSelectIds.of(null))
        assertEquals(AutoSelectIds.MANUAL, AutoSelectIds.of(""))
        assertEquals("auto:sub:abc", AutoSelectIds.of("abc"))
        assertNull(AutoSelectIds.subscriptionOf(AutoSelectIds.ALL))
        assertEquals("", AutoSelectIds.subscriptionOf(AutoSelectIds.MANUAL))
        assertEquals("abc", AutoSelectIds.subscriptionOf("auto:sub:abc"))
        assertTrue(AutoSelectIds.isAuto("auto:sub:abc"))
        assertFalse(AutoSelectIds.isAuto("auto:sub:"))
        assertFalse(AutoSelectIds.isAuto("regular-profile-id"))
        assertFailsWith<IllegalArgumentException> { AutoSelectIds.subscriptionOf("regular-profile-id") }
    }

    @Test
    fun autoSelectMemberTags() {
        assertEquals("proxy@3", AutoSelectTags.member(3))
        assertTrue(AutoSelectTags.isMember("proxy@3"))
        assertFalse(AutoSelectTags.isMember("proxy"))
        assertFalse(AutoSelectTags.isMember("proxy@"))
        assertFalse(AutoSelectTags.isMember("proxy@x"))
    }

    @Test
    fun localPortsRejectInternalAndPrivileged() {
        assertEquals(LocalPorts.XRAY_SOCKS, LocalPorts.localProxyPort(LocalPorts.XRAY_SOCKS))
        assertEquals(12000, LocalPorts.localProxyPort(12000))
        // internal engine ports and their neighbours are refused
        assertEquals(LocalPorts.XRAY_SOCKS, LocalPorts.localProxyPort(LocalPorts.AETHER))
        assertEquals(LocalPorts.XRAY_SOCKS, LocalPorts.localProxyPort(LocalPorts.AETHER - 1))
        assertEquals(LocalPorts.XRAY_SOCKS, LocalPorts.localProxyPort(80))
        assertEquals(LocalPorts.XRAY_SOCKS, LocalPorts.localProxyPort(70000))

        assertEquals(12000, LocalPorts.lanSocksPort(12000))
        assertEquals(LocalPorts.LAN_SOCKS, LocalPorts.lanSocksPort(LocalPorts.XRAY_SOCKS))
    }

    @Test
    fun dnsGuardFiltersPoisonedAnswers() {
        assertTrue(DnsGuard.isPoisoned("10.10.34.1"))
        assertTrue(DnsGuard.isPoisoned("0.0.0.0"))
        assertTrue(DnsGuard.isPoisoned("127.0.0.1"))
        assertTrue(DnsGuard.isPoisoned("::1"))
        assertTrue(DnsGuard.isPoisoned(""))
        assertFalse(DnsGuard.isPoisoned("93.184.216.34"))
        assertFalse(DnsGuard.isPoisoned("10.0.0.1"))
        assertEquals(
            listOf("93.184.216.34"),
            DnsGuard.clean(listOf("10.10.34.9", "93.184.216.34", "127.0.0.1")),
        )
    }

    @Test
    fun vpnManagerMetricsOnlyApplyWhileConnected() {
        VpnManager.onStarting("Server")
        assertEquals(ConnectionState.Connecting, VpnManager.status.value.state)
        val session = VpnManager.status.value.sessionId

        VpnManager.onMetrics(durationSeconds = 5, downBps = 100, upBps = 10, totalDown = 500, totalUp = 50)
        assertEquals(0, VpnManager.status.value.durationSeconds)

        VpnManager.onConnected("Server")
        VpnManager.onMetrics(durationSeconds = 5, downBps = 100, upBps = 10, totalDown = 500, totalUp = 50)
        val status = VpnManager.status.value
        assertEquals(ConnectionState.Connected, status.state)
        assertEquals(session, status.sessionId)
        assertEquals(5, status.durationSeconds)
        assertEquals(100L, status.downloadBps)
        assertEquals(500L, status.totalDownload)

        VpnManager.onDisconnected()
        assertEquals(ConnectionState.Idle, VpnManager.status.value.state)
        assertEquals("Server", VpnManager.status.value.serverName)
        assertEquals(0L, VpnManager.status.value.totalDownload)
    }

    @Test
    fun vpnManagerWarningSurvivesConnectedAndClearsOnNextSession() {
        VpnManager.onStarting("Server")
        VpnManager.onWarning("Exit country differs")
        VpnManager.onConnected("Server")
        assertEquals("Exit country differs", VpnManager.status.value.warning)

        VpnManager.onMetrics(durationSeconds = 5, downBps = 100, upBps = 10, totalDown = 500, totalUp = 50)
        assertEquals("Exit country differs", VpnManager.status.value.warning)

        VpnManager.onStarting("Other")
        assertNull(VpnManager.status.value.warning)

        val staleSession = VpnManager.status.value.sessionId
        VpnManager.onStarting("Newer")
        VpnManager.onWarning("Stale warning", sessionId = staleSession)
        assertNull(VpnManager.status.value.warning)

        VpnManager.onWarning("Exit country differs")
        VpnManager.onDisconnected()
        assertNull(VpnManager.status.value.warning)
        assertFalse(VpnManager.activeSessionHasTun)
    }

    @Test
    fun vpnManagerStoppingOnlyFromActiveState() {
        VpnManager.onDisconnected()
        assertFalse(VpnManager.onStopping())
        VpnManager.onStarting("Server")
        assertTrue(VpnManager.onStopping())
        assertEquals(ConnectionState.Disconnecting, VpnManager.status.value.state)
    }
}
