package dev.vexa.vpn.domain.config

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * HTTPS proxy transport (Windscribe / Proton extension exits):
 * parsing, server picking, meta round-trips and the HTTP+TLS
 * outbound shape. Fixtures are synthetic — the live credential
 * shapes still need a real account test.
 */
@OptIn(ExperimentalEncodingApi::class)
class HttpsProxyTransportTest {

    // ── Windscribe ───────────────────────────────────────────────────

    @Test
    fun windscribeFirefoxListParsesNestedHosts() {
        val body = """
            {"data":[
              {"name":"Germany","country_code":"DE","groups":[
                {"city":"Frankfurt","nick":"Castle","hosts":[
                  {"hostname":"de-fra-001.windscribe.com"},
                  {"hostname":"de-fra-002.windscribe.com"}]}]},
              {"name":"Turkey","country_code":"TR","groups":[
                {"city":"Istanbul","nick":"Galata","hosts":[
                  {"hostname":"tr-ist-001.windscribe.com"},
                  {"hostname":"tr-ist-001.windscribe.com"},
                  {"hostname":"10.10.34.1"},
                  {"hostname":"not a host"}]}]}
            ]}
        """.trimIndent()
        val hosts = WindscribeApi.parseFirefoxServerList(body)
        assertEquals(3, hosts.size)
        // Nearest-first ordering: TR before DE.
        assertEquals("tr-ist-001.windscribe.com", hosts[0].hostname)
        assertEquals("TR", hosts[0].countryCode)
        assertEquals("Istanbul", hosts[0].city)
        assertEquals("Galata", hosts[0].nick)
        assertEquals("DE", hosts[1].countryCode)
    }

    @Test
    fun windscribeFirefoxListRejectsGarbage() {
        assertTrue(WindscribeApi.parseFirefoxServerList("not json").isEmpty())
        assertTrue(WindscribeApi.parseFirefoxServerList("{}").isEmpty())
    }

    @Test
    fun windscribeCredentialDecodesBase64() {
        val data = Json.parseToJsonElement(
            """{"username":"${Base64.encode("proxy-user".encodeToByteArray())}",""" +
                """"password":"${Base64.encode("s3cret!".encodeToByteArray())}"}""",
        ) as JsonObject
        assertEquals("proxy-user" to "s3cret!", WindscribeApi.parseProxyCredential(data))
    }

    @Test
    fun windscribeCredentialAcceptsRawAndNested() {
        val nested = Json.parseToJsonElement(
            """{"credentials":{"username":"u1","password":"p@ss word"}}""",
        ) as JsonObject
        assertEquals("u1" to "p@ss word", WindscribeApi.parseProxyCredential(nested))
        assertNull(
            WindscribeApi.parseProxyCredential(
                Json.parseToJsonElement("""{"username":"only"}""") as JsonObject,
            ),
        )
    }

    @Test
    fun windscribeMetaHttpsRoundTrip() {
        val meta = WindscribeMeta(
            username = "mosi",
            premium = false,
            city = "Istanbul",
            hostname = "tr-ist-001.windscribe.com",
            overAether = false,
            protocol = WindscribeMeta.PROTOCOL_HTTPS,
            httpsProxy = true,
        )
        val parsed = WindscribeMeta.parse(meta.encode())
        assertEquals(meta, parsed)
        assertEquals(WindscribeMeta.MODE_HTTPS, parsed?.mode)
        assertFalse(parsed!!.overAether)
        // Legacy direct/aether notes still parse as before.
        val legacy = WindscribeMeta.parse("windscribe|mosi|free|Istanbul|host|aether|WireGuard")
        assertTrue(legacy!!.overAether)
        assertFalse(legacy.httpsProxy)
    }

    @Test
    fun windscribeHttpsEntryIsHttpTlsOn443() {
        val entries = WindscribeApi.httpsEntries(
            listOf(WindscribeProxyHost("TR", "Istanbul", "Galata", "tr-ist-001.windscribe.com")),
            "proxy-user",
            "s3cret",
        )
        val config = entries.single().wg!!
        assertEquals(Protocol.HTTP, config.protocol)
        assertEquals(443, config.port)
        assertEquals("tr-ist-001.windscribe.com", config.address)
        assertEquals("tls", config.tls.security)
        assertEquals("tr-ist-001.windscribe.com", config.tls.sni)
        assertEquals(WindscribeMeta.PROTOCOL_HTTPS, entries.single().protocol)
        assertFalse(config.protocol.carriesUdp)
    }

