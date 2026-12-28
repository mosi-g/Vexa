package dev.cluvex.zedsecure.domain.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigParserTest {

    @Test
    fun vlessRealityWebSocketLink() {
        val server = ConfigParser.parse(
            "vless://11111111-2222-3333-4444-555555555555@vl.example.com:8443" +
                "?encryption=none&security=reality&sni=www.example.com&fp=chrome" +
                "&pbk=PUBKEY&sid=ab12&type=ws&host=cdn.example.com&path=%2Fws#My%20Server",
        )
        assertEquals(Protocol.VLESS, server.protocol)
        assertEquals("My Server", server.remark)
        assertEquals("vl.example.com", server.address)
        assertEquals(8443, server.port)
        assertEquals("11111111-2222-3333-4444-555555555555", server.userId)
        assertEquals("ws", server.transport.network)
        assertEquals("cdn.example.com", server.transport.host)
        assertEquals("/ws", server.transport.path)
        assertEquals("reality", server.tls.security)
        assertEquals("www.example.com", server.tls.sni)
        assertEquals("PUBKEY", server.tls.publicKey)
        assertEquals("ab12", server.tls.shortId)
        assertNull(server.flow)
    }

    @Test
    fun vlessDefaultsToPort443AndNoSecurity() {
        val server = ConfigParser.parse("vless://uuid@vl.example.com#Plain")
        assertEquals(443, server.port)
        assertEquals("", server.tls.security)
        assertEquals("tcp", server.transport.network)
    }

    @Test
    fun trojanDefaultsToTls() {
        val server = ConfigParser.parse("trojan://pw@tr.example.com#T")
        assertEquals(Protocol.TROJAN, server.protocol)
        assertEquals(443, server.port)
        assertEquals("pw", server.userId)
        assertEquals("tls", server.tls.security)
    }

    @Test
    fun shadowsocksSip002Link() {
        // userinfo is base64url("aes-256-gcm:s3cret")
        val server = ConfigParser.parse("ss://YWVzLTI1Ni1nY206czNjcmV0@ss.example.com:8388#SS%20One")
        assertEquals(Protocol.SHADOWSOCKS, server.protocol)
        assertEquals("SS One", server.remark)
        assertEquals("ss.example.com", server.address)
        assertEquals(8388, server.port)
        assertEquals("aes-256-gcm", server.shadowsocksMethod)
        assertEquals("s3cret", server.userId)
    }

    @Test
    fun shadowsocksLegacyBase64Link() {
        // whole authority is base64("aes-128-gcm:pw@ss.example.com:8388")
        val server = ConfigParser.parse("ss://YWVzLTEyOC1nY206cHdAc3MuZXhhbXBsZS5jb206ODM4OA==#Legacy")
        assertEquals("aes-128-gcm", server.shadowsocksMethod)
        assertEquals("pw", server.userId)
        assertEquals("ss.example.com", server.address)
        assertEquals(8388, server.port)
    }

    @Test
    fun shadowsocksUnsupportedCipherIsRejectedWithReason() {
        // userinfo is base64url("none:pw")
        val error = assertFailsWith<ConfigParseException> {
            ConfigParser.parse("ss://bm9uZTpwdw@ss.example.com:8388")
        }
        assertEquals(ConfigParseException.Reason.UnsupportedSsCipher, error.reason)
    }

    @Test
    fun shadowsocksWithoutCipherIsRejectedWithReason() {
        // userinfo is base64("password") — no method:password pair
        val error = assertFailsWith<ConfigParseException> {
            ConfigParser.parse("ss://cGFzc3dvcmQ@ss.example.com:8388")
        }
        assertEquals(ConfigParseException.Reason.MissingSsCipher, error.reason)
    }

    @Test
    fun shadowsocksV2rayPluginMapsToWebSocketTls() {
        val server = ConfigParser.parse(
            "ss://YWVzLTI1Ni1nY206czNjcmV0@ss.example.com:443" +
                "?plugin=v2ray-plugin%3Bmode%3Dwebsocket%3Bhost%3Dcdn.example.com%3Bpath%3D%2Fws%3Btls",
        )
        assertEquals("ws", server.transport.network)
        assertEquals("cdn.example.com", server.transport.host)
        assertEquals("/ws", server.transport.path)
        assertEquals("tls", server.tls.security)
    }

    @Test
    fun shadowsocksUnsupportedPluginIsRejectedWithReason() {
        val error = assertFailsWith<ConfigParseException> {
            ConfigParser.parse("ss://YWVzLTI1Ni1nY206czNjcmV0@ss.example.com:443?plugin=shadow-tls")
        }
        assertEquals(ConfigParseException.Reason.UnsupportedSsPlugin, error.reason)
    }

    @Test
    fun vmessBase64JsonLink() {
        val server = ConfigParser.parse(
            "vmess://eyJ2IjogIjIiLCAicHMiOiAiVk0gT25lIiwgImFkZCI6ICJ2bS5leGFtcGxlLmNvbSIsICJwb3J0IjogIjg0NDMiLCAiaWQiOiAiMTExMTExMTEtMjIyMi0zMzMzLTQ0NDQtNTU1NTU1NTU1NTU1IiwgImFpZCI6ICIwIiwgInNjeSI6ICJhdXRvIiwgIm5ldCI6ICJ3cyIsICJ0eXBlIjogIm5vbmUiLCAiaG9zdCI6ICJjZG4uZXhhbXBsZS5jb20iLCAicGF0aCI6ICIvd3MiLCAidGxzIjogInRscyIsICJzbmkiOiAic25pLmV4YW1wbGUuY29tIn0=",
        )
        assertEquals(Protocol.VMESS, server.protocol)
        assertEquals("VM One", server.remark)
        assertEquals("vm.example.com", server.address)
        assertEquals(8443, server.port)
        assertEquals(0, server.alterId)
        assertEquals("auto", server.vmessSecurity)
        assertEquals("ws", server.transport.network)
        assertEquals("cdn.example.com", server.transport.host)
        assertEquals("/ws", server.transport.path)
        assertEquals("tls", server.tls.security)
        assertEquals("sni.example.com", server.tls.sni)
    }

    @Test
    fun vmessStandardLink() {
        val server = ConfigParser.parse(
            "vmess://11111111-2222-3333-4444-555555555555@vm.example.com:443?security=tls&type=grpc&serviceName=svc#Std",
        )
        assertEquals("Std", server.remark)
        assertEquals("grpc", server.transport.network)
        assertEquals("svc", server.transport.serviceName)
        assertEquals("tls", server.tls.security)
    }

    @Test
    fun wireguardLink() {
        val server = ConfigParser.parse(
            "wireguard://PRIVKEY@wg.example.com:51820?publickey=PUBKEY" +
                "&address=10.0.0.2%2F32&dns=1.1.1.1&mtu=1280&persistentkeepalive=25#WG",
        )
        assertEquals(Protocol.WIREGUARD, server.protocol)
        assertEquals("wg.example.com", server.address)
        assertEquals(51820, server.port)
        assertEquals("PRIVKEY", server.secretKey)
        assertEquals("PUBKEY", server.peerPublicKey)
        assertEquals(listOf("10.0.0.2/32"), server.localAddresses)
        assertEquals(listOf("1.1.1.1"), server.dnsServers)
        assertEquals(1280, server.wireguardMtu)
        assertEquals(25, server.wireguardKeepalive)
    }

    @Test
    fun wireguardConfUsesFirstPeerAndNameComment() {
        val conf = """
            # Name = My WG
            [Interface]
            PrivateKey = PRIVKEY
            Address = 10.0.0.2/32, fd00::2/128
            DNS = 1.1.1.1
            MTU = 1280

            [Peer]
            PublicKey = PUBKEY
            Endpoint = vpn.example.com:51821
            AllowedIPs = 0.0.0.0/0, ::/0
            PersistentKeepalive = 25

            [Peer]
            PublicKey = OTHERKEY
            Endpoint = other.example.com:51822
        """.trimIndent()
        assertTrue(ConfigParser.looksLikeWireguardConf(conf))
        val server = ConfigParser.parseWireguardConf(conf)
        assertEquals("My WG", server.remark)
        assertEquals("vpn.example.com", server.address)
        assertEquals(51821, server.port)
        assertEquals("PRIVKEY", server.secretKey)
        assertEquals("PUBKEY", server.peerPublicKey)
        assertEquals(listOf("10.0.0.2/32", "fd00::2/128"), server.localAddresses)
        assertEquals(listOf("0.0.0.0/0", "::/0"), server.allowedIps)
        assertEquals(25, server.wireguardKeepalive)
    }

    @Test
    fun hysteria2MultiPortLink() {
        val server = ConfigParser.parse(
            "hy2://auth@hy.example.com:443,8443-8445?obfs-password=obfs&sni=hy.example.com#HY",
        )
        assertEquals(Protocol.HYSTERIA, server.protocol)
        assertEquals(443, server.port)
        assertEquals("443,8443-8445", server.portHopping)
        assertEquals("auth", server.userId)
        assertEquals("obfs", server.obfsPassword)
        assertEquals("tls", server.tls.security)
    }

    @Test
    fun socksAndHttpDefaultPorts() {
        val socks = ConfigParser.parse("socks5://user:pass@127.0.0.1#S")
        assertEquals(Protocol.SOCKS, socks.protocol)
        assertEquals(1080, socks.port)
        assertEquals("user", socks.username)
        assertEquals("pass", socks.userId)

        val http = ConfigParser.parse("http://user:pass@proxy.example.com")
        assertEquals(Protocol.HTTP, http.protocol)
        assertEquals(80, http.port)
    }

    @Test
    fun httpWebAddressIsNotAProxyLink() {
        assertFailsWith<ConfigParseException> { ConfigParser.parse("http://example.com/page") }
    }

    @Test
    fun unknownSchemeIsRejected() {
        assertFailsWith<ConfigParseException> { ConfigParser.parse("gopher://example.com") }
        assertFailsWith<ConfigParseException> { ConfigParser.parse("vless://@example.com") }
    }

    @Test
    fun supportedLinkDetection() {
        assertTrue(ConfigParser.isSupportedLink("vless://uuid@example.com"))
        assertTrue(ConfigParser.isSupportedLink("tuic://uuid:pass@example.com:443"))
        assertTrue(ConfigParser.isSupportedLink("aether://example"))
        assertFalse(ConfigParser.isSupportedLink("not a link"))
        assertFalse(ConfigParser.isSupportedLink("gopher://example.com"))
    }

    @Test
    fun percentDecodeHandlesUtf8AndInvalidSequences() {
        assertEquals("سلام", ConfigParser.percentDecode("%D8%B3%D9%84%D8%A7%D9%85"))
        assertEquals("a b", ConfigParser.percentDecode("a%20b"))
        assertEquals("%zz", ConfigParser.percentDecode("%zz"))
        assertEquals("100%", ConfigParser.percentDecode("100%"))
        assertEquals("plain", ConfigParser.percentDecode("plain"))
    }

    @Test
    fun decodeBase64Utf8AcceptsUrlSafeUnpaddedAndNewlines() {
        // base64url("hello?") without padding
        assertEquals("hello?", ConfigParser.decodeBase64Utf8("aGVsbG8_"))
        assertEquals("hello?", ConfigParser.decodeBase64Utf8("aGVs\nbG8/"))
    }

    @Test
    fun keepaliveSecondsParsing() {
        assertEquals(25, ConfigParser.keepaliveSeconds("25"))
        assertEquals(25, ConfigParser.keepaliveSeconds(" 25-30 "))
        assertNull(ConfigParser.keepaliveSeconds("0"))
        assertNull(ConfigParser.keepaliveSeconds("off"))
        assertNull(ConfigParser.keepaliveSeconds(null))
    }
}
