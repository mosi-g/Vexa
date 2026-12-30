package dev.vexa.vpn.domain.config

/** One network interface as the platform reports it. */
data class LanInterface(
    val name: String,
    val isUp: Boolean,
    val isLoopback: Boolean,
    val isPointToPoint: Boolean,
    val ipv4: List<String>,
)

/**
 * Which interfaces LAN proxy sharing may open on: Wi-Fi and the
 * hotspot only — never mobile data, VPN/TUN, Ethernet, USB
 * tethering or anything else. The shared proxy is then bound to
 * those interfaces' own addresses instead of every interface, so
 * turning sharing on cannot expose it on a network the user did
 * not mean. With no Wi-Fi/hotspot address, sharing stays closed.
 */
object LanShareInterfaces {

    // Android interface names: wlan0 (Wi-Fi client), wlan1 / ap0 /
    // swlan0 / softap0 (hotspot, vendor-dependent).
    private val WIFI_PREFIXES = listOf("wlan", "swlan", "softap", "wifi", "hotspot")

    fun isWifiOrHotspot(name: String): Boolean {
        val iface = name.trim().lowercase()
        if (iface.isEmpty() || iface.startsWith("p2p")) return false
        if (WIFI_PREFIXES.any { prefix ->
                iface.startsWith(prefix) &&
                    (iface.length == prefix.length || iface[prefix.length].isDigit() || iface[prefix.length] == '-')
            }
        ) return true
        // ap0, ap1, ... — but not an unrelated name starting "ap".
        return iface.length > 2 && iface.startsWith("ap") && iface[2].isDigit()
    }

    /** Site-local IPv4 addresses of the Wi-Fi/hotspot interfaces
     *  that are up; the only addresses LAN sharing may bind. */
    fun addresses(interfaces: List<LanInterface>): List<String> =
        interfaces
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && isWifiOrHotspot(it.name) }
            .flatMap { it.ipv4 }
            .filter { isBindable(it) }
            .distinct()
            .sorted()

    /** A private (site-local) IPv4 address — never 0.0.0.0, a
     *  loopback, a link-local or a public/mobile address. */
    fun isBindable(address: String): Boolean {
        val octets = address.trim().split('.')
        if (octets.size != 4) return false
        val values = octets.map { part ->
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return false
            part.toIntOrNull()?.takeIf { it in 0..255 } ?: return false
        }
        return when (values[0]) {
            10 -> true
            172 -> values[1] in 16..31
            192 -> values[1] == 168
            else -> false
        }
    }
}
