package dev.vexa.vpn.domain.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class SecurityGateTest {

    // ---- Private DNS gate matrix ----

    private fun decide(
        mode: PrivateDnsGate.Mode,
        active: Boolean = false,
        confirmed: Boolean = false,
        proxyOnly: Boolean = false,
    ) = PrivateDnsGate.decide(
        PrivateDnsGate.Snapshot(mode, active, "dns.example"),
        confirmedForSession = confirmed,
        proxyOnly = proxyOnly,
    )

    @Test
    fun privateDnsStrictBlocksEvenWhenInactive() {
        assertIs<PrivateDnsGate.Decision.Block>(decide(PrivateDnsGate.Mode.Strict))
        assertIs<PrivateDnsGate.Decision.Block>(
            decide(PrivateDnsGate.Mode.Strict, active = true),
        )
    }

    @Test
    fun privateDnsOpportunisticBlocksOnlyWhenActive() {
        assertIs<PrivateDnsGate.Decision.Allow>(decide(PrivateDnsGate.Mode.Opportunistic))
        assertIs<PrivateDnsGate.Decision.Block>(
            decide(PrivateDnsGate.Mode.Opportunistic, active = true),
        )
    }

    @Test
    fun privateDnsOffAndUnknownAllow() {
        assertIs<PrivateDnsGate.Decision.Allow>(decide(PrivateDnsGate.Mode.Off, active = true))
        assertIs<PrivateDnsGate.Decision.Allow>(decide(PrivateDnsGate.Mode.Unknown))
    }

    @Test
    fun privateDnsSessionConfirmationAndProxyOnlyAllow() {
        assertIs<PrivateDnsGate.Decision.Allow>(
            decide(PrivateDnsGate.Mode.Strict, active = true, confirmed = true),
        )
        assertIs<PrivateDnsGate.Decision.Allow>(
            decide(PrivateDnsGate.Mode.Strict, active = true, proxyOnly = true),
        )
    }

    @Test
    fun privateDnsModeParsing() {
        assertEquals(PrivateDnsGate.Mode.Strict, PrivateDnsGate.parseMode("hostname"))
        assertEquals(
            PrivateDnsGate.Mode.Opportunistic,
            PrivateDnsGate.parseMode("opportunistic"),
        )
        assertEquals(PrivateDnsGate.Mode.Off, PrivateDnsGate.parseMode("off"))
        assertEquals(PrivateDnsGate.Mode.Unknown, PrivateDnsGate.parseMode(null))
        assertEquals(PrivateDnsGate.Mode.Unknown, PrivateDnsGate.parseMode("bogus"))
    }

    // ---- IPv6 capture-always ----

    @Test
    fun ipv6TunRoutesAreUnconditional() {
        assertEquals(
            listOf(Ipv6Capture.Route("::", 0)),
            Ipv6Capture.tunRoutes(bypassLan = false),
        )
        val bypass = Ipv6Capture.tunRoutes(bypassLan = true)
        assertTrue(bypass.contains(Ipv6Capture.Route("2000::", 3)))
    }

    @Test
    fun openConnectIpv6UsabilityMatrix() {
        assertTrue(
            Ipv6Capture.openConnectGatewayIpv6Usable(
                enableIpv6 = true, profileDisablesIpv6 = false,
                gatewayAddress6 = "2001:db8::2",
            ),
        )
        // Setting off, profile disable, or no gateway address:
        // synthetic ULA capture + drop.
        for ((setting, profile, addr) in listOf(
            Triple(false, false, "2001:db8::2"),
            Triple(true, true, "2001:db8::2"),
            Triple(true, false, null),
            Triple(true, false, "  "),
        )) {
            assertEquals(
                false,
                Ipv6Capture.openConnectGatewayIpv6Usable(setting, profile, addr),
            )
        }
        assertTrue(Ipv6Capture.openConnectDisableIpv6(enableIpv6 = false, false))
        assertTrue(Ipv6Capture.openConnectDisableIpv6(enableIpv6 = true, true))
        assertEquals(
            false,
            Ipv6Capture.openConnectDisableIpv6(enableIpv6 = true, false),
        )
    }

    // ---- Xray 853 / IPv6-off rules ----

    private val vless = ConfigParser.parse(
        "vless://11111111-2222-3333-4444-555555555555@vl.example.com:8443" +
            "?encryption=none&security=tls&sni=vl.example.com&type=tcp#Server",
    )

    private fun rulesOf(json: String): List<JsonObject> {
        val root = Json.parseToJsonElement(json) as JsonObject
        val routing = root["routing"] as JsonObject
        return (routing["rules"] as JsonArray).map { it as JsonObject }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.content

    @Test
    fun xrayConfigBlocksPort853BeforeUserRules() {
        val json = XrayJsonBuilder.build(
            vless,
            options = XrayJsonBuilder.BuildOptions(
                customDirectRules = listOf("domain:example.com"),
            ),
        )
        val rules = rulesOf(json)
        val block853 = rules.indexOfFirst {
            it.str("port") == "853" && it.str("outboundTag") == "block"
        }
        assertTrue(block853 >= 0, "853 block rule present")
        assertEquals("tcp,udp", rules[block853].str("network"))
        val direct = rules.indexOfFirst { it.str("outboundTag") == "direct" }
        assertTrue(direct == -1 || block853 < direct, "853 rule wins over direct")
        // IPv6 on: no ::/0 block.
        assertTrue(rules.none { rule ->
            (rule["ip"] as? JsonArray)?.any {
                (it as? JsonPrimitive)?.content == "::/0"
            } == true
        })
    }

    @Test
    fun xrayConfigBlocksIpv6DestinationsWhenSettingOff() {
        val json = XrayJsonBuilder.build(
            vless,
            options = XrayJsonBuilder.BuildOptions(ipv6Enabled = false),
        )
        val rules = rulesOf(json)
        assertTrue(rules.any { rule ->
            rule.str("outboundTag") == "block" &&
                (rule["ip"] as? JsonArray)?.any {
                    (it as? JsonPrimitive)?.content == "::/0"
                } == true
        })
        assertTrue(rules.any { it.str("port") == "853" })
    }

    @Test
    fun xrayCarrierConfigHasNo853Block() {
        // The carrier layer carries the inner hop's dial; its
        // server may sit on port 853.
        val json = XrayJsonBuilder.build(
            vless,
            options = XrayJsonBuilder.BuildOptions(
                carrier = true,
                ipv6Enabled = false,
            ),
        )
        assertTrue(rulesOf(json).none { it.str("port") == "853" })
    }

    @Test
    fun xrayRawConfigGetsGuardRulesAndBlockOutbound() {
        val raw = """
            {
              "inbounds": [{"tag": "socks-in", "port": 10808, "protocol": "socks"}],
              "outbounds": [
                {"tag": "proxy", "protocol": "vless",
                 "settings": {"address": "vl.example.com", "port": 8443}},
                {"tag": "block", "protocol": "vless",
                 "settings": {"address": "other.example.com", "port": 443}}
              ],
              "routing": {"rules": [
                {"type": "field", "port": "853", "outboundTag": "proxy"}
              ]}
            }
        """.trimIndent()
        val json = XrayJsonBuilder.normalizeRawJson(
            raw,
            options = XrayJsonBuilder.BuildOptions(ipv6Enabled = false),
        )
        val rules = rulesOf(json)
        // Guard rules are first; the user's own 853-to-proxy rule
        // can never win. The untrusted "block" tag (a proxy) is
        // not used: a fresh guard outbound was added.
        assertEquals("853", rules[0].str("port"))
        assertEquals("vexa-block", rules[0].str("outboundTag"))
        assertTrue(rules.any { rule ->
            (rule["ip"] as? JsonArray)?.any {
                (it as? JsonPrimitive)?.content == "::/0"
            } == true && rule.str("outboundTag") == "vexa-block"
        })
        val root = Json.parseToJsonElement(json) as JsonObject
        val outbounds = (root["outbounds"] as JsonArray).map { it as JsonObject }
        assertTrue(outbounds.any { it.str("tag") == "vexa-block" })
    }

    @Test
    fun xrayRawConfigWithoutRoutingGetsGuardRouting() {
        val raw = """
            {"outbounds": [{"tag": "proxy", "protocol": "freedom"}]}
        """.trimIndent()
        val json = XrayJsonBuilder.normalizeRawJson(raw)
        val rules = rulesOf(json)
        assertEquals("853", rules[0].str("port"))
        assertEquals("vexa-block", rules[0].str("outboundTag"))
    }

    // ---- sing-box guard rules ----

    private val singBoxConfig = """
        {
          "inbounds": [{"type": "tun", "tag": "tun-in",
                        "address": ["172.19.0.1/30"], "auto_route": true}],
          "outbounds": [
            {"type": "vless", "tag": "proxy", "server": "a.example.com",
             "server_port": 443},
            {"type": "direct", "tag": "direct"}
          ],
          "route": {"rules": [
            {"port": 853, "outbound": "direct"}
          ], "final": "proxy"}
        }
    """.trimIndent()

    private fun singBoxRules(json: String): List<JsonObject> {
        val root = Json.parseToJsonElement(json) as JsonObject
        val route = root["route"] as JsonObject
        return (route["rules"] as JsonArray).map { it as JsonObject }
    }

    @Test
    fun singBoxGuardRejects853AndAddsTunIpv6() {
        val guarded = SingBoxConfigs.guardForDevice(singBoxConfig)
        val rules = singBoxRules(guarded)
        val reject853 = rules.indexOfFirst {
            (it["port"] as? JsonPrimitive)?.content == "853" &&
                it.str("action") == "reject"
        }
        val direct853 = rules.indexOfFirst {
            (it["port"] as? JsonPrimitive)?.content == "853" &&
                it.str("outbound") == "direct"
        }
        assertTrue(reject853 >= 0 && (direct853 == -1 || reject853 < direct853))
        // IPv6 on: no ip_version reject.
        assertTrue(rules.none { (it["ip_version"] as? JsonPrimitive)?.content == "6" })
        // Capture-always: the tun inbound gained an IPv6 address.
        val root = Json.parseToJsonElement(guarded) as JsonObject
        val inbound = (root["inbounds"] as JsonArray)[0] as JsonObject
        val addresses = (inbound["address"] as JsonArray)
            .map { (it as JsonPrimitive).content }
        assertTrue(addresses.any { it.contains(':') })
    }

    @Test
    fun singBoxGuardRejectsIpv6WhenSettingOff() {
        val guarded = SingBoxConfigs.guardForDevice(
            singBoxConfig,
            ipv6Enabled = false,
        )
        val rules = singBoxRules(guarded)
        assertTrue(rules.any {
            (it["ip_version"] as? JsonPrimitive)?.content == "6" &&
                it.str("action") == "reject"
        })
        assertTrue(rules.any {
            (it["port"] as? JsonPrimitive)?.content == "853" &&
                it.str("action") == "reject"
        })
    }

    @Test
    fun singBoxPrepareForDeviceAlwaysCapturesIpv6() {
        val fragment = """
            {"outbounds": [{"type": "vless", "tag": "proxy",
                            "server": "a.example.com", "server_port": 443}]}
        """.trimIndent()
        val prepared = SingBoxConfigs.prepareForDevice(fragment, ipv6 = false)
        val root = Json.parseToJsonElement(prepared.json) as JsonObject
        val tun = (root["inbounds"] as JsonArray)
            .map { it as JsonObject }
            .first { it.str("type") == "tun" }
        val addresses = (tun["address"] as JsonArray)
            .map { (it as JsonPrimitive).content }
        assertTrue(addresses.any { it.contains(':') })
        val rules = singBoxRules(prepared.json)
        assertTrue(rules.any {
            (it["ip_version"] as? JsonPrimitive)?.content == "6" &&
                it.str("action") == "reject"
        })
        assertTrue(rules.any {
            (it["port"] as? JsonPrimitive)?.content == "853" &&
                it.str("action") == "reject"
        })
    }
}
