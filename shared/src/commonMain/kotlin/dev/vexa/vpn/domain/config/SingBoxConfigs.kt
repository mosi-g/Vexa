package dev.vexa.vpn.domain.config

import dev.vexa.vpn.platform.secureRandomToken
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

object SingBoxConfigs {
    const val TUN_TAG = "vexa-tun"

    const val LOCAL_TAG = "vexa-local"

    /** Legacy inbound tag in imported configs; still recognized. */
    const val LEGACY_LOCAL_TAG = "zed-local"

    const val BLOCKED_APP = "vexa.blocked"

    data class Prepared(
        val json: String,

        val socksPort: Int,

        val addedTun: Boolean,
    )

    fun prepareForDevice(
        json: String,
        socksPort: Int = LocalProxy.SOCKS_PORT,
        ipv6: Boolean = true,

        device: DeviceOptions = DeviceOptions(),

        lan: XrayJsonBuilder.LanShare? = null,

        logLevel: String? = null,
    ): Prepared {
        val given = SingBoxJson.parse(json) as? JsonObject
            ?: throw IllegalArgumentException("the sing-box config is not a JSON object")
        val localPort = openLocalPort(given)
        val root = SingBoxLegacy.migrate(ImportedListeners.singBox(given))
        val inbounds = inboundsOf(root)

        val hasTun = inbounds.any { it.string("type") == "tun" }

        val newInbounds = buildJsonArray {
            if (!hasTun) add(tunInbound(ipv6, device))

            inbounds.forEach { add(if (it.string("type") == "tun") withDeviceOptions(it, device) else it) }
            if (localPort == null) add(localInbound(socksPort))
            lanInbounds(lan, inbounds).forEach { add(it) }
        }

        val route = root["route"] as? JsonObject
        val newRoute = withGuardRules(
            if (hasTun) route else routeForAddedTun(route),
            ipv6Enabled = ipv6,
        )

        val prepared = JsonObject(buildMap {
            putAll(root)
            put("inbounds", newInbounds)
            put("route", newRoute)
            experimentalWithCache(root, device)?.let { put("experimental", it) }
            ntp(root, device)?.let { put("ntp", it) }
            logSection(root, logLevel)?.let { put("log", it) }
        })
        return Prepared(SingBoxJson.encode(prepared), localPort ?: socksPort, addedTun = !hasTun)
    }

    data class PreparedDesktop(
        val json: String,

        val socksPort: Int,

        val clashApi: String,

        val clashSecret: String?,
    )

