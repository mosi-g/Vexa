package dev.cluvex.zedsecure.domain.config

/**
 * Pre-connect validation for tunnel chains (proxy chains and
 * cross-engine chains): loop/cycle detection over the profile
 * reference graph, repeated hops, and protocol/carrier combinations
 * that cannot actually chain. Pure logic over [VpnProfile]s so every
 * platform planner and the pickers share one verdict, and so it is
 * unit-testable without a device.
 *
 * The reference graph edges are the ids a profile dials through:
 * proxy-chain members, cross-chain inner/outer, and the chosen
 * Aether carrier of an over-Aether Tor/Psiphon profile. A cycle in
 * that graph (A -> B -> A, a chain containing itself, ...) can never
 * connect: each hop waits for the next one to carry it. Such data
 * cannot be built from the pickers today, but it can arrive via
 * backup restore, hand-edited stores or nested share links, so it is
 * rejected here, before any engine starts, with the loop spelled out.
 */
enum class ChainProblemKind {
    /** Reference graph cycle; [ChainProblem.detail] is "A -> B -> A". */
    Cycle,

    /** The same profile id appears twice in one chain. */
    DuplicateHop,

    /** Two different profiles dial the exact same endpoint+protocol. */
    SameEndpoint,

    /** Cross-chain inner and outer are the same profile. */
    SameProfile,

    /** A proxy chain needs at least two hops. */
    TooFewMembers,

    /** A member kind that cannot be a proxy-chain hop at all. */
    MemberNotUsable,

    /** A serverless raw config anywhere but the first hop. */
    ServerlessNotFirst,

    /** More than one serverless raw config in one chain. */
    MultipleServerless,

    /** A UDP-based hop behind a hop that cannot relay UDP. */
    UdpAfterTcp,

    /** Inner endpoint port the Firefox carrier refuses to dial. */
    FirefoxPort,

    /** A cross-chain used as inner/outer of another cross-chain. */
    NestedCrossChain,
}

data class ChainProblem(
    val kind: ChainProblemKind,
    /** Display name of the offending hop/profile. */
    val hop: String,
    /** Display name of the other profile involved, when there is one. */
    val other: String = "",
    /** Extra detail: cycle path, endpoint, port, engine label... */
    val detail: String = "",
) {
    val message: String
        get() = when (kind) {
            ChainProblemKind.Cycle -> "chain loop: $detail"
            ChainProblemKind.DuplicateHop -> "chain repeats hop '$hop'"
            ChainProblemKind.SameEndpoint ->
                "chain hops '$hop' and '$other' dial the same endpoint ($detail); the tunnel would loop through one server"
            ChainProblemKind.SameProfile -> "cross chain uses '$hop' as both carrier and exit"
            ChainProblemKind.TooFewMembers -> "proxy chain '$hop' needs at least two hops"
            ChainProblemKind.MemberNotUsable -> "'$hop' ($detail) cannot be a proxy-chain hop"
            ChainProblemKind.ServerlessNotFirst -> "serverless hop '$hop' must be the first hop of the chain"
            ChainProblemKind.MultipleServerless -> "chain has more than one serverless hop ('$hop')"
            ChainProblemKind.UdpAfterTcp -> "'$hop' needs UDP but '$other' before it cannot carry UDP"
            ChainProblemKind.FirefoxPort ->
                "Firefox carrier cannot dial port $detail of '$hop' (only 80/443/8080/8443)"
            ChainProblemKind.NestedCrossChain -> "'$hop' is itself a cross chain and cannot be nested in one"
        }
}

class ChainValidationException(val problem: ChainProblem) : Exception(problem.message)

object ChainValidation {

    /** Ids [profile] dials through / depends on, in dial order. */
    fun referencesOf(profile: VpnProfile): List<String> = when (val src = profile.source) {
        is ProfileSource.ProxyChain -> src.memberIds
        is ProfileSource.CrossChain -> listOf(src.outerId, src.innerId)
        is ProfileSource.Tor ->
            if (src.overAether && src.aetherProfileId.isNotBlank()) listOf(src.aetherProfileId)
            else emptyList()
        is ProfileSource.Psiphon ->
            if (src.settings.overAether && src.settings.aetherProfileId.isNotBlank()) {
                listOf(src.settings.aetherProfileId)
            } else {
                emptyList()
            }
        else -> emptyList()
    }

    /**
     * First reference cycle reachable from [roots], as a display path
     * ("A -> B -> A"), or null. Missing ids are not cycles (callers
     * report them as missing members); the walk just stops there.
     */
    fun findCycle(roots: Collection<String>, byId: Map<String, VpnProfile>): String? {
        val done = mutableSetOf<String>()
        val stack = mutableListOf<String>()
        val onStack = mutableSetOf<String>()

        fun visit(id: String): String? {
            if (id in done) return null
            if (id in onStack) {
                val cycle = stack.subList(stack.indexOf(id), stack.size) + id
                return cycle.joinToString(" -> ") { byId[it]?.name ?: it.take(8) }
            }
            val profile = byId[id] ?: return null
            stack += id
            onStack += id
            for (ref in referencesOf(profile)) {
                visit(ref)?.let { return it }
            }
            stack.removeAt(stack.lastIndex)
            onStack -= id
            done += id
            return null
        }

        for (root in roots) visit(root)?.let { return it }
        return null
    }

