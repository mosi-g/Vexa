package dev.vexa.vpn.domain.config

import dev.vexa.vpn.platform.ed25519PublicKey
import dev.vexa.vpn.platform.httpJson
import dev.vexa.vpn.platform.secureRandomBytes
import dev.vexa.vpn.platform.sha512
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Proton VPN account -> WireGuard configs, written from the mechanism
 * of Proton's own web dashboard (the same calls it makes):
 *
 *   GET  vpn/v2                 plan tier
 *   GET  vpn/v2/clientconfig    feature flags
 *   GET  vpn/v1/logicals        server list (account-filtered by tier)
 *   POST vpn/v1/certificate     register one Ed25519 key, persistent
 *
 * Sign-in happens on Proton's official page in a WebView; the app
 * only receives the session cookie (`AUTH-<uid>`) and never sees the
 * password. One registered key serves every server: the WireGuard
 * private key is the X25519 twin of the Ed25519 seed (clamped
 * SHA-512 half), which is what Proton's servers derive. Free accounts
 * get their free servers only, because the list is filtered by the
 * plan's tier exactly as the dashboard filters it.
 *
 * HTTPS proxy mode instead installs the browser-extension exits:
 * HTTPS CONNECT to node-*.protonvpn.net:4443+Label (TCP/TLS, for
 * lines where UDP is blocked), Basic auth from
 * GET vpn/v1/browser/token?Duration=1200 with the browser-vpn
 * appversion. That credential lives ~10 minutes, so refresh
 * re-fetches it; whether a guest account may mint one is not
 * verified and surfaces as PROXY_CREDENTIAL when refused.
 */
enum class ProtonError {
    NOT_SIGNED_IN, EXPIRED, NO_SERVERS, NETWORK, CONFIG, GUEST_DISABLED,

    /** No HTTPS-proxy (browser) credential could be obtained. */
    PROXY_CREDENTIAL,
}

/** Proton wants a human check before the guest account is created. */
class ProtonVerificationException(val challenge: String, val methods: List<String>) :
    Exception("Proton verification required")

class ProtonException(val error: ProtonError, val detail: String = "") :
    Exception("Proton $error" + if (detail.isBlank()) "" else ": $detail")

class ProtonEntry(
    val name: String,
    val countryCode: String,
    val city: String,
    /** WireGuard config, or HTTP+TLS config in HTTPS proxy mode. */
    val wg: ServerConfig,
)

class ProtonResult(
    val entries: List<ProtonEntry>,
    val premium: Boolean,
    val maxTier: Int,
)

/**
 * Persisted Proton auth so a refresh reuses the same account instead
 * of signing in (or minting a new guest) every time. Stored sealed
 * in app-private storage (see ConfigRepository). Guest accounts keep
 * their credentialless uid/token; signed-in accounts keep the WebView
 * session cookie header — never a password. Only an EXPIRED answer
 * from Proton drops it and asks for sign-in / a fresh guest.
 */
@Serializable
data class ProtonStoredAuth(
    val guest: Boolean = false,
    val uid: String = "",
    val token: String = "",
    val cookies: String = "",
    val userAgent: String = "",
) {
    val isUsable: Boolean
        get() = if (guest) uid.isNotBlank() && token.isNotBlank() else cookies.isNotBlank()

    fun toStoredJson(): String = Json.encodeToString(this)

    companion object {
        fun fromStoredJson(raw: String): ProtonStoredAuth? = runCatching {
            Json { ignoreUnknownKeys = true }.decodeFromString<ProtonStoredAuth>(raw)
        }.getOrNull()?.takeIf { it.isUsable }
    }
}

object ProtonMeta {
    const val PREFIX = "proton"
    const val MODE_DIRECT = "direct"
    const val MODE_AETHER = "aether"
    const val MODE_HTTPS = "https"

    fun encode(host: String, overAether: Boolean): String =
        encode(host, if (overAether) MODE_AETHER else MODE_DIRECT)

