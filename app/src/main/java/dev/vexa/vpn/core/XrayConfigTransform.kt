package dev.vexa.vpn.core

import kotlinx.serialization.json.Json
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
import kotlinx.serialization.json.putJsonObject

/**
 * Rewrites an app Xray config so the official XTLS/Xray-core binary
 * can run it as a child process. The old in-process core was a fork
 * with two extra outbound protocols; both are translated here:
 *
 *  - `autoselect` group -> routing balancer (leastPing) +
 *    observatory over the same member tags. Rules that pointed at
 *    the group now point at the balancer; when the group was the
 *    default (first) outbound a catch-all balancer rule is appended
 *    so unmatched traffic still goes through the group, never to a
 *    single member or direct.
 *  - `singbox` outbound -> a sing-box sidecar process (official
 *    binary) serving SOCKS on a loopback port; the outbound becomes
 *    a plain socks outbound to that port. A dialerProxy/proxySettings
 *    chain is preserved by giving the sidecar a detour through a
 *    dedicated Xray socks inbound whose routing rule sends it to the
 *    original dialer outbound (or balancer), so chained traffic
 *    still rides the carrier instead of leaking direct.
 *
 * Also injects the StatsService API inbound (traffic counters via
 * `xray api statsquery`) and points the access log at a file the
 * connection feed can tail, when the caller asks for them.
 *
 * Pure JSON in/out; port allocation is injected so this is unit
 * testable. Throws IllegalArgumentException with a readable reason
 * for configs that cannot be translated (fail closed).
 */
object XrayConfigTransform {

    data class Sidecar(
        /** Outbound tag this sidecar replaces. */
        val tag: String,
        /** sing-box config JSON for the sidecar process. */
        val configJson: String,
        /** Loopback SOCKS port the sidecar listens on. */
        val socksPort: Int,
    )

