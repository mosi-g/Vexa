package dev.cluvex.zedsecure.domain.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DnsMtuValidationTest {

    @Test
    fun mtuClamp() {
        assertEquals(1500, DnsMtuValidation.clampTunMtu(0))
        assertEquals(1500, DnsMtuValidation.clampTunMtu(-5))
        assertEquals(1280, DnsMtuValidation.clampTunMtu(1000))
        assertEquals(1400, DnsMtuValidation.clampTunMtu(1400))
        assertEquals(9000, DnsMtuValidation.clampTunMtu(99999))
    }

    @Test
    fun chainMtuCappedForDoubleEncapsulation() {
        assertEquals(1400, DnsMtuValidation.effectiveTunMtu(1500, chain = true))
        assertEquals(1400, DnsMtuValidation.effectiveTunMtu(9000, chain = true))
        assertEquals(1280, DnsMtuValidation.effectiveTunMtu(1280, chain = true))
        assertEquals(1500, DnsMtuValidation.effectiveTunMtu(1500, chain = false))
        assertEquals(1280, DnsMtuValidation.effectiveTunMtu(1500, chain = true, dnsTunnel = true))
    }

    @Test
    fun dnsServerSanitizing() {
        assertEquals("9.9.9.9", DnsMtuValidation.sanitizeDnsServer(" 9.9.9.9 ", ipv6Enabled = false))
        assertEquals("9.9.9.9", DnsMtuValidation.sanitizeDnsServer("9.9.9.9:53", ipv6Enabled = false))
        assertNull(DnsMtuValidation.sanitizeDnsServer("9.9.9.999", ipv6Enabled = false))
        assertNull(DnsMtuValidation.sanitizeDnsServer("dns.example.com", ipv6Enabled = false))
        assertNull(DnsMtuValidation.sanitizeDnsServer("https://dns.example.com/dns-query", ipv6Enabled = false))
        assertNull(DnsMtuValidation.sanitizeDnsServer("", ipv6Enabled = false))
        assertNull(DnsMtuValidation.sanitizeDnsServer("010.0.0.1", ipv6Enabled = false))
    }

    @Test
    fun dnsServerFamilyFiltering() {
        // A lone IPv6 DNS server with IPv6 off would leak around the TUN.
        assertNull(DnsMtuValidation.sanitizeDnsServer("2606:4700:4700::1111", ipv6Enabled = false))
        assertEquals(
            "2606:4700:4700::1111",
            DnsMtuValidation.sanitizeDnsServer("2606:4700:4700::1111", ipv6Enabled = true),
        )
        assertEquals(
            listOf("1.1.1.1", "8.8.8.8"),
            DnsMtuValidation.sanitizeDnsServers("1.1.1.1, garbage, 8.8.8.8 1.1.1.1", ipv6Enabled = false),
        )
    }

    @Test
    fun ipv6LiteralStrictness() {
        assertTrue(DnsMtuValidation.isIpv6Literal("::1"))
        assertTrue(DnsMtuValidation.isIpv6Literal("2001:db8:0:0:0:0:2:1"))
        assertTrue(DnsMtuValidation.isIpv6Literal("::ffff:192.0.2.1"))
        assertFalse(DnsMtuValidation.isIpv6Literal("1:2:3"))
        assertFalse(DnsMtuValidation.isIpv6Literal("gggg::1"))
        assertFalse(DnsMtuValidation.isIpv6Literal("2001:db8::1::2"))
        assertFalse(DnsMtuValidation.isIpv6Literal("fe80::1%eth0"))
    }

    @Test
    fun dohUrlSanitizing() {
        assertEquals(
            "https://cloudflare-dns.com/dns-query",
            DnsMtuValidation.sanitizeDohUrl("https://cloudflare-dns.com/dns-query"),
        )
        assertEquals(
            "https://1.1.1.1/dns-query",
            DnsMtuValidation.sanitizeDohUrl("https://1.1.1.1/dns-query"),
        )
        // Cleartext DoH would send queries outside the tunnel's DNS path.
        assertNull(DnsMtuValidation.sanitizeDohUrl("http://cloudflare-dns.com/dns-query"))
        assertNull(DnsMtuValidation.sanitizeDohUrl("https://user:pass@dns.example.com/dns-query"))
        assertNull(DnsMtuValidation.sanitizeDohUrl("https://dns.example.com/dns-query#frag"))
        assertNull(DnsMtuValidation.sanitizeDohUrl("not a url"))
        assertNull(DnsMtuValidation.sanitizeDohUrl("https://nodot/dns-query"))
    }

    @Test
    fun remoteDnsFallback() {
        val fallback = "https://cloudflare-dns.com/dns-query"
        assertEquals(fallback, DnsMtuValidation.sanitizeRemoteDns("garbage!!", fallback))
        assertEquals(fallback, DnsMtuValidation.sanitizeRemoteDns("", fallback))
        assertEquals("9.9.9.9", DnsMtuValidation.sanitizeRemoteDns("9.9.9.9", fallback))
        assertEquals(
            "https://dns.google/dns-query",
            DnsMtuValidation.sanitizeRemoteDns("https://dns.google/dns-query", fallback),
        )
    }
}
