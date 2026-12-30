package dev.vexa.vpn.domain.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LanShareInterfacesTest {

    private fun iface(
        name: String,
        vararg ipv4: String,
        up: Boolean = true,
        loopback: Boolean = false,
        pointToPoint: Boolean = false,
    ) = LanInterface(name, up, loopback, pointToPoint, ipv4.toList())

    @Test
    fun wifiAndHotspotNamesAreAccepted() {
        listOf("wlan0", "wlan1", "ap0", "ap1", "swlan0", "softap0", "WLAN0")
            .forEach { assertTrue(LanShareInterfaces.isWifiOrHotspot(it), it) }
    }

    @Test
    fun otherInterfacesAreRejected() {
        listOf(
            "rmnet_data0", "ccmni0", "tun0", "eth0", "rndis0", "usb0",
            "lo", "p2p-wlan0-0", "dummy0", "clat4", "apex0", "",
        ).forEach { assertFalse(LanShareInterfaces.isWifiOrHotspot(it), it) }
    }

    @Test
    fun onlyWifiHotspotAddressesAreOffered() {
        val addresses = LanShareInterfaces.addresses(
            listOf(
                iface("wlan0", "192.168.1.5"),
                iface("ap0", "192.168.43.1"),
                iface("rmnet_data0", "10.64.0.2"),
                iface("tun0", "172.19.0.1"),
                iface("eth0", "192.168.1.9"),
                iface("wlan1", "192.168.49.1", up = false),
                iface("lo", "127.0.0.1", loopback = true),
            ),
        )
        assertEquals(listOf("192.168.1.5", "192.168.43.1"), addresses)
    }

    @Test
    fun nonPrivateAddressesAreNotBindable() {
        listOf("0.0.0.0", "127.0.0.1", "169.254.1.1", "100.64.0.1", "8.8.8.8", "::1", "192.168.1", "192.168.1.999")
            .forEach { assertFalse(LanShareInterfaces.isBindable(it), it) }
        listOf("10.0.0.2", "172.16.0.2", "172.31.255.2", "192.168.43.1")
            .forEach { assertTrue(LanShareInterfaces.isBindable(it), it) }
        assertFalse(LanShareInterfaces.isBindable("172.32.0.2"))
    }

    private val server = ConfigParser.parse(
        "vless://11111111-2222-3333-4444-555555555555@vl.example.com:8443" +
            "?encryption=none&security=tls&sni=vl.example.com&type=tcp#Server",
    )

    private fun lan(addresses: List<String>) = XrayJsonBuilder.LanShare(
        port = 10880,
        username = "vexa",
        password = "secret",
        udp = true,
        auth = true,
        http = true,
        listenAddresses = addresses,
    )

    @Test
    fun xrayLanInboundsBindWifiAddressesOnly() {
        val json = XrayJsonBuilder.build(
            server,
            options = XrayJsonBuilder.BuildOptions(
                appendHttpProxy = true,
                lan = lan(listOf("192.168.1.5", "192.168.43.1")),
            ),
        )
        assertTrue(json.contains(""""listen": "192.168.1.5""""))
        assertTrue(json.contains(""""listen": "192.168.43.1""""))
        assertTrue(json.contains("socks-lan-2"))
        assertFalse(json.contains(""""listen": "0.0.0.0""""))
    }

    @Test
    fun xrayLanSharingStaysClosedWithoutWifi() {
        val noAddress = XrayJsonBuilder.build(
            server,
            options = XrayJsonBuilder.BuildOptions(appendHttpProxy = true, lan = lan(emptyList())),
        )
        assertFalse(noAddress.contains("socks-lan"))

        val wildcard = XrayJsonBuilder.build(
            server,
            options = XrayJsonBuilder.BuildOptions(appendHttpProxy = true, lan = lan(listOf("0.0.0.0"))),
        )
        assertFalse(wildcard.contains("socks-lan"))
        assertFalse(wildcard.contains(""""listen": "0.0.0.0""""))
    }

    @Test
    fun singBoxLanInboundsBindWifiAddressesOnly() {
        val fragment =
            """{"outbounds": [{"type": "vless", "tag": "a", "server": "a.example.com", "server_port": 443}]}"""
        val prepared = SingBoxConfigs.prepareForDesktop(
            fragment,
            socksPort = 10808,
            clashApiPort = 19090,
            lan = lan(listOf("192.168.43.1")),
        )
        assertTrue(prepared.json.contains("192.168.43.1"))
        assertTrue(prepared.json.contains("vexa-lan-socks"))
        assertFalse(prepared.json.contains(""""listen": "0.0.0.0""""))
        assertFalse(prepared.json.contains(""""listen":"0.0.0.0""""))

        val closed = SingBoxConfigs.prepareForDesktop(
            fragment,
            socksPort = 10808,
            clashApiPort = 19090,
            lan = lan(emptyList()),
        )
        assertFalse(closed.json.contains("vexa-lan"))
    }
}
