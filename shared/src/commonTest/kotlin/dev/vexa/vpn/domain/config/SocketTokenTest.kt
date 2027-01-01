package dev.vexa.vpn.domain.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Socket-token phase A: internal hops always authenticate,
 * secure* fail closed on every loopback inbound, and the one
 * deliberate open front is scoped to itself.
 */
class SocketTokenTest {

    private val token = LocalProxyAuth.Credentials("i-token", "s3cret-token")

    // ---- secureXray fail-closed matrix ----

    @Test
    fun secureXraySecuresEveryLoopbackInbound() {
        val json = """{"inbounds":[
            {"tag":"socks-in","protocol":"socks","listen":"127.0.0.1","port":10808,
             "settings":{"auth":"noauth"}},
            {"tag":"extra","protocol":"mixed","listen":"127.0.0.1","port":41000,
             "settings":{"auth":"noauth"}},
            {"tag":"web","protocol":"http","port":41001}
        ],"outbounds":[{"tag":"proxy","protocol":"freedom"}]}"""
        val out = LocalProxyAuth.secureXray(json, token)!!
        assertFalse("noauth" in out)
        assertEquals(3, out.split("s3cret-token").size - 1)
        // Listen-less inbound forced onto loopback, not all interfaces.
        assertEquals(3, out.split("\"listen\":\"127.0.0.1\"").size - 1)
    }

    @Test
    fun secureXrayPreservesAuthenticatedEgressAndLan() {
        val json = """{"inbounds":[
            {"tag":"egress","protocol":"socks","listen":"127.0.0.1","port":41002,
             "settings":{"auth":"password","accounts":[{"user":"eg","pass":"egpass"}]}},
            {"tag":"lan","protocol":"socks","listen":"192.168.1.5","port":10880,
             "settings":{"auth":"noauth"}},
            {"tag":"tun-in","protocol":"tun","port":0}
        ]}"""
        val out = LocalProxyAuth.secureXray(json, token)!!
        assertTrue("egpass" in out)
        assertFalse("s3cret-token" in out)
    }

    @Test
    fun secureXrayFailsClosedOnUnsecurableShapes() {
        // Unparseable / shapeless.
        assertNull(LocalProxyAuth.secureXray("not json", token))
        assertNull(LocalProxyAuth.secureXray("{}", token))
        assertNull(LocalProxyAuth.secureXray("""{"inbounds":[]}""", token))
        assertNull(LocalProxyAuth.secureXray("""{"inbounds":[42]}""", token))
        assertNull(
            LocalProxyAuth.secureXray(
                """{"inbounds":[{"listen":"127.0.0.1","port":1080}]}""", token,
            ),
        )
        // Loopback inbound of a protocol with no accounts.
        assertNull(
            LocalProxyAuth.secureXray(
                """{"inbounds":[{"protocol":"dokodemo-door","listen":"127.0.0.1","port":1080}]}""",
                token,
            ),
        )
    }

    @Test
    fun secureXrayStripsImportedApiAndMetrics() {
        val json = """{"api":{"tag":"api"},"metrics":{"tag":"metrics"},
            "inbounds":[{"tag":"socks-in","protocol":"socks","listen":"127.0.0.1","port":10808}]}"""
        val out = LocalProxyAuth.secureXray(json, token)!!
        assertFalse("\"api\"" in out)
        assertFalse("\"metrics\"" in out)
    }

    @Test
    fun secureXrayOpenPortScopesToFrontAndHttpTwinOnly() {
        val json = """{"inbounds":[
            {"tag":"socks-in","protocol":"socks","listen":"127.0.0.1","port":10808,
             "settings":{"auth":"noauth"}},
            {"tag":"http-in","protocol":"http","listen":"127.0.0.1","port":10809},
            {"tag":"extra","protocol":"socks","listen":"127.0.0.1","port":41003,
             "settings":{"auth":"noauth"}}
        ]}"""
        val out = LocalProxyAuth.secureXray(json, token, openPort = 10808)!!
        // Only the extra inbound took the token.
        assertEquals(1, out.split("s3cret-token").size - 1)
    }

    // ---- secureSingBox fail-closed matrix ----

    @Test
    fun secureSingBoxSecuresEveryLoopbackInboundAndClash() {
        val json = """{"inbounds":[
            {"type":"mixed","tag":"vexa-local","listen":"127.0.0.1","listen_port":10808},
            {"type":"socks","tag":"extra","listen_port":41004},
            {"type":"tun","tag":"tun-in"}
        ],"experimental":{"clash_api":{"external_controller":"127.0.0.1:41005"}}}"""
        val out = LocalProxyAuth.secureSingBox(json, token)!!
        assertEquals(2, out.split("\"username\":\"i-token\"").size - 1)
        assertTrue("\"secret\":\"s3cret-token\"" in out)
        assertEquals(2, out.split("\"listen\":\"127.0.0.1\"").size - 1)
    }

