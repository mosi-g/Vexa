package dev.vexa.vpn.domain.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Import-time leak check for raw Xray / sing-box configs.
 *
 * A raw config runs with its own routing and DNS verbatim (only
 * inbounds/listeners are normalized), so a config whose default
 * outbound is direct, whose rules bypass broadly, or whose DNS
 * resolves outside the tunnel leaks even though the VPN shows
 * connected. This detector is deliberately conservative: it
 * warns only on clear risks, never blocks, and stays silent on
 * the usual split-routing shapes (geoip/geosite/private-IP direct
 * rules, DoH/DoT servers, a direct outbound that is not the
 * default). Malformed input yields no risks — the import itself
 * reports the parse error.
 */
object RawConfigLeak {

    enum class Risk {
        /** Default/first outbound (or route.final) is direct. */
        DefaultDirect,

        /** A routing rule sends (nearly) everything direct. */
        DirectRoutingRule,

        /** DNS server is plaintext (plain IP/host, udp/tcp). */
        PlaintextDns,

        /** DNS resolves via the system/local resolver or direct. */
        DirectDns,

        /** Domain rules exist but sniffing is off, so they may miss. */
        SniffingOff,

        /**
         * A SOCKS/HTTP/mixed inbound other apps or devices can use
         * without a password of the user's own: unauthenticated, or
         * bound beyond loopback (the app closes the bind to
         * loopback at runtime, but an unauthenticated loopback
         * proxy is still open to every other app on the device).
         */
        OpenInbound,
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * Risks in text about to go through the general import path
     * (paste / file / QR / archive / deep link), mirroring what
     * that path would store verbatim: a full sing-box config, or
     * Xray custom JSON (single object or list), possibly
     * base64-wrapped. Sing-box fragments/outbound lists are
     * extracted into generated routing there, so they are not
     * checked here.
     */
    fun analyzeImportText(text: String): List<Risk> {
        val bodies = buildList {
            runCatching { ConfigParser.decodeBase64Utf8(text.trim()) }
                .getOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            add(text.trim())
        }.distinct()
        for (body in bodies) {
            if (SingBoxJson.shapeOf(body) == SingBoxJson.Shape.FullConfig) {
                return analyzeSingBox(body)
            }
            if (CustomConfig.looksLikeCustomJson(body)) {
                return analyzeXray(body)
            }
            if (ClashYaml.looksLike(body)) {
                return if (clashOpenInbound(body)) listOf(Risk.OpenInbound) else emptyList()
            }
        }
        return emptyList()
    }

    /** Risks in a raw Xray config (object, or list of objects). */
    fun analyzeXray(text: String): List<Risk> {
        val root = parse(text) ?: return emptyList()
        val objects = when (root) {
            is JsonObject -> listOf(root)
            is JsonArray -> root.mapNotNull { it as? JsonObject }
            else -> emptyList()
        }
        return objects.flatMap { xrayRisks(it) }.distinct()
    }

    /** Risks in a raw sing-box config object. */
    fun analyzeSingBox(text: String): List<Risk> {
        val root = parse(text) as? JsonObject ?: return emptyList()
        return singBoxRisks(root)
    }

    private fun parse(text: String): JsonElement? =
        runCatching { json.parseToJsonElement(Jsonc.strip(text)) }.getOrNull()

    // ── Xray ────────────────────────────────────────────────────────

    private fun xrayRisks(root: JsonObject): List<Risk> {
        val risks = mutableSetOf<Risk>()
        if (root.objects("inbounds").any(::xrayOpenInbound)) risks += Risk.OpenInbound
        val outbounds = root.objects("outbounds")
        if (outbounds.isEmpty()) return risks.toList()
        fun protocol(ob: JsonObject) = ob.str("protocol")?.lowercase()
        val directTags = outbounds
            .filter { protocol(it) in setOf("freedom", "direct") }
            .mapNotNull { it.str("tag") }
            .toSet()

        // Xray's default outbound is the first one.
        if (protocol(outbounds.first()) in setOf("freedom", "direct")) {
            risks += Risk.DefaultDirect
        }

        val rules = (root["routing"] as? JsonObject).objects("rules")
        var hasDomainRule = false
        for (rule in rules) {
            val domains = rule.strings("domain")
            if (domains.isNotEmpty()) hasDomainRule = true
            val tag = rule.str("outboundTag") ?: continue
            if (tag !in directTags) continue
            if (isBroadXrayRule(rule, domains)) risks += Risk.DirectRoutingRule
        }

        // DNS servers are tried in order, so every entry counts.
        val dns = root["dns"] as? JsonObject
        for (server in (dns?.get("servers") as? JsonArray).orEmpty()) {
            val address = when (server) {
                is JsonPrimitive -> server.contentOrNull
                is JsonObject -> server.str("address")
                else -> null
            }?.trim()?.lowercase() ?: continue
            classifyDnsAddress(address)?.let { risks += it }
        }

        if (hasDomainRule && !xraySniffingOn(root)) risks += Risk.SniffingOff
        return risks.toList()
    }

