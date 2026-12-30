package dev.vexa.vpn.core

/**
 * Whether a live session can move to another profile behind the
 * service's fresh blocking TUN, with no direct-traffic gap.
 *
 * The live session decides, not the current settings alone: a
 * proxy-only session stays proxy-only even if RunMode was changed
 * while it was running, and platform IKEv2 owns its interface
 * outside our VpnService. Anything else falls back to the old
 * stop-then-start switch.
 */
object ServerSwitchPolicy {

    fun canSwitchWithoutGap(
        liveSessionHasTun: Boolean,
        liveKind: String?,
        ikev2Active: Boolean,
        targetSystemIkev2: Boolean,
        proxyOnlyMode: Boolean,
        vpnPermissionGranted: Boolean,
    ): Boolean =
        liveSessionHasTun &&
            liveKind != VpnManager.KIND_IKEV2 &&
            !ikev2Active &&
            !targetSystemIkev2 &&
            !proxyOnlyMode &&
            vpnPermissionGranted
}
