package dev.vexa.vpn.platform

import dev.vexa.vpn.domain.config.LanInterface
import dev.vexa.vpn.domain.config.LanShareInterfaces
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * The addresses LAN sharing may use: the Wi-Fi/hotspot interfaces'
 * own site-local IPv4 addresses only (see [LanShareInterfaces]).
 * Mobile data, TUN, Ethernet and tethering interfaces are never
 * listed, so neither the settings screen nor the generated core
 * config can offer or bind the shared proxy on them.
 */
object LanAddresses {
    fun ipv4(): List<String> = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().map { ni ->
            LanInterface(
                name = ni.name.orEmpty(),
                isUp = runCatching { ni.isUp }.getOrDefault(false),
                isLoopback = runCatching { ni.isLoopback }.getOrDefault(true),
                isPointToPoint = runCatching { ni.isPointToPoint }.getOrDefault(true),
                ipv4 = ni.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .mapNotNull { it.hostAddress },
            )
        }
        LanShareInterfaces.addresses(interfaces)
    }.getOrDefault(emptyList())
}