    private fun isBroadXrayRule(rule: JsonObject, domains: List<String>): Boolean {
        val ips = rule.strings("ip")
        if (ips.any { it == "0.0.0.0/0" || it == "::/0" }) return true
        if (domains.any { it.isBlank() || it == "regexp:.*" || it == "domain:" }) return true
        val narrowing = listOf(
            "domain", "ip", "port", "sourcePort", "inboundTag",
            "source", "user", "process", "network", "protocol",
            "attrs", "localIP", "localPort",
        )
        return narrowing.none { key ->
            when (val v = rule[key]) {
                null -> false
                is JsonArray -> v.isNotEmpty()
                is JsonPrimitive -> v.contentOrNull?.isNotBlank() == true
                else -> true
            }
        }
    }

    private fun xraySniffingOn(root: JsonObject): Boolean =
        root.objects("inbounds").any { inbound ->
            (inbound["sniffing"] as? JsonObject)
                ?.get("enabled")?.let { (it as? JsonPrimitive)?.booleanOrNull } == true
        }

    // ── sing-box ────────────────────────────────────────────────────

    private fun singBoxRisks(root: JsonObject): List<Risk> {
        val risks = mutableSetOf<Risk>()
        if (root.objects("inbounds").any(::singBoxOpenInbound)) risks += Risk.OpenInbound
        val outbounds = root.objects("outbounds")
        fun type(ob: JsonObject) = ob.str("type")?.lowercase()
        val directTags = outbounds
            .filter { type(it) == "direct" }
            .mapNotNull { it.str("tag") }
            .toSet()

        val route = root["route"] as? JsonObject
        val finalTag = route?.str("final")
        when {
            finalTag != null -> if (finalTag in directTags) risks += Risk.DefaultDirect
            // No final: sing-box defaults to the first outbound.
            outbounds.firstOrNull()?.let { type(it) } == "direct" ->
                risks += Risk.DefaultDirect
        }

        var hasDomainRule = false
        fun scanRules(rules: List<JsonObject>) {
            for (rule in rules) {
                if (rule.str("type") == "logical") {
                    scanRules(rule.objects("rules"))
                    continue
                }
                if (listOf("domain", "domain_suffix", "domain_keyword", "domain_regex")
                        .any { rule.strings(it).isNotEmpty() }
                ) {
                    hasDomainRule = true
                }
                val tag = rule.str("outbound") ?: continue
                if (tag !in directTags) continue
                // DNS itself sent direct is a DNS leak, whatever
                // else the rule narrows.
                if (rule.str("protocol") == "dns" ||
                    rule.ints("port").contains(53)
                ) {
                    risks += Risk.DirectDns
                    continue
                }
                if (isBroadSingBoxRule(rule)) risks += Risk.DirectRoutingRule
            }
        }
        scanRules(route.objects("rules"))

        // Only servers actually used: dns.final, servers named by
        // dns rules, or (no final, no rules) the first server.
        val dns = root["dns"] as? JsonObject
        if (dns != null) {
            val servers = dns.objects("servers")
            val referenced = mutableSetOf<String>()
            dns.str("final")?.let { referenced += it }
            fun scanDnsRules(rules: List<JsonObject>) {
                for (rule in rules) {
                    if (rule.str("type") == "logical") scanDnsRules(rule.objects("rules"))
                    rule.str("server")?.let { referenced += it }
                }
            }
            scanDnsRules(dns.objects("rules"))
            val used = if (referenced.isEmpty()) {
                servers.take(1)
            } else {
                servers.filter { it.str("tag") in referenced }
            }
            for (server in used) {
                if (server.str("detour") in directTags) {
                    risks += Risk.DirectDns
                    continue
                }
                when (server.str("type")?.lowercase()) {
                    "local", "dhcp" -> risks += Risk.DirectDns
                    "udp", "tcp" -> risks += Risk.PlaintextDns
                    "https", "tls", "quic", "h3", "fakeip" -> Unit
                    // Legacy form: no type, an address instead.
                    null -> server.str("address")?.trim()?.lowercase()
                        ?.let { classifyDnsAddress(it) }?.let { risks += it }
                    else -> Unit
                }
            }
        }

        if (hasDomainRule && !singBoxSniffingOn(root, route)) {
            risks += Risk.SniffingOff
        }
        return risks.toList()
    }

    private fun isBroadSingBoxRule(rule: JsonObject): Boolean {
        val cidrs = rule.strings("ip_cidr")
        if (cidrs.any { it == "0.0.0.0/0" || it == "::/0" }) return true
        if (rule.strings("domain_regex").any { it == ".*" || it.isBlank() }) return true
        val narrowing = listOf(
            "domain", "domain_suffix", "domain_keyword", "domain_regex",
            "ip_cidr", "ip_is_private", "source_ip_cidr", "port",
            "source_port", "inbound", "package_name", "process_name",
            "process_path", "user", "user_id", "rule_set", "network",
            "protocol", "clash_mode", "wifi_ssid", "wifi_bssid",
        )
        return narrowing.none { key ->
            when (val v = rule[key]) {
                null -> false
                is JsonArray -> v.isNotEmpty()
                is JsonPrimitive ->
                    v.booleanOrNull ?: (v.contentOrNull?.isNotBlank() == true)
                else -> true
            }
        }
    }

