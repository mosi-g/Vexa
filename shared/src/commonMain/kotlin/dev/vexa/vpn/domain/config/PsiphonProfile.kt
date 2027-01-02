package dev.vexa.vpn.domain.config

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

@Serializable
data class PsiphonProfile(

    val country: String = "",

    val mode: String = PsiphonConfigBuilder.MODE_AUTO,

    val cdnIps: String = "",

    val cdnSni: String = "",

    // Simultaneous tunnel-establishment workers (Psiphon's TunnelPoolSize).
    // Defaulted so profiles saved before this field existed still load.
    val workers: Int = PsiphonConfigBuilder.DEFAULT_WORKERS,

    // Run Psiphon itself inside the Aether tunnel (the planners chain it
    // over Aether internally; no chain profile is shown). Defaulted so
    // profiles saved before this field existed still load, as direct.
    val overAether: Boolean = false,

    // Which existing Aether profile carries it when [overAether]; blank =
    // first Aether profile, or an auto-created MASQUE/HTTP3 default when
    // there is none. Defaulted so older saved profiles still load.
    val aetherProfileId: String = "",
)

object PsiphonConfigBuilder {
    const val MODE_AUTO = "auto"
    const val MODE_CDN_AUTO = "cdn-auto"
    const val MODE_CDN = "cdn"
    const val MODE_DIRECT = "direct"

    val MODES = listOf(MODE_AUTO, MODE_CDN_AUTO, MODE_CDN, MODE_DIRECT)

    const val DEFAULT_WORKERS = 30

    /** Worker counts the sheet offers; anything else snaps to the nearest. */
    val WORKERS = listOf(30, 50, 70, 100, 150, 200, 300)

    fun snapWorkers(raw: Int): Int =
        WORKERS.minByOrNull { kotlin.math.abs(it - raw) } ?: DEFAULT_WORKERS

    // Fronted-meek family only. The FRONTED-MEEK-CDN-* protocol
    // names are Shir o Khorshid fork additions and upstream
    // psiphon-tunnel-core rejects them at config load (fatal), so
    // they are never emitted. The FrontedMeekCDN*/dial-override
    // keys below are also fork additions: upstream ignores unknown
    // keys, a fork core honours them. The manual CDN IP/domain
    // fields therefore only take effect on a core that knows the
    // keys; on the upstream core cdn/cdn-auto mean fronted-meek
    // with the core's own fronting addresses.
    private val FRONTED_PROTOCOLS = listOf(
        "FRONTED-MEEK-OSSH",
        "FRONTED-MEEK-HTTP-OSSH",
        "FRONTED-MEEK-QUIC-OSSH",
    )

    private val NON_INPROXY_PROTOCOLS = listOf(
        "SSH", "OSSH", "TLS-OSSH",
        "UNFRONTED-MEEK-OSSH", "UNFRONTED-MEEK-HTTPS-OSSH", "UNFRONTED-MEEK-SESSION-TICKET-OSSH",
        "QUIC-OSSH", "SHADOWSOCKS-OSSH",
        "FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH", "FRONTED-MEEK-QUIC-OSSH",
    )

    private const val PROPAGATION_CHANNEL_ID = "FFFFFFFFFFFFFFFF"
    private const val SPONSOR_ID = "FFFFFFFFFFFFFFFF"

    private const val SERVER_LIST_URL =
        "https://s3.amazonaws.com//psiphon/web/mjr4-p23r-puwl/server_list_compressed"

    private const val SERVER_LIST_SIGNATURE_KEY =
        "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH" +
            "5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5" +
            "OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42Kcot" +
            "LFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6" +
            "/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7G" +
            "stZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1O" +
            "geF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8" +
            "u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz" +
            "31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xal" +
            "KxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM="

    // Unknown/legacy values fall back to auto, so profiles saved before
    // cdn-auto existed (auto/cdn/direct) keep parsing unchanged.
    fun mode(raw: String): String = when (raw.trim()) {
        MODE_CDN_AUTO -> MODE_CDN_AUTO
        MODE_CDN -> MODE_CDN
        MODE_DIRECT -> MODE_DIRECT
        else -> MODE_AUTO
    }

