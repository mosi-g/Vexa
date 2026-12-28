package dev.cluvex.zedsecure.domain.config

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecurityHardeningTest {
    @Test
    fun localHttpInboundGetsAccounts() {
        val json = """{"inbounds":[{"tag":"http-in","protocol":"http","listen":"127.0.0.1","port":10809}]}"""
        val out = LocalProxyAuth.secureXray(json, LocalProxyAuth.Credentials("u", "p"))
        assertTrue("\"accounts\"" in out)
    }

    // ── 6: insecure / skip-cert-verify detection ──────────────────

    @Test
    fun insecureFlagIsDetected() {
        assertTrue(InsecureTls.found("hy2://a@h:443?insecure=1"))
        assertTrue(InsecureTls.found("skip-cert-verify: true"))
        assertTrue(InsecureTls.found("""{"tls":{"insecure": true}}"""))
        assertFalse(InsecureTls.found("""{"insecure_concurrency": 1}"""))
        assertFalse(InsecureTls.found("trojan://a@h:443?allowInsecure=0"))
    }

    @Test
    fun insecureFlagFormsAcrossImportShapes() {
        // Share links.
        assertTrue(InsecureTls.found("vless://u@h:443?security=tls&allowInsecure=1#x"))
        assertTrue(InsecureTls.found("trojan://p@h:443?allow_insecure=true"))
        assertTrue(InsecureTls.found("hysteria2://p@h:443?skip-cert-verify=1"))
        assertTrue(InsecureTls.found("tuic://u:p@h:443?skipVerify=true"))
        // Xray / sing-box JSON.
        assertTrue(InsecureTls.found("""{"tlsSettings":{"allowInsecure":true}}"""))
        assertTrue(InsecureTls.found("""{"tlsSettings":{"allowInsecure":"1"}}"""))
        assertTrue(InsecureTls.found("""{"outbounds":[{"tls":{"insecure":true}}]}"""))
        // Clash YAML, and its off form.
        assertTrue(InsecureTls.found("proxies:\n  - {name: a, skip-cert-verify: true}"))
        assertFalse(InsecureTls.found("proxies:\n  - {name: a, skip-cert-verify: false}"))
        assertFalse(InsecureTls.found("vless://u@h:443?security=tls&allowInsecure=false"))
        // A remark mentioning the flag is not a setting.
        assertFalse(InsecureTls.found("vless://u@h:443?security=tls#insecure=1"))
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun insecureFlagInsideEncodedBodies() {
        val vmessJson = """{"v":"2","ps":"x","add":"h","port":"443","id":"u","tls":"tls","allowInsecure":"1"}"""
        val vmess = "vmess://" + Base64.encode(vmessJson.encodeToByteArray())
        assertTrue(InsecureTls.found(vmess))

        val body = "vless://u@h:443?security=tls#ok\ntrojan://p@h:443?allowInsecure=1#bad"
        val wrapped = Base64.encode(body.encodeToByteArray())
        assertTrue(InsecureTls.found(wrapped))
        assertTrue(ImportWarnings.forFetchedBody(wrapped).insecureTls)
        assertFalse(ImportWarnings.forFetchedBody("vless://u@h:443?security=tls#ok").insecureTls)
    }

    // ── 7: http:// subscription detection ─────────────────────────

    @Test
    fun cleartextSubscriptionDetection() {
        assertTrue(ImportWarnings.isCleartextHttp("http://example.com/sub"))
        assertTrue(ImportWarnings.isCleartextHttp("  HTTP://example.com/sub  "))
        assertFalse(ImportWarnings.isCleartextHttp("https://example.com/sub"))
        assertTrue(ImportWarnings.forSubscriptionUrl("http://example.com/sub").cleartextSubscription)
        assertTrue(ImportWarnings.forSubscriptionUrl("https://example.com/sub").isEmpty)

        // Whole-text URL (paste / QR / clipboard / file).
        assertTrue(ImportWarnings.forImportText("http://example.com/sub?t=1").cleartextSubscription)
        assertFalse(ImportWarnings.forImportText("https://example.com/sub?t=1").cleartextSubscription)
        // The only URL in prose would be fetched as a subscription.
        assertTrue(
            ImportWarnings.forImportText("your link: http://example.com/sub enjoy")
                .cleartextSubscription,
        )
        // A config link beside an http URL imports the config, not the URL.
        assertFalse(
            ImportWarnings.forImportText("vless://u@h:443?security=tls\nsee http://example.com/help")
                .cleartextSubscription,
        )
    }

    @Test
    fun confirmedWarningKindsAreSubtracted() {
        val all = ImportWarningSet(
            insecureTls = true,
            cleartextSubscription = true,
            leakRisks = listOf(RawConfigLeak.Risk.OpenInbound),
        )
        assertEquals(
            ImportWarningSet(leakRisks = listOf(RawConfigLeak.Risk.OpenInbound)),
            all.minusConfirmed(
                insecureTlsConfirmed = true,
                cleartextConfirmed = true,
                rawLeakConfirmed = false,
            ),
        )
        assertTrue(
            all.minusConfirmed(
                insecureTlsConfirmed = true,
                cleartextConfirmed = true,
                rawLeakConfirmed = true,
            ).isEmpty,
        )
        // Nothing confirmed: everything stays pending (fail closed).
        assertEquals(
            all,
            all.minusConfirmed(
                insecureTlsConfirmed = false,
                cleartextConfirmed = false,
                rawLeakConfirmed = false,
            ),
        )
    }

    // ── 13: open local proxy inbounds in raw configs ───────────────

    private fun xrayRisks(inbound: String) =
        RawConfigLeak.analyzeXray("""{"inbounds":[$inbound],"outbounds":[{"protocol":"vless","tag":"proxy"}]}""")

    private fun singBoxRisks(inbound: String) =
        RawConfigLeak.analyzeSingBox("""{"inbounds":[$inbound],"outbounds":[{"type":"vless","tag":"proxy"}]}""")

    @Test
    fun xrayOpenInboundsAreFlagged() {
        val open = RawConfigLeak.Risk.OpenInbound
        // Bound beyond loopback, no password.
        assertTrue(open in xrayRisks("""{"protocol":"socks","listen":"0.0.0.0","port":1080}"""))
        // Missing listen binds every interface.
        assertTrue(open in xrayRisks("""{"protocol":"mixed","port":1080}"""))
        // Loopback but unauthenticated: other apps can use it.
        assertTrue(
            open in xrayRisks("""{"tag":"in","protocol":"socks","listen":"127.0.0.1","port":1080}"""),
        )
        // Accounts present but auth off still means no password check.
        assertTrue(
            open in xrayRisks(
                """{"protocol":"socks","listen":"127.0.0.1","port":1080,""" +
                    """"settings":{"auth":"noauth","accounts":[{"user":"u","pass":"p"}]}}""",
            ),
        )
        // Authenticated but LAN-bound: credentials travel in clear.
        assertTrue(
            open in xrayRisks(
                """{"protocol":"http","listen":"192.168.1.5","port":8080,""" +
                    """"settings":{"accounts":[{"user":"u","pass":"p"}]}}""",
            ),
        )
    }

    @Test
    fun xraySecuredInboundsAreNotFlagged() {
        val open = RawConfigLeak.Risk.OpenInbound
        // The app re-secures its bridged socks-in and loopback HTTP.
        assertFalse(
            open in xrayRisks("""{"tag":"socks-in","protocol":"socks","listen":"127.0.0.1","port":10808}"""),
        )
        assertFalse(
            open in xrayRisks("""{"protocol":"http","listen":"127.0.0.1","port":10809}"""),
        )
        // Loopback with a real password check.
        assertFalse(
            open in xrayRisks(
                """{"protocol":"socks","listen":"127.0.0.1","port":1080,""" +
                    """"settings":{"auth":"password","accounts":[{"user":"u","pass":"p"}]}}""",
            ),
        )
        // TUN is not a proxy inbound.
        assertFalse(open in xrayRisks("""{"protocol":"tun","port":0}"""))
    }

    @Test
    fun singBoxOpenInboundsAreFlagged() {
        val open = RawConfigLeak.Risk.OpenInbound
        assertTrue(open in singBoxRisks("""{"type":"mixed","listen":"::","listen_port":2080}"""))
        assertTrue(open in singBoxRisks("""{"type":"socks","listen_port":1080}"""))
        assertTrue(
            open in singBoxRisks("""{"type":"http","listen":"127.0.0.1","listen_port":8080}"""),
        )
        // Users without a password do not authenticate anyone.
        assertTrue(
            open in singBoxRisks(
                """{"type":"socks","listen":"127.0.0.1","listen_port":1080,"users":[{"username":"u"}]}""",
            ),
        )
        // Authenticated but LAN-bound still warns.
        assertTrue(
            open in singBoxRisks(
                """{"type":"mixed","listen":"192.168.1.5","listen_port":2080,""" +
                    """"users":[{"username":"u","password":"p"}]}""",
            ),
        )
    }

    @Test
    fun singBoxSecuredInboundsAreNotFlagged() {
        val open = RawConfigLeak.Risk.OpenInbound
        assertFalse(
            open in singBoxRisks(
                """{"type":"socks","tag":"zed-local","listen":"127.0.0.1","listen_port":2080}""",
            ),
        )
        assertFalse(
            open in singBoxRisks(
                """{"type":"mixed","listen":"127.0.0.1","listen_port":2080,""" +
                    """"users":[{"username":"u","password":"p"}]}""",
            ),
        )
        assertFalse(open in singBoxRisks("""{"type":"tun","tag":"tun-in"}"""))
    }

    @Test
    fun clashLanProxyWithoutAuthIsFlagged() {
        val open = RawConfigLeak.Risk.OpenInbound
        val base = "mixed-port: 7890\nallow-lan: true\nproxies:\n  - {name: a, type: ss, server: h, port: 443, cipher: aes-128-gcm, password: p}\n"
        assertTrue(open in RawConfigLeak.analyzeImportText(base))
        assertFalse(open in RawConfigLeak.analyzeImportText(base.replace("allow-lan: true", "allow-lan: false")))
        assertFalse(
            open in RawConfigLeak.analyzeImportText(
                base + "authentication:\n  - \"user:pass\"\n",
            ),
        )
    }

    @Test
    fun importTextCombinesWarnings() {
        val warnings = ImportWarnings.forImportText(
            """{"inbounds":[{"protocol":"socks","listen":"0.0.0.0","port":1080}],""" +
                """"outbounds":[{"protocol":"vless","tag":"proxy",""" +
                """"streamSettings":{"tlsSettings":{"allowInsecure":true}}}]}""",
        )
        assertTrue(warnings.insecureTls)
        assertTrue(RawConfigLeak.Risk.OpenInbound in warnings.leakRisks)
        assertFalse(warnings.isEmpty)
    }
}
