package dev.cluvex.zedsecure.domain.config

import dev.cluvex.zedsecure.core.VpnManager
import dev.cluvex.zedsecure.crypto.WireGuardKeys
import dev.cluvex.zedsecure.platform.ConcurrentMap
import dev.cluvex.zedsecure.platform.currentTimeMillis
import dev.cluvex.zedsecure.platform.hideMeRestPost
import dev.cluvex.zedsecure.platform.httpJson
import dev.cluvex.zedsecure.platform.secureRandomBytes
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * hide.me free account engine.
 *
 * hide.me's free plan needs no sign-up in the official apps: the
 * app asks api.hide.me to create a guest account (a username and
 * password hide.me generates for this install) and signs in with
 * it. The same flow is used here, plus plain username/password
 * sign-in for an account the user already has. Either way the
 * password is used once, in memory, to exchange for an
 * Access-Token on a free server's REST endpoint; only the token
 * is kept, sealed in ConfigRepository keyed by subscription id —
 * never in a profile, so it cannot leak into share links or
 * exports. The token refreshes itself (no re-login); a guest
 * whose token dies is recreated from the sealed install
 * identifier, which is also the only other thing kept.
 *
 * Data plane: dynamic WireGuard. At connect time a fresh key
 * pair is exchanged over the server's REST endpoint
 * (POST https://<server>:432/v1.0.0/connect, hide.me's own CA,
 * TLS 1.3) for the server key, preshared key, endpoint and
 * assigned addresses, and the result runs as an ordinary
 * WireGuard profile on the Xray core. The session is closed
 * with /disconnect when the tunnel stops. Free locations only:
 * the server list is the public free list and the server itself
 * decides what the account may use.
 *
 * Bootstrap: api.hide.me and the REST endpoints may be filtered
 * on the direct path. While no tunnel is up, calls try direct
 * first, then the local SOCKS5 of an already-running engine.
 * Once a tunnel is connected, account and key-exchange traffic
 * goes through that tunnel's SOCKS only and fails closed — no
 * silent direct retry that would link the real IP to the
 * hide.me account. The connect path itself (planning, guest
 * recreation, kill-switch retry) is the bootstrap exception:
 * with no live tunnel it must reach hide.me direct or there is
 * nothing to connect with.
 */
@Serializable
data class HideMeProfile(
    /** Free server hostname, e.g. "free-de-v4.hideservers.net". */
    val hostname: String = "",
    val displayName: String = "",
    val cityName: String = "",
    val countryCode: String = "",
) {
    val isValid: Boolean get() = hostname.endsWith(".hideservers.net")
    /** First DNS label, e.g. "free-de-v4" — the REST "host" field. */
    val hostLabel: String get() = hostname.substringBefore('.')
    val label: String
        get() = displayName.removeSuffix(" - Free").ifBlank {
            listOf(countryCode, cityName).filter { it.isNotBlank() }
                .joinToString(" / ").ifBlank { hostname }
        }
}

/**
 * Persisted hide.me auth, sealed in the repository. The access
 * token is the durable credential; the password is never stored.
 * [deviceIdentifier] is the random per-install identifier the
 * guest account was created with, kept so the same guest can be
 * recreated if its token ever dies.
 */
@Serializable
data class HideMeStoredAuth(
    val username: String = "",
    val accessToken: String = "",
    val guest: Boolean = false,
    val deviceIdentifier: String = "",
) {
    val isUsable: Boolean get() = accessToken.isNotBlank()

    fun toStoredJson(): String = Json.encodeToString(this)

    companion object {
        fun fromStoredJson(raw: String): HideMeStoredAuth? = runCatching {
            Json { ignoreUnknownKeys = true }.decodeFromString<HideMeStoredAuth>(raw)
        }.getOrNull()?.takeIf { it.isUsable }
    }
}

enum class HideMeError {
    /** Wrong credentials, or the stored token is dead. */
    AUTH,

    /** hide.me could not be reached at all (bootstrap). */
    BOOTSTRAP,