    fun encode(host: String, mode: String): String =
        listOf(
            PREFIX,
            host.replace('|', '/'),
            when (mode.lowercase()) {
                MODE_AETHER -> MODE_AETHER
                MODE_HTTPS -> MODE_HTTPS
                else -> MODE_DIRECT
            },
        ).joinToString("|")

    /** (host, overAether) or null for a non-Proton note. */
    fun parse(note: String?): Pair<String, Boolean>? {
        val parts = note?.trim()?.split('|') ?: return null
        if (parts.size < 3 || parts[0] != PREFIX) return null
        return parts[1] to (parts[2] == MODE_AETHER)
    }

    /** "direct" | "aether" | "https", or null for a non-Proton note. */
    fun modeOf(note: String?): String? {
        val parts = note?.trim()?.split('|') ?: return null
        if (parts.size < 3 || parts[0] != PREFIX) return null
        return when (parts[2].lowercase()) {
            MODE_AETHER -> MODE_AETHER
            MODE_HTTPS -> MODE_HTTPS
            else -> MODE_DIRECT
        }
    }
}

@OptIn(ExperimentalEncodingApi::class)
class ProtonApi {
    private var guestUid: String = ""
    private var guestToken: String = ""

    /**
     * One tap, no sign-up page: an anonymous session is opened and
     * upgraded to a credentialless (guest) Proton account, the same
     * mechanism the official Android app uses for guest mode. If
     * Proton asks for a human check, [ProtonVerificationException]
     * carries the challenge; call again with the solved token on
     * this same instance and the anonymous session is reused.
     */
    suspend fun createGuest(
        verification: Pair<String, String>? = null,
        mode: String = ProtonMeta.MODE_DIRECT,
    ): ProtonResult =
        dev.vexa.vpn.core.AetherCarrier.routed(
            dev.vexa.vpn.domain.model.AetherRouteTarget.Proton,
        ) { createGuestOverAetherInner(verification, mode) }

    private suspend fun createGuestOverAetherInner(
        verification: Pair<String, String>? = null,
        mode: String = ProtonMeta.MODE_DIRECT,
    ): ProtonResult {
        if (guestUid.isBlank()) {
            val anon = guestCall(
                "POST", "auth/v4/sessions", guestPayload(login = false), null,
            )
            guestUid = anon.str("UID")
            guestToken = anon.str("AccessToken")
            if (guestUid.isBlank() || guestToken.isBlank()) {
                throw ProtonException(ProtonError.CONFIG, "no anonymous session")
            }
        }
        val account = guestCall(
            "POST", "auth/v4/credentialless", guestPayload(login = true), verification,
        )
        val uid = account.str("UID").ifBlank { guestUid }
        val token = account.str("AccessToken").ifBlank { guestToken }
        if (token.isBlank()) throw ProtonException(ProtonError.CONFIG, "no guest token")
        return fetchWithAuth(uid, token, mode)
    }

    /** The guest uid/token this instance holds, for persistence. */
    val currentGuestAuth: ProtonStoredAuth?
        get() = if (guestUid.isNotBlank() && guestToken.isNotBlank()) {
            ProtonStoredAuth(guest = true, uid = guestUid, token = guestToken)
        } else {
            null
        }

    /**
     * Refresh with a persisted guest account instead of minting a new
     * credentialless account. Throws [ProtonError.EXPIRED] when Proton
     * no longer accepts the saved token — only then is a fresh guest
     * created.
     */
    suspend fun fetchGuest(
        uid: String,
        token: String,
        mode: String = ProtonMeta.MODE_DIRECT,
    ): ProtonResult =
        dev.vexa.vpn.core.AetherCarrier.routed(
            dev.vexa.vpn.domain.model.AetherRouteTarget.Proton,
        ) { fetchGuestOverAetherInner(uid, token, mode) }

    private suspend fun fetchGuestOverAetherInner(
        uid: String,
        token: String,
        mode: String = ProtonMeta.MODE_DIRECT,
    ): ProtonResult {
        if (uid.isBlank() || token.isBlank()) throw ProtonException(ProtonError.EXPIRED)
        return fetchWithAuth(uid, token, mode)
    }

