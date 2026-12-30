package dev.vexa.vpn.domain.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AetherRoutingTest {

    @Test
    fun freshInstallAllSectionsOff() {
        val routing = AppSettings().aetherRouting()
        assertEquals(AetherRouting(), routing)
        assertFalse(routing.any)
    }

    @Test
    fun legacyGlobalOnKeepsEverySectionOn() {
        // Upgrade path: the old single switch was on and the
        // per-section fields were never touched (null), so every
        // section inherits it -- Windscribe/Proton/Tor/Psiphon keep
        // running over Aether exactly as before.
        val routing = AppSettings(routeOverAether = true).aetherRouting()
        assertEquals(AetherRouting.all(true), routing)
        assertTrue(routing.any)
    }

    @Test
    fun explicitSectionOverridesLegacy() {
        val settings = AppSettings(
            routeOverAether = true,
            aetherRouteWindscribe = false,
        )
        val routing = settings.aetherRouting()
        assertFalse(routing.windscribe)
        assertTrue(routing.proton)
        assertTrue(routing.subscriptions)
    }

    @Test
    fun withAetherRoutingRecordsExplicitChoicesAndLegacyAny() {
        val routing = AetherRouting(firefox = true)
        val settings = AppSettings(routeOverAether = true)
            .withAetherRouting(routing)
        assertEquals(routing, settings.aetherRouting())
        // Legacy flag = "any section on" (Tor master).
        assertTrue(settings.routeOverAether)

        val allOff = settings.withAetherRouting(AetherRouting())
        assertEquals(AetherRouting(), allOff.aetherRouting())
        assertFalse(allOff.routeOverAether)
    }

    @Test
    fun withTogglesOneSectionOnly() {
        val routing = AetherRouting.all(true)
            .with(AetherRouteTarget.Firefox, false)
        assertFalse(routing.firefox)
        assertTrue(routing.subscriptions)
        assertTrue(routing.windscribe)
        assertTrue(routing.proton)
        for (target in AetherRouteTarget.entries) {
            assertEquals(
                target != AetherRouteTarget.Firefox,
                routing.enabled(target),
            )
        }
    }

    @Test
    fun psiphonHasItsOwnSwitch() {
        // Proton on used to drag Psiphon over Aether with no way
        // to turn just Psiphon off; its explicit field wins now.
        val routing = AppSettings(
            routeOverAether = true,
            aetherRouteProton = true,
            aetherRoutePsiphon = false,
        ).aetherRouting()
        assertTrue(routing.proton)
        assertFalse(routing.psiphon)

        // Psiphon alone is "any" for the legacy flag but does not
        // count as an account section (Tor / global Auto master).
        val psiphonOnly = AetherRouting(psiphon = true)
        assertTrue(psiphonOnly.any)
        assertFalse(psiphonOnly.anyAccountSection)
        assertTrue(AetherRouting(proton = true).anyAccountSection)
    }

    @Test
    fun torHasItsOwnSwitch() {
        // Unset Tor field keeps the pre-switch state: on when an
        // account section is on, off when only Psiphon is.
        assertTrue(
            AppSettings(routeOverAether = true, aetherRouteProton = true)
                .aetherRouting().tor,
        )
        assertFalse(
            AppSettings(
                routeOverAether = true,
                aetherRouteSubscriptions = false,
                aetherRouteWindscribe = false,
                aetherRouteProton = false,
                aetherRouteFirefox = false,
                aetherRoutePsiphon = true,
            ).aetherRouting().tor,
        )
        // Explicit Tor choice wins either way.
        assertFalse(
            AppSettings(routeOverAether = true, aetherRouteTor = false)
                .aetherRouting().tor,
        )
        assertTrue(AetherRouting(tor = true).any)
        assertFalse(AetherRouting(tor = true).anyAccountSection)
    }

    @Test
    fun sectionOfKindMapsSubscriptionKinds() {
        assertEquals(
            AetherRouteTarget.Subscriptions, aetherSectionOfKind(""),
        )
        assertEquals(
            AetherRouteTarget.Windscribe, aetherSectionOfKind("windscribe"),
        )
        assertEquals(AetherRouteTarget.Proton, aetherSectionOfKind("proton"))
        assertEquals(
            AetherRouteTarget.Firefox, aetherSectionOfKind("firefox"),
        )
        // Amnezia is WARP-like itself: no over-Aether section,
        // even for installs that had the old section switched on.
        assertNull(aetherSectionOfKind("amnezia-warp"))
        // Account kinds without a section switch.
        assertNull(aetherSectionOfKind("lantern"))
        assertNull(aetherSectionOfKind("geph"))
        assertNull(aetherSectionOfKind("rakhsh"))
        assertNull(aetherSectionOfKind("whitedns"))
    }

    @Test
    fun stateDefaultsOffAndUpdates() {
        AetherRoutingState.update(AetherRouting())
        assertFalse(AetherRoutingState.enabled(AetherRouteTarget.Proton))
        AetherRoutingState.update(AetherRouting(proton = true))
        assertTrue(AetherRoutingState.enabled(AetherRouteTarget.Proton))
        assertFalse(AetherRoutingState.enabled(AetherRouteTarget.Firefox))
        AetherRoutingState.update(AetherRouting())
    }
}
