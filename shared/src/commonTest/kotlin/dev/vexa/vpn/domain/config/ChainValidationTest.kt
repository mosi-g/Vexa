package dev.vexa.vpn.domain.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class ChainValidationTest {

    private fun link(id: String, name: String, url: String) = VpnProfile(
        id = id, name = name, protocol = "VLESS", address = "example.com", port = 443,
        transportLabel = "VLESS", source = ProfileSource.Link(url), addedAt = 0L,
    )

    private fun vless(id: String, name: String, host: String, port: Int = 8443) =
        link(id, name, "vless://11111111-2222-3333-4444-555555555555@$host:$port#$name")

    private fun managed(id: String, name: String, source: ProfileSource) = VpnProfile(
        id = id, name = name, protocol = "X", address = "", port = 0,
        transportLabel = name, source = source, addedAt = 0L,
    )

    @Test
    fun validProxyChainPasses() {
        val a = vless("a", "A", "a.example.com")
        val b = vless("b", "B", "b.example.com")
        val byId = mapOf(a.id to a, b.id to b)
        assertNull(ChainValidation.validateProxyChain(listOf("a", "b"), byId))
    }

    @Test
    fun duplicateHopRejected() {
        val a = vless("a", "A", "a.example.com")
        val problem = ChainValidation.validateProxyChain(
            listOf("a", "a"), mapOf(a.id to a),
        )
        assertEquals(ChainProblemKind.DuplicateHop, problem?.kind)
        assertEquals("A", problem?.hop)
    }

    @Test
    fun selfMemberRejected() {
        val a = vless("a", "A", "a.example.com")
        val chain = VpnProfile.fromProxyChain(listOf("a", "c"), "c", 0L, "C")
        val problem = ChainValidation.validateProxyChain(
            listOf("a", "c"), mapOf(a.id to a, chain.id to chain), selfId = "c",
        )
        assertNotNull(problem)
    }

    @Test
    fun referenceCycleDetected() {
        // A (cross) dials through B (proxy chain) which contains A.
        val a = VpnProfile.fromCrossChain("x", "b", "a", 0L, "A")
        val b = VpnProfile.fromProxyChain(listOf("a", "x"), "b", 0L, "B")
        val x = vless("x", "X", "x.example.com")
        val byId = mapOf(a.id to a, b.id to b, x.id to x)
        val cycle = ChainValidation.findCycle(listOf("a"), byId)
        assertNotNull(cycle)
        assertTrue(cycle.contains("A") && cycle.contains("B"), cycle)
    }

    @Test
    fun crossChainInnerReferencingCarrierIsCycle() {
        // Inner proxy chain already contains the carrier: the exit
        // would dial through the carrier twice / loop.
        val carrier = vless("outer", "Carrier", "carrier.example.com")
        val exit = vless("exit", "Exit", "exit.example.com")
        val inner = VpnProfile.fromProxyChain(listOf("outer", "exit"), "inner", 0L, "Inner")
        val byId = mapOf(carrier.id to carrier, exit.id to exit, inner.id to inner)
        val problem = ChainValidation.validateCrossChain(inner, carrier, byId)
        assertEquals(ChainProblemKind.Cycle, problem?.kind)
    }

    @Test
    fun sameEndpointDifferentProfilesRejected() {
        val a = vless("a", "A", "same.example.com")
        val b = vless("b", "B", "same.example.com")
        val problem = ChainValidation.validateProxyChain(
            listOf("a", "b"), mapOf(a.id to a, b.id to b),
        )
        assertEquals(ChainProblemKind.SameEndpoint, problem?.kind)
    }

    @Test
    fun managedMemberNotUsableInProxyChain() {
        val tor = managed("t", "Tor", ProfileSource.Tor())
        val a = vless("a", "A", "a.example.com")
        val problem = ChainValidation.validateProxyChain(
            listOf("t", "a"), mapOf(tor.id to tor, a.id to a),
        )
        assertEquals(ChainProblemKind.MemberNotUsable, problem?.kind)
        assertEquals("Tor", problem?.hop)
    }

    @Test
    fun nestedChainMemberRejected() {
        val a = vless("a", "A", "a.example.com")
        val b = vless("b", "B", "b.example.com")
        val nested = VpnProfile.fromProxyChain(listOf("a", "b"), "n", 0L, "Nested")
        val problem = ChainValidation.validateProxyChain(
            listOf("n", "a"), mapOf(a.id to a, b.id to b, nested.id to nested),
        )
        assertEquals(ChainProblemKind.MemberNotUsable, problem?.kind)
    }

    @Test
    fun udpHopAfterHttpRejected() {
        val http = link("h", "Http", "http://user:pass@h.example.com:8080#Http")
        val wg = link(
            "w", "Wg",
            "wireguard://PRIVKEY@wg.example.com:51820?publickey=PUBKEY#Wg",
        )
        val problem = ChainValidation.validateProxyChain(
            listOf("h", "w"), mapOf(http.id to http, wg.id to wg),
        )
        assertEquals(ChainProblemKind.UdpAfterTcp, problem?.kind)
        assertEquals("Wg", problem?.hop)
        assertEquals("Http", problem?.other)
    }

    @Test
    fun crossSameProfileRejected() {
        val a = vless("a", "A", "a.example.com")
        val problem = ChainValidation.validateCrossChain(a, a, mapOf(a.id to a))
        assertEquals(ChainProblemKind.SameProfile, problem?.kind)
    }

    @Test
    fun nestedCrossChainRejected() {
        val a = vless("a", "A", "a.example.com")
        val b = vless("b", "B", "b.example.com")
        val cross = VpnProfile.fromCrossChain("a", "b", "c", 0L, "Cross")
        val problem = ChainValidation.validateCrossChain(
            cross, b, mapOf(a.id to a, b.id to b, cross.id to cross),
        )
        assertEquals(ChainProblemKind.NestedCrossChain, problem?.kind)
    }

    @Test
    fun firefoxCarrierPortLimit() {
        val firefox = managed("f", "Firefox", ProfileSource.Firefox())
        val badPort = vless("a", "A", "a.example.com", port = 2053)
        val okPort = vless("b", "B", "b.example.com", port = 8443)
        val byId = mapOf(firefox.id to firefox, badPort.id to badPort, okPort.id to okPort)
        val problem = ChainValidation.validateCrossChain(badPort, firefox, byId)
        assertEquals(ChainProblemKind.FirefoxPort, problem?.kind)
        assertEquals("2053", problem?.detail)
        assertNull(ChainValidation.validateCrossChain(okPort, firefox, byId))
    }

    @Test
    fun tooFewMembersRejected() {
        val a = vless("a", "A", "a.example.com")
        val problem = ChainValidation.validateProxyChain(listOf("a"), mapOf(a.id to a))
        assertEquals(ChainProblemKind.TooFewMembers, problem?.kind)
    }

    @Test
    fun carrierAndExitCapabilities() {
        val master = managed("m", "Master", ProfileSource.MasterDns(MasterDnsProfile()))
        val cotten = managed(
            "c", "Cotten",
            ProfileSource.DnsTunnel(DnsTunnelProfile(engine = "cottendns", domain = "d.example", publicKey = "k")),
        )
        val doh = managed(
            "d", "DoH",
            ProfileSource.DnsTunnel(DnsTunnelProfile(engine = "doh", domain = "", publicKey = "")),
        )
        val ssh = managed("s", "SSH", ProfileSource.Ssh(SshProfile(host = "h.example")))
        val singbox = managed("sb", "SB", ProfileSource.SingBoxConfig("{}"))
        val auto = managed("au", "Auto", ProfileSource.AutoSelect())
        val lantern = managed("l", "Lantern", ProfileSource.Lantern())
        val geph = managed("g", "Geph", ProfileSource.Geph())
        val openConnect = managed("oc", "OC", ProfileSource.OpenConnect(OpenConnectProfile()))
        val rakhsh = link("r", "Rakhsh", "rakhsh://tls").copy(protocol = "RAKHSH")

        // DNS tunnels carry (TCP only) but cannot dial through a carrier.
        assertTrue(master.canCarryChain); assertFalse(master.canDialThroughProxy)
        assertTrue(cotten.canCarryChain); assertFalse(cotten.canDialThroughProxy)
        assertFalse(master.carrierRelaysUdp); assertFalse(cotten.carrierRelaysUdp)
        // Standalone DoH is DNS-only direct egress: neither hop.
        assertFalse(doh.canCarryChain); assertFalse(doh.canDialThroughProxy)
        // SSH, full sing-box and auto-select work on both sides.
        assertTrue(ssh.canCarryChain); assertTrue(ssh.canDialThroughProxy)
        assertTrue(singbox.canCarryChain); assertTrue(singbox.canDialThroughProxy)
        assertTrue(auto.canCarryChain); assertTrue(auto.canDialThroughProxy)
        // No upstream setting: carrier only.
        assertTrue(lantern.canCarryChain); assertFalse(lantern.canDialThroughProxy)
        assertTrue(geph.canCarryChain); assertFalse(geph.canDialThroughProxy)
        assertTrue(rakhsh.canCarryChain); assertFalse(rakhsh.canDialThroughProxy)
        // OpenConnect owns the TUN: neither hop.
        assertFalse(openConnect.canCarryChain); assertFalse(openConnect.canDialThroughProxy)
    }
}