    private fun singBoxSniffingOn(root: JsonObject, route: JsonObject?): Boolean {
        if (route.objects("rules").any { it.str("action") == "sniff" }) return true
        return root.objects("inbounds").any { inbound ->
            (inbound["sniff"] as? JsonPrimitive)?.booleanOrNull == true
        }
    }

    // ── open local proxy inbounds ──────────────────────────────────

    private val PROXY_INBOUNDS = setOf("socks", "http", "mixed")

    private fun isSocketPath(listen: String): Boolean =
        listen.startsWith("/") || listen.startsWith("@")

    /** Missing/blank listen binds every interface in both cores. */
    private fun beyondLoopback(listen: String?): Boolean = when {
        listen.isNullOrBlank() -> true
        isSocketPath(listen.trim()) -> false
        else -> !ImportedListeners.isLoopback(listen)
    }

    private fun xrayOpenInbound(inbound: JsonObject): Boolean {
        val protocol = inbound.str("protocol")?.lowercase() ?: return false
        if (protocol !in PROXY_INBOUNDS) return false
        val listen = inbound.str("listen")
        if (listen != null && isSocketPath(listen.trim())) return false
        val beyond = beyondLoopback(listen)
        // Loopback inbounds the app itself re-secures with generated
        // credentials at runtime (LocalProxyAuth): the bridged
        // socks-in, and any loopback HTTP inbound.
        if (!beyond && (protocol == "http" || inbound.str("tag") == "socks-in")) return false
        val settings = inbound["settings"] as? JsonObject
        val accounts = settings.objects("accounts")
        val hasPassword = accounts.any { !it.str("pass").isNullOrBlank() }
        val authenticated = hasPassword &&
            (protocol == "http" || settings?.str("auth")?.lowercase() == "password")
        return beyond || !authenticated
    }

    private fun singBoxOpenInbound(inbound: JsonObject): Boolean {
        val type = inbound.str("type")?.lowercase() ?: return false
        if (type !in PROXY_INBOUNDS) return false
        val listen = inbound.str("listen")
        if (listen != null && isSocketPath(listen.trim())) return false
        val beyond = beyondLoopback(listen)
        // The app's own local inbound gets generated credentials.
        if (!beyond && (inbound.str("tag") == SingBoxConfigs.LOCAL_TAG || inbound.str("tag") == SingBoxConfigs.LEGACY_LOCAL_TAG)) return false
        val authenticated = inbound.objects("users")
            .any { !it.str("password").isNullOrBlank() }
        return beyond || !authenticated
    }

    /** Clash: a proxy port shared on the LAN with no authentication. */
    private fun clashOpenInbound(text: String): Boolean {
        var proxyPort = false
        var allowLan = false
        var authenticated = false
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("mixed-port:") || line.startsWith("socks-port:") ||
                    line.startsWith("port:") ->
                    if (line.substringAfter(':').trim().toIntOrNull()?.let { it > 0 } == true) {
                        proxyPort = true
                    }
                line.startsWith("allow-lan:") ->
                    allowLan = line.substringAfter(':').trim().lowercase() in setOf("true", "yes")
                line.startsWith("authentication:") ->
                    authenticated = line.substringAfter(':').trim()
                        .let { it.isNotEmpty() && it != "[]" }
            }
        }
        if (!authenticated) {
            val lines = text.lineSequence().map { it.trim() }.toList()
            val at = lines.indexOfFirst { it.startsWith("authentication:") }
            if (at >= 0) {
                authenticated = lines.drop(at + 1)
                    .takeWhile { it.startsWith("- ") || it.isEmpty() }
                    .any { it.startsWith("- ") && it.length > 2 }
            }
        }
        return proxyPort && allowLan && !authenticated
    }

    // ── shared ──────────────────────────────────────────────────────

    /**
     * Classify a DNS server address (Xray `servers` entry or
     * legacy sing-box `address`). Encrypted schemes and fake DNS
     * are fine; the system resolver is a direct leak; anything
     * else (plain IP/host, tcp://) is plaintext.
     */
    private fun classifyDnsAddress(address: String): Risk? = when {
        address.isEmpty() || address == "fakedns" -> null
        address == "localhost" || address == "local" ||
            address.startsWith("dhcp") -> Risk.DirectDns
        address.startsWith("https://") || address.startsWith("tls://") ||
            address.startsWith("quic://") || address.startsWith("h3://") ||
            address.startsWith("https+local://") -> null
        else -> Risk.PlaintextDns
    }

    private fun JsonObject?.objects(key: String): List<JsonObject> =
        (this?.get(key) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.strings(key: String): List<String> = when (val v = this[key]) {
        is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonPrimitive -> listOfNotNull(v.contentOrNull)
        else -> emptyList()
    }

    private fun JsonObject.ints(key: String): List<Int> = when (val v = this[key]) {
        is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.toIntOrNull() }
        is JsonPrimitive -> listOfNotNull(v.contentOrNull?.toIntOrNull())
        else -> emptyList()
    }
}
