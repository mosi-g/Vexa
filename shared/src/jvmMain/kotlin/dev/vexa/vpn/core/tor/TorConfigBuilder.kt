package dev.vexa.vpn.core.tor

import dev.vexa.vpn.domain.model.AppSettings
import java.io.File

object TorConfigBuilder {
    const val SOCKS_PORT = dev.vexa.vpn.domain.config.LocalPorts.TOR_SOCKS

    data class Transports(
        val obfs: String?,
        val snowflake: String?,
        val conjure: String?,
    ) {
        companion object {
            fun android(nativeLibDir: String) = Transports(
                obfs = "$nativeLibDir/libobfs4proxy.so",
                snowflake = "$nativeLibDir/libsnowflake.so",
                conjure = "$nativeLibDir/libconjure.so",
            )
        }
    }

    private val PROXY_CAPABLE_TRANSPORTS = setOf("obfs4", "obfs3", "scramblesuit", "meek_lite", "webtunnel", "snowflake", "vanilla")

    fun supportsUpstreamProxy(settings: AppSettings): Boolean =
        settings.torBridgesMode == "none" || settings.torBridgeTransport in PROXY_CAPABLE_TRANSPORTS

    fun build(
        settings: AppSettings,
        nativeLibDir: String,
        torDir: File,
        dataDir: File,
        upstreamSocksPort: Int? = null,
        transports: Transports = Transports.android(nativeLibDir),
        dnsPort: Int? = null,
        socksPort: Int = SOCKS_PORT,
        // Unix domain socket in app-private storage: Tor's only
        // SOCKS listener then, reached through the authenticated
        // TorSocksProxy bridge. Null keeps the loopback TCP form
        // for callers/tests that have no private socket path.
        socksUnixPath: String? = null,
        // Token for an authenticated upstream carrier (cross-chain
        // Xray/SSH/Firefox/Tor outer). Tor's Socks5Proxy takes
        // username/password; null when the carrier cannot auth.
        upstreamSocksUser: String? = null,
        upstreamSocksPass: String? = null,
    ): String =
        buildString {
            val isolation = buildString {
                if (settings.torIsolateDestAddr) append(" IsolateDestAddr")
                if (settings.torIsolateDestPort) append(" IsolateDestPort")
            }
            // Every other Tor listener explicitly off: SocksPort
            // takes no password (its SOCKS credentials are
            // stream-isolation labels, not authentication), so
            // Tor listens only on a unix socket in app-private
            // storage, behind the authenticated TorSocksProxy
            // bridge; a control/HTTP/trans port would be an extra
            // unauthenticated surface for other apps. The TCP
            // loopback form remains only for callers with no
            // private socket path (tests), on an ephemeral port.
            if (socksUnixPath != null) {
                appendLine("SocksPort unix:$socksUnixPath$isolation")
            } else {
                appendLine("SocksPort 127.0.0.1:$socksPort$isolation")
            }
            appendLine("DNSPort ${dnsPort?.let { "127.0.0.1:$it" } ?: "0"}")
            appendLine("ControlPort 0")
            appendLine("HTTPTunnelPort 0")
            appendLine("TransPort 0")
            appendLine("NATDPort 0")
            appendLine("RunAsDaemon 0")
            appendLine("ClientOnly 1")
            appendLine("Schedulers Vanilla")
            appendLine("DataDirectory ${dataDir.absolutePath}")
            appendLine("GeoIPFile ${File(torDir, "geoip").absolutePath}")
            appendLine("GeoIPv6File ${File(torDir, "geoip6").absolutePath}")
            appendLine("Log notice stdout")
            appendLine("DormantCanceledByStartup 1")
            appendLine("AutomapHostsOnResolve 1")
            appendLine("CircuitsAvailableTimeout 86400")

            if (upstreamSocksPort != null && upstreamSocksPort > 0 && supportsUpstreamProxy(settings)) {
                appendLine("Socks5Proxy 127.0.0.1:$upstreamSocksPort")
                if (!upstreamSocksUser.isNullOrBlank()) {
                    appendLine("Socks5ProxyUsername $upstreamSocksUser")
                    appendLine("Socks5ProxyPassword ${upstreamSocksPass.orEmpty()}")
                }
            }

            appendLine("VirtualAddrNetworkIPv4 ${settings.torVirtualAddrNetwork}")
            appendLine("HardwareAccel ${settings.torHardwareAccel.b}")
            appendLine("AvoidDiskWrites ${settings.torAvoidDiskWrites.b}")
            appendLine("ConnectionPadding ${settings.torConnectionPadding.b}")
            appendLine("ReducedConnectionPadding ${settings.torReducedConnectionPadding.b}")
            if (settings.torFascistFirewall) appendLine("FascistFirewall 1")
            appendLine("NewCircuitPeriod ${settings.torNewCircuitPeriod}")
            appendLine("MaxCircuitDirtiness ${settings.torMaxCircuitDirtiness}")
            appendLine("DormantClientTimeout ${settings.torDormantClientTimeout.coerceAtLeast(10)} minutes")
            appendLine("EnforceDistinctSubnets ${settings.torEnforceDistinctSubnets.b}")
            if (settings.torTrackHostExits) appendLine("TrackHostExits .")
            appendLine("ClientUseIPv4 ${settings.torClientUseIPv4.b}")
            appendLine("ClientUseIPv6 ${settings.torClientUseIPv6.b}")

            node("EntryNodes", settings.torEntryNodes)
            node("ExitNodes", settings.torExitNodes)
            node("ExcludeNodes", settings.torExcludeNodes)
            node("ExcludeExitNodes", settings.torExcludeExitNodes)
            appendLine("StrictNodes ${if (settings.torStrictNodes) 1 else 0}")

            appendBridges(settings, transports, torDir)
        }

