package dev.vexa.vpn.domain.config


import dev.vexa.vpn.platform.currentTimeMillis
import dev.vexa.vpn.platform.httpJson
import dev.vexa.vpn.platform.secureRandomBytes
import dev.vexa.vpn.platform.sha256
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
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
 * Firefox VPN (Mozilla's free built-in VPN) account engine.
 *
 * Sign-in is browser-only: Mozilla's own sign-in page runs in a
 * WebView and hands the app a session token over WebChannel (see
 * FirefoxSignInDialog); the password never reaches the app. The
 * session is exchanged for OAuth tokens (offline access) and only
 * the refresh token is kept, sealed in ConfigRepository keyed by
 * subscription id — never in a profile, so it cannot leak into
 * share links or exports. Refreshing servers/quota reuses the
 * sealed refresh token; no re-login while it stays valid.
 *
 * Data plane: Guardian (vpn.mozilla.org) issues a short-lived
 * ProxyPass; the engine front (FirefoxController on Android) opens
 * TLS to the chosen Fastly edge and issues HTTP CONNECT with that
 * pass, renewing it in-session. Destination TCP ports are limited
 * by Mozilla to 80/443/8080/8443 and there is no UDP.
 */
@Serializable
data class FirefoxProfile(
    /** Fastly edge hostname, e.g. "bru148.m1.fastly-masque.net". */
    val hostname: String = "",
    val port: Int = 2499,
    val countryCode: String = "",
    val countryName: String = "",
    val cityName: String = "",
) {
    val isValid: Boolean get() = hostname.isNotBlank() && port in 1..65535
    val label: String
        get() = listOf(countryName, cityName).filter { it.isNotBlank() }
            .distinct().joinToString(" / ").ifBlank { hostname }
}

/** Quota as Guardian reports it in X-Quota-* headers. */
@Serializable
data class FirefoxQuota(
    val unlimited: Boolean = false,
    val limitBytes: Long = 0,
    val remainingBytes: Long = 0,
    /** Epoch seconds; 0 when Guardian sent an ISO date we keep raw. */
    val resetEpochSeconds: Long = 0,
    val resetRaw: String = "",
)

/**
 * Persisted Firefox auth, sealed in the repository. The refresh
 * token is the durable credential; the access token and last quota
 * are cached so opening the sheet shows account state without a
 * login round-trip.
 */
@Serializable
data class FirefoxStoredAuth(
    val email: String = "",
    val refreshToken: String = "",
    val accessToken: String = "",
    val accessExpiresAtMs: Long = 0,
    val quota: FirefoxQuota? = null,
) {
    val isUsable: Boolean get() = refreshToken.isNotBlank()
    val accessFresh: Boolean
        get() = accessToken.isNotBlank() &&
            accessExpiresAtMs > currentTimeMillis() + 60_000

    fun toStoredJson(): String = Json.encodeToString(this)

    companion object {
        fun fromStoredJson(raw: String): FirefoxStoredAuth? = runCatching {
            Json { ignoreUnknownKeys = true }.decodeFromString<FirefoxStoredAuth>(raw)
        }.getOrNull()?.takeIf { it.isUsable }
    }
}

enum class FirefoxError { NOT_SIGNED_IN, EXPIRED, REGION, QUOTA, NETWORK, CONFIG }

class FirefoxException(
    val error: FirefoxError,
    val status: Int = 0,
    detail: String = "",
) : Exception("Firefox $error" + if (detail.isBlank()) "" else ": $detail")

class FirefoxAccountResult(
    val auth: FirefoxStoredAuth,
    val servers: List<FirefoxProfile>,
    val quota: FirefoxQuota?,
)

private data class FirefoxTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSeconds: Long,
)

private data class FirefoxPass(val token: String, val quota: FirefoxQuota?)