    /** Manual CDN edge IPs/CIDRs, split on comma/space/semicolon/newline. */
    fun cdnIpList(raw: String): List<String> =
        raw.split(',', ' ', ';', '\n', '\t').map { it.trim() }
            .filter { it.isNotEmpty() }.distinct()

    /** Manual CDN domains (SNI), same separators as [cdnIpList]. */
    fun cdnSniList(raw: String): List<String> =
        raw.split(',', ' ', ';', '\n', '\t').map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }.distinct()

    private fun isIpOrCidr(value: String): Boolean {
        val host = value.substringBefore('/')
        val prefix = value.substringAfter('/', "")
        if (prefix.isNotEmpty() && (prefix.toIntOrNull() !in 0..32)) return false
        if (host.contains(':')) return host.all { it in "0123456789abcdefABCDEF:." }
        val parts = host.split('.')
        return parts.size == 4 && parts.all { (it.toIntOrNull() ?: -1) in 0..255 }
    }

    private fun isDomain(value: String): Boolean =
        value.length in 3..253 && value.contains('.') &&
            value.all { it.isLetterOrDigit() || it == '-' || it == '.' } &&
            !value.startsWith('.') && !value.endsWith('.') && !value.contains("..")

    // Manual CDN fields are optional (empty = the core's own
    // fronting), but anything typed must parse: a typo'd IP/domain
    // silently ignored would look like the field does nothing.
    fun isValid(rawMode: String, cdnIps: String, cdnSni: String): Boolean {
        if (mode(rawMode) != MODE_CDN && mode(rawMode) != MODE_CDN_AUTO) return true
        return cdnIpList(cdnIps).all { isIpOrCidr(it) } &&
            cdnSniList(cdnSni).all { isDomain(it) }
    }

    fun isValid(profile: PsiphonProfile): Boolean =
        isValid(profile.mode, profile.cdnIps, profile.cdnSni)

    @OptIn(ExperimentalEncodingApi::class)
    fun build(profile: PsiphonProfile, dataDirPath: String, socksPort: Int, httpPort: Int): String {
        val region = profile.country.trim().uppercase()
        val config = buildJsonObject {
            put("PropagationChannelId", PROPAGATION_CHANNEL_ID)
            put("SponsorId", SPONSOR_ID)
            put("ClientVersion", "1")
            put("DataRootDirectory", dataDirPath)
            put("LocalSocksProxyPort", socksPort)
            put("LocalHttpProxyPort", httpPort)
            put("EmitDiagnosticNotices", true)
            put("EmitDiagnosticNetworkParameters", true)

            if (region.isNotEmpty()) put("EgressRegion", region)

            putJsonArray("RemoteServerListURLs") {
                addJsonObject {
                    put("URL", Base64.encode(SERVER_LIST_URL.encodeToByteArray()))
                }
            }
            put("RemoteServerListSignaturePublicKey", SERVER_LIST_SIGNATURE_KEY)

            put("InproxyTunnelProtocolPreferProbability", 0.0)
            put("InproxyTunnelProtocolSelectionProbability", 0.0)

            // TunnelPoolSize is the pool of simultaneous tunnel
            // establishments: more workers race more servers/protocols at
            // once, so a working tunnel is usually found (and tested)
            // faster, at the cost of more dials, battery and data. Applied
            // in every mode -- establishment racing helps auto/direct just
            // as much as the CDN modes.
            put("TunnelPoolSize", snapWorkers(profile.workers))

            when (mode(profile.mode)) {
                MODE_CDN_AUTO, MODE_CDN -> {
                    // Fronted-meek protocols only, tactics off so no
                    // tactics round-trip delays establishment.
                    putJsonArray("LimitTunnelProtocols") { FRONTED_PROTOCOLS.forEach { add(it) } }
                    put("DisableTactics", true)
                    // Manual CDN edge IP/domain from the sheet.
                    // Fork-core keys (see FRONTED_PROTOCOLS note):
                    // upstream ignores them, a CDN-fronting core
                    // dials these edges with this SNI.
                    val ips = cdnIpList(profile.cdnIps).filter { isIpOrCidr(it) }
                    val snis = cdnSniList(profile.cdnSni).filter { isDomain(it) }
                    if (ips.isNotEmpty() || snis.isNotEmpty()) {
                        put("FrontedMeekDialOverridesProbability", 1.0)
                        if (ips.isNotEmpty()) {
                            putJsonArray("FrontedMeekDialOverrides") {
                                ips.take(20).forEachIndexed { index, ip ->
                                    addJsonObject {
                                        put("OverrideID", "vexa-cdn-${index + 1}")
                                        putJsonArray("DialAddresses") {
                                            add(ip.substringBefore('/'))
                                        }
                                        snis.firstOrNull()?.let { put("SNIServerName", it) }
                                        putJsonArray("VerifyServerNames") {
                                            snis.forEach { add(it) }
                                            add(ip.substringBefore('/'))
                                        }
                                        putJsonArray("ALPNProtocols") {
                                            add("h2"); add("http/1.1")
                                        }
                                    }
                                }
                            }
                            put("FrontedMeekCDNScanSpec", buildJsonObject {
                                putJsonArray("IPCandidates") { ips.forEach { add(it) } }
                                if (snis.isNotEmpty()) {
                                    putJsonArray("SNIServerNames") { snis.forEach { add(it) } }
                                }
                            })
                        }
                    }
                }
                MODE_DIRECT -> {
                    putJsonArray("LimitTunnelProtocols") { NON_INPROXY_PROTOCOLS.forEach { add(it) } }
                    put("DisableTactics", true)
                }
                // Auto: Psiphon picks the protocol, no forced CDN fronting.
                else -> putJsonArray("LimitTunnelProtocols") { NON_INPROXY_PROTOCOLS.forEach { add(it) } }
            }
        }
        return config.toString()
    }

    /**
     * The SOCKS port a built config asks the core to listen on
     * (loopback; the core decides the bind address, this config
     * surface has no bind-address or local-auth field). Callers
     * seed their port holder from this instead of assuming a
     * well-known port: the port is ephemeral per session.
     */
    fun socksPortOf(configJson: String): Int? = runCatching {
        Json.parseToJsonElement(configJson).jsonObject["LocalSocksProxyPort"]
            ?.jsonPrimitive?.contentOrNull?.toIntOrNull()
    }.getOrNull()?.takeIf { it in 1..65535 }

    fun withUpstreamProxy(
        configJson: String,
        socksPort: Int,
        auth: LocalProxyAuth.Credentials? = null,
    ): String {
        val root = Json.parseToJsonElement(configJson).jsonObject
        val filtered = (root["LimitTunnelProtocols"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?.filterNot { it.contains("QUIC") }
            .orEmpty()
        return buildJsonObject {
            root.forEach { (k, v) -> if (k != "LimitTunnelProtocols") put(k, v) }
            // Userinfo carries the internal token when the carrier
            // demands it (cross-chain Xray/SSH/Firefox/Tor outer);
            // the token alphabet needs no URL escaping.
            val userinfo = auth?.let { "${it.user}:${it.pass}@" }.orEmpty()
            put("UpstreamProxyURL", "socks5://$userinfo" + "127.0.0.1:$socksPort")
            if (filtered.isNotEmpty()) putJsonArray("LimitTunnelProtocols") { filtered.forEach { add(it) } }
        }.toString()
    }

    fun protocolsLostToUpstreamProxy(profile: PsiphonProfile): List<String> =
        when (mode(profile.mode)) {
            MODE_CDN, MODE_CDN_AUTO -> FRONTED_PROTOCOLS
            else -> NON_INPROXY_PROTOCOLS
        }.filter { it.contains("QUIC") }

}
