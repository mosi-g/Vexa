package dev.vexa.vpn.data.config

import dev.vexa.vpn.domain.config.ProfileSource
import dev.vexa.vpn.domain.config.PsiphonProfile
import dev.vexa.vpn.domain.config.VpnProfile
import dev.vexa.vpn.domain.model.AetherRouting
import dev.vexa.vpn.domain.model.AetherRoutingState
import dev.vexa.vpn.domain.model.AppSettings
import dev.vexa.vpn.domain.model.RoutePlan
import dev.vexa.vpn.domain.model.RulesetItem
import dev.vexa.vpn.platform.KeyValueStore
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * RoutePlan: connect, ping and UI read one decision. Each hop
 * Direct / Carrier / Blocked with its reason; manual chain,
 * direct rules and global Auto stay consistent and fail closed.
 */
class RoutePlanTest {

    private class MemoryStore : KeyValueStore {
        private val strings = mutableMapOf<String, String?>()
        override fun getString(key: String): String? = strings[key]
        override fun putString(key: String, value: String?) {
            strings[key] = value
        }
        override fun getInt(key: String, default: Int): Int = default
        override fun putInt(key: String, value: Int) = Unit
        override fun getBoolean(key: String, default: Boolean): Boolean = default
        override fun putBoolean(key: String, value: Boolean) = Unit
        override fun remove(key: String) {
            strings.remove(key)
        }
    }

    private fun profile(
        id: String,
        source: ProfileSource,
        name: String = id,
        subscriptionId: String = "",
    ) = VpnProfile(
        id = id,
        name = name,
        protocol = "VLESS",
        address = "203.0.113.9",
        port = 443,
        transportLabel = "VLESS",
        source = source,
        addedAt = 1L,
        subscriptionId = subscriptionId,
    )

    private val link = ProfileSource.Link(
        "vless://11111111-2222-3333-4444-555555555555@203.0.113.9:443?security=tls#x",
    )

    @AfterTest
    fun resetRouting() {
        AetherRoutingState.update(AetherRouting())
    }

    @Test
    fun plainProfileIsDirect() {
        val repo = ConfigRepository(MemoryStore())
        val plan = repo.routePlan(profile("a", link))
        assertEquals(RoutePlan.Mode.Direct, plan.exitHop?.mode)
        assertEquals(RoutePlan.Reason.PlainProfile, plan.exitHop?.reason)
        assertFalse(plan.requiresCarrier)
        assertFalse(plan.overAetherSelected)
    }

    @Test
    fun psiphonOwnSwitchRidesCarrier() {
        val repo = ConfigRepository(MemoryStore())
        val psiphon = profile(
            "p",
            ProfileSource.Psiphon(PsiphonProfile(overAether = true)),
            name = "Psiphon",
        )
        val plan = repo.routePlan(psiphon)
        assertEquals(RoutePlan.Mode.Carrier, plan.exitHop?.mode)
        assertEquals(RoutePlan.Reason.OverAetherProfile, plan.exitHop?.reason)
        assertEquals("Aether", plan.exitHop?.carrierName)
        assertTrue(plan.overAetherSelected)
        assertTrue(repo.overAetherSelected(psiphon))
    }

    @Test
    fun globalAutoRidesAetherOnlyForAccountSections() {
        val repo = ConfigRepository(MemoryStore())
        val auto = profile("auto", ProfileSource.AutoSelect(), name = "Auto")

        AetherRoutingState.update(AetherRouting())
        var plan = repo.routePlan(auto)
        assertEquals(RoutePlan.Mode.Direct, plan.exitHop?.mode)
        assertEquals(RoutePlan.Reason.GlobalAutoDirect, plan.exitHop?.reason)

        // Psiphon/Tor-only switches do not drag global Auto.
        AetherRoutingState.update(AetherRouting(psiphon = true, tor = true))
        plan = repo.routePlan(auto)
        assertEquals(RoutePlan.Mode.Direct, plan.exitHop?.mode)

        AetherRoutingState.update(AetherRouting(proton = true))
        plan = repo.routePlan(auto)
        assertEquals(RoutePlan.Mode.Carrier, plan.exitHop?.mode)
        assertEquals(RoutePlan.Reason.GlobalAutoOverAether, plan.exitHop?.reason)
        assertTrue(plan.requiresCarrier)
        // Ping without a carrier fails closed, never direct.
        assertEquals(null, repo.chainProbeConfig(auto, carrierPort = null))
    }

    @Test
    fun manualChainFirstHopDirectRestCarrier() {
        val repo = ConfigRepository(MemoryStore())
        repo.importText(
            "vless://11111111-2222-3333-4444-555555555555@203.0.113.9:443?security=tls#one\n" +
                "vless://11111111-2222-3333-4444-555555555555@203.0.113.10:443?security=tls#two",
        )
        val members = repo.profiles.value
        assertEquals(2, members.size)
        val chain = repo.addProxyChain(members.map { it.id }, "chain")
        // Even with a section on, a manual chain is not wrapped.
        AetherRoutingState.update(AetherRouting(subscriptions = true))
        val plan = repo.routePlan(chain)
        assertEquals(2, plan.hops.size)
        assertEquals(RoutePlan.Mode.Direct, plan.hops[0].mode)
        assertEquals(RoutePlan.Mode.Carrier, plan.hops[1].mode)
        assertEquals(RoutePlan.Reason.ExplicitManualChain, plan.hops[1].reason)
        assertFalse(plan.overAetherSelected)
    }

    @Test
    fun missingChainMembersBlock() {
        val repo = ConfigRepository(MemoryStore())
        val manual = profile(
            "m",
            ProfileSource.ProxyChain(listOf("missing-1", "missing-2")),
        )
        var plan = repo.routePlan(manual)
        assertTrue(plan.isBlocked)

        val cross = profile(
            "c",
            ProfileSource.CrossChain(innerId = "missing-1", outerId = "missing-2"),
        )
        plan = repo.routePlan(cross)
        assertTrue(plan.isBlocked)
        assertEquals(RoutePlan.Reason.MissingMember, plan.blocked?.reason)
        // Ping never probes a blocked hop.
        assertEquals(null, repo.chainProbeConfig(cross, carrierPort = 41000))
    }

    @Test
    fun directRuleIsLabeledOnPlan() {
        val repo = ConfigRepository(MemoryStore())
        val settings = AppSettings(
            routingMigrated = true,
            rulesets = listOf(
                RulesetItem(
                    id = "r1",
                    outboundTag = RulesetItem.OUTBOUND_DIRECT,
                    domain = listOf("example.com"),
                    enabled = true,
                ),
            ),
        )
        assertTrue(repo.routePlan(profile("a", link), settings).directRule)
        assertFalse(repo.routePlan(profile("a", link)).directRule)
        val disabled = settings.copy(
            rulesets = settings.rulesets.map { it.copy(enabled = false) },
        )
        assertFalse(repo.routePlan(profile("a", link), disabled).directRule)
    }
}