    // ── Proton ───────────────────────────────────────────────────────

    private fun logicals(): JsonObject = Json.parseToJsonElement(
        """
        {"LogicalServers":[
          {"Name":"NL-FREE#1","ExitCountry":"NL","City":"Amsterdam","Tier":0,
           "Features":0,"Status":1,"Score":1.0,
           "Servers":[{"Domain":"node-nl-01.protonvpn.net","Label":"3",
                       "EntryIP":"1.2.3.4","X25519PublicKey":"k","Status":1}]},
          {"Name":"CH-PLUS#1","ExitCountry":"CH","City":"Zurich","Tier":2,
           "Features":0,"Status":1,"Score":2.0,
           "Servers":[{"Domain":"node-ch-01.protonvpn.net","Label":"",
                       "EntryIP":"1.2.3.5","X25519PublicKey":"k","Status":1}]},
          {"Name":"US-TIER3#1","ExitCountry":"US","City":"NYC","Tier":3,
           "Features":0,"Status":1,"Score":0.5,
           "Servers":[{"Domain":"node-us-01.protonvpn.net","Label":"1",
                       "EntryIP":"1.2.3.6","X25519PublicKey":"k","Status":1}]},
          {"Name":"SE-SECURE#1","ExitCountry":"SE","City":"Stockholm","Tier":2,
           "Features":1,"Status":1,"Score":0.6,
           "Servers":[{"Domain":"node-se-01.protonvpn.net","Label":"1",
                       "EntryIP":"1.2.3.7","X25519PublicKey":"k","Status":1}]},
          {"Name":"IS-TOR#1","ExitCountry":"IS","City":"Reykjavik","Tier":2,
           "Features":2,"Status":1,"Score":0.7,
           "Servers":[{"Domain":"node-is-01.protonvpn.net","Label":"1",
                       "EntryIP":"1.2.3.8","X25519PublicKey":"k","Status":1}]},
          {"Name":"RO-RESTRICTED#1","ExitCountry":"RO","City":"Bucharest","Tier":0,
           "Features":32,"Status":1,"Score":0.8,
           "Servers":[{"Domain":"node-ro-01.protonvpn.net","Label":"1",
                       "EntryIP":"1.2.3.9","X25519PublicKey":"k","Status":1}]},
          {"Name":"DE-NODOMAIN#1","ExitCountry":"DE","City":"Berlin","Tier":0,
           "Features":0,"Status":1,"Score":0.9,
           "Servers":[{"Domain":"","Label":"1",
                       "EntryIP":"1.2.3.10","X25519PublicKey":"k","Status":1}]}
        ]}
        """.trimIndent(),
    ) as JsonObject

    @Test
    fun protonProxyPickCapsTierExcludesFeaturesAndSetsPort() {
        // Even a tier-3 plan only gets tier<=2 browser exits.
        val picks = ProtonApi.pick(logicals(), maxTier = 3, proxy = true)
        val names = picks.map { it.name }
        assertEquals(listOf("NL-FREE#1", "CH-PLUS#1"), names)
        assertEquals("node-nl-01.protonvpn.net", picks[0].domain)
        assertEquals(4446, picks[0].port)
        assertEquals(4443, picks[1].port)
    }

    @Test
    fun protonProxyPickRespectsPlanTier() {
        val picks = ProtonApi.pick(logicals(), maxTier = 0, proxy = true)
        assertEquals(listOf("NL-FREE#1"), picks.map { it.name })
    }

    @Test
    fun protonWireGuardPickUnchangedByProxyRules() {
        // Restricted (32) and no-domain machines stay usable for WG;
        // tier 3 needs a tier-3 plan.
        val picks = ProtonApi.pick(logicals(), maxTier = 3, proxy = false)
        val names = picks.map { it.name }
        assertTrue("US-TIER3#1" in names)
        assertTrue("RO-RESTRICTED#1" in names)
        assertTrue("DE-NODOMAIN#1" in names)
        assertFalse("SE-SECURE#1" in names)
        assertFalse("IS-TOR#1" in names)
    }

