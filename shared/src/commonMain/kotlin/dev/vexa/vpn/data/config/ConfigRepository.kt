package dev.vexa.vpn.data.config

import dev.vexa.vpn.core.LogBus
import dev.vexa.vpn.platform.AppInfo
import dev.vexa.vpn.platform.KeyValueStore
import dev.vexa.vpn.platform.currentTimeMillis
import dev.vexa.vpn.platform.HttpTextResponse
import dev.vexa.vpn.platform.httpGetResponse
import dev.vexa.vpn.platform.newId
import dev.vexa.vpn.crypto.AtRestSecret
import dev.vexa.vpn.domain.config.GephProfile
import dev.vexa.vpn.domain.config.FirefoxApi
import dev.vexa.vpn.domain.config.FirefoxError
import dev.vexa.vpn.domain.config.FirefoxException
import dev.vexa.vpn.domain.config.FirefoxProfile
import dev.vexa.vpn.domain.config.FirefoxStoredAuth
import dev.vexa.vpn.domain.config.AmneziaEndpoint
import dev.vexa.vpn.domain.config.AmneziaScanSettings
import dev.vexa.vpn.domain.config.AmneziaWarpIdentity
import dev.vexa.vpn.domain.config.AmneziaWarpStored
import dev.vexa.vpn.domain.config.AmneziaLink
import dev.vexa.vpn.domain.config.AutoMember
import dev.vexa.vpn.domain.config.AutoSelectNoMembersException
import dev.vexa.vpn.domain.config.AutoSelectBuild
import dev.vexa.vpn.domain.config.AutoSelectIds
import dev.vexa.vpn.domain.config.AutoSelectTuning
import dev.vexa.vpn.domain.config.RuleGroup
import dev.vexa.vpn.domain.config.VexaLink
import dev.vexa.vpn.domain.config.ConfigParser
import dev.vexa.vpn.domain.config.AwgConfig
import dev.vexa.vpn.domain.config.ShareLink
import dev.vexa.vpn.domain.config.CustomConfig
import dev.vexa.vpn.domain.config.ProfileSource
import dev.vexa.vpn.domain.config.OvpnConfig
import dev.vexa.vpn.domain.config.Protocol
import dev.vexa.vpn.domain.config.ServerConfig
import dev.vexa.vpn.domain.config.SsdLink
import dev.vexa.vpn.domain.config.SshLink
import dev.vexa.vpn.domain.config.SingBoxJson
import dev.vexa.vpn.domain.config.SingBoxLinks
import dev.vexa.vpn.domain.config.ServerIdentity
import dev.vexa.vpn.domain.config.ClashYaml
import dev.vexa.vpn.domain.config.ImportWarningSet
import dev.vexa.vpn.domain.config.ImportWarnings
import dev.vexa.vpn.domain.config.SingBoxOnlyServers
import dev.vexa.vpn.domain.config.SubscriptionPreset
import dev.vexa.vpn.domain.config.Subscription
import dev.vexa.vpn.domain.config.SubscriptionHeaders
import dev.vexa.vpn.domain.config.SubscriptionMeta
import dev.vexa.vpn.domain.config.Ikev2Profile
import dev.vexa.vpn.domain.config.ProtonApi
import dev.vexa.vpn.domain.config.ProtonError
import dev.vexa.vpn.domain.config.ProtonException
import dev.vexa.vpn.domain.config.ProtonStoredAuth
import dev.vexa.vpn.domain.config.SubscriptionParser
import dev.vexa.vpn.domain.config.WindscribeApi
import dev.vexa.vpn.domain.config.WindscribeError
import dev.vexa.vpn.domain.config.WindscribeException
import dev.vexa.vpn.domain.config.WindscribeSession
import dev.vexa.vpn.domain.config.toStoredJson
import dev.vexa.vpn.domain.config.windscribeSessionFromStoredJson
import dev.vexa.vpn.domain.config.SubscriptionSchedule
import dev.vexa.vpn.domain.config.ChainValidation
import dev.vexa.vpn.domain.config.ChainValidationException
import dev.vexa.vpn.domain.config.VpnProfile
import dev.vexa.vpn.domain.config.XrayJsonBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

class ProxyChainMemberMissingException(val missing: List<String>) :
    Exception("Proxy chain is missing ${missing.size} member(s): ${missing.joinToString(", ")}")

class CrossChainUnsupportedException(val reason: String, val engine: String) :
    Exception("Cross chain unsupported ($reason): $engine") {
    companion object {
        const val CARRIER = "carrier"
        const val DIALER = "dialer"
    }
}

class CrossChainUdpUnsupportedException(val protocol: String, val carrier: String) :
    Exception("$protocol needs UDP, which $carrier cannot relay")

private const val AMNEZIA_WARP_PENDING_KEY = "amnezia_warp_pending"

/**
 * Asks the user to confirm import warnings (insecure TLS, an
 * `http://` subscription download, raw-config leak risks).
 * Returns true to proceed. A null confirmer means nobody can be
 * asked (unattended auto-update): the import then fails closed
 * unless the user already confirmed that warning kind for that
 * subscription, which is recorded on the subscription itself.
 */
typealias ImportWarningConfirmer = suspend (ImportWarningSet) -> Boolean