@OptIn(ExperimentalEncodingApi::class)
class FirefoxApi {
    companion object {
        private const val FXA_BASE = "https://api.accounts.firefox.com/v1"
        private const val OAUTH_HOST = "https://oauth.accounts.firefox.com/v1/token"
        private const val CLIENT_ID = "5882386c6d801776"
        private const val SCOPE = "profile https://identity.mozilla.com/apps/vpn"
        private const val GUARDIAN = "https://vpn.mozilla.org"
        private const val SERVER_LIST =
            "https://firefox.settings.services.mozilla.com/v1/buckets/main/" +
                "collections/vpn-serverlist/records"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:158.0) " +
                "Gecko/20100101 Firefox/158.0"
        private const val PREFIX = "identity.mozilla.com/picl/v1/"
    }

    private fun headers(extra: Map<String, String> = emptyMap()): Map<String, String> =
        mapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to "application/json",
            // gzip here is associated with Fastly's HTTP 406 challenge.
            "Accept-Encoding" to "identity",
            "Content-Type" to "application/json",
        ) + extra

    /**
     * SOCKS port for account traffic: through the Aether carrier
     * when the Firefox section runs over Aether (the public entry
     * points start it via AetherCarrier.routed; a request that
     * finds no carrier is refused, never direct), else through
     * the tunnel when a session is up, fail closed instead of
     * linking the real IP to the Mozilla account; direct only
     * when disconnected (or when the tunnel carries this app
     * itself). Engine bootstrap ([passFor], renewing the
     * ProxyPass the data plane runs on) is the exception: it
     * stays direct unless the caller names the carrier port the
     * engine itself dials through, because routing it through
     * the tunnel it keeps alive would deadlock renewal when the
     * pass expires.
     */
    private fun accountSocks(): Int? = try {
        dev.vexa.vpn.core.AetherCarrier.socksPortFor(
            dev.vexa.vpn.domain.model.AetherRouteTarget.Firefox,
            "Firefox account request",
        )
    } catch (e: IllegalStateException) {
        throw FirefoxException(FirefoxError.NETWORK, 0, e.message.orEmpty())
    }

    // ── FxA ─────────────────────────────────────────────────────────

    /** True once the browser session finished its verification step. */
    suspend fun sessionVerified(sessionToken: String): Boolean =
        dev.vexa.vpn.core.AetherCarrier.routed(
            dev.vexa.vpn.domain.model.AetherRouteTarget.Firefox,
        ) { sessionVerifiedOverAetherInner(sessionToken) }

    private suspend fun sessionVerifiedOverAetherInner(sessionToken: String): Boolean {
        val url = "$FXA_BASE/recovery_email/status"
        val response = httpJson(
            "GET", url,
            headers(mapOf("Authorization" to hawkHeader("GET", url, sessionToken, ""))),
            null,
            socksPort = accountSocks(),
        )
        if (response.code != 200) throw fxaError(response.code, response.body)
        return parseObject(response.body)?.bool("verified") == true
    }

    /**
     * Browser session -> OAuth tokens. The api.accounts host raises
     * Fastly's 406 challenge on this call; Mozilla's published OAuth
     * host accepts the same grant, so it goes first, then the api
     * host, then the PKCE authorization-code flow.
     */
    suspend fun exchangeSession(sessionToken: String, email: String): FirefoxStoredAuth =
        dev.vexa.vpn.core.AetherCarrier.routed(
            dev.vexa.vpn.domain.model.AetherRouteTarget.Firefox,
        ) { exchangeSessionOverAetherInner(sessionToken, email) }

    private suspend fun exchangeSessionOverAetherInner(sessionToken: String, email: String): FirefoxStoredAuth {
        val socksPort = accountSocks()
        val body = jsonBody(
            "client_id" to CLIENT_ID,
            "grant_type" to "fxa-credentials",
            "scope" to SCOPE,
            "access_type" to "offline",
        )
        var last: FirefoxException? = null
        for (url in listOf(OAUTH_HOST, "$FXA_BASE/oauth/token")) {
            val response = httpJson(
                "POST", url,
                headers(mapOf("Authorization" to hawkHeader("POST", url, sessionToken, body))),
                body,
                socksPort = socksPort,
            )
            if (response.code == 200) {
                return authOf(email, parseTokens(response.body, null))
            }
            last = fxaError(response.code, response.body)
        }
        return authOf(email, exchangeViaCode(sessionToken, last, socksPort))
    }

    private suspend fun exchangeViaCode(
        sessionToken: String,
        previous: FirefoxException?,
        socksPort: Int?,
    ): FirefoxTokens {
        fun b64(bytes: ByteArray): String =
            Base64.UrlSafe.encode(bytes).trimEnd('=')
        val verifier = b64(secureRandomBytes(32))
        val challenge = b64(sha256(verifier.encodeToByteArray()))
        val state = b64(secureRandomBytes(16))
        val authBody = jsonBody(
            "client_id" to CLIENT_ID,
            "response_type" to "code",
            "scope" to SCOPE,
            "state" to state,
            "access_type" to "offline",
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
        )
        val authUrl = "$FXA_BASE/oauth/authorization"
        val authResponse = httpJson(
            "POST", authUrl,
            headers(mapOf("Authorization" to hawkHeader("POST", authUrl, sessionToken, authBody))),
            authBody,
            socksPort = socksPort,
        )
        if (authResponse.code != 200) {
            throw previous ?: fxaError(authResponse.code, authResponse.body)
        }
        val authJson = parseObject(authResponse.body)
        val code = authJson?.str("code").orEmpty()
        if (code.isBlank() || authJson?.str("state") != state) {
            throw previous ?: FirefoxException(FirefoxError.CONFIG, 500, "bad authorization reply")
        }
        val tokenBody = jsonBody(
            "client_id" to CLIENT_ID,
            "grant_type" to "authorization_code",
            "code" to code,
            "code_verifier" to verifier,
        )
        for (url in listOf(OAUTH_HOST, "$FXA_BASE/oauth/token")) {
            val response = httpJson("POST", url, headers(), tokenBody, socksPort = socksPort)
            if (response.code == 200) return parseTokens(response.body, null)
        }
        throw previous ?: FirefoxException(FirefoxError.NETWORK, 406, "oauth token refused")
    }

    private suspend fun refreshTokens(refreshToken: String, socksPort: Int?): FirefoxTokens {
        val body = jsonBody(
            "client_id" to CLIENT_ID,
            "grant_type" to "refresh_token",
            "refresh_token" to refreshToken,
            "scope" to SCOPE,
        )
        var response = httpJson("POST", "$FXA_BASE/oauth/token", headers(), body, socksPort = socksPort)
        if (response.code == 406) {
            val fallback = httpJson("POST", OAUTH_HOST, headers(), body, socksPort = socksPort)
            if (fallback.code == 200) response = fallback
        }
        if (response.code != 200) throw fxaError(response.code, response.body)
        return parseTokens(response.body, refreshToken)
    }

    private fun authOf(email: String, tokens: FirefoxTokens): FirefoxStoredAuth =
        FirefoxStoredAuth(
            email = email,
            refreshToken = tokens.refreshToken,
            accessToken = tokens.accessToken,
            accessExpiresAtMs = currentTimeMillis() + tokens.expiresInSeconds * 1000,
        )

    private fun parseTokens(body: String, fallbackRefresh: String?): FirefoxTokens {
        val json = parseObject(body)
            ?: throw FirefoxException(FirefoxError.CONFIG, 0, "token reply is not JSON")
        val access = json.str("access_token")
        if (access.isBlank()) throw FirefoxException(FirefoxError.CONFIG, 0, "no access token")
        return FirefoxTokens(
            accessToken = access,
            refreshToken = json.str("refresh_token").ifBlank { fallbackRefresh.orEmpty() },
            expiresInSeconds = json.long("expires_in") ?: 3600,
        )
    }

    private fun fxaError(status: Int, body: String): FirefoxException {
        val errno = parseObject(body)?.long("errno") ?: 0
        return when {
            status == 401 || errno == 108L || errno == 110L ->
                FirefoxException(FirefoxError.EXPIRED, status, "FxA errno $errno")
            status == 406 ->
                FirefoxException(FirefoxError.NETWORK, status, "Mozilla challenge (406)")
            else -> FirefoxException(FirefoxError.NETWORK, status, "FxA HTTP $status errno $errno")
        }
    }

    // Hawk signing (FxA session tokens): HKDF-SHA256 over the raw
    // token, info "identity.mozilla.com/picl/v1/sessionToken".
    private fun hawkHeader(
        method: String,
        url: String,
        sessionTokenHex: String,
        payload: String,
    ): String {
        val token = sessionTokenHex.hexToBytes()
        val out = hkdfSha256(token, null, (PREFIX + "sessionToken").encodeToByteArray(), 96)
        val id = out.copyOfRange(0, 32).toHex()
        val key = out.copyOfRange(32, 64)
        val afterScheme = url.substringAfter("://")
        val hostPort = afterScheme.substringBefore('/')
        val host = hostPort.substringBefore(':')
        val port = hostPort.substringAfter(':', "").toIntOrNull() ?: 443
        val resource = "/" + afterScheme.substringAfter('/', "")
        val timestamp = currentTimeMillis() / 1000
        val nonce = secureRandomBytes(6).toHex()
        val payloadHash = if (payload.isEmpty()) "" else sha256(
            "hawk.1.payload\napplication/json\n".encodeToByteArray() +
                payload.encodeToByteArray() + "\n".encodeToByteArray(),
        ).toHex()
        val normalized = listOf(
            "hawk.1.header", timestamp.toString(), nonce, method.uppercase(),
            resource, host.lowercase(), port.toString(), payloadHash, "", "",
        ).joinToString("\n")
        val mac = hmacSha256(key, normalized.encodeToByteArray()).toHex()
        val base = "Hawk id=\"$id\", ts=\"$timestamp\", nonce=\"$nonce\", mac=\"$mac\""
        return if (payloadHash.isNotEmpty()) "$base, hash=\"$payloadHash\"" else base
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val block = if (key.size > 64) sha256(key) else key
        val padded = ByteArray(64)
        block.copyInto(padded)
        val inner = ByteArray(64) { (padded[it].toInt() xor 0x36).toByte() }
        val outer = ByteArray(64) { (padded[it].toInt() xor 0x5c).toByte() }
        return sha256(outer + sha256(inner + data))
    }

    private fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray?,
        info: ByteArray,
        length: Int,
    ): ByteArray {
        val prk = hmacSha256(salt ?: ByteArray(32), ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            t = hmacSha256(prk, t + info + byteArrayOf(counter.toByte()))
            val take = minOf(32, length - offset)
            t.copyInto(out, offset, 0, take)
            offset += take
            counter++
        }
        return out
    }

    // ── Guardian ────────────────────────────────────────────────────

    /**
     * Fresh ProxyPass + quota. Direct first; on the CDN edge's 451
     * region refusal the doubled-slash path (which the edge rule
     * does not match) is tried. 401/403 are returned to the caller
     * via [FirefoxException] status so it can refresh/activate.
     */
    suspend fun fetchPass(accessToken: String): Pair<String, FirefoxQuota?> =
        dev.vexa.vpn.core.AetherCarrier.routed(
            dev.vexa.vpn.domain.model.AetherRouteTarget.Firefox,
        ) { fetchPassOverAetherInner(accessToken) }

    private suspend fun fetchPassOverAetherInner(accessToken: String): Pair<String, FirefoxQuota?> {
        val pass = guardianPass(accessToken, accountSocks())
        return pass.token to pass.quota
    }

    private suspend fun guardianPass(accessToken: String, socksPort: Int?): FirefoxPass {
        var lastStatus = 0
        for (path in listOf("/api/v1/fpn/token", "//api/v1/fpn/token")) {
            val response = httpJson(
                "GET", GUARDIAN + path,
                headers(
                    mapOf(
                        "Authorization" to "Bearer $accessToken",
                        "Cache-Control" to "max-age=0",
                    ),
                ),
                null,
                socksPort = socksPort,
            )
            lastStatus = response.code
            if (response.code == 200) {
                val token = parseObject(response.body)?.str("token").orEmpty()
                if (token.isBlank()) {
                    throw FirefoxException(FirefoxError.CONFIG, 200, "empty proxy pass")
                }
                return FirefoxPass(token, parseQuota(response.headers))
            }
            if (response.code != 451) {
                throw guardianError(response.code, response.headers)
            }
        }
        throw FirefoxException(FirefoxError.REGION, lastStatus, "Guardian refused this region")
    }

    private suspend fun guardianActivate(accessToken: String, socksPort: Int?) {
        for (path in listOf("/api/v1/fpn/activate", "//api/v1/fpn/activate")) {
            val response = httpJson(
                "POST", GUARDIAN + path,
                headers(mapOf("Authorization" to "Bearer $accessToken")),
                "",
                socksPort = socksPort,
            )
            if (response.code == 200) return
            if (response.code != 451) throw guardianError(response.code, response.headers)
        }
        throw FirefoxException(FirefoxError.REGION, 451, "Guardian refused this region")
    }

    private fun guardianError(status: Int, headers: Map<String, String>): FirefoxException =
        when (status) {
            401 -> FirefoxException(FirefoxError.EXPIRED, status, "access token refused")
            403 -> FirefoxException(FirefoxError.NOT_SIGNED_IN, status, "not entitled yet")
            429 -> FirefoxException(FirefoxError.QUOTA, status, "quota exhausted")
            451 -> FirefoxException(FirefoxError.REGION, status, "region refused")
            else -> FirefoxException(FirefoxError.NETWORK, status, "Guardian HTTP $status")
        }

    private fun parseQuota(headers: Map<String, String>): FirefoxQuota? {
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.trim()
        if (header("X-Quota-Unlimited").equals("true", ignoreCase = true)) {
            return FirefoxQuota(unlimited = true)
        }
        val limit = header("X-Quota-Limit")?.toLongOrNull() ?: return null
        val remaining = header("X-Quota-Remaining")?.toLongOrNull() ?: return null
        if (limit < 0 || remaining < 0 || remaining > limit) return null
        val resetRaw = header("X-Quota-Reset").orEmpty()
        return FirefoxQuota(
            unlimited = false,
            limitBytes = limit,
            remainingBytes = remaining,
            resetEpochSeconds = resetRaw.toLongOrNull() ?: 0,
            resetRaw = resetRaw,
        )
    }

    // ── Servers + account refresh ───────────────────────────────────

    suspend fun fetchServers(): List<FirefoxProfile> =
        dev.vexa.vpn.core.AetherCarrier.routed(
            dev.vexa.vpn.domain.model.AetherRouteTarget.Firefox,
        ) { fetchServers(accountSocks()) }

    private suspend fun fetchServers(socksPort: Int?): List<FirefoxProfile> {
        val response = httpJson("GET", SERVER_LIST, headers(), null, socksPort = socksPort)
        if (response.code != 200) {
            throw FirefoxException(FirefoxError.NETWORK, response.code, "server list")
        }
        val data = parseObject(response.body)?.get("data") as? JsonArray
            ?: throw FirefoxException(FirefoxError.CONFIG, 0, "server list shape")
        val servers = mutableListOf<FirefoxProfile>()
        for (countryEl in data) {
            val country = countryEl as? JsonObject ?: continue
            val code = country.str("code")
            if (code.isBlank()) continue
            val cities = country["cities"] as? JsonArray ?: continue
            for (cityEl in cities) {
                val city = cityEl as? JsonObject ?: continue
                val list = city["servers"] as? JsonArray ?: continue
                for (serverEl in list) {
                    val server = serverEl as? JsonObject ?: continue
                    if (server.bool("quarantined") == true) continue
                    var host = server.str("hostname")
                    var port = (server.long("port") ?: 443).toInt()
                    val protocols = server["protocols"] as? JsonArray
                    if (protocols != null) {
                        for (protoEl in protocols) {
                            val proto = protoEl as? JsonObject ?: continue
                            if (proto.str("name") == "connect") {
                                host = proto.str("host").ifBlank { host }
                                port = (proto.long("port") ?: port.toLong()).toInt()
                                break
                            }
                        }
                    }
                    if (host.isBlank()) continue
                    if (port <= 0) port = 443
                    servers += FirefoxProfile(
                        hostname = host,
                        port = port,
                        countryCode = code,
                        countryName = country.str("name").ifBlank { code },
                        cityName = city.str("name"),
                    )
                }
            }
        }
        // Mozilla's list repeats some edges under more than one
        // country/city record (same hostname+port). One profile per
        // edge: duplicates later collide on the profile id reused
        // at refresh and crash the server grid's unique keys.
        // Sorted first so the Recommended record wins its edge.
        return servers.sortedWith(
            compareByDescending<FirefoxProfile> { it.countryCode == "REC" }
                .thenBy { it.countryName }
                .thenBy { it.cityName },
        ).distinctBy { it.hostname.lowercase() to it.port }
    }

    /**
     * Full account refresh from stored auth: access token renewed
     * only when stale (or refused), quota proven with a fresh pass
     * (activating entitlement on 403), servers re-fetched. The
     * returned auth carries any rotated refresh token and the quota
     * cache; the caller seals it back.
     */
    suspend fun fetchAccount(stored: FirefoxStoredAuth): FirefoxAccountResult =
        dev.vexa.vpn.core.AetherCarrier.routed(
            dev.vexa.vpn.domain.model.AetherRouteTarget.Firefox,
        ) { fetchAccountOverAetherInner(stored) }

    private suspend fun fetchAccountOverAetherInner(stored: FirefoxStoredAuth): FirefoxAccountResult {
        val socksPort = accountSocks()
        var auth = stored
        if (!auth.accessFresh) {
            auth = authOf(auth.email, refreshTokens(auth.refreshToken, socksPort))
                .copy(quota = auth.quota)
        }
        val quota = try {
            guardianPass(auth.accessToken, socksPort).quota
        } catch (e: FirefoxException) {
            when (e.status) {
                403 -> {
                    guardianActivate(auth.accessToken, socksPort)
                    guardianPass(auth.accessToken, socksPort).quota
                }
                401 -> {
                    auth = authOf(auth.email, refreshTokens(auth.refreshToken, socksPort))
                        .copy(quota = auth.quota)
                    guardianPass(auth.accessToken, socksPort).quota
                }
                else -> throw e
            }
        }
        val servers = fetchServers(socksPort)
        if (servers.isEmpty()) {
            throw FirefoxException(FirefoxError.CONFIG, 0, "no servers returned")
        }
        return FirefoxAccountResult(auth.copy(quota = quota ?: auth.quota), servers, quota)
    }

    /**
     * ProxyPass for the data plane, refreshing/activating as needed.
     * Used by the Android engine front at start and on renewal; the
     * updated auth (rotated tokens) is returned for re-sealing.
     * [socksPort] is the carrier the engine dials through when the
     * Firefox section runs over Aether (renewal then travels the
     * same path as the data plane); null keeps the direct
     * bootstrap for a Firefox profile running alone.
     */
    suspend fun passFor(
        stored: FirefoxStoredAuth,
        socksPort: Int? = null,
    ): Pair<FirefoxStoredAuth, String> {
        var auth = stored
        if (!auth.accessFresh) {
            auth = authOf(auth.email, refreshTokens(auth.refreshToken, socksPort))
                .copy(quota = auth.quota)
        }
        return try {
            val pass = guardianPass(auth.accessToken, socksPort)
            auth.copy(quota = pass.quota ?: auth.quota) to pass.token
        } catch (e: FirefoxException) {
            when (e.status) {
                403 -> {
                    guardianActivate(auth.accessToken, socksPort)
                    val pass = guardianPass(auth.accessToken, socksPort)
                    auth.copy(quota = pass.quota ?: auth.quota) to pass.token
                }
                401 -> {
                    auth = authOf(auth.email, refreshTokens(auth.refreshToken, socksPort))
                        .copy(quota = auth.quota)
                    val pass = guardianPass(auth.accessToken, socksPort)
                    auth.copy(quota = pass.quota ?: auth.quota) to pass.token
                }
                else -> throw e
            }
        }
    }

    // ── JSON helpers ────────────────────────────────────────────────

    private fun jsonBody(vararg pairs: Pair<String, String>): String =
        JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) }).toString()

    private fun parseObject(body: String): JsonObject? =
        runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()

    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull
}

private fun ByteArray.toHex(): String =
    joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }

private fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0) { "odd hex length" }
    return ByteArray(length / 2) { i -> substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