    /** Reached hide.me but the request failed. */
    NETWORK,

    /** The reply did not have the expected shape. */
    CONFIG,

    /** HTTP 403 from REST: hide.me wants a newer client. */
    UPGRADE,
}

class HideMeException(
    val error: HideMeError,
    val status: Int = 0,
    detail: String = "",
) : Exception("hide.me $error" + if (detail.isBlank()) "" else ": $detail")

class HideMeAccountResult(
    val auth: HideMeStoredAuth,
    val servers: List<HideMeProfile>,
)

/** One live hide.me WireGuard session, for /disconnect on stop. */
class HideMeSession(
    val subscriptionId: String,
    val profileId: String,
    val hostname: String,
    val hostLabel: String,
    val sessionToken: String,
    val port: Int,
    /** The generated wireguard:// link the Xray core is running. */
    val wireguardLink: String,
    val createdAtMs: Long,
)

/**
 * The live session, if any. Kept in memory only: the session
 * token and the generated WireGuard private key inside
 * [HideMeSession.wireguardLink] never touch disk. The planner
 * reuses the link for re-plans of the same profile (network
 * change, kill-switch reconnect) instead of opening a second
 * session — free allows one simultaneous connection — and the
 * service disconnects and clears it on stop.
 */
object HideMeSessions {
    private val byProfile = ConcurrentMap<String, HideMeSession>()

    fun remember(session: HideMeSession) {
        byProfile[session.profileId] = session
    }

    fun cached(profileId: String): HideMeSession? = byProfile[profileId]

    /** Drop every session and return them for /disconnect. */
    fun takeAll(): List<HideMeSession> {
        val sessions = byProfile.values.toList()
        byProfile.clear()
        return sessions
    }
}

@OptIn(ExperimentalEncodingApi::class)
class HideMeApi {
    /**
     * True only on the connect path ([connect]): engine bootstrap
     * that may reach hide.me direct while no tunnel is live.
     * Account flows leave this false and fail closed instead.
     */
    private var bootstrap = false