    fun prepareForDesktop(
        json: String,
        socksPort: Int,
        clashApiPort: Int,
        lan: XrayJsonBuilder.LanShare? = null,
        logLevel: String? = null,
        ipv6Enabled: Boolean = true,
    ): PreparedDesktop {
        val given = SingBoxJson.parse(json) as? JsonObject
            ?: throw IllegalArgumentException("the sing-box config is not a JSON object")
        val localPort = openLocalPort(given)
        val root = SingBoxLegacy.migrate(ImportedListeners.singBox(given))
        val inbounds = inboundsOf(root).filter { it.string("type") != "tun" }
        val newInbounds = buildJsonArray {
            inbounds.forEach { add(it) }
            if (localPort == null) add(localInbound(socksPort))
            lanInbounds(lan, inbounds).forEach { add(it) }
        }

        val experimental = root["experimental"] as? JsonObject
        val clash = experimental?.get("clash_api") as? JsonObject
        val controller = clash?.string("external_controller")?.takeIf { it.isNotBlank() } ?: "127.0.0.1:$clashApiPort"
        val secret = clash?.string("secret")?.takeIf { it.isNotBlank() } ?: secureRandomToken(32)
        val newExperimental = JsonObject(buildMap<String, JsonElement> {
            experimental?.let { putAll(it) }
            put("clash_api", JsonObject(buildMap {
                clash?.let { putAll(it) }
                put("external_controller", JsonPrimitive(controller))
                put("secret", JsonPrimitive(secret))
            }))
        })

        val route = root["route"] as? JsonObject
        val rules = (route?.get("rules") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val newRules = buildJsonArray {
            if (rules.none { it.string("action") == "sniff" && it["inbound"] == null }) {
                add(buildJsonObject { put("action", "sniff") })
            }
            if (rules.none { it.string("action") == "hijack-dns" }) add(buildJsonObject {
                put("protocol", "dns")
                put("action", "hijack-dns")
            })
            guardRules(ipv6Enabled).forEach { guard ->
                if (rules.none { it == guard }) add(guard)
            }
            rules.forEach { add(it) }
        }
        val newRoute = JsonObject(buildMap<String, JsonElement> {
            route?.let { putAll(it) }
            put("rules", newRules)
        })

        val prepared = JsonObject(buildMap {
            putAll(root)
            put("inbounds", newInbounds)
            put("route", newRoute)
            put("experimental", newExperimental)
            lockedServices(root)?.let { put("services", it) }
            logSection(root, logLevel)?.let { put("log", it) }
        })
        return PreparedDesktop(
            json = SingBoxJson.encode(prepared),
            socksPort = localPort ?: socksPort,
            clashApi = controller,
            clashSecret = secret,
        )
    }

    const val CARRIER_TAG = "vexa-carrier"

    /**
     * Repoint a full sing-box config at a cross-chain carrier SOCKS:
     * every outbound/endpoint/DNS server that would dial direct gets
     * `detour` to a fresh socks outbound for the carrier, including
     * `direct` outbounds (their dial then exits from the carrier,
     * never around it). Selector/urltest groups are left alone --
     * their members are patched. Block/dns outbounds and local DNS
     * servers do not dial. Fail closed: a config with nothing
     * patchable throws instead of running direct outside the carrier.
     */
    fun withCarrierProxy(
        json: String,
        carrierPort: Int,
        carrierAuth: LocalProxyAuth.Credentials? = null,
    ): String {
        val root = SingBoxJson.parse(json) as? JsonObject
            ?: throw IllegalArgumentException("the sing-box config is not a JSON object")
        var patched = 0
        fun patch(element: JsonElement, skipTypes: Set<String>): JsonElement {
            val obj = element as? JsonObject ?: return element
            val type = obj.string("type")?.lowercase()
            if (type == null || type in skipTypes) return element
            if (obj.string("detour")?.isNotBlank() == true) return element
            patched++
            return JsonObject(obj + ("detour" to JsonPrimitive(CARRIER_TAG)))
        }
        val outbounds = (root["outbounds"] as? JsonArray).orEmpty()
            .filterNot { (it as? JsonObject)?.string("tag") == CARRIER_TAG }
            .map { patch(it, setOf("block", "dns", "selector", "urltest")) }
        val endpoints = (root["endpoints"] as? JsonArray).orEmpty()
            .map { patch(it, emptySet()) }
        if (patched == 0) {
            throw IllegalStateException(
                "sing-box config has no outbound to attach the carrier to; " +
                    "refusing to run it direct outside the carrier",
            )
        }
        val carrier = buildJsonObject {
            put("type", "socks")
            put("tag", CARRIER_TAG)
            put("server", "127.0.0.1")
            put("server_port", carrierPort)
            put("version", "5")
            carrierAuth?.let {
                put("username", it.user)
                put("password", it.pass)
            }
        }
        val dns = root["dns"] as? JsonObject
        val newDns = dns?.let { d ->
            val servers = (d["servers"] as? JsonArray)?.map {
                patch(it, setOf("local", "fakeip", "dhcp", "mdns"))
            }
            if (servers == null) d else JsonObject(d + ("servers" to JsonArray(servers)))
        }
        val out = JsonObject(buildMap {
            putAll(root)
            put("outbounds", JsonArray(outbounds + carrier))
            if (root["endpoints"] != null) put("endpoints", JsonArray(endpoints))
            newDns?.let { put("dns", it) }
        })
        return SingBoxJson.encode(out)
    }

    fun localPortOf(json: String): Int? {
        val inbounds = (SingBoxJson.parse(json) as? JsonObject)?.let(::inboundsOf).orEmpty()
        return inbounds.firstOrNull {
            it.string("tag") == LOCAL_TAG || it.string("tag") == LEGACY_LOCAL_TAG
        }?.int("listen_port") ?: openLocalPort(inbounds)
    }

    private fun inboundsOf(root: JsonObject): List<JsonObject> =
        (root["inbounds"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

    private fun openLocalPort(root: JsonObject): Int? = openLocalPort(inboundsOf(root))

    private fun openLocalPort(inbounds: List<JsonObject>): Int? = inbounds.firstNotNullOfOrNull { inbound ->
        val type = inbound.string("type")
        val listen = inbound.string("listen")
        val open = (inbound["users"] as? JsonArray).isNullOrEmpty()
        if ((type == "mixed" || type == "socks") && open && listen != null && ImportedListeners.isLoopback(listen)) {
            inbound.int("listen_port")
        } else null
    }

    private fun lanInbounds(lan: XrayJsonBuilder.LanShare?, taken: List<JsonObject>): List<JsonObject> {
        if (lan == null || !lan.isUsable) return emptyList()
        val ports = taken.mapNotNull { it.int("listen_port") }
        val wanted = listOfNotNull("socks" to lan.port, ("http" to lan.port + 1).takeIf { lan.http })
        // One inbound per Wi-Fi/hotspot address: bound to that
        // interface only, never to every interface.
        return lan.listenAddresses.distinct().flatMapIndexed { index, address ->
            val suffix = if (index == 0) "" else "-${index + 1}"
            wanted.filter { (_, port) -> port !in ports }.map { (type, port) ->
                buildJsonObject {
                    put("type", type)
                    put("tag", "vexa-lan-$type$suffix")
                    put("listen", address)
                    put("listen_port", port)
                    if (lan.auth) putJsonArray("users") {
                        add(buildJsonObject {
                            put("username", lan.username)
                            put("password", lan.password)
                        })
                    }
                }
            }
        }
    }

    data class DeviceOptions(

        val stack: String = "",
        val strictRoute: Boolean = false,

        val mtu: Int = 0,

        val storeCache: Boolean = false,

        val ntpServer: String = "",
    )

    private fun tunInbound(ipv6: Boolean, device: DeviceOptions) = buildJsonObject {
        put("type", "tun")
        put("tag", TUN_TAG)
        putJsonArray("address") {
            add(JsonPrimitive("172.19.0.1/30"))
            // Capture-always: the IPv6 address (and with
            // auto_route the ::/0 route) is installed even when
            // the IPv6 setting is off; the guard rule rejects
            // IPv6 then instead of letting it bypass the TUN.
            add(JsonPrimitive(Ipv6Capture.SINGBOX_SYNTHETIC_ADDRESS))
        }
        put("auto_route", true)

        if (device.stack.isNotBlank()) put("stack", device.stack)
        if (device.mtu > 0) put("mtu", device.mtu)
        if (device.strictRoute) put("strict_route", true)
    }

    private fun withDeviceOptions(tun: JsonObject, device: DeviceOptions): JsonObject {
        val changes = buildMap<String, JsonElement> {
            if (device.stack.isNotBlank()) put("stack", JsonPrimitive(device.stack))
            if (device.strictRoute) put("strict_route", JsonPrimitive(true))
        }
        return if (changes.isEmpty()) tun else JsonObject(tun + changes)
    }

    private fun experimentalWithCache(root: JsonObject, device: DeviceOptions): JsonElement? {
        if (!device.storeCache) return null
        val experimental = root["experimental"] as? JsonObject
        if ((experimental?.get("cache_file") as? JsonObject) != null) return null
        return JsonObject(
            buildMap<String, JsonElement> {
                experimental?.let { putAll(it) }
                put("cache_file", buildJsonObject { put("enabled", true) })
            },
        )
    }

    private fun ntp(root: JsonObject, device: DeviceOptions): JsonElement? {
        if (device.ntpServer.isBlank() || root["ntp"] != null) return null
        return buildJsonObject {
            put("enabled", true)
            put("server", device.ntpServer)
            put("interval", "30m")
        }
    }

    /**
     * Guard rules every sing-box config runs with, ahead of user
     * rules (after sniff/hijack-dns): port 853 (Private DNS / DoT)
     * is always rejected so app-level DoT cannot bypass the
     * tunnel's DNS, and IPv6 destinations are rejected while the
     * IPv6 setting is off (the TUN still captures them).
     */
    internal fun guardRules(ipv6Enabled: Boolean): List<JsonObject> = buildList {
        add(buildJsonObject {
            put("port", 853)
            putJsonArray("network") { add("tcp"); add("udp") }
            put("action", "reject")
        })
        if (!ipv6Enabled) add(buildJsonObject {
            put("ip_version", 6)
            put("action", "reject")
        })
    }

    /** [route] with the guard rules inserted after sniff/hijack-dns. */
    private fun withGuardRules(route: JsonObject?, ipv6Enabled: Boolean): JsonObject {
        val rules = (route?.get("rules") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val prefix = rules.takeWhile {
            it.string("action") == "sniff" || it.string("action") == "hijack-dns"
        }
        val rest = rules.drop(prefix.size)
        val fresh = guardRules(ipv6Enabled).filter { guard -> rules.none { it == guard } }
        return JsonObject(buildMap<String, JsonElement> {
            route?.let { putAll(it) }
            put("rules", JsonArray(prefix + fresh + rest))
        })
    }

    fun guardForDevice(
        json: String,
        logLevel: String? = null,
        ipv6Enabled: Boolean = true,
    ): String {
        val parsed = SingBoxJson.parse(json) as? JsonObject ?: return json
        val root = SingBoxLegacy.migrate(parsed)
        val route = root["route"] as? JsonObject
        val rules = (route?.get("rules") as? JsonArray).orEmpty()
        val guard = buildJsonObject {
            putJsonArray("package_name") { add(BLOCKED_APP) }
            put("action", "reject")
        }
        val guarded = rules.firstOrNull() == guard
        // Capture-always for a config that brings its own TUN: a
        // tun inbound with no IPv6 address gets the synthetic ULA
        // so auto_route captures IPv6 instead of bypassing it.
        val inbounds = inboundsOf(root)
        val fixedInbounds = inbounds.map { inbound ->
            if (inbound.string("type") != "tun") return@map inbound
            val addresses = (inbound["address"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            if (addresses.any { it.contains(':') }) inbound
            else JsonObject(inbound + ("address" to JsonArray(
                addresses.map { JsonPrimitive(it) } +
                    JsonPrimitive(Ipv6Capture.SINGBOX_SYNTHETIC_ADDRESS),
            )))
        }
        val inboundsChanged = fixedInbounds != inbounds
        val guardedRoute = withGuardRules(
            JsonObject(buildMap<String, JsonElement> {
                route?.let { putAll(it) }
                put("rules", JsonArray(
                    if (guarded) rules else listOf<JsonElement>(guard) + rules,
                ))
            }),
            ipv6Enabled,
        )
        val routeChanged = guardedRoute != route
        val experimental = root["experimental"] as? JsonObject
        val lockedClash = (experimental?.get("clash_api") as? JsonObject)
            ?.takeIf { !it.string("external_controller").isNullOrBlank() && it.string("secret").isNullOrBlank() }
            ?.let { JsonObject(it + ("secret" to JsonPrimitive(secureRandomToken(32)))) }
        val lockedServices = lockedServices(root)
        val log = logSection(root, logLevel)
        if (!routeChanged && !inboundsChanged && lockedClash == null &&
            lockedServices == null && log == null && root == parsed
        ) return json
        val changes = buildMap<String, JsonElement> {
            if (routeChanged) put("route", guardedRoute)
            if (inboundsChanged) put("inbounds", JsonArray(fixedInbounds))
            if (lockedClash != null) put("experimental", JsonObject(experimental + ("clash_api" to lockedClash)))
            if (lockedServices != null) put("services", lockedServices)
            if (log != null) put("log", log)
        }
        return SingBoxJson.encode(JsonObject(root + changes))
    }

    /**
     * The `log` section to add so a native sing-box config follows
     * the user's core log-level setting instead of sing-box's own
     * default (info), or null when nothing should change: no setting
     * given, or the config already chooses a level / disables logging
     * itself. An explicit choice in the user's config always wins;
     * other keys of an existing `log` object (e.g. timestamp) are
     * preserved. [userLevel] is the Xray-spelled setting value
     * (debug/info/warning/error/none); sing-box spells warning as
     * "warn" and none as `disabled: true`.
     */
    internal fun logSection(root: JsonObject, userLevel: String?): JsonObject? {
        val mapped = when (userLevel?.trim()?.lowercase()) {
            "debug" -> "debug"
            "info" -> "info"
            "warning", "warn" -> "warn"
            "error" -> "error"
            "none" -> null
            else -> return null
        }
        val existing = root["log"]
        if (existing != null && existing !is JsonObject) return null
        if (existing is JsonObject && (existing.containsKey("level") || existing.containsKey("disabled"))) {
            return null
        }
        return JsonObject(buildMap<String, JsonElement> {
            if (existing is JsonObject) putAll(existing)
            if (mapped != null) put("level", JsonPrimitive(mapped)) else put("disabled", JsonPrimitive(true))
        })
    }

    private fun lockedServices(root: JsonObject): JsonArray? {
        val services = root["services"] as? JsonArray ?: return null
        val locked = services.map { element ->
            val service = element as? JsonObject
            if (service == null || service.string("type") != "api" || !service.string("secret").isNullOrBlank()) element
            else JsonObject(service + ("secret" to JsonPrimitive(secureRandomToken(32))))
        }
        return if (locked == services.toList()) null else JsonArray(locked)
    }

    private fun localInbound(port: Int) = buildJsonObject {
        put("type", "mixed")
        put("tag", LOCAL_TAG)
        put("listen", "127.0.0.1")
        put("listen_port", port)
    }

    private fun routeForAddedTun(route: JsonObject?): JsonObject {
        val rules = (route?.get("rules") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val sniffs = rules.any { it.string("action") == "sniff" }
        val hijacks = rules.any { it.string("action") == "hijack-dns" }
        val newRules = buildJsonArray {
            if (!sniffs) add(buildJsonObject {
                put("inbound", TUN_TAG)
                put("action", "sniff")
            })
            if (!hijacks) add(buildJsonObject {
                put("protocol", "dns")
                put("action", "hijack-dns")
            })
            rules.forEach { add(it) }
        }
        return JsonObject(buildMap<String, JsonElement> {
            route?.let { putAll(it) }
            put("rules", newRules)
        })
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
}
