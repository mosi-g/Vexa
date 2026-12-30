package dev.vexa.vpn.domain.config

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Migration for imported sing-box configs, mirroring what Xray's
 * flattenOutbound does for raw Xray configs: the shipped core is
 * official sing-box 1.14, which removed the legacy DNS server
 * format (1.14), block/dns special outbounds, legacy inbound sniff
 * fields and the WireGuard outbound (1.13), and geoip/geosite route
 * fields (1.12). Forwarding those verbatim kills the core at start
 * with no app-side explanation, so they are rewritten here.
 *
 * Types official sing-box does not have at all (extended-fork
 * outbounds, shadowsocksr, naive without cronet, and the 1.15-only
 * ikev2-client/masque-client endpoints) fail closed with a clear
 * message instead of a core exit.
 */
object SingBoxLegacy {
    private val UNSUPPORTED = mapOf(
        "juicity" to "extended-fork outbound, not in official sing-box",
        "shadowquic" to "extended-fork outbound, not in official sing-box",
        "mieru" to "extended-fork outbound, not in official sing-box",
        "sudoku" to "extended-fork outbound, not in official sing-box",
        "trusttunnel" to "extended-fork outbound, not in official sing-box",
        "shadowsocksr" to "removed from sing-box in 1.6",
        "naive" to "needs the cronet build, which the shipped core does not include",
        "ikev2-client" to "needs sing-box 1.15, shipped core is 1.14",
        "masque-client" to "needs sing-box 1.15, shipped core is 1.14",
    )

