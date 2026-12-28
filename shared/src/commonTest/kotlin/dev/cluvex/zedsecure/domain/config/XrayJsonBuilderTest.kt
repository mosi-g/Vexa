package dev.cluvex.zedsecure.domain.config

import kotlin.test.Test
import kotlin.test.assertFailsWith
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
        // direct and block outbounds always exist for routing rules
        assertTrue(json.contains(""""protocol": "freedom""""))
        assertTrue(json.contains(""""protocol": "blackhole""""))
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
}
