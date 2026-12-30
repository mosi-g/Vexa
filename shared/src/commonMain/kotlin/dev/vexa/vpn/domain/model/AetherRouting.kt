package dev.vexa.vpn.domain.model

import kotlinx.serialization.Serializable

/**
 * Which sections run over Aether (the setup page's OVER AETHER
 * switches). A section that is on means both halves of it travel
 * inside the Aether tunnel:
 *
 * - fetching its configs (subscription link, account server list,
 *   WARP registration, endpoint scan) goes through a short-lived
 *   Aether carrier's SOCKS front, and
 * - connecting to one of its profiles chains that profile inside
 *   Aether (see ConfigRepository.aetherShape), exactly like the
 *   Windscribe/Proton over-Aether mode always did.
 *
 * Fail-closed throughout: when a section is on but the Aether core
 * is missing or the carrier never comes up, the fetch/connection
 * fails instead of leaking direct. Turning a section off returns
 * it to the ordinary direct path (still tunnel-SOCKS while a VPN
 * session is up, per VpnManager.sensitiveSocksPort).
 *
 * This replaces the old single [AppSettings.routeOverAether]
 * switch. The legacy flag is kept as the migration source: an
 * install that had it on keeps every section on (the per-section
 * fields start unset and inherit it). Psiphon and Tor each have
 * their own section switch (both used to follow other sections,
 * which made them ride Aether whenever e.g. Proton was on, with
 * no way to turn just one of them off).
 */
// Amnezia deliberately has no section: it is itself a WARP-like
// tunnel, so chaining it inside Aether (also WARP/MASQUE) buys
// nothing. Its profiles run their normal own path.
enum class AetherRouteTarget { Subscriptions, Windscribe, Proton, Firefox, Psiphon, Tor }

@Serializable
data class AetherRouting(
    val subscriptions: Boolean = false,
    val windscribe: Boolean = false,
    val proton: Boolean = false,
    val firefox: Boolean = false,
    val psiphon: Boolean = false,
    val tor: Boolean = false,
) {
    fun enabled(target: AetherRouteTarget): Boolean = when (target) {
        AetherRouteTarget.Subscriptions -> subscriptions
        AetherRouteTarget.Windscribe -> windscribe
        AetherRouteTarget.Proton -> proton
        AetherRouteTarget.Firefox -> firefox
        AetherRouteTarget.Psiphon -> psiphon
        AetherRouteTarget.Tor -> tor
    }

    fun with(target: AetherRouteTarget, value: Boolean): AetherRouting = when (target) {
        AetherRouteTarget.Subscriptions -> copy(subscriptions = value)
        AetherRouteTarget.Windscribe -> copy(windscribe = value)
        AetherRouteTarget.Proton -> copy(proton = value)
        AetherRouteTarget.Firefox -> copy(firefox = value)
        AetherRouteTarget.Psiphon -> copy(psiphon = value)
        AetherRouteTarget.Tor -> copy(tor = value)
    }

    /** Any section on (the legacy flag's meaning). */
    val any: Boolean
        get() = subscriptions || windscribe || proton || firefox || psiphon || tor

    /** Any account/subscription section on. Psiphon/Tor alone do
     * not drag global Auto over Aether. */
    val anyAccountSection: Boolean
        get() = subscriptions || windscribe || proton || firefox

    companion object {
        /** Every section in [value]: the legacy global switch. */
        fun all(value: Boolean): AetherRouting = AetherRouting(
            subscriptions = value,
            windscribe = value,
            proton = value,
            firefox = value,
            psiphon = value,
            tor = value,
        )
    }
}

/**
 * Process-wide view of the user's over-Aether section choices,
 * synced from AppSettings whenever settings load or change (see
 * SettingsRepository). Defaults are all-off, matching a fresh
 * install with the legacy switch off, so a background job that
 * runs before any UI sync never routes a section over Aether the
 * user did not ask for -- and an old install's legacy "on" is
 * applied by the settings sync before any fetch can run.
 */
object AetherRoutingState {
    @Volatile
    var current: AetherRouting = AetherRouting()
        private set

    fun update(routing: AetherRouting) {
        current = routing
    }

    fun enabled(target: AetherRouteTarget): Boolean = current.enabled(target)
}

/**
 * The effective section switches for these settings. A section the
 * user has never touched (null field) inherits the legacy global
 * [AppSettings.routeOverAether], so upgrading with the old switch
 * on keeps Windscribe/Proton/Tor/Psiphon over Aether exactly as
 * before, and the other sections join them until switched off
 * individually. Psiphon's unset field likewise inherits the
 * legacy flag, so its new switch shows the state it was already
 * in and can then be turned off on its own.
 */
fun AppSettings.aetherRouting(): AetherRouting {
    val subscriptions = aetherRouteSubscriptions ?: routeOverAether
    val windscribe = aetherRouteWindscribe ?: routeOverAether
    val proton = aetherRouteProton ?: routeOverAether
    val firefox = aetherRouteFirefox ?: routeOverAether
    return AetherRouting(
        subscriptions = subscriptions,
        windscribe = windscribe,
        proton = proton,
        firefox = firefox,
        psiphon = aetherRoutePsiphon ?: routeOverAether,
        // Tor followed "any account section on" before it had its
        // own switch; an unset field keeps exactly that state.
        tor = aetherRouteTor ?: (subscriptions || windscribe || proton || firefox),
    )
}

/**
 * Record [routing] as the explicit per-section choice. The legacy
 * [AppSettings.routeOverAether] becomes "any section on", which is
 * what the account sheets' initial mode keeps reading.
 */
fun AppSettings.withAetherRouting(routing: AetherRouting): AppSettings = copy(
    aetherRouteSubscriptions = routing.subscriptions,
    aetherRouteWindscribe = routing.windscribe,
    aetherRouteProton = routing.proton,
    aetherRouteFirefox = routing.firefox,
    aetherRoutePsiphon = routing.psiphon,
    aetherRouteTor = routing.tor,
    routeOverAether = routing.any,
)

/**
 * The over-Aether section a subscription belongs to, from its
 * stored kind (Subscription.KIND_* literals; blank = a plain link
 * subscription). Null for account kinds with no section switch
 * (Lantern, Geph, Rakhsh, WhiteDNS panel links are fetched as
 * subscription links but their profiles are DNS tunnels that
 * cannot dial through a carrier, so they get no section).
 */
fun aetherSectionOfKind(kind: String): AetherRouteTarget? = when (kind) {
    "" -> AetherRouteTarget.Subscriptions
    "windscribe" -> AetherRouteTarget.Windscribe
    "proton" -> AetherRouteTarget.Proton
    "firefox" -> AetherRouteTarget.Firefox
    // "amnezia-warp" deliberately maps to no section (see
    // AetherRouteTarget): Amnezia runs its normal own path even
    // for installs that had its old section switched on.
    else -> null
}