    fun unsupportedType(root: JsonObject): String? {
        for (key in listOf("outbounds", "endpoints")) {
            val items = (root[key] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            for (item in items) {
                val type = item.str("type") ?: continue
                UNSUPPORTED[type]?.let { return "$type ($it)" }
            }
        }
        return null
    }

    fun requireSupported(root: JsonObject) {
        unsupportedType(root)?.let {
            throw IllegalArgumentException(
                "this server needs a sing-box feature the shipped core does not have: $it",
            )
        }
    }

    /** Returns [root] with legacy constructs rewritten for 1.14. */
    fun migrate(root: JsonObject): JsonObject {
        requireSupported(root)
        val out = LinkedHashMap<String, JsonElement>(root)

        (root["dns"] as? JsonObject)?.let { dns -> out["dns"] = migrateDns(dns) }
        (root["inbounds"] as? JsonArray)?.let { inbounds ->
            out["inbounds"] = JsonArray(inbounds.map { migrateInbound(it) })
        }

        val specialTags = mutableMapOf<String, String>() // tag -> block|dns
        val wgEndpoints = mutableListOf<JsonObject>()
        (root["outbounds"] as? JsonArray)?.let { outbounds ->
            val kept = mutableListOf<JsonElement>()
            for (element in outbounds) {
                val outbound = element as? JsonObject
                when (outbound?.str("type")) {
                    "block", "dns" -> outbound.str("tag")?.let { specialTags[it] = outbound.str("type")!! }
                    "wireguard" -> wgEndpoints += wireGuardEndpoint(outbound)
                    else -> kept += element
                }
            }
            out["outbounds"] = JsonArray(kept.map { migrateOutbound(it) })
        }
        if (wgEndpoints.isNotEmpty()) {
            val existing = (root["endpoints"] as? JsonArray)?.toList().orEmpty()
            out["endpoints"] = JsonArray(existing + wgEndpoints)
        }

        (root["route"] as? JsonObject)?.let { route -> out["route"] = migrateRoute(route, specialTags) }
        (root["services"] as? JsonArray)?.let { services ->
            // ccm/ocm services were removed in 1.14.10.
            out["services"] = JsonArray(services.filter {
                (it as? JsonObject)?.str("type") !in setOf("ccm", "ocm")
            })
        }
        return JsonObject(out)
    }

    private fun migrateDns(dns: JsonObject): JsonObject {
        val servers = (dns["servers"] as? JsonArray) ?: return dns
        val migrated = servers.map { element ->
            val server = element as? JsonObject ?: return@map element
            val address = server.str("address") ?: return@map element
            legacyDnsServer(server, address)
        }
        return JsonObject(LinkedHashMap(dns).apply { put("servers", JsonArray(migrated)) })
    }

    private fun legacyDnsServer(server: JsonObject, address: String): JsonObject {
        val rest = LinkedHashMap(server).apply {
            remove("address"); remove("address_resolver"); remove("address_strategy")
        }
        fun withType(type: String, host: String, port: Int? = null, path: String? = null) = buildJsonObject {
            put("type", type)
            rest.forEach { (k, v) -> put(k, v) }
            if (host.isNotEmpty()) put("server", host)
            port?.let { put("server_port", it) }
            path?.takeIf { it.isNotEmpty() && it != "/dns-query" }?.let { put("path", it) }
        }
        val trimmed = address.trim()
        return when {
            trimmed == "local" -> withType("local", "")
            trimmed.startsWith("rcode://") -> buildJsonObject {
                put("type", "predefined")
                rest.forEach { (k, v) -> put(k, v) }
                put("rcode", if (trimmed.removePrefix("rcode://") == "success") "NOERROR" else "NXDOMAIN")
            }
            "://" in trimmed -> {
                val scheme = trimmed.substringBefore("://").lowercase()
                val authority = trimmed.substringAfter("://").substringBefore('/')
                val path = "/" + trimmed.substringAfter("://").substringAfter('/', "")
                val host = authority.substringBeforeLast(':').trim('[', ']')
                val port = authority.substringAfterLast(':', "").toIntOrNull()
                when (scheme) {
                    "https" -> withType("https", host, port, path)
                    "h3" -> withType("h3", host, port, path)
                    "tls" -> withType("tls", host, port)
                    "quic" -> withType("quic", host, port)
                    "tcp" -> withType("tcp", host, port)
                    else -> withType("udp", host, port)
                }
            }
            else -> {
                val host = trimmed.substringBeforeLast(':').trim('[', ']')
                val port = trimmed.substringAfterLast(':', "").toIntOrNull()
                withType("udp", host, port)
            }
        }
    }

    private fun migrateInbound(element: JsonElement): JsonElement {
        val inbound = element as? JsonObject ?: return element
        val out = LinkedHashMap(inbound)
        // Removed in 1.13: sniffing is a route rule action now.
        out.remove("sniff"); out.remove("sniff_override_destination"); out.remove("domain_strategy")
        if (inbound.str("type") == "tun") {
            out.remove("gso")
            val addresses = mutableListOf<JsonElement>()
            for (key in listOf("inet4_address", "inet6_address")) {
                (out.remove(key) as? JsonArray)?.let { addresses.addAll(it) }
            }
            if (addresses.isNotEmpty() && out["address"] == null) out["address"] = JsonArray(addresses)
            val routes = mutableListOf<JsonElement>()
            for (key in listOf("inet4_route_address", "inet6_route_address")) {
                (out.remove(key) as? JsonArray)?.let { routes.addAll(it) }
            }
            if (routes.isNotEmpty() && out["route_address"] == null) out["route_address"] = JsonArray(routes)
            out.remove("inet4_route_exclude_address"); out.remove("inet6_route_exclude_address")
        }
        return JsonObject(out)
    }

    private fun migrateOutbound(element: JsonElement): JsonElement {
        val outbound = element as? JsonObject ?: return element
        val out = LinkedHashMap(outbound)
        if (outbound.str("type") == "direct") {
            out.remove("override_address"); out.remove("override_port")
        }
        if (outbound.str("type") == "hysteria") {
            out.remove("recv_window_conn")?.let { out.putIfAbsent("stream_receive_window", it) }
            out.remove("recv_window")?.let { out.putIfAbsent("connection_receive_window", it) }
            out.remove("disable_mtu_discovery")?.let { out.putIfAbsent("disable_path_mtu_discovery", it) }
        }
        (out["tls"] as? JsonObject)?.let { tls ->
            (tls["ech"] as? JsonObject)?.let { ech ->
                val cleaned = LinkedHashMap(ech).apply {
                    remove("pq_signature_schemes_enabled"); remove("dynamic_record_sizing_disabled")
                }
                if (cleaned.size != ech.size) {
                    out["tls"] = JsonObject(LinkedHashMap(tls).apply { put("ech", JsonObject(cleaned)) })
                }
            }
        }
        return JsonObject(out)
    }

    private fun wireGuardEndpoint(outbound: JsonObject): JsonObject = buildJsonObject {
        put("type", "wireguard")
        outbound.str("tag")?.let { put("tag", it) }
        (outbound["mtu"] as? JsonPrimitive)?.let { put("mtu", it) }
        putJsonArray("address") {
            ((outbound["local_address"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?: listOf("172.16.0.2/32")).forEach { add(JsonPrimitive(it)) }
        }
        outbound.str("private_key")?.let { put("private_key", it) }
        putJsonArray("peers") {
            add(buildJsonObject {
                outbound.str("server")?.let { put("address", it) }
                (outbound["server_port"] as? JsonPrimitive)?.let { put("port", it) }
                outbound.str("peer_public_key")?.let { put("public_key", it) }
                outbound.str("pre_shared_key")?.takeIf { it.isNotEmpty() }?.let { put("pre_shared_key", it) }
                putJsonArray("allowed_ips") { add(JsonPrimitive("0.0.0.0/0")); add(JsonPrimitive("::/0")) }
                (outbound["reserved"] as? JsonArray)?.let { put("reserved", it) }
            })
        }
        outbound.str("detour")?.let { put("detour", it) }
    }

    private fun migrateRoute(route: JsonObject, specialTags: Map<String, String>): JsonObject {
        val rules = (route["rules"] as? JsonArray) ?: return route
        val migrated = rules.mapNotNull { element ->
            val rule = element as? JsonObject ?: return@mapNotNull element
            // geoip/geosite route fields were removed in 1.12; keeping
            // the rule without them would match everything, so the
            // whole rule goes.
            if (rule.containsKey("geoip") || rule.containsKey("geosite")) return@mapNotNull null
            val target = rule.str("outbound")
            val special = target?.let { specialTags[it] } ?: return@mapNotNull element
            val out = LinkedHashMap(rule).apply { remove("outbound") }
            out["action"] = JsonPrimitive(if (special == "dns") "hijack-dns" else "reject")
            JsonObject(out)
        }
        val out = LinkedHashMap(route).apply { put("rules", JsonArray(migrated)) }
        route.str("final")?.let { if (it in specialTags) out.remove("final") }
        return JsonObject(out)
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
