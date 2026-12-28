package dev.cluvex.zedsecure.data.net

import dev.cluvex.zedsecure.core.ExitVerification
import dev.cluvex.zedsecure.platform.httpGetViaSocks
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Observes the public exit (IP + country) through one explicit
 * path: [socksPort] for engines that expose a local SOCKS, or a
 * plain socket when the tunnel carries this app itself
 * (OpenConnect / platform IKEv2) or when capturing the
 * pre-connect direct baseline before any tunnel exists.
 *
 * The port is explicit on purpose: the usual app-traffic routing
 * (VpnManager.sensitiveSocksPort) refuses calls while Connecting,
 * which is exactly when exit verification runs. Callers must only
 * pass null when a plain socket is known to take the intended
 * path; this probe never falls back from SOCKS to direct.
 */
object ExitProbe {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val READ_TIMEOUT_MS = 6_000

    /** Whole-probe budget, retries included. */
    const val BUDGET_MS = 30_000L

    private const val RETRY_PAUSE_MS = 1_500L

    private data class Endpoint(
        val url: String,
        val parse: (String) -> ExitVerification.ObservedExit?,
    )

    // Same lookup services the app already uses for IP details
    // and server geo (IpDetailsRepository, GeoLookup), so exit
    // verification adds no new third party seeing the exit IP.
    private val endpoints = listOf(
        Endpoint(IpDetailsRepository.IPWHOIS_URL) { body ->
            IpDetailsParser.ipwho(body)?.let {
                ExitVerification.ObservedExit(it.ip, it.countryCode)
            }
        },
        Endpoint(IpDetailsRepository.IPAPI_IS_URL) { body ->
            IpDetailsParser.ipapi(body)?.let {
                ExitVerification.ObservedExit(it.ip, it.countryCode)
            }
        },
        Endpoint("https://ipinfo.io/json") { body -> flat(body, "country") },
        Endpoint("https://api.ip.sb/geoip") { body -> flat(body, "country_code") },
        // IP-only, last: geo services often refuse Tor exits,
        // and any-exit engines (Tor above all) need only the IP.
        Endpoint("https://check.torproject.org/api/ip") { body ->
            flat(body, countryKey = null, ipKey = "IP")
        },
    )

    private fun flat(
        body: String,
        countryKey: String?,
        ipKey: String = "ip",
    ): ExitVerification.ObservedExit? =
        runCatching {
            val obj = json.parseToJsonElement(body).jsonObject
            val ip = obj[ipKey]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() } ?: return@runCatching null
            val country = countryKey?.let { obj[it] }?.jsonPrimitive?.contentOrNull
                ?.trim()?.uppercase()?.takeIf { it.length == 2 }
            ExitVerification.ObservedExit(ip, country)
        }.getOrNull()

    /**
     * Best observation within [budgetMs]: the first endpoint that
     * yields both IP and country wins; an IP-only answer is kept
     * as a fallback while other endpoints are tried. One retry
     * round runs if the first produced nothing at all (slow first
     * byte through Tor/DNS tunnels is common). Null means the
     * exit could not be observed — callers fail closed.
     */
    suspend fun fetch(
        socksPort: Int?,
        budgetMs: Long = BUDGET_MS,
    ): ExitVerification.ObservedExit? = withTimeoutOrNull(budgetMs) {
        var ipOnly: ExitVerification.ObservedExit? = null
        repeat(2) { round ->
            if (round > 0) {
                if (ipOnly != null) return@withTimeoutOrNull ipOnly
                delay(RETRY_PAUSE_MS)
            }
            for (endpoint in endpoints) {
                val observed = runCatching {
                    val body = httpGetViaSocks(
                        endpoint.url,
                        socksPort = socksPort,
                        userAgent = "ZedSecure",
                        connectTimeoutMs = CONNECT_TIMEOUT_MS,
                        readTimeoutMs = READ_TIMEOUT_MS,
                        closeConnection = true,
                    )
                    endpoint.parse(body)
                }.getOrNull() ?: continue
                if (observed.countryCode != null) return@withTimeoutOrNull observed
                if (ipOnly == null) ipOnly = observed
            }
        }
        ipOnly
    }
}