class ConfigRepository(private val store: KeyValueStore) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }
    private val prettyJson = Json { prettyPrint = true }

    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val profileWrites = Channel<List<VpnProfile>>(Channel.CONFLATED)
    private val subscriptionWrites = Channel<List<Subscription>>(Channel.CONFLATED)

    init {
        // A failed sealed write (Keystore error, write-guarded
        // unreadable blob) must surface, never vanish: the in-memory
        // list stays authoritative this run, the previous sealed
        // value stays on disk, and the next change retries.
        writer.launch {
            for (snapshot in profileWrites) {
                runCatching { store.putString(KEY_PROFILES, json.encodeToString(snapshot)) }
                    .onFailure {
                        dev.vexa.vpn.crypto.SealAlerts.report(
                            dev.vexa.vpn.crypto.SealFailureKind.Write, KEY_PROFILES,
                        )
                        LogBus.append("E/Servers could not save servers sealed: ${it.message}")
                    }
            }
        }
        writer.launch {
            for (snapshot in subscriptionWrites) {
                runCatching { store.putString(KEY_SUBS, json.encodeToString(snapshot)) }
                    .onFailure {
                        dev.vexa.vpn.crypto.SealAlerts.report(
                            dev.vexa.vpn.crypto.SealFailureKind.Write, KEY_SUBS,
                        )
                        LogBus.append("E/Servers could not save subscriptions sealed: ${it.message}")
                    }
            }
        }
    }

    // Set by loadProfiles/loadSubscriptions when the removed-engine
    // migration dropped something, so a dangling active id left by
    // that migration (and only that) is repaired below.
    private var droppedRemovedOnLoad = false

    private val _profiles = MutableStateFlow(loadProfiles())
    val profiles: StateFlow<List<VpnProfile>> = _profiles.asStateFlow()

    private val _subscriptions = MutableStateFlow(loadSubscriptions())
    val subscriptions: StateFlow<List<Subscription>> = _subscriptions.asStateFlow()

    private val _activeId = MutableStateFlow(store.getString(KEY_ACTIVE))
    val activeId: StateFlow<String?> = _activeId.asStateFlow()

    init {
        // The active server may have been a removed-engine profile
        // (or its auto-select group): fall back like remove() does
        // instead of leaving a dangling active id.
        val active = _activeId.value
        if (droppedRemovedOnLoad && active != null && profile(active) == null) {
            setActive(_profiles.value.firstOrNull()?.id)
        }
    }

    fun activeProfile(): VpnProfile? = _activeId.value?.let { profile(it) }

    fun profile(id: String): VpnProfile? =
        _profiles.value.firstOrNull { it.id == id } ?: autoSelectProfile(id)

    private fun activeExists(): Boolean = _activeId.value?.let { profile(it) } != null

    fun importText(text: String, subscriptionId: String = ""): Result<Int> = runCatching {
        val trimmed = text.trim()
        require(trimmed.isNotEmpty()) { "empty" }

        val sshLines = trimmed.lines().map { it.trim() }.filter { SshLink.isSshLink(it) }
        if (sshLines.isNotEmpty()) {
            var added = 0
            sshLines.forEach { line ->
                SshLink.parse(line)?.let { (nm, prof) -> addSsh(prof, nm); added++ }
            }
            if (added > 0) return@runCatching added
            throw IllegalArgumentException("no usable ssh:// config found")
        }

        if (VexaLink.isVexaLink(trimmed)) return@runCatching importVexaLink(trimmed)


        if (SsdLink.isSsdLink(trimmed)) {
            val links = SsdLink.parse(trimmed)
            require(links.isNotEmpty()) { "no servers in this ssd:// subscription" }
            return@runCatching importText(links.joinToString("\n"), subscriptionId).getOrThrow()
        }

        if (AmneziaLink.isAmneziaLink(trimmed) || AmneziaLink.isAmneziaJson(trimmed) ||
            AmneziaLink.isAmneziaBlob(trimmed)
        ) {
            when (val payload = AmneziaLink.parse(trimmed)) {
                is AmneziaLink.Payload.Configs -> {
                    var added = 0
                    var lastError: Throwable? = null
                    payload.items.forEach { item ->

                        importText(item.text, subscriptionId)
                            .onSuccess { added += it }
                            .onFailure { lastError = it }
                    }
                    if (added == 0) {
                        throw IllegalArgumentException(
                            lastError?.message?.takeIf { it.isNotBlank() } ?: "unsupported vpn:// config",
                        )
                    }
                    return@runCatching added
                }

                AmneziaLink.Payload.Backup -> throw AmneziaLink.UnsupportedException(
                    AmneziaLink.Reason.Backup,
                    "this is an Amnezia backup - restore it, don't import it",
                )
                AmneziaLink.Payload.Subscription -> throw AmneziaLink.UnsupportedException(
                    AmneziaLink.Reason.Subscription,
                    "Amnezia Free/Premium subscriptions need Amnezia's own servers",
                )
                is AmneziaLink.Payload.Unusable -> throw AmneziaLink.UnsupportedException(
                    AmneziaLink.Reason.NoRunnableContainer,
                    "no runnable protocol in this Amnezia config (${payload.reason})",
                )
                AmneziaLink.Payload.Unsupported ->
                    throw IllegalArgumentException("unsupported vpn:// config")
            }
        }

        if (OvpnConfig.looksLikeOvpn(trimmed)) {
            addOvpn(trimmed, subscriptionId = subscriptionId).getOrThrow()
            return@runCatching 1
        }

        if (ConfigParser.looksLikeWireguardConf(trimmed)) {
            val link = ShareLink.build(ConfigParser.parseWireguardConf(trimmed))
            return@runCatching importText(link, subscriptionId).getOrThrow()
        }

        if (ClashYaml.looksLike(trimmed)) {
            val items = ClashYaml.parse(trimmed)
            if (items.isEmpty()) throw IllegalArgumentException("no supported proxies in this Clash config")
            return@runCatching importClash(items, subscriptionId)
        }

        val bodies = buildList {
            runCatching { ConfigParser.decodeBase64Utf8(trimmed) }
                .getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { add(it) }
            add(trimmed)
        }.distinct()

        bodies.forEach { body ->

            importSingBoxJson(body, subscriptionId)?.let { return@runCatching it }
        }

        bodies.forEach { body ->
            val custom = importCustomJson(body, subscriptionId)
            if (custom > 0) return@runCatching custom
        }

        val links = bodies.map { SubscriptionParser.extractLinks(it) }
            .firstOrNull { it.isNotEmpty() }
            ?: throw IllegalArgumentException("no supported links found")

        val current = _profiles.value
        val fresh = mutableListOf<VpnProfile>()
        var duplicates = 0
        val preset = presetFor(subscriptionId)
        links.map { preset?.apply(it) ?: it }.forEach { link ->
            runCatching {
                VpnProfile.fromAnyLink(
                    link = link,
                    id = newId(),
                    addedAt = currentTimeMillis(),
                    subscriptionId = subscriptionId,
                )
            }.onSuccess { profile ->
                val duplicate = (current + fresh).any {
                    it.rawPayload() == link && it.subscriptionId == subscriptionId
                }
                if (duplicate) duplicates++ else fresh += profile
            }
        }

        lastImportDuplicates = duplicates

        _profiles.value =
            if (subscriptionId.isBlank()) fresh + current else current + fresh
        persistProfiles()
        if (_activeId.value == null) setActive(_profiles.value.firstOrNull()?.id)
        fresh.size
    }

    private var lastImportDuplicates: Int = 0

    private fun presetFor(subscriptionId: String): SubscriptionPreset? = subscriptionId.takeIf { it.isNotBlank() }
        ?.let { id -> _subscriptions.value.firstOrNull { it.id == id.removePrefix(STAGING).removePrefix(EXTRA) }?.preset }
        ?.takeUnless { it.isEmpty }

    private fun importClash(items: List<ClashYaml.Item>, subscriptionId: String): Int {
        val current = _profiles.value
        val fresh = mutableListOf<VpnProfile>()
        var duplicates = 0
        val preset = presetFor(subscriptionId)
        items.forEach { item ->
            runCatching {
                when (item) {
                    is ClashYaml.Link -> VpnProfile.fromAnyLink(
                        link = preset?.apply(item.link) ?: item.link,
                        id = newId(),
                        addedAt = currentTimeMillis(),
                        subscriptionId = subscriptionId,
                    )
                    is ClashYaml.SingBox -> VpnProfile.fromSingBox(
                        server = SingBoxJson.servers(item.fragment).first(),
                        id = newId(),
                        addedAt = currentTimeMillis(),
                        subscriptionId = subscriptionId,
                        name = item.name,
                    )
                }
            }.onSuccess { profile ->
                val payload = profile.rawPayload()
                val duplicate = (current + fresh).any { it.subscriptionId == subscriptionId && it.rawPayload() == payload }
                if (duplicate) duplicates++ else fresh += profile
            }
        }
        lastImportDuplicates = duplicates
        if (fresh.isEmpty()) {
            if (duplicates > 0) return 0
            throw IllegalArgumentException("no supported proxies in this Clash config")
        }
        _profiles.value = if (subscriptionId.isBlank()) fresh + current else current + fresh
        persistProfiles()
        if (_activeId.value == null) setActive(_profiles.value.firstOrNull()?.id)
        return fresh.size
    }

    private fun importSingBoxJson(body: String, subscriptionId: String): Int? {
        val shape = SingBoxJson.shapeOf(body)
        if (shape == SingBoxJson.Shape.None) return null
        if (shape == SingBoxJson.Shape.FullConfig && subscriptionId.isBlank()) {
            addSingBoxConfig(body).getOrThrow()
            return 1
        }
        val servers = SingBoxJson.servers(body)
        if (servers.isEmpty()) throw IllegalArgumentException("no sing-box servers found")
        val current = _profiles.value
        val fresh = mutableListOf<VpnProfile>()
        var duplicates = 0
        servers.forEach { server ->
            val profile = VpnProfile.fromSingBox(
                server = server,
                id = newId(),
                addedAt = currentTimeMillis(),
                subscriptionId = subscriptionId,
            )
            val duplicate = (current + fresh).any {
                it.subscriptionId == subscriptionId && (it.source as? ProfileSource.SingBox)?.json == server.fragment
            }
            if (duplicate) duplicates++ else fresh += profile
        }
        lastImportDuplicates = duplicates
        _profiles.value = if (subscriptionId.isBlank()) fresh + current else current + fresh
        persistProfiles()
        if (_activeId.value == null) setActive(_profiles.value.firstOrNull()?.id)
        return fresh.size
    }

    fun addOvpn(
        text: String,
        name: String? = null,
        username: String? = null,
        password: String? = null,
        subscriptionId: String = "",
    ): Result<VpnProfile> = runCatching {
        val fragment = OvpnConfig.toSingBoxFragment(text, name = name, username = username, password = password)
        val server = SingBoxJson.servers(fragment).firstOrNull()
            ?: throw IllegalArgumentException("no OpenVPN server in the profile")
        val profile = VpnProfile.fromSingBox(
            server = server,
            id = newId(),
            addedAt = currentTimeMillis(),
            subscriptionId = subscriptionId,
            name = name,
        )
        profile.toXrayConfigJson()
        _profiles.value =
            if (subscriptionId.isBlank()) listOf(profile) + _profiles.value else _profiles.value + profile
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        profile
    }

    fun addSingBoxConfig(json: String, name: String? = null, subscriptionId: String = ""): Result<VpnProfile> = runCatching {
        require(SingBoxJson.shapeOf(json) != SingBoxJson.Shape.None) { "not a sing-box config" }
        val profile = VpnProfile.fromSingBoxConfig(
            json = json,
            id = newId(),
            addedAt = currentTimeMillis(),
            name = name,
            subscriptionId = subscriptionId,
        )
        _profiles.value = if (subscriptionId.isBlank()) listOf(profile) + _profiles.value else _profiles.value + profile
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        profile
    }

    fun updateSingBox(id: String, json: String): Result<VpnProfile> = runCatching {
        val existing = profile(id) ?: throw IllegalArgumentException("unknown profile")
        val rebuilt = when (existing.source) {
            is ProfileSource.SingBox -> {
                val server = SingBoxJson.servers(json).firstOrNull()
                    ?: throw IllegalArgumentException("no sing-box server in the JSON")
                VpnProfile.fromSingBox(server, existing.id, existing.addedAt, existing.subscriptionId, existing.name)
            }
            is ProfileSource.SingBoxConfig -> {
                require(SingBoxJson.shapeOf(json) != SingBoxJson.Shape.None) { "not a sing-box config" }
                VpnProfile.fromSingBoxConfig(json, existing.id, existing.addedAt, existing.name, existing.subscriptionId)
            }
            else -> throw IllegalArgumentException("not a sing-box profile")
        }.copy(lastPingMs = existing.lastPingMs, countryCode = existing.countryCode)
        _profiles.value = _profiles.value.map { if (it.id == id) rebuilt else it }
        persistProfiles()
        rebuilt
    }

    private fun importCustomJson(body: String, subscriptionId: String): Int {
        if (!CustomConfig.looksLikeCustomJson(body)) return 0

        val clean = dev.vexa.vpn.domain.config.Jsonc.strip(body)
        val element = runCatching { lenientJson.parseToJsonElement(clean) }.getOrNull() ?: return 0

        val objects: List<JsonObject> = when (element) {
            is JsonArray -> element.mapNotNull { it as? JsonObject }
            is JsonObject -> listOf(element)
            else -> emptyList()
        }
        if (objects.isEmpty()) return 0

        var added = 0
        objects.forEach { obj ->
            val raw = prettyJson.encodeToString(JsonObject.serializer(), obj)
            runCatching { addRawJson(raw, subscriptionId = subscriptionId).getOrThrow() }
                .onSuccess { added++ }
        }
        return added
    }

    fun addRawJson(
        rawJson: String,
        name: String? = null,
        subscriptionId: String = "",
    ): Result<VpnProfile> = runCatching {
        val profile = VpnProfile.fromRawJson(
            rawJson = rawJson,
            id = newId(),
            addedAt = currentTimeMillis(),
            fallbackName = name,
            subscriptionId = subscriptionId,
        )

        profile.toXrayConfigJson()

        _profiles.value =
            if (subscriptionId.isBlank()) listOf(profile) + _profiles.value
            else _profiles.value + profile
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        profile
    }

    fun updateRawJson(id: String, rawJson: String): Result<VpnProfile> = runCatching {
        val existing = profile(id) ?: throw IllegalArgumentException("unknown profile")
        val rebuilt = VpnProfile.fromRawJson(
            rawJson = rawJson,
            id = existing.id,
            addedAt = existing.addedAt,
            fallbackName = existing.name,
            subscriptionId = existing.subscriptionId,
        ).copy(lastPingMs = existing.lastPingMs, countryCode = existing.countryCode)
        rebuilt.toXrayConfigJson()
        _profiles.value = _profiles.value.map { if (it.id == id) rebuilt else it }
        persistProfiles()
        rebuilt
    }

    private fun carryOver(existing: VpnProfile?, built: VpnProfile): VpnProfile =
        if (existing == null) built else built.copy(
            subscriptionId = existing.subscriptionId,
            lastPingMs = existing.lastPingMs,
            countryCode = existing.countryCode,
            bytesDown = existing.bytesDown,
            bytesUp = existing.bytesUp,
        )

    fun addPsiphon(
        settings: dev.vexa.vpn.domain.config.PsiphonProfile,
        name: String,
        id: String? = null,
    ): VpnProfile {
        val existing = id?.let { profile(it) }
        val profile = VpnProfile.fromPsiphon(
            settings = settings,
            id = existing?.id ?: newId(),
            addedAt = existing?.addedAt ?: currentTimeMillis(),
            name = name,
        ).let { carryOver(existing, it) }
        _profiles.value = if (existing != null) {
            _profiles.value.map { if (it.id == profile.id) profile else it }
        } else {
            listOf(profile) + _profiles.value
        }
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        return profile
    }

    fun addDnsTunnel(
        settings: dev.vexa.vpn.domain.config.DnsTunnelProfile,
        name: String,
        id: String? = null,
    ): VpnProfile {
        val existing = id?.let { profile(it) }
        val profile = VpnProfile.fromDnsTunnel(
            settings = settings,
            id = existing?.id ?: newId(),
            addedAt = existing?.addedAt ?: currentTimeMillis(),
            name = name,
        ).let { carryOver(existing, it) }
        _profiles.value = if (existing != null) {
            _profiles.value.map { if (it.id == profile.id) profile else it }
        } else {
            listOf(profile) + _profiles.value
        }
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        return profile
    }

    fun addMasterDns(
        settings: dev.vexa.vpn.domain.config.MasterDnsProfile,
        name: String,
        id: String? = null,
    ): VpnProfile {
        val existing = id?.let { profile(it) }
        val profile = VpnProfile.fromMasterDns(
            settings = settings,
            id = existing?.id ?: newId(),
            addedAt = existing?.addedAt ?: currentTimeMillis(),
            name = name,
        ).let { carryOver(existing, it) }
        _profiles.value = if (existing != null) {
            _profiles.value.map { if (it.id == profile.id) profile else it }
        } else {
            listOf(profile) + _profiles.value
        }
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        return profile
    }

    fun addAether(
        settings: dev.vexa.vpn.domain.config.AetherProfile,
        name: String,
        id: String? = null,
    ): VpnProfile {
        val existing = id?.let { profile(it) }
        val profile = VpnProfile.fromAether(
            settings = settings.normalized(),
            id = existing?.id ?: newId(),
            addedAt = existing?.addedAt ?: currentTimeMillis(),
            name = name,
            subscriptionId = existing?.subscriptionId.orEmpty(),
        ).let { carryOver(existing, it) }
        _profiles.value = if (existing != null) {
            _profiles.value.map { if (it.id == profile.id) profile else it }
        } else {
            listOf(profile) + _profiles.value
        }
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        return profile
    }

    fun addOpenConnect(
        settings: dev.vexa.vpn.domain.config.OpenConnectProfile,
        name: String,
        id: String? = null,
    ): VpnProfile {
        val existing = id?.let { profile(it) }
        val profile = VpnProfile.fromOpenConnect(
            settings = settings,
            id = existing?.id ?: newId(),
            addedAt = existing?.addedAt ?: currentTimeMillis(),
            name = name,
        ).let { carryOver(existing, it) }
        _profiles.value = if (existing != null) {
            _profiles.value.map { if (it.id == profile.id) profile else it }
        } else {
            listOf(profile) + _profiles.value
        }
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        return profile
    }

    fun rememberOpenConnectCert(id: String, pin: String): Boolean {
        val target = profile(id) ?: return false
        val settings = target.openConnectSettings() ?: return false
        if (pin.isBlank() || settings.serverCertSha256 == pin) return false
        addOpenConnect(settings.copy(serverCertSha256 = pin), target.name, target.id)
        return true
    }

    fun addIkev2(
        settings: dev.vexa.vpn.domain.config.Ikev2Profile,
        name: String,
        id: String? = null,
    ): VpnProfile {
        val existing = id?.let { profile(it) }
        val profile = VpnProfile.fromIkev2(
            settings = settings.migratedSecrets(),
            id = existing?.id ?: newId(),
            addedAt = existing?.addedAt ?: currentTimeMillis(),
            name = name,
        ).let { carryOver(existing, it) }
        _profiles.value = if (existing != null) {
            _profiles.value.map { if (it.id == profile.id) profile else it }
        } else {
            listOf(profile) + _profiles.value
        }
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        return profile
    }

    fun addProxyChain(memberIds: List<String>, name: String, id: String? = null): VpnProfile {
        // Reject loops / repeated hops / unusable members at save
        // time (import, restore, hand-built pairs), not only when
        // the chain is later connected. Missing members stay
        // saveable: the member may be re-imported later, and the
        // connect path reports them by name.
        ChainValidation.validateProxyChain(
            memberIds, _profiles.value.associateBy { it.id },
            selfId = id, chainName = name,
        )?.let { throw ChainValidationException(it) }
        val existing = id?.let { profile(it) }
        val profile = VpnProfile.fromProxyChain(
            memberIds = memberIds,
            id = existing?.id ?: newId(),
            addedAt = existing?.addedAt ?: currentTimeMillis(),
            name = name,
        ).let { built ->

            if (existing == null) built else built.copy(
                lastPingMs = existing.lastPingMs,
                countryCode = existing.countryCode,
                bytesDown = existing.bytesDown,
                bytesUp = existing.bytesUp,
                subscriptionId = existing.subscriptionId,
            )
        }
        _profiles.value = if (existing != null) {
            _profiles.value.map { if (it.id == profile.id) profile else it }
        } else {
            listOf(profile) + _profiles.value
        }
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        return profile
    }

    fun addCrossChain(
        innerId: String,
        outerId: String,
        name: String,
        id: String? = null,
    ): VpnProfile {
        val byId = _profiles.value.associateBy { it.id }
        val innerProfile = byId[innerId]
        val outerProfile = byId[outerId]
        if (innerProfile != null && outerProfile != null) {
            ChainValidation.validateCrossChain(innerProfile, outerProfile, byId, selfId = id)
                ?.let { throw ChainValidationException(it) }
        }
        val existing = id?.let { profile(it) }
        val profile = VpnProfile.fromCrossChain(
            innerId = innerId,
            outerId = outerId,
            id = existing?.id ?: newId(),
            addedAt = existing?.addedAt ?: currentTimeMillis(),
            name = name,
            innerName = profile(innerId)?.name.orEmpty(),
            outerName = profile(outerId)?.name.orEmpty(),
        ).let { built ->
            if (existing == null) built else built.copy(
                lastPingMs = existing.lastPingMs,
                countryCode = existing.countryCode,
                bytesDown = existing.bytesDown,
                bytesUp = existing.bytesUp,
                subscriptionId = existing.subscriptionId,
            )
        }
        _profiles.value = if (existing != null) {
            _profiles.value.map { if (it.id == profile.id) profile else it }
        } else {
            listOf(profile) + _profiles.value
        }
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        return profile
    }

    sealed interface AetherShape {
        data object Alone : AetherShape
        data class Replaced(val profile: VpnProfile) : AetherShape
        data class Chained(val inner: VpnProfile, val outer: VpnProfile) : AetherShape
    }

    /**
     * Whether this tunnel carries its own over-Aether switch (Psiphon /
     * Tor today). Windscribe's note-meta mode is checked separately in
     * [aetherShape]; a future tunnel kind adds its branch here.
     */
    private fun runsOverAether(profile: VpnProfile): Boolean = when (val src = profile.source) {
        // Section switch counts too: if the stored profile flag
        // lags it (backup restore, import after toggling), the
        // tunnel still rides Aether instead of leaking direct.
        is ProfileSource.Psiphon -> src.settings.overAether ||
            dev.vexa.vpn.domain.model.AetherRoutingState.enabled(
                dev.vexa.vpn.domain.model.AetherRouteTarget.Psiphon,
            )
        is ProfileSource.Tor -> src.overAether ||
            dev.vexa.vpn.domain.model.AetherRoutingState.enabled(
                dev.vexa.vpn.domain.model.AetherRouteTarget.Tor,
            )
        // Geph deliberately has no branch: no upstream-proxy setting.
        else -> false
    }

    /** Existing Aether profiles, in list order, for the over-Aether picker. */
    fun aetherProfiles(): List<VpnProfile> = _profiles.value.filter { it.isAether }

    /** The Aether carrier id the user picked for [profile], if any. */
    private fun chosenAetherId(profile: VpnProfile): String = when (val src = profile.source) {
        is ProfileSource.Psiphon -> src.settings.aetherProfileId
        is ProfileSource.Tor -> src.aetherProfileId
        else -> _subscriptions.value.firstOrNull { it.id == profile.subscriptionId }
            ?.aetherProfileId.orEmpty()
    }

    /**
     * The Aether carrier for an over-Aether tunnel: the Aether profile
     * the user picked in the sheet when it still exists, otherwise the
     * first existing Aether profile, otherwise a synthetic MASQUE over
     * HTTP/3 default that is NOT added to the profiles list. (The old
     * synthetic default was plain WireGuard protocol, not MASQUE/H3.)
     */
    private fun aetherCarrierFor(profile: VpnProfile, syntheticId: String): VpnProfile {
        val candidates = _profiles.value.filter { it.isAether && it.id != profile.id }
        val chosen = chosenAetherId(profile)
        // Automatic failover: after a chained session fails into
        // the kill-switch hold, retries rotate to the next carrier
        // instead of hammering the dead one (never direct).
        val index = dev.vexa.vpn.domain.model.RouteFailover.carrierIndex(
            chosenIndex = candidates.indexOfFirst { it.id == chosen },
            candidateCount = candidates.size,
            attempt = dev.vexa.vpn.domain.model.RouteFailoverState.carrierAttempt,
        )
        return candidates.getOrNull(index)
            ?: VpnProfile.fromAether(
                settings = dev.vexa.vpn.domain.config.AetherProfile(
                    protocol = dev.vexa.vpn.domain.config.Aether.PROTOCOL_MASQUE,
                    transport = dev.vexa.vpn.domain.config.Aether.TRANSPORT_H3,
                ).normalized(),
                id = syntheticId,
                addedAt = profile.addedAt,
                name = "Aether",
            )
    }

    /**
     * The unified route decision: [plan] is what connect, ping
     * and the servers UI all read; [shape] is the connect-time
     * form of the same decision, [error] the exception connect
     * throws for a Blocked hop. One computation, three readers,
     * so they cannot disagree.
     */
    private data class RouteDecision(
        val plan: dev.vexa.vpn.domain.model.RoutePlan,
        val shape: AetherShape,
        val error: Throwable? = null,
    )

    private fun directRuleOf(
        settings: dev.vexa.vpn.domain.model.AppSettings?,
    ): Boolean = settings?.let {
        dev.vexa.vpn.domain.config.RoutingMigration.effectiveRulesets(it)
            .any { rule ->
                rule.enabled &&
                    dev.vexa.vpn.domain.config.SplitTunnelGuard
                        .isExplicitDirect(rule.outboundTag)
            }
    } ?: false

    /**
     * The [dev.vexa.vpn.domain.model.RoutePlan] for [profile]:
     * each hop Direct / Carrier / Blocked with its reason.
     * Never throws; a Blocked hop is the fail-closed answer
     * connect and ping both honour.
     */
    fun routePlan(
        profile: VpnProfile,
        settings: dev.vexa.vpn.domain.model.AppSettings? = null,
    ): dev.vexa.vpn.domain.model.RoutePlan =
        routeDecision(profile, settings).plan

    private fun routeDecision(
        profile: VpnProfile,
        settings: dev.vexa.vpn.domain.model.AppSettings? = null,
    ): RouteDecision {
        val directRule = directRuleOf(settings)
        fun hop(
            p: VpnProfile,
            mode: dev.vexa.vpn.domain.model.RoutePlan.Mode,
            reason: dev.vexa.vpn.domain.model.RoutePlan.Reason,
            carrierName: String? = null,
        ) = dev.vexa.vpn.domain.model.RoutePlan.Hop(p.id, p.name, mode, reason, carrierName)

        fun blocked(
            p: VpnProfile,
            reason: dev.vexa.vpn.domain.model.RoutePlan.Reason,
            error: Throwable,
            overAether: Boolean = false,
        ) = RouteDecision(
            dev.vexa.vpn.domain.model.RoutePlan(
                hops = listOf(
                    hop(p, dev.vexa.vpn.domain.model.RoutePlan.Mode.Blocked, reason),
                ),
                directRule = directRule,
                overAetherSelected = overAether,
            ),
            AetherShape.Alone,
            error,
        )

        fun chained(
            inner: VpnProfile,
            outer: VpnProfile,
            reason: dev.vexa.vpn.domain.model.RoutePlan.Reason,
        ) = RouteDecision(
            dev.vexa.vpn.domain.model.RoutePlan(
                hops = listOf(
                    hop(outer, dev.vexa.vpn.domain.model.RoutePlan.Mode.Direct, reason),
                    hop(
                        inner,
                        dev.vexa.vpn.domain.model.RoutePlan.Mode.Carrier,
                        reason,
                        carrierName = outer.name,
                    ),
                ),
                directRule = directRule,
                overAetherSelected = true,
            ),
            AetherShape.Chained(inner = inner, outer = outer),
        )

        // Hand-built cross-chain: outer direct, inner through it.
        // Section switches do not wrap it; missing/invalid members
        // block instead of dialing direct.
        if (profile.isCrossChain) {
            val (inner, outer) = try {
                crossChainMembers(profile)
            } catch (e: ProxyChainMemberMissingException) {
                return blocked(
                    profile,
                    dev.vexa.vpn.domain.model.RoutePlan.Reason.MissingMember, e,
                )
            } catch (e: CrossChainUnsupportedException) {
                return blocked(
                    profile,
                    if (e.reason == CrossChainUnsupportedException.CARRIER) {
                        dev.vexa.vpn.domain.model.RoutePlan.Reason.CarrierCannotCarry
                    } else {
                        dev.vexa.vpn.domain.model.RoutePlan.Reason.CannotDialThroughCarrier
                    },
                    e,
                )
            } catch (e: CrossChainUdpUnsupportedException) {
                return blocked(
                    profile,
                    dev.vexa.vpn.domain.model.RoutePlan.Reason.UdpUnsupported, e,
                )
            } catch (e: ChainValidationException) {
                return blocked(
                    profile,
                    dev.vexa.vpn.domain.model.RoutePlan.Reason.InvalidChain, e,
                )
            }
            val reason = dev.vexa.vpn.domain.model.RoutePlan.Reason.ExplicitCrossChain
            return RouteDecision(
                dev.vexa.vpn.domain.model.RoutePlan(
                    hops = listOf(
                        hop(outer, dev.vexa.vpn.domain.model.RoutePlan.Mode.Direct, reason),
                        hop(
                            inner,
                            dev.vexa.vpn.domain.model.RoutePlan.Mode.Carrier,
                            reason,
                            carrierName = outer.name,
                        ),
                    ),
                    directRule = directRule,
                ),
                AetherShape.Alone,
            )
        }

        // Hand-built proxy chain: first hop direct, each later
        // hop through the previous one — labeled explicit, so a
        // section switch never silently wraps (or is mistaken
        // for wrapping) a manual chain.
        if (profile.isProxyChain) {
            val ids = profile.proxyChainSettings().orEmpty()
            ChainValidation.validateProxyChain(
                ids, _profiles.value.associateBy { it.id },
                selfId = profile.id, chainName = profile.name,
            )?.let { problem ->
                return blocked(
                    profile,
                    dev.vexa.vpn.domain.model.RoutePlan.Reason.InvalidChain,
                    ChainValidationException(problem),
                )
            }
            val members = ids.map { profile(it) }
            if (members.any { it == null }) {
                val missing = ids.filter { profile(it) == null }
                    .map { it.take(8) }
                return blocked(
                    profile,
                    dev.vexa.vpn.domain.model.RoutePlan.Reason.MissingMember,
                    ProxyChainMemberMissingException(missing),
                )
            }
            val reason = dev.vexa.vpn.domain.model.RoutePlan.Reason.ExplicitManualChain
            val hops = members.filterNotNull().mapIndexed { index, member ->
                if (index == 0) {
                    hop(member, dev.vexa.vpn.domain.model.RoutePlan.Mode.Direct, reason)
                } else {
                    hop(
                        member,
                        dev.vexa.vpn.domain.model.RoutePlan.Mode.Carrier,
                        reason,
                        carrierName = members[index - 1]?.name,
                    )
                }
            }
            return RouteDecision(
                dev.vexa.vpn.domain.model.RoutePlan(
                    hops = hops.ifEmpty {
                        listOf(
                            hop(
                                profile,
                                dev.vexa.vpn.domain.model.RoutePlan.Mode.Blocked,
                                dev.vexa.vpn.domain.model.RoutePlan.Reason.MissingMember,
                            ),
                        )
                    },
                    directRule = directRule,
                ),
                AetherShape.Alone,
            )
        }

        // Psiphon / Tor over-Aether: the switch lives inside the
        // tunnel profile itself, wrapped here internally; the
        // list never shows a chain config.
        if (runsOverAether(profile)) {
            val outer = aetherCarrierFor(profile, syntheticId = "over-aether-carrier")
            if (!outer.canCarryChain) {
                return blocked(
                    profile,
                    dev.vexa.vpn.domain.model.RoutePlan.Reason.CarrierCannotCarry,
                    CrossChainUnsupportedException(
                        CrossChainUnsupportedException.CARRIER, outer.name,
                    ),
                    overAether = true,
                )
            }
            if (!profile.canDialThroughProxy) {
                return blocked(
                    profile,
                    dev.vexa.vpn.domain.model.RoutePlan.Reason.CannotDialThroughCarrier,
                    CrossChainUnsupportedException(
                        CrossChainUnsupportedException.DIALER, profile.name,
                    ),
                    overAether = true,
                )
            }
            udpMismatch(profile, outer)?.let { error ->
                return blocked(
                    profile,
                    dev.vexa.vpn.domain.model.RoutePlan.Reason.UdpUnsupported,
                    error,
                    overAether = true,
                )
            }
            return chained(
                profile, outer,
                dev.vexa.vpn.domain.model.RoutePlan.Reason.OverAetherProfile,
            )
        }

        // Windscribe / Proton over-Aether via note meta, wrapped
        // internally like the tunnel switches above.
        val windscribe = dev.vexa.vpn.domain.config.WindscribeMeta.parse(profile.note)
        val protonOverAether = dev.vexa.vpn.domain.config.ProtonMeta.parse(profile.note)?.second == true
        if (((windscribe != null && windscribe.overAether) || protonOverAether) &&
            !profile.isAether
        ) {
            val outer = aetherCarrierFor(profile, syntheticId = "windscribe-aether-carrier")
            return chained(
                profile, outer,
                dev.vexa.vpn.domain.model.RoutePlan.Reason.OverAetherAccount,
            )
        }

        // Setup-page section switch (OVER AETHER): a profile whose
        // subscription belongs to a section that runs over Aether
        // is chained inside the carrier at connect time, whatever
        // its stored mode says. Amnezia has no section: it is
        // WARP-like itself and runs its own path. Fail-closed: a
        // profile that cannot dial through a proxy refuses the
        // connection instead of leaking direct. An auto-select
        // wrapper of the section DOES chain: its member outbounds
        // are patched onto the carrier by withCarrierProxy.
        // Global Auto (no subscription) chains whenever any
        // account section is on — Psiphon/Tor-only switches do
        // not drag it (see aetherSectionOf) — and the whole group
        // rides, members from plain sections included.
        val section = aetherSectionOf(profile)
        val globalAuto = profile.isAutoSelect && profile.subscriptionId.isBlank()
        if (section != null &&
            dev.vexa.vpn.domain.model.AetherRoutingState.enabled(section) &&
            !profile.isAether
        ) {
            val outer = aetherCarrierFor(profile, syntheticId = "section-aether-carrier")
            if (!outer.canCarryChain) {
                return blocked(
                    profile,
                    dev.vexa.vpn.domain.model.RoutePlan.Reason.CarrierCannotCarry,
                    CrossChainUnsupportedException(
                        CrossChainUnsupportedException.CARRIER, outer.name,
                    ),
                    overAether = true,
                )
            }
            if (!profile.canDialThroughProxy && !profile.isAutoSelect) {
                return blocked(
                    profile,
                    dev.vexa.vpn.domain.model.RoutePlan.Reason.CannotDialThroughCarrier,
                    CrossChainUnsupportedException(
                        CrossChainUnsupportedException.DIALER, profile.name,
                    ),
                    overAether = true,
                )
            }
            udpMismatch(profile, outer)?.let { error ->
                return blocked(
                    profile,
                    dev.vexa.vpn.domain.model.RoutePlan.Reason.UdpUnsupported,
                    error,
                    overAether = true,
                )
            }
            return chained(
                profile, outer,
                if (globalAuto) {
                    dev.vexa.vpn.domain.model.RoutePlan.Reason.GlobalAutoOverAether
                } else {
                    dev.vexa.vpn.domain.model.RoutePlan.Reason.OverAetherSection
                },
            )
        }

        // Plain profile, Aether itself, or global Auto with no
        // account section on: dials direct, labeled as such.
        return RouteDecision(
            dev.vexa.vpn.domain.model.RoutePlan(
                hops = listOf(
                    hop(
                        profile,
                        dev.vexa.vpn.domain.model.RoutePlan.Mode.Direct,
                        if (globalAuto) {
                            dev.vexa.vpn.domain.model.RoutePlan.Reason.GlobalAutoDirect
                        } else {
                            dev.vexa.vpn.domain.model.RoutePlan.Reason.PlainProfile
                        },
                    ),
                ),
                directRule = directRule,
            ),
            AetherShape.Alone,
        )
    }

    fun aetherShape(profile: VpnProfile): AetherShape {
        val decision = routeDecision(profile)
        decision.error?.let { throw it }
        return decision.shape
    }

    /**
     * The over-Aether section [profile] belongs to, from its
     * subscription's kind; null when it is in no subscription or
     * its account kind has no section switch.
     */
    fun aetherSectionOf(
        profile: VpnProfile,
    ): dev.vexa.vpn.domain.model.AetherRouteTarget? {
        // Global Auto has no subscription of its own but its
        // members include section profiles: chain it whenever
        // any section is on instead of running members direct.
        if (profile.isAutoSelect && profile.subscriptionId.isBlank()) {
            return dev.vexa.vpn.domain.model.AetherRouteTarget.entries
                .filter {
                    it != dev.vexa.vpn.domain.model.AetherRouteTarget.Psiphon &&
                        it != dev.vexa.vpn.domain.model.AetherRouteTarget.Tor
                }
                .firstOrNull { dev.vexa.vpn.domain.model.AetherRoutingState.enabled(it) }
        }
        if (profile.subscriptionId.isBlank()) return null
        val sub = _subscriptions.value.firstOrNull { it.id == profile.subscriptionId }
            ?: return null
        return dev.vexa.vpn.domain.model.aetherSectionOfKind(sub.kind)
    }

    fun crossChainMembers(profile: VpnProfile): Pair<VpnProfile, VpnProfile> {
        val (innerId, outerId) = profile.crossChainSettings()
            ?: throw IllegalStateException("not a cross-chain profile")
        val missing = mutableListOf<String>()
        val inner = profile(innerId) ?: run { missing += innerId.take(8); null }
        val outer = profile(outerId) ?: run { missing += outerId.take(8); null }
        if (missing.isNotEmpty()) throw ProxyChainMemberMissingException(missing)
        inner!!; outer!!
        ChainValidation.validateCrossChain(
            inner, outer, _profiles.value.associateBy { it.id }, selfId = profile.id,
        )?.let { throw ChainValidationException(it) }
        if (!outer.canCarryChain) {
            throw CrossChainUnsupportedException(CrossChainUnsupportedException.CARRIER, outer.name)
        }
        if (!inner.canDialThroughProxy) {
            throw CrossChainUnsupportedException(CrossChainUnsupportedException.DIALER, inner.name)
        }
        udpMismatch(inner, outer)?.let { throw it }
        return inner.runnable() to outer.runnable()
    }

    fun udpMismatch(inner: VpnProfile, outer: VpnProfile): CrossChainUdpUnsupportedException? {
        // Aether's --upstream is TCP-only, so a WireGuard-family Aether inner
        // cannot ride a Psiphon/Tor carrier even though Psiphon's SOCKS
        // relays UDP for other inners. Reject at creation/plan time instead
        // of after the carrier has already connected.
        val aether = inner.aetherSettings()
        if (aether != null && !aether.overMasque &&
            (outer.isPsiphon || outer.isTor || outer.isLantern || outer.isGeph)
        ) {
            return CrossChainUdpUnsupportedException("WireGuard", outer.name)
        }
        if (outer.carrierRelaysUdp) return null
        val offending = udpProtocolsOf(inner) ?: return null
        return CrossChainUdpUnsupportedException(offending, outer.name)
    }

    private fun udpProtocolsOf(profile: VpnProfile): String? {
        fun offending(c: ServerConfig): String? {
            val udpProtocol = c.protocol.isUdpBased
            val udpTransport = c.transport.network.lowercase() in setOf("kcp", "mkcp")
            return when {
                udpProtocol -> c.protocol.label
                udpTransport -> c.transport.network.uppercase()
                else -> null
            }
        }
        profile.proxyChainSettings()?.let { ids ->
            return ids.asSequence()
                .mapNotNull { profile(it)?.rawPayload() }
                .mapNotNull { runCatching { ConfigParser.parse(it) }.getOrNull() }
                .mapNotNull { offending(it) }
                .firstOrNull()
        }

        profile.aetherSettings()?.let { return if (it.overMasque) null else "WireGuard" }

        (profile.runnable().source as? ProfileSource.SingBox)?.let { src ->
            val server = SingBoxJson.servers(src.json).firstOrNull() ?: return null
            return server.label.takeIf { server.udp }
        }
        val payload = profile.rawPayload() ?: return null
        runCatching { ConfigParser.parse(payload) }.getOrNull()?.let { return offending(it) }

        val lower = payload.lowercase()
        return when {
            "\"protocol\": \"wireguard\"" in lower || "\"protocol\":\"wireguard\"" in lower -> "WireGuard"
            "\"protocol\": \"hysteria\"" in lower || "\"protocol\":\"hysteria\"" in lower -> "Hysteria2"
            "\"network\": \"kcp\"" in lower || "\"network\":\"kcp\"" in lower -> "mKCP"
            else -> null
        }
    }

    fun buildChainConfig(
        profile: VpnProfile,
        options: XrayJsonBuilder.BuildOptions,
        forSpeedtest: Boolean = false,
    ): String {
        val ids = profile.proxyChainSettings()
            ?: throw IllegalStateException("not a proxy-chain profile")
        // Loops, repeated hops and unusable members are rejected
        // with the hop named, before any config is built.
        ChainValidation.validateProxyChain(
            ids, _profiles.value.associateBy { it.id },
            selfId = profile.id, chainName = profile.name,
        )?.let { throw ChainValidationException(it) }
        val missing = mutableListOf<String>()
        val servers = ids.mapNotNull { memberId ->
            val member = profile(memberId)?.runnable()
            if (member == null) {
                missing += memberId.take(8)
                return@mapNotNull null
            }

            (member.runnable().source as? ProfileSource.SingBox)?.let { src ->
                val server = SingBoxJson.servers(src.json).firstOrNull()
                    ?: run { missing += member.name; return@mapNotNull null }
                return@mapNotNull XrayJsonBuilder.ChainHop.SingBox(src.json, src.carrier, server)
            }
            (member.source as? ProfileSource.RawJson)?.takeIf { member.isServerless }?.let { src ->
                return@mapNotNull XrayJsonBuilder.ChainHop.Serverless(src.json)
            }
            val payload = member.rawPayload()
            if (payload == null) {
                missing += member.name
                return@mapNotNull null
            }
            if (SingBoxLinks.handles(payload)) {
                val parsed = runCatching { SingBoxLinks.parse(payload) }.getOrNull()
                val server = parsed?.let { SingBoxJson.servers(it.fragment).firstOrNull() }
                    ?: run { missing += member.name; return@mapNotNull null }
                return@mapNotNull XrayJsonBuilder.ChainHop.SingBox(parsed.fragment, parsed.name, server)
            }
            runCatching { ConfigParser.parse(payload) }.getOrNull()?.let { XrayJsonBuilder.ChainHop.Xray(it) }
                ?: run { missing += member.name; null }
        }
        if (missing.isNotEmpty()) throw ProxyChainMemberMissingException(missing)
        require(servers.isNotEmpty()) { "proxy chain has no usable members" }
        return XrayJsonBuilder.buildChainHops(servers, options = options, forSpeedtest = forSpeedtest)
    }

    /**
     * The Aether carrier settings for an over-Aether profile, or null
     * when the profile does not run over Aether.
     */
    fun overAetherCarrierSettings(
        profile: VpnProfile,
    ): dev.vexa.vpn.domain.config.AetherProfile? {
        val decision = routeDecision(profile.runnable())
        if (decision.plan.isBlocked) return null
        val chained = decision.shape as? AetherShape.Chained ?: return null
        return chained.outer.aetherSettings()
    }

    /**
     * Whether the user selected over-Aether for [profile] — its own
     * switch (Tor/Psiphon), its account meta (Windscribe/Proton),
     * or its section switch — regardless of whether a carrier can
     * actually be built for it. Ping paths that cannot ride the
     * carrier use this to fail closed instead of probing direct:
     * [overAetherCarrierSettings] alone cannot distinguish "not
     * selected" from "selected but unbuildable" (both null).
     */
    fun overAetherSelected(profile: VpnProfile): Boolean =
        routePlan(profile).overAetherSelected

    /**
     * Probe config for ping/real-delay. Proxy chains build their chain
     * config; over-Aether profiles build the inner config patched to
     * dial through the carrier SOCKS at [carrierPort] (started by the
     * ping batch), so the test travels the same path as the
     * connection instead of going direct. Null carrier port for an
     * over-Aether profile means no probe — never a direct fallback.
     */
    fun chainProbeConfig(profile: VpnProfile, carrierPort: Int? = null): String? {
        // Same plan as connect/UI: a Blocked hop never probes,
        // and a Carrier hop never probes direct.
        val plan = routePlan(profile)
        if (plan.isBlocked) return null
        if (profile.isProxyChain) {
            return runCatching {
                buildChainConfig(profile, XrayJsonBuilder.BuildOptions(), forSpeedtest = true)
            }.onFailure {
                dev.vexa.vpn.core.LogBus.append("W/Ping chain: ${it.message}")
            }.getOrNull()
        }
        if (profile.isAutoSelect) {
            // Auto has no single endpoint to probe; its config is
            // the member group. Over Aether the whole group is
            // patched onto the carrier (members are independent
            // roots); selected-but-no-carrier fails closed.
            if (carrierPort == null && plan.requiresCarrier) return null
            return runCatching {
                val config = buildAutoSelectConfig(
                    profile,
                    XrayJsonBuilder.BuildOptions(),
                    dev.vexa.vpn.domain.config.AutoSelectTuning(),
                ).json
                if (carrierPort != null) {
                    XrayJsonBuilder.withCarrierProxy(config, carrierPort)
                } else {
                    config
                }
            }.onFailure {
                dev.vexa.vpn.core.LogBus.append("W/Ping auto: ${it.message}")
            }.getOrNull()
        }
        val decision = routeDecision(profile.runnable())
        if (decision.plan.isBlocked) return null
        val chained = decision.shape as? AetherShape.Chained ?: return null
        val port = carrierPort ?: return null
        return runCatching {
            val inner = chained.inner.runnable()
            val config = inner.toXrayConfigJson(
                options = XrayJsonBuilder.BuildOptions(),
                forSpeedtest = true,
            )
            XrayJsonBuilder.withCarrierProxy(config, port)
        }.onFailure {
            dev.vexa.vpn.core.LogBus.append("W/Ping over-Aether: ${it.message}")
        }.getOrNull()
    }

    fun resolveRuleOutbounds(
        rulesets: List<dev.vexa.vpn.domain.model.RulesetItem>,
    ): Map<String, ServerConfig> = rulesets
        .asSequence()
        .filter { it.enabled }
        .mapNotNull { rule ->
            val id = dev.vexa.vpn.domain.model.RulesetItem.profileIdOf(rule.outboundTag)
                ?: return@mapNotNull null
            profile(id)?.linkServer?.let { rule.outboundTag to it }
        }
        .toMap()

    fun plainWireguardAmong(ids: Collection<String>): List<String> =
        _profiles.value.filter { p ->
            p.id in ids && p.protocol == Protocol.WIREGUARD.name &&
                runCatching { ConfigParser.parse(p.rawPayload().orEmpty()).awg.isEmpty }
                    .getOrDefault(false)
        }.map { it.id }

    fun enableWireguardObfuscation(ids: Collection<String>): Int {
        var changed = 0
        _profiles.value = _profiles.value.map { p ->
            if (p.id !in ids) return@map p
            val link = p.rawPayload() ?: return@map p
            val parsed = runCatching { ConfigParser.parse(link) }.getOrNull() ?: return@map p
            if (parsed.protocol != Protocol.WIREGUARD || !parsed.awg.isEmpty) return@map p
            val obfuscated = parsed.copy(
                protocol = Protocol.AMNEZIAWG,
                awg = AwgConfig.amneziaDefaults(),
                runOnSingBox = false,
            )
            changed++
            p.copy(
                protocol = Protocol.AMNEZIAWG.name,
                transportLabel = obfuscated.transportLabel,
                source = ProfileSource.Link(ShareLink.build(obfuscated)),
            )
        }
        if (changed > 0) persistProfiles()
        return changed
    }

    fun shareLinkOf(profile: VpnProfile): String? = shareLinkOf(profile, mutableSetOf())

    private fun shareLinkOf(profile: VpnProfile, visiting: MutableSet<String>): String? {
        val src = profile.source
        val memberIds = when (src) {
            is ProfileSource.ProxyChain -> src.memberIds
            is ProfileSource.CrossChain -> listOf(src.innerId, src.outerId)
            else -> return profile.rawPayload()
        }
        // A cyclic chain in restored/hand-edited data must not
        // recurse forever (stack overflow = whole-app crash).
        if (!visiting.add(profile.id)) return null
        try {
            val byId = _profiles.value.associateBy { it.id }
            val members = memberIds.map { id ->
                val member = byId[id] ?: return null

                shareLinkOf(member, visiting) ?: return null
            }
            return VexaLink.build(profile.name, src, members)
        } finally {
            visiting.remove(profile.id)
        }
    }

    private fun importVexaLink(text: String): Int {
        val payload = VexaLink.parse(text)
            ?: throw IllegalArgumentException("invalid vexa:// link")
        val name = payload.name
        return when (val src = payload.source) {
            is ProfileSource.Psiphon -> { addPsiphon(src.settings, name); 1 }
            is ProfileSource.DnsTunnel -> { addDnsTunnel(src.settings, name); 1 }
            is ProfileSource.Tor -> { addTor(name, overAether = src.overAether, aetherProfileId = src.aetherProfileId); 1 }
            is ProfileSource.Lantern -> { addLantern(name, src.serverTag, src.serverLabel); 1 }
            is ProfileSource.Ssh -> { addSsh(src.settings, name); 1 }
            is ProfileSource.MasterDns -> { addMasterDns(src.settings, name); 1 }
            is ProfileSource.OpenConnect -> { addOpenConnect(src.settings, name); 1 }
            is ProfileSource.Ikev2 -> { addIkev2(src.settings, name); 1 }
            is ProfileSource.ProxyChain, is ProfileSource.CrossChain -> {
                val wanted = if (src is ProfileSource.CrossChain) 2 else payload.members.size
                require(payload.members.size == wanted && wanted >= 2) { "this chain link is missing its servers" }
                val created = mutableListOf<String>()
                val ids = try {
                    payload.members.map { link -> importChainMember(link, created) }
                } catch (e: Throwable) {
                    created.forEach { remove(it) }
                    throw e
                }
                try {
                    if (src is ProfileSource.ProxyChain) addProxyChain(ids, name)
                    else addCrossChain(ids[0], ids[1], name)
                } catch (e: Throwable) {
                    // e.g. a looped/incompatible imported chain: do
                    // not leave its freshly imported members behind.
                    created.forEach { remove(it) }
                    throw e
                }
                lastImportDuplicates = 0
                1
            }
            else -> throw IllegalArgumentException("unsupported vexa:// payload")
        }
    }

    private fun importChainMember(link: String, created: MutableList<String>): String {
        val before = _profiles.value.map { it.id }.toSet()
        importText(link).getOrThrow()
        _profiles.value.firstOrNull { it.id !in before }?.let { fresh ->
            created += fresh.id
            return fresh.id
        }
        return existingMemberId(link) ?: throw IllegalArgumentException("chain member did not import")
    }

    private fun existingMemberId(link: String): String? {
        val trimmed = link.trim()
        val payloads = buildSet {
            add(trimmed)
            runCatching { VpnProfile.fromAnyLink(link = trimmed, id = "", addedAt = 0L) }
                .getOrNull()?.rawPayload()?.let { add(it) }
        }
        val matches = _profiles.value.filter { it.rawPayload() in payloads }
        return (matches.firstOrNull { it.subscriptionId.isBlank() } ?: matches.firstOrNull())?.id
    }

    fun autoSelectProfile(id: String): VpnProfile? {
        if (!AutoSelectIds.isAuto(id)) return null
        val subscriptionId = AutoSelectIds.subscriptionOf(id)
        val groupName = when (subscriptionId) {
            null, "" -> ""
            else -> _subscriptions.value.firstOrNull { it.id == subscriptionId }?.name ?: return null
        }
        return VpnProfile.fromAutoSelect(subscriptionId, groupName, autoSelectMembers(subscriptionId).size)
    }

    fun autoSelectMembers(subscriptionId: String?, excluded: Set<String> = emptySet()): List<VpnProfile> = _profiles.value.filter { p ->
        (subscriptionId == null || p.subscriptionId == subscriptionId) &&
            (p.source is ProfileSource.Link || p.source is ProfileSource.RawJson || p.source is ProfileSource.SingBox || p.ikev2OnSingBox) &&
            (excluded.isEmpty() || dev.vexa.vpn.domain.config.ProfileCountry.of(p) !in excluded)
    }

    private fun autoMembersOf(members: List<VpnProfile>): List<AutoMember> = members.mapNotNull { p ->
        when (val src = p.runnable().source) {
            is ProfileSource.Link -> if (SingBoxLinks.handles(src.link)) {
                runCatching { SingBoxLinks.parse(src.link) }.getOrNull()
                    ?.let { AutoMember.SingBox(p.id, it.fragment, it.name) }
            } else {
                runCatching { ConfigParser.parse(src.link) }.getOrNull()
                    ?.let { AutoMember.Server(p.id, it) }
            }
            is ProfileSource.RawJson -> AutoMember.Custom(p.id, src.json)
            is ProfileSource.SingBox -> AutoMember.SingBox(p.id, src.json, src.carrier)
            else -> null
        }
    }

    /**
     * Initial member for an auto-select group, by composite score
     * (see AutoSelectScoring) over the stored probe result — not
     * ping alone. Only members proven reachable (a positive last
     * probe) are eligible: handing the core a known-dead or
     * never-measured initial would delay the first connection,
     * while no initial lets the core probe everyone itself. As
     * richer per-profile history (success/loss/speed) is stored,
     * it feeds the same scoring without changing this call site.
     */
    private fun bestInitialOf(members: List<VpnProfile>): String? =
        members
            .filter { (it.lastPingMs ?: -1) > 0 }
            .maxByOrNull {
                dev.vexa.vpn.core.AutoSelectScoring
                    .score(dev.vexa.vpn.core.AutoSelectScoring.metricsOfStoredPing(it.lastPingMs))
                    ?: Double.NEGATIVE_INFINITY
            }
            ?.id

    fun resolveRuleGroups(
        rulesets: List<dev.vexa.vpn.domain.model.RulesetItem>,
        excluded: Set<String> = emptySet(),
    ): Map<String, RuleGroup> = rulesets
        .asSequence()
        .filter { it.enabled && AutoSelectIds.isAuto(it.outboundTag) }
        .map { it.outboundTag }
        .distinct()
        .mapNotNull { tag ->
            val subscriptionId = AutoSelectIds.subscriptionOf(tag)
            if (!subscriptionId.isNullOrEmpty() && _subscriptions.value.none { it.id == subscriptionId }) return@mapNotNull null
            val members = autoSelectMembers(subscriptionId, excluded)
            val built = autoMembersOf(members)
            if (built.isEmpty()) return@mapNotNull null
            tag to RuleGroup(built, bestInitialOf(members))
        }
        .toMap()

    fun buildAutoSelectConfig(
        profile: VpnProfile,
        options: XrayJsonBuilder.BuildOptions,
        tuning: AutoSelectTuning,
    ): AutoSelectBuild {
        val group = profile.autoSelectSettings() ?: throw IllegalStateException("not an auto-select profile")
        val members = autoSelectMembers(group.subscriptionId, tuning.excludedCountries)
        if (members.isEmpty() && tuning.excludedCountries.isNotEmpty()) {
            val all = autoSelectMembers(group.subscriptionId).size
            if (all > 0) throw AutoSelectNoMembersException(skipped = 0, excluded = all)
        }
        val built = autoMembersOf(members)
        val remembered = lastAutoSelectPick(profile.id)?.takeIf { id -> members.any { it.id == id } }
        val bestInitial = bestInitialOf(members)
        return XrayJsonBuilder.buildAutoSelect(
            members = built,
            tuning = tuning.copy(initialProfileId = tuning.initialProfileId ?: remembered ?: bestInitial),
            options = options,
        )
    }

    fun rememberAutoSelectPick(autoId: String, memberProfileId: String) {
        if (lastAutoSelectPick(autoId) != memberProfileId) store.putString(KEY_AUTO_PICK + autoId, memberProfileId)
    }

    fun lastAutoSelectPick(autoId: String): String? = store.getString(KEY_AUTO_PICK + autoId)


    fun addSsh(settings: dev.vexa.vpn.domain.config.SshProfile, name: String): VpnProfile {
        val profile = VpnProfile.fromSsh(
            settings = settings,
            id = newId(),
            addedAt = currentTimeMillis(),
            name = name,
        )
        _profiles.value = listOf(profile) + _profiles.value
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        return profile
    }

    /**
     * Adds a Tor profile, or edits the one with [id] in place (same id
     * and addedAt, ping/traffic carried over) when the Tor sheet saves a
     * name / direct-vs-over-Aether choice.
     */
    fun addTor(name: String, overAether: Boolean = false, id: String? = null, aetherProfileId: String = ""): VpnProfile {
        val existing = id?.let { profile(it) }
        val profile = VpnProfile.fromTor(
            id = existing?.id ?: newId(),
            addedAt = existing?.addedAt ?: currentTimeMillis(),
            name = name,
            overAether = overAether,
            aetherProfileId = aetherProfileId,
        ).let { carryOver(existing, it) }
        _profiles.value = if (existing != null) {
            _profiles.value.map { if (it.id == profile.id) profile else it }
        } else {
            listOf(profile) + _profiles.value
        }
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        return profile
    }

    /**
     * Adds a Lantern profile, or edits the one with [id] in place (same
     * id and addedAt, ping/traffic carried over) when the edit sheet
     * saves a name/server selection. A blank [serverTag] is auto-select.
     */
    fun addLantern(
        name: String,
        serverTag: String = "",
        serverLabel: String = "",
        id: String? = null,
    ): VpnProfile {
        val existing = id?.let { profile(it) }
        // The pinned server's endpoint, so a TCP ping of this profile
        // dials the real server instead of the "lantern" placeholder.
        val pinned = serverTag.takeIf { it.isNotBlank() }?.let { tag ->
            dev.vexa.vpn.domain.config.LanternServers.parse(
                runCatching { dev.vexa.vpn.platform.lanternServersJson() }.getOrNull(),
            ).firstOrNull { it.tag == tag }
        }
        val profile = VpnProfile.fromLantern(
            id = existing?.id ?: newId(),
            addedAt = existing?.addedAt ?: currentTimeMillis(),
            name = name,
            serverTag = serverTag,
            serverLabel = serverLabel,
            address = pinned?.host ?: existing?.address?.takeIf { serverTag.isNotBlank() } ?: "lantern",
            port = pinned?.port ?: existing?.port?.takeIf { serverTag.isNotBlank() } ?: 0,
        ).let { carryOver(existing, it) }
        _profiles.value = if (existing != null) {
            _profiles.value.map { if (it.id == profile.id) profile else it }
        } else {
            listOf(profile) + _profiles.value
        }
        persistProfiles()
        if (_activeId.value == null) setActive(profile.id)
        return profile
    }

    /**
     * Windscribe lands as ONE plain WireGuard link profile (the account
     * login already happened in the sheet; no password or session is
     * stored), in both modes. Over-Aether is only the mode flag inside
     * the [meta] note string: [aetherShape] wraps the profile in Aether
     * internally at start time, so no cross-chain / inner / outer
     * profiles ever appear in the list.
     *
     * With [replaceId] (Edit) the profile is replaced in place, keeping
     * its id, position, traffic counters and a user-chosen name that
     * does not start with "Windscribe". Replacing an old-style visible
     * Windscribe cross-chain collapses it into the single profile (same
     * id as the old cross-chain) and drops its now-orphaned inner
     * profile; the user's Aether profile is left untouched. An unknown
     * [replaceId] simply adds. The saved profile becomes active.
     */
    fun addWindscribe(
        server: ServerConfig,
        countryCode: String?,
        overAether: Boolean,
        meta: dev.vexa.vpn.domain.config.WindscribeMeta? = null,
        replaceId: String? = null,
    ): VpnProfile {
        val existing = replaceId?.let { profile(it) }
        val effectiveMeta = meta?.copy(overAether = overAether)
            ?: dev.vexa.vpn.domain.config.WindscribeMeta(
                username = "", premium = false, city = "",
                hostname = server.address, overAether = overAether,
            ).takeIf { overAether }
        val built = VpnProfile.fromAnyLink(
            link = ShareLink.build(server),
            id = existing?.id ?: newId(),
            addedAt = existing?.addedAt ?: currentTimeMillis(),
            name = existing?.name?.takeIf { !it.startsWith("Windscribe") } ?: server.remark,
        ).let {
            // Carry counters/subscription from the replaced profile, but
            // country, note and ping describe the NEW server.
            carryOver(existing, it).copy(
                countryCode = countryCode?.takeIf { code -> code.length == 2 },
                note = effectiveMeta?.encode(),
                lastPingMs = null,
            )
        }
        built.toXrayConfigJson()
        if (existing == null) {
            _profiles.value = listOf(built) + _profiles.value
        } else {
            // Old-style cross-chain: its inner is orphaned by the collapse.
            val orphanInnerId = existing.crossChainSettings()?.first
                ?.takeIf { innerId ->
                    _profiles.value.none { other ->
                        other.id != existing.id &&
                            (other.crossChainSettings()?.let { innerId == it.first || innerId == it.second } == true ||
                                other.proxyChainSettings()?.contains(innerId) == true)
                    }
                }
            _profiles.value = _profiles.value.mapNotNull { current ->
                when (current.id) {
                    existing.id -> built
                    orphanInnerId -> null
                    else -> current
                }
            }
        }
        persistProfiles()
        setActive(built.id)
        return built
    }

    /**
     * Install/refresh a Windscribe account as a subscription: one
     * subscription row (like a sub link) holding every config the
     * account may use. Refresh replaces that subscription's profiles
     * in place, keeping the active server when it still exists. The
     * session (never the password) is stored sealed in app-private
     * storage so the next refresh needs no login; only an expired
     * session asks for one again.
     */
    fun installWindscribeSubscription(
        username: String,
        premium: Boolean,
        overAether: Boolean,
        entries: List<dev.vexa.vpn.domain.config.WindscribeEntry>,
        trafficUsedBytes: Long? = null,
        trafficMaxBytes: Long? = null,
        existingSubId: String? = null,
        session: WindscribeSession? = null,
        aetherProfileId: String = "",
        mode: String = "",
    ): Subscription {
        // HTTPS-proxy mode is gone: a legacy "https" request (or
        // HTTPS entries from an old fetch) installs as WireGuard,
        // over Aether only when the section switch says so.
        val effectiveMode = when {
            mode.lowercase() == Subscription.MODE_AETHER || overAether ->
                Subscription.MODE_AETHER
            else -> Subscription.MODE_DIRECT
        }
        // Split by protocol bucket: one subscription per protocol,
        // like separate subs, so each protocol lists, tests and
        // auto-selects on its own. The legacy single sub (no bucket)
        // is adopted as the WireGuard bucket, keeping its id and
        // saved session.
        fun bucketOf(protocol: String): String = when {
            protocol.startsWith("OpenVPN") -> "OpenVPN"
            else -> protocol
        }
        val accountSubs = _subscriptions.value.filter {
            it.isWindscribe && it.windscribeUsername == username
        }
        val anchorSub = existingSubId?.let { id -> _subscriptions.value.firstOrNull { it.id == id } }
            ?: accountSubs.firstOrNull()
        val previousAll = _profiles.value.filter { p ->
            accountSubs.any { it.id == p.subscriptionId } ||
                (anchorSub != null && p.subscriptionId == anchorSub.id)
        }
        val previousActive = previousAll.firstOrNull { it.id == _activeId.value }
        val now = currentTimeMillis()
        // Only WireGuard entries are kept; HTTPS-proxy and any
        // other protocol bucket from older installs disappears on
        // install/refresh (oldSubIds below covers every bucket).
        val buckets = entries.filter {
            it.protocol == "WireGuard"
        }.groupBy { bucketOf(it.protocol) }
        val bucketOrder = listOf("WireGuard")
        val orderedBuckets = bucketOrder.filter { it in buckets } +
            buckets.keys.filter { it !in bucketOrder }
        val newSubs = mutableListOf<Subscription>()
        val builtAll = mutableListOf<VpnProfile>()
        for (bucket in orderedBuckets) {
            val existing = accountSubs.firstOrNull { it.windscribeProtocol == bucket }
                ?: if (bucket == "WireGuard") {
                    accountSubs.firstOrNull { it.windscribeProtocol.isBlank() }
                } else {
                    null
                }
            val subId = existing?.id ?: newId()
            val built = buckets.getValue(bucket).mapNotNull { entry ->
                val meta = dev.vexa.vpn.domain.config.WindscribeMeta(
                    username = username,
                    premium = premium,
                    city = entry.server.city,
                    hostname = entry.server.hostname,
                    overAether = effectiveMode == Subscription.MODE_AETHER,
                    protocol = entry.protocol,
                    httpsProxy = false,
                ).encode()
                val old = previousAll.firstOrNull {
                    val m = dev.vexa.vpn.domain.config.WindscribeMeta.parse(it.note)
                    m?.hostname == entry.server.hostname && m.protocol == entry.protocol
                }
                val profile = when {
                    entry.wg != null -> VpnProfile.fromAnyLink(
                        link = ShareLink.build(entry.wg),
                        id = old?.id ?: newId(),
                        addedAt = old?.addedAt ?: now,
                        name = entry.name,
                        subscriptionId = subId,
                    )
                    entry.ovpnText != null -> {
                        val fragment = OvpnConfig.toSingBoxFragment(
                            entry.ovpnText, name = entry.name,
                            username = entry.ovpnUsername, password = entry.ovpnPassword,
                        )
                        val server = SingBoxJson.servers(fragment).firstOrNull()
                            ?: return@mapNotNull null
                        VpnProfile.fromSingBox(server, old?.id ?: newId(), old?.addedAt ?: now, subId, entry.name)
                    }
                    entry.ikev2 != null -> VpnProfile.fromIkev2(
                        settings = entry.ikev2,
                        id = old?.id ?: newId(),
                        addedAt = old?.addedAt ?: now,
                        name = entry.name,
                    ).copy(subscriptionId = subId)
                    else -> return@mapNotNull null
                }
                profile.copy(
                    countryCode = entry.server.countryCode.takeIf { it.length == 2 },
                    note = meta,
                    lastPingMs = old?.lastPingMs,
                    bytesDown = old?.bytesDown ?: 0,
                    bytesUp = old?.bytesUp ?: 0,
                )
            }
            if (built.isEmpty()) continue
            builtAll += built
            newSubs += (existing ?: Subscription(
                id = subId,
                name = "Windscribe · $username · $bucket",
                url = "windscribe://$username#${bucket.lowercase()}",
            )).copy(
                name = "Windscribe · $username · $bucket",
                url = "windscribe://$username#${bucket.lowercase()}",
                kind = Subscription.KIND_WINDSCRIBE,
                windscribeUsername = username,
                windscribePremium = premium,
                windscribeOverAether = effectiveMode == Subscription.MODE_AETHER,
                accountTransport = effectiveMode,
                windscribeProtocol = bucket,
                aetherProfileId = aetherProfileId.ifBlank { existing?.aetherProfileId.orEmpty() },
                lastUpdated = now,
                serverCount = built.size,
                // Traffic counted once, on the first bucket.
                download = if (bucket == orderedBuckets.firstOrNull()) trafficUsedBytes else null,
                total = if (bucket == orderedBuckets.firstOrNull()) trafficMaxBytes else null,
            )
        }
        val oldSubIds = accountSubs.map { it.id }.toSet() +
            listOfNotNull(anchorSub?.id)
        val anchor = _profiles.value.indexOfFirst { it.subscriptionId in oldSubIds }
        val rest = _profiles.value.filterNot { it.subscriptionId in oldSubIds }
        _profiles.value = if (anchor < 0) rest + builtAll
            else rest.subList(0, anchor.coerceAtMost(rest.size)) + builtAll +
                rest.subList(anchor.coerceAtMost(rest.size), rest.size)
        persistProfiles()
        // Replace the account's subs with the bucket subs, keeping the
        // position of the first old one; empty buckets disappear.
        val subAnchor = _subscriptions.value.indexOfFirst { it.id in oldSubIds }
        val restSubs = _subscriptions.value.filterNot { it.id in oldSubIds }
        _subscriptions.value = if (subAnchor < 0) restSubs + newSubs
            else restSubs.subList(0, subAnchor.coerceAtMost(restSubs.size)) + newSubs +
                restSubs.subList(subAnchor.coerceAtMost(restSubs.size), restSubs.size)
        persistSubscriptions()
        val primary = newSubs.firstOrNull { it.windscribeProtocol == "WireGuard" }
            ?: newSubs.firstOrNull()
        if (session != null && primary != null) {
            store.putString(
                windscribeSessionKey(primary.id),
                Ikev2Profile.sealSecret(session.toStoredJson()),
            )
            store.remove(WINDSCRIBE_PENDING_SESSION_KEY)
        }
        val keepActive = previousActive?.let { old -> builtAll.firstOrNull { it.id == old.id } }
        if (keepActive != null) setActive(keepActive.id)
        else if (_activeId.value == null || profile(_activeId.value!!) == null) {
            setActive(builtAll.firstOrNull()?.id ?: _profiles.value.firstOrNull()?.id)
        }
        return primary ?: anchorSub ?: Subscription(
            id = newId(), name = "Windscribe · $username", url = "windscribe://$username",
            kind = Subscription.KIND_WINDSCRIBE, windscribeUsername = username,
        )
    }

    /**
     * Install/refresh a Proton account as a subscription, like
     * Windscribe: one row holding every WireGuard config the account
     * may use. Refresh replaces them in place, reusing the persisted
     * guest/account auth (stored sealed, never a password); only an
     * expired session signs in or mints a fresh guest again.
     */
    fun installProtonSubscription(
        entries: List<dev.vexa.vpn.domain.config.ProtonEntry>,
        premium: Boolean,
        overAether: Boolean,
        existingSubId: String? = null,
        auth: ProtonStoredAuth? = null,
        aetherProfileId: String = "",
        mode: String = "",
    ): Subscription {
        val effectiveMode = when {
            mode.lowercase() == Subscription.MODE_AETHER || overAether ->
                Subscription.MODE_AETHER
            else -> Subscription.MODE_DIRECT
        }
        val existing = existingSubId?.let { id -> _subscriptions.value.firstOrNull { it.id == id } }
            ?: _subscriptions.value.firstOrNull { it.isProton }
        val subId = existing?.id ?: newId()
        val previous = _profiles.value.filter { it.subscriptionId == subId }
        val previousActive = previous.firstOrNull { it.id == _activeId.value }
        val now = currentTimeMillis()
        // Legacy HTTPS-proxy entries (HTTP) are never installed.
        val built = entries.filter { it.wg.protocol != Protocol.HTTP }.map { entry ->
            val old = previous.firstOrNull { it.name == entry.name }
            VpnProfile.fromAnyLink(
                link = ShareLink.build(entry.wg),
                id = old?.id ?: newId(),
                addedAt = old?.addedAt ?: now,
                name = entry.name,
                subscriptionId = subId,
            ).copy(
                countryCode = entry.countryCode.takeIf { it.length == 2 },
                note = dev.vexa.vpn.domain.config.ProtonMeta.encode(entry.wg.address, effectiveMode),
                lastPingMs = old?.lastPingMs,
                bytesDown = old?.bytesDown ?: 0,
                bytesUp = old?.bytesUp ?: 0,
            )
        }
        val anchor = _profiles.value.indexOfFirst { it.subscriptionId == subId }
        val rest = _profiles.value.filterNot { it.subscriptionId == subId }
        _profiles.value = if (anchor < 0) rest + built
            else rest.subList(0, anchor.coerceAtMost(rest.size)) + built +
                rest.subList(anchor.coerceAtMost(rest.size), rest.size)
        persistProfiles()
        val sub = (existing ?: Subscription(
            id = subId,
            name = "Proton VPN",
            url = "proton://account",
        )).copy(
            name = existing?.name?.takeIf { it.isNotBlank() } ?: "Proton VPN",
            url = "proton://account",
            kind = Subscription.KIND_PROTON,
            windscribePremium = premium,
            windscribeOverAether = effectiveMode == Subscription.MODE_AETHER,
            accountTransport = effectiveMode,
            aetherProfileId = aetherProfileId.ifBlank { existing?.aetherProfileId.orEmpty() },
            lastUpdated = now,
            serverCount = built.size,
        )
        _subscriptions.value = if (existing == null) _subscriptions.value + sub
            else _subscriptions.value.map { if (it.id == subId) sub else it }
        persistSubscriptions()
        if (auth != null && auth.isUsable) {
            store.putString(protonAuthKey(subId), Ikev2Profile.sealSecret(auth.toStoredJson()))
        }
        val keepActive = previousActive?.let { old -> built.firstOrNull { it.id == old.id } }
        if (keepActive != null) setActive(keepActive.id)
        else if (_activeId.value == null || profile(_activeId.value!!) == null) {
            setActive(built.firstOrNull()?.id ?: _profiles.value.firstOrNull()?.id)
        }
        return sub
    }

    /**
     * Add Lantern: only the Auto profile is installed (no sub, no
     * pinned profiles from the fetched list).
     */
    fun installLanternSubscription(selectedTag: String = ""): Subscription {
        // Adding Lantern adds only the Auto profile (user request):
        // fetched servers are not installed as pinned profiles; the
        // sheet's list is for testing/picking, and pinning happens
        // by editing that one profile. Any old Lantern sub row and
        // previously installed pins are dropped.
        val existing = _subscriptions.value.firstOrNull { it.isLantern }
        val subId = existing?.id ?: newId()
        val previous = _profiles.value.filter { it.isLantern }
        val previousActive = previous.firstOrNull { it.id == _activeId.value }
        val now = currentTimeMillis()
        val oldAuto = previous.firstOrNull { it.lanternSettings()?.serverTag.isNullOrBlank() }
        val auto = VpnProfile.fromLantern(
            id = oldAuto?.id ?: newId(),
            addedAt = oldAuto?.addedAt ?: now,
            name = "Lantern · Auto",
            serverTag = "",
            serverLabel = "",
        ).copy(
            subscriptionId = "",
            lastPingMs = oldAuto?.lastPingMs,
            bytesDown = oldAuto?.bytesDown ?: 0,
            bytesUp = oldAuto?.bytesUp ?: 0,
        )
        val anchor = _profiles.value.indexOfFirst { it.isLantern }
        val rest = _profiles.value.filterNot { it.isLantern }
        _profiles.value = if (anchor < 0) rest + auto
            else rest.subList(0, anchor.coerceAtMost(rest.size)) + auto +
                rest.subList(anchor.coerceAtMost(rest.size), rest.size)
        persistProfiles()
        val sub = (existing ?: Subscription(
            id = subId,
            name = "Lantern",
            url = "lantern://free-access",
        )).copy(
            name = "Lantern",
            url = "lantern://free-access",
            kind = Subscription.KIND_LANTERN,
            lastUpdated = now,
            serverCount = 0,
        )
        _subscriptions.value = _subscriptions.value.filterNot { it.isLantern }
        persistSubscriptions()
        when {
            previousActive != null && previousActive.id == auto.id -> setActive(auto.id)
            _activeId.value == null || profile(_activeId.value!!) == null ->
                setActive(auto.id)
        }
        return sub
    }

    // ── WhiteDNS / Rakhsh accounts ───────────────────────────────────
    // WhiteDNS is a panel subscription link held as an account:
    // the link is fetched (base64 or plain cottendns:// /
    // masterdns:// lines) and the configs go through the normal import
    // path, exactly like a link subscription, but under kind=whitedns
    // so it lives in Accounts and refresh re-fetches the same link.
    // Rakhsh is the mosi VPN entry config: one subscription holding
    // one profile per route (wss / quicv2 / kcp / tcp …), each profile
    // carrying the full entry TOML plus its route in the note meta
    // (see RakhshMeta); the Android planner starts the embedded core
    // from that TOML with the profile's route promoted to primary.

    /**
     * Add or refresh a WhiteDNS account from its panel
     * subscription [url] (`https://panel/sub/<token>`). Re-adding the
     * same link (or passing [existingSubId]) refreshes that account in
     * place, keeping profile identities, pings and traffic counters.
     * A failed fetch/import leaves any existing servers untouched and
     * does not leave a new empty account behind.
     */
    suspend fun installWhiteDnsSubscription(
        url: String,
        existingSubId: String? = null,
        confirmWarnings: ImportWarningConfirmer? = null,
    ): Result<Subscription> = withContext(Dispatchers.IO) {
        try {
            val link = url.trim()
            // The panel hands out two shapes: an https subscription
            // link to fetch, and a direct profile link
            // (cottendns:// / masterdns:// + base64 JSON)
            // that IS the config. A direct link is imported as-is,
            // never fetched; it is stored as the account url so a
            // refresh simply re-imports the same profile.
            val directLines = link.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val direct = directLines.isNotEmpty() && directLines.all { line ->
                line.substringBefore("://", "").lowercase() in
                    setOf("cottendns", "masterdns")
            }
            require(
                direct ||
                    link.startsWith("https://", ignoreCase = true) ||
                    link.startsWith("http://", ignoreCase = true),
            ) { "whitedns subscription: paste the panel subscription or profile link" }
            val existing = existingSubId?.let { id -> _subscriptions.value.firstOrNull { it.id == id } }
                ?: _subscriptions.value.firstOrNull { it.isWhiteDns && it.url == link }
            // An http:// panel link is confirmed before anything is
            // saved or downloaded; unattended refresh fails closed.
            if (!direct) {
                confirmImportWarnings(
                    existing?.id,
                    ImportWarnings.forSubscriptionUrl(link),
                    confirmWarnings,
                )
            }
            val subId = existing?.id ?: newId()
            val host = if (direct) {
                "WhiteDNS"
            } else {
                link.substringAfter("://").substringBefore('/')
                    .substringBefore('?').substringBefore('#').substringAfter('@')
            }
            val sub = (existing ?: Subscription(
                id = subId,
                name = host.ifBlank { "WhiteDNS" },
                url = link,
            )).copy(
                url = link,
                kind = Subscription.KIND_WHITEDNS,
                cleartextConfirmed = existing?.cleartextConfirmed == true ||
                    ImportWarnings.isCleartextHttp(link),
            )
            if (existing == null) {
                _subscriptions.value = _subscriptions.value + sub
                persistSubscriptions()
            }
            try {
                val body: String
                val meta: SubscriptionMeta
                if (direct) {
                    body = directLines.joinToString("\n")
                    meta = SubscriptionMeta()
                } else {
                    // A panel subscription link fetches like any
                    // subscription link: over Aether when that
                    // section is on, fail-closed otherwise.
                    val response = runCatching {
                        dev.vexa.vpn.core.AetherCarrier.routed(
                            dev.vexa.vpn.domain.model.AetherRouteTarget.Subscriptions,
                        ) { fetch(link, sub.userAgent) }
                    }.getOrElse { throw SubscriptionUnreachableException(it) }
                    body = response.body
                    meta = SubscriptionHeaders.parse(response.headers)
                }
                val previous = _profiles.value.filter { it.subscriptionId == subId }
                val previousActive = _activeId.value
                val staging = STAGING + subId
                val added = try {
                    importText(body, subscriptionId = staging).getOrThrow()
                } catch (e: Exception) {
                    _profiles.update { list -> list.filterNot { it.subscriptionId == staging } }
                    persistProfiles()
                    throw e
                }
                if (added == 0) {
                    _profiles.update { list -> list.filterNot { it.subscriptionId == staging } }
                    persistProfiles()
                    throw IllegalArgumentException(
                        "whitedns subscription: no supported configs in the panel answer",
                    )
                }
                // Fetched configs are confirmed before they replace
                // the old ones; declining keeps the old servers.
                confirmImportWarnings(subId, ImportWarnings.forFetchedBody(body), confirmWarnings)
                commitStaged(subId, staging, previous)
                if (previousActive != null && profile(previousActive) == null) {
                    val name = previous.firstOrNull { it.id == previousActive }?.name
                    val fresh = _profiles.value.filter { it.subscriptionId == subId }
                    setActive(
                        (fresh.firstOrNull { it.name == name } ?: fresh.firstOrNull()
                            ?: _profiles.value.firstOrNull())?.id,
                    )
                } else if (_activeId.value == null) {
                    setActive(
                        _profiles.value.firstOrNull { it.subscriptionId == subId }?.id
                            ?: _profiles.value.firstOrNull()?.id,
                    )
                }
                val installed = sub.withMeta(meta).copy(
                    name = existing?.name?.takeIf { it.isNotBlank() && it != host }
                        ?: meta.title?.takeIf { it.isNotBlank() }
                        ?: existing?.name?.takeIf { it.isNotBlank() }
                        ?: host.ifBlank { "WhiteDNS" },
                    url = link,
                    kind = Subscription.KIND_WHITEDNS,
                    lastUpdated = currentTimeMillis(),
                    serverCount = added,
                )
                _subscriptions.value = _subscriptions.value.map {
                    if (it.id == subId) installed else it
                }
                persistSubscriptions()
                Result.success(installed)
            } catch (e: Exception) {
                _profiles.update { list -> list.filterNot { it.subscriptionId == STAGING + subId } }
                persistProfiles()
                if (existing == null) {
                    _subscriptions.value = _subscriptions.value.filterNot { it.id == subId }
                    persistSubscriptions()
                }
                throw e
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Add or replace the Rakhsh account from a pasted mosi VPN entry
     * config ([toml]). Creates one profile per route found in the
     * config (primary carrier + `backup_connect` + every `[[link]]`),
     * each storing the full TOML and its route in the note meta.
     * Re-installing keeps profile identities per route.
     */
    fun installRakhshSubscription(
        toml: String,
        existingSubId: String? = null,
    ): Result<Subscription> = runCatching {
        val text = toml.trim()
        RakhshToml.validate(text)?.let { throw IllegalArgumentException(it) }
        val routes = RakhshToml.parseRoutes(text)
        require(routes.isNotEmpty()) {
            "rakhsh config: no carrier/tunnel_connect route found"
        }
        val existing = existingSubId?.let { id -> _subscriptions.value.firstOrNull { it.id == id } }
            ?: _subscriptions.value.firstOrNull { it.isRakhsh }
        val subId = existing?.id ?: newId()
        val previous = _profiles.value.filter { it.subscriptionId == subId }
        val previousActive = previous.firstOrNull { it.id == _activeId.value }
        val now = currentTimeMillis()
        val carrierCounts = routes.groupingBy { it.carrier.lowercase() }.eachCount()
        val built = routes.map { route ->
            val old = previous.firstOrNull {
                RakhshMeta.parse(it.note)?.route?.key == route.key
            }
            val label = route.carrier.uppercase()
            VpnProfile(
                id = old?.id ?: newId(),
                name = if ((carrierCounts[route.carrier.lowercase()] ?: 0) > 1) {
                    "Rakhsh · $label · ${route.address}"
                } else {
                    "Rakhsh · $label"
                },
                protocol = "RAKHSH",
                address = route.host,
                port = route.port,
                transportLabel = label,
                source = ProfileSource.Link("rakhsh://${route.carrier.lowercase()}"),
                addedAt = old?.addedAt ?: now,
                subscriptionId = subId,
                lastPingMs = old?.lastPingMs,
                countryCode = old?.countryCode,
                bytesDown = old?.bytesDown ?: 0,
                bytesUp = old?.bytesUp ?: 0,
                note = RakhshMeta.encode(route, text),
            )
        }
        val anchor = _profiles.value.indexOfFirst { it.subscriptionId == subId }
        val rest = _profiles.value.filterNot { it.subscriptionId == subId }
        _profiles.value = if (anchor < 0) rest + built
            else rest.subList(0, anchor.coerceAtMost(rest.size)) + built +
                rest.subList(anchor.coerceAtMost(rest.size), rest.size)
        persistProfiles()
        val sub = (existing ?: Subscription(
            id = subId,
            name = "Rakhsh",
            url = "rakhsh://account",
        )).copy(
            name = existing?.name?.takeIf { it.isNotBlank() } ?: "Rakhsh",
            url = "rakhsh://account",
            kind = Subscription.KIND_RAKHSH,
            lastUpdated = now,
            serverCount = built.size,
        )
        _subscriptions.value = if (existing == null) _subscriptions.value + sub
            else _subscriptions.value.map { if (it.id == subId) sub else it }
        persistSubscriptions()
        val keepActive = previousActive?.let { old -> built.firstOrNull { it.id == old.id } }
        if (keepActive != null) setActive(keepActive.id)
        else if (_activeId.value == null || profile(_activeId.value!!) == null) {
            setActive(built.firstOrNull()?.id ?: _profiles.value.firstOrNull()?.id)
        }
        sub
    }

    /**
     * Refresh a Rakhsh account: there is no server to re-fetch from,
     * so the stored entry TOML is re-parsed and the route profiles
     * rebuilt in place. Returns the route count.
     */
    fun reinstallRakhshSubscription(subId: String): Int {
        val stored = _profiles.value
            .filter { it.subscriptionId == subId }
            .firstNotNullOfOrNull { RakhshMeta.parse(it.note) }
            ?: throw IllegalStateException(
                "rakhsh subscription: paste the entry config again to refresh",
            )
        return installRakhshSubscription(stored.toml, existingSubId = subId)
            .getOrThrow().serverCount
    }

    // ── Geph account ─────────────────────────────────────────────────
    // Geph: one profile (exit pin only) under a KIND_GEPH
    // subscription; the account secret is sealed in the store keyed
    // by sub id, like the Proton session, and only the Android
    // planner unseals it into the engine config. Direct only: the
    // geph5 core has no upstream-proxy setting.

    /**
     * Read a sealed at-rest secret (session/auth/identity) from
     * [key], rewriting a legacy sealed value in current `ks2:` form on
     * first read. The rewrite only happens after the replacement
     * round-trips (see [AtRestSecret.migrated]), and a failed write
     * leaves the legacy value in place for the next read.
     */
    private fun openStoredSecret(key: String): String? {
        val raw = store.getString(key) ?: return null
        if (AtRestSecret.needsMigration(raw)) {
            val migrated = AtRestSecret.migrated(raw)
            if (migrated != raw) {
                runCatching { store.putString(key, migrated) }
                    .onFailure {
                        dev.vexa.vpn.crypto.SealAlerts.report(
                            dev.vexa.vpn.crypto.SealFailureKind.Migration, key,
                        )
                        LogBus.append("E/Servers could not re-seal stored secret $key: ${it.message}")
                    }
            }
        }
        return Ikev2Profile.openSecret(raw)
    }

    private fun gephSecretKey(subId: String) = "geph_secret_$subId"

    /** Saved Geph account secret for [subId] (or the Geph sub). */
    fun storedGephSecret(subId: String?): String? {
        val id = accountSubId(subId, Subscription.KIND_GEPH) ?: return null
        return openStoredSecret(gephSecretKey(id))?.takeIf { it.isNotBlank() }
    }

    /** Drop the saved Geph secret (account removed / replaced). */
    fun clearGephSecret(subId: String?) {
        val id = accountSubId(subId, Subscription.KIND_GEPH) ?: return
        store.remove(gephSecretKey(id))
    }

    /**
     * Install or refresh the Geph account: one profile carrying the
     * exit pin from [settings] (its secret field is ignored here and
     * stripped from the profile). [secret] null/blank keeps the
     * stored secret (pin change / refresh); a fresh secret replaces
     * it. Throws when neither exists — a Geph profile without an
     * account must never be installed.
     */
    fun installGephSubscription(
        settings: GephProfile,
        secret: String? = null,
        existingSubId: String? = null,
    ): Subscription {
        val existing = existingSubId?.let { id -> _subscriptions.value.firstOrNull { it.id == id } }
            ?: _subscriptions.value.firstOrNull { it.isGeph }
        val subId = existing?.id ?: newId()
        val effectiveSecret = secret?.trim()?.takeIf { it.isNotBlank() }
            ?: storedGephSecret(existing?.id)
            ?: throw IllegalStateException("geph subscription: no account secret")
        val previous = _profiles.value.filter { it.subscriptionId == subId }
        val previousActive = previous.firstOrNull { it.id == _activeId.value }
        val old = previous.firstOrNull()
        val now = currentTimeMillis()
        val built = VpnProfile.fromGeph(
            settings = settings,
            id = old?.id ?: newId(),
            addedAt = old?.addedAt ?: now,
            name = "Geph · ${settings.exitLabel}",
            subscriptionId = subId,
        ).copy(
            lastPingMs = old?.lastPingMs,
            bytesDown = old?.bytesDown ?: 0,
            bytesUp = old?.bytesUp ?: 0,
        )
        val anchor = _profiles.value.indexOfFirst { it.subscriptionId == subId }
        val rest = _profiles.value.filterNot { it.subscriptionId == subId }
        _profiles.value = if (anchor < 0) rest + built
            else rest.subList(0, anchor.coerceAtMost(rest.size)) + built +
                rest.subList(anchor.coerceAtMost(rest.size), rest.size)
        persistProfiles()
        val sub = (existing ?: Subscription(
            id = subId,
            name = "Geph",
            url = "geph://account",
        )).copy(
            name = "Geph",
            url = "geph://account",
            kind = Subscription.KIND_GEPH,
            lastUpdated = now,
            serverCount = 1,
        )
        _subscriptions.value = if (existing == null) _subscriptions.value + sub
            else _subscriptions.value.map { if (it.id == subId) sub else it }
        persistSubscriptions()
        store.putString(gephSecretKey(subId), Ikev2Profile.sealSecret(effectiveSecret))
        if (previousActive != null && previousActive.id == built.id) {
            setActive(built.id)
        } else if (_activeId.value == null || profile(_activeId.value!!) == null) {
            setActive(built.id)
        }
        return sub
    }


    // ── Firefox VPN account ─────────────────────────────────────────
    // Mozilla account via browser sign-in; only the OAuth refresh
    // token is kept, sealed like the other account sessions and
    // keyed by subscription id (firefox_auth_<subId>), with a pending
    // copy sealed the moment sign-in succeeds so closing the sheet
    // mid-fetch never burns the login. Servers install as a
    // subscription of Fastly-edge profiles; refresh reuses the
    // sealed token (no re-login) and preserves profile ids/ping.

    private fun firefoxAuthKey(subId: String) = "firefox_auth_$subId"

    /** Seal a fresh sign-in before any profile exists (pending). */
    fun savePendingFirefoxAuth(auth: FirefoxStoredAuth) {
        store.putString(
            FIREFOX_PENDING_AUTH_KEY,
            Ikev2Profile.sealSecret(auth.toStoredJson()),
        )
    }

    /** Saved Firefox auth for [subId] (or the Firefox sub / pending). */
    fun storedFirefoxAuth(subId: String? = null): FirefoxStoredAuth? {
        val id = accountSubId(subId, Subscription.KIND_FIREFOX)
        val plain = (id?.let { openStoredSecret(firefoxAuthKey(it)) }
            ?: openStoredSecret(FIREFOX_PENDING_AUTH_KEY)) ?: return null
        return FirefoxStoredAuth.fromStoredJson(plain)
    }

    /** Re-seal rotated tokens/quota after a refresh or pass renewal. */
    fun saveFirefoxAuth(subId: String?, auth: FirefoxStoredAuth) {
        val id = accountSubId(subId, Subscription.KIND_FIREFOX)
        if (id == null) {
            savePendingFirefoxAuth(auth)
            return
        }
        store.putString(firefoxAuthKey(id), Ikev2Profile.sealSecret(auth.toStoredJson()))
        store.remove(FIREFOX_PENDING_AUTH_KEY)
    }

    /** Drop the saved Firefox auth (expired refresh token / sign-out). */
    fun clearFirefoxAuth(subId: String? = null) {
        val ids = _subscriptions.value.filter { it.isFirefox }.map { it.id } +
            listOfNotNull(subId)
        ids.distinct().forEach { store.remove(firefoxAuthKey(it)) }
        store.remove(FIREFOX_PENDING_AUTH_KEY)
    }

    /**
     * Install or refresh the Firefox account: [servers] become
     * connectable edge profiles under one KIND_FIREFOX subscription,
     * keeping ids/ping/traffic of profiles whose edge survives.
     */
    fun installFirefoxSubscription(
        auth: FirefoxStoredAuth,
        servers: List<FirefoxProfile>,
        existingSubId: String? = null,
    ): Subscription {
        val existing = existingSubId?.let { id -> _subscriptions.value.firstOrNull { it.id == id } }
            ?: _subscriptions.value.firstOrNull { it.isFirefox }
        val subId = existing?.id ?: newId()
        val previous = _profiles.value.filter { it.subscriptionId == subId }
            .associateBy { it.firefoxSettings()?.hostname }
        val previousActive = previous.values.firstOrNull { it.id == _activeId.value }
        val now = currentTimeMillis()
        // One profile per edge, and never hand the same surviving
        // id to two profiles: Mozilla's list can repeat a hostname,
        // and duplicate ids crash the server grid's unique keys.
        val usedIds = mutableSetOf<String>()
        val built = servers.distinctBy { it.hostname.lowercase() to it.port }
            .map { settings ->
            val old = previous[settings.hostname]
            val reusedId = old?.id?.takeIf { usedIds.add(it) }
            VpnProfile.fromFirefox(
                settings = settings,
                id = reusedId ?: newId().also { usedIds.add(it) },
                addedAt = old?.addedAt ?: now,
                subscriptionId = subId,
            ).copy(
                lastPingMs = old?.lastPingMs,
                bytesDown = old?.bytesDown ?: 0,
                bytesUp = old?.bytesUp ?: 0,
            )
        }
        val anchor = _profiles.value.indexOfFirst { it.subscriptionId == subId }
        val rest = _profiles.value.filterNot { it.subscriptionId == subId }
        _profiles.value = if (anchor < 0) rest + built
            else rest.subList(0, anchor.coerceAtMost(rest.size)) + built +
                rest.subList(anchor.coerceAtMost(rest.size), rest.size)
        persistProfiles()
        val sub = (existing ?: Subscription(
            id = subId,
            name = "Firefox VPN",
            url = "firefox://account",
        )).copy(
            name = "Firefox VPN",
            url = "firefox://account",
            kind = Subscription.KIND_FIREFOX,
            lastUpdated = now,
            serverCount = built.size,
        )
        _subscriptions.value = if (existing == null) _subscriptions.value + sub
            else _subscriptions.value.map { if (it.id == subId) sub else it }
        persistSubscriptions()
        store.putString(firefoxAuthKey(subId), Ikev2Profile.sealSecret(auth.toStoredJson()))
        store.remove(FIREFOX_PENDING_AUTH_KEY)
        if (previousActive != null && built.any { it.id == previousActive.id }) {
            setActive(previousActive.id)
        } else if (_activeId.value == null || profile(_activeId.value!!) == null) {
            built.firstOrNull()?.let { setActive(it.id) }
        }
        return sub
    }

    // ── Amnezia account ──────────────────────────────────────────────
    // One on-device WARP identity (sealed in the store, like the
    // Geph secret) plus the BPB-scanned AmneziaWG profiles under a
    // KIND_AMNEZIA subscription. Refresh rescans with the stored
    // identity and settings; the identity itself is never recreated
    // unless the account is removed.

    private fun amneziaWarpKey(subId: String) = "amnezia_warp_$subId"

    /** Saved Amnezia identity + scan settings, if any. */
    fun storedAmneziaWarp(subId: String? = null): AmneziaWarpStored? {
        val id = accountSubId(subId, Subscription.KIND_AMNEZIA)
        val plain = (id?.let { openStoredSecret(amneziaWarpKey(it)) }
            ?: openStoredSecret(AMNEZIA_WARP_PENDING_KEY)) ?: return null
        return AmneziaWarpStored.fromStoredJson(plain)
    }

    /**
     * Keep a freshly registered identity before any profile exists,
     * so a failed scan does not burn another registration (and its
     * rate limit) next time the sheet opens.
     */
    fun savePendingAmneziaWarp(stored: AmneziaWarpStored) {
        store.putString(
            AMNEZIA_WARP_PENDING_KEY,
            Ikev2Profile.sealSecret(stored.toStoredJson()),
        )
    }

    /** Drop the saved Amnezia identity (account removed / replaced). */
    fun clearAmneziaWarp(subId: String? = null) {
        accountSubId(subId, Subscription.KIND_AMNEZIA)
            ?.let { store.remove(amneziaWarpKey(it)) }
        store.remove(AMNEZIA_WARP_PENDING_KEY)
    }

    /**
     * Install or refresh the Amnezia account: [scored] endpoints
     * (best first, with their measured delay) become AmneziaWG
     * profiles under one subscription; the identity and the scan
     * settings that produced them are sealed for the next refresh.
     */
    fun installAmneziaSubscription(
        identity: AmneziaWarpIdentity,
        scored: List<Pair<AmneziaEndpoint, Double?>>,
        settings: AmneziaScanSettings,
        existingSubId: String? = null,
    ): Subscription {
        require(identity.isUsable) { "amnezia subscription: identity is not usable" }
        require(scored.isNotEmpty()) { "amnezia subscription: no endpoints" }
        val existing = existingSubId?.let { id -> _subscriptions.value.firstOrNull { it.id == id } }
            ?: _subscriptions.value.firstOrNull { it.isAmnezia }
        val subId = existing?.id ?: newId()
        val previous = _profiles.value.filter { it.subscriptionId == subId }
        val previousActive = previous.firstOrNull { it.id == _activeId.value }
        val now = currentTimeMillis()
        val junk = if (settings.junkPackets) settings.junkPacketCount else 0
        val built = scored.distinctBy { it.first.display }.mapNotNull { (endpoint, delayMs) ->
            val old = previous.firstOrNull {
                it.address == endpoint.ip && it.port == endpoint.port
            }
            runCatching {
                val name = "Amnezia · ${endpoint.display}"
                val link = ShareLink.build(
                    identity.serverConfig(endpoint, name, junkPacketCount = junk),
                )
                VpnProfile.fromLink(
                    link = link,
                    id = old?.id ?: newId(),
                    addedAt = old?.addedAt ?: now,
                    subscriptionId = subId,
                ).copy(
                    name = name,
                    lastPingMs = delayMs?.toInt() ?: old?.lastPingMs,
                    bytesDown = old?.bytesDown ?: 0,
                    bytesUp = old?.bytesUp ?: 0,
                )
            }.getOrNull()
        }
        if (built.isEmpty()) {
            throw IllegalStateException("amnezia subscription: no profile could be built")
        }
        val anchor = _profiles.value.indexOfFirst { it.subscriptionId == subId }
        val rest = _profiles.value.filterNot { it.subscriptionId == subId }
        _profiles.value = if (anchor < 0) rest + built
            else rest.subList(0, anchor.coerceAtMost(rest.size)) + built +
                rest.subList(anchor.coerceAtMost(rest.size), rest.size)
        persistProfiles()
        val sub = (existing ?: Subscription(
            id = subId,
            name = "Amnezia",
            url = "amnezia://warp",
        )).copy(
            name = "Amnezia",
            url = "amnezia://warp",
            kind = Subscription.KIND_AMNEZIA,
            lastUpdated = now,
            serverCount = built.size,
        )
        _subscriptions.value = if (existing == null) _subscriptions.value + sub
            else _subscriptions.value.map { if (it.id == subId) sub else it }
        persistSubscriptions()
        store.putString(
            amneziaWarpKey(subId),
            Ikev2Profile.sealSecret(
                AmneziaWarpStored(identity, settings.sanitized()).toStoredJson(),
            ),
        )
        store.remove(AMNEZIA_WARP_PENDING_KEY)
        val keepActive = previousActive?.let { old -> built.firstOrNull { it.id == old.id } }
        if (keepActive != null) setActive(keepActive.id)
        else if (_activeId.value == null || profile(_activeId.value!!) == null) {
            setActive(built.first().id)
        }
        return sub
    }

    /**
     * Refresh Amnezia: rescan endpoints with the stored identity and
     * settings (BPB method, through the Xray core) and reinstall the
     * top profiles. A scan that finds nothing keeps the old profiles
     * and fails, instead of emptying the account.
     */
    suspend fun refreshAmneziaSubscription(subId: String): Subscription {
        val stored = storedAmneziaWarp(subId)
            ?: throw IllegalStateException("amnezia subscription: no stored identity")
        val scored = dev.vexa.vpn.data.net.AmneziaWarpScanner
            .scan(stored.identity, stored.settings)
        if (scored.isEmpty()) {
            throw IllegalStateException(
                "amnezia subscription: scan found no working endpoint",
            )
        }
        return installAmneziaSubscription(
            identity = stored.identity,
            scored = scored.map { it.endpoint to it.medianMs },
            settings = stored.settings,
            existingSubId = subId,
        )
    }

    // ── persisted account sessions (Windscribe / Proton) ─────────────
    // Sealed with the same mechanism as profile passwords and kept in
    // the app-private KeyValueStore, keyed by subscription id, so a
    // refresh reuses the session and only an expired one logs in again.

    private fun windscribeSessionKey(subId: String) = "windscribe_session_$subId"

    /**
     * A freshly logged-in session, sealed the moment login succeeds —
     * before the catalog fetch / provisioning that installs the
     * configs. If the sheet is closed (or the process dies) in
     * between, the next open reuses this session instead of asking
     * for the password (and captcha) again. Moved onto the
     * subscription by [installWindscribeSubscription].
     */
    fun savePendingWindscribeSession(session: WindscribeSession) {
        store.putString(
            WINDSCRIBE_PENDING_SESSION_KEY,
            Ikev2Profile.sealSecret(session.toStoredJson()),
        )
    }
    private fun protonAuthKey(subId: String) = "proton_auth_$subId"

    private fun accountSubId(subId: String?, kind: String): String? =
        subId ?: _subscriptions.value.firstOrNull { it.kind == kind }?.id

    /** Saved Windscribe session for [subId] (or the Windscribe sub). */
    fun storedWindscribeSession(subId: String?): WindscribeSession? {
        // Session lives on the WireGuard bucket; any bucket may ask.
        val candidates = listOfNotNull(subId) + _subscriptions.value
            .filter { it.isWindscribe }
            .sortedBy { if (it.windscribeProtocol == "WireGuard") 0 else 1 }
            .map { it.id }
        for (id in candidates.distinct()) {
            val plain = openStoredSecret(windscribeSessionKey(id)) ?: continue
            return windscribeSessionFromStoredJson(plain)
        }
        // Login succeeded but the install never finished (sheet
        // closed mid-fetch): the pending session still counts.
        val pending = openStoredSecret(WINDSCRIBE_PENDING_SESSION_KEY) ?: return null
        return windscribeSessionFromStoredJson(pending)
    }

    /** Drop the saved Windscribe session (expired, or other account). */
    fun clearWindscribeSession(subId: String?) {
        val ids = _subscriptions.value.filter { it.isWindscribe }.map { it.id } +
            listOfNotNull(subId)
        ids.distinct().forEach { store.remove(windscribeSessionKey(it)) }
        store.remove(WINDSCRIBE_PENDING_SESSION_KEY)
    }

    /** Saved Proton guest/account auth for [subId] (or the Proton sub). */
    fun storedProtonAuth(subId: String?): ProtonStoredAuth? {
        val id = accountSubId(subId, Subscription.KIND_PROTON) ?: return null
        val plain = openStoredSecret(protonAuthKey(id)) ?: return null
        return ProtonStoredAuth.fromStoredJson(plain)
    }

    /** Drop the saved Proton auth (expired session). */
    fun clearProtonAuth(subId: String?) {
        val id = accountSubId(subId, Subscription.KIND_PROTON) ?: return
        store.remove(protonAuthKey(id))
    }

    /** Direct <-> over-Aether for a whole account subscription
     *  (Windscribe buckets, Proton). */
    fun setWindscribeOverAether(
        subscriptionId: String,
        overAether: Boolean,
        aetherProfileId: String? = null,
    ) = setAccountMode(
        subscriptionId,
        if (overAether) Subscription.MODE_AETHER else Subscription.MODE_DIRECT,
        aetherProfileId,
    )

    /**
     * Account transport for a whole account subscription:
     * WireGuard direct or over Aether (the Over Aether section
     * switches are the only control). Flips the installed
     * profiles' note meta immediately. A legacy "https" request
     * is recorded as direct; HTTPS-proxy profiles convert back
     * to WireGuard on the next fetch/refresh.
     */
    fun setAccountMode(
        subscriptionId: String,
        mode: String,
        aetherProfileId: String? = null,
    ) {
        val effectiveMode = if (mode.lowercase() == Subscription.MODE_AETHER) {
            Subscription.MODE_AETHER
        } else {
            Subscription.MODE_DIRECT
        }
        val overAether = effectiveMode == Subscription.MODE_AETHER
        val target = _subscriptions.value.firstOrNull { it.id == subscriptionId }
        val accountIds = if (target?.isWindscribe == true) {
            _subscriptions.value
                .filter { it.isWindscribe && it.windscribeUsername == target.windscribeUsername }
                .map { it.id }.toSet()
        } else {
            setOf(subscriptionId)
        }
        _subscriptions.value = _subscriptions.value.map {
            if (it.id in accountIds) it.copy(
                windscribeOverAether = overAether,
                accountTransport = effectiveMode,
                aetherProfileId = aetherProfileId ?: it.aetherProfileId,
            ) else it
        }
        persistSubscriptions()
        _profiles.value = _profiles.value.map { profile ->
            if (profile.subscriptionId !in accountIds) profile
            else dev.vexa.vpn.domain.config.WindscribeMeta.parse(profile.note)
                ?.let {
                    profile.copy(
                        note = it.copy(overAether = overAether, httpsProxy = false).encode(),
                    )
                }
                ?: dev.vexa.vpn.domain.config.ProtonMeta.parse(profile.note)
                    ?.let { (host, _) ->
                        profile.copy(
                            note = dev.vexa.vpn.domain.config.ProtonMeta.encode(host, overAether),
                        )
                    }
                ?: profile
        }
        persistProfiles()
    }

    /**
     * The setup page's per-section over-Aether switches, applied
     * to everything already installed: Windscribe/Proton account
     * subscriptions flip their recorded mode per section
     * (WireGuard profiles flip immediately; legacy HTTPS-proxy
     * profiles convert on their next fetch/refresh), and Tor and
     * Psiphon profiles follow their own section switches.
     * Subscription
     * and Firefox profiles carry no stored flag: their
     * section is read from AetherRoutingState at fetch/connect
     * time (see aetherShape), so nothing needs flipping here.
     * Returns how many subscriptions/profiles changed.
     */
    fun applyAetherRouting(
        routing: dev.vexa.vpn.domain.model.AetherRouting,
    ): Int {
        var changed = 0
        val accountSubs = _subscriptions.value.filter { it.isWindscribe || it.isProton }
        // One call per Windscribe account (buckets move together).
        val seen = mutableSetOf<String>()
        for (sub in accountSubs) {
            val key = if (sub.isWindscribe) "ws:" + sub.windscribeUsername else "pr:" + sub.id
            if (!seen.add(key)) continue
            val enabled = if (sub.isWindscribe) routing.windscribe else routing.proton
            setAccountMode(
                sub.id,
                if (enabled) Subscription.MODE_AETHER else Subscription.MODE_DIRECT,
            )
            changed++
        }
        val tor = routing.tor
        _profiles.value = _profiles.value.map { profile ->
            when (val src = profile.source) {
                is ProfileSource.Tor ->
                    if (src.overAether == tor) profile
                    else { changed++; profile.copy(source = src.copy(overAether = tor)) }
                is ProfileSource.Psiphon ->
                    if (src.settings.overAether == routing.psiphon) profile
                    else {
                        changed++
                        profile.copy(
                            source = src.copy(
                                settings = src.settings.copy(overAether = routing.psiphon),
                            ),
                        )
                    }
                else -> profile
            }
        }
        persistProfiles()
        return changed
    }

    /** Legacy single switch: every section in [enabled]. */
    fun applyOverAetherToAll(enabled: Boolean): Int =
        applyAetherRouting(dev.vexa.vpn.domain.model.AetherRouting.all(enabled))

    fun update(profile: VpnProfile) {
        _profiles.update { list -> list.map { if (it.id == profile.id) profile else it } }
        persistProfiles()
    }

    fun reorder(shownIdsInNewOrder: List<String>) {
        val current = _profiles.value
        val shownSet = shownIdsInNewOrder.toSet()
        val byId = current.associateBy { it.id }
        val newShown = shownIdsInNewOrder.mapNotNull { byId[it] }.iterator()
        _profiles.value = current.map { if (it.id in shownSet && newShown.hasNext()) newShown.next() else it }
        persistProfiles()
    }

    fun rename(id: String, newName: String) {
        profile(id)?.let { update(it.copy(name = newName)) }
    }

    fun remove(id: String) {
        _profiles.value = _profiles.value.filterNot { it.id == id }

        scrubChainMember(id)
        if (_activeId.value == id) setActive(_profiles.value.firstOrNull()?.id)
        persistProfiles()
    }

    private fun scrubChainMember(memberId: String) {
        val affected = _profiles.value.filter {
            it.proxyChainSettings()?.contains(memberId) == true
        }
        if (affected.isEmpty()) return
        val doomed = mutableSetOf<String>()
        _profiles.update { list ->
            list.mapNotNull { p ->
                val ids = p.proxyChainSettings() ?: return@mapNotNull p
                if (memberId !in ids) return@mapNotNull p
                val kept = ids.filterNot { it == memberId }
                if (kept.size < 2) {
                    doomed += p.id
                    null
                } else {
                    VpnProfile.fromProxyChain(
                        memberIds = kept,
                        id = p.id,
                        addedAt = p.addedAt,
                        name = p.name,
                    ).copy(
                        lastPingMs = p.lastPingMs,
                        countryCode = p.countryCode,
                        bytesDown = p.bytesDown,
                        bytesUp = p.bytesUp,
                        subscriptionId = p.subscriptionId,
                    )
                }
            }
        }
        if (_activeId.value in doomed) setActive(_profiles.value.firstOrNull()?.id)
    }

    fun removeAll(predicate: (VpnProfile) -> Boolean) {
        _profiles.value = _profiles.value.filterNot(predicate)
        if (!activeExists()) {
            setActive(_profiles.value.firstOrNull()?.id)
        }
        persistProfiles()
    }

    fun removeDuplicates(): Int {
        val list = _profiles.value
        val keys = list.map { ServerIdentity.of(it) ?: "id:${it.id}" }
        val active = _activeId.value
        val keeper = HashMap<String, Int>()
        list.forEachIndexed { index, profile ->
            val held = keeper[keys[index]]
            if (held == null || (profile.id == active && list[held].id != active)) keeper[keys[index]] = index
        }
        val kept = list.filterIndexed { index, profile -> keeper[keys[index]] == index }
        val removed = list.size - kept.size
        if (removed > 0) {
            _profiles.value = kept
            if (!activeExists()) setActive(kept.firstOrNull()?.id)
            persistProfiles()
        }
        return removed
    }

    fun removeInvalid(): Int {
        val before = _profiles.value.size
        _profiles.value = _profiles.value.filter { keepAsValid(it) }
        val removed = before - _profiles.value.size
        if (removed > 0) {
            if (!activeExists()) {
                setActive(_profiles.value.firstOrNull()?.id)
            }
            persistProfiles()
        }
        return removed
    }

    fun invalidCount(): Int = _profiles.value.count { !keepAsValid(it) }

    private fun keepAsValid(profile: VpnProfile): Boolean {
        if (profile.isManagedTunnel || profile.isProxyChain) return true

        if (!profile.isCustom && !profile.isSingBoxConfig &&
            (profile.address.isBlank() || profile.address == "-" || profile.port <= 0)
        ) {
            return false
        }

        profile.lastPingMs?.let { if (it < 0) return false }
        return runCatching { profile.toXrayConfigJson() }.isSuccess
    }

    fun sortByTestResults() {
        _profiles.value = _profiles.value.sortedWith(
            compareBy(
                { it.lastPingMs?.takeIf { ms -> ms > 0 } ?: Int.MAX_VALUE },
            ),
        )
        persistProfiles()
    }

    fun exportAllPayloads(): String =
        _profiles.value.mapNotNull { it.rawPayload() }.joinToString("\n")

    data class RestoreResult(val subscriptions: Int, val servers: Int)

    fun restoreBackup(subscriptions: List<Subscription>, profiles: List<VpnProfile>, activeId: String?): RestoreResult {
        // A backup from an older build may carry removed-engine
        // subscriptions; never resurrect them (their profiles do not
        // decode any more either). Literals as in loadSubscriptions.
        val subscriptions = subscriptions.filterNot {
            it.kind == "hideme" ||
                (it.isWindscribe && (it.windscribeProtocol == "WStunnel" ||
                    it.windscribeProtocol == "Stealth"))
        }
        val subIds = _subscriptions.value.mapTo(HashSet()) { it.id }
        val subUrls = _subscriptions.value.mapNotNullTo(HashSet()) { it.url.trim().takeIf(String::isNotEmpty) }
        val presentFeeds = HashSet<String>()
        val addedSubs = ArrayList<Subscription>()
        subscriptions.forEach { sub ->
            val url = sub.url.trim()
            when {
                sub.id in subIds -> if (url.isNotEmpty()) presentFeeds += sub.id
                url.isNotEmpty() && url in subUrls -> presentFeeds += sub.id
                else -> {
                    addedSubs += sub
                    subIds += sub.id
                    if (url.isNotEmpty()) subUrls += url
                }
            }
        }
        val ids = _profiles.value.mapTo(HashSet()) { it.id }
        val payloads = _profiles.value.mapNotNullTo(HashSet()) { it.rawPayload() }
        val addedProfiles = ArrayList<VpnProfile>()
        profiles.forEach { p ->
            if (p.subscriptionId in presentFeeds || p.id in ids) return@forEach
            val payload = p.rawPayload()
            if (payload != null && payload in payloads) return@forEach
            // Backup files carry portable-form secrets; bind them to
            // this device before they are persisted.
            val bound = p.migratedSecrets()
            addedProfiles += if (bound.subscriptionId.isEmpty() || bound.subscriptionId in subIds) bound else bound.copy(subscriptionId = "")
            ids += p.id
            if (payload != null) payloads += payload
        }
        if (addedSubs.isNotEmpty()) {
            _subscriptions.update { it + addedSubs }
            persistSubscriptions()
        }
        if (addedProfiles.isNotEmpty()) {
            _profiles.update { it + addedProfiles }
            persistProfiles()
        }
        if (activeId != null && !activeExists() && profile(activeId) != null) setActive(activeId)
        return RestoreResult(addedSubs.size, addedProfiles.size)
    }

    fun getExtra(key: String): String? = store.getString("extra:$key")

    fun putExtra(key: String, value: String?) = store.putString("extra:$key", value)

    fun dnsProfiles(): List<VpnProfile> = _profiles.value.filter {
        it.source is ProfileSource.DnsTunnel || it.source is ProfileSource.MasterDns
    }

    fun setResolvers(id: String, resolvers: List<String>): VpnProfile? {
        val profile = _profiles.value.firstOrNull { it.id == id } ?: return null
        val joined = resolvers.joinToString(",")
        val updated = when (val src = profile.source) {
            is ProfileSource.DnsTunnel -> profile.copy(source = ProfileSource.DnsTunnel(src.settings.copy(resolvers = joined)))
            is ProfileSource.MasterDns -> profile.copy(source = ProfileSource.MasterDns(src.settings.copy(resolvers = resolvers.joinToString("\n"))))
            else -> return null
        }
        update(updated)
        return updated
    }

    fun tunnelDomainOf(profile: VpnProfile): String = when (val src = profile.source) {
        is ProfileSource.DnsTunnel -> src.settings.domain
        is ProfileSource.MasterDns -> src.settings.domains.split(',', '\n').map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        else -> ""
    }

    fun tunnelRecordTypeOf(profile: VpnProfile): String = when (val src = profile.source) {
        is ProfileSource.DnsTunnel -> src.settings.recordType.uppercase()
        else -> "TXT"
    }

    data class ArchiveImport(val added: Int, val duplicates: Int, val skipped: Int)

    fun importArchive(entries: List<ConfigArchive.Entry>): ArchiveImport {
        var added = 0
        var duplicates = 0
        var skipped = 0
        val wireguard = ArrayList<String>()
        val others = ArrayList<ConfigArchive.Entry>()
        entries.forEach { entry ->
            if (!entry.isOvpn && ConfigParser.looksLikeWireguardConf(entry.text)) {
                val name = ConfigParser.wireguardConfName(entry.text).ifBlank { entry.baseName }
                runCatching { ShareLink.build(ConfigParser.parseWireguardConf(entry.text, remark = name)) }
                    .onSuccess { wireguard += it }
                    .onFailure { skipped++ }
            } else {
                others += entry
            }
        }
        others.asReversed().forEach { entry ->
            val text = entry.text
            lastImportDuplicates = 0
            val outcome = runCatching {
                if (entry.isOvpn || OvpnConfig.looksLikeOvpn(text)) {
                    val info = OvpnConfig.inspect(text)
                    require(!info.needsCredentials || info.hasInlineCredentials) { "needs a username and password" }
                    addOvpn(text, name = entry.baseName.ifBlank { info.name }).getOrThrow()
                    1
                } else {
                    importText(text).getOrThrow()
                }
            }
            val dupes = lastImportDuplicates
            duplicates += dupes
            outcome.onSuccess { added += it }.onFailure { if (dupes == 0) skipped++ }
        }
        if (wireguard.isNotEmpty()) {
            lastImportDuplicates = 0
            importText(wireguard.joinToString("\n"))
                .onSuccess { added += it }
                .onFailure { skipped += wireguard.size }
            duplicates += lastImportDuplicates
        }
        return ArchiveImport(added, duplicates, skipped)
    }

    fun setActive(id: String?) {
        _activeId.value = id
        store.putString(KEY_ACTIVE, id)
    }

    fun addUsage(id: String, downDelta: Long, upDelta: Long, persist: Boolean) {
        if (downDelta <= 0 && upDelta <= 0 && !persist) return
        _profiles.update { list ->
            // One indexed copy instead of mapping every profile; a
            // missing id (deleted mid-session) skips the copy entirely.
            val index = list.indexOfFirst { it.id == id }
            if (index < 0) {
                list
            } else {
                val profile = list[index]
                list.toMutableList().apply {
                    this[index] = profile.copy(
                        bytesDown = profile.bytesDown + downDelta,
                        bytesUp = profile.bytesUp + upDelta,
                    )
                }
            }
        }
        if (persist) persistProfiles()
    }

    fun resetUsage(id: String) {
        profile(id)?.let { update(it.copy(bytesDown = 0, bytesUp = 0)) }
    }

    fun setPing(id: String, pingMs: Int?, countryCode: String? = null, persist: Boolean = true) {
        _profiles.update { list ->
            list.map {
                if (it.id == id) it.copy(lastPingMs = pingMs, countryCode = countryCode ?: it.countryCode)
                else it
            }
        }
        if (persist) persistProfiles()
    }

    fun flushProfiles() = persistProfiles()

    fun clearPings(ids: Collection<String>, persist: Boolean = true) {
        if (ids.isEmpty()) return
        val target = ids.toSet()
        _profiles.update { list ->
            list.map { if (it.id in target && it.lastPingMs != null) it.copy(lastPingMs = null) else it }
        }
        if (persist) persistProfiles()
    }

    /**
     * Gate for [warnings] on a subscription: kinds already recorded
     * as confirmed for it pass; the rest need [confirmWarnings] to
     * approve, and that approval is recorded for later unattended
     * updates. No confirmer (auto-update) fails closed.
     */
    private suspend fun confirmImportWarnings(
        subscriptionId: String?,
        warnings: ImportWarningSet,
        confirmWarnings: ImportWarningConfirmer?,
    ): ImportWarningSet {
        if (warnings.isEmpty) return warnings
        val sub = subscriptionId?.let { id -> _subscriptions.value.firstOrNull { it.id == id } }
        val pending = warnings.minusConfirmed(
            insecureTlsConfirmed = sub?.insecureTlsConfirmed == true,
            cleartextConfirmed = sub?.cleartextConfirmed == true,
            rawLeakConfirmed = sub?.rawLeakConfirmed == true,
        )
        if (pending.isEmpty) return warnings
        if (confirmWarnings == null) {
            LogBus.append(
                "W/Subscription update skipped: it needs explicit confirmation " +
                    "(insecure TLS, http download, or raw-config risks) in a manual refresh",
            )
            throw ImportWarningRequiredException(pending)
        }
        if (!confirmWarnings(pending)) throw ImportWarningDeclinedException()
        if (sub != null) recordImportConfirmations(sub.id, pending)
        return warnings
    }

    private fun recordImportConfirmations(subscriptionId: String, confirmed: ImportWarningSet) {
        _subscriptions.value = _subscriptions.value.map {
            if (it.id != subscriptionId) it else it.copy(
                cleartextConfirmed = it.cleartextConfirmed || confirmed.cleartextSubscription,
                insecureTlsConfirmed = it.insecureTlsConfirmed || confirmed.insecureTls,
                rawLeakConfirmed = it.rawLeakConfirmed || confirmed.leakRisks.isNotEmpty(),
            )
        }
        persistSubscriptions()
    }

    suspend fun importPasted(
        text: String,
        confirmWarnings: ImportWarningConfirmer? = null,
        cleartextConfirmed: Boolean = false,
    ): Result<PastedImport> {
        subscriptionUrlIn(text)?.let {
            return importSubscriptionUrl(it, name = null, confirmWarnings = confirmWarnings, cleartextConfirmed = cleartextConfirmed)
        }
        val parsed = runCatching {
            lastImportDuplicates = 0
            val added = importText(text).getOrThrow()
            PastedImport(count = added, subscription = false, duplicates = lastImportDuplicates)
        }
        if (parsed.getOrNull()?.let { it.count > 0 || it.duplicates > 0 } == true) return parsed
        val url = soleUrlIn(text) ?: return parsed
        return importSubscriptionUrl(
            url,
            name = null,
            keepIfUnreachable = false,
            confirmWarnings = confirmWarnings,
            cleartextConfirmed = cleartextConfirmed,
        )
    }

    suspend fun importSubscriptionUrl(
        url: String,
        name: String?,
        keepIfUnreachable: Boolean = true,
        confirmWarnings: ImportWarningConfirmer? = null,
        cleartextConfirmed: Boolean = false,
    ): Result<PastedImport> = runCatching {
        val existing = _subscriptions.value.firstOrNull { it.url.equals(url, ignoreCase = true) }
        // An http:// subscription is confirmed before the
        // subscription is saved or anything is downloaded.
        if (!cleartextConfirmed) {
            confirmImportWarnings(existing?.id, ImportWarnings.forSubscriptionUrl(url), confirmWarnings)
        } else if (existing != null && ImportWarnings.isCleartextHttp(url) && !existing.cleartextConfirmed) {
            recordImportConfirmations(existing.id, ImportWarningSet(cleartextSubscription = true))
        }
        val sub = existing ?: addSubscription(
            name = name?.trim().orEmpty(),
            url = url,
            cleartextConfirmed = ImportWarnings.isCleartextHttp(url),
        )
        val added = updateSubscription(sub.id, confirmWarnings).getOrElse { e ->
            // Declining a fetched-config warning saves nothing: a
            // just-added subscription is removed again, and the
            // decline is reported as itself, not as a fetch failure.
            if (e is ImportWarningDeclinedException || e is ImportWarningRequiredException) {
                if (existing == null) removeSubscription(sub.id)
                throw e
            }
            val savedForLater = existing == null && keepIfUnreachable && e is SubscriptionUnreachableException
            if (existing == null && !savedForLater) removeSubscription(sub.id)
            throw SubscriptionNotFetchedException(
                name = _subscriptions.value.firstOrNull { it.id == sub.id }?.name ?: sub.name,
                savedForLater = savedForLater,
                cause = e,
            )
        }

        val finalName = _subscriptions.value.firstOrNull { it.id == sub.id }?.name ?: sub.name
        PastedImport(count = added, subscription = true, subscriptionName = finalName)
    }

    class SubscriptionUnreachableException(cause: Throwable) : Exception(cause.message, cause)

    /** Warnings need confirmation but nobody can be asked (auto-update). */
    class ImportWarningRequiredException(val warnings: ImportWarningSet) :
        Exception("import warnings need explicit confirmation")

    /** The user saw the import warnings and cancelled; nothing was saved. */
    class ImportWarningDeclinedException :
        Exception("import cancelled at the warning confirmation")

    class SubscriptionNotFetchedException(
        val name: String,
        val savedForLater: Boolean,
        cause: Throwable,
    ) : Exception(cause.message, cause)

    data class PastedImport(
        val count: Int,
        val subscription: Boolean,
        val subscriptionName: String = "",

        val duplicates: Int = 0,
    )

    fun addSubscription(
        name: String,
        url: String,
        userAgent: String? = null,
        cleartextConfirmed: Boolean = false,
    ): Subscription {
        val sub = Subscription(
            id = newId(),
            name = name.ifBlank { url.take(40) },
            url = url.trim(),
            userAgent = userAgent?.trim()?.takeIf { it.isNotBlank() },
            cleartextConfirmed = cleartextConfirmed,
        )
        _subscriptions.value = _subscriptions.value + sub
        persistSubscriptions()
        return sub
    }

    fun addGroup(name: String): Subscription {
        val group = Subscription(id = newId(), name = name.trim().ifBlank { "Group" }, url = "")
        _subscriptions.value = _subscriptions.value + group
        persistSubscriptions()
        return group
    }

    fun moveToGroup(profileId: String, groupId: String) = moveToGroup(listOf(profileId), groupId)

    fun moveToGroup(profileIds: Collection<String>, groupId: String) {
        val ids = profileIds.toSet()
        if (ids.isEmpty()) return
        _profiles.value = _profiles.value.map {
            if (it.id in ids) it.copy(subscriptionId = groupId) else it
        }
        persistProfiles()
    }

    fun removeAll(ids: Collection<String>) {
        val doomed = ids.toSet()
        if (doomed.isEmpty()) return
        _profiles.value = _profiles.value.filterNot { it.id in doomed }
        doomed.forEach { scrubChainMember(it) }
        if (_activeId.value in doomed) setActive(_profiles.value.firstOrNull()?.id)
        persistProfiles()
    }

    fun renameSubscription(id: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        _subscriptions.value = _subscriptions.value.map {
            if (it.id == id) it.copy(name = trimmed) else it
        }
        persistSubscriptions()
    }

    fun editSubscription(
        id: String,
        newName: String,
        userAgent: String?,
        newUrl: String? = null,
        preset: dev.vexa.vpn.domain.config.SubscriptionPreset? = null,
        cleartextConfirmed: Boolean = false,
    ) {
        val trimmedName = newName.trim()
        val trimmedUa = userAgent?.trim()?.takeIf { it.isNotBlank() }
        val trimmedUrl = newUrl?.trim()?.takeIf { it.isNotBlank() }
        _subscriptions.value = _subscriptions.value.map {
            if (it.id != id) it
            else {
                // A new URL is a new provider: earlier warning
                // confirmations do not carry over to it.
                val urlChanged = trimmedUrl != null && trimmedUrl != it.url
                it.copy(
                    name = trimmedName.ifEmpty { it.name },
                    url = trimmedUrl ?: it.url,
                    userAgent = trimmedUa,
                    preset = preset ?: it.preset,
                    cleartextConfirmed = if (urlChanged) cleartextConfirmed
                    else it.cleartextConfirmed || cleartextConfirmed,
                    insecureTlsConfirmed = if (urlChanged) false else it.insecureTlsConfirmed,
                    rawLeakConfirmed = if (urlChanged) false else it.rawLeakConfirmed,
                )
            }
        }
        persistSubscriptions()
    }

    fun looksLikeSubscriptionUrl(text: String): Boolean = subscriptionUrlIn(text) != null

    private fun subscriptionUrlIn(text: String): String? {
        val t = text.withoutFormatChars().trim()
        if (t.isEmpty() || t.any { it.isWhitespace() }) return null
        return t.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }

    private fun soleUrlIn(text: String): String? =
        URL_IN_TEXT.findAll(text.withoutFormatChars())
            .map { it.value.trimEnd(*URL_TRAILING_PUNCTUATION) }
            .filter { it.length > "https://".length }
            .distinct()
            .singleOrNull()

    private fun String.withoutFormatChars(): String = filterNot { it.category == CharCategory.FORMAT }

    private fun reusedIdentities(
        fresh: List<VpnProfile>,
        previous: List<VpnProfile>,
        taken: MutableSet<String>,
    ): List<VpnProfile> {
        if (previous.isEmpty()) return fresh
        fun keys(p: VpnProfile) = listOf(
            p.rawPayload()?.let { "link:$it" },
            "ep:${p.name}|${p.address}|${p.port}",
            "name:${p.name}",
        )

        val byKey = HashMap<String, VpnProfile>()
        for (tier in 0..2) {
            previous.forEach { old ->
                val k = keys(old).getOrNull(tier) ?: return@forEach
                if (k !in byKey) byKey[k] = old
            }
        }
        return fresh.map { p ->
            val old = keys(p).asSequence()
                .filterNotNull()
                .mapNotNull { byKey[it] }
                .firstOrNull { it.id !in taken }
                ?: return@map p
            taken += old.id
            p.copy(
                id = old.id,
                addedAt = old.addedAt,
                lastPingMs = p.lastPingMs ?: old.lastPingMs,
                countryCode = p.countryCode ?: old.countryCode,
                bytesDown = old.bytesDown,
                bytesUp = old.bytesUp,
            )
        }
    }

    private fun commitStaged(subscriptionId: String, staging: String, previous: List<VpnProfile>) {
        _profiles.update { list ->
            val fresh = list.filter { it.subscriptionId == staging }.map { it.copy(subscriptionId = subscriptionId) }
            val placed = reusedIdentities(fresh, previous, mutableSetOf())
            val anchor = list.indexOfFirst { it.subscriptionId == subscriptionId }
            val rest = list.filterNot { it.subscriptionId == subscriptionId || it.subscriptionId == staging }
            val at = if (anchor < 0) {
                rest.size
            } else {
                list.subList(0, anchor).count { it.subscriptionId != staging }
            }
            rest.subList(0, at) + placed + rest.subList(at, rest.size)
        }
        persistProfiles()
    }

    private fun reuseIdentities(subscriptionId: String, previous: List<VpnProfile>) {
        if (previous.isEmpty()) return
        val previousIds = previous.mapTo(HashSet()) { it.id }
        _profiles.update { list ->
            val fresh = list.filter { it.subscriptionId == subscriptionId && it.id !in previousIds }
            if (fresh.isEmpty()) return@update list
            val taken = list.mapNotNullTo(HashSet()) { p -> p.id.takeIf { it in previousIds } }
            val swapped = fresh.zip(reusedIdentities(fresh, previous, taken)).associate { (a, b) -> a.id to b }
            list.map { swapped[it.id] ?: it }
        }
        persistProfiles()
    }

    fun removeSubscription(id: String, alsoRemoveServers: Boolean = true) {
        val removed = _subscriptions.value.firstOrNull { it.id == id }
        _subscriptions.value = _subscriptions.value.filterNot { it.id == id }
        persistSubscriptions()
        // The saved account session belongs to the account: drop it
        // only when no Windscribe bucket of that user remains.
        val sessionStillNeeded = removed?.isWindscribe == true &&
            _subscriptions.value.any {
                it.isWindscribe && it.windscribeUsername == removed.windscribeUsername
            }
        if (!sessionStillNeeded) store.remove(windscribeSessionKey(id))
        store.remove(protonAuthKey(id))
        store.remove(gephSecretKey(id))
        store.remove(amneziaWarpKey(id))
        // Legacy Amnezia Free auth (feature removed): clean old installs.
        store.remove("amnezia_auth_$id")
        if (alsoRemoveServers) removeAll { it.subscriptionId == id }
    }

    fun moveSubscription(fromId: String, toId: String) {
        val list = _subscriptions.value.toMutableList()
        val from = list.indexOfFirst { it.id == fromId }
        val to = list.indexOfFirst { it.id == toId }
        if (from < 0 || to < 0 || from == to) return
        list.add(to, list.removeAt(from))
        _subscriptions.value = list
        persistSubscriptions()
    }

    fun setSubscriptionEnabled(id: String, enabled: Boolean) {
        _subscriptions.value = _subscriptions.value.map {
            if (it.id == id) it.copy(enabled = enabled) else it
        }
        persistSubscriptions()
    }

    /**
     * Refresh a Windscribe/Proton account subscription in place: the
     * saved session re-fetches every server the account may use and
     * the configs are replaced under the same subscription, keeping
     * the Direct/Over-Aether mode and Aether carrier as they are at
     * install time. No login happens while the session is valid; an
     * expired Windscribe session or Proton sign-in is dropped and
     * reported as a failure (the account sheet then asks for login),
     * while an expired Proton guest is replaced by a fresh guest,
     * which needs no credentials. This is what the refresh button on
     * an account card runs — account subscriptions have no fetchable
     * URL (`windscribe://…` / `proton://account` are placeholders).
     */
    private suspend fun refreshAccountSubscription(
        sub: Subscription,
        confirmWarnings: ImportWarningConfirmer? = null,
    ): Result<Int> =
        withContext(Dispatchers.IO) {
            try {
                val count = if (sub.isWhiteDns) {
                    // Panel link account: refresh is a re-fetch of the link.
                    installWhiteDnsSubscription(sub.url, existingSubId = sub.id, confirmWarnings = confirmWarnings)
                        .getOrThrow().serverCount
                } else if (sub.isRakhsh) {
                    reinstallRakhshSubscription(sub.id)
                } else if (sub.isLantern) {
                    installLanternSubscription().serverCount
                } else if (sub.isGeph) {
                    // No server list to re-fetch: the core fetches
                    // exits itself. Refresh just proves the sealed
                    // secret is still there and reinstalls the pin.
                    val profile = _profiles.value.firstOrNull { it.subscriptionId == sub.id }
                    val settings = profile?.gephSettings() ?: GephProfile()
                    installGephSubscription(settings, existingSubId = sub.id).serverCount
                } else if (sub.isFirefox) {
                    // Sealed refresh token re-fetches quota + servers;
                    // no login while it stays valid. Only a dead token
                    // is dropped (sheet then asks for sign-in again).
                    val stored = storedFirefoxAuth(sub.id)
                        ?: throw IllegalStateException("firefox subscription: sign in to refresh")
                    try {
                        val result = FirefoxApi().fetchAccount(stored)
                        installFirefoxSubscription(
                            auth = result.auth,
                            servers = result.servers,
                            existingSubId = sub.id,
                        ).serverCount
                    } catch (e: FirefoxException) {
                        if (e.error == FirefoxError.EXPIRED) clearFirefoxAuth(sub.id)
                        throw e
                    }
                } else if (sub.isAmnezia) {
                    refreshAmneziaSubscription(sub.id).serverCount
                } else if (sub.isWindscribe) {
                    val stored = storedWindscribeSession(sub.id)
                        ?: throw IllegalStateException("windscribe subscription: sign in to refresh")
                    val api = WindscribeApi()
                    try {
                        val session = api.refreshSession(stored)
                        val entries = api.provisionAll(session, api.fetchCatalog(session))
                        // Re-read: the mode may have changed while fetching.
                        val current = _subscriptions.value.firstOrNull { it.id == sub.id } ?: sub
                        installWindscribeSubscription(
                            username = session.username,
                            premium = session.premium,
                            overAether = current.windscribeOverAether,
                            entries = entries,
                            trafficUsedBytes = session.trafficUsedBytes,
                            trafficMaxBytes = session.trafficMaxBytes,
                            existingSubId = sub.id,
                            session = session,
                            aetherProfileId = current.aetherProfileId,
                            mode = current.accountMode,
                        )
                        _subscriptions.value
                            .filter { it.isWindscribe && it.windscribeUsername == session.username }
                            .sumOf { it.serverCount }
                    } catch (e: WindscribeException) {
                        // Only a dead session is dropped; a network
                        // failure keeps it for the next refresh.
                        if (e.error == WindscribeError.AUTH) clearWindscribeSession(sub.id)
                        throw e
                    }
                } else {
                    val stored = storedProtonAuth(sub.id)
                        ?: throw IllegalStateException("proton subscription: sign in to refresh")
                    val api = ProtonApi()
                    var auth: ProtonStoredAuth? = stored
                    val result = try {
                        if (stored.guest) {
                            api.fetchGuest(stored.uid, stored.token, sub.accountMode)
                        } else {
                            api.fetchServers(stored.cookies, stored.userAgent, sub.accountMode)
                        }
                    } catch (e: ProtonException) {
                        if (e.error == ProtonError.EXPIRED || e.error == ProtonError.NOT_SIGNED_IN) {
                            clearProtonAuth(sub.id)
                        }
                        if (stored.guest && e.error == ProtonError.EXPIRED) {
                            // Fresh guest on a clean instance: the old
                            // one still holds the dead uid/token.
                            val freshApi = ProtonApi()
                            val fresh = freshApi.createGuest(mode = sub.accountMode)
                            auth = freshApi.currentGuestAuth
                            fresh
                        } else {
                            throw e
                        }
                    }
                    val current = _subscriptions.value.firstOrNull { it.id == sub.id } ?: sub
                    installProtonSubscription(
                        entries = result.entries,
                        premium = result.premium,
                        overAether = current.windscribeOverAether,
                        existingSubId = sub.id,
                        auth = auth,
                        aetherProfileId = current.aetherProfileId,
                        mode = current.accountMode,
                    ).serverCount
                }
                Result.success(count)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun updateSubscription(
        id: String,
        confirmWarnings: ImportWarningConfirmer? = null,
    ): Result<Int> {
        val known = _subscriptions.value.firstOrNull { it.id == id }
        if (known != null && known.isAccount) {
            return refreshAccountSubscription(known, confirmWarnings)
        }
        // Plain subscription link: when the subscriptions section
        // runs over Aether the whole fetch (primary, fallback UAs,
        // sing-box side fetches) travels through one carrier; a
        // carrier that cannot start fails the update instead of
        // fetching direct.
        return try {
            dev.vexa.vpn.core.AetherCarrier.routed(
                dev.vexa.vpn.domain.model.AetherRouteTarget.Subscriptions,
            ) { updateSubscriptionInner(id, confirmWarnings) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun updateSubscriptionInner(
        id: String,
        confirmWarnings: ImportWarningConfirmer? = null,
    ): Result<Int> {
        val known = _subscriptions.value.firstOrNull { it.id == id }
        // An http:// download is confirmed before it starts; with
        // no confirmer (auto-update) and no recorded confirmation
        // this fails closed and nothing is fetched.
        if (known != null && known.url.isNotBlank()) {
            try {
                confirmImportWarnings(id, ImportWarnings.forSubscriptionUrl(known.url), confirmWarnings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }
        return withContext(Dispatchers.IO) {
        try {
            val sub = _subscriptions.value.firstOrNull { it.id == id }
                ?: throw IllegalArgumentException("unknown subscription")

            if (sub.url.isBlank()) return@withContext Result.success(0)
            val primaryUa = resolveUa(sub.userAgent)
            val response = runCatching { fetch(sub.url, primaryUa) }
                .getOrElse { throw SubscriptionUnreachableException(it) }
            val body = response.body
            val fetchedBodies = mutableListOf(body)
            var meta = SubscriptionHeaders.parse(response.headers)

            val previous = _profiles.value.filter { it.subscriptionId == id }

            val previousActive = _activeId.value

            val staging = STAGING + id
            val first = importText(body, subscriptionId = staging)
            var added = first.getOrElse { 0 }
            var answeredUa = primaryUa
            if (added == 0) {
                val fallbackUas = (
                    listOf(if (primaryUa.startsWith(V2RAYNG_UA_PREFIX)) ALT_UA else DEFAULT_UA) + SING_BOX_UAS
                ).filter { it != primaryUa }
                val seenBodies = mutableSetOf(body)
                for (fallbackUa in fallbackUas) {
                    val retry = runCatching { fetch(sub.url, fallbackUa) }.getOrNull() ?: continue
                    if (!seenBodies.add(retry.body)) continue
                    added = importText(retry.body, subscriptionId = staging).getOrElse { 0 }
                    if (added > 0) {
                        fetchedBodies += retry.body
                        answeredUa = fallbackUa
                        if (!SubscriptionHeaders.parse(retry.headers).isEmpty) {
                            meta = SubscriptionHeaders.parse(retry.headers)
                        }
                        break
                    }
                }
            }

            if (added == 0) {
                _profiles.update { list -> list.filterNot { it.subscriptionId == staging } }
                persistProfiles()
                throw first.exceptionOrNull() ?: IllegalArgumentException("no supported configs found")
            }

            if (answeredUa.startsWith(V2RAYNG_UA_PREFIX)) {
                added += runCatching { addMissingProtocols(id, staging, sub.url, fetchedBodies) }.getOrDefault(0)
            }

            // Fetched configs (insecure TLS / raw-config risks) are
            // confirmed before they replace the old servers;
            // declining or unattended auto-update keeps the old
            // servers and commits nothing.
            val clearedWarnings = try {
                confirmImportWarnings(
                    id,
                    fetchedBodies.fold(ImportWarningSet()) { acc, fetched ->
                        acc + ImportWarnings.forFetchedBody(fetched)
                    },
                    confirmWarnings,
                )
            } catch (e: Exception) {
                _profiles.update { list -> list.filterNot { it.subscriptionId == staging } }
                persistProfiles()
                throw e
            }

            commitStaged(id, staging, previous)

            previous.firstOrNull { it.id == previousActive && SingBoxOnlyServers.isPlaceholder(it) }?.let { old ->
                _profiles.value
                    .firstOrNull { it.subscriptionId == id && it.name == old.name && SingBoxOnlyServers.isPlaceholder(it) }
                    ?.let { setActive(it.id) }
            }

            added += replaceSingBoxPlaceholders(id, sub.url, clearedWarnings)
            reuseIdentities(id, previous)
            val activeNow = _activeId.value
            when {
                previousActive == null -> Unit
                profile(previousActive) != null -> if (activeNow != previousActive) setActive(previousActive)
                activeNow != null && activeNow != previousActive && profile(activeNow) != null -> Unit
                else -> {
                    val name = previous.firstOrNull { it.id == previousActive }?.name
                    val fresh = _profiles.value.filter { it.subscriptionId == id }
                    setActive((fresh.firstOrNull { it.name == name } ?: fresh.firstOrNull() ?: _profiles.value.firstOrNull())?.id)
                }
            }
            _subscriptions.value = _subscriptions.value.map {
                if (it.id == id) {
                    it.withMeta(meta).copy(lastUpdated = currentTimeMillis(), serverCount = added)
                } else {
                    it
                }
            }
            persistSubscriptions()
            Result.success(added)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        }
    }

    private fun addMissingProtocols(
        subscriptionId: String,
        staging: String,
        url: String,
        fetchedBodies: MutableList<String>,
    ): Int {
        val staged = _profiles.value.filter { it.subscriptionId == staging }
        if (staged.isEmpty() || staged.any { SingBoxOnlyServers.isPlaceholder(it) }) return 0
        val families = staged.mapNotNullTo(HashSet()) { SingBoxOnlyServers.familyOf(it) }
        if (families.isEmpty()) return 0
        val body = fetchSingBox(url, quick = true) ?: return 0
        val extra = STAGING + EXTRA + subscriptionId
        val savedDuplicates = lastImportDuplicates
        return try {
            if (importText(body, subscriptionId = extra).getOrElse { 0 } <= 0) return 0
            val endpoints = staged.mapTo(HashSet()) { "${it.address.lowercase()}:${it.port}" }
            val keep = _profiles.value.filter { candidate ->
                candidate.subscriptionId == extra &&
                    !SingBoxOnlyServers.isPlaceholder(candidate) &&
                    SingBoxOnlyServers.familyOf(candidate)?.let { it !in families } == true &&
                    "${candidate.address.lowercase()}:${candidate.port}" !in endpoints
            }.mapTo(HashSet()) { it.id }
            if (keep.isEmpty()) return 0
            fetchedBodies += body
            _profiles.update { list ->
                list.mapNotNull { profile ->
                    when {
                        profile.subscriptionId != extra -> profile
                        profile.id in keep -> profile.copy(subscriptionId = staging)
                        else -> null
                    }
                }
            }
            keep.size
        } finally {
            lastImportDuplicates = savedDuplicates
            _profiles.update { list -> list.filterNot { it.subscriptionId == extra } }
            persistProfiles()
        }
    }

    private fun replaceSingBoxPlaceholders(
        subscriptionId: String,
        url: String,
        clearedWarnings: ImportWarningSet,
    ): Int {
        val imported = _profiles.value.filter { it.subscriptionId == subscriptionId }
        val placeholders = imported.filter { SingBoxOnlyServers.isPlaceholder(it) }
        if (placeholders.isEmpty()) return 0
        val body = fetchSingBox(url) ?: return 0
        // This extra fetch must not smuggle in a warning kind the
        // user has not confirmed; if it would, keep the
        // placeholders instead of committing unwarned configs.
        val pending = ImportWarnings.forFetchedBody(body).minusConfirmed(
            insecureTlsConfirmed = clearedWarnings.insecureTls,
            cleartextConfirmed = true,
            rawLeakConfirmed = clearedWarnings.leakRisks.isNotEmpty(),
        )
        if (!pending.isEmpty) {
            LogBus.append("W/Subscription sing-box servers skipped: unconfirmed import warnings")
            return 0
        }
        if (SingBoxJson.shapeOf(body) == SingBoxJson.Shape.None) return 0
        val missing = SingBoxOnlyServers.missing(imported, SingBoxJson.servers(body))
        if (missing.isEmpty()) return 0
        val now = currentTimeMillis()
        val fresh = missing.map {
            VpnProfile.fromSingBox(server = it, id = newId(), addedAt = now, subscriptionId = subscriptionId)
        }
        val activeIndex = placeholders.indexOfFirst { it.id == _activeId.value }
        _profiles.value = SingBoxOnlyServers.splice(_profiles.value, placeholders, fresh)
        persistProfiles()
        if (activeIndex >= 0) {
            setActive(fresh.getOrNull(activeIndex)?.takeIf { fresh.size == placeholders.size }?.id ?: fresh.first().id)
        }
        return fresh.size - placeholders.size
    }

    private fun Subscription.withMeta(meta: SubscriptionMeta): Subscription {
        val unnamed = name.isBlank() || name == url.take(40)
        return copy(
            name = if (unnamed && meta.title != null) meta.title else name,
            upload = meta.upload,
            download = meta.download,
            total = meta.total,
            expireAt = meta.expireAt,
            title = meta.title,
            updateIntervalHours = meta.updateIntervalHours,
            supportUrl = meta.supportUrl,
            webPageUrl = meta.webPageUrl,
        )
    }

    fun dueSubscriptions(globalIntervalHours: Int, nowMs: Long = currentTimeMillis()): List<Subscription> =
        // Account subscriptions refresh on demand (card button /
        // update-all), not in the background: re-fetching registers
        // fresh WireGuard keys / a Proton certificate each time.
        _subscriptions.value.filter {
            !it.isAccount &&
                SubscriptionSchedule.isDue(it, globalIntervalHours, nowMs)
        }

    suspend fun updateDueSubscriptions(globalIntervalHours: Int): Int {
        var ok = 0
        dueSubscriptions(globalIntervalHours).forEach { sub ->
            // Unattended updates never fetch an http://
            // subscription, even one confirmed once manually:
            // cleartext answers can be read/forged on the path,
            // so http refreshes stay manual-only.
            if (ImportWarnings.isCleartextHttp(sub.url)) {
                LogBus.append(
                    "W/Subscription auto-update skipped: http:// subscriptions " +
                        "only refresh manually",
                )
                return@forEach
            }
            if (updateSubscription(sub.id).isSuccess) ok++
        }
        return ok
    }

    suspend fun updateAllSubscriptions(confirmWarnings: ImportWarningConfirmer? = null): Int {
        var total = 0
        // Windscribe buckets refresh as one account: one fetch
        // reinstalls every protocol sub, so dedupe by username.
        val seenWindscribe = mutableSetOf<String>()
        _subscriptions.value.filter { it.enabled }.forEach { sub ->
            if (sub.isWindscribe && !seenWindscribe.add(sub.windscribeUsername)) {
                return@forEach
            }
            updateSubscription(sub.id, confirmWarnings).onSuccess { total += it }
        }
        return total
    }

    private fun fetch(url: String, userAgent: String? = null, quick: Boolean = false): HttpTextResponse {
        val ua = resolveUa(userAgent)
        val connectMs = if (quick) 8_000 else 15_000
        val readMs = if (quick) 12_000 else 20_000
        // Fail closed: while a VPN session is up or coming up, never
        // fall back to a direct fetch — that would hand the real IP
        // (and the subscription URL/token) to the provider, including
        // from the unattended auto-update job. Through the tunnel
        // SOCKS when connected; a plain socket only when no session
        // is active or the tunnel carries this app itself
        // (OpenConnect/IKEv2). When the subscriptions section runs
        // over Aether, the fetch must name the running carrier's
        // port instead (callers wrap in AetherCarrier.routed); no
        // carrier means no fetch, never a direct one. DoH stays
        // for core downloads only.
        val tunnelPort = dev.vexa.vpn.core.AetherCarrier.socksPortFor(
            dev.vexa.vpn.domain.model.AetherRouteTarget.Subscriptions,
            "Subscription fetch",
        )
        return httpGetResponse(
            url, userAgent = ua, socksPort = tunnelPort,
            connectTimeoutMs = connectMs, readTimeoutMs = readMs,
        )
    }

    private fun fetchSingBox(url: String, quick: Boolean = false): String? {
        var firstAnswer: String? = null
        for (ua in SING_BOX_UAS) {
            val body = runCatching { fetch(url, ua, quick).body }.getOrNull() ?: break
            if (SingBoxJson.shapeOf(body) != SingBoxJson.Shape.None) return body
            if (firstAnswer == null) firstAnswer = body
        }
        return firstAnswer
    }

    private fun resolveUa(userAgent: String?): String =
        userAgent?.trim()?.takeIf { it.isNotBlank() }
            ?.let { if (it == LEGACY_SING_BOX_UA) SING_BOX_UA else it }
            ?: DEFAULT_UA

    private fun persistProfiles() {
        profileWrites.trySend(_profiles.value)
    }

    private fun persistSubscriptions() {
        subscriptionWrites.trySend(_subscriptions.value)
    }

    private fun loadProfiles(): List<VpnProfile> {
        val raw = store.getString(KEY_PROFILES) ?: return emptyList()
        // Removed engines: profiles saved by older builds carry
        // source types this build no longer knows. Drop them before
        // decoding (instead of failing the whole list into salvage)
        // and repair any chain that referenced them.
        val (keptRaw, removedIds) = dropRemovedProfiles(raw)
        val loaded = runCatching { json.decodeFromString<List<VpnProfile>>(keptRaw) }.getOrElse { salvage(keptRaw, it) }
            .filterNot { it.subscriptionId.startsWith(STAGING) }
        // Recover installs already saved with duplicate profile ids
        // (Firefox refresh once reused one id for repeated edges):
        // keep the first of each id instead of crashing the grid.
        val deduped = loaded.distinctBy { it.id }
        val repaired = repairChainsAfterRemoval(deduped, removedIds)
        if (removedIds.isNotEmpty()) droppedRemovedOnLoad = true
        if (repaired.size != loaded.size || removedIds.isNotEmpty()) {
            store.putString(KEY_PROFILES, json.encodeToString(repaired))
            if (removedIds.isNotEmpty()) {
                LogBus.append("I/Servers removed ${removedIds.size} saved servers of removed engines")
            }
            if (deduped.size != loaded.size) {
                LogBus.append("I/Servers removed ${loaded.size - deduped.size} duplicate saved servers")
            }
        }
        return relabelCrossChains(moveWarpToAether(repairOpenVpnType(migrateProfileSecrets(repaired))))
    }

    /**
     * The saved-profile JSON with removed-engine and removed
     * locked-config entries taken out, plus their ids. The
     * source-type literals are the migration contract with older
     * builds; nothing else may use them. Locked configs were
     * removed as a feature, so a profile saved by an older build
     * (a `sealed` source, or the old locked flag) is dropped here
     * instead of failing the whole list decode.
     */
    private fun dropRemovedProfiles(raw: String): Pair<String, Set<String>> {
        val entries = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull()
            ?: return raw to emptySet()
        val removedIds = mutableSetOf<String>()
        val kept = entries.filter { entry ->
            val obj = entry as? JsonObject ?: return@filter true
            val type = ((obj["source"] as? JsonObject)?.get("type") as? JsonPrimitive)
                ?.contentOrNull
            val wasLocked = (obj["isLocked"] as? JsonPrimitive)?.contentOrNull == "true"
            if (type == "ws_tunnel" || type == "hideme" || type == "sealed" || wasLocked) {
                (obj["id"] as? JsonPrimitive)?.contentOrNull?.let { removedIds += it }
                false
            } else {
                true
            }
        }
        if (kept.size == entries.size) return raw to emptySet()
        return JsonArray(kept).toString() to removedIds
    }

    /**
     * Chains that referenced a removed profile: proxy chains lose
     * the member (and are dropped below two members, like
     * scrubChainMember), cross chains referencing one are dropped.
     * Iterated, since dropping a chain can doom a chain around it.
     */
    private fun repairChainsAfterRemoval(
        profiles: List<VpnProfile>,
        removedIds: Set<String>,
    ): List<VpnProfile> {
        if (removedIds.isEmpty()) return profiles
        var gone = removedIds
        var current = profiles
        while (true) {
            var changed = false
            val next = current.mapNotNull { profile ->
                val memberIds = profile.proxyChainSettings()
                if (memberIds != null) {
                    val kept = memberIds.filterNot { it in gone }
                    when {
                        kept.size == memberIds.size -> profile
                        kept.size < 2 -> {
                            changed = true
                            gone = gone + profile.id
                            null
                        }
                        else -> {
                            changed = true
                            VpnProfile.fromProxyChain(
                                memberIds = kept,
                                id = profile.id,
                                addedAt = profile.addedAt,
                                name = profile.name,
                            ).copy(
                                lastPingMs = profile.lastPingMs,
                                countryCode = profile.countryCode,
                                bytesDown = profile.bytesDown,
                                bytesUp = profile.bytesUp,
                                subscriptionId = profile.subscriptionId,
                            )
                        }
                    }
                } else {
                    val cross = profile.crossChainSettings()
                    if (cross != null && (cross.first in gone || cross.second in gone)) {
                        changed = true
                        gone = gone + profile.id
                        null
                    } else {
                        profile
                    }
                }
            }
            current = next
            if (!changed) return current
        }
    }

    /**
     * Rewrite legacy-sealed profile secrets (IKEv2 fields) in
     * device-bound form on first load, persisting
     * only when something actually changed. A profile whose secret
     * cannot be migrated is kept byte-identical (see
     * [AtRestSecret.migrated]), so this never loses a credential.
     */
    private fun migrateProfileSecrets(profiles: List<VpnProfile>): List<VpnProfile> {
        if (!AtRestSecret.platformBacked) return profiles
        val migrated = profiles.map { it.migratedSecrets() }
        if (migrated != profiles) {
            runCatching { store.putString(KEY_PROFILES, json.encodeToString(migrated)) }
                .onSuccess {
                    LogBus.append("I/Servers stored secrets re-sealed with the device key")
                }
                .onFailure {
                    dev.vexa.vpn.crypto.SealAlerts.report(
                        dev.vexa.vpn.crypto.SealFailureKind.Migration, KEY_PROFILES,
                    )
                    LogBus.append("E/Servers could not persist re-sealed secrets: ${it.message}")
                }
        }
        return migrated
    }

    private fun moveWarpToAether(profiles: List<VpnProfile>): List<VpnProfile> {
        var changed = false
        val moved = profiles.map { profile ->
            val link = (profile.source as? ProfileSource.Link)?.link ?: return@map profile
            val server = runCatching { ConfigParser.parse(link) }.getOrNull()?.takeIf { it.isWarp } ?: return@map profile
            changed = true
            VpnProfile.fromAether(
                dev.vexa.vpn.domain.config.AetherWarp.fromServer(server),
                profile.id,
                profile.addedAt,
                profile.name,
                profile.subscriptionId,
            ).copy(note = profile.note, bytesDown = profile.bytesDown, bytesUp = profile.bytesUp)
        }
        if (changed) {
            store.putString(KEY_PROFILES, json.encodeToString(moved))
            LogBus.append("I/Servers old WARP servers now run on the Aether core")
        }
        return moved
    }

    private fun relabelCrossChains(profiles: List<VpnProfile>): List<VpnProfile> {
        val names = profiles.associate { it.id to it.name }
        return profiles.map { profile ->
            val (innerId, outerId) = profile.crossChainSettings() ?: return@map profile
            profile.copy(transportLabel = VpnProfile.crossChainLabel(names[innerId].orEmpty(), names[outerId].orEmpty()))
        }
    }

    private fun salvage(raw: String, problem: Throwable): List<VpnProfile> {
        store.putString(KEY_PROFILES_UNREAD, raw)
        val entries = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull().orEmpty()
        val kept = entries.mapNotNull { runCatching { json.decodeFromJsonElement(VpnProfile.serializer(), it) }.getOrNull() }
        LogBus.append("E/Servers ${entries.size - kept.size} of ${entries.size} saved servers could not be read: ${problem.message?.lineSequence()?.firstOrNull()}")
        return kept
    }

    private fun repairOpenVpnType(profiles: List<VpnProfile>): List<VpnProfile> {
        var changed = false
        val repaired = profiles.map { profile ->
            val json = when (val source = profile.source) {
                is ProfileSource.SingBox -> source.json
                is ProfileSource.SingBoxConfig -> source.json
                else -> return@map profile
            }
            if (!json.contains("\"openvpn\"")) return@map profile
            val fixed = SingBoxJson.retypeOpenVpn(json) ?: return@map profile
            changed = true
            when (profile.source) {
                is ProfileSource.SingBox -> profile.copy(source = ProfileSource.SingBox(fixed))
                else -> profile.copy(source = ProfileSource.SingBoxConfig(fixed))
            }
        }
        if (changed) {
            store.putString(KEY_PROFILES, json.encodeToString(repaired))
        }
        return repaired
    }

    private fun loadSubscriptions(): List<Subscription> {
        val raw = store.getString(KEY_SUBS) ?: return emptyList()
        val loaded = runCatching { json.decodeFromString<List<Subscription>>(raw) }
            .getOrDefault(emptyList())
        // Removed account/series: hide.me subscriptions and the
        // Windscribe WStunnel/Stealth protocol buckets are dropped
        // with their sealed tokens (their profiles were already
        // dropped in loadProfiles). The kind/protocol literals are
        // the migration contract with older builds.
        val kept = loaded.filterNot {
            it.kind == "hideme" ||
                (it.isWindscribe && (it.windscribeProtocol == "WStunnel" ||
                    it.windscribeProtocol == "Stealth"))
        }
        if (kept.size != loaded.size) {
            droppedRemovedOnLoad = true
            loaded.filter { it.kind == "hideme" }
                .forEach { store.remove("hideme_auth_${it.id}") }
            LogBus.append("I/Servers removed ${loaded.size - kept.size} subscriptions of removed engines")
        }
        store.remove("hideme_auth_pending")
        // Amnezia Free was removed: an existing subscription of that
        // kind becomes a plain subscription (its AmneziaWG profiles
        // stay usable; the placeholder URL is blanked so refresh is
        // a no-op instead of fetching a dead scheme).
        val migrated = kept.map {
            if (it.kind == "amnezia-free") it.copy(kind = "", url = "") else it
        }
        if (migrated != loaded) {
            store.putString(KEY_SUBS, json.encodeToString(migrated))
        }
        return migrated
    }

    companion object {
        private const val PREFS = "vexa_configs"
        private const val WINDSCRIBE_PENDING_SESSION_KEY = "windscribe_session_pending"
        private const val FIREFOX_PENDING_AUTH_KEY = "firefox_auth_pending"
        private const val KEY_PROFILES = "profiles"
        private const val KEY_PROFILES_UNREAD = "profiles_unread"
        private const val KEY_SUBS = "subscriptions"
        private const val KEY_ACTIVE = "active_id"
        private const val KEY_AUTO_PICK = "auto_pick:"
        private const val STAGING = "staging:"

        private const val EXTRA = "extra:"

        val DEFAULT_UA = "v2rayNG/${AppInfo.versionName}"

        val ALT_UA = "Vexa/${AppInfo.versionName}"

        const val SING_BOX_UA = "SFA (sing-box 1.14.4; language en_US)"

        const val SING_BOX_UA_VERSIONED = "SFA/1.14.4 (612; sing-box 1.14.4; language en_US)"

        const val LEGACY_SING_BOX_UA = "SFA/1.14.4 (sing-box 1.14.4)"

        val SING_BOX_UAS = listOf(SING_BOX_UA, SING_BOX_UA_VERSIONED)

        const val V2RAYNG_UA_PREFIX = "v2rayNG/"

        private val URL_IN_TEXT = Regex("""https?://[^\s<>"'«»]+""", RegexOption.IGNORE_CASE)

        private val URL_TRAILING_PUNCTUATION = charArrayOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '،', '؛')
    }
}

/**
 * Note meta for a Rakhsh route profile: the first line is
 * `rakhsh|v1|<carrier>|<address>`, everything after it is the full
 * mosi VPN entry TOML the profile was installed from. The TOML holds
 * the tunnel token/secret, so it lives only in the profile note (the
 * shareable payload stays the harmless `rakhsh://<carrier>` link).
 */
object RakhshMeta {
    data class Parsed(val route: RakhshToml.Route, val toml: String)

    fun encode(route: RakhshToml.Route, toml: String): String =
        "rakhsh|v1|${route.carrier}|${route.address}\n${toml.trim()}"

    fun parse(note: String?): Parsed? {
        val text = note?.trim() ?: return null
        val nl = text.indexOf('\n')
        if (nl <= 0) return null
        val parts = text.substring(0, nl).trim().split('|')
        if (parts.size != 4 || parts[0] != "rakhsh" || parts[1] != "v1") return null
        val carrier = parts[2].trim()
        val address = parts[3].trim()
        if (carrier.isEmpty() || address.isEmpty()) return null
        val toml = text.substring(nl + 1).trim()
        if (toml.isEmpty()) return null
        return Parsed(RakhshToml.Route(carrier, address), toml)
    }
}

/**
 * Defensive, line-oriented handling of the mosi VPN (Rakhsh) entry
 * TOML, modelled on that app's Routes/ConfigCheck: the generator's
 * TOML subset is parsed without a TOML library, rewrites touch only
 * the lines they must, and everything else (token, secrets, routing)
 * is carried through byte-for-byte.
 *
 * A route is a link: the top-level `carrier` + `tunnel_connect` is
 * the primary, `backup_connect` adds addresses on the same carrier,
 * and every `[[link]]` adds another carrier (wss / quicv2 / kcp /
 * tcp in the usual four-route config). [promote] pins one route as
 * primary for a run while keeping the rest as failover links.
 */
object RakhshToml {

    data class Route(val carrier: String, val address: String) {
        val key: String get() = "$carrier|$address"

        val host: String
            get() = address.substringBeforeLast(':').trim('[', ']').ifBlank { address }

        val port: Int
            get() = address.substringAfterLast(':').toIntOrNull()
                ?.takeIf { it in 1..65535 } ?: 0
    }

    const val REQUIRED_LISTEN = "127.0.0.1:1080"
    private const val MAX_CONFIG_BYTES = 256 * 1024
    private val ALLOWED_CARRIERS = setOf("tcp", "tls", "ws", "wss", "kcp", "udp")
    private val FORBIDDEN_SECTIONS = setOf("forward", "openvpn", "dns")
    private val FORBIDDEN_TOP_KEYS = setOf(
        "tunnel_listen", "control_socket", "listen", "socks_listen",
        "http_listen", "metrics_listen", "admin_listen",
    )
    private val OVERRIDE_KEYS = listOf(
        "sni", "ws_path", "ws_credential", "decoy", "edge_ip",
        "tls_fingerprint", "quic_mask", "quic_version", "reliability",
    )

    private fun carrierAllowed(carrier: String): Boolean =
        carrier.lowercase() in ALLOWED_CARRIERS || carrier.lowercase().startsWith("quic")

    /** All routes in config preference order; empty if none parse. */
    fun parseRoutes(text: String): List<Route> {
        val doc = Doc.parse(text)
        val routes = mutableListOf<Route>()
        val carrier = doc.top["carrier"]?.value
        val primary = doc.top["tunnel_connect"]?.value ?: doc.top["connect"]?.value
        if (!carrier.isNullOrBlank() && !primary.isNullOrBlank()) {
            routes += Route(carrier, primary)
            for (addr in doc.backupConnect) routes += Route(carrier, addr)
        }
        for (link in doc.links) {
            val c = link.values["carrier"]?.value
            val a = link.values["addr"]?.value
            if (!c.isNullOrBlank() && !a.isNullOrBlank()) routes += Route(c, a)
        }
        return routes.distinctBy { it.key }.take(16)
    }

    /**
     * First problem with a pasted entry config, or null when it is the
     * one shape the phone may run: entry role, secrets present, crypto
     * on, exactly one loopback mixed inbound, routing ending in the
     * tunnel, and nothing else that can listen or leak direct.
     */
    fun validate(text: String): String? {
        if (text.isBlank()) return "rakhsh config: the config is empty"
        if (text.encodeToByteArray().size > MAX_CONFIG_BYTES) {
            return "rakhsh config: larger than ${MAX_CONFIG_BYTES / 1024} KB"
        }
        if (text.contains('\u0000')) return "rakhsh config: contains NUL bytes"
        val doc = Doc.parse(text)
        val top = doc.top.mapValues { it.value.value }
        for (section in doc.sections) {
            if (section in FORBIDDEN_SECTIONS || section.startsWith("forward") ||
                section.startsWith("openvpn")
            ) {
                return "rakhsh config: section [$section] is not allowed in a phone entry config"
            }
        }
        if (top["role"] != "entry") {
            return "rakhsh config: role must be \"entry\" (paste the phone entry config)"
        }
        for (secret in listOf("token", "static_secret", "peer_public")) {
            if (top[secret].isNullOrBlank()) return "rakhsh config: $secret is missing"
        }
        if (top["tunnel_connect"].isNullOrBlank() && top["connect"].isNullOrBlank()) {
            return "rakhsh config: tunnel_connect is missing"
        }
        val carrier = top["carrier"]
        if (carrier.isNullOrBlank()) return "rakhsh config: carrier is missing"
        if (!carrierAllowed(carrier)) {
            return "rakhsh config: carrier \"$carrier\" is not supported on Android"
        }
        for (link in doc.links) {
            val linkCarrier = link.values["carrier"]?.value
            if (linkCarrier.isNullOrBlank() || link.values["addr"]?.value.isNullOrBlank()) {
                return "rakhsh config: every [[link]] needs a carrier and an addr"
            }
            if (!carrierAllowed(linkCarrier)) {
                return "rakhsh config: link carrier \"$linkCarrier\" is not supported on Android"
            }
            for (key in FORBIDDEN_TOP_KEYS) {
                if (link.values.containsKey(key)) {
                    return "rakhsh config: [[link]] $key is not allowed in a phone entry config"
                }
            }
        }
        val encryption = top["encryption"]
        if (encryption != null && encryption.lowercase() != "full") {
            return "rakhsh config: encryption must be \"full\""
        }
        if (top["link_encrypt"]?.lowercase() == "false") {
            return "rakhsh config: link_encrypt = false is not allowed"
        }
        for (key in FORBIDDEN_TOP_KEYS) {
            if (top.containsKey(key)) {
                return "rakhsh config: $key is not allowed in a phone entry config"
            }
        }
        if (top["accept_sync"]?.lowercase() == "true") {
            return "rakhsh config: accept_sync lets the exit open ports on this phone"
        }
        if (top["access_log"]?.lowercase() == "true") {
            return "rakhsh config: access_log records destinations and is not allowed"
        }
        if (doc.inbounds.size != 1) {
            return "rakhsh config: exactly one [[inbound]] is required (found ${doc.inbounds.size})"
        }
        val inbound = doc.inbounds[0]
        val type = inbound["type"]?.lowercase()
        if (type != "mixed" && type != "socks" && type != "socks5") {
            return "rakhsh config: inbound type must be \"mixed\""
        }
        if (inbound["listen"] != REQUIRED_LISTEN) {
            return "rakhsh config: inbound listen must be $REQUIRED_LISTEN"
        }
        if (!inbound["username"].isNullOrBlank() || !inbound["password"].isNullOrBlank()) {
            return "rakhsh config: inbound username/password is not supported"
        }
        if (top["route.final"]?.lowercase() != "tunnel") {
            return "rakhsh config: route.final must be \"tunnel\" so traffic cannot leak direct"
        }
        val hasTunnelOutbound = doc.outbounds.any {
            it["type"]?.lowercase() == "tunnel" && it["tag"]?.lowercase() == "tunnel"
        }
        if (!hasTunnelOutbound) {
            return "rakhsh config: needs an [[outbound]] with tag \"tunnel\" and type \"tunnel\""
        }
        for (rule in doc.rules) {
            val outbound = rule["outbound"]?.lowercase()
            if (outbound != "tunnel" && outbound != "block") {
                return "rakhsh config: route rules may only use the \"tunnel\" or \"block\" outbound"
            }
        }
        return null
    }

    /**
     * [text] rewritten so [route] is the primary link; every other
     * route stays as a `[[link]]` failover in preference order.
     * Unchanged when the route is already primary or no longer exists.
     */
    fun promote(text: String, route: Route): String {
        val routes = parseRoutes(text)
        val selected = routes.firstOrNull { it.key == route.key } ?: return text
        val primaryRoute = routes.first()
        if (selected.key == primaryRoute.key) return text
        val doc = Doc.parse(text)
        if (selected.carrier == primaryRoute.carrier &&
            selected.address in doc.backupConnect
        ) {
            // Same carrier: swap the primary address with the chosen
            // backup address inside backup_connect, nothing else moves.
            val backups = doc.backupConnect.toMutableList()
            val idx = backups.indexOf(selected.address)
            if (idx < 0) return text
            backups[idx] = primaryRoute.address
            var out = doc.replaceTopValue("tunnel_connect", selected.address)
                ?: doc.replaceTopValue("connect", selected.address)
                ?: return text
            out = Doc.parse(out).replaceBackupConnect(backups) ?: return text
            return out
        }
        val selectedLink = doc.links.firstOrNull {
            it.values["carrier"]?.value == selected.carrier &&
                it.values["addr"]?.value == selected.address
        } ?: return text
        var out = doc.replaceTopValue("carrier", selected.carrier) ?: return text
        out = Doc.parse(out).replaceTopValue("tunnel_connect", selected.address)
            ?: Doc.parse(out).replaceTopValue("connect", selected.address)
            ?: return text
        out = Doc.parse(out).removeBackupConnect()
        // The selected link's overrides move to the top level; the old
        // primary keeps its own values for any overridden key.
        val displaced = mutableMapOf<String, String>()
        for (key in OVERRIDE_KEYS) {
            val linkEntry = selectedLink.values[key] ?: continue
            Doc.parse(out).top[key]?.let { displaced[key] = it.rawValue }
            out = Doc.parse(out).setTopRaw(key, linkEntry.rawValue)
        }
        out = Doc.parse(out).removeLinkBlocks()
        val sb = StringBuilder(out.trimEnd()).append('\n')
        sb.append("\n[[link]]\n")
        sb.append("carrier = ").append(quote(primaryRoute.carrier)).append('\n')
        sb.append("addr = ").append(quote(primaryRoute.address)).append('\n')
        for ((key, raw) in displaced) {
            sb.append(key).append(" = ").append(raw).append('\n')
        }
        for (addr in doc.backupConnect) {
            sb.append("\n[[link]]\n")
            sb.append("carrier = ").append(quote(primaryRoute.carrier)).append('\n')
            sb.append("addr = ").append(quote(addr)).append('\n')
        }
        var skippedSelected = false
        for (link in doc.links) {
            val isSelected = !skippedSelected &&
                link.values["carrier"]?.value == selected.carrier &&
                link.values["addr"]?.value == selected.address
            if (isSelected) {
                skippedSelected = true
                continue
            }
            sb.append('\n').append(link.rawText.trimEnd()).append('\n')
        }
        return sb.toString()
    }

    /** Point the loopback inbound at this run's local SOCKS port. */
    fun rewriteListenPort(text: String, port: Int): String {
        require(port in 1024..65535) { "port out of range" }
        return text.replace(REQUIRED_LISTEN, "127.0.0.1:$port")
    }

    private fun quote(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private class Entry(val value: String, val rawValue: String, val line: Int)

    private class LinkBlock(
        val startLine: Int,
        val endLine: Int,
        val values: Map<String, Entry>,
        val rawText: String,
    )

    private class Doc private constructor(
        val lines: List<String>,
        val top: Map<String, Entry>,
        val backupConnect: List<String>,
        private val backupLines: IntRange?,
        val links: List<LinkBlock>,
        val sections: List<String>,
        val inbounds: List<Map<String, String>>,
        val outbounds: List<Map<String, String>>,
        val rules: List<Map<String, String>>,
        private val firstSectionLine: Int,
    ) {
        fun replaceTopValue(key: String, value: String): String? {
            val entry = top[key] ?: return null
            val copy = lines.toMutableList()
            copy[entry.line] = "$key = ${quote(value)}"
            return copy.joinToString("\n")
        }

        fun setTopRaw(key: String, rawValue: String): String {
            val copy = lines.toMutableList()
            val entry = top[key]
            if (entry != null) {
                copy[entry.line] = "$key = $rawValue"
            } else {
                val anchor = top["tunnel_connect"]?.line ?: top["connect"]?.line
                    ?: top["carrier"]?.line ?: (firstSectionLine - 1)
                copy.add((anchor + 1).coerceIn(0, copy.size), "$key = $rawValue")
            }
            return copy.joinToString("\n")
        }

        fun replaceBackupConnect(addresses: List<String>): String? {
            val range = backupLines ?: return null
            val rendered = "backup_connect = [" +
                addresses.joinToString(", ") { quote(it) } + "]"
            val copy = lines.toMutableList()
            for (i in range.last downTo range.first) copy.removeAt(i)
            copy.add(range.first, rendered)
            return copy.joinToString("\n")
        }

        fun removeBackupConnect(): String {
            val range = backupLines ?: return lines.joinToString("\n")
            val copy = lines.toMutableList()
            for (i in range.last downTo range.first) copy.removeAt(i)
            return copy.joinToString("\n")
        }

        fun removeLinkBlocks(): String {
            if (links.isEmpty()) return lines.joinToString("\n")
            val drop = BooleanArray(lines.size)
            for (link in links) {
                for (i in link.startLine until link.endLine) drop[i] = true
            }
            return lines.filterIndexed { i, _ -> !drop[i] }.joinToString("\n")
        }

        companion object {
            fun parse(text: String): Doc {
                val lines = text.split("\n")
                val top = mutableMapOf<String, Entry>()
                val links = mutableListOf<LinkBlock>()
                val sections = mutableListOf<String>()
                val inbounds = mutableListOf<MutableMap<String, String>>()
                val outbounds = mutableListOf<MutableMap<String, String>>()
                val rules = mutableListOf<MutableMap<String, String>>()
                var backup = listOf<String>()
                var backupRange: IntRange? = null
                var firstSection = lines.size
                var section = ""
                var linkStart = -1
                var linkValues = mutableMapOf<String, Entry>()
                var current: MutableMap<String, String>? = null

                fun closeLink(endExclusive: Int) {
                    if (linkStart >= 0) {
                        links += LinkBlock(
                            linkStart, endExclusive, linkValues.toMap(),
                            lines.subList(linkStart, endExclusive).joinToString("\n"),
                        )
                        linkStart = -1
                        linkValues = mutableMapOf()
                    }
                }

                var i = 0
                while (i < lines.size) {
                    val line = stripComment(lines[i]).trim()
                    if (line.startsWith("[")) {
                        if (firstSection == lines.size) firstSection = i
                        closeLink(i)
                        section = line.trim('[', ']').trim().lowercase()
                        sections += section
                        if (section == "link") linkStart = i
                        current = when (section) {
                            "inbound" -> mutableMapOf<String, String>().also { inbounds += it }
                            "outbound" -> mutableMapOf<String, String>().also { outbounds += it }
                            "route.rule" -> mutableMapOf<String, String>().also { rules += it }
                            else -> null
                        }
                        i++
                        continue
                    }
                    val eq = line.indexOf('=')
                    if (eq > 0) {
                        val key = line.substring(0, eq).trim().lowercase()
                        var raw = line.substring(eq + 1).trim()
                        if (section.isEmpty() && key == "backup_connect") {
                            val start = i
                            while (!raw.contains(']') && i + 1 < lines.size) {
                                i++
                                raw += " " + stripComment(lines[i]).trim()
                            }
                            backup = Regex("""["']([^"']+)["']""")
                                .findAll(raw).map { it.groupValues[1] }.toList()
                            backupRange = start..i
                        } else {
                            val entry = Entry(unquote(raw), raw, i)
                            when {
                                section.isEmpty() -> if (key !in top) top[key] = entry
                                section == "link" -> if (key !in linkValues) linkValues[key] = entry
                                section == "route" && key == "final" ->
                                    if ("route.final" !in top) top["route.final"] = entry
                                else -> current?.let { if (key !in it) it[key] = entry.value }
                            }
                        }
                    }
                    i++
                }
                closeLink(lines.size)
                return Doc(
                    lines, top, backup, backupRange, links, sections,
                    inbounds, outbounds, rules, firstSection,
                )
            }
        }
    }

    private fun stripComment(line: String): String {
        var inSingle = false
        var inDouble = false
        for (i in line.indices) {
            when (line[i]) {
                '\'' -> if (!inDouble) inSingle = !inSingle
                '"' -> if (!inSingle) inDouble = !inDouble
                '#' -> if (!inSingle && !inDouble) return line.substring(0, i)
            }
        }
        return line
    }

    private fun unquote(value: String): String {
        val v = value.trim().trimEnd(',')
        return if (v.length >= 2 &&
            ((v.first() == '"' && v.last() == '"') || (v.first() == '\'' && v.last() == '\''))
        ) {
            v.substring(1, v.length - 1)
        } else {
            v
        }
    }
}