    private fun guestPayload(login: Boolean): String {
        val type = if (login) {
            ""","type":"me.proton.core.challenge.data.frame.ChallengeFrame.Device""""
        } else ""
        return """{"Payload":{"vpn-android-v4-challenge-0":{"appLang":"en","timezone":"UTC",""" +
            """"deviceName":0,"regionCode":"US","timezoneOffset":0,"isJailbreak":false,""" +
            """"preferredContentSize":"1.0","storageCapacity":128.0,"isDarkmodeOn":false,""" +
            """"keyboards":[],"v":"2.0.7"$type}}}"""
    }

    private suspend fun guestCall(
        method: String,
        path: String,
        body: String?,
        verification: Pair<String, String>?,
        appVersion: String = "android-vpn@$GUEST_VERSION+apk",
    ): JsonObject {
        val headers = mutableMapOf(
            "x-pm-appversion" to appVersion,
            "Accept" to "application/vnd.protonmail.v1+json",
            "User-Agent" to "ProtonVPN/$GUEST_VERSION (Android 15; google Pixel 8)",
            "Content-Type" to "application/json;charset=utf-8",
            "x-pm-locale" to "en",
        )
        if (guestUid.isNotBlank()) {
            headers["x-pm-uid"] = guestUid
            headers["Authorization"] = "Bearer $guestToken"
        }
        if (verification != null) {
            headers["x-pm-human-verification-token"] = verification.first
            headers["x-pm-human-verification-token-type"] = verification.second
        }
        val response = try {
            // Account traffic: through the tunnel SOCKS when a
            // session is up, fail closed instead of leaking the
            // real IP to Proton; direct only when disconnected
            // (or when the tunnel carries this app itself).
            httpJson(
                method, "$GUEST_BASE/$path", headers, body,
                socksPort = dev.vexa.vpn.core.AetherCarrier.socksPortFor(
                    dev.vexa.vpn.domain.model.AetherRouteTarget.Proton,
                    "Proton account request",
                ),
            )
        } catch (e: Exception) {
            throw ProtonException(ProtonError.NETWORK, e.message.orEmpty())
        }
        val parsed = runCatching { Json.parseToJsonElement(response.body) as? JsonObject }.getOrNull()
        val code = parsed?.int("Code") ?: 0
        if (code == 9001 && parsed != null) {
            val details = parsed["Details"] as? JsonObject
            val challenge = details?.str("HumanVerificationToken").orEmpty()
            val methods = (details?.get("HumanVerificationMethods") as? JsonArray)
                .orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            if (challenge.isNotBlank() && methods.isNotEmpty()) {
                throw ProtonVerificationException(challenge, methods)
            }
        }
        if (response.code !in 200..299 || parsed == null || code != 1000) {
            val message = parsed?.str("Error").orEmpty()
            throw ProtonException(
                when {
                    code == 10200 -> ProtonError.GUEST_DISABLED
                    // Saved guest token no longer accepted: the caller
                    // drops it and only then creates a fresh guest.
                    response.code == 401 || code == 401 || code == 10013 || code == 9106 ->
                        ProtonError.EXPIRED
                    else -> ProtonError.CONFIG
                },
                message.ifBlank { "HTTP ${response.code} code $code" },
            )
        }
        return parsed
    }

    private suspend fun fetchWithAuth(
        uid: String,
        token: String,
        mode: String = ProtonMeta.MODE_DIRECT,
    ): ProtonResult {
        guestUid = uid; guestToken = token
        val vpn = guestCall("GET", "vpn/v2", null, null)
        val maxTier = (vpn["VPN"] as? JsonObject)?.int("MaxTier") ?: 0
        val logicals = guestCall(
            "GET",
            "vpn/v2/logicals?WithEntriesForProtocols=WireGuardUDP&WithState=true",
            null, null,
        )
        return buildEntries(
            logicals, maxTier, mode = mode,
            proxyCredential = {
                // Guest auth may not be eligible for a browser
                // credential; that surfaces as PROXY_CREDENTIAL and
                // the sheet says so instead of faking HTTPS mode.
                val reply = guestCall(
                    "GET", BROWSER_TOKEN_PATH, null, null,
                    appVersion = BROWSER_APP_VERSION,
                )
                parseBrowserCredential(reply)
                    ?: throw ProtonException(ProtonError.PROXY_CREDENTIAL, "guest browser token")
            },
        ) { body ->
            guestCall("POST", "vpn/v1/certificate", body, null)
        }
    }

