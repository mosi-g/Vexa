package dev.vexa.vpn.domain.config

import dev.vexa.vpn.domain.model.AppSettings
import dev.vexa.vpn.platform.installLocalProxyAuthenticator
import dev.vexa.vpn.platform.secureRandomToken
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile

/**
 * Authentication for the loopback SOCKS/HTTP proxy this app
 * exposes to the device (the Xray front inbound at the local
 * proxy port, HTTP at port+1 when enabled, and the sing-box
 * local inbound). Every engine that cannot authenticate its
 * own loopback listener (Tor, Geph, Lantern, Psiphon, Aether:
 * none of their config surfaces used here takes a SOCKS
 * username/password) sits behind that front, so this is the
 * one place a password can be enforced for all of them. Their
 * backend ports stay loopback-only; see docs/LOCAL_PROXY_AUTH.md
 * for the per-engine audit and the residual risk.
 *
 * Two credential kinds, chosen by [decide]:
 * - TUN mode: ephemeral per-session credentials ([begin]).
 *   Nothing outside this app needs them (the TUN bridge and
 *   the internal probes present them), so they are never shown
 *   and rotate every session. This stops other apps using the
 *   tunnel SOCKS port to reveal/use the VPN.
 * - Proxy-only mode: the persistent, viewable pair from
 *   settings ([AppSettings.localProxyUsername] /
 *   [AppSettings.localProxyPassword]), because the user must
 *   type it into the apps they point at the port. Generated
 *   and persisted on first use when blank.
 *
 * [current] is what internal consumers (readiness/exit probes,
 * speed test, ping) present, in both modes.
 */
object LocalProxyAuth {
    data class Credentials(val user: String, val pass: String)

    const val DEFAULT_USER = "vexa"
    const val PASSWORD_LENGTH = 20

    /** What a session start should do about local proxy auth. */
    enum class Decision {
        /** Toggle off: no credentials, proxy stays open on loopback. */
        Off,

        /** TUN mode: ephemeral credentials, never shown. */
        Ephemeral,

        /** Proxy-only: the stored viewable pair. */
        Stored,

        /** Proxy-only with a blank stored pair: generate, persist, then use. */
        GenerateAndStore,
    }

    fun decide(settings: AppSettings, proxyOnly: Boolean): Decision = when {
        !settings.localProxyAuth -> Decision.Off
        !proxyOnly -> Decision.Ephemeral
        storedCredentials(settings) != null -> Decision.Stored
        else -> Decision.GenerateAndStore
    }

    /**
     * The stored proxy-only pair, or null when either half is
     * blank or too long for the SOCKS5 username/password
     * sub-negotiation (one length byte each, so 255 bytes max;
     * a longer stored value can never authenticate and is
     * treated as missing so it gets regenerated).
     */
    fun storedCredentials(settings: AppSettings): Credentials? {
        val user = settings.localProxyUsername.trim()
        val pass = settings.localProxyPassword
        if (user.isEmpty() || pass.isEmpty()) return null
        if (user.encodeToByteArray().size > 255 || pass.encodeToByteArray().size > 255) return null
        return Credentials(user, pass)
    }

    /**
     * [settings] with any unusable half of the stored pair
     * (blank, or too long to ever authenticate) replaced, so
     * the pair the proxy demands is always the pair settings
     * shows. A usable pair is returned unchanged.
     */
    fun withGeneratedCredentials(settings: AppSettings): AppSettings = settings.copy(
        localProxyUsername = settings.localProxyUsername.trim()
            .takeIf { it.isNotEmpty() && it.encodeToByteArray().size <= 255 }
            ?: DEFAULT_USER,
        localProxyPassword = settings.localProxyPassword
            .takeIf { it.isNotEmpty() && it.encodeToByteArray().size <= 255 }
            ?: secureRandomToken(PASSWORD_LENGTH),
    )

    /** A fresh password for the settings UI's regenerate action. */
    fun generatedPassword(): String = secureRandomToken(PASSWORD_LENGTH)

    private const val XRAY_SOCKS_TAG = "socks-in"

    private val XRAY_SOCKS_PROTOCOLS = setOf("socks", "mixed")

    @Volatile
    var current: Credentials? = null
        private set

    fun begin(): Credentials =
        beginWith(Credentials(user = "z" + secureRandomToken(11), pass = secureRandomToken(28)))

    /** Starts a session on known credentials (proxy-only stored pair). */
    fun beginWith(credentials: Credentials): Credentials {
        current = credentials
        installLocalProxyAuthenticator()
        return credentials
    }

    fun end() {
        current = null
    }

    fun secureXray(json: String, credentials: Credentials, port: Int? = null): String {
        val root = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return json
        val inbounds = root["inbounds"] as? JsonArray ?: return json
        var changed = false
        val secured = buildJsonArray {
            inbounds.forEach { element ->
                val inbound = element as? JsonObject
                val tag = (inbound?.get("tag") as? JsonPrimitive)?.contentOrNull
                val protocol = (inbound?.get("protocol") as? JsonPrimitive)?.contentOrNull?.lowercase()
                val inboundPort = (inbound?.get("port") as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()
                val bridged = tag == XRAY_SOCKS_TAG || (port != null && inboundPort == port)
                if (inbound != null && bridged && protocol in XRAY_SOCKS_PROTOCOLS) {
                    val settings = inbound["settings"] as? JsonObject ?: JsonObject(emptyMap())
                    add(JsonObject(inbound + ("settings" to JsonObject(settings + mapOf(
                        "auth" to JsonPrimitive("password"),
                        "accounts" to buildJsonArray {
                            add(buildJsonObject {
                                put("user", credentials.user)
                                put("pass", credentials.pass)
                            })
                        },
                    )))))
                    changed = true
                } else if (inbound != null && protocol == "http" && isLocalListen(inbound)) {
                    val settings = inbound["settings"] as? JsonObject ?: JsonObject(emptyMap())
                    add(JsonObject(inbound + ("settings" to JsonObject(settings + ("accounts" to buildJsonArray {
                        add(buildJsonObject {
                            put("user", credentials.user)
                            put("pass", credentials.pass)
                        })
                    })))))
                    changed = true
                } else {
                    add(element)
                }
            }
        }
        return if (changed) JsonObject(root + ("inbounds" to secured)).toString() else json
    }

    private fun isLocalListen(inbound: JsonObject): Boolean =
        (inbound["listen"] as? JsonPrimitive)?.contentOrNull?.let(ImportedListeners::isLoopback) == true

    fun secureSingBox(json: String, credentials: Credentials): String {
        val root = runCatching { SingBoxJson.parse(json) as? JsonObject }.getOrNull() ?: return json
        val inbounds = root["inbounds"] as? JsonArray ?: return json
        var changed = false
        val secured = buildJsonArray {
            inbounds.forEach { element ->
                val inbound = element as? JsonObject
                val tag = (inbound?.get("tag") as? JsonPrimitive)?.contentOrNull
                if (inbound != null && (tag == SingBoxConfigs.LOCAL_TAG || tag == SingBoxConfigs.LEGACY_LOCAL_TAG)) {
                    add(JsonObject(inbound + ("users" to buildJsonArray {
                        add(buildJsonObject {
                            put("username", credentials.user)
                            put("password", credentials.pass)
                        })
                    })))
                    changed = true
                } else {
                    add(element)
                }
            }
        }
        return if (changed) JsonObject(root + ("inbounds" to secured)).toString() else json
    }
}
