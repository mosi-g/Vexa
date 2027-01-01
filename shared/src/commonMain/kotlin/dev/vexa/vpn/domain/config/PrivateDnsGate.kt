package dev.vexa.vpn.domain.config

/**
 * Strict Private DNS gate (pure decision; the Android reader is
 * `PrivateDnsStatus` in the app module).
 *
 * Android's Private DNS (DNS-over-TLS, port 853) is served by the
 * system resolver on the underlying network, outside the VPN TUN:
 * with a strict (hostname) Private DNS configured, name lookups
 * leave the device direct even while the tunnel is up, exposing
 * every queried name to the configured resolver and the local
 * network path. Opportunistic ("automatic") mode leaks the same
 * way whenever it has actually negotiated DoT with the network's
 * resolver, so an active opportunistic session is gated too;
 * opportunistic-but-inactive is allowed and re-checked on every
 * network change, because activation is per-network.
 *
 * Confirmation is session-only by design: the caller keeps it in
 * memory for one connect session and never persists it, so a
 * tile/boot/always-on start (no UI to confirm in) is blocked with
 * an explanation instead of silently inheriting an old "connect
 * anyway". Proxy-only sessions have no TUN and make no promise
 * about other apps' DNS, so they are exempt; every TUN session
 * (including platform IKEv2) is gated.
 */
object PrivateDnsGate {

    enum class Mode { Off, Opportunistic, Strict, Unknown }

    data class Snapshot(
        val mode: Mode = Mode.Unknown,
        /** LinkProperties.isPrivateDnsActive on the underlying network. */
        val active: Boolean = false,
        val serverName: String? = null,
    )

    sealed interface Decision {
        data object Allow : Decision

        /** [snapshot] is what blocked, for the message/log. */
        data class Block(val snapshot: Snapshot) : Decision
    }

    /** Settings.Global.PRIVATE_DNS_MODE values. */
    fun parseMode(raw: String?): Mode = when (raw?.trim()?.lowercase()) {
        "off" -> Mode.Off
        "opportunistic" -> Mode.Opportunistic
        "hostname" -> Mode.Strict
        else -> Mode.Unknown
    }

    fun decide(
        snapshot: Snapshot,
        confirmedForSession: Boolean,
        proxyOnly: Boolean,
    ): Decision {
        if (proxyOnly || confirmedForSession) return Decision.Allow
        return when (snapshot.mode) {
            // A configured strict hostname is gated even when the
            // current network has not validated it yet: the system
            // resolver will use it (or fail names) outside the TUN,
            // and a network change can activate it mid-session.
            Mode.Strict -> Decision.Block(snapshot)
            Mode.Opportunistic ->
                if (snapshot.active) Decision.Block(snapshot) else Decision.Allow
            // Off, and Unknown (unreadable setting): no evidence of
            // a DoT resolver bypassing the tunnel. Unknown never
            // invents a block that would brick every connect on a
            // ROM that hides the setting; the port-853 rules in the
            // generated Xray/sing-box configs still stop app-level
            // DoT inside the tunnel.
            Mode.Off, Mode.Unknown -> Decision.Allow
        }
    }
}
