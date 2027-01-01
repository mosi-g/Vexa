package dev.vexa.vpn.domain.config

import dev.vexa.vpn.domain.model.AppSettings
import dev.vexa.vpn.domain.model.openedProxySecrets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalProxyAuthTest {

    // ---- decision matrix (toggle x mode x stored pair) ----

    @Test
    fun authIsOnByDefault() {
        assertTrue(AppSettings().localProxyAuth)
    }

    @Test
    fun toggleOffOnlyOpensProxyOnlyFrontTunStaysEphemeral() {
        val off = AppSettings(
            localProxyAuth = false,
            localProxyUsername = "u",
            localProxyPassword = "p",
        )
        assertEquals(LocalProxyAuth.Decision.Off, LocalProxyAuth.decide(off, proxyOnly = true))
        // TUN front is internal: always ephemeral-authenticated,
        // whatever the user-facing toggle says.
        assertEquals(
            LocalProxyAuth.Decision.Ephemeral,
            LocalProxyAuth.decide(off, proxyOnly = false),
        )
    }

    @Test
    fun tunModeUsesEphemeralCredentials() {
        val stored = AppSettings(localProxyUsername = "u", localProxyPassword = "p")
        assertEquals(
            LocalProxyAuth.Decision.Ephemeral,
            LocalProxyAuth.decide(stored, proxyOnly = false),
        )
        assertEquals(
            LocalProxyAuth.Decision.Ephemeral,
            LocalProxyAuth.decide(AppSettings(), proxyOnly = false),
        )
    }

    @Test
    fun proxyOnlyUsesStoredPairOrGeneratesIt() {
        assertEquals(
            LocalProxyAuth.Decision.GenerateAndStore,
            LocalProxyAuth.decide(AppSettings(), proxyOnly = true),
        )
        assertEquals(
            LocalProxyAuth.Decision.Stored,
            LocalProxyAuth.decide(
                AppSettings(localProxyUsername = "u", localProxyPassword = "p"),
                proxyOnly = true,
            ),
        )
        // Half a pair is not a pair.
        assertEquals(
            LocalProxyAuth.Decision.GenerateAndStore,
            LocalProxyAuth.decide(
                AppSettings(localProxyUsername = "u"),
                proxyOnly = true,
            ),
        )
    }

    @Test
    fun storedCredentialsRejectBlankAndOverlong() {
        assertNull(LocalProxyAuth.storedCredentials(AppSettings()))
        assertNull(
            LocalProxyAuth.storedCredentials(
                AppSettings(localProxyUsername = "  ", localProxyPassword = "p"),
            ),
        )
        // SOCKS5 username/password sub-negotiation has one
        // length byte each: 256 bytes can never authenticate.
        assertNull(
            LocalProxyAuth.storedCredentials(
                AppSettings(localProxyUsername = "u", localProxyPassword = "x".repeat(256)),
            ),
        )
        assertEquals(
            LocalProxyAuth.Credentials("u", "p"),
            LocalProxyAuth.storedCredentials(
                AppSettings(localProxyUsername = " u ", localProxyPassword = "p"),
            ),
        )
    }

    @Test
    fun generatedCredentialsFillBlanksAndKeepExisting() {
        val generated = LocalProxyAuth.withGeneratedCredentials(AppSettings())
        assertEquals(LocalProxyAuth.DEFAULT_USER, generated.localProxyUsername)
        assertEquals(LocalProxyAuth.PASSWORD_LENGTH, generated.localProxyPassword.length)
        assertNotNull(LocalProxyAuth.storedCredentials(generated))

        val replaced = LocalProxyAuth.withGeneratedCredentials(
            AppSettings(localProxyUsername = "u", localProxyPassword = "x".repeat(256)),
        )
        assertEquals(LocalProxyAuth.PASSWORD_LENGTH, replaced.localProxyPassword.length)
        assertNotNull(LocalProxyAuth.storedCredentials(replaced))

        val kept = LocalProxyAuth.withGeneratedCredentials(
            AppSettings(localProxyUsername = "mine", localProxyPassword = "secret"),
        )
        assertEquals("mine", kept.localProxyUsername)
        assertEquals("secret", kept.localProxyPassword)
    }

    // ---- applying credentials to inbounds ----

    @Test
    fun xraySocksAndHttpBothGetAccountsLanUntouched() {
        val json = """{"inbounds":[
            {"tag":"socks-in","protocol":"socks","listen":"127.0.0.1","port":10808,
             "settings":{"auth":"noauth","udp":true}},
            {"tag":"http-in","protocol":"http","listen":"127.0.0.1","port":10809,
             "settings":{"userLevel":8}},
            {"tag":"socks-lan","protocol":"socks","listen":"0.0.0.0","port":10880,
             "settings":{"auth":"password","accounts":[{"user":"lan","pass":"lanpass"}]}},
            {"tag":"http-lan","protocol":"http","listen":"0.0.0.0","port":10881,
             "settings":{"accounts":[{"user":"lan","pass":"lanpass"}]}}
        ]}"""
        val out = LocalProxyAuth.secureXray(
            json,
            LocalProxyAuth.Credentials("vexa", "proxypass"),
            port = 10808,
        )!!
        // Local SOCKS: password auth, not noauth.
        assertTrue(""""auth":"password"""" in out)
        assertFalse("noauth" in out)
        // Both local inbounds carry the proxy pair...
        assertEquals(2, out.split("proxypass").size - 1)
        // ...and the LAN inbounds keep their own pair, unmerged.
        assertEquals(2, out.split("lanpass").size - 1)
    }

    @Test
    fun singBoxLocalInboundGetsUsers() {
        val json = """{"inbounds":[
            {"type":"mixed","tag":"zed-local","listen":"127.0.0.1","listen_port":10808},
            {"type":"tun","tag":"tun-in"}
        ]}"""
        val out = LocalProxyAuth.secureSingBox(
            json,
            LocalProxyAuth.Credentials("vexa", "proxypass"),
        )!!
        assertTrue(""""username":"vexa"""" in out)
        assertTrue(""""password":"proxypass"""" in out)
    }

    // ---- backup restore of proxy passwords ----

    @Test
    fun openedProxySecretsPassPlainValuesThrough() {
        // Backups written before sealing hold plain values; they
        // must restore as-is (and are sealed on save).
        val restored = AppSettings(
            socksPassword = "lanpass",
            localProxyPassword = "proxypass",
        ).openedProxySecrets()
        assertEquals("lanpass", restored.socksPassword)
        assertEquals("proxypass", restored.localProxyPassword)
    }

    // ---- engine backend listeners ----

    @Test
    fun gephBindsLoopbackSocksOnlyWhenHttpDisabled() {
        val json = GephConfigBuilder.build(
            profile = GephProfile(secret = "s"),
            socksPort = 41001,
            httpPort = 0,
            controlUnixPath = "/tmp/geph.sock",
            cachePath = "/tmp/geph.db",
        )
        assertTrue(""""socks5_listen":"127.0.0.1:41001"""" in json)
        assertTrue(""""http_proxy_listen":null""" in json)
        assertTrue(""""pac_listen":null""" in json)
        assertTrue(""""control_listen":null""" in json)
        assertFalse("0.0.0.0" in json)
    }

    @Test
    fun psiphonConfigPortsRoundTrip() {
        val json = PsiphonConfigBuilder.build(
            profile = PsiphonProfile(),
            dataDirPath = "/tmp/psiphon",
            socksPort = 41002,
            httpPort = 41003,
        )
        assertEquals(41002, PsiphonConfigBuilder.socksPortOf(json))
        assertNull(PsiphonConfigBuilder.socksPortOf("{}"))
        assertNull(PsiphonConfigBuilder.socksPortOf("not json"))
    }

    @Test
    fun aetherBindIsLoopbackAndUserBindIsStripped() {
        val args = AetherCommand.build(
            profile = AetherProfile(command = "aether --bind 0.0.0.0:9999 --scan fast"),
            bindPort = 41004,
            configPath = "/tmp/aether.toml",
        )
        assertEquals(listOf("--bind", "127.0.0.1:41004"), args.take(2))
        assertFalse(args.any { it.contains("0.0.0.0") })
    }
}
