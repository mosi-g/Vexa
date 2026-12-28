package dev.cluvex.zedsecure.domain.config

import dev.cluvex.zedsecure.domain.model.AppSettings
import dev.cluvex.zedsecure.domain.model.RulesetItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SplitTunnelGuardTest {

    private val vless = ConfigParser.parse(
        "vless://11111111-2222-3333-4444-555555555555@vl.example.com:8443" +
            "?encryption=none&security=tls&sni=vl.example.com&type=tcp#Server",
    )

    @Test
    fun explicitBuiltinRulesKeepTheirChosenExit() {
        // Explicit user choices, including direct, are not fallbacks.
        assertEquals("proxy", SplitTunnelGuard.ruleOutboundTag("proxy", null))
        assertEquals("direct", SplitTunnelGuard.ruleOutboundTag("direct", null))
        assertEquals("block", SplitTunnelGuard.ruleOutboundTag("block", null))
        assertTrue(SplitTunnelGuard.isExplicitDirect("direct"))
        assertFalse(SplitTunnelGuard.isExplicitDirect("profile:abc"))
    }

    @Test
    fun builtPerConfigRuleUsesItsOwnOutbound() {
        assertEquals(
            "out-profile_abc",
            SplitTunnelGuard.ruleOutboundTag("profile:abc", "out-profile_abc"),
        )
    }

    @Test
    fun missingPerConfigRuleBlocksInsteadOfFallingBack() {
        // Deleted profile, unbuildable profile, empty auto group, or
        // an unknown tag: blocked, never proxy and never direct.
        assertEquals("block", SplitTunnelGuard.ruleOutboundTag("profile:gone", null))
        assertEquals("block", SplitTunnelGuard.ruleOutboundTag("auto:empty", null))
        assertEquals("block", SplitTunnelGuard.ruleOutboundTag("whatever", null))
    }

    @Test
    fun xrayRuleForMissingProfileIsEmittedBlocked() {
        val json = XrayJsonBuilder.build(
            vless,
            options = XrayJsonBuilder.BuildOptions(
                rulesets = listOf(
                    RulesetItem(
                        id = "r1",
                        outboundTag = RulesetItem.profileTag("missing"),
                        domain = listOf("domain:split.example.com"),
                    ),
                ),
                ruleOutbounds = emptyMap(),
            ),
        )
        // The split domain is routed to block...
        val routing = json.substring(json.indexOf("\"routing\""))
        val ruleAt = routing.indexOf("split.example.com")
        assertTrue(ruleAt >= 0)
        assertTrue(routing.substring(0, ruleAt).substringAfterLast("outboundTag").contains("\"block\""))
        // ...and its DNS is answered locally, not via the main exit.
        assertTrue(json.contains(""""domain:split.example.com": "127.0.0.1""""))
    }

    @Test
    fun xrayExplicitDirectRuleStillLeavesDirect() {
        val json = XrayJsonBuilder.build(
            vless,
            options = XrayJsonBuilder.BuildOptions(
                rulesets = listOf(
                    RulesetItem(
                        id = "r1",
                        outboundTag = RulesetItem.OUTBOUND_DIRECT,
                        domain = listOf("domain:bank.example.com"),
                    ),
                ),
            ),
        )
        val routing = json.substring(json.indexOf("\"routing\""))
        val ruleAt = routing.indexOf("bank.example.com")
        assertTrue(ruleAt >= 0)
        assertTrue(routing.substring(0, ruleAt).substringAfterLast("outboundTag").contains("\"direct\""))
    }

    @Test
    fun xrayRuleForBuiltProfileUsesThatProfile() {
        val tag = RulesetItem.profileTag("abc")
        val json = XrayJsonBuilder.build(
            vless,
            options = XrayJsonBuilder.BuildOptions(
                rulesets = listOf(
                    RulesetItem(
                        id = "r1",
                        outboundTag = tag,
                        domain = listOf("domain:split.example.com"),
                    ),
                ),
                ruleOutbounds = mapOf(tag to vless),
            ),
        )
        assertTrue(json.contains(""""outboundTag": "out-profile_abc""""))
    }

    @Test
    fun perAppIncludeSelectionIsTheSplitThatMustFailClosed() {
        val include = AppSettings(
            perAppProxyEnabled = true,
            perAppBypassMode = false,
            perAppPackages = setOf("com.bank"),
        )
        assertTrue(SplitTunnelGuard.perAppIncludeActive(include))
        // Explicit bypass mode and empty/off selections do not arm it.
        assertFalse(
            SplitTunnelGuard.perAppIncludeActive(include.copy(perAppBypassMode = true)),
        )
        assertFalse(
            SplitTunnelGuard.perAppIncludeActive(include.copy(perAppPackages = emptySet())),
        )
        assertFalse(
            SplitTunnelGuard.perAppIncludeActive(include.copy(perAppProxyEnabled = false)),
        )
    }

    @Test
    fun splitIncludeFailureHoldsInsteadOfLeakingDirect() {
        fun hold(
            userStop: Boolean = false,
            sessionIntent: Boolean = true,
            proxyOnly: Boolean = false,
            killSwitch: Boolean = false,
            chain: Boolean = false,
            split: Boolean = false,
        ) = SplitTunnelGuard.holdOnFailure(
            userStop, sessionIntent, proxyOnly, killSwitch, chain, split,
        )

        // Split selection alone (kill switch off) still holds.
        assertTrue(hold(split = true))
        assertTrue(hold(killSwitch = true))
        assertTrue(hold(chain = true))
        // Nothing armed: plain session teardown is unchanged.
        assertFalse(hold())
        // Explicit user stop, proxy-only, and no session intent
        // never hold.
        assertFalse(hold(split = true, userStop = true))
        assertFalse(hold(split = true, proxyOnly = true))
        assertFalse(hold(split = true, sessionIntent = false))
    }

    @Test
    fun zeroAppliedAllowedAppsNeedSelfOnlyFallback() {
        assertTrue(SplitTunnelGuard.needsSelfOnlyFallback(0))
        assertFalse(SplitTunnelGuard.needsSelfOnlyFallback(1))
        assertFalse(SplitTunnelGuard.needsSelfOnlyFallback(3))
    }
}