    /** Endpoint identity for loop purposes: protocol + host + port. */
    private fun endpointOf(profile: VpnProfile): String? {
        val opened = profile.unsealed()
        opened.linkServer?.let { server ->
            return "${server.protocol.id}://${server.address.trim().lowercase()}:${server.port}"
        }
        (opened.source as? ProfileSource.SingBox)?.let { src ->
            SingBoxJson.servers(src.json).firstOrNull()?.let { server ->
                val host = server.address?.trim()?.lowercase().orEmpty()
                val port = server.port ?: 0
                if (host.isNotBlank() && port > 0) {
                    return "${server.label.lowercase()}://$host:$port"
                }
            }
        }
        // Managed tunnels carry a real address/port on the profile.
        if (opened.address.isNotBlank() && opened.address != "chain" && opened.port > 0) {
            return "${opened.protocol.lowercase()}://${opened.address.trim().lowercase()}:${opened.port}"
        }
        return null
    }

    private fun endpointPortOf(profile: VpnProfile): Int? {
        val opened = profile.unsealed()
        opened.linkServer?.let { return it.port }
        (opened.source as? ProfileSource.SingBox)?.let { src ->
            SingBoxJson.servers(src.json).firstOrNull()?.let { return it.port?.takeIf { p -> p > 0 } }
        }
        return opened.port.takeIf { it > 0 }
    }

    /**
     * Why [member] cannot be a proxy-chain hop, or null when it can.
     * Mirrors what ConfigRepository.buildChainConfig can actually
     * build and what the picker offers: plain links, sing-box
     * fragments (incl. IKEv2-on-sing-box), sealed configs (unsealed
     * at build time) and a serverless raw config as the entry hop.
     * Managed engines (Psiphon/Tor/Aether/hide.me/...) have no
     * dialerProxy form, so they belong in a cross chain instead.
     */
    fun proxyMemberProblem(member: VpnProfile): ChainProblem? {
        val opened = member.unsealed()
        return when {
            opened.isProxyChain || opened.isCrossChain ->
                ChainProblem(ChainProblemKind.MemberNotUsable, member.name, detail = "nested chain")
            opened.isAutoSelect ->
                ChainProblem(ChainProblemKind.MemberNotUsable, member.name, detail = "auto-select")
            opened.isSingBoxConfig ->
                ChainProblem(ChainProblemKind.MemberNotUsable, member.name, detail = "full sing-box config")
            opened.isWsTunnel ->
                ChainProblem(ChainProblemKind.MemberNotUsable, member.name, detail = "WStunnel/Stealth")
            opened.isCustom && !opened.isServerless ->
                ChainProblem(ChainProblemKind.MemberNotUsable, member.name, detail = "raw JSON config")
            opened.isManagedTunnel ->
                ChainProblem(ChainProblemKind.MemberNotUsable, member.name, detail = opened.engineLabel)
            opened.rawPayload() == null ->
                ChainProblem(ChainProblemKind.MemberNotUsable, member.name, detail = opened.engineLabel)
            else -> null
        }
    }

    /**
     * Validate a proxy chain before building/connecting it. Missing
     * members are the caller's existing missing-member error; every
     * other structural problem is returned here. [selfId] is the
     * chain profile's own id when validating a stored profile.
     */
    fun validateProxyChain(
        memberIds: List<String>,
        byId: Map<String, VpnProfile>,
        selfId: String? = null,
        chainName: String = "",
    ): ChainProblem? {
        if (memberIds.size < 2) {
            return ChainProblem(ChainProblemKind.TooFewMembers, chainName.ifBlank { "proxy chain" })
        }
        val seen = mutableSetOf<String>()
        for (id in memberIds) {
            if (id == selfId || !seen.add(id)) {
                return ChainProblem(
                    ChainProblemKind.DuplicateHop,
                    byId[id]?.name ?: id.take(8),
                )
            }
        }
        findCycle(memberIds + listOfNotNull(selfId), byId)?.let {
            return ChainProblem(ChainProblemKind.Cycle, chainName.ifBlank { "proxy chain" }, detail = it)
        }
        val members = memberIds.mapNotNull { byId[it] }
        for (member in members) proxyMemberProblem(member)?.let { return it }

        val serverless = members.filter { it.unsealed().isServerless }
        if (serverless.size > 1) {
            return ChainProblem(ChainProblemKind.MultipleServerless, serverless[1].name)
        }
        if (serverless.size == 1 && members.firstOrNull()?.id != serverless[0].id) {
            return ChainProblem(ChainProblemKind.ServerlessNotFirst, serverless[0].name)
        }

        val endpoints = mutableMapOf<String, VpnProfile>()
        for (member in members) {
            val endpoint = endpointOf(member) ?: continue
            val previous = endpoints.put(endpoint, member)
            if (previous != null) {
                return ChainProblem(
                    ChainProblemKind.SameEndpoint, member.name,
                    other = previous.name, detail = endpoint,
                )
            }
        }

        for (i in 1 until members.size) {
            val hop = members[i]
            val previous = members[i - 1]
            if (needsUdp(hop) && !carriesUdp(previous)) {
                return ChainProblem(
                    ChainProblemKind.UdpAfterTcp, hop.name, other = previous.name,
                )
            }
        }
        return null
    }

