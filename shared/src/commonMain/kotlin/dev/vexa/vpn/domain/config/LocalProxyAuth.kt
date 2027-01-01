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
        /** Proxy-only toggle off: no credentials, the user-facing
         *  proxy stays open on loopback by the user's choice.
         *  Internal hops still demand [InternalSocketAuth]. */
        Off,

        /** TUN mode: ephemeral credentials, never shown. */
        Ephemeral,

        /** Proxy-only: the stored viewable pair. */
        Stored,

        /** Proxy-only with a blank stored pair: generate, persist, then use. */
        GenerateAndStore,
    }

    fun decide(settings: AppSettings, proxyOnly: Boolean): Decision = when {
        // TUN mode: no app outside Vexa is meant to dial the front
        // (the TUN bridge and internal probes present the
        // credentials), so it is always ephemeral-authenticated.
        // The toggle cannot open it: that would hand every other
        // app on the phone a working proxy into the tunnel.
        !proxyOnly -> Decision.Ephemeral
        // Proxy-only is the one user-facing listener: the toggle
        // is the user's explicit choice there.
        !settings.localProxyAuth -> Decision.Off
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

    /**
     * Authenticates EVERY loopback inbound in an Xray config, or
     * returns null (fail closed: the caller must not start the
     * core) when a loopback inbound cannot be authenticated.
     *
     * - Loopback (or listen-less, which Xray binds on every
     *   interface) socks/mixed/http inbounds get [credentials],
     *   forced onto 127.0.0.1 when listen was blank. An inbound
     *   that already carries accounts (the Aether egress inbound,
     *   an imported config's own pair) is already authenticated
     *   and is left exactly as built — overwriting it would break
     *   the hop that dials it with its own pair.
     * - A loopback inbound of any other protocol (dokodemo-door,
     *   vless, ...) has no generic password surface here: null,
     *   never a silently open listener. A `tun` inbound listens
     *   on no socket and is left alone; a unix-socket listen is
     *   filesystem-protected (app-private directory) and left.
     * - Non-loopback inbounds are the deliberate LAN-sharing
     *   listeners with their own auth toggle; untouched.
     * - Imported `api`/`metrics` sections are stripped: an
     *   imported config must not open a control listener; the
     *   transform re-adds its stats-only API on a random port.
     * - Unparseable JSON, a missing/non-array/empty inbound list,
     *   or a non-object inbound: null. The old behaviour returned
     *   the config unchanged, which started it open.
     *
     * [openPort] is the one deliberate exception: the user-facing
     * proxy-only front (and its HTTP twin at +1) when the user
     * turned its password off. Every other loopback inbound is
     * still secured with [credentials] (the internal token), so
     * that choice never opens an internal hop.
     */
    fun secureXray(
        json: String,
        credentials: Credentials,
        port: Int? = null,
        openPort: Int? = null,
    ): String? {
        val root = runCatching { Json.parseToJsonElement(json) as? JsonObject }
            .getOrNull() ?: return null
        val inbounds = root["inbounds"] as? JsonArray ?: return null
        if (inbounds.isEmpty()) return null
        val secured = buildJsonArray {
            for (element in inbounds) {
                val inbound = element as? JsonObject ?: return null
                val protocol = (inbound["protocol"] as? JsonPrimitive)
                    ?.contentOrNull?.lowercase() ?: return null
                val listen = (inbound["listen"] as? JsonPrimitive)?.contentOrNull
                val inboundPort = (inbound["port"] as? JsonPrimitive)
                    ?.contentOrNull?.trim()?.toIntOrNull()
                when {
                    protocol == "tun" -> add(inbound)
                    openPort != null && (inboundPort == openPort ||
                        inboundPort == openPort + 1) &&
                        (protocol in XRAY_SOCKS_PROTOCOLS || protocol == "http") &&
                        (listen.isNullOrBlank() ||
                            ImportedListeners.isLoopback(listen)) -> add(
                        JsonObject(inbound + ("listen" to JsonPrimitive("127.0.0.1"))),
                    )
                    listen != null && isSocketPath(listen) -> add(inbound)
                    listen != null && listen.isNotBlank() &&
                        !ImportedListeners.isLoopback(listen) -> add(inbound)
                    protocol in XRAY_SOCKS_PROTOCOLS || protocol == "http" -> {
                        val settings = inbound["settings"] as? JsonObject
                            ?: JsonObject(emptyMap())
                        if (hasAccounts(settings)) {
                            add(inbound)
                        } else {
                            val accounts = buildJsonArray {
                                add(buildJsonObject {
                                    put("user", credentials.user)
                                    put("pass", credentials.pass)
                                })
                            }
                            val newSettings = if (protocol == "http") {
                                JsonObject(settings + ("accounts" to accounts))
                            } else {
                                JsonObject(
                                    settings + mapOf(
                                        "auth" to JsonPrimitive("password"),
                                        "accounts" to accounts,
                                    ),
                                )
                            }
                            add(
                                JsonObject(
                                    inbound + mapOf(
                                        "listen" to JsonPrimitive("127.0.0.1"),
                                        "settings" to newSettings,
                                    ),
                                ),
                            )
                        }
                    }
                    else -> return null
                }
            }
        }
        val stripped = root.filterKeys { it != "api" && it != "metrics" }
        return JsonObject(stripped + ("inbounds" to secured)).toString()
    }

    private fun hasAccounts(settings: JsonObject): Boolean =
        (settings["accounts"] as? JsonArray)?.any { account ->
            val obj = account as? JsonObject
            val user = (obj?.get("user") as? JsonPrimitive)?.contentOrNull
            val pass = (obj?.get("pass") as? JsonPrimitive)?.contentOrNull
            !user.isNullOrBlank() && !pass.isNullOrBlank()
        } == true

    private fun isSocketPath(listen: String): Boolean {
        val value = listen.trim()
        return value.startsWith("/") || value.startsWith("@")
    }

    /**
     * The sing-box twin of [secureXray]: every loopback (or
     * listen-less) mixed/socks/http inbound gets [credentials] as
     * its only user, an already-authenticated inbound is left
     * alone, `tun` and unix-socket inbounds are left, LAN
     * inbounds keep their own toggle, and anything else on
     * loopback — or an unparseable/shapeless config — returns
     * null so the caller fails closed instead of starting open.
     * A clash API / api service with a blank secret gains one
     * (the local pair's password; only this app reads it back
     * from the config it built).
     */
    fun secureSingBox(json: String, credentials: Credentials): String? {
        val root = runCatching { SingBoxJson.parse(json) as? JsonObject }
            .getOrNull() ?: return null
        val inbounds = root["inbounds"] as? JsonArray ?: return null
        if (inbounds.isEmpty()) return null
        val secured = buildJsonArray {
            for (element in inbounds) {
                val inbound = element as? JsonObject ?: return null
                val type = (inbound["type"] as? JsonPrimitive)
                    ?.contentOrNull?.lowercase() ?: return null
                val listen = (inbound["listen"] as? JsonPrimitive)?.contentOrNull
                when {
                    type == "tun" -> add(inbound)
                    listen != null && isSocketPath(listen) -> add(inbound)
                    listen != null && listen.isNotBlank() &&
                        !ImportedListeners.isLoopback(listen) -> add(inbound)
                    type in SING_BOX_PROXY_TYPES -> {
                        if (hasUsers(inbound)) {
                            add(inbound)
                        } else {
                            add(
                                JsonObject(
                                    inbound + mapOf(
                                        "listen" to JsonPrimitive("127.0.0.1"),
                                        "users" to buildJsonArray {
                                            add(buildJsonObject {
                                                put("username", credentials.user)
                                                put("password", credentials.pass)
                                            })
                                        },
                                    ),
                                ),
                            )
                        }
                    }
                    // Other loopback inbound types authenticate by
                    // their own credential fields; only keep one
                    // that visibly carries them.
                    hasUsers(inbound) ||
                        !(inbound["password"] as? JsonPrimitive)
                            ?.contentOrNull.isNullOrBlank() -> add(inbound)
                    else -> return null
                }
            }
        }
        var out = JsonObject(root + ("inbounds" to secured))
        out = secureClashApi(out, credentials)
        out = secureApiServices(out, credentials)
        return out.toString()
    }

    private val SING_BOX_PROXY_TYPES = setOf("mixed", "socks", "http")

    private fun hasUsers(inbound: JsonObject): Boolean =
        (inbound["users"] as? JsonArray)?.any { user ->
            val obj = user as? JsonObject
            val name = (obj?.get("username") as? JsonPrimitive)?.contentOrNull
            val pass = (obj?.get("password") as? JsonPrimitive)?.contentOrNull
            !name.isNullOrBlank() && !pass.isNullOrBlank()
        } == true

    private fun secureClashApi(root: JsonObject, credentials: Credentials): JsonObject {
        val experimental = root["experimental"] as? JsonObject ?: return root
        val clash = experimental["clash_api"] as? JsonObject ?: return root
        val controller = (clash["external_controller"] as? JsonPrimitive)?.contentOrNull
        if (controller.isNullOrBlank()) {
            // No controller address: no listener to protect, and
            // sing-box would not open one.
            return root
        }
        val secret = (clash["secret"] as? JsonPrimitive)?.contentOrNull
        if (!secret.isNullOrBlank()) return root
        val secured = JsonObject(clash + ("secret" to JsonPrimitive(credentials.pass)))
        return JsonObject(
            root + ("experimental" to JsonObject(experimental + ("clash_api" to secured))),
        )
    }

    private fun secureApiServices(root: JsonObject, credentials: Credentials): JsonObject {
        val services = root["services"] as? JsonArray ?: return root
        var changed = false
        val secured = buildJsonArray {
            services.forEach { element ->
                val service = element as? JsonObject
                val type = (service?.get("type") as? JsonPrimitive)?.contentOrNull
                val secret = (service?.get("secret") as? JsonPrimitive)?.contentOrNull
                if (service != null && type == "api" && secret.isNullOrBlank()) {
                    add(JsonObject(service + ("secret" to JsonPrimitive(credentials.pass))))
                    changed = true
                } else {
                    add(element)
                }
            }
        }
        return if (changed) JsonObject(root + ("services" to secured)) else root
    }
}
