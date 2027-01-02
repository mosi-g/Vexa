package dev.vexa.vpn.domain.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class CoreConfigCompatTest {

    private fun parse(text: String): JsonObject =
        Json.parseToJsonElement(text).jsonObject

    @Test
    fun psiphonModesUseUpstreamProtocolNamesOnly() {
        for (mode in PsiphonConfigBuilder.MODES) {
            val config = PsiphonConfigBuilder.build(
                PsiphonProfile(mode = mode, cdnIps = "1.2.3.4", cdnSni = "example.com"),
                "/tmp/psiphon", 1080, 8080,
            )
            // Fork protocol names are fatal on the upstream core;
            // the dial-override keys are ignored by it.
            assertFalse(config.contains("FRONTED-MEEK-CDN"), mode)
            assertFalse(config.contains("AggressiveEstablishment"), mode)
            if (mode == PsiphonConfigBuilder.MODE_CDN ||
                mode == PsiphonConfigBuilder.MODE_CDN_AUTO
            ) {
                assertTrue(config.contains("FrontedMeekDialOverrides"), mode)
                assertTrue(config.contains("1.2.3.4"), mode)
                assertTrue(config.contains("example.com"), mode)
            } else {
                assertFalse(config.contains("FrontedMeek"), mode)
            }
        }
        val cdn = PsiphonConfigBuilder.build(PsiphonProfile(mode = "cdn"), "/tmp/p", 1, 2)
        assertTrue(cdn.contains("FRONTED-MEEK-OSSH"))
        // Empty manual fields emit no overrides; typos are invalid.
        assertFalse(cdn.contains("FrontedMeekDialOverrides"))
        assertTrue(PsiphonConfigBuilder.isValid("cdn", "1.2.3.4, 5.6.7.0/24", "example.com"))
        assertFalse(PsiphonConfigBuilder.isValid("cdn", "999.1.1.1", "example.com"))
        assertFalse(PsiphonConfigBuilder.isValid("cdn", "1.2.3.4", "not a domain"))
    }

    @Test
    fun aetherHandshakeViaGuards() {
        // Country form needs a psiphon binary the core does not ship.
        val region = AetherCommand.build(
            AetherProfile(handshakeVia = "DE"), 1080, "aether.toml",
        )
        assertFalse("--handshake-via" in region)
        assertTrue(AetherProfile(handshakeVia = "DE").problem() != null)

        // Proxy form works, forces IPv4, and yields to --upstream.
        val proxy = AetherCommand.build(
            AetherProfile(handshakeVia = "socks5://127.0.0.1:9050", ipVersion = Aether.IP_V6),
            1080, "aether.toml",
        )
        assertTrue("--handshake-via" in proxy)
        assertEquals("v4", proxy[proxy.indexOf("--ip") + 1])

        val chained = AetherCommand.build(
            AetherProfile(handshakeVia = "socks5://127.0.0.1:9050"),
            1080, "aether.toml", upstream = "socks5://127.0.0.1:1081",
        )
        assertFalse("--handshake-via" in chained)
        assertTrue("--upstream" in chained)
    }

    @Test
    fun singBoxLegacyMigration() {
        val migrated = SingBoxLegacy.migrate(parse("""
            {
              "dns": {"servers": [
                {"tag": "remote", "address": "https://dns.example.com/dns-query", "detour": "proxy"},
                {"tag": "local", "address": "local"},
                {"tag": "plain", "address": "8.8.8.8"}
              ]},
              "inbounds": [{"type": "tun", "tag": "tun-in", "sniff": true,
                            "inet4_address": ["172.19.0.1/30"], "gso": true}],
              "outbounds": [
                {"type": "vless", "tag": "proxy", "server": "a.example.com", "server_port": 443},
                {"type": "block", "tag": "block"},
                {"type": "dns", "tag": "dns-out"},
                {"type": "wireguard", "tag": "wg", "server": "1.2.3.4", "server_port": 51820,
                 "private_key": "priv", "peer_public_key": "pub", "reserved": [1, 2, 3]}
              ],
              "route": {"rules": [
                {"geoip": ["private"], "outbound": "direct"},
                {"domain_suffix": ["ads.example"], "outbound": "block"},
                {"protocol": "dns", "outbound": "dns-out"}
              ], "final": "proxy"},
              "services": [{"type": "ccm"}, {"type": "api", "secret": "x"}]
            }
        """))
        val servers = migrated["dns"]!!.jsonObject["servers"]!!.jsonArray
            .map { it.jsonObject }
        assertEquals("https", servers[0]["type"]!!.jsonPrimitive.content)
        assertEquals("dns.example.com", servers[0]["server"]!!.jsonPrimitive.content)
        assertEquals("local", servers[1]["type"]!!.jsonPrimitive.content)
        assertEquals("udp", servers[2]["type"]!!.jsonPrimitive.content)
        assertEquals("8.8.8.8", servers[2]["server"]!!.jsonPrimitive.content)

        val inbound = migrated["inbounds"]!!.jsonArray[0].jsonObject
        assertFalse("sniff" in inbound)
        assertFalse("gso" in inbound)
        assertTrue("address" in inbound)

        val outbounds = migrated["outbounds"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("vless"), outbounds.map { it["type"]!!.jsonPrimitive.content })
        val endpoint = migrated["endpoints"]!!.jsonArray[0].jsonObject
        assertEquals("wireguard", endpoint["type"]!!.jsonPrimitive.content)
        val peer = endpoint["peers"]!!.jsonArray[0].jsonObject
        assertEquals("pub", peer["public_key"]!!.jsonPrimitive.content)
        assertTrue("reserved" in peer)

        val rules = migrated["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, rules.size)
        assertEquals("reject", rules[0]["action"]!!.jsonPrimitive.content)
        assertEquals("hijack-dns", rules[1]["action"]!!.jsonPrimitive.content)

        val services = migrated["services"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("api"), services.map { it["type"]!!.jsonPrimitive.content })
    }

    @Test
    fun singBoxUnsupportedTypesFailClosed() {
        for (type in listOf("juicity", "mieru", "naive", "shadowsocksr")) {
            assertFailsWith<IllegalArgumentException> {
                SingBoxLegacy.migrate(parse(
                    """{"outbounds": [{"type": "$type", "tag": "x"}]}""",
                ))
            }
        }
        assertFailsWith<IllegalArgumentException> {
            SingBoxLegacy.migrate(parse(
                """{"endpoints": [{"type": "ikev2-client", "tag": "x"}]}""",
            ))
        }
    }

    @Test
    fun hysteriaLinkUsesCurrentFieldNames() {
        val outbound = SingBoxLinks.parse(
            "hysteria://example.com:443?auth=secret&recv_window_conn=100&recv_window=200" +
                "&disable_mtu_discovery=1#test",
        ).outbound
        val text = outbound.toString()
        assertTrue(text.contains("stream_receive_window"), text)
        assertTrue(text.contains("connection_receive_window"), text)
        assertTrue(text.contains("disable_path_mtu_discovery"), text)
        assertFalse(text.contains("recv_window"), text)
    }
}
