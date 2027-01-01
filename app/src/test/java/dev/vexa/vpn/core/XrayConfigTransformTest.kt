package dev.vexa.vpn.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class XrayConfigTransformTest {

    private var nextPort = 20000
    private fun allocate(): Int = nextPort++

    private fun parse(json: String): JsonObject =
        Json.parseToJsonElement(json) as JsonObject

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.objects(key: String): List<JsonObject> =
        (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    @Test
    fun autoselectBecomesBalancerWithCatchAll() {
        val config = """
            {"inbounds":[{"tag":"socks-in","listen":"127.0.0.1","port":10808,
                           "protocol":"socks","settings":{"auth":"noauth","udp":true}}],
             "outbounds":[
               {"tag":"proxy","protocol":"autoselect","settings":{
                  "outbounds":["proxy@0","proxy@1"],"probeURL":"https://example.com/204",
                  "activeInterval":"30s","initial":"proxy@1"}},
               {"tag":"proxy@0","protocol":"vless","settings":{}},
               {"tag":"proxy@1","protocol":"trojan","settings":{}},
               {"tag":"direct","protocol":"freedom","settings":{}}],
             "routing":{"domainStrategy":"AsIs","rules":[
               {"type":"field","ip":["geoip:private"],"outboundTag":"direct"},
               {"type":"field","domain":["geosite:ir"],"outboundTag":"proxy"}]}}
        """.trimIndent()
        val result = XrayConfigTransform.transform(config, ::allocate)
        val root = parse(result.configJson)
        assertEquals(10808, result.socksPort)
        assertTrue(result.sidecars.isEmpty())

        val outbounds = root.objects("outbounds")
        assertFalse(outbounds.any { it.str("protocol") == "autoselect" })
        assertEquals("proxy@0", outbounds.first().str("tag"))

        val routing = root["routing"] as JsonObject
        val balancers = routing.objects("balancers")
        assertEquals(1, balancers.size)
        assertEquals("bal:proxy", balancers.single().str("tag"))
        assertEquals("proxy@1", balancers.single().str("fallbackTag"))
        assertEquals(
            "leastPing",
            (balancers.single()["strategy"] as JsonObject).str("type"),
        )

        val rules = routing.objects("rules")
        // api rule first, user rules rewritten, catch-all last.
        assertEquals("api", rules.first().str("outboundTag"))
        assertTrue(rules.any { it.str("balancerTag") == "bal:proxy" && it.str("network") == null })
        val catchAll = rules.last()
        assertEquals("bal:proxy", catchAll.str("balancerTag"))
        assertEquals("tcp,udp", catchAll.str("network"))

        val observatory = root["observatory"] as JsonObject
        assertEquals("https://example.com/204", observatory.str("probeURL"))
        assertTrue(result.apiPort != null)
        assertEquals("api", (root["api"] as JsonObject).str("tag"))
    }

    @Test
    fun singboxOutboundBecomesSidecarWithDetour() {
        val config = """
            {"inbounds":[{"tag":"socks-in","listen":"127.0.0.1","port":10808,
                           "protocol":"socks","settings":{"auth":"noauth","udp":true}}],
             "outbounds":[
               {"tag":"proxy","protocol":"singbox",
                "settings":{"config":{"outbounds":[
                    {"type":"tuic","tag":"tuic-out","server":"example.com","server_port":443}]},
                  "use":"tuic-out","viaXray":true},
                "streamSettings":{"sockopt":{"dialerProxy":"chain-out"}}},
               {"tag":"chain-out","protocol":"socks","settings":{"servers":[
                    {"address":"127.0.0.1","port":10900}]}},
               {"tag":"direct","protocol":"freedom","settings":{}}],
             "routing":{"rules":[]}}
        """.trimIndent()
        val result = XrayConfigTransform.transform(config, ::allocate)
        val root = parse(result.configJson)

        assertEquals(1, result.sidecars.size)
        val sidecar = result.sidecars.single()
        assertEquals("proxy", sidecar.tag)
        val sidecarConfig = parse(sidecar.configJson)
        val sidecarOutbounds = sidecarConfig.objects("outbounds")
        val tuic = sidecarOutbounds.first { it.str("tag") == "tuic-out" }
        assertEquals("vexa-detour", tuic.str("detour"))
        assertTrue(sidecarOutbounds.any { it.str("tag") == "vexa-detour" })
        assertEquals(
            "tuic-out",
            (sidecarConfig["route"] as JsonObject).str("final"),
        )

        val proxy = root.objects("outbounds").first { it.str("tag") == "proxy" }
        assertEquals("socks", proxy.str("protocol"))
        // Flat settings: Xray 26.12.22 removed settings.servers.
        val proxySettings = proxy["settings"] as JsonObject
        assertFalse("servers" in proxySettings)
        assertEquals("127.0.0.1", proxySettings.str("address"))
        assertTrue(proxySettings["port"] != null)
        val chainOut = root.objects("outbounds").first { it.str("tag") == "chain-out" }
        val chainSettings = chainOut["settings"] as JsonObject
        assertFalse("servers" in chainSettings)
        assertEquals("127.0.0.1", chainSettings.str("address"))
        val dialInbound = root.objects("inbounds")
            .first { it.str("tag") == "sb-dial-proxy" }
        assertTrue(dialInbound["port"] != null)
        val rules = (root["routing"] as JsonObject).objects("rules")
        assertTrue(rules.any {
            it.str("outboundTag") == "chain-out" &&
                (it["inboundTag"] as JsonArray).any { tag ->
                    (tag as JsonPrimitive).contentOrNull == "sb-dial-proxy"
                }
        })
    }

    @Test
    fun dialerThroughAutoselectGroupFailsClosed() {
        val config = """
            {"outbounds":[
               {"tag":"proxy","protocol":"vless","settings":{},
                "streamSettings":{"sockopt":{"dialerProxy":"group"}}},
               {"tag":"group","protocol":"autoselect","settings":{"outbounds":["proxy@0"]}},
               {"tag":"proxy@0","protocol":"trojan","settings":{}}],
             "routing":{"rules":[]}}
        """.trimIndent()
        try {
            XrayConfigTransform.transform(config, ::allocate)
            fail("expected fail-closed rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("autoselect group"))
        }
    }

    @Test
    fun probeConfigGetsSocksInboundAndNoApi() {
        val config = """
            {"inbounds":[],
             "outbounds":[{"tag":"proxy","protocol":"vless","settings":{}}],
             "routing":{"rules":[]}}
        """.trimIndent()
        val result = XrayConfigTransform.transform(
            config, ::allocate, withStatsApi = false, ensureSocksInbound = true,
        )
        assertTrue(result.socksPort != null)
        assertEquals(null, result.apiPort)
        val root = parse(result.configJson)
        assertTrue(root.objects("inbounds").any { it.str("tag") == "vexa-probe-in" })
    }

    @Test
    fun statsQueryParsesToDelta() {
        val output = """
            {"stat":[
              {"name":"outbound>>>proxy>>>traffic>>>uplink","value":"100"},
              {"name":"outbound>>>proxy>>>traffic>>>downlink","value":"250"},
              {"name":"outbound>>>direct>>>traffic>>>downlink","value":"9999"},
              {"name":"inbound>>>socks-in>>>traffic>>>downlink","value":"5"}]}
        """.trimIndent()
        assertEquals(250L to 100L, XrayProcessCore.trafficDeltaOfStatsQuery(output))
        assertEquals(0L to 0L, XrayProcessCore.trafficDeltaOfStatsQuery("not json"))
    }

    @Test
    fun singBoxTranslateDropsTunAndUnscopesRules() {
        val config = """
            {"inbounds":[
               {"type":"tun","tag":"vexa-tun","address":["172.19.0.1/30"],"auto_route":true},
               {"type":"mixed","tag":"vexa-local","listen":"127.0.0.1","listen_port":10808}],
             "outbounds":[{"type":"direct","tag":"direct"}],
             "route":{"auto_detect_interface":true,"rules":[
               {"inbound":["vexa-tun"],"protocol":"dns","action":"hijack-dns"},
               {"inbound":["vexa-tun","vexa-local"],"domain":["example.com"],"outbound":"direct"}],
               "final":"direct"}}
        """.trimIndent()
        val (translated, port) = SingBoxEngine.translate(config) { 23456 }
        assertEquals(10808, port)
        val root = parse(translated)
        assertFalse(root.objects("inbounds").any { it.str("type") == "tun" })
        val route = root["route"] as JsonObject
        assertFalse(route.containsKey("auto_detect_interface"))
        val rules = route.objects("rules")
        assertFalse(rules[0].containsKey("inbound"))
        assertEquals(
            listOf("vexa-local"),
            (rules[1]["inbound"] as JsonArray)
                .map { (it as JsonPrimitive).contentOrNull },
        )
    }

    @Test
    fun legacyNestedOutboundsAreFlattened() {
        val config = """
            {"outbounds":[
               {"tag":"proxy","protocol":"vless","settings":{"vnext":[
                    {"address":"vl.example.com","port":8443,"users":[
                        {"id":"11111111-2222-3333-4444-555555555555",
                         "encryption":"none","level":8}]}]}},
               {"tag":"direct","protocol":"freedom","settings":{}}],
             "routing":{"rules":[]}}
        """.trimIndent()
        val result = XrayConfigTransform.transform(config, ::allocate)
        val root = parse(result.configJson)
        val proxy = root.objects("outbounds").first { it.str("tag") == "proxy" }
        val settings = proxy["settings"] as JsonObject
        assertFalse("vnext" in settings)
        assertEquals("vl.example.com", settings.str("address"))
        assertEquals("11111111-2222-3333-4444-555555555555", settings.str("id"))
    }

    private fun sidecarOf(fragment: String, logLevel: String? = null): JsonObject {
        val log = if (logLevel == null) "" else ""","log":{"logLevel":"$logLevel"}"""
        val config = """
            {"outbounds":[
               {"tag":"proxy","protocol":"singbox",
                "settings":{"config":$fragment,"use":"out","viaXray":true}},
               {"tag":"direct","protocol":"freedom","settings":{}}],
             "routing":{"rules":[]}$log}
        """.trimIndent()
        val result = XrayConfigTransform.transform(config, ::allocate)
        return parse(result.sidecars.single().configJson)
    }

    private fun dnsServers(sidecar: JsonObject): List<JsonObject> =
        (sidecar["dns"] as JsonObject).objects("servers")

    // v28: a fragment with no dns section made the sidecar use
    // the system resolver ([::1]:53, refused). Inject resolvers
    // detoured through the entry outbound, never direct/local.
    @Test
    fun sidecarWithoutDnsGetsDetouredResolversAndWarnLog() {
        val sidecar = sidecarOf(
            """{"outbounds":[{"type":"vless","tag":"out","server":"203.0.113.9","server_port":443}]}""",
        )
        val servers = dnsServers(sidecar)
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), servers.map { it.str("server") })
        assertTrue(servers.all { it.str("detour") == "out" && it.str("type") == "udp" })
        assertEquals("vexa-dns", (sidecar["dns"] as JsonObject).str("final"))
        assertEquals("vexa-dns", (sidecar["route"] as JsonObject).str("default_domain_resolver"))
        assertEquals("warn", (sidecar["log"] as JsonObject).str("level"))
    }

    // v29: sing-box's default DNS timeout (10s) outlived the
    // probe's socket budget, so one lost UDP reply read as a dead
    // server. Injected/patched sections get a 4s bound and an
    // explicit strategy; the author's own values stand.
    @Test
    fun sidecarDnsGetsBoundedTimeoutAndStrategy() {
        val injected = sidecarOf(
            """{"outbounds":[{"type":"vless","tag":"out","server":"203.0.113.9","server_port":443}]}""",
        )
        assertEquals("4s", (injected["dns"] as JsonObject).str("timeout"))
        assertEquals("prefer_ipv4", (injected["dns"] as JsonObject).str("strategy"))

        val patched = sidecarOf(
            """{"dns":{"servers":[{"type":"udp","tag":"tun","server":"10.2.0.1"}],"final":"tun"},
                "endpoints":[{"type":"wireguard","tag":"out","address":["10.2.0.2/32"],
                              "private_key":"x","peers":[]}]}""",
        )
        assertEquals("4s", (patched["dns"] as JsonObject).str("timeout"))
        assertEquals("prefer_ipv4", (patched["dns"] as JsonObject).str("strategy"))

        val authors = sidecarOf(
            """{"dns":{"servers":[{"type":"udp","tag":"tun","server":"10.2.0.1"}],
                        "final":"tun","timeout":"7s","strategy":"ipv4_only"},
                "endpoints":[{"type":"wireguard","tag":"out","address":["10.2.0.2/32"],
                              "private_key":"x","peers":[]}]}""",
        )
        assertEquals("7s", (authors["dns"] as JsonObject).str("timeout"))
        assertEquals("ipv4_only", (authors["dns"] as JsonObject).str("strategy"))
    }

    @Test
    fun sidecarWithOnlyLocalDnsGetsDetouredResolvers() {
        val sidecar = sidecarOf(
            """{"dns":{"servers":[{"type":"local","tag":"local"}],"final":"local"},
                "outbounds":[{"type":"vless","tag":"out","server":"203.0.113.9","server_port":443}]}""",
        )
        val servers = dnsServers(sidecar)
        assertTrue(servers.none { it.str("type") == "local" })
        assertTrue(servers.all { it.str("detour") == "out" })
    }

    @Test
    fun sidecarPrivateDnsServerGainsEntryDetour() {
        val sidecar = sidecarOf(
            """{"dns":{"servers":[{"type":"udp","tag":"tun","server":"10.2.0.1"}],"final":"tun"},
                "endpoints":[{"type":"wireguard","tag":"out","address":["10.2.0.2/32"],
                              "private_key":"x","peers":[]}]}""",
        )
        assertEquals("out", dnsServers(sidecar).single().str("detour"))
        assertEquals("tun", (sidecar["dns"] as JsonObject).str("final"))
    }

    @Test
    fun sidecarPublicDnsDetouredWhenChainIsAllIp() {
        val sidecar = sidecarOf(
            """{"dns":{"servers":[{"type":"udp","tag":"pub","server":"9.9.9.9"}]},
                "outbounds":[{"type":"vless","tag":"out","server":"203.0.113.9","server_port":443}]}""",
        )
        assertEquals("out", dnsServers(sidecar).single().str("detour"))
    }

    // Bootstrap: the entry dials a domain, so its DNS must stay
    // reachable without the entry; leave the author's resolver.
    @Test
    fun sidecarPublicDnsLeftAloneWhenChainDialsDomain() {
        val sidecar = sidecarOf(
            """{"dns":{"servers":[{"type":"udp","tag":"pub","server":"9.9.9.9"}]},
                "outbounds":[{"type":"vless","tag":"out","server":"example.com","server_port":443}]}""",
        )
        assertEquals(null, dnsServers(sidecar).single().str("detour"))
    }

    @Test
    fun sidecarLogLevelFollowsUserSettingAndFragmentChoiceWins() {
        val fragment =
            """{"outbounds":[{"type":"vless","tag":"out","server":"203.0.113.9","server_port":443}]}"""
        assertEquals("debug", (sidecarOf(fragment, "debug")["log"] as JsonObject).str("level"))
        assertEquals("error", (sidecarOf(fragment, "error")["log"] as JsonObject).str("level"))
        val disabled = sidecarOf(fragment, "none")["log"] as JsonObject
        assertEquals("true", (disabled["disabled"] as JsonPrimitive).content)
        val own = sidecarOf(
            """{"log":{"level":"info"},
                "outbounds":[{"type":"vless","tag":"out","server":"203.0.113.9","server_port":443}]}""",
            "debug",
        )
        assertEquals("info", (own["log"] as JsonObject).str("level"))
    }

    @Test
    fun probeLogLevelOverrideCapsXrayAndSidecar() {
        val config = """
            {"log":{"logLevel":"debug"},
             "outbounds":[
               {"tag":"proxy","protocol":"singbox",
                "settings":{"config":{"outbounds":[
                    {"type":"vless","tag":"out","server":"203.0.113.9","server_port":443}]},
                  "use":"out","viaXray":true}}],
             "routing":{"rules":[]}}
        """.trimIndent()
        val result = XrayConfigTransform.transform(
            config, ::allocate, logLevelOverride = "warning",
        )
        val root = parse(result.configJson)
        assertEquals("warning", (root["log"] as JsonObject).str("logLevel"))
        val sidecar = parse(result.sidecars.single().configJson)
        assertEquals("warn", (sidecar["log"] as JsonObject).str("level"))
    }

    // Socket-token phase A: inbounds the transform creates
    // (probe, sidecar, detour) demand the internal token, and a
    // loopback inbound carried in without accounts is secured
    // or refused — never started open.

    @Test
    fun probeInboundDemandsInternalToken() {
        val config = """
            {"outbounds":[{"tag":"proxy","protocol":"vless","settings":{}}]}
        """.trimIndent()
        val result = XrayConfigTransform.transform(
            config, ::allocate, withStatsApi = false, ensureSocksInbound = true,
        )
        val probe = parse(result.configJson).objects("inbounds")
            .first { it.str("tag") == "vexa-probe-in" }
        val settings = probe["settings"] as JsonObject
        assertEquals("password", settings.str("auth"))
        val account = settings.objects("accounts").single()
        assertEquals(result.internalAuth.user, account.str("user"))
        assertEquals(result.internalAuth.pass, account.str("pass"))
    }

    @Test
    fun carriedLoopbackInboundIsSecuredAndOpenFrontScoped() {
        val config = """
            {"inbounds":[
               {"tag":"socks-in","listen":"127.0.0.1","port":10808,
                "protocol":"socks","settings":{"auth":"noauth"}},
               {"tag":"extra","listen":"127.0.0.1","port":41000,
                "protocol":"socks","settings":{"auth":"noauth"}}],
             "outbounds":[{"tag":"proxy","protocol":"vless","settings":{}}]}
        """.trimIndent()
        val secured = XrayConfigTransform.transform(config, ::allocate)
        assertFalse("noauth" in secured.configJson)
        // Deliberate open proxy-only front: only it stays open.
        val open = XrayConfigTransform.transform(
            config, ::allocate, openInboundPort = 10808,
        )
        val inbounds = parse(open.configJson).objects("inbounds")
        val front = inbounds.first { it.str("tag") == "socks-in" }
        assertEquals(
            "noauth",
            (front["settings"] as JsonObject).str("auth"),
        )
        val extra = inbounds.first { it.str("tag") == "extra" }
        assertEquals(
            "password",
            (extra["settings"] as JsonObject).str("auth"),
        )
    }

    @Test
    fun unsecurableLoopbackInboundFailsClosed() {
        val config = """
            {"inbounds":[{"tag":"api-in","listen":"127.0.0.1","port":41001,
                           "protocol":"dokodemo-door","settings":{}}],
             "outbounds":[{"tag":"proxy","protocol":"vless","settings":{}}]}
        """.trimIndent()
        try {
            XrayConfigTransform.transform(config, ::allocate)
            fail("loopback dokodemo-door must not start open")
        } catch (expected: IllegalArgumentException) {
            // fail closed
        }
    }

    @Test
    fun sidecarAndDetourDemandInternalToken() {
        val config = """
            {"inbounds":[{"tag":"socks-in","listen":"127.0.0.1","port":10808,
                           "protocol":"socks","settings":{"auth":"password",
                           "accounts":[{"user":"front","pass":"frontpass"}]}}],
             "outbounds":[
               {"tag":"proxy","protocol":"singbox",
                "settings":{"config":{"outbounds":[
                    {"type":"vless","tag":"out","server":"203.0.113.9","server_port":443}]},
                  "use":"out"}},
               {"tag":"direct","protocol":"freedom","settings":{}}]}
        """.trimIndent()
        val result = XrayConfigTransform.transform(config, ::allocate)
        val sidecar = parse(result.sidecars.single().configJson)
        val inbound = sidecar.objects("inbounds").single()
        val user = inbound.objects("users").single()
        assertEquals(result.internalAuth.user, user.str("username"))
        assertEquals(result.internalAuth.pass, user.str("password"))
        // Xray's outbound to the sidecar presents the token.
        val root = parse(result.configJson)
        val proxy = root.objects("outbounds").first { it.str("tag") == "proxy" }
        val settings = proxy["settings"] as JsonObject
        assertEquals(result.internalAuth.user, settings.str("user"))
        assertEquals(result.internalAuth.pass, settings.str("pass"))
        // Front accounts are the service's pair, untouched.
        assertTrue("frontpass" in result.configJson)
    }
}