    private fun needsUdp(profile: VpnProfile): Boolean {
        val opened = profile.unsealed()
        if (opened.needsUdpHop) return true
        val src = opened.source as? ProfileSource.SingBox ?: return false
        return SingBoxJson.servers(src.json).firstOrNull()?.udp == true
    }

    private fun carriesUdp(profile: VpnProfile): Boolean {
        val opened = profile.unsealed()
        val src = opened.source as? ProfileSource.SingBox
        if (src != null) {
            val server = SingBoxJson.servers(src.json).firstOrNull() ?: return true
            return server.type !in setOf("http", "naive", "ssh", "tor", "shadowtls")
        }
        return opened.carriesUdpHop
    }

    /** Ports Mozilla's Firefox VPN edge will CONNECT to. */
    val FIREFOX_CARRIER_PORTS = setOf(80, 443, 8080, 8443)

    /**
     * Validate a cross-chain pair beyond the existing
     * canCarryChain/canDialThroughProxy/UDP checks (which keep their
     * own exceptions): identity, cycles through either side's
     * references, nested cross chains, same-endpoint loop and the
     * Firefox carrier port limit.
     */
    fun validateCrossChain(
        inner: VpnProfile,
        outer: VpnProfile,
        byId: Map<String, VpnProfile>,
        selfId: String? = null,
    ): ChainProblem? {
        if (inner.id == outer.id) {
            return ChainProblem(ChainProblemKind.SameProfile, inner.name)
        }
        if (inner.isCrossChain) {
            return ChainProblem(ChainProblemKind.NestedCrossChain, inner.name)
        }
        if (outer.isCrossChain) {
            return ChainProblem(ChainProblemKind.NestedCrossChain, outer.name)
        }
        // The pair itself is an edge inner -> outer; a cycle exists
        // when either side already (transitively) dials through the
        // other, or through the cross-chain profile being validated.
        fun reaches(from: String, target: String): Boolean {
            val seen = mutableSetOf<String>()
            val queue = ArrayDeque(listOf(from))
            while (queue.isNotEmpty()) {
                val id = queue.removeFirst()
                if (id == target) return true
                if (!seen.add(id)) continue
                byId[id]?.let { queue += referencesOf(it) }
            }
            return false
        }
        if (reaches(inner.id, outer.id) || reaches(outer.id, inner.id) ||
            (selfId != null && (reaches(inner.id, selfId) || reaches(outer.id, selfId)))
        ) {
            return ChainProblem(
                ChainProblemKind.Cycle, inner.name, other = outer.name,
                detail = "${outer.name} -> ${inner.name} -> ${outer.name}",
            )
        }
        val graph = byId.toMutableMap()
        if (selfId != null) {
            // Validate the candidate pair, not the stored one.
            graph[selfId] = inner.copy(
                id = selfId,
                source = ProfileSource.CrossChain(innerId = inner.id, outerId = outer.id),
            )
        }
        findCycle(listOfNotNull(selfId, inner.id, outer.id), graph)?.let {
            return ChainProblem(ChainProblemKind.Cycle, inner.name, other = outer.name, detail = it)
        }
        val innerEndpoint = endpointOf(inner)
        if (innerEndpoint != null && innerEndpoint == endpointOf(outer)) {
            return ChainProblem(
                ChainProblemKind.SameEndpoint, inner.name,
                other = outer.name, detail = innerEndpoint,
            )
        }
        if (outer.isFirefox) {
            val port = endpointPortOf(inner)
            // A proxy-chain inner dials its first hop through the
            // carrier; check that hop's port instead.
            val firstHopPort = inner.proxyChainSettings()?.firstOrNull()
                ?.let { byId[it] }?.let { endpointPortOf(it) }
            val dialed = firstHopPort ?: port
            if (dialed != null && dialed !in FIREFOX_CARRIER_PORTS) {
                return ChainProblem(
                    ChainProblemKind.FirefoxPort, inner.name,
                    other = outer.name, detail = dialed.toString(),
                )
            }
        }
        return null
    }
}