    companion object {
        private const val API_BASE = "https://api.hide.me"
        private const val USER_AGENT = "HIDE.ME.LINUX.CLI-0.9.15"
        private const val ANDROID_USER_AGENT = "HIDE.ME.ANDROID-6.1.4"

        /** Random per-install guest identifier (128 hex chars). */
        fun newDeviceIdentifier(): String =
            secureRandomBytes(64).joinToString("") {
                (it.toInt() and 0xff).toString(16).padStart(2, '0')
            }

        /** Free locations from the public server-list reply. */
        fun parseFreeServers(body: String): List<HideMeProfile> {
            val root = runCatching { Json.parseToJsonElement(body).jsonArray }.getOrNull()
                ?: throw HideMeException(HideMeError.CONFIG, 0, "server list shape")
            val out = mutableListOf<HideMeProfile>()
            fun walk(arr: JsonArray) {
                for (el in arr) {
                    val o = el as? JsonObject ?: continue
                    val tags = (o["tags"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        .orEmpty()
                    if ("free" in tags) {
                        val geo = o["geo"] as? JsonObject
                        val profile = HideMeProfile(
                            hostname = o.str("hostname"),
                            displayName = o.str("displayName"),
                            cityName = geo?.str("cityName").orEmpty(),
                            countryCode = geo?.str("countryCode").orEmpty(),
                        )
                        if (profile.isValid) out += profile
                    }
                    (o["children"] as? JsonArray)?.let { walk(it) }
                }
            }
            walk(root)
            return out.sortedBy { it.label }
                .distinctBy { it.hostname.lowercase() }
        }

        private fun JsonObject.str(key: String): String =
            (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    }

    // ── Bootstrap-aware transport ───────────────────────────────────
    // Connected: SOCKS only, fail closed (or direct when the
    // tunnel carries this app itself). Not connected: direct
    // first, then a running engine's SOCKS — api.hide.me may be
    // filtered direct, and the connect path has no tunnel yet.
    // Account flows while a session is connecting / held fail
    // closed; only [bootstrap] (the connect path) may go direct
    // then, because it is creating the tunnel. HTTP answers are
    // never retried on another path: the server answered.

    /** Ordered SOCKS ports to try; null entry = direct. */
    private fun transportPaths(): List<Int?> = when (val route = VpnManager.appTrafficRoute()) {
        is VpnManager.AppTrafficRoute.ViaSocks -> listOf(route.port)
        VpnManager.AppTrafficRoute.TunneledSelf -> listOf(null)
        VpnManager.AppTrafficRoute.Direct ->
            listOfNotNull(null, VpnManager.activeSocksPort?.takeIf { it > 0 })
        is VpnManager.AppTrafficRoute.Blocked -> {
            if (!bootstrap) {
                throw HideMeException(
                    HideMeError.BOOTSTRAP, 0,
                    "hide.me request blocked: VPN is ${route.state} but no tunnel proxy is available",
                )
            }
            listOfNotNull(null, VpnManager.activeSocksPort?.takeIf { it > 0 })
        }
    }

    private suspend fun apiCall(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
    ): dev.cluvex.zedsecure.platform.HttpTextResponse {
        // Explicit short timeouts: httpJson defaults to a 180s
        // read timeout, and this call sits on the connect path
        // (guest recreation during planning) — on a filtered
        // network that held the connect button for minutes.
        var lastError: Exception? = null
        for (socks in transportPaths()) {
            try {
                return httpJson(
                    method, url, headers, body,
                    connectTimeoutMs = 10_000, readTimeoutMs = 15_000,
                    socksPort = socks,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw HideMeException(
            HideMeError.BOOTSTRAP, 0,
            lastError?.message ?: "api.hide.me unreachable",
        )
    }

    private suspend fun restCall(
        server: HideMeProfile,
        action: String,
        jsonBody: String,
    ): Pair<String, Int> {
        var lastError: Exception? = null
        for (socks in transportPaths()) {
            // 432 is the documented endpoint; 430 is the documented
            // alternative (EC keys) when 432 is unreachable.
            for (port in intArrayOf(432, 430)) {
                try {
                    val response = hideMeRestPost(server.hostname, port, action, jsonBody, socks)
                    return restBody(response) to port
                } catch (e: CancellationException) {
                    throw e
                } catch (e: HideMeException) {
                    throw e // server answered; do not retry
                } catch (e: Exception) {
                    lastError = e
                }
            }
        }
        throw HideMeException(
            HideMeError.BOOTSTRAP, 0,
            lastError?.message ?: "${server.hostname} unreachable",
        )
    }

    private fun restBody(response: dev.cluvex.zedsecure.platform.HttpTextResponse): String =
        when (response.code) {
            in 200..299 -> response.body
            401 -> throw HideMeException(HideMeError.AUTH, 401, "credentials or token refused")
            403 -> throw HideMeException(HideMeError.UPGRADE, 403, "client update required")
            else -> throw HideMeException(
                HideMeError.NETWORK, response.code, "REST HTTP ${response.code}",
            )
        }

    // ── Server list ─────────────────────────────────────────────────

    suspend fun fetchFreeServers(): List<HideMeProfile> {
        val response = apiCall(
            "GET", "$API_BASE/v1/network/free/en",
            mapOf("User-Agent" to USER_AGENT, "Accept" to "application/json"),
            null,
        )
        if (response.code !in 200..299) {
            throw HideMeException(
                HideMeError.NETWORK, response.code, "server list HTTP ${response.code}",
            )
        }
        val servers = parseFreeServers(response.body)
        if (servers.isEmpty()) {
            throw HideMeException(HideMeError.CONFIG, 0, "no free locations returned")
        }
        return servers
    }

    // ── Guest account (official no-sign-up flow) ────────────────────

    /**
     * Create (or re-fetch) this install's guest account, exactly
     * as the official Android app does: GET /v2/user/create names
     * the free-plan action, POSTing the install identifier there
     * starts a job, and polling the job returns the username and
     * password hide.me generated. The password is returned to
     * the caller for one immediate token exchange and is never
     * stored.
     */
    private suspend fun createGuest(deviceIdentifier: String): Pair<String, String> {
        val headers = mapOf(
            "User-Agent" to ANDROID_USER_AGENT,
            "Accept" to "application/json",
            "Content-Type" to "application/json",
            "Connection" to "Close",
        )
        val plan = apiCall("GET", "$API_BASE/v2/user/create", headers, null)
        if (plan.code !in 200..299) {
            throw HideMeException(HideMeError.NETWORK, plan.code, "guest plan HTTP ${plan.code}")
        }
        val action = parseObject(plan.body)?.str("action")
            ?.ifBlank { "/v2/user/create/free" } ?: "/v2/user/create/free"
        val createBody = jsonBody(
            "identifier" to deviceIdentifier,
            "installReferrer" to "",
        )
        val created = apiCall(
            "POST",
            API_BASE + if (action.startsWith("/")) action else "/$action",
            headers, createBody,
        )
        guestCredentialsOf(created.body)?.let { return it }
        if (created.code != 202) {
            throw HideMeException(
                HideMeError.NETWORK, created.code, "guest create HTTP ${created.code}",
            )
        }
        val location = created.headers.entries
            .firstOrNull { it.key.equals("location", ignoreCase = true) }?.value
            ?: throw HideMeException(HideMeError.CONFIG, 202, "guest job has no Location")
        val jobUrl = when {
            location.startsWith("http") -> location
            location.startsWith("/") -> API_BASE + location
            else -> "$API_BASE/$location"
        }
        repeat(15) {
            delay(2_000)
            val job = apiCall("GET", jobUrl, headers, null)
            guestCredentialsOf(job.body)?.let { return it }
            if (job.code != 202) {
                throw HideMeException(
                    HideMeError.NETWORK, job.code, "guest job HTTP ${job.code}",
                )
            }
        }
        throw HideMeException(HideMeError.NETWORK, 0, "guest job did not finish, try again")
    }

    private fun guestCredentialsOf(body: String): Pair<String, String>? {
        val o = parseObject(body) ?: return null
        val username = o.str("username")
        val password = o.str("password")
        return if (username.isNotBlank() && password.isNotBlank()) username to password else null
    }

    // ── Token exchange ──────────────────────────────────────────────

    /** Username/password -> Access-Token. The password is not kept. */
    private suspend fun login(
        username: String,
        password: String,
        server: HideMeProfile,
    ): String {
        val body = jsonBody(
            "domain" to "hide.me",
            "host" to server.hostLabel,
            "username" to username,
            "password" to password,
        )
        return tokenOf(restCall(server, "accessToken", body).first)
    }

    /** Refresh a (possibly stale) token without the password. */
    private suspend fun refreshToken(auth: HideMeStoredAuth, server: HideMeProfile): String {
        val body = jsonBody(
            "domain" to "hide.me",
            "host" to server.hostLabel,
            "accessToken" to auth.accessToken,
        )
        return tokenOf(restCall(server, "accessToken", body).first)
    }

    private fun tokenOf(body: String): String {
        // The reply is a JSON string containing the base64 token.
        val token = (runCatching { Json.parseToJsonElement(body).jsonPrimitive.contentOrNull }
            .getOrNull() ?: body.trim().trim('"')).trim()
        if (token.isBlank() || runCatching { Base64.decode(token) }.isFailure) {
            throw HideMeException(HideMeError.CONFIG, 0, "access token reply shape")
        }
        return token
    }

    // ── Account flows ───────────────────────────────────────────────

    /** Guest sign-in: create the guest, exchange for a token, list servers. */
    suspend fun guestAccount(deviceIdentifier: String): HideMeAccountResult {
        val servers = fetchFreeServers()
        val (username, password) = createGuest(deviceIdentifier)
        val token = login(username, password, servers.first())
        return HideMeAccountResult(
            HideMeStoredAuth(
                username = username,
                accessToken = token,
                guest = true,
                deviceIdentifier = deviceIdentifier,
            ),
            servers,
        )
    }

    /** Username/password sign-in. The password is used once, not stored. */
    suspend fun loginAccount(username: String, password: String): HideMeAccountResult {
        val servers = fetchFreeServers()
        val token = login(username.trim(), password, servers.first())
        return HideMeAccountResult(
            HideMeStoredAuth(username = username.trim(), accessToken = token, guest = false),
            servers,
        )
    }

    /**
     * Refresh from stored auth, without re-login: re-fetch the
     * free locations and rotate the token. A network failure
     * during rotation keeps the old token (the server list is
     * still fresh); a dead token recreates a guest from its
     * install identifier, and for a real account is reported so
     * the sheet can ask for sign-in again.
     */
    suspend fun fetchAccount(stored: HideMeStoredAuth): HideMeAccountResult {
        val servers = fetchFreeServers()
        val auth = try {
            stored.copy(accessToken = refreshToken(stored, servers.first()))
        } catch (e: HideMeException) {
            when {
                e.error == HideMeError.AUTH && stored.guest &&
                    stored.deviceIdentifier.isNotBlank() ->
                    guestAccount(stored.deviceIdentifier).auth
                e.error == HideMeError.AUTH -> throw e
                else -> stored
            }
        }
        return HideMeAccountResult(auth, servers)
    }

    // ── Connect / disconnect ────────────────────────────────────────

    /**
     * Dynamic WireGuard key exchange for [server]. Returns the
     * session (generated wireguard:// link + session token) and
     * the auth to re-seal if the token rotated or had to be
     * renewed. A stale/dead token is refreshed (guest recreated)
     * and the exchange retried once; the caller seals
     * [HideMeConnectOutcome.auth] when it differs.
     */
    suspend fun connect(
        stored: HideMeStoredAuth,
        server: HideMeProfile,
        subscriptionId: String,
        profileId: String,
    ): HideMeConnectOutcome {
        bootstrap = true
        var auth = stored
        try {
            return exchange(auth, server, subscriptionId, profileId)
        } catch (e: HideMeException) {
            if (e.error != HideMeError.AUTH) throw e
        }
        auth = try {
            auth.copy(accessToken = refreshToken(auth, server))
        } catch (e: HideMeException) {
            if (e.error == HideMeError.AUTH && auth.guest &&
                auth.deviceIdentifier.isNotBlank()
            ) {
                guestAccount(auth.deviceIdentifier).auth
            } else {
                throw e
            }
        }
        return exchange(auth, server, subscriptionId, profileId)
    }

    private suspend fun exchange(
        auth: HideMeStoredAuth,
        server: HideMeProfile,
        subscriptionId: String,
        profileId: String,
    ): HideMeConnectOutcome {
        val keys = WireGuardKeys.generate()
        val body = jsonBody(
            "domain" to "hide.me",
            "host" to server.hostLabel,
            "accessToken" to auth.accessToken,
            "publicKey" to keys.publicKey,
        )
        val (reply, port) = restCall(server, "connect", body)
        val o = parseObject(reply)
            ?: throw HideMeException(HideMeError.CONFIG, 0, "connect reply shape")
        val endpoint = o["endpoint"] as? JsonObject
        val endpointIp = endpoint?.str("IP").orEmpty()
        val endpointPort = (endpoint?.get("Port") as? JsonPrimitive)?.longOrNull?.toInt() ?: 0
        val serverPublicKey = o.str("publicKey")
        if (endpointIp.isBlank() || endpointPort !in 1..65535 || serverPublicKey.isBlank()) {
            throw HideMeException(HideMeError.CONFIG, 0, "connect reply has no endpoint/key")
        }
        // allowedIps in the reply are the addresses assigned to
        // this client (the official client puts them on the
        // interface); the peer's allowed IPs are the default
        // routes, as in the official client.
        val assigned = stringList(o["allowedIps"]).map { ip ->
            when {
                '/' in ip -> ip
                ':' in ip -> "$ip/128"
                else -> "$ip/32"
            }
        }
        val dns = stringList(o["DNS"])
        val keepaliveSeconds =
            ((o["persistentKeepalive"] as? JsonPrimitive)?.longOrNull ?: 0L) / 1_000_000_000L
        val link = buildString {
            append("wireguard://")
            append(percentEncode(keys.privateKey))
            append('@')
            append(if (':' in endpointIp) "[$endpointIp]" else endpointIp)
            append(':').append(endpointPort)
            append("?publickey=").append(percentEncode(serverPublicKey))
            o.str("presharedKey").takeIf { it.isNotBlank() }?.let {
                append("&presharedkey=").append(percentEncode(it))
            }
            if (assigned.isNotEmpty()) {
                append("&address=").append(percentEncode(assigned.joinToString(",")))
            }
            append("&allowedips=").append(percentEncode("0.0.0.0/0,::/0"))
            if (dns.isNotEmpty()) {
                append("&dns=").append(percentEncode(dns.joinToString(",")))
            }
            if (keepaliveSeconds > 0) append("&keepalive=").append(keepaliveSeconds)
            append("&mtu=1280")
            append("#hide.me")
        }
        val session = HideMeSession(
            subscriptionId = subscriptionId,
            profileId = profileId,
            hostname = server.hostname,
            hostLabel = server.hostLabel,
            sessionToken = o.str("sessionToken"),
            port = port,
            wireguardLink = link,
            createdAtMs = currentTimeMillis(),
        )
        // A stale token still opened the session; rotate it now
        // so the next connect does not have to. Best effort: the
        // session above is already live.
        val rotated = if ((o["staleAccessToken"] as? JsonPrimitive)?.booleanOrNull == true) {
            runCatching { auth.copy(accessToken = refreshToken(auth, server)) }
                .getOrDefault(auth)
        } else {
            auth
        }
        return HideMeConnectOutcome(session, rotated)
    }

    /** Close a session opened by [connect]. Best effort. */
    suspend fun disconnect(session: HideMeSession) {
        if (session.sessionToken.isBlank()) return
        val server = HideMeProfile(hostname = session.hostname)
        val body = jsonBody(
            "domain" to "hide.me",
            "host" to session.hostLabel,
            "sessionToken" to session.sessionToken,
        )
        // Engine-control teardown, deliberately direct first (then
        // via a running engine): the tunnel this session ran on is
        // stopping, so routing the close through it is unreliable,
        // and the session token is worthless once closed. The port
        // the session was opened on first, then the other one.
        var lastError: Exception? = null
        for (port in intArrayOf(session.port, if (session.port == 432) 430 else 432)) {
            for (socks in listOf(null, VpnManager.activeSocksPort)) {
                try {
                    hideMeRestPost(server.hostname, port, "disconnect", body, socks)
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                }
            }
        }
        throw lastError ?: HideMeException(HideMeError.NETWORK, 0, "disconnect failed")
    }

    // ── JSON helpers ────────────────────────────────────────────────

    private fun jsonBody(vararg pairs: Pair<String, String>): String =
        JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) }).toString()

    private fun parseObject(body: String): JsonObject? =
        runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()

    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun stringList(el: kotlinx.serialization.json.JsonElement?): List<String> =
        (el as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.filter { it.isNotBlank() }
            .orEmpty()

    private fun percentEncode(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val c = byte.toInt().toChar()
            if (c.isLetterOrDigit() || c == '-' || c == '_' || c == '.' || c == '~') {
                append(c)
            } else {
                append('%')
                append((byte.toInt() and 0xff).toString(16).uppercase().padStart(2, '0'))
            }
        }
    }
}

class HideMeConnectOutcome(
    val session: HideMeSession,
    /** Auth to re-seal (token rotated/renewed), or the stored one. */
    val auth: HideMeStoredAuth,
)