    /**
     * Fetches every server the signed-in account may use and registers
     * one fresh key for them. [cookies] is the WebView cookie header
     * for account.protonvpn.com/api/; each AUTH session in it is tried
     * until one answers.
     */
    suspend fun fetchServers(
        cookies: String,
        userAgent: String,
        mode: String = ProtonMeta.MODE_DIRECT,
    ): ProtonResult =
        dev.vexa.vpn.core.AetherCarrier.routed(
            dev.vexa.vpn.domain.model.AetherRouteTarget.Proton,
        ) { fetchServersOverAetherInner(cookies, userAgent, mode) }

    private suspend fun fetchServersOverAetherInner(
        cookies: String,
        userAgent: String,
        mode: String = ProtonMeta.MODE_DIRECT,
    ): ProtonResult {
        val uids = cookies.split(';').map { it.trim().substringBefore('=') }
            .filter { it.startsWith("AUTH-") && it.length > 5 }
            .map { it.removePrefix("AUTH-") }
            .distinct()
        if (uids.isEmpty()) throw ProtonException(ProtonError.NOT_SIGNED_IN)

        var lastAuthFailure = false
        for (uid in uids) {
            try {
                return fetchWith(uid, cookies, userAgent, mode)
            } catch (e: ProtonException) {
                if (e.error == ProtonError.EXPIRED) {
                    lastAuthFailure = true
                    continue
                }
                throw e
            }
        }
        throw ProtonException(
            if (lastAuthFailure) ProtonError.EXPIRED else ProtonError.NOT_SIGNED_IN,
        )
    }

    private suspend fun fetchWith(
        uid: String,
        cookies: String,
        userAgent: String,
        mode: String = ProtonMeta.MODE_DIRECT,
    ): ProtonResult {
        val vpn = call("GET", "vpn/v2", uid, cookies, userAgent, null)
        val maxTier = (vpn["VPN"] as? JsonObject)?.int("MaxTier") ?: 0
        val flags = runCatching {
            call("GET", "vpn/v2/clientconfig", uid, cookies, userAgent, null)["FeatureFlags"] as? JsonObject
        }.getOrNull()
        val logicals = call("GET", "vpn/v1/logicals?WithIpV6=1", uid, cookies, userAgent, null)
        return buildEntries(
            logicals, maxTier, flags, mode = mode,
            proxyCredential = {
                val reply = call(
                    "GET", BROWSER_TOKEN_PATH, uid, cookies, userAgent, null,
                    appVersion = BROWSER_APP_VERSION,
                )
                parseBrowserCredential(reply)
                    ?: throw ProtonException(ProtonError.PROXY_CREDENTIAL, "browser token")
            },
        ) { body ->
            call("POST", "vpn/v1/certificate", uid, cookies, userAgent, body)
        }
    }