    @Test
    fun secureSingBoxPreservesExistingUsersAndSecret() {
        val json = """{"inbounds":[
            {"type":"mixed","tag":"in","listen":"127.0.0.1","listen_port":10808,
             "users":[{"username":"mine","password":"minepass"}]}
        ],"experimental":{"clash_api":{"external_controller":"127.0.0.1:41005","secret":"keepme"}}}"""
        val out = LocalProxyAuth.secureSingBox(json, token)!!
        assertTrue("minepass" in out)
        assertTrue("keepme" in out)
        assertFalse("s3cret-token" in out)
    }

    @Test
    fun secureSingBoxFailsClosedOnUnsecurableShapes() {
        assertNull(LocalProxyAuth.secureSingBox("not json", token))
        assertNull(LocalProxyAuth.secureSingBox("{}", token))
        assertNull(LocalProxyAuth.secureSingBox("""{"inbounds":[]}""", token))
        assertNull(
            LocalProxyAuth.secureSingBox(
                """{"inbounds":[{"type":"direct","listen":"127.0.0.1","listen_port":1080}]}""",
                token,
            ),
        )
    }

    // ---- internal token lifecycle ----

    @Test
    fun internalTokenFreshBeginEnsureEndAndPortRegistry() {
        val a = InternalSocketAuth.fresh()
        val b = InternalSocketAuth.fresh()
        assertNotEquals(a.pass, b.pass)
        assertTrue(a.user.startsWith("i"))
        // fresh() does not install.
        InternalSocketAuth.end()
        assertNull(InternalSocketAuth.current)
        val begun = InternalSocketAuth.begin()
        assertEquals(begun, InternalSocketAuth.ensure())
        InternalSocketAuth.registerPort(41006, a)
        assertEquals(a, InternalSocketAuth.forPort(41006))
        InternalSocketAuth.unregisterPort(41006)
        assertNull(InternalSocketAuth.forPort(41006))
        InternalSocketAuth.end()
        assertNull(InternalSocketAuth.current)
        assertNotNull(InternalSocketAuth.ensure())
        InternalSocketAuth.end()
    }

    // ---- SOCKS5 server auth: no downgrade ----

    @Test
    fun socks5ServerAuthNeverSelectsNoAuth() {
        assertEquals(
            Socks5ServerAuth.METHOD_USER_PASS,
            Socks5ServerAuth.selectMethod(byteArrayOf(0, 2)),
        )
        assertEquals(
            Socks5ServerAuth.METHOD_NONE_ACCEPTABLE,
            Socks5ServerAuth.selectMethod(byteArrayOf(0)),
        )
        assertEquals(
            Socks5ServerAuth.METHOD_NONE_ACCEPTABLE,
            Socks5ServerAuth.selectMethod(byteArrayOf()),
        )
        assertTrue(Socks5ServerAuth.verify("i-token", "s3cret-token", token))
        assertFalse(Socks5ServerAuth.verify("i-token", "wrong", token))
        assertFalse(Socks5ServerAuth.verify("", "", token))
    }

    // ---- dialers present the token ----

    @Test
    fun engineFrontAndCarrierOutboundsPresentToken() {
        val front = XrayJsonBuilder.buildEngineFront(
            XrayJsonBuilder.EngineFront(port = 41007, auth = token),
            socksPort = 10808,
            options = XrayJsonBuilder.BuildOptions(),
        )
        assertTrue("\"user\": \"i-token\"" in front)
        assertTrue("\"pass\": \"s3cret-token\"" in front)

        val inner = """{"inbounds":[],"outbounds":[
            {"tag":"proxy","protocol":"vless","settings":{"address":"203.0.113.9","port":443}},
            {"tag":"direct","protocol":"freedom","settings":{}}],
            "routing":{"rules":[]}}"""
        val patched = XrayJsonBuilder.withCarrierProxy(inner, 41008, token)
        assertTrue("\"user\": \"i-token\"" in patched)
        assertTrue("\"pass\": \"s3cret-token\"" in patched)
    }

    @Test
    fun psiphonUpstreamUrlCarriesTokenUserinfo() {
        val config = PsiphonConfigBuilder.build(
            profile = PsiphonProfile(),
            dataDirPath = "/tmp/psiphon",
            socksPort = 41009,
            httpPort = 41010,
        )
        val patched = PsiphonConfigBuilder.withUpstreamProxy(config, 41011, token)
        assertTrue("socks5://i-token:s3cret-token@127.0.0.1:41011" in patched)
        val plain = PsiphonConfigBuilder.withUpstreamProxy(config, 41011)
        assertTrue("socks5://127.0.0.1:41011" in plain)
    }
}
