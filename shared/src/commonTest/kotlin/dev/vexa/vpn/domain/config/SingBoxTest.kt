package dev.vexa.vpn.domain.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SingBoxTest {

    private val fullConfig = """
        {
          "inbounds": [{"type": "tun", "tag": "tun-in"}],
          "outbounds": [
            {"type": "selector", "tag": "proxy", "outbounds": ["a", "b"]},
            {"type": "vless", "tag": "a", "server": "a.example.com", "server_port": 443},
            {"type": "trojan", "tag": "b", "server": "b.example.com", "server_port": 8443},
            {"type": "direct", "tag": "direct"}
          ],
          "route": {"final": "proxy"}
        }
    """.trimIndent()

    @Test
    fun shapeDetection() {
        assertEquals(SingBoxJson.Shape.FullConfig, SingBoxJson.shapeOf(fullConfig))
        assertEquals(
            SingBoxJson.Shape.Fragment,
            SingBoxJson.shapeOf(
                """{"outbounds": [{"type": "vless", "tag": "a", "server": "a.example.com", "server_port": 443}]}""",
            ),
        )
        assertEquals(
            SingBoxJson.Shape.Outbound,
            SingBoxJson.shapeOf(
                """{"type": "vless", "tag": "a", "server": "a.example.com", "server_port": 443}""",
            ),
        )
        assertEquals(SingBoxJson.Shape.None, SingBoxJson.shapeOf("vless://uuid@example.com"))
        assertEquals(SingBoxJson.Shape.None, SingBoxJson.shapeOf("""{"not": "a config"}"""))
        // An Xray config (protocol-keyed outbounds) is not sing-box.
        assertEquals(
            SingBoxJson.Shape.None,
            SingBoxJson.shapeOf(
                """{"outbounds": [{"protocol": "vless", "tag": "proxy"}]}""",
            ),
        )
    }

    @Test
    fun serversSkipsGroupsAndDirect() {
        val servers = SingBoxJson.servers(fullConfig)
        assertEquals(listOf("a", "b"), servers.map { it.tag })
        assertEquals("a.example.com", servers[0].address)
        assertEquals(443, servers[0].port)
        assertEquals("VLESS", servers[0].label)
        assertFalse(servers[0].udp)
    }

    @Test
    fun probeServerFollowsRouteFinalGroup() {
        // route.final is the selector, whose first member is "a".
        assertEquals("a", SingBoxJson.probeServer(fullConfig)?.tag)
    }

    @Test
    fun guardAddsUserLogLevelWhenConfigHasNone() {
        val guarded = SingBoxConfigs.guardForDevice(fullConfig, logLevel = "warning")
        assertTrue(guarded.contains(""""level": "warn"""") || guarded.contains(""""level":"warn""""))
    }

    @Test
    fun guardKeepsExplicitConfigLogLevel() {
        val config = """
            {
              "log": {"level": "debug", "timestamp": true},
              "outbounds": [{"type": "vless", "tag": "a", "server": "a.example.com", "server_port": 443}]
            }
        """.trimIndent()
        val guarded = SingBoxConfigs.guardForDevice(config, logLevel = "error")
        assertTrue(guarded.contains(""""level": "debug"""") || guarded.contains(""""level":"debug""""))
        assertFalse(guarded.contains(""""level": "error"""") || guarded.contains(""""level":"error""""))
    }

    @Test
    fun guardMapsNoneToDisabledAndPreservesOtherLogKeys() {
        val config = """
            {
              "log": {"timestamp": true},
              "outbounds": [{"type": "vless", "tag": "a", "server": "a.example.com", "server_port": 443}]
            }
        """.trimIndent()
        val guarded = SingBoxConfigs.guardForDevice(config, logLevel = "none")
        assertTrue(guarded.contains(""""disabled": true""") || guarded.contains(""""disabled":true"""))
        assertTrue(guarded.contains(""""timestamp": true""") || guarded.contains(""""timestamp":true"""))
    }

    @Test
    fun guardWithoutLogLevelSettingDoesNotAddLogSection() {
        val guarded = SingBoxConfigs.guardForDevice(fullConfig)
        assertFalse(guarded.contains(""""log""""))
    }

    @Test
    fun prepareForDeviceAddsLogLevelAndTunInbound() {
        val fragment = """
            {"outbounds": [{"type": "vless", "tag": "a", "server": "a.example.com", "server_port": 443}]}
        """.trimIndent()
        val prepared = SingBoxConfigs.prepareForDevice(fragment, logLevel = "warning")
        assertTrue(prepared.addedTun)
        assertTrue(prepared.json.contains(""""level": "warn"""") || prepared.json.contains(""""level":"warn""""))
        assertTrue(prepared.json.contains(SingBoxConfigs.TUN_TAG))
    }

    @Test
    fun withCarrierProxyDetoursOutboundsDirectAndDns() {
        val out = SingBoxConfigs.withCarrierProxy(fullConfig, 1080)
        // Members and the direct outbound dial through the carrier;
        // the selector group itself is left alone.
        // SingBoxJson.encode pretty-prints, so keys carry a space
        // after the colon; accept either spelling.
        assertTrue(
            out.contains(""""detour": "vexa-carrier"""") || out.contains(""""detour":"vexa-carrier""""),
            out,
        )
        assertTrue(
            out.contains(""""tag": "vexa-carrier"""") || out.contains(""""tag":"vexa-carrier""""),
            out,
        )
        assertTrue(
            out.contains(""""server_port": 1080""") || out.contains(""""server_port":1080"""),
            out,
        )
    }

    @Test
    fun withCarrierProxyFailsClosedWithNothingToPatch() {
        val config = """{"outbounds":[{"type":"block","tag":"block"}]}"""
        var threw = false
        try {
            SingBoxConfigs.withCarrierProxy(config, 1080)
        } catch (e: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
    }
}
