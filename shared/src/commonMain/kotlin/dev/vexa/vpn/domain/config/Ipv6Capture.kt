package dev.vexa.vpn.domain.config

/**
 * IPv6 capture-always policy (pure decisions; the TUN builders in
 * the app module apply them).
 *
 * Before this, the IPv6 setting controlled whether the TUN had an
 * IPv6 address and routes at all: with it off (the default), a
 * dual-stack network carried IPv6 traffic around the TUN, direct.
 * Now the TUN always captures IPv6 (address + routes); the setting
 * only decides whether captured IPv6 is forwarded through the
 * tunnel or dropped/blackholed inside it. Dropping can add a
 * Happy-Eyeballs delay before apps fall back to IPv4; that is the
 * documented price of not leaking, and the settings summary says
 * so.
 */
object Ipv6Capture {

    /** One TUN route: address + prefix length. */
    data class Route(val address: String, val prefixLength: Int)

    /**
     * Synthetic ULA handed to the OpenConnect TUN when the gateway
     * gives no usable IPv6 (none assigned, profile disables it, or
     * the IPv6 setting is off). The address is never assigned by
     * the gateway, so packets sourced from it are dropped there;
     * its only job is to make the ::/0 route installable so IPv6
     * is captured instead of bypassing the TUN.
     */
    const val OPENCONNECT_SYNTHETIC_ADDRESS = "fd00:7665:7861::1"
    const val OPENCONNECT_SYNTHETIC_PREFIX = 128

    /** Synthetic ULA for a sing-box TUN inbound that has no IPv6. */
    const val SINGBOX_SYNTHETIC_ADDRESS = "fdfe:dcba:9876::1/126"

    /**
     * IPv6 routes for the service TUN, unconditional on the IPv6
     * setting. LAN bypass keeps unique-local/link-local traffic
     * direct (exactly like the IPv4 private ranges) while global
     * unicast (2000::/3, the allocated global range) is captured;
     * without bypass everything is captured.
     */
    fun tunRoutes(bypassLan: Boolean): List<Route> =
        if (bypassLan) {
            listOf(Route("2000::", 3), Route("fc00::", 18))
        } else {
            listOf(Route("::", 0))
        }

    /** Whether captured IPv6 may be forwarded (vs dropped). */
    fun forwardIpv6(enableIpv6: Boolean): Boolean = enableIpv6

    /**
     * OpenConnect: the gateway's IPv6 is usable only when the
     * setting allows IPv6, the profile does not disable it, and
     * the gateway actually assigned an address. Otherwise the TUN
     * gets the synthetic ULA and a capture route, and IPv6 drops.
     */
    fun openConnectGatewayIpv6Usable(
        enableIpv6: Boolean,
        profileDisablesIpv6: Boolean,
        gatewayAddress6: String?,
    ): Boolean =
        enableIpv6 && !profileDisablesIpv6 && !gatewayAddress6.isNullOrBlank()

    /** Whether libopenconnect should be told to disable IPv6. */
    fun openConnectDisableIpv6(
        enableIpv6: Boolean,
        profileDisablesIpv6: Boolean,
    ): Boolean = !enableIpv6 || profileDisablesIpv6
}