    private suspend fun buildEntries(
        logicals: JsonObject,
        maxTier: Int,
        flags: JsonObject? = null,
        mode: String = ProtonMeta.MODE_DIRECT,
        proxyCredential: (suspend () -> Pair<String, String>)? = null,
        register: suspend (String) -> JsonObject,
    ): ProtonResult {
        if (mode == ProtonMeta.MODE_HTTPS) {
            // HTTPS CONNECT exits (browser extension): TCP/TLS to
            // node-*.protonvpn.net on 4443+Label, Basic auth with
            // the short-lived browser credential. No WireGuard key
            // is registered in this mode. The credential expires
            // in ~10 minutes; the sheet refreshes it on open and
            // the card refresh re-fetches it (see ProtonSheet).
            val picks = pickProxyServers(logicals, maxTier)
            if (picks.isEmpty()) throw ProtonException(ProtonError.NO_SERVERS)
            val credential = try {
                proxyCredential?.invoke()
                    ?: throw ProtonException(ProtonError.PROXY_CREDENTIAL, "no credential route")
            } catch (e: ProtonException) {
                // A refused browser token is its own honest error,
                // not a generic config failure.
                if (e.error == ProtonError.EXPIRED) throw e
                throw ProtonException(ProtonError.PROXY_CREDENTIAL, e.detail)
            }
            val entries = picks.map { pick ->
                ProtonEntry(
                    name = "Proton ${pick.name} · HTTPS",
                    countryCode = pick.country,
                    city = pick.city,
                    wg = ServerConfig(
                        protocol = Protocol.HTTP,
                        remark = "Proton ${pick.name} · HTTPS",
                        address = pick.domain,
                        port = pick.port,
                        username = credential.first,
                        userId = credential.second,
                        // SNI is required (no-SNI hangs up) and the
                        // certificate is verified against the node
                        // name by Xray's TLS settings.
                        tls = SecurityConfig(security = "tls", sni = pick.domain),
                    ),
                )
            }
            return ProtonResult(entries, premium = maxTier > 0, maxTier = maxTier)
        }
        val picks = pickServers(logicals, maxTier)
        if (picks.isEmpty()) throw ProtonException(ProtonError.NO_SERVERS)

        val seed = secureRandomBytes(32)
        val edPublic = ed25519PublicKey(seed)
        if (edPublic.size != 32) throw ProtonException(ProtonError.CONFIG, "Ed25519 unavailable")
        val wgPrivate = x25519Twin(seed)
        val first = picks.first()
        val features = buildString {
            append('{')
            val parts = mutableListOf<String>()
            if (first.label.isNotBlank()) parts += "\"Bouncing\":\"${first.label}\""
            if (truthy(flags, "PortForwarding")) parts += "\"PortForwarding\":false"
            if (truthy(flags, "VpnAccelerator")) parts += "\"SplitTCP\":true"
            parts += "\"peerName\":\"${first.name}\""
            parts += "\"peerIp\":\"${first.ip}\""
            parts += "\"peerPublicKey\":\"${first.publicKey}\""
            parts += "\"platform\":\"Android\""
            append(parts.joinToString(","))
            append('}')
        }
        register(
            """{"ClientPublicKey":"${Base64.encode(edPublic)}","Mode":"persistent",""" +
                """"DeviceName":"Vexa","Features":$features}""",
        )
        val entries = picks.map { pick ->
            ProtonEntry(
                name = "Proton ${pick.name}",
                countryCode = pick.country,
                city = pick.city,
                wg = ServerConfig(
                    protocol = Protocol.WIREGUARD,
                    remark = "Proton ${pick.name}",
                    address = pick.ip,
                    port = WG_PORT,
                    secretKey = Base64.encode(wgPrivate),
                    peerPublicKey = pick.publicKey,
                    localAddresses = listOf("10.2.0.2/32"),
                    dnsServers = listOf("10.2.0.1"),
                    wireguardKeepalive = 25,
                    allowedIps = listOf("0.0.0.0/0", "::/0"),
                ),
            )
        }
        return ProtonResult(entries, premium = maxTier > 0, maxTier = maxTier)
    }

    internal class Pick(
        val name: String,
        val country: String,
        val city: String,
        val ip: String,
        val publicKey: String,
        val label: String,
        /** HTTPS proxy node name (Servers[].Domain), proxy mode only. */
        val domain: String = "",
        /** 4443 + Label, proxy mode only. */
        val port: Int = 0,
    )

    private fun pickServers(logicals: JsonObject, maxTier: Int): List<Pick> =
        pick(logicals, maxTier, proxy = false)

    private fun pickProxyServers(logicals: JsonObject, maxTier: Int): List<Pick> =
        pick(logicals, maxTier, proxy = true)