    private val Boolean.b: Int get() = if (this) 1 else 0

    private fun StringBuilder.node(directive: String, codes: String) {
        val v = codes.trim()
        if (v.isNotEmpty()) appendLine("$directive $v")
    }

    private fun StringBuilder.appendBridges(settings: AppSettings, transports: Transports, torDir: File) {
        if (settings.torBridgesMode == "none") {
            appendLine("UseBridges 0")
            return
        }
        transports.obfs?.let { appendLine("ClientTransportPlugin obfs4,obfs3,scramblesuit,meek_lite,webtunnel exec $it") }
        transports.snowflake?.let { appendLine("ClientTransportPlugin snowflake exec $it") }
        transports.conjure?.let { appendLine("ClientTransportPlugin conjure exec $it") }
        // No dnstt plugin line: upstream dnstt-client has no
        // pluggable-transport mode, so Tor could never launch it.

        val transport = settings.torBridgeTransport
        val lines = if (settings.torBridgesMode == "own") {
            settings.torOwnBridges.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        } else if (transport == "snowflake") {
            SnowflakeConfigurator.bridgeLines(settings.torSnowflakeRendezvous, settings.torSnowflakeStun)
        } else {
            val defaults = defaultBridges(torDir, transport)
            val enabled = settings.torEnabledBridges.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            defaults.filter { it in enabled }.ifEmpty { defaults }
        }
        // Tor rejects UseBridges 1 with zero Bridge lines outright
        // (e.g. vanilla transport with no vanilla defaults, or an
        // empty own-bridges list); fall back to direct instead of
        // handing the core a config it refuses to start with.
        appendLine("UseBridges ${if (lines.isEmpty()) 0 else 1}")
        lines.forEach { appendLine("Bridge $it") }
    }

    private fun defaultBridges(torDir: File, transport: String): List<String> {
        val all = runCatching { File(torDir, "bridges_default.lst").readLines() }.getOrDefault(emptyList())
            .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        return if (transport == "vanilla") {
            all.filter { line ->
                val first = line.substringBefore(' ')
                first.contains(':') && !line.substringBefore(' ').any { it.isLetter() }
            }
        } else {
            all.filter { it.startsWith("$transport ") }
        }
    }
}
