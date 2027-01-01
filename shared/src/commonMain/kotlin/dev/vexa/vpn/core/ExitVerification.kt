package dev.vexa.vpn.core

/**
 * Verified-exit connection announcement: the pure decision behind
 * the gate that keeps a session in Connecting until the tunnel's
 * actual exit has been observed through the tunnel itself.
 *
 * Strength of the check, per engine kind (see [expectationFor]):
 *
 * - Pinned exit country (Psiphon EgressRegion, Geph exitCountry,
 *   Firefox/Mullvad country): the user explicitly pinned where
 *   traffic must leave, so the observed exit country must match
 *   exactly. Strongest check.
 * - Single-server engines (Xray, sing-box, SSH, OpenConnect,
 *   IKEv2, DNS tunnel, MasterDNS, Rakhsh): the selected profile's
 *   country is only a hint. It may come from a flag emoji in the
 *   name or a geo lookup of a CDN address, so a different or
 *   unknown exit country is reported, never blocked. The exit
 *   must still be reachable and differ from the direct IP.
 * - Any-exit engines (Tor, Lantern, Aether/WARP, unpinned
 *   Psiphon/Geph/Firefox, cross-chains, auto-select): the exit
 *   country is not determinable in advance, so the check is that
 *   an exit is reachable through the tunnel and is not the
 *   pre-connect direct IP. Weaker, but still catches a tunnel
 *   that silently carries nothing (freedom/direct outbound,
 *   dead engine behind a live SOCKS port).
 * - DNS-only DoH profile (the one exception): by design only
 *   DNS is encrypted and traffic egresses direct, so the exit
 *   IP equals the direct IP. The check is that an exit is
 *   reachable through the profile's SOCKS at all (which also
 *   resolves through its DoH server); equality with direct is
 *   expected, never a mismatch. This strength is only ever
 *   assigned to a standalone DoH profile, no other engine.
 *
 * In every case an unobservable exit is a failure, never a pass:
 * announcing Connected on an unverified exit is exactly what this
 * gate exists to prevent.
 */
object ExitVerification {

    enum class Strength { PinnedCountry, ServerCountry, AnyExit, DnsOnly }

    data class Expectation(
        val countryCode: String? = null,
        val strength: Strength = Strength.AnyExit,
    )

    data class ObservedExit(
        val ip: String?,
        val countryCode: String?,
    )

    sealed interface Decision {
        /** [unexpectedFrom] is the listed server country when the exit is elsewhere. */
        data class Verified(
            val exit: ObservedExit,
            val unexpectedFrom: String? = null,
        ) : Decision

        /** The exit was observed and it is not the expected one. */
        sealed interface Mismatch : Decision {
            /** Exit IP equals the pre-connect direct IP: traffic is not in the tunnel. */
            data class EqualsDirect(val exit: ObservedExit) : Mismatch

            data class Country(
                val expected: String,
                val actual: String,
                val exit: ObservedExit,
            ) : Mismatch
        }

        /** The exit could not be observed well enough to decide. Fail closed. */
        data class Unverifiable(val exit: ObservedExit?) : Decision
    }

    private fun countryOrNull(raw: String?): String? =
        raw?.trim()?.uppercase()?.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } }

    private fun ipOrNull(raw: String?): String? =
        raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    /**
     * Which expectation applies to [kind]. [pinnedCountry] is the
     * user-pinned exit country for engines that support pinning;
     * [serverCountry] is the selected profile's country. Kinds not
     * listed, and missing/invalid countries, degrade to AnyExit —
     * never to an invented expectation.
     */
    fun expectationFor(
        kind: String?,
        pinnedCountry: String?,
        serverCountry: String?,
    ): Expectation = when (kind) {
        VpnManager.KIND_PSIPHON,
        VpnManager.KIND_GEPH,
        VpnManager.KIND_FIREFOX,
        -> countryOrNull(pinnedCountry)
            ?.let { Expectation(it, Strength.PinnedCountry) }
            ?: Expectation()

        VpnManager.KIND_XRAY,
        VpnManager.KIND_SINGBOX,
        VpnManager.KIND_SSH,
        VpnManager.KIND_OPENCONNECT,
        VpnManager.KIND_IKEV2,
        VpnManager.KIND_DNS_TUNNEL,
        VpnManager.KIND_MASTERDNS,
        "rakhsh",
        -> countryOrNull(serverCountry)
            ?.let { Expectation(it, Strength.ServerCountry) }
            ?: Expectation()

        // Tor, Lantern, Aether, cross-chain, auto-select and any
        // future kind: exit country is chosen by the network, not
        // by the user, so only reachability + not-direct is checked.
        else -> Expectation()
    }

    fun decide(
        expectation: Expectation,
        directIp: String?,
        exit: ObservedExit?,
    ): Decision {
        val exitIp = ipOrNull(exit?.ip)
            ?: return Decision.Unverifiable(exit)
        val observed = ObservedExit(exitIp, countryOrNull(exit?.countryCode))

        // DNS-only DoH profile: direct egress is the design, so
        // an exit equal to the direct IP verifies (reachability
        // through the SOCKS/DoH path above is the check). Only
        // this strength gets the exception.
        if (expectation.strength == Strength.DnsOnly) {
            return Decision.Verified(observed)
        }

        // Same address as before connecting means the probe did
        // not actually leave through a tunnel exit, whatever
        // country it geolocates to.
        if (ipOrNull(directIp) == exitIp) {
            return Decision.Mismatch.EqualsDirect(observed)
        }

        val expected = countryOrNull(expectation.countryCode)
        if (expected != null && expectation.strength == Strength.ServerCountry) {
            return Decision.Verified(
                observed,
                unexpectedFrom = expected.takeIf {
                    observed.countryCode != it
                },
            )
        }
        if (expected != null) {
            val actual = observed.countryCode
                ?: return Decision.Unverifiable(observed)
            if (actual != expected) {
                return Decision.Mismatch.Country(expected, actual, observed)
            }
        }
        return Decision.Verified(observed)
    }
}

/**
 * Re-verification of an already-connected session after its exit
 * may have changed underneath it: an auto-select member switch, or
 * an underlying-network change. Traffic is already flowing during
 * the probe (there is no bridge left to withhold), so this is
 * detect-and-close, not a hold: the window between the switch and
 * the decision is documented, and a bad decision closes it by
 * holding traffic on the kill-switch TUN.
 *
 * A definite mismatch (wrong pinned country, exit equals the
 * direct IP) closes immediately. An unverifiable probe is weaker
 * evidence — the lookup service may be briefly unreachable through
 * a healthy tunnel — so it is retried a bounded number of times
 * with the user warned, and only then treated as a failure. It is
 * never silently ignored: a session whose exit cannot be observed
 * does not stay Connected on trust.
 */
object ExitReverification {

    /** Total probes before an unverifiable exit closes the session. */
    const val MAX_ATTEMPTS = 3

    enum class Trigger { AutoSelectSwitch, NetworkChange }

    enum class Action {
        /** Exit observed and acceptable; session continues. */
        Continue,

        /** Unverifiable so far; probe again after a pause. */
        Retry,

        /** Definite mismatch, or unverifiable for good: hold/stop. */
        Close,
    }

    fun actionFor(decision: ExitVerification.Decision, attempt: Int): Action =
        when (decision) {
            is ExitVerification.Decision.Verified -> Action.Continue
            is ExitVerification.Decision.Mismatch -> Action.Close
            is ExitVerification.Decision.Unverifiable ->
                if (attempt < MAX_ATTEMPTS) Action.Retry else Action.Close
        }
}
