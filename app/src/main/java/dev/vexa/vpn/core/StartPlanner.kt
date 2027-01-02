package dev.vexa.vpn.core

import android.content.Context
import dev.vexa.vpn.R
import dev.vexa.vpn.VexaApp
import dev.vexa.vpn.data.assets.GeoAssetsRepository
import dev.vexa.vpn.data.config.ConfigRepository
import dev.vexa.vpn.data.config.RakhshMeta
import dev.vexa.vpn.data.config.RakhshToml
import dev.vexa.vpn.data.assets.GeoCodeReader
import dev.vexa.vpn.domain.config.Ikev2Engine
import dev.vexa.vpn.domain.config.Ikev2Profile
import dev.vexa.vpn.domain.config.LocalPorts
import dev.vexa.vpn.domain.config.LocalProxy
import dev.vexa.vpn.domain.config.ProfileSource
import dev.vexa.vpn.domain.config.RoutingMigration
import dev.vexa.vpn.domain.config.ServerConfig
import dev.vexa.vpn.domain.config.UnsupportedTransportException
import dev.vexa.vpn.domain.config.VpnProfile
import dev.vexa.vpn.domain.config.XrayJsonBuilder
import dev.vexa.vpn.domain.config.autoSelectTuning
import dev.vexa.vpn.domain.config.effectiveLocalProxyPort
import dev.vexa.vpn.domain.config.engineRemoteDns
import dev.vexa.vpn.domain.config.lanShare
import dev.vexa.vpn.domain.config.toBuildOptions
import dev.vexa.vpn.domain.model.AppSettings
import dev.vexa.vpn.domain.model.OutboundDomainResolve
import dev.vexa.vpn.domain.model.RunMode
import dev.vexa.vpn.platform.LanAddresses
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class StartPlanner(context: Context) {
    private val appContext = context.applicationContext
    private val container get() = (appContext as VexaApp).container
    private val configRepository get() = container.configRepository
    private val settingsRepository get() = container.settingsRepository

    sealed interface Plan {
        data class Start(
            val configJson: String,
            val remark: String,
            val kind: String,
            val socksPort: Int,
            val proxyOnly: Boolean,
            val engine: String,
            // Proxy/cross/over-Aether chain: the service holds
            // traffic and retries when one hop fails instead of
            // tearing the session down to direct.
            val chain: Boolean = false,
        ) : Plan

        data class Ikev2(val remark: String, val profile: Ikev2Profile) : Plan

        data class Failure(
            val message: String,
            /** Blocked by the Private DNS gate (see PrivateDnsGate). */
            val privateDnsBlocked: Boolean = false,
        ) : Plan
    }

    fun planActive(allowProxyOnly: Boolean): Plan = plan(configRepository.activeProfile(), allowProxyOnly)

    fun plan(chosen: VpnProfile?, allowProxyOnly: Boolean = true): Plan {
        AutoSelect.clearPrepared()
        if (chosen == null) return Plan.Failure(appContext.getString(R.string.select_config_first))
        // Private DNS gate, before any planning work: strict (or
        // actively negotiated) Private DNS resolves outside the
        // TUN, so a TUN session must not start until the user
        // turns it off or confirms for this session in the app.
        // Proxy-only plans are exempt (no TUN, no DNS promise);
        // system IKEv2 is a TUN session and is gated here too.
        val gateSettings = settingsRepository.settings.value
        val gateKind = engineKindOf(chosen)
        val gateProxyOnly = allowProxyOnly &&
            gateSettings.runMode == RunMode.ProxyOnly &&
            (gateKind == VpnManager.KIND_XRAY || gateKind in PROXY_ENGINES)
        val gate = PrivateDnsStatus.decide(appContext, proxyOnly = gateProxyOnly)
        if (gate is dev.vexa.vpn.domain.config.PrivateDnsGate.Decision.Block) {
            LogBus.append(
                "E/Private DNS gate: mode=${gate.snapshot.mode} " +
                    "active=${gate.snapshot.active} " +
                    "server=${gate.snapshot.serverName ?: "-"}; " +
                    "not starting a tunnel whose DNS would bypass it",
            )
            return Plan.Failure(
                appContext.getString(R.string.private_dns_blocked),
                privateDnsBlocked = true,
            )
        }
        val opened = chosen.runnable()
        // aetherShape FIRST: an over-Aether IKEv2 (Windscribe note meta)
        // must be seen as chained before any IKEv2 early-return, or the
        // system VPN would dial direct and never ride Aether. System
        // IKEv2 is only for a profile running alone; a chained inner is
        // forced onto sing-box in buildCrossChainWrapper so it can dial
        // through the carrier.
        val shape = try {
            configRepository.aetherShape(opened)
        } catch (e: Exception) {
            return Plan.Failure(messageFor(e))
        }
        val profile = (shape as? ConfigRepository.AetherShape.Replaced)?.profile ?: opened
        val aetherChain = shape as? ConfigRepository.AetherShape.Chained
        if (aetherChain == null) {
            profile.ikev2Settings()?.let { return Plan.Ikev2(profile.name, it) }
        }
        // The Aether engine may be the profile itself or only the carrier
        // of an over-Aether Psiphon/Tor/Windscribe chain.
        if ((profile.isAether || aetherChain?.outer?.isAether == true) &&
            !AetherController.isSupported(appContext)
        ) {
            return Plan.Failure(appContext.getString(R.string.aether_missing))
        }
        if (profile.isLantern && !LanternController.isSupported(appContext)) {
            return Plan.Failure(appContext.getString(R.string.lantern_missing))
        }
        if (profile.isGeph && !GephController.isSupported(appContext)) {
            return Plan.Failure(appContext.getString(R.string.geph_missing))
        }
        // Rakhsh runs alone on its embedded core: a missing core or an
        // invalid stored entry config is an explicit failure, never a
        // silent fall-through to the Xray link path.
        RakhshMeta.parse(profile.note)?.let { meta ->
            RakhshToml.validate(meta.toml)?.let { problem ->
                return Plan.Failure(appContext.getString(R.string.rakhsh_invalid, problem))
            }
            if (!RakhshNativeBridge.isSupported(appContext)) {
                return Plan.Failure(appContext.getString(R.string.rakhsh_missing))
            }
        }
        val kind = if (aetherChain != null) VpnManager.KIND_CROSS_CHAIN else engineKindOf(profile)
        // Modular cores: a missing core is an explicit plan failure
        // ("core not installed: …"), never a direct fallback. Chain
        // hops gate themselves at start; the front/main Xray gate
        // below covers every bridged engine too.
        coreGateFailure(profile, kind)?.let { return Plan.Failure(it) }
        val configJson = try {
            when {
                aetherChain != null -> buildCrossChainWrapper(aetherChain.inner, aetherChain.outer)
                kind == VpnManager.KIND_CROSS_CHAIN -> buildCrossChainWrapper(profile)
                else -> engineConfigOf(profile, resolveServers = kind == VpnManager.KIND_XRAY)
            }
        } catch (e: Exception) {
            return Plan.Failure(messageFor(e))
        }
        dev.vexa.vpn.domain.config.ImportedListeners.report(profile)
        val settings = settingsRepository.settings.value

        val proxyOnly = allowProxyOnly && settings.runMode == RunMode.ProxyOnly &&
            (kind == VpnManager.KIND_XRAY || kind in PROXY_ENGINES)
        return Plan.Start(
            configJson = configJson,
            remark = if (profile.isAutoSelect) autoSelectRemark(profile) else profile.name,
            kind = kind,
            socksPort = settings.effectiveLocalProxyPort,
            proxyOnly = proxyOnly,
            engine = if (kind == KIND_RAKHSH) "Rakhsh" else profile.engineLabel,
            chain = aetherChain != null || profile.isCrossChain || profile.isProxyChain,
        )
    }

    /** Null when every core this plan needs is installed. */
    private fun coreGateFailure(profile: VpnProfile, kind: String): String? {
        val store = dev.vexa.vpn.core.store.CoreStore
        val launcher = dev.vexa.vpn.core.store.CoreLauncher
        val ids = dev.vexa.vpn.core.store.CoreIds
        store.ensure(appContext)
        val needed = mutableListOf<String>()
        when (kind) {
            VpnManager.KIND_XRAY -> needed += ids.XRAY
            VpnManager.KIND_SINGBOX -> needed += ids.SING_BOX
            VpnManager.KIND_PSIPHON -> needed += listOf(ids.PSIPHON, ids.XRAY)
            VpnManager.KIND_TOR -> needed += listOf(ids.TOR, ids.XRAY)
            VpnManager.KIND_DNS_TUNNEL -> {
                val engine = profile.dnsTunnelSettings()?.engine?.trim()?.lowercase()
                needed += if (engine in setOf("cottendns", "cotten", "cotton", "cottondns")) {
                    ids.COTTENDNS
                } else {
                    ids.DNSTT
                }
                needed += ids.XRAY
            }
            VpnManager.KIND_MASTERDNS -> needed += listOf(ids.MASTERDNS, ids.XRAY)
            VpnManager.KIND_AETHER -> needed += listOf(ids.AETHER, ids.XRAY)
            VpnManager.KIND_LANTERN -> needed += listOf(ids.LANTERN, ids.XRAY)
            VpnManager.KIND_GEPH -> needed += listOf(ids.GEPH, ids.XRAY)
            KIND_RAKHSH -> needed += listOf(ids.RAKHSH, ids.XRAY)
            VpnManager.KIND_OPENCONNECT -> needed += listOf(ids.OPENCONNECT, ids.XRAY)
            VpnManager.KIND_CROSS_CHAIN -> {
                needed += ids.XRAY
                // Both hops gate their own cores here, so a missing
                // MasterDNS/Cotten/sing-box/... core fails the plan
                // with its name instead of mid-start.
                runCatching { configRepository.crossChainMembers(profile) }
                    .getOrNull()?.let { (inner, outer) ->
                        needed += coreIdsFor(inner)
                        needed += coreIdsFor(outer)
                    }
            }
            else -> Unit
        }
        // A sing-box fragment profile runs a sing-box sidecar beside
        // Xray; gate it here instead of failing mid-start.
        if (profile.isSingBox && ids.SING_BOX !in needed) needed += ids.SING_BOX
        // The TUN bridge is hev (zeptun is an optional first try with
        // hev fallback). Proxy-only plans have no TUN.
        val runSettings = settingsRepository.settings.value
        if (runSettings.runMode == dev.vexa.vpn.domain.model.RunMode.Vpn &&
            ids.HEV !in needed
        ) {
            needed += ids.HEV
        }
        val missing = needed.distinct().firstOrNull { !store.isInstalled(it) }
        return missing?.let { launcher.notInstalledMessage(appContext, it) }
    }

    /** Store cores one chain hop needs to start at all. */
    private fun coreIdsFor(profile: VpnProfile): List<String> {
        val ids = dev.vexa.vpn.core.store.CoreIds
        val out = mutableListOf<String>()
        when (engineKindOf(profile)) {
            VpnManager.KIND_XRAY -> out += ids.XRAY
            VpnManager.KIND_SINGBOX -> out += ids.SING_BOX
            VpnManager.KIND_PSIPHON -> out += ids.PSIPHON
            VpnManager.KIND_TOR -> out += ids.TOR
            VpnManager.KIND_DNS_TUNNEL -> {
                val engine = profile.dnsTunnelSettings()?.engine?.trim()?.lowercase()
                out += if (engine in setOf("cottendns", "cotten", "cotton", "cottondns")) {
                    ids.COTTENDNS
                } else {
                    ids.DNSTT
                }
            }
            VpnManager.KIND_MASTERDNS -> out += ids.MASTERDNS
            VpnManager.KIND_AETHER -> out += ids.AETHER
            VpnManager.KIND_LANTERN -> out += ids.LANTERN
            VpnManager.KIND_GEPH -> out += ids.GEPH
            KIND_RAKHSH -> out += ids.RAKHSH
            VpnManager.KIND_OPENCONNECT -> out += ids.OPENCONNECT
            else -> Unit
        }
        if (profile.isSingBox && ids.SING_BOX !in out) out += ids.SING_BOX
        return out
    }

    private fun autoSelectRemark(profile: VpnProfile): String {
        val group = when (profile.autoSelectSettings()?.subscriptionId) {
            null -> appContext.getString(R.string.auto_group_all_short)
            "" -> appContext.getString(R.string.auto_group_manual_short)
            else -> profile.name
        }
        return appContext.getString(R.string.auto_notif_remark, group)
    }

    private fun messageFor(e: Exception): String = when (e) {
        is UnsupportedTransportException -> appContext.getString(R.string.transport_unsupported, e.transport)

        is dev.vexa.vpn.data.config.ProxyChainMemberMissingException ->
            appContext.getString(R.string.chain_member_missing, e.missing.joinToString(", "))

        is dev.vexa.vpn.data.config.CrossChainUnsupportedException ->
            if (e.reason == dev.vexa.vpn.data.config.CrossChainUnsupportedException.CARRIER) {
                appContext.getString(R.string.crosschain_bad_carrier, e.engine)
            } else {
                appContext.getString(R.string.crosschain_bad_dialer, e.engine)
            }

        is dev.vexa.vpn.data.config.CrossChainUdpUnsupportedException ->
            appContext.getString(R.string.crosschain_udp_unsupported, e.protocol, e.carrier)
        is dev.vexa.vpn.domain.config.ChainValidationException -> chainProblemMessage(e.problem)
        is dev.vexa.vpn.domain.config.UdpHopUnsupportedException ->
            appContext.getString(R.string.chain_udp_hop_unsupported, e.member, e.previous)
        is dev.vexa.vpn.domain.config.ServerlessHopException -> appContext.getString(
            when (e.reason) {
                dev.vexa.vpn.domain.config.ServerlessHopException.Reason.NotFirst -> R.string.chain_serverless_not_first
                dev.vexa.vpn.domain.config.ServerlessHopException.Reason.NoServer -> R.string.chain_serverless_no_server
                dev.vexa.vpn.domain.config.ServerlessHopException.Reason.NoDirectOutbound -> R.string.chain_serverless_no_direct
            },
        )
        is dev.vexa.vpn.domain.config.AutoSelectNoMembersException ->
            appContext.getString(if (e.excluded > 0) R.string.auto_all_excluded else R.string.auto_no_members)
        else -> appContext.getString(R.string.config_invalid)
    }

    /** Localized chain-validation reason, naming the offending hop. */
    private fun chainProblemMessage(
        problem: dev.vexa.vpn.domain.config.ChainProblem,
    ): String =
        when (problem.kind) {
            dev.vexa.vpn.domain.config.ChainProblemKind.Cycle ->
                appContext.getString(R.string.chain_problem_cycle, problem.detail)
            dev.vexa.vpn.domain.config.ChainProblemKind.DuplicateHop ->
                appContext.getString(R.string.chain_problem_duplicate, problem.hop)
            dev.vexa.vpn.domain.config.ChainProblemKind.SameEndpoint ->
                appContext.getString(R.string.chain_problem_same_endpoint, problem.hop, problem.other)
            dev.vexa.vpn.domain.config.ChainProblemKind.SameProfile ->
                appContext.getString(R.string.chain_problem_same_profile, problem.hop)
            dev.vexa.vpn.domain.config.ChainProblemKind.TooFewMembers ->
                appContext.getString(R.string.chain_problem_too_few, problem.hop)
            dev.vexa.vpn.domain.config.ChainProblemKind.MemberNotUsable ->
                appContext.getString(R.string.chain_problem_member_unusable, problem.hop, problem.detail)
            dev.vexa.vpn.domain.config.ChainProblemKind.ServerlessNotFirst ->
                appContext.getString(R.string.chain_problem_serverless_not_first, problem.hop)
            dev.vexa.vpn.domain.config.ChainProblemKind.MultipleServerless ->
                appContext.getString(R.string.chain_problem_multiple_serverless, problem.hop)
            dev.vexa.vpn.domain.config.ChainProblemKind.UdpAfterTcp ->
                appContext.getString(R.string.chain_udp_hop_unsupported, problem.hop, problem.other)
            dev.vexa.vpn.domain.config.ChainProblemKind.FirefoxPort ->
                appContext.getString(R.string.chain_problem_firefox_port, problem.hop, problem.detail)
            dev.vexa.vpn.domain.config.ChainProblemKind.NestedCrossChain ->
                appContext.getString(R.string.chain_problem_nested_cross, problem.hop)
        }

    fun engineKindOf(profile: VpnProfile): String = when {
        RakhshMeta.parse(profile.note) != null -> KIND_RAKHSH
        profile.isCrossChain -> VpnManager.KIND_CROSS_CHAIN
        profile.psiphonSettings() != null -> VpnManager.KIND_PSIPHON
        profile.dnsTunnelSettings()?.isDohOnly == true -> VpnManager.KIND_XRAY
        profile.dnsTunnelSettings() != null -> VpnManager.KIND_DNS_TUNNEL
        profile.masterDnsSettings() != null -> VpnManager.KIND_MASTERDNS
        profile.openConnectSettings() != null -> VpnManager.KIND_OPENCONNECT
        profile.ikev2Settings() != null -> VpnManager.KIND_IKEV2
        profile.isTor -> VpnManager.KIND_TOR
        profile.sshSettings() != null -> VpnManager.KIND_SSH
        profile.isSingBoxConfig -> VpnManager.KIND_SINGBOX
        profile.isAether -> VpnManager.KIND_AETHER
        profile.isLantern -> VpnManager.KIND_LANTERN
        profile.isGeph -> VpnManager.KIND_GEPH
        profile.isFirefox -> VpnManager.KIND_FIREFOX
        else -> VpnManager.KIND_XRAY
    }

    private fun engineConfigOf(
        profile: VpnProfile,
        carrier: Boolean = false,
        resolveServers: Boolean = false,
        chainHop: Boolean = false,
    ): String {
        RakhshMeta.parse(profile.note)?.let { meta ->
            // Route + full entry TOML; the service promotes the route,
            // moves the loopback inbound to its SOCKS port and hands
            // the runtime copy to the store core.
            return org.json.JSONObject().apply {
                put("carrier", meta.route.carrier)
                put("address", meta.route.address)
                put("toml", meta.toml)
            }.toString()
        }
        if (profile.isTor) return "tor"
        // The selection travels as the engine config: blank tag = auto,
        // a tag pins the core to that one radiance server (-server).
        profile.lanternSettings()?.let {
            return kotlinx.serialization.json.Json.encodeToString(
                ProfileSource.Lantern.serializer(), it,
            )
        }
        profile.gephSettings()?.let { settings ->
            // The secret is unsealed here, at plan time, and travels
            // only in the engine config to the service (same handoff
            // as every other credential-bearing config); the profile
            // itself never holds it.
            val secret = configRepository.storedGephSecret(profile.subscriptionId)
                ?: throw IllegalStateException("geph profile has no stored account secret")
            if (!GephController.isSupported(appContext)) {
                throw IllegalStateException("geph core is not available on this device")
            }
            return kotlinx.serialization.json.Json.encodeToString(
                dev.vexa.vpn.domain.config.GephProfile.serializer(),
                settings.copy(secret = secret),
            )
        }
        profile.firefoxSettings()?.let { settings ->
            // The refresh token stays sealed in the repository; the
            // service unseals it by subscription id at start. Only
            // the edge pin travels in the engine config, with the
            // subscription id so the right account is used.
            if (configRepository.storedFirefoxAuth(profile.subscriptionId) == null) {
                throw IllegalStateException("firefox profile has no stored account")
            }
            return org.json.JSONObject().apply {
                put("subscriptionId", profile.subscriptionId)
                put(
                    "profile",
                    org.json.JSONObject(
                        kotlinx.serialization.json.Json.encodeToString(
                            dev.vexa.vpn.domain.config.FirefoxProfile.serializer(),
                            settings,
                        ),
                    ),
                )
            }.toString()
        }
        profile.aetherSettings()?.let {
            return kotlinx.serialization.json.Json.encodeToString(
                dev.vexa.vpn.domain.config.AetherProfile.serializer(), it,
            )
        }
        (profile.source as? dev.vexa.vpn.domain.config.ProfileSource.SingBoxConfig)?.let { src ->

            val s = settingsRepository.settings.value
            // sing-box runs as a child process serving SOCKS; the
            // service bridges the TUN onto it. prepareForDesktop is
            // that shape: no tun inbound, loopback mixed inbound,
            // clash API for stats/connections.
            return dev.vexa.vpn.domain.config.SingBoxConfigs.prepareForDesktop(
                src.json,
                // A chain hop gets its own ephemeral port: the
                // well-known local proxy port belongs to the front,
                // and two sing-box hops must not collide on it.
                socksPort = if (chainHop) freeRandomPort() else s.effectiveLocalProxyPort,
                clashApiPort = dev.vexa.vpn.core.LocalPortPicker.pickRandom(),
                lan = if (chainHop) null else s.lanShare(lanListenAddresses(s)),
                logLevel = s.logLevel.value,
                ipv6Enabled = s.enableIpv6,
            ).json
        }
        profile.sshSettings()?.let {
            return kotlinx.serialization.json.Json.encodeToString(
                dev.vexa.vpn.domain.config.SshProfile.serializer(), it,
            )
        }
        profile.psiphonSettings()?.let { psiphon ->
            val dataDir = java.io.File(appContext.filesDir, "psiphon").apply { mkdirs() }
            return dev.vexa.vpn.domain.config.PsiphonConfigBuilder.build(
                profile = psiphon,
                dataDirPath = dataDir.absolutePath,
                // Ephemeral backend ports: Psiphon's local
                // proxies take no password in this config, so
                // predictable ports would bypass the
                // authenticated front (LocalPortPicker.pickRandom).
                socksPort = freeRandomPort(),
                httpPort = freeRandomPort(),
            )
        }
        profile.masterDnsSettings()?.let {
            return kotlinx.serialization.json.Json.encodeToString(
                dev.vexa.vpn.domain.config.MasterDnsProfile.serializer(), it,
            )
        }
        profile.openConnectSettings()?.let {
            return kotlinx.serialization.json.Json.encodeToString(
                dev.vexa.vpn.domain.config.OpenConnectProfile.serializer(), it,
            )
        }
        profile.ikev2Settings()?.let {
            return kotlinx.serialization.json.Json.encodeToString(
                dev.vexa.vpn.domain.config.Ikev2Profile.serializer(), it,
            )
        }
        profile.dnsTunnelSettings()?.let { dnsTunnel ->
            val s = settingsRepository.settings.value
            if (dnsTunnel.isDohOnly) {
                // Standalone DoH: DNS-only Xray config, direct egress.
                // No tunnel domain/key exists to dial.
                return XrayJsonBuilder.buildDohOnly(
                    dnsTunnel.dohUrl,
                    socksPort = s.effectiveLocalProxyPort,
                    options = s.buildOptions(GeoAssetsRepository(appContext).allPresent(), carrier),
                )
            }
            // Resolvers live inside each config (scanned per config,
            // no shared pool): keep the profile's own list so the
            // controller sees exactly what the sheet saved.
            var effective = dnsTunnel

            val workers = when (s.dnsWorkerMode) {
                "two" -> 2; "three" -> 3; "five" -> 5; else -> 0
            }
            if (workers > 0) {
                effective = effective.copy(
                    resolverMode = dev.vexa.vpn.domain.config.DnsTunnelProfile.MODE_ROUND_ROBIN,
                    rrSpreadCount = workers,
                )
            }
            return kotlinx.serialization.json.Json.encodeToString(
                dev.vexa.vpn.domain.config.DnsTunnelProfile.serializer(), effective,
            )
        }
        val geoReady = GeoAssetsRepository(appContext).allPresent()
        val settings = settingsRepository.settings.value
        if (profile.isAutoSelect) {
            val build = configRepository.buildAutoSelectConfig(
                profile,
                settings.buildOptions(geoReady, carrier),
                settings.autoSelectTuning(),
            )
            AutoSelect.prepare(profile.id, build.memberProfiles)
            return build.json
        }
        val options = settings.buildOptions(geoReady, carrier, if (resolveServers) profile else null)

        return if (profile.proxyChainSettings() != null) {
            configRepository.buildChainConfig(profile, options)
        } else {
            profile.toXrayConfigJson(options)
        }
    }

    private val reserved = mutableSetOf<Int>()

    private fun freeRandomPort(): Int = LocalPortPicker.pickRandom(reserved).also { reserved += it }

    private fun buildCrossChainWrapper(profile: VpnProfile): String {
        val (inner, outer) = configRepository.crossChainMembers(profile)
        return buildCrossChainWrapper(inner, outer)
    }

    private fun buildCrossChainWrapper(rawInner: VpnProfile, rawOuter: VpnProfile): String {
        // A chained hop must dial through / be dialed through the
        // carrier. System IKEv2 cannot (it dials direct), so either
        // hop is forced onto sing-box, whose endpoint is an ordinary
        // outbound with a carrier detour. If the forced form is
        // unusable (certificate auth with only a KeyChain alias, no
        // PEM), fail closed instead of leaking direct.
        fun forced(profile: VpnProfile, role: String): VpnProfile {
            val runnable = profile.runnable()
            if (!runnable.isSystemIkev2) return runnable
            val settings = runnable.ikev2Settings()
            if (settings == null || !settings.copy(engine = Ikev2Engine.SING_BOX).isValid) {
                dev.vexa.vpn.core.LogBus.append(
                    "E/Chain: chained IKEv2 $role '${runnable.name}' cannot run on " +
                        "sing-box (certificate auth needs PEM material, not a system alias); " +
                        "refusing to dial direct outside the chain",
                )
                throw IllegalStateException(
                    "chained IKEv2 profile cannot run on sing-box; refusing direct system IKEv2",
                )
            }
            dev.vexa.vpn.core.LogBus.append(
                "I/Chain: chained IKEv2 $role '${runnable.name}' forced to sing-box " +
                    "so it rides the chain, not the direct system VPN",
            )
            return runnable.runnable(forceSingBoxIkev2 = true)
        }
        val inner = forced(rawInner, "exit")
        val outer = forced(rawOuter, "carrier")
        if (inner.isTor &&
            !dev.vexa.vpn.core.tor.TorConfigBuilder.supportsUpstreamProxy(
                settingsRepository.settings.value,
            )
        ) {
            throw dev.vexa.vpn.data.config.CrossChainUnsupportedException(
                dev.vexa.vpn.data.config.CrossChainUnsupportedException.DIALER, inner.name,
            )
        }
        // Engines with no upstream-proxy setting can only ever be
        // the carrier; canDialThroughProxy already keeps them out
        // of the picker, this guards hand-built/imported pairs.
        // MasterDNS/CottenDNS/dnstt and Rakhsh are in that set: their
        // cores dial resolvers / the peer direct. OpenConnect owns
        // the TUN and can be neither hop.
        if (!inner.canDialThroughProxy) {
            throw dev.vexa.vpn.data.config.CrossChainUnsupportedException(
                dev.vexa.vpn.data.config.CrossChainUnsupportedException.DIALER, inner.name,
            )
        }
        if (!outer.canCarryChain) {
            throw dev.vexa.vpn.data.config.CrossChainUnsupportedException(
                dev.vexa.vpn.data.config.CrossChainUnsupportedException.CARRIER, outer.name,
            )
        }
        return org.json.JSONObject().apply {
            put("innerKind", engineKindOf(inner))
            put("inner", engineConfigOf(inner, chainHop = true))
            // Hop names travel with the wrapper so a runtime failure
            // can say WHICH hop died, not just "chain failed".
            put("innerName", inner.name)
            put("outerName", outer.name)
            put("outerKind", engineKindOf(outer))

            put("outer", engineConfigOf(outer, carrier = true, chainHop = true))
        }.toString()
    }

    fun engineFront(
        enginePort: Int,
        onion: Boolean = false,
        udp: Boolean = false,
        egress: XrayJsonBuilder.EngineEgress? = null,
        engineAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials? = null,
    ): String {
        val settings = settingsRepository.settings.value
        return XrayJsonBuilder.buildEngineFront(
            XrayJsonBuilder.EngineFront(enginePort, onion, udp, egress, engineAuth),
            LocalProxy.SOCKS_PORT,
            settings.buildOptions(GeoAssetsRepository(appContext).allPresent()),
            settings.engineRemoteDns(),
        )
    }

    /**
     * LAN sharing binds only the Wi-Fi/hotspot addresses. With
     * none (mobile data only, Wi-Fi off) it stays closed instead
     * of opening on every interface.
     */
    private fun lanListenAddresses(settings: AppSettings): List<String> {
        if (!settings.proxySharing) return emptyList()
        val addresses = LanAddresses.ipv4()
        if (addresses.isEmpty()) {
            LogBus.append("W/LAN sharing is on but there is no Wi-Fi/hotspot address; the shared proxy stays closed")
        } else {
            LogBus.append("I/LAN sharing bound to Wi-Fi/hotspot only: ${addresses.joinToString()}")
        }
        return addresses
    }

    private fun AppSettings.buildOptions(
        geoReady: Boolean,
        carrier: Boolean = false,
        resolveFor: VpnProfile? = null,
    ): XrayJsonBuilder.BuildOptions {
        val rulesets = RoutingMigration.effectiveRulesets(this)
        val ruleOutbounds = configRepository.resolveRuleOutbounds(rulesets)
        val ruleGroups = if (carrier) emptyMap() else configRepository.resolveRuleGroups(rulesets, autoSelectExcludedCountries.toSet())
        val hosts = if (resolveFor != null && outboundDomainResolve != OutboundDomainResolve.DoNotResolve) {
            resolveServerHosts(physicalServersOf(resolveFor) + ruleOutbounds.values, preferIpv6)
        } else emptyMap()
        return toBuildOptions(
            geoAssetsAvailable = geoReady,
            geoCodes = if (geoReady) GeoCodeReader.readFor(GeoAssetsRepository(appContext).assetDir, rulesets) else null,
            carrier = carrier,
            ruleOutbounds = ruleOutbounds,
            ruleGroups = ruleGroups,
            resolvedServerHosts = hosts,
            networkType = NetworkKind.current(appContext),
            lanListenAddresses = lanListenAddresses(this),
        ).let {
            if (!carrier) it else it.copy(
                lan = null,
                appendHttpProxy = false,
                // A carrier only carries the inner hop's dial; split
                // decisions belong to the front/inner layer. User
                // routing must not be re-evaluated here: an explicit
                // direct rule matching the inner server's address
                // would dial around the carrier (chain leak), and a
                // per-config rule has no built outbound here, so it
                // would fail closed against traffic the front layer
                // already routed. Strip all of it, legacy bypass
                // included -- the carrier exits only via its proxy.
                rulesets = emptyList(),
                ruleOutbounds = emptyMap(),
                ruleGroups = emptyMap(),
                customProxyRules = emptyList(),
                customDirectRules = emptyList(),
                customBlockRules = emptyList(),
                bypassLan = false,
                bypassIran = false,
                blockAds = false,
            )
        }
    }

    private fun physicalServersOf(profile: VpnProfile): List<ServerConfig> {
        val server = when (profile.source) {
            is ProfileSource.ProxyChain -> profile.proxyChainSettings()?.firstOrNull()
                ?.let { configRepository.profile(it) }
                ?.linkServer
            else -> profile.linkServer
        }
        return listOfNotNull(server)
    }

    private fun resolveServerHosts(servers: Collection<ServerConfig>, preferIpv6: Boolean): Map<String, List<String>> {
        val hosts = servers.map { it.address.trim() }
            .filter { it.isNotEmpty() && !XrayJsonBuilder.isIpLiteral(it) }
            .distinct()
        if (hosts.isEmpty()) return emptyMap()
        val pool = Executors.newFixedThreadPool(hosts.size.coerceAtMost(4))
        return try {
            val pending = hosts.associateWith { host ->
                pool.submit(Callable { guardedLookup(host) })
            }
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RESOLVE_BUDGET_MS)
            pending.mapNotNull { (host, future) ->
                val left = (deadline - System.nanoTime()).coerceAtLeast(0)
                val addresses = runCatching { future.get(left, TimeUnit.NANOSECONDS) }.getOrNull()
                    ?: return@mapNotNull null
                orderAddresses(addresses, preferIpv6).takeIf { it.isNotEmpty() }?.let { host to it }
            }.toMap()
        } finally {
            pool.shutdownNow()
        }
    }

    private fun guardedLookup(host: String): List<InetAddress> {
        val found = InetAddress.getAllByName(host).toList()
        val clean = found.filterNot { dev.vexa.vpn.domain.config.DnsGuard.isPoisoned(it.hostAddress.orEmpty()) }
        if (clean.isNotEmpty() || found.isEmpty()) return clean
        dev.vexa.vpn.core.LogBus.append(
            "W/DNS: $host resolved to ${found.joinToString { it.hostAddress.orEmpty() }}, a filtering block page; asking DNS over HTTPS instead",
        )
        val real = kotlinx.coroutines.runBlocking { dev.vexa.vpn.domain.config.DnsGuard.lookup(host) }
        if (real == null) {
            dev.vexa.vpn.core.LogBus.append("W/DNS: no clean address for $host; the core resolves it on its own")
            return emptyList()
        }
        dev.vexa.vpn.core.LogBus.append("I/DNS: $host is $real by DNS over HTTPS")
        return listOf(InetAddress.getByName(real))
    }

    private fun orderAddresses(addresses: List<InetAddress>, preferIpv6: Boolean): List<String> {
        val v4 = addresses.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
        if (!preferIpv6) return v4.distinct()
        val v6 = addresses.filterIsInstance<Inet6Address>().mapNotNull { it.hostAddress?.substringBefore('%') }
        return (v6 + v4).distinct()
    }

    companion object {
        private const val RESOLVE_BUDGET_MS = 2_500L

        // Engine kind for Rakhsh profiles (VpnManager has no constant
        // for it yet; the string is the contract with VexaVpnService).
        const val KIND_RAKHSH = "rakhsh"

        val PROXY_ENGINES = setOf(
            VpnManager.KIND_PSIPHON,
            VpnManager.KIND_DNS_TUNNEL,
            VpnManager.KIND_MASTERDNS,
            VpnManager.KIND_TOR,
            VpnManager.KIND_SSH,
            VpnManager.KIND_AETHER,
            VpnManager.KIND_LANTERN,
            VpnManager.KIND_GEPH,
            VpnManager.KIND_FIREFOX,
            KIND_RAKHSH,
        )
    }
}
