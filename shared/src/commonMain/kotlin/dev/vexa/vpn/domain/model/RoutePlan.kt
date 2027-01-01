package dev.vexa.vpn.domain.model

/**
 * The one routing decision connect, ping and the servers UI all
 * read, so the three can never disagree about how a profile
 * reaches the internet.
 *
 * Every hop is exactly one of:
 *  - [Mode.Direct]: this hop dials the real network itself.
 *  - [Mode.Carrier]: this hop dials through the named carrier
 *    hop; it must never fall back to direct.
 *  - [Mode.Blocked]: this hop cannot run as selected; connecting
 *    or probing it would leak or mislead, so both fail closed.
 *
 * [Reason] says why, in terms the UI can label: an explicit
 * manual chain's first hop is Direct *because the user built it
 * that way* (a section switch does not wrap hand-built chains),
 * a global Auto group rides Aether because an account section is
 * on, and an explicit direct routing rule stays direct even
 * inside a carrier — labeled, never silent.
 */
data class RoutePlan(
    val hops: List<Hop>,
    /** An enabled explicit direct routing rule exists; matching
     *  traffic leaves direct by the user's own rule, labeled in
     *  the UI next to the hop mode. */
    val directRule: Boolean = false,
    /** Over-Aether was selected for this profile (own switch,
     *  account meta, section, global Auto), even when the hop is
     *  Blocked: ping paths that cannot ride the carrier fail
     *  closed instead of probing direct. */
    val overAetherSelected: Boolean = false,
) {
    enum class Mode { Direct, Carrier, Blocked }

    enum class Reason {
        /** Plain profile, nothing wraps it. */
        PlainProfile,

        /** Hand-built proxy chain: first hop dials direct, each
         *  later hop dials through the previous one. Section
         *  switches deliberately do not wrap manual chains. */
        ExplicitManualChain,

        /** Hand-built cross-chain: outer dials direct, inner
         *  dials through the outer. */
        ExplicitCrossChain,

        /** The profile's own over-Aether switch (Psiphon/Tor). */
        OverAetherProfile,

        /** Account meta says over Aether (Windscribe/Proton). */
        OverAetherAccount,

        /** Its subscription section's over-Aether switch is on. */
        OverAetherSection,

        /** Global Auto: an account section is on, so the whole
         *  group rides Aether, members from plain sections
         *  included. Psiphon/Tor-only switches do not drag it. */
        GlobalAutoOverAether,

        /** Global Auto with no account section on. */
        GlobalAutoDirect,

        /** Selected to ride a carrier it cannot dial through. */
        CannotDialThroughCarrier,

        /** The carrier itself cannot carry a chain. */
        CarrierCannotCarry,

        /** A chain member profile is missing. */
        MissingMember,

        /** UDP inner over a carrier that cannot relay it. */
        UdpUnsupported,

        /** Chain validation refused the shape. */
        InvalidChain,
    }

    data class Hop(
        val profileId: String?,
        val name: String,
        val mode: Mode,
        val reason: Reason,
        /** Carrier hop name when [mode] is [Mode.Carrier]. */
        val carrierName: String? = null,
    )

    val blocked: Hop? get() = hops.firstOrNull { it.mode == Mode.Blocked }

    val isBlocked: Boolean get() = blocked != null

    /** True when any hop must ride a carrier (ping must too). */
    val requiresCarrier: Boolean get() = hops.any { it.mode == Mode.Carrier }

    /** The hop the user picked (last hop = exit side). */
    val exitHop: Hop? get() = hops.lastOrNull()
}