    /** Ed25519 seed -> X25519 private key: clamped first SHA-512 half. */
    private fun x25519Twin(seed: ByteArray): ByteArray {
        val h = sha512(seed).copyOf(32)
        h[0] = (h[0].toInt() and 0xf8).toByte()
        h[31] = ((h[31].toInt() and 0x7f) or 0x40).toByte()
        return h
    }

    private suspend fun call(
        method: String,
        path: String,
        uid: String,
        cookies: String,
        userAgent: String,
        body: String?,
        appVersion: String = "$CLIENT_ID@$CLIENT_VERSION",
    ): JsonObject {
        val response = try {
            httpJson(
                method = method,
                url = "$BASE/api/$path",
                headers = mapOf(
                    "x-pm-uid" to uid,
                    "x-pm-appversion" to appVersion,
                    "Accept" to "application/vnd.protonmail.v1+json",
                    "Cookie" to cookies,
                    "User-Agent" to userAgent.ifBlank { DEFAULT_UA },
                    "Content-Type" to "application/json;charset=utf-8",
                ),
                body = body,
                socksPort = dev.vexa.vpn.core.AetherCarrier.socksPortFor(
                    dev.vexa.vpn.domain.model.AetherRouteTarget.Proton,
                    "Proton account request",
                ),
            )
        } catch (e: Exception) {
            throw ProtonException(ProtonError.NETWORK, e.message.orEmpty())
        }
        val parsed = runCatching {
            Json.parseToJsonElement(response.body) as? JsonObject
        }.getOrNull()
        val code = parsed?.int("Code") ?: 0
        if (response.code !in 200..299 || parsed == null || (code != 1000 && code != 1001)) {
            val message = parsed?.str("Error").orEmpty()
            if (response.code == 401 || code == 10013 || code == 401 || code == 9106) {
                throw ProtonException(ProtonError.EXPIRED, message)
            }
            throw ProtonException(ProtonError.CONFIG, message.ifBlank { "HTTP ${response.code}" })
        }
        return parsed
    }

