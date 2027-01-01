package dev.vexa.vpn.domain.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.assertTrue

class XrayJsonBuilderTest {

    private val vless = ConfigParser.parse(
        "vless://11111111-2222-3333-4444-555555555555@vl.example.com:8443" +
            "?encryption=none&security=tls&sni=vl.example.com&type=tcp#Server",
    )

    @Test
    fun buildProducesProxyOutboundAndSocksInbound() {
        val json = XrayJsonBuilder.build(vless, socksPort = 10808)
        assertTrue(json.contains(""""protocol": "vless""""))
        assertTrue(json.contains(""""address": "vl.example.com""""))
        assertTrue(json.contains(""""port": 8443"""))
        // local socks inbound on the requested port
        assertTrue(json.contains(""""port": 10808"""))
        // direct and block outbounds always exist for routing rules;
        // both are freedom now (blackhole is deprecated in Xray
        // 26.12.22, see blockOutboundIsFreedomWithFirewallBlockRule)
        assertTrue(json.contains(""""protocol": "freedom""""))
        assertFalse(json.contains(""""protocol": "blackhole""""))
    }

    // Xray 26.12.22 deprecated blackhole; the block outbound must be
    // freedom with one unconditional settings.firewall block rule
    // (firewall is an array of FirewallRuleObject, and a rule with
    // no network/port/ip matches everything).
    @Test
    fun blockOutboundIsFreedomWithFirewallBlockRule() {
        val root = Json.parseToJsonElement(XrayJsonBuilder.build(vless)) as JsonObject
        val outbounds = (root["outbounds"] as JsonArray).map { it as JsonObject }
        val block = outbounds.first {
            (it["tag"] as? JsonPrimitive)?.content == "block"
        }
        assertEquals("freedom", (block["protocol"] as JsonPrimitive).content)
        val firewall = (block["settings"] as JsonObject)["firewall"] as JsonArray
        assertEquals(1, firewall.size)
        val rule = firewall[0] as JsonObject
        assertEquals("block", (rule["action"] as JsonPrimitive).content)
        // Unconditional: no network/port/ip restriction.
        assertEquals(setOf("action"), rule.keys)
        // No generated outbound anywhere uses the deprecated protocol.
        assertTrue(outbounds.none {
            (it["protocol"] as? JsonPrimitive)?.content == "blackhole"
        })
    }

    @Test
    fun buildDefaultsToWarningLogLevelWithoutAccessLog() {
        val json = XrayJsonBuilder.build(vless)
        assertTrue(json.contains(""""logLevel": "warning""""))
        assertTrue(json.contains(""""access": "none""""))
    }

    @Test
    fun buildHonoursRequestedLogLevel() {
        val json = XrayJsonBuilder.build(
            vless,
            options = XrayJsonBuilder.BuildOptions(logLevel = "debug"),
        )
        assertTrue(json.contains(""""logLevel": "debug""""))
        assertTrue(json.contains(""""access": """""))
    }

    @Test
    fun buildRejectsRemovedTransports() {
        val quic = vless.copy(transport = TransportConfig(network = "quic"))
        val error = assertFailsWith<UnsupportedTransportException> {
            XrayJsonBuilder.build(quic)
        }
        assertTrue(error.transport == "quic")
    }

    @Test
    fun chainNeedsAtLeastOneHop() {
        assertFailsWith<IllegalArgumentException> {
            XrayJsonBuilder.buildChain(emptyList())
        }
    }

    // Xray 26.12.22 removed settings.vnext/servers; generated
    // outbounds must use flat settings or the core refuses to start.
    private fun proxySettings(json: String): JsonObject {
        val root = Json.parseToJsonElement(json) as JsonObject
        val outbounds = root["outbounds"] as JsonArray
        val proxy = outbounds.map { it as JsonObject }
            .first { (it["tag"] as? JsonPrimitive)?.content == "proxy" }
        return proxy["settings"] as JsonObject
    }

    @Test
    fun vlessOutboundUsesFlatSettings() {
        val settings = proxySettings(XrayJsonBuilder.build(vless))
        assertFalse("vnext" in settings)
        assertEquals("vl.example.com", (settings["address"] as JsonPrimitive).content)
        assertEquals("11111111-2222-3333-4444-555555555555", (settings["id"] as JsonPrimitive).content)
    }

    @Test
    fun socksOutboundUsesFlatSettings() {
        val socks = ConfigParser.parse("socks5://user:pass@127.0.0.1:1080#S")
        val settings = proxySettings(XrayJsonBuilder.build(socks))
        assertFalse("servers" in settings)
        assertEquals("127.0.0.1", (settings["address"] as JsonPrimitive).content)
        assertEquals("user", (settings["user"] as JsonPrimitive).content)
        assertEquals("pass", (settings["pass"] as JsonPrimitive).content)
    }

    @Test
    fun engineFrontOutboundUsesFlatSettings() {
        val json = XrayJsonBuilder.buildEngineFront(
            XrayJsonBuilder.EngineFront(port = 10900),
        )
        val settings = proxySettings(json)
        assertFalse("servers" in settings)
        assertEquals("127.0.0.1", (settings["address"] as JsonPrimitive).content)
        assertEquals("10900", (settings["port"] as JsonPrimitive).content)
    }

    // v28: a WireGuard outbound converted to a sing-box endpoint
    // (over Aether / chained) must carry DNS detoured through the
    // endpoint. Without it the sidecar fell back to the system
    // resolver ([::1]:53 on Android, connection refused) and every
    // domain lookup failed although the WG handshake succeeded.
    private fun wgFragment(configJson: String): JsonObject {
        val root = Json.parseToJsonElement(configJson) as JsonObject
        val outbounds = (root["outbounds"] as JsonArray).map { it as JsonObject }
        val singbox = outbounds.first {
            (it["protocol"] as? JsonPrimitive)?.content == "singbox"
        }
        return (singbox["settings"] as JsonObject)["config"] as JsonObject
    }

    private fun dnsServersOf(fragment: JsonObject): List<JsonObject> =
        ((fragment["dns"] as JsonObject)["servers"] as JsonArray)
            .map { it as JsonObject }

    @Test
    fun wireguardOverCarrierCarriesTunnelDnsDetouredThroughEndpoint() {
        val config = """
            {"outbounds":[
              {"tag":"proxy","protocol":"wireguard","settings":{
                 "secretKey":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                 "address":["10.2.0.2/32"],
                 "peers":[{"publicKey":"BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=",
                            "endpoint":"203.0.113.7:51820",
                            "allowedIPs":["0.0.0.0/0","::/0"]}],
                 "remoteDNS":["10.2.0.1"]}},
              {"tag":"direct","protocol":"freedom","settings":{}}]}
        """.trimIndent()
        val fragment = wgFragment(XrayJsonBuilder.withCarrierProxy(config, 10900))
        val servers = dnsServersOf(fragment)
        assertEquals(1, servers.size)
        assertEquals("udp", (servers[0]["type"] as JsonPrimitive).content)
        assertEquals("10.2.0.1", (servers[0]["server"] as JsonPrimitive).content)
        assertEquals("chain-wg", (servers[0]["detour"] as JsonPrimitive).content)
        assertEquals(
            "vexa-wg-dns",
            ((fragment["dns"] as JsonObject)["final"] as JsonPrimitive).content,
        )
        assertEquals(
            "vexa-wg-dns",
            ((fragment["route"] as JsonObject)["default_domain_resolver"] as JsonPrimitive).content,
        )
        // v29: v4-only tunnel (10.2.0.2/32) must not wait on the
        // unusable AAAA exchange, and a lost UDP reply must expire
        // inside the probe budget, not at sing-box's 10s default.
        assertEquals(
            "ipv4_only",
            ((fragment["dns"] as JsonObject)["strategy"] as JsonPrimitive).content,
        )
        assertEquals(
            "4s",
            ((fragment["dns"] as JsonObject)["timeout"] as JsonPrimitive).content,
        )
    }

    @Test
    fun wireguardDualStackTunnelPrefersIpv4Dns() {
        val config = """
            {"outbounds":[
              {"tag":"proxy","protocol":"wireguard","settings":{
                 "secretKey":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                 "address":["172.16.0.2/32","fd00::2/128"],
                 "peers":[{"publicKey":"BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=",
                            "endpoint":"203.0.113.7:51820",
                            "allowedIPs":["0.0.0.0/0","::/0"]}]}},
              {"tag":"direct","protocol":"freedom","settings":{}}]}
        """.trimIndent()
        val fragment = wgFragment(XrayJsonBuilder.withCarrierProxy(config, 10900))
        assertEquals(
            "prefer_ipv4",
            ((fragment["dns"] as JsonObject)["strategy"] as JsonPrimitive).content,
        )
        assertEquals(
            "4s",
            ((fragment["dns"] as JsonObject)["timeout"] as JsonPrimitive).content,
        )
    }

    @Test
    fun wireguardOverCarrierWithoutRemoteDnsUsesDetouredPublicResolvers() {
        val config = """
            {"outbounds":[
              {"tag":"proxy","protocol":"wireguard","settings":{
                 "secretKey":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                 "address":["172.16.0.2/32"],
                 "peers":[{"publicKey":"BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=",
                            "endpoint":"203.0.113.7:51820",
                            "allowedIPs":["0.0.0.0/0"]}]}},
              {"tag":"direct","protocol":"freedom","settings":{}}]}
        """.trimIndent()
        val servers = dnsServersOf(wgFragment(XrayJsonBuilder.withCarrierProxy(config, 10900)))
        assertEquals(listOf("1.1.1.1", "8.8.8.8"),
            servers.map { (it["server"] as JsonPrimitive).content })
        assertTrue(servers.all {
            (it["detour"] as JsonPrimitive).content == "chain-wg"
        })
    }

    @Test
    fun dohOnlyUsesCoreDownloadMethod() {
        // Cloudflare Family: SNI-less IP literal, filtering path
        // kept, parallel fallback, no DoH host name as server.
        val family = XrayJsonBuilder.buildDohOnly(
            "https://family.cloudflare-dns.com/dns-query",
        )
        assertTrue(family.contains("https://1.1.1.3/dns-query"), family)
        assertTrue(family.contains("\"parallelQuery\": true"), family)
        assertTrue(family.contains("https://8.8.8.8/dns-query"), family)
        // A provider without an SNI-less form is reached by name
        // with its bootstrap IPs pinned in the hosts table.
        val quad9 = XrayJsonBuilder.buildDohOnly("https://dns.quad9.net/dns-query")
        assertTrue(quad9.contains("https://dns.quad9.net/dns-query"), quad9)
        assertTrue(quad9.contains("\"dns.quad9.net\""), quad9)
        assertTrue(quad9.contains("9.9.9.9"), quad9)
    }
}