    @Test
    fun protonBrowserCredentialShapes() {
        val top = Json.parseToJsonElement(
            """{"Code":1000,"Username":"bu","Password":"bp"}""",
        ) as JsonObject
        assertEquals("bu" to "bp", ProtonApi.parseBrowserCredential(top))
        val nested = Json.parseToJsonElement(
            """{"Code":1000,"Token":{"username":"nu","password":"np"}}""",
        ) as JsonObject
        assertEquals("nu" to "np", ProtonApi.parseBrowserCredential(nested))
        val none = Json.parseToJsonElement("""{"Code":1000,"Token":"abc"}""") as JsonObject
        assertNull(ProtonApi.parseBrowserCredential(none))
    }

    @Test
    fun protonMetaHttpsRoundTrip() {
        val note = ProtonMeta.encode("node-nl-01.protonvpn.net", ProtonMeta.MODE_HTTPS)
        assertEquals(ProtonMeta.MODE_HTTPS, ProtonMeta.modeOf(note))
        assertEquals("node-nl-01.protonvpn.net" to false, ProtonMeta.parse(note))
        assertEquals(
            ProtonMeta.MODE_AETHER,
            ProtonMeta.modeOf(ProtonMeta.encode("1.2.3.4", overAether = true)),
        )
        assertEquals(
            ProtonMeta.MODE_DIRECT,
            ProtonMeta.modeOf(ProtonMeta.encode("1.2.3.4", overAether = false)),
        )
    }

    // ── Outbound shape / fail-closed UDP ─────────────────────────────

    @Test
    fun httpsProxyLinkRoundTripKeepsTlsAndCredential() {
        val config = ServerConfig(
            protocol = Protocol.HTTP,
            remark = "Proton NL-FREE#1 · HTTPS",
            address = "node-nl-01.protonvpn.net",
            port = 4446,
            username = "browser-user",
            userId = "browser-pass",
            tls = SecurityConfig(security = "tls", sni = "node-nl-01.protonvpn.net"),
        )
        val parsed = ConfigParser.parse(ShareLink.build(config))
        assertEquals(Protocol.HTTP, parsed.protocol)
        assertEquals("node-nl-01.protonvpn.net", parsed.address)
        assertEquals(4446, parsed.port)
        assertEquals("browser-user", parsed.username)
        assertEquals("browser-pass", parsed.userId)
        assertEquals("tls", parsed.tls.security)
        assertEquals("node-nl-01.protonvpn.net", parsed.tls.sni)
    }

    @Test
    fun httpTlsOutboundJsonAndUdpBlocked() {
        val config = ServerConfig(
            protocol = Protocol.HTTP,
            remark = "Windscribe TR · HTTPS",
            address = "tr-ist-001.windscribe.com",
            port = 443,
            username = "proxy-user",
            userId = "s3cret",
            tls = SecurityConfig(security = "tls", sni = "tr-ist-001.windscribe.com"),
        )
        val json = XrayJsonBuilder.build(config)
        assertTrue(json.contains(""""protocol": "http""""))
        assertTrue(json.contains(""""address": "tr-ist-001.windscribe.com""""))
        assertTrue(json.contains(""""user": "proxy-user""""))
        assertTrue(json.contains(""""pass": "s3cret""""))
        assertTrue(json.contains(""""security": "tls""""))
        assertTrue(json.contains(""""serverName": "tr-ist-001.windscribe.com""""))
        // UDP fails closed: explicit block rule, never direct.
        val root = Json.parseToJsonElement(json) as JsonObject
        val rules = ((root["routing"] as JsonObject)["rules"] as kotlinx.serialization.json.JsonArray)
            .map { it as JsonObject }
        assertTrue(
            rules.any {
                (it["network"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "udp" &&
                    (it["outboundTag"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "block"
            },
        )
    }

    @Test
    fun subscriptionModeDerivesFromLegacyFlag() {
        val legacy = Subscription(
            id = "1", name = "Proton VPN", url = "proton://account",
            kind = Subscription.KIND_PROTON, windscribeOverAether = true,
        )
        assertEquals(Subscription.MODE_AETHER, legacy.accountMode)
        // Legacy HTTPS-proxy installs convert back to WireGuard:
        // over Aether when the flag is on, direct otherwise.
        val https = legacy.copy(accountTransport = Subscription.MODE_HTTPS)
        assertEquals(Subscription.MODE_AETHER, https.accountMode)
        val httpsDirect = https.copy(windscribeOverAether = false)
        assertEquals(Subscription.MODE_DIRECT, httpsDirect.accountMode)
        val direct = legacy.copy(windscribeOverAether = false)
        assertEquals(Subscription.MODE_DIRECT, direct.accountMode)
    }
}
