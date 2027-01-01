package dev.vexa.vpn.core

import dev.vexa.vpn.core.ExitVerification.Decision
import dev.vexa.vpn.core.ExitVerification.Expectation
import dev.vexa.vpn.core.ExitVerification.ObservedExit
import dev.vexa.vpn.core.ExitVerification.Strength
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ExitVerificationTest {

    private val direct = "198.51.100.7"

    @Test
    fun pinnedCountryMatchVerifies() {
        val decision = ExitVerification.decide(
            Expectation("DE", Strength.PinnedCountry),
            direct,
            ObservedExit("203.0.113.9", "de"),
        )
        assertIs<Decision.Verified>(decision)
        assertEquals("DE", decision.exit.countryCode)
    }

    @Test
    fun pinnedCountryMismatchFails() {
        val decision = ExitVerification.decide(
            Expectation("DE", Strength.PinnedCountry),
            direct,
            ObservedExit("203.0.113.9", "NL"),
        )
        val mismatch = assertIs<Decision.Mismatch.Country>(decision)
        assertEquals("DE", mismatch.expected)
        assertEquals("NL", mismatch.actual)
    }

    @Test
    fun serverCountryMismatchConnectsWithWarning() {
        val decision = ExitVerification.decide(
            Expectation("FI", Strength.ServerCountry),
            direct,
            ObservedExit("203.0.113.9", "SE"),
        )
        assertEquals("FI", assertIs<Decision.Verified>(decision).unexpectedFrom)
    }

    @Test
    fun serverCountryStillRejectsDirectExit() {
        assertIs<Decision.Mismatch.EqualsDirect>(
            ExitVerification.decide(
                Expectation("FI", Strength.ServerCountry), direct, ObservedExit(direct, "FI"),
            ),
        )
    }

    @Test
    fun serverCountryWithoutObservedCountryVerifies() {
        val decision = ExitVerification.decide(
            Expectation("FI", Strength.ServerCountry), direct, ObservedExit("203.0.113.9", null),
        )
        assertEquals("FI", assertIs<Decision.Verified>(decision).unexpectedFrom)
    }

    @Test
    fun exitEqualToDirectFailsEvenWhenCountryMatches() {
        val decision = ExitVerification.decide(
            Expectation("DE", Strength.PinnedCountry),
            direct,
            ObservedExit(direct, "DE"),
        )
        assertIs<Decision.Mismatch.EqualsDirect>(decision)
    }

    @Test
    fun dnsOnlyVerifiesWhenExitEqualsDirect() {
        // Standalone DoH profile: direct egress by design, the
        // one exception to the not-direct check.
        assertIs<Decision.Verified>(
            ExitVerification.decide(
                Expectation(strength = Strength.DnsOnly),
                direct,
                ObservedExit(direct, "IR"),
            ),
        )
        // Still fail-closed when the exit cannot be observed.
        assertIs<Decision.Unverifiable>(
            ExitVerification.decide(
                Expectation(strength = Strength.DnsOnly), direct, null,
            ),
        )
    }

    @Test
    fun anyExitVerifiesWhenReachableAndNotDirect() {
        val decision = ExitVerification.decide(
            Expectation(),
            direct,
            ObservedExit("203.0.113.9", "BR"),
        )
        assertIs<Decision.Verified>(decision)
    }

    @Test
    fun anyExitVerifiesWithoutCountryOrDirectBaseline() {
        // Tor/Lantern-style exit with an IP-only observation and a
        // failed pre-connect baseline capture: reachability
        // through the tunnel is the check that remains.
        val decision = ExitVerification.decide(
            Expectation(),
            directIp = null,
            ObservedExit("203.0.113.9", null),
        )
        assertIs<Decision.Verified>(decision)
    }

    @Test
    fun unobservedExitIsUnverifiableNeverVerified() {
        assertIs<Decision.Unverifiable>(
            ExitVerification.decide(Expectation(), direct, null),
        )
        assertIs<Decision.Unverifiable>(
            ExitVerification.decide(Expectation(), direct, ObservedExit(null, "DE")),
        )
        assertIs<Decision.Unverifiable>(
            ExitVerification.decide(Expectation(), direct, ObservedExit("  ", "DE")),
        )
    }

    @Test
    fun expectedCountryWithoutObservedCountryIsUnverifiable() {
        val decision = ExitVerification.decide(
            Expectation("DE", Strength.PinnedCountry),
            direct,
            ObservedExit("203.0.113.9", null),
        )
        assertIs<Decision.Unverifiable>(decision)
    }

    @Test
    fun expectationStrengthPerEngine() {
        assertEquals(
            Expectation("DE", Strength.PinnedCountry),
            ExitVerification.expectationFor(VpnManager.KIND_PSIPHON, "de", "US"),
        )
        assertEquals(
            Expectation("NL", Strength.PinnedCountry),
            ExitVerification.expectationFor(VpnManager.KIND_GEPH, "NL", null),
        )
        assertEquals(
            Expectation("CH", Strength.PinnedCountry),
            ExitVerification.expectationFor(VpnManager.KIND_FIREFOX, "CH", null),
        )
        // Unpinned pin-capable engines degrade to any-exit, they
        // do not inherit the profile country.
        assertEquals(
            Expectation(),
            ExitVerification.expectationFor(VpnManager.KIND_PSIPHON, "", "US"),
        )
        assertEquals(
            Expectation("FI", Strength.ServerCountry),
            ExitVerification.expectationFor(VpnManager.KIND_XRAY, null, "FI"),
        )
        assertEquals(
            Expectation("FI", Strength.ServerCountry),
            ExitVerification.expectationFor(VpnManager.KIND_OPENCONNECT, null, "FI"),
        )
        assertEquals(
            Expectation("FI", Strength.ServerCountry),
            ExitVerification.expectationFor(VpnManager.KIND_IKEV2, null, "FI"),
        )
        // Exit country is network-chosen for these kinds.
        for (kind in listOf(
            VpnManager.KIND_TOR,
            VpnManager.KIND_LANTERN,
            VpnManager.KIND_AETHER,
            VpnManager.KIND_CROSS_CHAIN,
            null,
            "some_future_engine",
        )) {
            assertEquals(
                Expectation(),
                ExitVerification.expectationFor(kind, "DE", "DE"),
                "kind=$kind",
            )
        }
        // Unknown or malformed server country is not an expectation.
        assertEquals(
            Expectation(),
            ExitVerification.expectationFor(VpnManager.KIND_XRAY, null, null),
        )
        assertEquals(
            Expectation(),
            ExitVerification.expectationFor(VpnManager.KIND_XRAY, null, "DEU"),
        )
    }
}