    data class Result(
        val configJson: String,
        val sidecars: List<Sidecar>,
        /** Local SOCKS inbound port of the Xray process, if any. */
        val socksPort: Int?,
        /** StatsService API port, when injected. */
        val apiPort: Int?,
        /** Token securing the inbounds this transform created
         *  (probe, sidecar detour) and any loopback inbound the
         *  config carried without accounts. */
        val internalAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun transform(
        configJson: String,
        allocatePort: () -> Int,
        accessLogPath: String? = null,
        withStatsApi: Boolean = true,
        ensureSocksInbound: Boolean = false,
        logLevelOverride: String? = null,
        // Fresh per process by default: internal inbounds created
        // here (probe, sidecar, detour) always demand a token.
        internalAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials =
            dev.vexa.vpn.domain.config.InternalSocketAuth.fresh(),
        // The one deliberate open inbound: the user-facing
        // proxy-only front (+1 HTTP twin) with its password
        // turned off by the user. Everything else loopback is
        // secured or the transform throws.
        openInboundPort: Int? = null,
    ): Result {
        val root = runCatching { json.parseToJsonElement(configJson) as? JsonObject }
            .getOrNull() ?: throw IllegalArgumentException("xray config is not a JSON object")
        val outbounds = (root["outbounds"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }.orEmpty()
        check(outbounds.isNotEmpty()) { "xray config has no outbounds" }

        fun tagOf(o: JsonObject) = (o["tag"] as? JsonPrimitive)?.contentOrNull
        fun protocolOf(o: JsonObject) =
            (o["protocol"] as? JsonPrimitive)?.contentOrNull?.lowercase()

        // --- autoselect groups -> balancers -------------------------
        val groups = outbounds.filter { protocolOf(it) == "autoselect" }
        val balancerTagOf = groups.associate { group ->
            val tag = tagOf(group) ?: throw IllegalArgumentException("autoselect group has no tag")
            tag to "bal:$tag"
        }
        val firstWasGroup = protocolOf(outbounds.first()) == "autoselect"
        val firstGroupTag = if (firstWasGroup) tagOf(outbounds.first()) else null

        val balancers = mutableListOf<JsonObject>()
        val observatorySubjects = mutableListOf<String>()
        var probeUrl: String? = null
        var probeInterval: String? = null
        for (group in groups) {
            val tag = tagOf(group)!!
            val settings = group["settings"] as? JsonObject
            val members = (settings?.get("outbounds") as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.filter { it.isNotBlank() }
                .orEmpty()
            check(members.isNotEmpty()) { "autoselect group $tag has no members" }
            val initial = (settings?.get("initial") as? JsonPrimitive)?.contentOrNull
                ?.takeIf { it in members }
            balancers += buildJsonObject {
                put("tag", balancerTagOf.getValue(tag))
                putJsonArray("selector") { members.forEach { add(it) } }
                putJsonObject("strategy") { put("type", "leastPing") }
                put("fallbackTag", initial ?: members.first())
            }
            observatorySubjects += members
            if (probeUrl == null) {
                probeUrl = (settings?.get("probeURL") as? JsonPrimitive)?.contentOrNull
                probeInterval = (settings?.get("activeInterval") as? JsonPrimitive)?.contentOrNull
            }
        }

        // --- singbox outbounds -> sidecars ---------------------------
        val sidecars = mutableListOf<Sidecar>()
        val dialInbounds = mutableListOf<JsonObject>()
        val dialRules = mutableListOf<JsonObject>()
        val newOutbounds = mutableListOf<JsonObject>()

        for (outbound in outbounds) {
            when (protocolOf(outbound)) {
                "autoselect" -> Unit // replaced by its balancer
                "singbox" -> {
                    val tag = tagOf(outbound)
                        ?: throw IllegalArgumentException("singbox outbound has no tag")
                    val settings = outbound["settings"] as? JsonObject
                        ?: throw IllegalArgumentException("singbox outbound $tag has no settings")
                    val fragment = settings["config"] as? JsonObject
                        ?: throw IllegalArgumentException("singbox outbound $tag has no config")
                    val use = (settings["use"] as? JsonPrimitive)?.contentOrNull
                    val dialer = dialerOf(outbound)
                    var detourPort: Int? = null
                    if (dialer != null) {
                        detourPort = allocatePort()
                        val inboundTag = "sb-dial-$tag"
                        dialInbounds += buildJsonObject {
                            put("tag", inboundTag)
                            put("listen", "127.0.0.1")
                            put("port", detourPort)
                            put("protocol", "socks")
                            putJsonObject("settings") {
                                put("auth", "password")
                                putJsonArray("accounts") {
                                    add(buildJsonObject {
                                        put("user", internalAuth.user)
                                        put("pass", internalAuth.pass)
                                    })
                                }
                                put("udp", true)
                            }
                        }
                        dialRules += buildJsonObject {
                            put("type", "field")
                            putJsonArray("inboundTag") { add(inboundTag) }
                            val balancer = balancerTagOf[dialer]
                            if (balancer != null) put("balancerTag", balancer)
                            else put("outboundTag", dialer)
                        }
                    }
                    val socksPort = allocatePort()
                    sidecars += Sidecar(
                        tag = tag,
                        configJson = sidecarConfig(
                            fragment, use, socksPort, detourPort,
                            logLevel = effectiveLogLevel(root, logLevelOverride),
                            internalAuth = internalAuth,
                        ),
                        socksPort = socksPort,
                    )
                    newOutbounds += buildJsonObject {
                        put("tag", tag)
                        put("protocol", "socks")
                        // Flat settings: Xray 26.12.22 removed the
                        // nested servers/vnext outbound format.
                        putJsonObject("settings") {
                            put("address", "127.0.0.1")
                            put("port", socksPort)
                            put("user", internalAuth.user)
                            put("pass", internalAuth.pass)
                        }
                        // Keep sockopt (mark, tcpFastOpen, …) minus the
                        // dialer, which the sidecar detour now handles.
                        val stream = outbound["streamSettings"] as? JsonObject
                        val sockopt = stream?.get("sockopt") as? JsonObject
                        if (sockopt != null) {
                            val kept = sockopt.filterKeys { it != "dialerProxy" }
                            if (kept.isNotEmpty()) {
                                putJsonObject("streamSettings") {
                                    put("sockopt", JsonObject(kept))
                                }
                            }
                        }
                    }
                }
                else -> {
                    val dialer = dialerOf(outbound)
                    if (dialer != null && dialer in balancerTagOf) {
                        throw IllegalArgumentException(
                            "outbound ${tagOf(outbound)} dials through autoselect group " +
                                "$dialer, which the official Xray binary cannot express; " +
                                "refusing to dial direct instead",
                        )
                    }
                    newOutbounds += flattenOutbound(outbound)
                }
            }
        }
        check(newOutbounds.isNotEmpty()) { "xray config has no usable outbound" }

        // --- inbounds / socks port / stats API -----------------------
        // Last gate before the core starts: every loopback inbound
        // the config carries is authenticated (its own accounts,
        // the front pair the service applied, or the internal
        // token here), the deliberate open proxy-only front aside.
        // A loopback inbound that cannot be authenticated throws
        // instead of starting open.
        val rawInbounds = (root["inbounds"] as? JsonArray).orEmpty()
        val inbounds = rawInbounds.map { element ->
            val inbound = element as? JsonObject
                ?: throw IllegalArgumentException("xray config has a non-object inbound")
            secureInbound(inbound, internalAuth, openInboundPort)
        }.toMutableList()
        var socksPort = inbounds.firstOrNull {
            (it["protocol"] as? JsonPrimitive)?.contentOrNull?.lowercase() == "socks"
        }?.let { (it["port"] as? JsonPrimitive)?.intOrNull }
        if (socksPort == null && ensureSocksInbound) {
            socksPort = allocatePort()
            inbounds += buildJsonObject {
                put("tag", "vexa-probe-in")
                put("listen", "127.0.0.1")
                put("port", socksPort)
                put("protocol", "socks")
                putJsonObject("settings") {
                    put("auth", "password")
                    putJsonArray("accounts") {
                        add(buildJsonObject {
                            put("user", internalAuth.user)
                            put("pass", internalAuth.pass)
                        })
                    }
                    put("udp", true)
                }
            }
        }
        inbounds += dialInbounds

        var apiPort: Int? = null
        val apiRules = mutableListOf<JsonObject>()
        val hasApi = root["api"] != null ||
            inbounds.any { tagOf(it) == "api-in" } ||
            newOutbounds.any { tagOf(it) == "api" }
        if (withStatsApi && !hasApi) {
            apiPort = allocatePort()
            inbounds += buildJsonObject {
                put("tag", "api-in")
                put("listen", "127.0.0.1")
                put("port", apiPort)
                put("protocol", "dokodemo-door")
                putJsonObject("settings") { put("address", "127.0.0.1") }
            }
            apiRules += buildJsonObject {
                put("type", "field")
                putJsonArray("inboundTag") { add("api-in") }
                put("outboundTag", "api")
            }
        }

        // --- routing ---------------------------------------------------
        val routing = root["routing"] as? JsonObject
        val oldRules = (routing?.get("rules") as? JsonArray)
            ?.mapNotNull { it as? JsonObject }.orEmpty()
        val rules = mutableListOf<JsonObject>()
        rules += apiRules
        rules += dialRules
        for (rule in oldRules) {
            val outboundTag = (rule["outboundTag"] as? JsonPrimitive)?.contentOrNull
            val balancer = outboundTag?.let { balancerTagOf[it] }
            if (balancer == null) {
                rules += rule
            } else {
                rules += JsonObject(rule.filterKeys { it != "outboundTag" } +
                    ("balancerTag" to JsonPrimitive(balancer)))
            }
        }
        if (firstWasGroup && firstGroupTag != null) {
            // The group was the default outbound; without a catch-all
            // the first member would silently become the default.
            rules += buildJsonObject {
                put("type", "field")
                put("network", "tcp,udp")
                put("balancerTag", balancerTagOf.getValue(firstGroupTag))
            }
        }

        val newRouting = buildJsonObject {
            routing?.forEach { (k, v) -> if (k != "rules" && k != "balancers") put(k, v) }
            put("rules", JsonArray(rules))
            val existingBalancers = (routing?.get("balancers") as? JsonArray).orEmpty()
            if (balancers.isNotEmpty() || existingBalancers.isNotEmpty()) {
                put("balancers", JsonArray(existingBalancers + balancers))
            }
        }

        // --- assemble ---------------------------------------------------
        val out = buildJsonObject {
            for ((key, value) in root) {
                when (key) {
                    "outbounds", "inbounds", "routing", "observatory",
                    "api", "stats", "policy", "log" -> Unit
                    else -> put(key, value)
                }
            }
            val log = root["log"] as? JsonObject
            put("log", buildJsonObject {
                log?.forEach { (k, v) ->
                    if (k != "access" && !(logLevelOverride != null && k == "logLevel")) put(k, v)
                }
                // Probe processes run by the dozen during a ping
                // sweep; the caller caps their level so they cannot
                // flood the log even when the user enabled debug
                // for the main connection.
                if (logLevelOverride != null) put("logLevel", logLevelOverride)
                put("access", accessLogPath ?: (log?.get("access") as? JsonPrimitive)
                    ?.contentOrNull ?: "none")
            })
            if (inbounds.isNotEmpty()) put("inbounds", JsonArray(inbounds))
            put("outbounds", JsonArray(newOutbounds))
            put("routing", newRouting)
            if (observatorySubjects.isNotEmpty() && root["observatory"] == null) {
                putJsonObject("observatory") {
                    putJsonArray("subjectSelector") {
                        observatorySubjects.distinct().forEach { add(it) }
                    }
                    put("probeURL", probeUrl?.takeIf { it.isNotBlank() }
                        ?: "https://www.gstatic.com/generate_204")
                    put("probeInterval", probeInterval?.takeIf { it.isNotBlank() } ?: "30s")
                    put("enableConcurrency", true)
                }
            } else if (root["observatory"] != null) {
                put("observatory", root.getValue("observatory"))
            }
            if (apiPort != null) {
                putJsonObject("api") {
                    put("tag", "api")
                    putJsonArray("services") { add("StatsService") }
                }
                put("stats", root["stats"] ?: buildJsonObject { })
                put("policy", policyWithOutboundStats(root["policy"] as? JsonObject))
            } else {
                root["api"]?.let { put("api", it) }
                root["stats"]?.let { put("stats", it) }
                root["policy"]?.let { put("policy", it) }
            }
        }
        return Result(out.toString(), sidecars, socksPort, apiPort, internalAuth)
    }

    /**
     * One existing inbound, authenticated or refused. Mirrors
     * LocalProxyAuth.secureXray for configs that reach the core
     * without the service securing them first (probe configs,
     * imported shapes): loopback/listen-less socks/mixed/http
     * without accounts gain the internal token and a loopback
     * bind; already-authenticated, LAN, tun and unix-socket
     * inbounds pass; the deliberate open front passes; anything
     * else on loopback throws.
     */
    private fun secureInbound(
        inbound: JsonObject,
        internalAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials,
        openInboundPort: Int?,
    ): JsonObject {
        val protocol = (inbound["protocol"] as? JsonPrimitive)
            ?.contentOrNull?.lowercase()
            ?: throw IllegalArgumentException("xray inbound has no protocol")
        val listen = (inbound["listen"] as? JsonPrimitive)?.contentOrNull
        val port = (inbound["port"] as? JsonPrimitive)?.intOrNull
            ?: (inbound["port"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
        val loopback = listen.isNullOrBlank() ||
            dev.vexa.vpn.domain.config.ImportedListeners.isLoopback(listen)
        if (protocol == "tun" || !loopback) return inbound
        if (listen != null && (listen.trim().startsWith("/") ||
                listen.trim().startsWith("@"))
        ) {
            return inbound
        }
        if (openInboundPort != null &&
            (port == openInboundPort || port == openInboundPort + 1) &&
            protocol in setOf("socks", "mixed", "http")
        ) {
            return JsonObject(inbound + ("listen" to JsonPrimitive("127.0.0.1")))
        }
        if (protocol !in setOf("socks", "mixed", "http")) {
            throw IllegalArgumentException(
                "loopback $protocol inbound cannot be authenticated; refusing to start it open",
            )
        }
        val settings = inbound["settings"] as? JsonObject ?: JsonObject(emptyMap())
        val accounts = settings["accounts"] as? JsonArray
        val authenticated = accounts?.any { account ->
            val obj = account as? JsonObject
            val user = (obj?.get("user") as? JsonPrimitive)?.contentOrNull
            val pass = (obj?.get("pass") as? JsonPrimitive)?.contentOrNull
            !user.isNullOrBlank() && !pass.isNullOrBlank()
        } == true
        if (authenticated) return inbound
        val newAccounts = buildJsonArray {
            add(buildJsonObject {
                put("user", internalAuth.user)
                put("pass", internalAuth.pass)
            })
        }
        val newSettings = if (protocol == "http") {
            JsonObject(settings + ("accounts" to newAccounts))
        } else {
            JsonObject(
                settings + mapOf(
                    "auth" to JsonPrimitive("password"),
                    "accounts" to newAccounts,
                ),
            )
        }
        return JsonObject(
            inbound + mapOf(
                "listen" to JsonPrimitive("127.0.0.1"),
                "settings" to newSettings,
            ),
        )
    }

    private fun policyWithOutboundStats(policy: JsonObject?): JsonObject = buildJsonObject {
        policy?.forEach { (k, v) -> if (k != "system") put(k, v) }
        val system = policy?.get("system") as? JsonObject
        put("system", buildJsonObject {
            system?.forEach { (k, v) -> put(k, v) }
            put("statsOutboundUplink", true)
            put("statsOutboundDownlink", true)
        })
    }

    private fun dialerOf(outbound: JsonObject): String? {
        val sockopt = (outbound["streamSettings"] as? JsonObject)
            ?.get("sockopt") as? JsonObject
        val dialer = (sockopt?.get("dialerProxy") as? JsonPrimitive)?.contentOrNull
        if (!dialer.isNullOrBlank()) return dialer
        val proxy = ((outbound["proxySettings"] as? JsonObject)
            ?.get("tag") as? JsonPrimitive)?.contentOrNull
        return proxy?.takeIf { it.isNotBlank() }
    }

    /**
     * The core log level for this run, Xray-spelled
     * (debug/info/warning/error/none): the caller's override when
     * given (probe processes), else the level the app already put
     * in the Xray config from the user's setting, else warning.
     */
    private fun effectiveLogLevel(root: JsonObject, override: String?): String =
        override?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: ((root["log"] as? JsonObject)?.get("logLevel") as? JsonPrimitive)
                ?.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: "warning"

    /**
     * sing-box sidecar config: the fragment plus a loopback mixed
     * inbound, route.final pinned to the entry outbound, and an
     * optional SOCKS detour (back into Xray) injected at the end of
     * the entry's detour chain.
     *
     * Two things the fragment cannot be trusted to carry itself:
     *
     *  - DNS. The sidecar resolves destination domains on its own;
     *    with no usable dns server sing-box falls back to the
     *    system resolver ([::1]:53 on Android, which refuses), and
     *    a server without a detour dials direct outside the tunnel
     *    (leak, and dead on a filtered line). [withSafeDns] injects
     *    or detours resolvers through the entry outbound.
     *  - Log level. With no log section the sidecar flooded the
     *    app log at DEBUG/INFO (3,815 DEBUG lines in one on-phone
     *    log). The fragment's explicit level wins; otherwise the
     *    user's core log-level setting applies, default warn.
     */
    private fun sidecarConfig(
        rawFragment: JsonObject,
        use: String?,
        socksPort: Int,
        detourPort: Int?,
        logLevel: String = "warning",
        internalAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials =
            dev.vexa.vpn.domain.config.InternalSocketAuth.fresh(),
    ): String {
        val fragment = dev.vexa.vpn.domain.config.SingBoxLegacy.migrate(rawFragment)
        fun tagOf(o: JsonObject) = (o["tag"] as? JsonPrimitive)?.contentOrNull
        val outbounds = (fragment["outbounds"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }.orEmpty()
        val endpoints = (fragment["endpoints"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }.orEmpty()
        val all = outbounds + endpoints
        check(all.isNotEmpty()) { "singbox fragment has no outbound" }
        val entry = all.firstOrNull { use != null && tagOf(it) == use } ?: all.first()
        val entryTag = tagOf(entry)
            ?: throw IllegalArgumentException("singbox fragment entry has no tag")

        var newOutbounds = outbounds
        var newEndpoints = endpoints
        if (detourPort != null) {
            val targets = mutableSetOf<String>()
            fun collect(item: JsonObject, seen: MutableSet<String>) {
                val tag = tagOf(item) ?: return
                if (!seen.add(tag)) return
                val detour = (item["detour"] as? JsonPrimitive)?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                val next = detour?.let { d -> all.firstOrNull { tagOf(it) == d } }
                when {
                    next != null -> collect(next, seen)
                    (item["type"] as? JsonPrimitive)?.contentOrNull in GROUP_TYPES ->
                        ((item["outbounds"] as? JsonArray).orEmpty())
                            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                            .forEach { member ->
                                all.firstOrNull { tagOf(it) == member }
                                    ?.let { collect(it, seen) }
                            }
                    else -> targets += tag
                }
            }
            collect(entry, mutableSetOf())
            check(targets.isNotEmpty()) { "singbox fragment detour chain is empty" }
            fun patched(items: List<JsonObject>): List<JsonObject> = items.map { item ->
                if (tagOf(item) in targets) {
                    JsonObject(item + ("detour" to JsonPrimitive(DETOUR_TAG)))
                } else {
                    item
                }
            }
            newOutbounds = patched(outbounds) + buildJsonObject {
                put("type", "socks")
                put("tag", DETOUR_TAG)
                put("server", "127.0.0.1")
                put("server_port", detourPort)
                put("username", internalAuth.user)
                put("password", internalAuth.pass)
            }
            newEndpoints = patched(endpoints)
        }

        val route = fragment["route"] as? JsonObject
        val dns = withSafeDns(fragment, entryTag, all)
        val log = sidecarLogSection(fragment, logLevel)
        return buildJsonObject {
            for ((key, value) in fragment) {
                when (key) {
                    "inbounds", "outbounds", "endpoints", "route", "dns", "log" -> Unit
                    else -> put(key, value)
                }
            }
            if (log != null) put("log", log)
            put("dns", dns.section)
            putJsonArray("inbounds") {
                add(buildJsonObject {
                    put("type", "mixed")
                    put("tag", "vexa-sidecar-in")
                    put("listen", "127.0.0.1")
                    put("listen_port", socksPort)
                    putJsonArray("users") {
                        add(buildJsonObject {
                            put("username", internalAuth.user)
                            put("password", internalAuth.pass)
                        })
                    }
                })
            }
            if (newOutbounds.isNotEmpty()) put("outbounds", JsonArray(newOutbounds))
            if (newEndpoints.isNotEmpty()) put("endpoints", JsonArray(newEndpoints))
            put("route", buildJsonObject {
                route?.forEach { (k, v) ->
                    if (k != "final" && !(dns.defaultResolver != null && k == "default_domain_resolver")) {
                        put(k, v)
                    }
                }
                dns.defaultResolver?.let { put("default_domain_resolver", it) }
                put("final", entryTag)
            })
        }.toString()
    }

    private class SafeDns(val section: JsonObject, val defaultResolver: String?)

    /**
     * A dns section whose resolution rides the entry outbound
     * ([entryTag]) instead of the system resolver or a direct dial.
     *
     * Rules, in order:
     *  - No usable server (missing/empty, or only local/dhcp/
     *    predefined — the [::1]:53 failure class): inject public
     *    UDP resolvers detoured through the entry, and point
     *    dns.final + route.default_domain_resolver at them.
     *  - Usable servers exist: a server without a detour gains
     *    `detour: entryTag` when its host is a private/tunnel
     *    address (only reachable through the tunnel, e.g. Proton
     *    10.2.0.1) or when every entry-chain server address is an
     *    IP literal (no bootstrap lookup needs this DNS, so
     *    detouring cannot deadlock). When the chain itself dials
     *    a domain, a public resolver without detour is left as the
     *    config author wrote it — detouring it through the entry
     *    would need the entry up to resolve the entry.
     *  - dns.final / default_domain_resolver pointing at a
     *    local/dhcp server are repointed at the first usable
     *    server; an explicit loopback stub server (127.0.0.1) is
     *    the author's choice and is left alone.
     */
    private fun withSafeDns(fragment: JsonObject, entryTag: String, all: List<JsonObject>): SafeDns {
        fun str(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
        val dns = fragment["dns"] as? JsonObject
        val servers = (dns?.get("servers") as? JsonArray)
            ?.mapNotNull { it as? JsonObject }.orEmpty()
        fun usable(server: JsonObject): Boolean =
            str(server, "type")?.lowercase() in setOf("udp", "tcp", "tls", "https", "h3", "quic")
        val usableServers = servers.filter(::usable)
        if (usableServers.isEmpty()) {
            val injected = listOf("1.1.1.1", "8.8.8.8").mapIndexed { index, host ->
                buildJsonObject {
                    put("type", "udp")
                    put("tag", if (index == 0) DNS_TAG else "$DNS_TAG-${index + 1}")
                    put("server", host)
                    put("detour", entryTag)
                }
            }
            val section = buildJsonObject {
                dns?.forEach { (k, v) -> if (k != "servers" && k != "final") put(k, v) }
                // Bound a lost UDP reply: sing-box's default DNS
                // timeout is 10s, longer than a probe's socket
                // budget, so one dropped answer read as a dead
                // server. Author's explicit values above win.
                if (dns?.get("timeout") == null) put("timeout", "4s")
                if (dns?.get("strategy") == null) put("strategy", "prefer_ipv4")
                put("servers", JsonArray(injected))
                put("final", DNS_TAG)
            }
            return SafeDns(section, defaultResolver = DNS_TAG)
        }
        val chainAllIp = entryChain(all, entryTag).all { item ->
            val hosts = listOfNotNull(str(item, "server"), str(item, "address")) +
                ((item["peers"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonObject)?.let { peer -> str(peer, "address") } }) +
                ((item["servers"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonObject)?.let { s -> str(s, "server") } })
            hosts.all { isIpLiteral(it) }
        }
        val patched = servers.map { server ->
            val detour = str(server, "detour")?.takeIf { it.isNotBlank() }
            val host = str(server, "server")?.trim()?.trim('[', ']')
            val loopbackStub = host != null && (host == "::1" || host.startsWith("127."))
            if (!usable(server) || detour != null || loopbackStub) {
                server
            } else if (host != null && isPrivateIp(host) || chainAllIp) {
                JsonObject(server + ("detour" to JsonPrimitive(entryTag)))
            } else {
                server
            }
        }
        val firstUsableTag = usableServers.firstNotNullOfOrNull { str(it, "tag") }
        val localTags = servers.filter { !usable(it) }
            .mapNotNull { str(it, "tag") }.toSet()
        val finalTag = dns?.let { str(it, "final") }
        val repointFinal = firstUsableTag != null &&
            (finalTag == null && servers.firstOrNull()?.let { !usable(it) } == true ||
                finalTag in localTags)
        val section = buildJsonObject {
            dns?.forEach { (k, v) ->
                if (k != "servers" && !(repointFinal && k == "final")) put(k, v)
            }
            // Same 10s-default bound as the injected branch; an
            // author's explicit timeout/strategy stands.
            if (dns?.get("timeout") == null) put("timeout", "4s")
            if (dns?.get("strategy") == null) put("strategy", "prefer_ipv4")
            put("servers", JsonArray(patched))
            if (repointFinal) put("final", firstUsableTag!!)
        }
        val routeDefault = (fragment["route"] as? JsonObject)?.get("default_domain_resolver")
        val routeDefaultTag = when (routeDefault) {
            is JsonPrimitive -> routeDefault.contentOrNull
            is JsonObject -> str(routeDefault, "server")
            else -> null
        }
        val defaultResolver = when {
            routeDefault == null -> firstUsableTag
            routeDefaultTag in localTags -> firstUsableTag
            else -> null // author's resolver stands
        }
        return SafeDns(section, defaultResolver)
    }

    /** Entry outbound plus everything its detour/group chain reaches. */
    private fun entryChain(all: List<JsonObject>, entryTag: String): List<JsonObject> {
        fun str(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
        val byTag = all.mapNotNull { item -> str(item, "tag")?.let { it to item } }.toMap()
        val chain = mutableListOf<JsonObject>()
        val pending = ArrayDeque(listOfNotNull(byTag[entryTag]))
        while (pending.isNotEmpty()) {
            val item = pending.removeFirst()
            if (chain.any { it === item }) continue
            chain += item
            str(item, "detour")?.takeIf { it.isNotBlank() }
                ?.let { byTag[it] }?.let { pending += it }
            ((item["outbounds"] as? JsonArray).orEmpty())
                .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                .forEach { member -> byTag[member]?.let { pending += it } }
        }
        return chain
    }

    private fun isIpLiteral(value: String): Boolean {
        val v = value.trim().removePrefix("[").removeSuffix("]")
        if (v.isEmpty()) return false
        val parts = v.split('.')
        if (parts.size == 4 &&
            parts.all { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) && it.toInt() <= 255 }
        ) {
            return true
        }
        return v.contains(':') &&
            v.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
    }

    private fun isPrivateIp(host: String): Boolean {
        val v = host.trim().removePrefix("[").removeSuffix("]").lowercase()
        val parts = v.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size == 4) {
            val (a, b) = parts[0] to parts[1]
            return a == 10 || a == 127 || a == 0 ||
                (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
                (a == 169 && b == 254) || (a == 100 && b in 64..127)
        }
        return v.startsWith("fd") || v.startsWith("fc") || v.startsWith("fe8") ||
            v.startsWith("fe9") || v.startsWith("fea") || v.startsWith("feb") || v == "::1"
    }

    /**
     * The sidecar log section: the fragment's explicit level (or
     * disabled) always wins; otherwise [logLevel] (the user's core
     * log-level setting, Xray-spelled) mapped to sing-box spelling.
     * Null only when the fragment already chose.
     */
    private fun sidecarLogSection(fragment: JsonObject, logLevel: String): JsonObject? {
        val existing = fragment["log"]
        if (existing != null && existing !is JsonObject) return null
        if (existing is JsonObject &&
            (existing.containsKey("level") || existing.containsKey("disabled"))
        ) {
            return existing
        }
        val mapped = when (logLevel.trim().lowercase()) {
            "debug" -> "debug"
            "info" -> "info"
            "warning", "warn" -> "warn"
            "error" -> "error"
            "none" -> null
            else -> "warn"
        }
        return buildJsonObject {
            if (existing is JsonObject) existing.forEach { (k, v) -> put(k, v) }
            if (mapped != null) put("level", mapped) else put("disabled", true)
        }
    }

    private const val DETOUR_TAG = "vexa-detour"
    private const val DNS_TAG = "vexa-dns"
    private val GROUP_TYPES = setOf("selector", "urltest")

    /**
     * Xray 26.12.22 removed settings.vnext (vless/vmess) and
     * settings.servers (trojan/shadowsocks/socks/http). Flatten the
     * first entry (and its first user) into settings so raw configs
     * in the old nested form still load; already-flat outbounds and
     * other protocols pass through unchanged.
     */
    private fun flattenOutbound(outbound: JsonObject): JsonObject {
        val protocol = (outbound["protocol"] as? JsonPrimitive)?.contentOrNull?.lowercase()
        val wrapperKey = when (protocol) {
            "vless", "vmess" -> "vnext"
            "trojan", "shadowsocks", "socks", "http" -> "servers"
            else -> return outbound
        }
        val settings = outbound["settings"] as? JsonObject ?: return outbound
        val entries = settings[wrapperKey] as? JsonArray ?: return outbound
        val entry = entries.firstOrNull() as? JsonObject
            ?: return JsonObject(outbound + ("settings" to JsonObject(settings.filterKeys { it != wrapperKey })))
        val user = (entry["users"] as? JsonArray)?.firstOrNull() as? JsonObject
        val flat = buildJsonObject {
            settings.forEach { (k, v) -> if (k != wrapperKey) put(k, v) }
            entry.forEach { (k, v) -> if (k != "users") put(k, v) }
            user?.forEach { (k, v) -> put(k, v) }
        }
        return JsonObject(outbound + ("settings" to flat))
    }
}