    companion object {
        internal fun truthy(obj: JsonObject?, key: String, default: Boolean = false): Boolean =
        when (val v = obj?.get(key)) {
            null -> default
            is JsonPrimitive -> when {
                v.isString -> v.content.isNotEmpty() && v.content != "0" && v.content != "false"
                else -> v.content != "false" && v.content != "0" && v.content != "0.0"
            }
            else -> true
        }

        const val SIGN_IN_URL = "https://account.protonvpn.com/downloads#wireguard-configuration"
        private const val BASE = "https://account.protonvpn.com"
        private const val GUEST_BASE = "https://vpn-api.proton.me"
        private const val GUEST_VERSION = "5.20.74.0"
        private const val CLIENT_ID = "web-vpn-settings"
        private const val CLIENT_VERSION = "5.0.421.0"
        private const val WG_PORT = 51820
        // HTTPS proxy (browser-extension exit): short-lived Basic
        // credential, ~10 minutes; refresh re-fetches it.
        private const val BROWSER_APP_VERSION = "browser-vpn@1.3.17"
        private const val BROWSER_TOKEN_PATH = "vpn/v1/browser/token?Duration=1200"
        private const val PROXY_BASE_PORT = 4443
        private const val MAX_SERVERS = 300
        private const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

        /**
         * Server filter shared by both transports. WireGuard:
         * dashboard filter (tier within the plan, no Secure
         * Core/Tor, online, a machine with a WireGuard key).
         * HTTPS proxy: tier capped at 2 (the browser exits serve
         * no higher tier), Secure Core (1) / Tor (2) / Restricted
         * (32) excluded, a machine with a Domain; the port is
         * 4443 + the machine Label. Best Score first, round-robin
         * by country either way.
         */
        internal fun pick(logicals: JsonObject, maxTier: Int, proxy: Boolean): List<Pick> {
            val tierCap = if (proxy) minOf(maxTier, 2) else maxTier
            val featureMask = if (proxy) 1 or 2 or 32 else 3
            val servers = (logicals["LogicalServers"] as? JsonArray).orEmpty()
            val usable = servers.mapNotNull { it as? JsonObject }
                .filter {
                    it.int("Tier", Int.MAX_VALUE) <= tierCap &&
                        (it.int("Features") and featureMask) == 0 &&
                        it.int("Status", 1) != 0
                }
                .mapNotNull { logical ->
                    val machines = (logical["Servers"] as? JsonArray).orEmpty()
                        .mapNotNull { it as? JsonObject }
                        .filter {
                            if (proxy) {
                                isProxyDomain(it.str("Domain"))
                            } else {
                                it.str("X25519PublicKey").isNotBlank() &&
                                    it.str("EntryIP").isNotBlank()
                            }
                        }
                    if (machines.isEmpty()) null else logical to machines
                }
                .sortedBy { it.first.double("Score", Double.MAX_VALUE) }
            val byCountry = LinkedHashMap<String, MutableList<Pair<JsonObject, List<JsonObject>>>>()
            for (item in usable) {
                byCountry.getOrPut(item.first.str("ExitCountry")) { mutableListOf() } += item
            }
            val out = mutableListOf<Pick>()
            var round = 0
            while (out.size < MAX_SERVERS) {
                var any = false
                for (list in byCountry.values) {
                    val (logical, machines) = list.getOrNull(round) ?: continue
                    val online = machines.filter { truthy(it, "Status", default = true) }
                        .ifEmpty { machines }
                    val machine = if (proxy) {
                        online.first()
                    } else {
                        online.firstOrNull { it.str("EntryIPv6").isNotBlank() } ?: online.first()
                    }
                    val label = machine.str("Label")
                    out += Pick(
                        name = logical.str("Name"),
                        country = logical.str("ExitCountry").uppercase(),
                        city = logical.str("City"),
                        ip = machine.str("EntryIP"),
                        publicKey = machine.str("X25519PublicKey"),
                        label = label,
                        domain = machine.str("Domain").trim().lowercase(),
                        port = PROXY_BASE_PORT + (label.trim().toIntOrNull() ?: 0),
                    )
                    any = true
                    if (out.size >= MAX_SERVERS) break
                }
                if (!any) break
                round++
            }
            return out
        }

        private fun isProxyDomain(domain: String): Boolean {
            val host = domain.trim().lowercase()
            return host.length in 4..253 && '.' in host &&
                host.all { it.isLetterOrDigit() || it == '-' || it == '.' } &&
                !host.startsWith('.') && !host.endsWith('.') && ".." !in host
        }

        /**
         * Browser-token reply -> (username, password) for Basic
         * auth. The exact wrapper is not verified against a live
         * account, so accept the credential at the top level or
         * nested under Token/Credential(s), either casing.
         */
        internal fun parseBrowserCredential(reply: JsonObject): Pair<String, String>? {
            val scopes = listOfNotNull(
                reply,
                reply["Token"] as? JsonObject,
                reply["Credential"] as? JsonObject,
                reply["Credentials"] as? JsonObject,
                reply["BrowserToken"] as? JsonObject,
            )
            for (scope in scopes) {
                val user = listOf("Username", "username", "User", "user")
                    .firstNotNullOfOrNull { scope.str(it).takeIf { v -> v.isNotBlank() } }
                val pass = listOf("Password", "password", "Pass", "pass")
                    .firstNotNullOfOrNull { scope.str(it).takeIf { v -> v.isNotBlank() } }
                if (user != null && pass != null) return user to pass
            }
            return null
        }
    }
}

private fun JsonObject.str(key: String): String =
    (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

private fun JsonObject.int(key: String, fallback: Int = 0): Int =
    (this[key] as? JsonPrimitive)?.content?.toIntOrNull() ?: fallback

private fun JsonObject.double(key: String, fallback: Double): Double =
    (this[key] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: fallback

private fun JsonArray?.orEmpty(): JsonArray = this ?: JsonArray(emptyList())
