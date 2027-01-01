@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)

package dev.vexa.vpn.ui.servers

import dev.vexa.vpn.platform.currentTimeMillis
import org.jetbrains.compose.resources.StringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AssistChip
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.*
import dev.vexa.vpn.data.config.ConfigRepository
import dev.vexa.vpn.data.net.GeoLookup
import dev.vexa.vpn.data.net.PingCoordinator
import dev.vexa.vpn.data.net.PingService
import dev.vexa.vpn.core.AutoSelect
import dev.vexa.vpn.domain.config.AutoSelectIds
import dev.vexa.vpn.domain.config.ConfigParseException
import dev.vexa.vpn.domain.config.VpnProfile
import dev.vexa.vpn.ui.glass.glassChrome
import dev.vexa.vpn.ui.platform.LocalPlatform
import dev.vexa.vpn.ui.components.MorphingBlob
import dev.vexa.vpn.ui.theme.Personalization
import dev.vexa.vpn.ui.theme.VexaGradients
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.vexa.vpn.ui.platform.mouseDragScroll
import dev.vexa.vpn.ui.platform.mouseWheelScroll
import dev.vexa.vpn.ui.platform.onSecondaryClick
import dev.vexa.vpn.ui.platform.GridScrollbar
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import dev.vexa.vpn.ui.platform.mouseDragScrollVertical
import dev.vexa.vpn.ui.platform.rememberAppSheetState

@Composable
fun ServersScreen(
    repository: ConfigRepository,
    contentPadding: PaddingValues,
    onServerActivated: () -> Unit,
    modifier: Modifier = Modifier,
    twoColumns: Boolean = false,
    showAllGroup: Boolean = true,
    confirmRemove: Boolean = true,

    realPingConcurrency: Int = 16,
    delayTestUrl: String = "",
    autoTestAfterUpdate: Boolean = false,
    autoRemoveInvalidAfterTest: Boolean = false,
    autoSortAfterTest: Boolean = false,

    personalization: Personalization = Personalization.Default,
    reduceMotion: Boolean = false,
    detectServerLocation: Boolean = false,
    onDetectServerLocation: ((Boolean) -> Unit)? = null,
    dnsPoolEnabled: Boolean = false,
    dnsPoolText: String = "",
    dnsPoolFullVerification: Boolean = false,
    onDnsPoolChange: ((Boolean, String, Boolean) -> Unit)? = null,
    onOpenCores: () -> Unit = {},
    // For the RoutePlan row label (direct-rule detection); the
    // plan itself is the same one connect and ping read.
    appSettings: dev.vexa.vpn.domain.model.AppSettings? = null,
) {
    val platform = LocalPlatform.current
    val scope = rememberCoroutineScope()
    val entranceStart = remember { currentTimeMillis() }
    val springIn = !reduceMotion
    val glassSearch = dev.vexa.vpn.ui.glass.LocalGlassSearch.current
    val shareUnavailable = stringResource(Res.string.share_unavailable)

    fun toastImportFailure(e: Throwable) {
        // The user cancelled at a warning dialog: nothing saved,
        // and no failure to report.
        if (e is ConfigRepository.ImportWarningDeclinedException ||
            e is ConfigRepository.ImportWarningRequiredException
        ) {
            return
        }
        if (e is ConfigRepository.SubscriptionNotFetchedException) {
            scope.launch {
                platform.toast(
                    if (e.savedForLater) getString(Res.string.subs_saved_unreachable, e.name)
                    else getString(Res.string.subs_failed),
                )
            }
            return
        }
        val ovpn = (e as? dev.vexa.vpn.domain.config.OvpnConfig.UnsupportedException)?.reason
        val res = when {
            ovpn != null -> when (ovpn) {
                dev.vexa.vpn.domain.config.OvpnConfig.Reason.NoRemote -> Res.string.import_err_ovpn_no_remote
                dev.vexa.vpn.domain.config.OvpnConfig.Reason.Tap -> Res.string.import_err_ovpn_tap
                dev.vexa.vpn.domain.config.OvpnConfig.Reason.ExternalFiles -> Res.string.import_err_ovpn_files
                dev.vexa.vpn.domain.config.OvpnConfig.Reason.UnsupportedCredentials ->
                    Res.string.import_err_ovpn_creds
            }

            e is dev.vexa.vpn.domain.config.AmneziaLink.UnsupportedException -> when (e.reason) {
                dev.vexa.vpn.domain.config.AmneziaLink.Reason.Backup ->
                    Res.string.import_err_amnezia_backup
                dev.vexa.vpn.domain.config.AmneziaLink.Reason.Subscription ->
                    Res.string.import_err_amnezia_subscription
                dev.vexa.vpn.domain.config.AmneziaLink.Reason.NoRunnableContainer ->
                    Res.string.import_err_amnezia_unsupported
            }
            else -> when ((e as? ConfigParseException)?.reason) {
                ConfigParseException.Reason.UnsupportedSsCipher -> Res.string.import_err_ss_cipher
                ConfigParseException.Reason.MissingSsCipher -> Res.string.import_err_ss_no_cipher
                ConfigParseException.Reason.UnsupportedSsPlugin -> Res.string.import_err_ss_plugin
                else -> Res.string.config_invalid
            }
        }
        scope.launch { platform.toast(getString(res)) }
    }

    fun toastRes(res: StringResource, vararg args: Any) {
        scope.launch { platform.toast(getString(res, *args)) }
    }

    val customJsonInvalid = stringResource(Res.string.custom_json_invalid)
    val singBoxJsonInvalid = stringResource(Res.string.singbox_json_invalid)

    var obfuscateCandidates by remember { mutableStateOf<List<String>>(emptyList()) }

    var ovpnPrompt by remember { mutableStateOf<OvpnPrompt?>(null) }

    // Import warnings (insecure TLS, http:// subscription, raw
    // leak risks incl. open inbounds): explicit confirmation
    // before anything is saved or downloaded, on every path.
    // Cancelling saves nothing. No setting disables this.
    val importWarnings = rememberImportWarningConfirmer()

    fun withImportWarning(
        warnings: dev.vexa.vpn.domain.config.ImportWarningSet,
        proceed: () -> Unit,
    ) {
        if (warnings.isEmpty) {
            proceed()
        } else {
            importWarnings.prompt = ImportWarningPrompt(warnings, proceed) {}
        }
    }

    /** True when the import may go ahead (no warnings, or user proceeded). */
    suspend fun importWarningCleared(
        warnings: dev.vexa.vpn.domain.config.ImportWarningSet,
    ): Boolean = importWarnings.confirm(warnings)

    suspend fun offerObfuscationAfter(block: suspend () -> Unit) {
        val before = repository.profiles.value.map { it.id }.toSet()
        block()
        val fresh = repository.profiles.value.map { it.id }.filterNot { it in before }
        if (fresh.isNotEmpty()) obfuscateCandidates = repository.plainWireguardAmong(fresh)
    }

    fun importScannedConfirmed(text: String, cleartextConfirmed: Boolean) {
        scope.launch(kotlinx.coroutines.Dispatchers.Default) {
            var outcome: Result<dev.vexa.vpn.data.config.ConfigRepository.PastedImport>? = null
            offerObfuscationAfter {
                outcome = repository.importPasted(text, importWarnings::confirm, cleartextConfirmed)
            }
            outcome!!
                .onSuccess { r ->
                    platform.toast(
                        when {
                            r.subscription -> getString(Res.string.subs_imported, r.subscriptionName, r.count)
                            r.count > 0 -> getString(Res.string.servers_imported, r.count)

                            r.duplicates > 0 -> getString(Res.string.servers_already_added, r.duplicates)
                            else -> getString(Res.string.config_invalid)
                        },
                    )
                }
                .onFailure { toastImportFailure(it) }
        }
    }

    fun importScanned(text: String) {
        val warnings = dev.vexa.vpn.domain.config.ImportWarnings.forImportText(text)
        withImportWarning(warnings) { importScannedConfirmed(text, warnings.cleartextSubscription) }
    }

    suspend fun importArchive(bytes: ByteArray) {
        val entries = withContext(kotlinx.coroutines.Dispatchers.Default) {
            dev.vexa.vpn.data.config.ConfigArchive.entries(bytes)
        }
        if (entries.isEmpty()) {
            toastRes(Res.string.archive_no_configs)
            return
        }
        // Warn before importing anything from the archive;
        // cancelling imports nothing. Archive entries are not
        // fetched, so an http:// entry needs no download warning.
        val warnings = entries.fold(dev.vexa.vpn.domain.config.ImportWarningSet()) { acc, entry ->
            acc + dev.vexa.vpn.domain.config.ImportWarnings.forImportText(entry.text)
        }.copy(cleartextSubscription = false)
        if (!importWarningCleared(warnings)) return
        var outcome: dev.vexa.vpn.data.config.ConfigRepository.ArchiveImport? = null
        withContext(kotlinx.coroutines.Dispatchers.Default) {
            offerObfuscationAfter { outcome = repository.importArchive(entries) }
        }
        val r = outcome ?: return
        platform.toast(
            when {
                r.added > 0 -> getString(Res.string.archive_imported, r.added, entries.size)
                r.duplicates > 0 -> getString(Res.string.servers_already_added, r.duplicates)
                else -> getString(Res.string.archive_no_configs)
            },
        )
    }

    suspend fun importPicked(picked: dev.vexa.vpn.ui.platform.FilePick) {
        if (dev.vexa.vpn.data.config.ConfigArchive.isZip(picked.bytes)) {
            importArchive(picked.bytes)
            return
        }
        val text = picked.bytes.decodeToString()
        if (text.isBlank()) {
            toastRes(Res.string.config_invalid)
            return
        }
        val fileName = picked.name.substringBeforeLast('.').takeIf { it.isNotBlank() }

        val namedOvpn = picked.name.endsWith(".ovpn", ignoreCase = true)
        val info = runCatching {
            dev.vexa.vpn.domain.config.OvpnConfig
                .takeIf { namedOvpn || it.looksLikeOvpn(text) }?.inspect(text)
        }
        info.onFailure {
            toastImportFailure(it)

            if (namedOvpn) return
        }
        val ovpn = info.getOrNull()
        if (ovpn != null && ovpn.needsCredentials && !ovpn.hasInlineCredentials) {
            ovpnPrompt = OvpnPrompt(text = text, name = fileName ?: ovpn.name)
            return
        }
        if (ovpn != null) {
            repository.addOvpn(text, name = fileName ?: ovpn.name)
                .onSuccess { platform.toast(getString(Res.string.servers_imported, 1)) }
                .onFailure { toastImportFailure(it) }
            return
        }
        val warnings = dev.vexa.vpn.domain.config.ImportWarnings.forImportText(text)
        if (!importWarningCleared(warnings)) {
            return
        }
        withContext(kotlinx.coroutines.Dispatchers.Default) {
            repository.importPasted(text, importWarnings::confirm, warnings.cleartextSubscription)
        }
            .onSuccess { r ->
                platform.toast(
                    when {
                        r.subscription -> getString(Res.string.subs_imported, r.subscriptionName, r.count)
                        r.count > 0 -> getString(Res.string.servers_imported, r.count)
                        r.duplicates > 0 -> getString(Res.string.servers_already_added, r.duplicates)
                        else -> getString(Res.string.config_invalid)
                    },
                )
            }
            .onFailure { toastImportFailure(it) }
    }

    fun importFromFile() {
        scope.launch {
            importPicked(platform.pickFileBytes() ?: return@launch)
        }
    }

    androidx.compose.runtime.LaunchedEffect(platform) {
        platform.droppedFiles.collect { pending ->
            if (pending.isEmpty()) return@collect
            platform.takeDroppedFiles().forEach { file ->
                androidx.compose.runtime.snapshotFlow { ovpnPrompt }.first { it == null }
                importPicked(file)
            }
        }
    }

    fun importClipboardConfirmed(text: String, cleartextConfirmed: Boolean) {
        scope.launch(kotlinx.coroutines.Dispatchers.Default) {
            var outcome: Result<dev.vexa.vpn.data.config.ConfigRepository.PastedImport>? = null
            offerObfuscationAfter {
                outcome = repository.importPasted(text, importWarnings::confirm, cleartextConfirmed)
            }
            outcome!!
                .onSuccess { r ->
                    platform.toast(
                        when {
                            r.subscription -> getString(Res.string.subs_imported, r.subscriptionName, r.count)
                            r.count > 0 -> getString(Res.string.servers_imported, r.count)

                            r.duplicates > 0 -> getString(Res.string.servers_already_added, r.duplicates)
                            else -> getString(Res.string.config_invalid)
                        },
                    )
                }
                .onFailure { toastImportFailure(it) }
        }
    }

    fun importFromClipboard() {
        val text = platform.readClipboard()
        if (text.isNullOrBlank()) {
            toastRes(Res.string.paste_empty)
            return
        }

        val warnings = dev.vexa.vpn.domain.config.ImportWarnings.forImportText(text)
        withImportWarning(warnings) { importClipboardConfirmed(text, warnings.cleartextSubscription) }
    }

    val profiles by repository.profiles.collectAsStateWithLifecycle()
    val subscriptions by repository.subscriptions.collectAsStateWithLifecycle()
    val activeId by repository.activeId.collectAsStateWithLifecycle()

    var showAddSheet by remember { mutableStateOf(false) }
    var showManual by remember { mutableStateOf(false) }

    var showSubs by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<VpnProfile?>(null) }
    var deleteTarget by remember { mutableStateOf<VpnProfile?>(null) }
    var updating by remember { mutableStateOf(false) }
    var pingMenu by remember { mutableStateOf(false) }

    val pingProgress by PingCoordinator.progress.collectAsStateWithLifecycle()
    val testing = pingProgress != null

    var overflowOpen by remember { mutableStateOf(false) }
    var confirmDeleteAll by remember { mutableStateOf(false) }

    var confirmDeleteInvalid by remember { mutableStateOf<Int?>(null) }
    var editTarget by remember { mutableStateOf<VpnProfile?>(null) }
    var editAsJson by remember(editTarget?.id) { mutableStateOf(false) }

    var moveTarget by remember { mutableStateOf<VpnProfile?>(null) }

    var qrTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showCustomJson by remember { mutableStateOf(false) }
    var showPsiphon by remember { mutableStateOf(false) }
    var showTor by remember { mutableStateOf(false) }
    var showWindscribe by remember { mutableStateOf(false) }
    var showProton by remember { mutableStateOf(false) }
    // Installed account whose sheet is open; null means add/login.
    var windscribeTarget by remember { mutableStateOf<dev.vexa.vpn.domain.config.Subscription?>(null) }
    var protonTarget by remember { mutableStateOf<dev.vexa.vpn.domain.config.Subscription?>(null) }
    var showWhiteDns by remember { mutableStateOf(false) }
    var whiteDnsTarget by remember { mutableStateOf<dev.vexa.vpn.domain.config.Subscription?>(null) }
    var showRakhsh by remember { mutableStateOf(false) }
    var rakhshTarget by remember { mutableStateOf<dev.vexa.vpn.domain.config.Subscription?>(null) }
    var showLanternAccount by remember { mutableStateOf(false) }
    var showGeph by remember { mutableStateOf(false) }
    var gephTarget by remember { mutableStateOf<dev.vexa.vpn.domain.config.Subscription?>(null) }
    var showAmnezia by remember { mutableStateOf(false) }
    var amneziaTarget by remember { mutableStateOf<dev.vexa.vpn.domain.config.Subscription?>(null) }
    var showFirefox by remember { mutableStateOf(false) }
    var firefoxTarget by remember { mutableStateOf<dev.vexa.vpn.domain.config.Subscription?>(null) }
    var showDnsTunnel by remember { mutableStateOf(false) }
    var dnsEngine by remember { mutableStateOf<String?>(null) }
    var dnsTransport by remember { mutableStateOf<String?>(null) }
    var showMasterDns by remember { mutableStateOf(false) }
    // One-time migration: the DNS pool is gone, resolvers live on each
    // config. Copy the old pool into every DNS config that has no
    // resolvers of its own, then clear the pool so nothing is lost and
    // this never runs twice.
    LaunchedEffect(dnsPoolText) {
        val pool = dnsPoolText.split('\n', ',').map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }.distinct()
        if (pool.isNotEmpty()) {
            repository.dnsProfiles().forEach { profile ->
                val current = profile.dnsTunnelSettings()?.resolvers
                    ?: profile.masterDnsSettings()?.resolvers.orEmpty()
                if (current.isBlank()) repository.setResolvers(profile.id, pool)
            }
            onDnsPoolChange?.invoke(false, "", dnsPoolFullVerification)
        }
    }
    var showOpenConnect by remember { mutableStateOf(false) }
    var showIkev2 by remember { mutableStateOf(false) }
    var showSsh by remember { mutableStateOf(false) }
    var showProxyChain by remember { mutableStateOf(false) }
    var showCrossChain by remember { mutableStateOf(false) }
    var showWarp by remember { mutableStateOf(false) }

    // Open an installed Windscribe/Proton account directly in its own sheet.
    fun openAccount(account: dev.vexa.vpn.domain.config.Subscription) {
        if (account.isWindscribe) {
            windscribeTarget = account
            showWindscribe = true
        } else if (account.isProton) {
            protonTarget = account
            showProton = true
        } else if (account.isLantern) {
            showLanternAccount = true
        } else if (account.isWhiteDns) {
            whiteDnsTarget = account
            showWhiteDns = true
        } else if (account.isRakhsh) {
            rakhshTarget = account
            showRakhsh = true
        } else if (account.isGeph) {
            gephTarget = account
            showGeph = true
        } else if (account.isAmnezia) {
            amneziaTarget = account
            showAmnezia = true
        } else if (account.isFirefox) {
            firefoxTarget = account
            showFirefox = true
        }
    }

    val servers = profiles

    val chainCandidates = servers.filter {
        it.rawPayload() != null && (!it.isCustom || it.isServerless) && !it.isManagedTunnel && !it.isProxyChain &&
            !it.isSingBoxConfig
    }

    val crossCarriers = servers.filter { it.canCarryChain && !it.isCrossChain }
    val crossExits = servers.filter { it.canDialThroughProxy && !it.isCrossChain }

    val crossPairProblem: (VpnProfile, VpnProfile) -> dev.vexa.vpn.domain.config.ChainProblem? =
        { inner, outer ->
            dev.vexa.vpn.domain.config.ChainValidation.validateCrossChain(
                inner, outer, profiles.associateBy { it.id },
            ) ?: repository.udpMismatch(inner, outer)?.let {
                dev.vexa.vpn.domain.config.ChainProblem(
                    dev.vexa.vpn.domain.config.ChainProblemKind.UdpAfterTcp,
                    hop = it.protocol, other = it.carrier,
                )
            }
        }

    val activeGroupIndex: () -> Int = {
        val active = when {
            activeId != null && AutoSelectIds.isAuto(activeId) ->
                runCatching { AutoSelectIds.subscriptionOf(activeId!!) }.getOrNull().orEmpty()
            else -> profiles.firstOrNull { it.id == activeId }?.subscriptionId.orEmpty()
        }
        when {
            active.isEmpty() -> if (showAllGroup) 0 else 1
            else -> subscriptions.indexOfFirst { it.id == active }.takeIf { it >= 0 }?.plus(2)
                ?: if (showAllGroup) 0 else 1
        }
    }

    var groupIndex by rememberSaveable { mutableIntStateOf(activeGroupIndex()) }
    var updatingSubId by remember { mutableStateOf<String?>(null) }
    val openSubscription = subscriptions.getOrNull(groupIndex - 2)
    var openSubscriptionId by remember { mutableStateOf(openSubscription?.id) }
    LaunchedEffect(groupIndex) { openSubscriptionId = subscriptions.getOrNull(groupIndex - 2)?.id }
    LaunchedEffect(subscriptions) {
        val id = openSubscriptionId ?: return@LaunchedEffect
        val index = subscriptions.indexOfFirst { it.id == id }
        when {
            index >= 0 && index + 2 != groupIndex -> groupIndex = index + 2
            index < 0 -> groupIndex = activeGroupIndex()
        }
    }

    fun afterUpdatePlan() = dev.vexa.vpn.data.config.SubscriptionAutoUpdate.AfterUpdate(
        test = autoTestAfterUpdate,
        removeInvalid = autoRemoveInvalidAfterTest,
        sort = autoSortAfterTest,
        concurrency = realPingConcurrency,
        delayUrl = delayTestUrl,
        detectCountry = detectServerLocation,
    )

    fun updateSubscription(sub: dev.vexa.vpn.domain.config.Subscription) {
        if (updatingSubId != null) return
        updatingSubId = sub.id
        scope.launch {
            repository.updateSubscription(sub.id, importWarnings::confirm)
                .onSuccess {
                    platform.toast(getString(Res.string.servers_imported, it))
                    if (autoTestAfterUpdate) {
                        dev.vexa.vpn.data.config.SubscriptionAutoUpdate.startTest(repository, afterUpdatePlan())
                    }
                }
                .onFailure {
                    if (it !is ConfigRepository.ImportWarningDeclinedException) {
                        platform.toast(getString(Res.string.subs_failed))
                    }
                }
            updatingSubId = null
        }
    }

    LaunchedEffect(Unit) { groupIndex = activeGroupIndex() }
    LaunchedEffect(showAllGroup) {
        if (!showAllGroup && groupIndex == 0) groupIndex = activeGroupIndex()
    }

    val shown = when {
        subscriptions.isEmpty() || groupIndex == 0 -> servers
        groupIndex == 1 -> servers.filter { it.subscriptionId.isEmpty() }
        else -> subscriptions.getOrNull(groupIndex - 2)?.let { sub ->
            servers.filter { it.subscriptionId == sub.id }
        } ?: servers
    }

    val autoScope: String? = when {
        subscriptions.isEmpty() || groupIndex == 0 -> null
        groupIndex == 1 -> ""
        else -> subscriptions.getOrNull(groupIndex - 2)?.id
    }
    val autoId = AutoSelectIds.of(autoScope)
    val autoMembers = remember(profiles, autoScope) { repository.autoSelectMembers(autoScope) }
    val autoSession by AutoSelect.session.collectAsStateWithLifecycle()
    val autoLive = autoSession?.takeIf { it.profileId == autoId }
    val autoLabel = when (autoScope) {
        null -> stringResource(Res.string.auto_group_all)
        "" -> stringResource(Res.string.group_manual)
        else -> subscriptions.firstOrNull { it.id == autoScope }?.name.orEmpty()
    }

    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }

    var moveSelectionTo by remember { mutableStateOf(false) }
    var confirmDeleteSelection by remember { mutableStateOf(false) }
    val shownIds = shown.map { it.id }

    androidx.compose.runtime.LaunchedEffect(shownIds) {
        if (selecting) selected = selected.intersect(shownIds.toSet())
    }
    var showAutoSheet by remember { mutableStateOf(false) }
    if (showAutoSheet) {
        AutoSelectSheet(
            groupLabel = autoLabel,
            members = autoMembers,
            live = autoLive,
            onDismiss = { showAutoSheet = false },
        )
    }

    val pingMenuItems: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
        dev.vexa.vpn.ui.glass.VexaMenuItem(
            text = stringResource(Res.string.ping_tcp_all),
            icon = null,
            glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Speed,
            onClick = {
                pingMenu = false

                PingCoordinator.start(
                    profiles = shown,
                    useRealDelay = false,
                    concurrency = realPingConcurrency,
                    delayUrl = delayTestUrl,
                    chainConfig = repository::chainProbeConfig,
                    carrierFor = repository::overAetherCarrierSettings,
                    carrierSelected = repository::overAetherSelected,

                    clearPings = { repository.clearPings(it, persist = false) },
                    detectCountry = detectServerLocation,
                    onResult = { id, ms, cc -> repository.setPing(id, ms, cc, persist = false) },
                    flush = { repository.flushProfiles() },

                    onFinished = { if (autoSortAfterTest) repository.sortByTestResults() },
                )
            },
        )
        dev.vexa.vpn.ui.glass.VexaMenuItem(
            text = stringResource(Res.string.ping_real_all),
            icon = null,
            glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Bolt,
            onClick = {
                pingMenu = false
                PingCoordinator.start(
                    profiles = shown,
                    useRealDelay = true,
                    concurrency = realPingConcurrency,
                    delayUrl = delayTestUrl,
                    chainConfig = repository::chainProbeConfig,
                    carrierFor = repository::overAetherCarrierSettings,
                    carrierSelected = repository::overAetherSelected,

                    clearPings = { repository.clearPings(it, persist = false) },
                    detectCountry = detectServerLocation,
                    onResult = { id, ms, cc -> repository.setPing(id, ms, cc, persist = false) },
                    flush = { repository.flushProfiles() },

                    onFinished = {
                        dev.vexa.vpn.data.config.SubscriptionAutoUpdate
                            .afterTest(repository, autoRemoveInvalidAfterTest, autoSortAfterTest)
                    },
                )
            },
        )
    }
    val overflowItems: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
        dev.vexa.vpn.ui.glass.VexaMenuItem(
            text = stringResource(Res.string.subs_update_all),
            icon = Res.drawable.ic_schedule,
            glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Sync,
            enabled = subscriptions.isNotEmpty() && !updating,
            onClick = {
                overflowOpen = false
                updating = true

                scope.launch(kotlinx.coroutines.Dispatchers.Default) {
                    val n = repository.updateAllSubscriptions(importWarnings::confirm)
                    updating = false
                    toastRes(Res.string.subs_updated, n)
                    if (autoTestAfterUpdate) {
                        dev.vexa.vpn.data.config.SubscriptionAutoUpdate.startTest(repository, afterUpdatePlan())
                    }
                }
            },
        )
        dev.vexa.vpn.ui.glass.VexaMenuItem(
            text = stringResource(Res.string.select_multiple),
            icon = Res.drawable.ic_check_circle,
            glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.CheckCircle,
            enabled = shown.isNotEmpty(),
            onClick = {
                overflowOpen = false
                selecting = true
                selected = emptySet()
            },
        )
        dev.vexa.vpn.ui.glass.VexaMenuItem(
            text = stringResource(Res.string.sort_by_results),
            icon = Res.drawable.ic_tune,
            glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Sort,
            onClick = {
                overflowOpen = false
                repository.sortByTestResults()
            },
        )
        dev.vexa.vpn.ui.glass.VexaMenuDivider()
        dev.vexa.vpn.ui.glass.VexaMenuItem(
            text = stringResource(Res.string.del_duplicates),
            icon = Res.drawable.ic_delete,
            glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Copy,
            destructive = true,
            onClick = {
                overflowOpen = false
                val n = repository.removeDuplicates()
                toastRes(Res.string.removed_count, n)
            },
        )
        dev.vexa.vpn.ui.glass.VexaMenuItem(
            text = stringResource(Res.string.del_invalid),
            icon = Res.drawable.ic_delete,
            glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Trash,
            destructive = true,
            onClick = {
                overflowOpen = false
                scope.launch {
                    confirmDeleteInvalid = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        repository.invalidCount()
                    }
                }
            },
        )
        dev.vexa.vpn.ui.glass.VexaMenuItem(
            text = stringResource(Res.string.export_all),
            icon = Res.drawable.ic_ios_share,
            glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Share,
            onClick = {
                overflowOpen = false
                val payload = repository.exportAllPayloads()
                if (payload.isBlank()) {
                    toastRes(Res.string.nothing_to_export)
                } else {
                    platform.shareText(payload)
                }
            },
        )
        dev.vexa.vpn.ui.glass.VexaMenuItem(
            text = stringResource(Res.string.del_all),
            icon = Res.drawable.ic_delete,
            glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Trash,
            destructive = true,
            onClick = {
                overflowOpen = false
                confirmDeleteAll = true
            },
        )
    }

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(top = contentPadding.calculateTopPadding())) {
            Spacer(Modifier.height(8.dp))
            val gc = dev.vexa.vpn.ui.glass.Glass.colors
            Row(
                Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.weight(1f))
                Row(
                    Modifier
                        .height(44.dp)
                        .glassChrome(gc, dev.vexa.vpn.ui.glass.GlassShapes.capsule)
                        .padding(horizontal = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box {
                        dev.vexa.vpn.ui.glass.GlassToolIcon(
                            icon = if (testing) dev.vexa.vpn.ui.glass.GlassIcons.Stop else dev.vexa.vpn.ui.glass.GlassIcons.Bolt,
                            label = stringResource(if (testing) Res.string.ping_stop else Res.string.ping_test),
                            onClick = { if (testing) PingCoordinator.cancel() else { pingMenu = true } },
                            modifier = Modifier,
                        )
                        DropdownMenu(
                            expanded = pingMenu,
                            onDismissRequest = { pingMenu = false },
                            shape = RoundedCornerShape(24.dp),
                            containerColor = gc.menu,
                        ) {
                            pingMenuItems()
                        }
                    }
                    dev.vexa.vpn.ui.glass.GlassToolIcon(
                        icon = dev.vexa.vpn.ui.glass.GlassIcons.Plus,
                        label = stringResource(Res.string.servers_add),
                        onClick = { showAddSheet = true },
                        modifier = Modifier,
                    )
                    Box {
                        dev.vexa.vpn.ui.glass.GlassToolIcon(
                            icon = dev.vexa.vpn.ui.glass.GlassIcons.More,
                            label = stringResource(Res.string.servers_actions),
                            onClick = { overflowOpen = true },
                            modifier = Modifier,
                        )
                        DropdownMenu(
                            expanded = overflowOpen,
                            onDismissRequest = { overflowOpen = false },
                            shape = RoundedCornerShape(24.dp),
                            containerColor = gc.menu,
                        ) {
                            if (onDetectServerLocation != null) {
                                dev.vexa.vpn.ui.glass.VexaMenuItem(
                                    text = stringResource(Res.string.glass_detect_location_title),
                                    icon = null,
                                    glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Pin,
                                    checked = detectServerLocation,
                                    onClick = {
                                        overflowOpen = false
                                        onDetectServerLocation(!detectServerLocation)
                                    },
                                )
                            }
                            dev.vexa.vpn.ui.glass.VexaMenuItem(
                                text = stringResource(Res.string.subs_title),
                                icon = null,
                                glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Subscriptions,
                                onClick = {
                                    overflowOpen = false
                                    showSubs = true
                                },
                            )
                            dev.vexa.vpn.ui.glass.VexaMenuDivider()
                            overflowItems()
                        }
                    }
                }
            }
            dev.vexa.vpn.ui.glass.GlassLargeTitle(stringResource(Res.string.nav_servers), Modifier.padding(top = 4.dp, bottom = 8.dp))
            pingProgress?.let { p ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                    Text(
                        stringResource(
                            if (p.real) Res.string.ping_progress_real else Res.string.ping_progress_tcp,
                            p.done,
                            p.total,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(

                        progress = { if (p.total <= 0) 0f else (p.done.toFloat() / p.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (subscriptions.isEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    dev.vexa.vpn.ui.glass.GlassGroupChip(
                        label = stringResource(Res.string.subs_title),
                        count = null,
                        selected = false,
                        onClick = { showSubs = true },
                        modifier = Modifier,
                    )
                }
            }
            if (subscriptions.isNotEmpty()) {
                val counts = remember(servers) { servers.groupingBy { it.subscriptionId }.eachCount() }

                val manualCount = counts[""] ?: 0
                LaunchedEffect(showAllGroup) { if (!showAllGroup && groupIndex == 0) groupIndex = if (manualCount > 0) 1 else 2 }

                val groupRow = androidx.compose.foundation.lazy.rememberLazyListState()
                androidx.compose.foundation.lazy.LazyRow(
                    state = groupRow,
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                        .mouseDragScroll(groupRow)
                        .mouseWheelScroll(groupRow),
                ) {
                    if (showAllGroup) {
                        item(key = "group-all") {
                            GroupTab(
                                label = stringResource(Res.string.group_all),
                                count = servers.size,
                                selected = groupIndex == 0,
                                onClick = { groupIndex = 0 },
                            )
                        }
                    }
                    if (manualCount > 0 || groupIndex == 1) {
                        item(key = "group-manual") {
                            GroupTab(
                                label = stringResource(Res.string.group_manual),
                                count = manualCount,
                                selected = groupIndex == 1,
                                onClick = { groupIndex = 1 },
                            )
                        }
                    }
                    item(key = "group-subs") {
                        dev.vexa.vpn.ui.glass.GlassGroupChip(
                            label = stringResource(Res.string.subs_title),
                            count = null,
                            selected = false,
                            onClick = { showSubs = true },
                            modifier = Modifier,
                        )
                    }
                    itemsIndexed(subscriptions, key = { _, sub -> sub.id }) { index, sub ->
                        var menuOpen by remember { mutableStateOf(false) }
                        Box {
                            GroupTab(
                                label = sub.name,
                                count = counts[sub.id] ?: 0,
                                selected = groupIndex == index + 2,
                                onClick = { groupIndex = index + 2 },
                                onMenu = { menuOpen = true },
                            )
                            DropdownMenu(
                                expanded = menuOpen,
                                onDismissRequest = { menuOpen = false },
                                shape = dev.vexa.vpn.ui.glass.vexaMenuShape(MaterialTheme.shapes.largeIncreased),
                                containerColor = dev.vexa.vpn.ui.glass.vexaMenuContainer(),
                            ) {
                                dev.vexa.vpn.ui.glass.VexaMenuItem(
                                    text = stringResource(Res.string.subs_update),
                                    icon = Res.drawable.ic_sync,
                                    glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Sync,
                                    enabled = updatingSubId == null,
                                    onClick = {
                                        menuOpen = false
                                        updateSubscription(sub)
                                    },
                                )
                                dev.vexa.vpn.ui.glass.VexaMenuItem(
                                    text = stringResource(Res.string.subs_title),
                                    icon = Res.drawable.ic_edit,
                                    glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Pencil,
                                    onClick = {
                                        menuOpen = false
                                        showSubs = true
                                    },
                                )
                            }
                        }
                    }
                }
            }

            androidx.compose.animation.AnimatedVisibility(visible = selecting) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(Res.string.select_count, selected.size),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            selected = if (selected.size == shownIds.size) emptySet() else shownIds.toSet()
                        }) {
                            Text(
                                stringResource(
                                    if (selected.size == shownIds.size && shownIds.isNotEmpty()) {
                                        Res.string.select_none
                                    } else {
                                        Res.string.select_all
                                    },
                                ),
                            )
                        }
                        IconButton(
                            onClick = { moveSelectionTo = true },
                            enabled = selected.isNotEmpty() && subscriptions.isNotEmpty(),
                        ) {
                            Icon(
                                painterResource(Res.drawable.ic_add_link),
                                contentDescription = stringResource(Res.string.groups_move),
                            )
                        }
                        IconButton(
                            onClick = { confirmDeleteSelection = true },
                            enabled = selected.isNotEmpty(),
                        ) {
                            Icon(
                                painterResource(Res.drawable.ic_delete),
                                contentDescription = stringResource(Res.string.action_delete),
                            )
                        }
                        IconButton(onClick = { selecting = false; selected = emptySet() }) {
                            Icon(
                                painterResource(Res.drawable.ic_close),
                                contentDescription = stringResource(Res.string.action_cancel),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            val swipeLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
            val swipeThreshold = with(LocalDensity.current) { 64.dp.toPx() }
            val groupSwipe = if (subscriptions.isEmpty()) {
                Modifier
            } else {
                Modifier.pointerInput(subscriptions.size, showAllGroup, swipeLtr) {
                    var travelled = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { _: androidx.compose.ui.geometry.Offset -> travelled = 0f },
                        onDragEnd = {
                            val lowest = if (showAllGroup) 0 else 1
                            val highest = subscriptions.size + 1
                            val forward = if (swipeLtr) travelled <= -swipeThreshold else travelled >= swipeThreshold
                            val back = if (swipeLtr) travelled >= swipeThreshold else travelled <= -swipeThreshold
                            when {
                                forward -> groupIndex = (groupIndex + 1).coerceAtMost(highest)
                                back -> groupIndex = (groupIndex - 1).coerceAtLeast(lowest)
                            }
                        },
                    ) { _: androidx.compose.ui.input.pointer.PointerInputChange, delta: Float ->
                        travelled += delta
                    }
                }
            }

            if (shown.isEmpty()) {
                EmptyState(
                    Modifier.fillMaxSize().then(groupSwipe)
                        .padding(bottom = contentPadding.calculateBottomPadding()),
                )
            } else {
                val gridPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 4.dp,
                    bottom = contentPadding.calculateBottomPadding() + 16.dp,
                )

                val card: @Composable (VpnProfile, Int, Int) -> Unit = { profile, position, count ->
                    val onCardClick = {
                        if (selecting) {
                            selected = if (profile.id in selected) selected - profile.id
                            else selected + profile.id
                        } else {
                            repository.setActive(profile.id)
                            onServerActivated()
                        }
                    }
                    val shareLink = runCatching { repository.shareLinkOf(profile) }.getOrNull()
                    val onShare = {
                        val pl = runCatching { repository.shareLinkOf(profile) }.getOrNull()
                        if (pl == null) platform.toast(shareUnavailable) else platform.shareText(pl)
                    }
                    val onShareQr = {
                        qrTarget = runCatching { repository.shareLinkOf(profile) }.getOrNull()
                            ?.let { profile.name to it }
                    }
                    val onRename = { renameTarget = profile }
                    val onEdit = { editTarget = profile }
                    val onMoveGroup = { moveTarget = profile }
                    val onPingTcp: () -> Unit = {
                        if (profile.isRakhsh || profile.isLantern || profile.isFirefox) {
                            PingCoordinator.start(
                                profiles = listOf(profile),
                                useRealDelay = false,
                                concurrency = 1,
                                delayUrl = delayTestUrl,
                                chainConfig = repository::chainProbeConfig,
                                carrierFor = repository::overAetherCarrierSettings,
                                carrierSelected = repository::overAetherSelected,
                                clearPings = { repository.clearPings(it, persist = false) },
                                detectCountry = detectServerLocation,
                                onResult = { id, ms, cc -> repository.setPing(id, ms, cc) },
                                flush = { repository.flushProfiles() },
                            )
                        } else scope.launch(kotlinx.coroutines.Dispatchers.Default) {
                            repository.clearPings(listOf(profile.id), persist = false)
                            if (profile.runnable().let { it.isManagedTunnel && !it.isSingBoxConfig }) {
                                // Over-Aether profiles must not be
                                // TCP-pinged direct; fail closed.
                                val ms = if (repository.overAetherSelected(profile)) {
                                    -1L
                                } else {
                                    PingService.tcpPing(profile.address, profile.port)
                                }
                                repository.setPing(
                                    profile.id,
                                    if (ms > 0) ms.toInt() else PingService.FAILED_PING,
                                )
                            } else {
                                // Through measureAll so UDP-only servers get a
                                // real-delay probe and over-Aether profiles go
                                // through the carrier instead of direct TCP.
                                PingService.measureAll(
                                    profiles = listOf(profile),
                                    useRealDelay = false,
                                    chainConfig = repository::chainProbeConfig,
                                    carrierFor = repository::overAetherCarrierSettings,
                                    carrierSelected = repository::overAetherSelected,
                                    detectCountry = detectServerLocation,
                                    onResult = { id, ms, cc -> repository.setPing(id, ms, cc) },
                                )
                            }
                        }
                    }
                    val onPingReal: () -> Unit = {
                        if (profile.isLantern || profile.isRakhsh || profile.isFirefox) {
                            // No Xray config to real-delay through; the
                            // coordinator uses radiance's measured round trip.
                            PingCoordinator.start(
                                profiles = listOf(profile),
                                useRealDelay = true,
                                concurrency = 1,
                                delayUrl = delayTestUrl,
                                chainConfig = repository::chainProbeConfig,
                                carrierFor = repository::overAetherCarrierSettings,
                                carrierSelected = repository::overAetherSelected,
                                clearPings = { repository.clearPings(it, persist = false) },
                                detectCountry = detectServerLocation,
                                onResult = { id, ms, cc -> repository.setPing(id, ms, cc) },
                                flush = { repository.flushProfiles() },
                            )
                        } else scope.launch(kotlinx.coroutines.Dispatchers.Default) {
                            repository.clearPings(listOf(profile.id), persist = false)
                            val ms = PingService.realDelay(
                                profile,
                                url = delayTestUrl.ifBlank { dev.vexa.vpn.data.net.NetworkInfoRepository.DELAY_TEST_URL },
                                chainConfig = repository::chainProbeConfig,
                                carrierFor = repository::overAetherCarrierSettings,
                                carrierSelected = repository::overAetherSelected,
                            )
                            val cc = if (ms > 0 && detectServerLocation &&
                                !repository.overAetherSelected(profile)
                            ) {
                                GeoLookup.countryOf(profile.address)
                            } else {
                                null
                            }
                            repository.setPing(profile.id, if (ms > 0) ms.toInt() else PingService.FAILED_PING, cc)
                        }
                    }
                    val onDelete = {
                        if (confirmRemove) deleteTarget = profile else repository.remove(profile.id)
                    }
                    val subscriptionName = subscriptions.firstOrNull { it.id == profile.subscriptionId }?.name
                    val typeLabel = if (profile.isCustom) stringResource(Res.string.servers_custom_config) else profile.transportLabel
                    // RoutePlan label: the same decision connect
                    // and ping read, so a row can never claim
                    // Direct while the connection rides a carrier
                    // (or the reverse). An explicit direct rule is
                    // labeled too: it stays direct even inside a
                    // carrier, by the user's own rule.
                    val routePlan = repository.routePlan(profile, appSettings)
                    val exitHop = routePlan.exitHop
                    val routeLabel = when {
                        routePlan.isBlocked ->
                            stringResource(Res.string.route_blocked)
                        exitHop?.reason ==
                            dev.vexa.vpn.domain.model.RoutePlan.Reason.GlobalAutoOverAether ->
                            stringResource(Res.string.route_global_auto_aether)
                        exitHop?.reason ==
                            dev.vexa.vpn.domain.model.RoutePlan.Reason.ExplicitManualChain ->
                            stringResource(Res.string.route_manual_chain)
                        exitHop?.reason ==
                            dev.vexa.vpn.domain.model.RoutePlan.Reason.ExplicitCrossChain ->
                            stringResource(Res.string.route_cross_chain)
                        exitHop?.mode ==
                            dev.vexa.vpn.domain.model.RoutePlan.Mode.Carrier ->
                            stringResource(
                                Res.string.route_via_carrier,
                                exitHop.carrierName.orEmpty(),
                            )
                        else -> stringResource(Res.string.route_direct)
                    } + if (routePlan.directRule) {
                        " · " + stringResource(Res.string.route_direct_rule)
                    } else {
                        ""
                    }
                    dev.vexa.vpn.ui.glass.GlassServerRow(
                        name = profile.name,
                        detail = (if (groupIndex == 0 && subscriptionName != null) {
                            typeLabel.removeSuffix(" · sing-box") + " · " + subscriptionName +
                                if (typeLabel.endsWith(" · sing-box")) " · sing-box" else ""
                        } else {
                            typeLabel
                        }) + " · " + routeLabel,
                        country = dev.vexa.vpn.domain.config.ProfileCountry.of(profile),
                        pingMs = profile.lastPingMs,
                        active = profile.id == activeId,
                        selecting = selecting,
                        selected = profile.id in selected,
                        position = position,
                        count = count,
                        twoColumns = twoColumns,
                        onClick = onCardClick,
                        modifier = if (twoColumns) Modifier.fillMaxHeight() else Modifier,
                    ) { close ->
                        ServerMenuItems(
                            profile = profile,
                            shareLink = shareLink,
                            onShare = onShare,
                            onShareQr = onShareQr,
                            onEdit = onEdit,
                            onRename = onRename,
                            onMoveGroup = onMoveGroup,
                            onPingTcp = onPingTcp,
                            onPingReal = onPingReal,
                            onDelete = onDelete,
                            close = close,
                        )
                    }
                }

                val gridState = rememberLazyGridState()
                var order by remember { mutableStateOf(shown) }
                LaunchedEffect(shown) { order = shown }
                val reorderState = rememberReorderableLazyGridState(gridState) { from, to ->

                    val fromIndex = order.indexOfFirst { it.id == from.key }
                    val toIndex = order.indexOfFirst { it.id == to.key }
                    if (fromIndex >= 0 && toIndex >= 0) {
                        order = order.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
                    }
                }
                Box(Modifier.fillMaxSize()) {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(if (twoColumns) 2 else 1),
                        modifier = Modifier.fillMaxSize().then(groupSwipe).mouseDragScrollVertical(gridState),
                        contentPadding = gridPadding,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(if (!twoColumns) 0.dp else 8.dp),
                    ) {
                        if (openSubscription != null) {
                            item(key = "provider-${openSubscription.id}", span = { GridItemSpan(maxLineSpan) }) {
                                dev.vexa.vpn.ui.glass.GlassProviderCard(
                                    sub = openSubscription,
                                    serverCount = shown.size,
                                    updatedAgo = subscriptionUpdatedAgo(openSubscription.lastUpdated),
                                    updating = updatingSubId == openSubscription.id,
                                    animate = !reduceMotion,
                                    onUpdate = { updateSubscription(openSubscription) },
                                    onAccountAction = {
                                        if (openSubscription.isAccount) {
                                            openAccount(openSubscription)
                                        } else {
                                            showSubs = true
                                        }
                                    },
                                    onOpenUrl = { platform.openUri(it) },
                                    modifier = Modifier.padding(bottom = 12.dp),
                                )
                            }
                        }
                        // Diagnostics: every tested Windscribe/Proton
                        // WireGuard server timed out -> UDP is
                        // probably blocked; point at Over Aether.
                        val pinged = shown.filter { it.lastPingMs != null }
                        if (openSubscription != null &&
                            (openSubscription.isWindscribe || openSubscription.isProton) &&
                            openSubscription.accountMode !=
                            dev.vexa.vpn.domain.config.Subscription.MODE_AETHER &&
                            pinged.size >= 3 && pinged.all { (it.lastPingMs ?: 0) <= 0 }
                        ) {
                            item(key = "account-timeout-hint", span = { GridItemSpan(maxLineSpan) }) {
                                Text(
                                    stringResource(Res.string.account_timeout_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                                )
                            }
                        }
                        if (autoMembers.size >= 2) {
                            item(key = "auto-select", span = { GridItemSpan(maxLineSpan) }) {
                                AutoSelectCard(
                                    groupLabel = autoLabel,
                                    memberCount = autoMembers.size,
                                    active = activeId == autoId,
                                    live = autoLive,
                                    memberName = { id -> profiles.firstOrNull { it.id == id }?.name },
                                    onSelect = {
                                        repository.setActive(autoId)
                                        onServerActivated()
                                    },
                                    onDetails = { showAutoSheet = true },
                                    personalization = personalization,
                                    modifier = Modifier.padding(bottom = 12.dp),
                                )
                            }
                        }
                        val needle = glassSearch?.query.orEmpty().trim().lowercase()
                        val visibleOrder = if (needle.isEmpty()) order else order.filter { p ->
                            p.name.lowercase().contains(needle) || p.address.lowercase().contains(needle) ||
                                p.transportLabel.lowercase().contains(needle) || p.protocol.lowercase().contains(needle)
                        }
                        gridItemsIndexed(visibleOrder, key = { _, p -> p.id }) { position, profile ->
                            ReorderableItem(reorderState, key = profile.id) {
                                Box(

                                    Modifier
                                        .then(
                                            Modifier.springEntrance(position, entranceStart, springIn),
                                        )
                                        .then(if (twoColumns) Modifier.fillMaxHeight() else Modifier)

                                        .then(if (position == 0) Modifier else Modifier)
                                        .then(

                                            if (selecting || needle.isNotEmpty()) Modifier
                                            else Modifier.longPressDraggableHandle(
                                                onDragStopped = { repository.reorder(order.map { it.id }) },
                                            ),
                                        ),
                                ) {
                                    card(profile, position, visibleOrder.size)
                                }
                            }
                        }
                    }
                    GridScrollbar(
                        state = gridState,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .padding(
                                top = gridPadding.calculateTopPadding(),
                                bottom = gridPadding.calculateBottomPadding(),
                                end = 2.dp,
                            ),
                    )
                }
            }
        }

    }

    ovpnPrompt?.let { prompt ->
        var username by remember(prompt) { mutableStateOf("") }
        var password by remember(prompt) { mutableStateOf("") }
        val save = {
            val text = prompt.text
            val name = prompt.name
            val user = username
            val pass = password
            ovpnPrompt = null
            scope.launch {
                repository.addOvpn(text, name = name, username = user, password = pass)
                    .onSuccess { platform.toast(getString(Res.string.servers_imported, 1)) }
                    .onFailure { toastImportFailure(it) }
            }
            Unit
        }
        AlertDialog(
            onDismissRequest = { ovpnPrompt = null },
            title = { Text(stringResource(Res.string.ovpn_credentials_title)) },
            text = {
                Column {
                    Text(stringResource(Res.string.ovpn_credentials_body, prompt.name))
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        singleLine = true,
                        label = { Text(stringResource(Res.string.ovpn_username)) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        singleLine = true,
                        label = { Text(stringResource(Res.string.ovpn_password)) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { save() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = save) { Text(stringResource(Res.string.action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { ovpnPrompt = null }) { Text(stringResource(Res.string.action_cancel)) }
            },
        )
    }

    if (showAddSheet) {
        AddServerSheet(
            onOpenCores = {
                showAddSheet = false
                onOpenCores()
            },
            accounts = run {
                val windscribe = subscriptions.filter { it.isWindscribe }
                val collapsed = windscribe.groupBy { it.windscribeUsername }.values.map { buckets ->
                    val primary = buckets.firstOrNull { it.windscribeProtocol == "WireGuard" } ?: buckets.first()
                    primary.copy(serverCount = buckets.sumOf { it.serverCount })
                }
                collapsed + subscriptions.filter {
                    it.isProton || it.isLantern || it.isWhiteDns || it.isRakhsh ||
                        it.isGeph || it.isAmnezia || it.isFirefox
                }
            },
            onAccount = { account ->
                showAddSheet = false
                openAccount(account)
            },
            onDismiss = { showAddSheet = false },
            onPasteLink = {
                showAddSheet = false
                importFromClipboard()
            },
            onImportFile = {
                showAddSheet = false
                importFromFile()
            },
            onScanQr = {
                showAddSheet = false
                platform.scanQrCode { text -> if (text != null) importScanned(text) }
            },
            onScanQrImage = {
                showAddSheet = false
                platform.scanQrFromImage { text -> if (text != null) importScanned(text) }
            },
            onManual = {
                showAddSheet = false
                showManual = true
            },
            onCustom = {
                showAddSheet = false
                showCustomJson = true
            },
            onPsiphon = {
                showAddSheet = false
                showPsiphon = true
            },
            onLantern = {
                showAddSheet = false
                showLanternAccount = true
            },
            onWindscribe = {
                showAddSheet = false
                windscribeTarget = null
                showWindscribe = true
            },
            onProton = {
                showAddSheet = false
                protonTarget = null
                showProton = true
            },
            onDnsTunnel = { engine, transport ->
                showAddSheet = false
                dnsEngine = engine
                dnsTransport = transport
                showDnsTunnel = true
            },
            onMasterDns = {
                showAddSheet = false
                showMasterDns = true
            },
            onOpenConnect = {
                showAddSheet = false
                showOpenConnect = true
            },
            onIkev2 = {
                showAddSheet = false
                showIkev2 = true
            },
            onTor = {
                showAddSheet = false
                showTor = true
            },
            onSsh = {
                showAddSheet = false
                showSsh = true
            },
            onWarp = {
                showAddSheet = false
                showWarp = true
            },
            onProxyChain = {
                showAddSheet = false
                showProxyChain = true
            },
            onCrossChain = {
                showAddSheet = false
                showCrossChain = true
            },
            onSubscription = {
                showAddSheet = false
                showSubs = true
            },
            onWhiteDns = {
                showAddSheet = false
                whiteDnsTarget = null
                showWhiteDns = true
            },
            onRakhsh = {
                showAddSheet = false
                rakhshTarget = null
                showRakhsh = true
            },
            onGeph = {
                showAddSheet = false
                gephTarget = null
                showGeph = true
            },
            onAmnezia = {
                showAddSheet = false
                amneziaTarget = null
                showAmnezia = true
            },
            onFirefox = {
                showAddSheet = false
                firefoxTarget = null
                showFirefox = true
            },
        )
    }

    if (showAmnezia) {
        AmneziaSheet(
            repository = repository,
            existingSubId = amneziaTarget?.id,
            onDismiss = {
                showAmnezia = false
                amneziaTarget = null
            },
            onAdded = {
                showAmnezia = false
                amneziaTarget = null
                toastRes(Res.string.amnezia_added)
                onServerActivated()
            },
        )
    }

    if (showWarp) {
        AetherSheet(
            sessionUsesAether = aetherSessionActive(profiles, activeId),
            onDismiss = { showWarp = false },
            onSave = { name, settings ->
                showWarp = false
                repository.addAether(settings, name)
                toastRes(Res.string.warp_added)
            },
        )
    }

    if (showManual) {
        ManualConfigSheet(
            onDismiss = { showManual = false },
            onSave = { link ->
                showManual = false
                repository.importText(link)
                    .onSuccess { toastRes(Res.string.servers_imported, it) }
                    .onFailure { toastImportFailure(it) }
            },
        )
    }

    if (showDnsTunnel) {
        DnsTunnelSheet(
            repository = repository,
            initialEngine = dnsEngine,
            initialTransport = dnsTransport,
            onDismiss = { showDnsTunnel = false },
            onSave = { name, settings ->
                showDnsTunnel = false
                repository.addDnsTunnel(settings, name)
                onServerActivated()
            },
        )
    }

    if (showMasterDns) {
        MasterDnsSheet(
            repository = repository,
            onDismiss = { showMasterDns = false },
            onSave = { name, settings ->
                showMasterDns = false
                repository.addMasterDns(settings, name)
                onServerActivated()
            },
        )
    }

    if (showOpenConnect) {
        OpenConnectSheet(
            onDismiss = { showOpenConnect = false },
            onSave = { name, settings ->
                showOpenConnect = false
                repository.addOpenConnect(settings, name)
                onServerActivated()
            },
        )
    }

    if (showIkev2) {
        Ikev2Sheet(
            onDismiss = { showIkev2 = false },
            onSave = { name, settings ->
                showIkev2 = false
                repository.addIkev2(settings, name)
                onServerActivated()
            },
        )
    }

    if (showSsh) {
        SshSheet(
            onDismiss = { showSsh = false },
            onSave = { name, settings ->
                showSsh = false
                repository.addSsh(settings, name)
                onServerActivated()
            },
        )
    }


    if (showProxyChain) {
        ProxyChainSheet(
            candidates = chainCandidates,
            onDismiss = { showProxyChain = false },
            onSave = { name, memberIds ->
                showProxyChain = false
                runCatching { repository.addProxyChain(memberIds, name) }
                    .onSuccess { onServerActivated() }
                    .onFailure { platform.toast(it.message ?: name) }
            },
        )
    }

    if (showCrossChain) {
        CrossChainSheet(
            exits = crossExits,
            carriers = crossCarriers,
            pairProblem = crossPairProblem,
            onDismiss = { showCrossChain = false },
            onSave = { name, innerId, outerId ->
                showCrossChain = false
                runCatching { repository.addCrossChain(innerId = innerId, outerId = outerId, name = name) }
                    .onSuccess { onServerActivated() }
                    .onFailure { platform.toast(it.message ?: name) }
            },
        )
    }

    if (showProton) {
        ProtonSheet(
            repository = repository,
            existingSubId = protonTarget?.id,
            initialOverAether = protonTarget?.windscribeOverAether ?: false,
            initialMode = protonTarget?.accountMode,
            initialAetherProfileId = protonTarget?.aetherProfileId.orEmpty(),
            onDismiss = {
                showProton = false
                protonTarget = null
            },
            onAdded = {
                showProton = false
                protonTarget = null
                toastRes(Res.string.proton_added)
                onServerActivated()
            },
        )
    }

    if (showLanternAccount) {
        LanternSheet(
            initial = null,
            initialName = "Lantern",
            onDismiss = { showLanternAccount = false },
            onSave = { _, serverTag, _ ->
                showLanternAccount = false
                repository.installLanternSubscription(selectedTag = serverTag)
                toastRes(Res.string.lantern_added)
                onServerActivated()
            },
        )
    }

    if (showWindscribe) {
        WindscribeSheet(
            repository = repository,
            initialUsername = windscribeTarget?.windscribeUsername.orEmpty(),
            initialMode = windscribeTarget?.accountMode,
            existingSubId = windscribeTarget?.id,
            initialAetherProfileId = windscribeTarget?.aetherProfileId.orEmpty(),
            onDismiss = {
                showWindscribe = false
                windscribeTarget = null
            },
            onAdded = {
                showWindscribe = false
                windscribeTarget = null
                toastRes(Res.string.windscribe_added)
                onServerActivated()
            },
        )
    }

    if (showWhiteDns) {
        WhiteDnsSheet(
            repository = repository,
            existingSubId = whiteDnsTarget?.id,
            initialUrl = whiteDnsTarget?.url.orEmpty(),
            onDismiss = {
                showWhiteDns = false
                whiteDnsTarget = null
            },
            onAdded = {
                showWhiteDns = false
                whiteDnsTarget = null
                toastRes(Res.string.whitedns_added)
                onServerActivated()
            },
        )
    }

    if (showRakhsh) {
        RakhshSheet(
            repository = repository,
            existingSubId = rakhshTarget?.id,
            onDismiss = {
                showRakhsh = false
                rakhshTarget = null
            },
            onAdded = {
                showRakhsh = false
                rakhshTarget = null
                toastRes(Res.string.rakhsh_added)
                onServerActivated()
            },
        )
    }

    if (showGeph) {
        GephSheet(
            repository = repository,
            existingSubId = gephTarget?.id,
            onDismiss = {
                showGeph = false
                gephTarget = null
            },
            onAdded = {
                showGeph = false
                gephTarget = null
                toastRes(Res.string.geph_added)
                onServerActivated()
            },
        )
    }

    if (showFirefox) {
        FirefoxSheet(
            repository = repository,
            existingSubId = firefoxTarget?.id,
            onDismiss = {
                showFirefox = false
                firefoxTarget = null
            },
            onAdded = {
                showFirefox = false
                firefoxTarget = null
                toastRes(Res.string.firefox_added)
                onServerActivated()
            },
        )
    }

    if (showPsiphon) {
        PsiphonSheet(
            aetherProfiles = profiles.filter { it.isAether },
            onDismiss = { showPsiphon = false },
            onSave = { name, settings ->
                showPsiphon = false
                repository.addPsiphon(settings, name)
                onServerActivated()
            },
        )
    }

    if (showTor) {
        TorSheet(
            aetherProfiles = profiles.filter { it.isAether },
            onDismiss = { showTor = false },
            onSave = { name, overAether, aetherProfileId ->
                showTor = false
                repository.addTor(name, overAether = overAether, aetherProfileId = aetherProfileId)
                toastRes(Res.string.tor_added)
                onServerActivated()
            },
        )
    }

    if (showSubs) {
        SubscriptionsSheet(
            repository = repository,
            onDismiss = { showSubs = false },
        )
    }

    if (showCustomJson) {
        RawJsonSheet(
            title = stringResource(Res.string.servers_add_custom),
            initial = "",
            onDismiss = { showCustomJson = false },
            onSave = { text ->
                repository.importText(text).fold(
                    onSuccess = { count ->
                        if (count > 0) {
                            toastRes(Res.string.servers_imported, count)
                            showCustomJson = false
                            null
                        } else {
                            customJsonInvalid
                        }
                    },
                    onFailure = { it.message?.take(160)?.ifBlank { null } ?: customJsonInvalid },
                )
            },
            allowList = true,
        )
    }

    importWarnings.Dialog()

    if (obfuscateCandidates.isNotEmpty()) {
        val pending = obfuscateCandidates
        AlertDialog(
            onDismissRequest = { obfuscateCandidates = emptyList() },
            title = { Text(stringResource(Res.string.wg_obfuscate_title)) },
            text = { Text(stringResource(Res.string.wg_obfuscate_body, pending.size)) },
            confirmButton = {
                TextButton(onClick = {
                    val n = repository.enableWireguardObfuscation(pending)
                    obfuscateCandidates = emptyList()
                    toastRes(Res.string.wg_obfuscate_done, n)
                }) { Text(stringResource(Res.string.wg_obfuscate_enable)) }
            },
            dismissButton = {
                TextButton(onClick = { obfuscateCandidates = emptyList() }) {
                    Text(stringResource(Res.string.wg_obfuscate_keep))
                }
            },
        )
    }

    qrTarget?.let { (qrTitle, qrText) ->
        dev.vexa.vpn.ui.components.QrDialog(
            title = qrTitle,
            text = qrText,
            copyLabel = stringResource(Res.string.action_copy),
            shareLabel = stringResource(Res.string.action_share),
            closeLabel = stringResource(Res.string.action_close),
            unsupportedLabel = stringResource(Res.string.qr_too_large),
            onCopy = { platform.copyToClipboard(qrText); toastRes(Res.string.copied) },
            onShare = { platform.shareText(qrText) },
            onDismiss = { qrTarget = null },
        )
    }

    editTarget?.let { target ->
        val singBoxFormLink = remember(target.id, editAsJson) { if (editAsJson) null else singBoxFormLinkOf(target) }
        val singBoxExtras = remember(target.id, editAsJson) {
            if (editAsJson) {
                null
            } else {
                (target.source as? dev.vexa.vpn.domain.config.ProfileSource.SingBox)?.json
                    ?.let { dev.vexa.vpn.domain.config.SingBoxLinks.fragmentExtras(it) }
            }
        }
        val windscribeMeta = remember(target.id) {
            dev.vexa.vpn.domain.config.WindscribeMeta.parse(target.note)
        }
        when {
            windscribeMeta != null || target.name.contains("Windscribe", ignoreCase = true) -> {
                WindscribeSheet(
                    repository = repository,
                    initialMeta = windscribeMeta,
                    replaceId = target.id,
                    onDismiss = { editTarget = null },
                    onAdded = {
                        toastRes(Res.string.saved)
                        editTarget = null
                    },
                )
            }
            singBoxFormLink != null -> {
                ManualConfigSheet(
                    initialSingBoxLink = singBoxFormLink,
                    onEditJson = { editAsJson = true },
                    onDismiss = { editTarget = null },
                    onSave = { link ->
                        val updated = runCatching {
                            VpnProfile.fromAnyLink(
                                link = link,
                                id = target.id,
                                addedAt = target.addedAt,
                                subscriptionId = target.subscriptionId,
                            )
                        }.getOrNull()
                        if (updated == null) {
                            toastRes(Res.string.config_invalid)
                        } else {
                            val kept = singBoxExtras?.let { extras ->
                                (updated.source as? dev.vexa.vpn.domain.config.ProfileSource.SingBox)?.let { src ->
                                    updated.copy(source = src.copy(json = dev.vexa.vpn.domain.config.SingBoxLinks.withExtras(src.json, extras)))
                                }
                            } ?: updated
                            val saveKept = {
                                repository.update(kept.copy(lastPingMs = target.lastPingMs, countryCode = target.countryCode))
                                toastRes(Res.string.saved)
                            }
                            // The form sheet already confirmed an
                            // insecure link; saved fragment extras
                            // merged back in must not smuggle the
                            // flag past that confirmation.
                            val extrasInsecure = !dev.vexa.vpn.domain.config.InsecureTls.found(link) &&
                                (kept.source as? dev.vexa.vpn.domain.config.ProfileSource.SingBox)
                                    ?.json?.let { dev.vexa.vpn.domain.config.InsecureTls.found(it) } == true
                            if (extrasInsecure) {
                                withImportWarning(
                                    dev.vexa.vpn.domain.config.ImportWarningSet(insecureTls = true),
                                ) { saveKept() }
                            } else {
                                saveKept()
                            }
                        }
                        editTarget = null
                    },
                )
            }
            target.isSingBox && target.standardLink == null || target.isSingBoxConfig -> {
                val source = target.source
                RawJsonSheet(
                    title = stringResource(Res.string.singbox_json_title),
                    initial = when (source) {
                        is dev.vexa.vpn.domain.config.ProfileSource.SingBox -> source.json
                        is dev.vexa.vpn.domain.config.ProfileSource.SingBoxConfig -> source.json
                        else -> ""
                    },
                    onDismiss = { editTarget = null },
                    onSave = { text ->
                        repository.updateSingBox(target.id, text).fold(
                            onSuccess = {
                                toastRes(Res.string.saved)
                                editTarget = null
                                null
                            },
                            onFailure = { it.message?.take(160)?.ifBlank { null } ?: singBoxJsonInvalid },
                        )
                    },
                    flavour = JsonFlavour.SingBox,
                )
            }
            target.isCustom -> {
                RawJsonSheet(
                    title = stringResource(Res.string.custom_json_title),
                    initial = target.rawPayload().orEmpty(),
                    onDismiss = { editTarget = null },
                    onSave = { text ->
                        repository.updateRawJson(target.id, text).fold(
                            onSuccess = {
                                toastRes(Res.string.saved)
                                editTarget = null
                                null
                            },
                            onFailure = { it.message?.take(160)?.ifBlank { null } ?: customJsonInvalid },
                        )
                    },
                )
            }

            target.isAether -> {
                AetherSheet(
                    initial = target.aetherSettings(),
                    initialName = target.name,
                    sessionUsesAether = aetherSessionActive(profiles, activeId),
                    onDismiss = { editTarget = null },
                    onSave = { name, settings ->
                        repository.addAether(settings, name, id = target.id)
                        toastRes(Res.string.saved)
                        editTarget = null
                    },
                )
            }
            target.isLantern -> {
                LanternSheet(
                    initial = target.lanternSettings(),
                    initialName = target.name,
                    onDismiss = { editTarget = null },
                    onSave = { name, serverTag, serverLabel ->
                        repository.addLantern(name, serverTag, serverLabel, id = target.id)
                        toastRes(Res.string.saved)
                        editTarget = null
                    },
                )
            }
            target.isGeph -> {
                GephSheet(
                    repository = repository,
                    existingSubId = target.subscriptionId.takeIf { it.isNotBlank() },
                    onDismiss = { editTarget = null },
                    onAdded = {
                        toastRes(Res.string.saved)
                        editTarget = null
                    },
                )
            }
            target.isFirefox -> {
                FirefoxSheet(
                    repository = repository,
                    existingSubId = target.subscriptionId.takeIf { it.isNotBlank() },
                    onDismiss = { editTarget = null },
                    onAdded = {
                        toastRes(Res.string.saved)
                        editTarget = null
                    },
                )
            }
            target.isPsiphon -> {
                PsiphonSheet(
                    initial = target.psiphonSettings(),
                    initialName = target.name,
                    aetherProfiles = profiles.filter { it.isAether },
                    onDismiss = { editTarget = null },
                    onSave = { name, settings ->
                        repository.addPsiphon(settings, name, id = target.id)
                        toastRes(Res.string.saved)
                        editTarget = null
                    },
                )
            }
            target.isTor -> {
                TorSheet(
                    initialName = target.name,
                    initialOverAether = target.torSettings()?.overAether ?: false,
                    aetherProfiles = profiles.filter { it.isAether },
                    initialAetherProfileId = target.torSettings()?.aetherProfileId.orEmpty(),
                    onDismiss = { editTarget = null },
                    onSave = { name, overAether, aetherProfileId ->
                        repository.addTor(
                            name, overAether = overAether, id = target.id,
                            aetherProfileId = aetherProfileId,
                        )
                        toastRes(Res.string.saved)
                        editTarget = null
                    },
                )
            }
            target.isDnsTunnel -> {
                DnsTunnelSheet(
                    initial = target.dnsTunnelSettings(),
                    initialName = target.name,
                    repository = repository,
                            onDismiss = { editTarget = null },
                    onSave = { name, settings ->

                        repository.addDnsTunnel(settings, name, id = target.id)
                        toastRes(Res.string.saved)
                        editTarget = null
                    },
                )
            }
            target.isMasterDns -> {
                MasterDnsSheet(
                    initial = target.masterDnsSettings(),
                    initialName = target.name,
                    repository = repository,
                            onDismiss = { editTarget = null },
                    onSave = { name, settings ->
                        repository.addMasterDns(settings, name, id = target.id)
                        toastRes(Res.string.saved)
                        editTarget = null
                    },
                )
            }
            target.isOpenConnect -> {
                OpenConnectSheet(
                    initial = target.openConnectSettings(),
                    initialName = target.name,
                    onDismiss = { editTarget = null },
                    onSave = { name, settings ->
                        repository.addOpenConnect(settings, name, id = target.id)
                        toastRes(Res.string.saved)
                        editTarget = null
                    },
                )
            }
            target.isIkev2 -> {
                Ikev2Sheet(
                    initial = target.ikev2Settings(),
                    initialName = target.name,
                    onDismiss = { editTarget = null },
                    onSave = { name, settings ->
                        repository.addIkev2(settings, name, id = target.id)
                        toastRes(Res.string.saved)
                        editTarget = null
                    },
                )
            }
            target.isProxyChain -> {
                ProxyChainSheet(
                    candidates = chainCandidates,
                    initialName = target.name,
                    initialMemberIds = target.proxyChainSettings().orEmpty(),
                    onDismiss = { editTarget = null },
                    onSave = { name, memberIds ->
                        runCatching { repository.addProxyChain(memberIds, name, id = target.id) }
                            .onSuccess { toastRes(Res.string.saved) }
                            .onFailure { platform.toast(it.message ?: name) }
                        editTarget = null
                    },
                )
            }
            target.isCrossChain -> {
                val (inId, outId) = target.crossChainSettings() ?: ("" to "")
                CrossChainSheet(
                    exits = crossExits,
                    carriers = crossCarriers,
                    pairProblem = crossPairProblem,
                    initialName = target.name,
                    initialInnerId = inId,
                    initialOuterId = outId,
                    onDismiss = { editTarget = null },
                    onSave = { name, innerId, outerId ->
                        runCatching { repository.addCrossChain(innerId, outerId, name, id = target.id) }
                            .onSuccess { toastRes(Res.string.saved) }
                            .onFailure { platform.toast(it.message ?: name) }
                        editTarget = null
                    },
                )
            }
            target.isSsh -> {
                SshSheet(
                    initial = target.sshSettings(),
                    initialName = target.name,
                    onDismiss = { editTarget = null },
                    onSave = { name, settings ->
                        repository.update(
                            VpnProfile.fromSsh(settings = settings, id = target.id, addedAt = target.addedAt, name = name),
                        )
                        toastRes(Res.string.saved)
                        editTarget = null
                    },
                )
            }
            else -> {
                val parsed = remember(target.id) { target.linkServer }
                if (parsed == null) {
                    LaunchedEffect(target.id) {
                        toastRes(Res.string.edit_unsupported)
                        editTarget = null
                    }
                } else {
                    ManualConfigSheet(
                        initial = parsed,
                        onDismiss = { editTarget = null },
                        onSave = { link ->
                            val updated = runCatching {
                                VpnProfile.fromAnyLink(
                                    link = link,
                                    id = target.id,
                                    addedAt = target.addedAt,
                                    subscriptionId = target.subscriptionId,
                                )
                            }.getOrNull()
                            if (updated == null) {
                                toastRes(Res.string.config_invalid)
                            } else {
                                repository.update(updated.copy(lastPingMs = target.lastPingMs))
                                toastRes(Res.string.saved)
                            }
                            editTarget = null
                        },
                    )
                }
            }
        }
    }

    renameTarget?.let { target ->
        var name by remember(target.id) { mutableStateOf(target.name) }
        val save = {
            repository.rename(target.id, name.trim().ifBlank { target.name })
            renameTarget = null
        }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(stringResource(Res.string.servers_rename)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = save) { Text(stringResource(Res.string.action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }

    confirmDeleteInvalid?.let { count ->
        AlertDialog(
            onDismissRequest = { confirmDeleteInvalid = null },
            icon = { Icon(painterResource(Res.drawable.ic_delete), null) },
            title = { Text(stringResource(Res.string.del_invalid)) },
            text = { Text(stringResource(Res.string.del_invalid_confirm, count)) },
            confirmButton = {
                TextButton(
                    enabled = count > 0,
                    onClick = {
                        confirmDeleteInvalid = null
                        scope.launch {
                            val removed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                repository.removeInvalid()
                            }
                            toastRes(Res.string.removed_count, removed)
                        }
                    },
                ) { Text(stringResource(Res.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteInvalid = null }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }

    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            icon = { Icon(painterResource(Res.drawable.ic_delete), null) },
            title = { Text(stringResource(Res.string.del_all)) },
            text = { Text(stringResource(Res.string.del_all_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteAll = false

                    val removed = servers.size
                    repository.removeAll { true }
                    toastRes(Res.string.removed_count, removed)
                }) { Text(stringResource(Res.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteAll = false }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }

    if (moveSelectionTo) {
        AlertDialog(
            onDismissRequest = { moveSelectionTo = false },
            title = { Text(stringResource(Res.string.groups_move)) },
            text = {
                Column {
                    listOf("" to stringResource(Res.string.groups_manual)).plus(
                        subscriptions.map { it.id to it.name },
                    ).forEach { (id, label) ->
                        TextButton(
                            onClick = {
                                val moved = selected.size
                                repository.moveToGroup(selected, id)
                                moveSelectionTo = false
                                selecting = false
                                selected = emptySet()
                                toastRes(Res.string.select_moved, moved)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(label, modifier = Modifier.weight(1f))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { moveSelectionTo = false }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }

    if (confirmDeleteSelection) {
        AlertDialog(
            onDismissRequest = { confirmDeleteSelection = false },
            title = { Text(stringResource(Res.string.action_delete)) },
            text = { Text(stringResource(Res.string.select_delete_confirm, selected.size)) },
            confirmButton = {
                TextButton(onClick = {
                    val n = selected.size
                    repository.removeAll(selected)
                    confirmDeleteSelection = false
                    selecting = false
                    selected = emptySet()
                    toastRes(Res.string.removed_count, n)
                }) { Text(stringResource(Res.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteSelection = false }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }

    moveTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { moveTarget = null },
            title = { Text(stringResource(Res.string.groups_move)) },
            text = {
                Column {
                    listOf("" to stringResource(Res.string.groups_manual)).plus(
                        subscriptions.map { it.id to it.name },
                    ).forEach { (id, label) ->
                        TextButton(
                            onClick = {
                                repository.moveToGroup(target.id, id)
                                moveTarget = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                label,
                                modifier = Modifier.weight(1f),
                                fontWeight = if (target.subscriptionId == id) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { moveTarget = null }) { Text(stringResource(Res.string.action_cancel)) }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            icon = { Icon(painterResource(Res.drawable.ic_delete), null) },
            title = { Text(stringResource(Res.string.servers_delete_confirm_title)) },
            text = { Text(stringResource(Res.string.servers_delete_confirm_body, target.name)) },
            confirmButton = {
                TextButton(onClick = {
                    repository.remove(target.id)
                    deleteTarget = null
                }) { Text(stringResource(Res.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun GroupTab(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    onMenu: (() -> Unit)? = null,
) {
    dev.vexa.vpn.ui.glass.GlassGroupChip(
        label = label,
        count = count,
        selected = selected,
        onClick = onClick,
        onLongClick = onMenu,
        modifier = if (onMenu != null) Modifier.onSecondaryClick(onMenu) else Modifier,
    )
}

@Composable
private fun AddServerSheet(
    onOpenCores: () -> Unit = {},
    accounts: List<dev.vexa.vpn.domain.config.Subscription>,
    onAccount: (dev.vexa.vpn.domain.config.Subscription) -> Unit,
    onDismiss: () -> Unit,
    onPasteLink: () -> Unit,
    onImportFile: () -> Unit,
    onScanQr: () -> Unit,
    onScanQrImage: () -> Unit,
    onManual: () -> Unit,
    onCustom: () -> Unit,
    onPsiphon: () -> Unit,
    onLantern: () -> Unit,
    onWindscribe: () -> Unit,
    onProton: () -> Unit,
    onDnsTunnel: (String, String?) -> Unit,
    onMasterDns: () -> Unit,
    onOpenConnect: () -> Unit,
    onIkev2: () -> Unit,
    onTor: () -> Unit,
    onSsh: () -> Unit,
    onWarp: () -> Unit,
    onProxyChain: () -> Unit,
    onCrossChain: () -> Unit,
    onSubscription: () -> Unit,
    onWhiteDns: () -> Unit = {},
    onRakhsh: () -> Unit = {},
    onGeph: () -> Unit = {},
    onAmnezia: () -> Unit = {},
    onFirefox: () -> Unit = {},
) {
    GlassAddServerSheet(
        onOpenCores,
        accounts, onAccount,
        onDismiss, onPasteLink, onImportFile, onScanQr, onScanQrImage, onManual, onCustom, onPsiphon, onLantern, onWindscribe, onProton, onDnsTunnel,
        onMasterDns, onOpenConnect, onIkev2, onTor, onSsh, onWarp, onProxyChain, onCrossChain, onSubscription,
        onWhiteDns = onWhiteDns, onRakhsh = onRakhsh,
        onGeph = onGeph, onAmnezia = onAmnezia,
        onFirefox = onFirefox,
    )
}

@Composable
private fun GlassAddServerSheet(
    onOpenCores: () -> Unit = {},
    accounts: List<dev.vexa.vpn.domain.config.Subscription>,
    onAccount: (dev.vexa.vpn.domain.config.Subscription) -> Unit,
    onDismiss: () -> Unit,
    onPasteLink: () -> Unit,
    onImportFile: () -> Unit,
    onScanQr: () -> Unit,
    onScanQrImage: () -> Unit,
    onManual: () -> Unit,
    onCustom: () -> Unit,
    onPsiphon: () -> Unit,
    onLantern: () -> Unit,
    onWindscribe: () -> Unit,
    onProton: () -> Unit,
    onDnsTunnel: (String, String?) -> Unit,
    onMasterDns: () -> Unit,
    onOpenConnect: () -> Unit,
    onIkev2: () -> Unit,
    onTor: () -> Unit,
    onSsh: () -> Unit,
    onWarp: () -> Unit,
    onProxyChain: () -> Unit,
    onCrossChain: () -> Unit,
    onSubscription: () -> Unit,
    onWhiteDns: () -> Unit = {},
    onRakhsh: () -> Unit = {},
    onGeph: () -> Unit = {},
    onAmnezia: () -> Unit = {},
    onFirefox: () -> Unit = {},
) {
    val ios = dev.vexa.vpn.ui.glass.IosColors
    val icons = dev.vexa.vpn.ui.glass.GlassIcons
    val free = stringResource(Res.string.add_free_badge)
    val platform = LocalPlatform.current
    // Core status per option: each required core gets its own chip
    // (core name, like the green Free badge) coloured by status --
    // blue installed, red missing, amber update needed -- instead of
    // a "Xray core: Not installed" subtitle. Tapping a missing-core
    // option still goes to the Cores page instead of failing
    // silently later (see guarded below).
    val coreStore = dev.vexa.vpn.ui.cores.LocalCoreStoreUi.current
    val coreItems by (coreStore?.cores
        ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList()))
        .collectAsStateWithLifecycle()
    val statusNotInstalled = stringResource(Res.string.cores_status_not_installed)
    val statusInstalled = stringResource(Res.string.cores_status_installed)
    val statusUpdate = stringResource(Res.string.cores_status_update)
    // Screen-reader text for a chip: colour alone must not be the
    // only place the status lives.
    val chipStatusFormat = stringResource(Res.string.cores_add_chip_a11y, "%1\$s", "%2\$s")
    fun coreChips(coreIds: List<String>): List<dev.vexa.vpn.ui.glass.GlassRowChip> =
        dev.vexa.vpn.ui.cores.CoreAddStatusLogic.chips(coreItems, coreIds).map { chip ->
            // Fixed saturated fills (not theme tints) so blue/red/
            // amber read the same in light and dark, with text that
            // keeps its contrast on each fill.
            val (background, content) = when (chip.tone) {
                dev.vexa.vpn.ui.cores.CoreChipTone.Blue -> Color(0xFF1565C0) to Color.White
                dev.vexa.vpn.ui.cores.CoreChipTone.Red -> Color(0xFFC62828) to Color.White
                dev.vexa.vpn.ui.cores.CoreChipTone.Amber -> Color(0xFFFFA000) to Color(0xFF212121)
            }
            val statusLabel = when (chip.status) {
                dev.vexa.vpn.ui.cores.CoreAddStatus.Missing -> statusNotInstalled
                dev.vexa.vpn.ui.cores.CoreAddStatus.UpdateAvailable -> statusUpdate
                else -> statusInstalled
            }
            dev.vexa.vpn.ui.glass.GlassRowChip(
                label = chip.name,
                background = background,
                contentColor = content,
                contentDescription = chipStatusFormat
                    .replace("%1\$s", chip.name)
                    .replace("%2\$s", statusLabel),
            )
        }
    fun guarded(coreIds: List<String>, action: () -> Unit): () -> Unit = {
        if (dev.vexa.vpn.ui.cores.CoreAddStatusLogic.of(coreItems, coreIds) ==
            dev.vexa.vpn.ui.cores.CoreAddStatus.Missing
        ) {
            onOpenCores()
        } else {
            action()
        }
    }
    dev.vexa.vpn.ui.glass.GlassSheet(
        title = stringResource(Res.string.servers_add),
        sheetState = rememberAppSheetState(),
        onDismiss = onDismiss,
    ) {
        dev.vexa.vpn.ui.glass.GlassSheetGroup(stringResource(Res.string.add_group_accounts)) {
            val windscribe = accounts.filter { it.isWindscribe }
            if (windscribe.isEmpty()) {
                dev.vexa.vpn.ui.glass.GlassSheetRow(
                    accountProviderTitle(proton = false), ios.blue(false), icons.Globe, guarded(listOf("xray"), onWindscribe),
                    badge = accountBadge(proton = false, account = null),
                    subtitle = accountSubtitle(null), chips = coreChips(listOf("xray")),
                )
            } else {
                windscribe.forEach { account ->
                    dev.vexa.vpn.ui.glass.GlassSheetRow(
                        accountProviderTitle(proton = false), ios.blue(false), icons.Globe, { onAccount(account) },
                        badge = accountBadge(proton = false, account = account),
                        subtitle = accountSubtitle(account),
                    )
                }
            }
            val proton = accounts.filter { it.isProton }
            if (proton.isEmpty()) {
                dev.vexa.vpn.ui.glass.GlassSheetRow(
                    accountProviderTitle(proton = true), ios.blue(false), icons.Shield, guarded(listOf("xray"), onProton),
                    badge = accountBadge(proton = true, account = null),
                    subtitle = accountSubtitle(null, proton = true), chips = coreChips(listOf("xray")),
                )
            } else {
                proton.forEach { account ->
                    dev.vexa.vpn.ui.glass.GlassSheetRow(
                        accountProviderTitle(proton = true), ios.blue(false), icons.Shield, { onAccount(account) },
                        badge = accountBadge(proton = true, account = account),
                        subtitle = accountSubtitle(account, proton = true),
                    )
                }
            }
            val whiteDns = accounts.filter { it.isWhiteDns }
            if (whiteDns.isEmpty()) {
                dev.vexa.vpn.ui.glass.GlassSheetRow(
                    accountKindTitle(dev.vexa.vpn.domain.config.Subscription.KIND_WHITEDNS),
                    ios.teal(false), icons.Antenna, guarded(listOf("dnstt", "xray"), onWhiteDns),
                    subtitle = accountNotAddedSubtitle(), chips = coreChips(listOf("dnstt", "xray")),
                )
            } else {
                whiteDns.forEach { account ->
                    dev.vexa.vpn.ui.glass.GlassSheetRow(
                        accountKindTitle(account.kind), ios.teal(false), icons.Antenna, { onAccount(account) },
                        subtitle = accountSubtitle(account),
                    )
                }
            }
            val rakhsh = accounts.filter { it.isRakhsh }
            if (rakhsh.isEmpty()) {
                dev.vexa.vpn.ui.glass.GlassSheetRow(
                    accountKindTitle(dev.vexa.vpn.domain.config.Subscription.KIND_RAKHSH),
                    ios.orange(false), icons.Bolt, guarded(listOf("rakhsh", "xray"), onRakhsh),
                    subtitle = accountNotAddedSubtitle(), chips = coreChips(listOf("rakhsh", "xray")),
                )
            } else {
                rakhsh.forEach { account ->
                    dev.vexa.vpn.ui.glass.GlassSheetRow(
                        accountKindTitle(account.kind), ios.orange(false), icons.Bolt, { onAccount(account) },
                        subtitle = accountSubtitle(account),
                    )
                }
            }
            val geph = accounts.filter { it.isGeph }
            if (geph.isEmpty()) {
                dev.vexa.vpn.ui.glass.GlassSheetRow(
                    accountKindTitle(dev.vexa.vpn.domain.config.Subscription.KIND_GEPH),
                    ios.green(false), icons.Shield, guarded(listOf("geph", "xray"), onGeph),
                    badge = accountKindBadge(dev.vexa.vpn.domain.config.Subscription.KIND_GEPH),
                    subtitle = accountNotAddedSubtitle(), chips = coreChips(listOf("geph", "xray")),
                )
            } else {
                geph.forEach { account ->
                    dev.vexa.vpn.ui.glass.GlassSheetRow(
                        accountKindTitle(account.kind), ios.green(false), icons.Shield, { onAccount(account) },
                        badge = accountKindBadge(account.kind),
                        subtitle = accountSubtitle(account),
                    )
                }
            }
            val amnezia = accounts.filter { it.isAmnezia }
            if (amnezia.isEmpty()) {
                dev.vexa.vpn.ui.glass.GlassSheetRow(
                    accountKindTitle(dev.vexa.vpn.domain.config.Subscription.KIND_AMNEZIA),
                    ios.purple(false), icons.LockShield, guarded(listOf("xray"), onAmnezia),
                    badge = accountKindBadge(dev.vexa.vpn.domain.config.Subscription.KIND_AMNEZIA),
                    subtitle = accountNotAddedSubtitle(), chips = coreChips(listOf("xray")),
                )
            } else {
                amnezia.forEach { account ->
                    dev.vexa.vpn.ui.glass.GlassSheetRow(
                        accountKindTitle(account.kind), ios.purple(false), icons.LockShield, { onAccount(account) },
                        badge = accountKindBadge(account.kind),
                        subtitle = accountSubtitle(account),
                    )
                }
            }
            val firefox = accounts.filter { it.isFirefox }
            if (firefox.isEmpty()) {
                dev.vexa.vpn.ui.glass.GlassSheetRow(
                    accountKindTitle(dev.vexa.vpn.domain.config.Subscription.KIND_FIREFOX),
                    ios.orange(false), icons.Globe, guarded(listOf("xray"), onFirefox),
                    badge = accountKindBadge(dev.vexa.vpn.domain.config.Subscription.KIND_FIREFOX),
                    subtitle = accountNotAddedSubtitle(), chips = coreChips(listOf("xray")),
                )
            } else {
                firefox.forEach { account ->
                    dev.vexa.vpn.ui.glass.GlassSheetRow(
                        accountKindTitle(account.kind), ios.orange(false), icons.Globe, { onAccount(account) },
                        badge = accountKindBadge(account.kind),
                        subtitle = accountSubtitle(account),
                    )
                }
            }
        }
        dev.vexa.vpn.ui.glass.GlassSheetGroup(stringResource(Res.string.add_group_import)) {
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.servers_add_clipboard), ios.blue(false), icons.Clipboard, onPasteLink)
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.servers_add_file), ios.teal(false), icons.Folder, onImportFile)
            if (platform.supportsQrScan) {
                dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.servers_add_scan_qr), ios.gray(false), icons.QrFill, onScanQr)
            }
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.servers_add_scan_image), ios.indigo(false), icons.Qr, onScanQrImage)
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.servers_add_manual), ios.orange(false), icons.Pencil, onManual)
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.servers_add_custom), ios.gray(false), icons.Code, onCustom)
        }
        dev.vexa.vpn.ui.glass.GlassSheetGroup(stringResource(Res.string.add_group_tunnels)) {
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.warp_add_title), ios.orange(false), icons.Cloud, guarded(listOf("aether", "xray"), onWarp), badge = free, chips = coreChips(listOf("aether", "xray")))
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.lantern_add_title), ios.yellow(false), icons.Sparkles, guarded(listOf("lantern", "xray"), onLantern), badge = free, chips = coreChips(listOf("lantern", "xray")))
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.psiphon_add_title), ios.green(false), icons.Bolt, guarded(listOf("psiphon", "xray"), onPsiphon), badge = free, chips = coreChips(listOf("psiphon", "xray")))
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.tor_add_title), ios.purple(false), icons.Layers, guarded(listOf("tor", "xray"), onTor), badge = free, chips = coreChips(listOf("tor", "xray")))
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.ssh_add_title), ios.gray(false), icons.Code, guarded(listOf("xray"), onSsh), chips = coreChips(listOf("xray")))
        }
        dev.vexa.vpn.ui.glass.GlassSheetGroup(stringResource(Res.string.add_group_dns)) {
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.dns_add_doh), ios.blue(false), icons.Globe, onClick = guarded(listOf("xray")) { onDnsTunnel("doh", "doh") }, chips = coreChips(listOf("xray")))
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.dns_add_cottendns), ios.blue(false), icons.Globe, onClick = guarded(listOf("cottendns", "xray")) { onDnsTunnel("cottendns", null) }, chips = coreChips(listOf("cottendns", "xray")))
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.master_dns_add_title), ios.teal(false), icons.Globe, guarded(listOf("masterdns", "xray"), onMasterDns), chips = coreChips(listOf("masterdns", "xray")))
        }
        dev.vexa.vpn.ui.glass.GlassSheetGroup(stringResource(Res.string.add_group_vpn)) {
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.openconnect_add_title), ios.indigo(false), icons.LockShield, guarded(listOf("openconnect", "xray"), onOpenConnect), chips = coreChips(listOf("openconnect", "xray")))
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.ikev2_add_title), ios.blue(false), icons.Lock, onIkev2)
        }
        dev.vexa.vpn.ui.glass.GlassSheetGroup(stringResource(Res.string.add_group_chains)) {
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.proxychain_add_title), ios.mint(false), icons.Link, onProxyChain)
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.crosschain_add_title), ios.purple(false), icons.Merge, onCrossChain)
        }
        dev.vexa.vpn.ui.glass.GlassSheetGroup(stringResource(Res.string.add_group_subscription)) {
            dev.vexa.vpn.ui.glass.GlassSheetRow(stringResource(Res.string.subs_add), ios.purple(false), icons.Subscriptions, onSubscription)
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        MorphingBlob(progress = 0.35f, brush = VexaGradients.idle, modifier = Modifier.size(136.dp)) {
            Icon(
                painterResource(Res.drawable.ic_dns),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(50.dp),
            )
        }
        Spacer(Modifier.height(22.dp))
        Text(
            stringResource(Res.string.servers_empty_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(Res.string.servers_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun RawJsonSheet(
    title: String,
    initial: String,
    onDismiss: () -> Unit,

    onSave: (String) -> String?,

    flavour: JsonFlavour = JsonFlavour.Xray,

    allowList: Boolean = false,
) {
    val platform = LocalPlatform.current
    var text by remember { mutableStateOf(initial) }

    val parsed = remember(text) {
        runCatching { JsonEditor.json.parseToJsonElement(dev.vexa.vpn.domain.config.Jsonc.strip(text)) }
    }
    val lines = remember(text) { text.count { it == '\n' } + 1 }

    var saveError by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(text) { saveError = null }

    // Raw routing/DNS runs verbatim: warn before saving a config
    // whose own settings can leak (see RawConfigLeak), that turns
    // off certificate verification, or that opens a local proxy.
    var pendingWarnings by remember {
        mutableStateOf<dev.vexa.vpn.domain.config.ImportWarningSet?>(null)
    }
    pendingWarnings?.let { warnings ->
        ImportWarningDialog(
            warnings = warnings,
            onProceed = {
                pendingWarnings = null
                saveError = onSave(text.trim())
            },
            onCancel = { pendingWarnings = null },
        )
    }

    val usable = remember(text, flavour) {
        parsed.isSuccess && when (flavour) {
            JsonFlavour.Xray -> dev.vexa.vpn.domain.config.CustomConfig.looksLikeCustomJson(text) &&
                (allowList || parsed.getOrNull() is kotlinx.serialization.json.JsonObject)
            JsonFlavour.SingBox ->
                dev.vexa.vpn.domain.config.SingBoxJson.shapeOf(text) !=
                    dev.vexa.vpn.domain.config.SingBoxJson.Shape.None
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,

        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
    ) {
        dev.vexa.vpn.ui.platform.SecureWindow()
        Column(
            Modifier
                .fillMaxSize()
                .imePadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AssistChip(
                    onClick = { parsed.getOrNull()?.let { text = JsonEditor.pretty.encodeToString(it) } },
                    enabled = parsed.isSuccess,
                    label = { Text(stringResource(Res.string.json_format)) },
                )
                AssistChip(
                    onClick = { parsed.getOrNull()?.let { text = JsonEditor.json.encodeToString(it) } },
                    enabled = parsed.isSuccess,
                    label = { Text(stringResource(Res.string.json_minify)) },
                )
                AssistChip(
                    onClick = { platform.copyToClipboard(text) },
                    label = { Text(stringResource(Res.string.action_copy)) },
                )
                AssistChip(
                    onClick = { platform.readClipboard()?.takeIf { it.isNotBlank() }?.let { text = it } },
                    label = { Text(stringResource(Res.string.json_paste)) },
                )
            }

            Text(
                text = saveError ?: parsed.fold(
                    onSuccess = {
                        if (usable) {
                            stringResource(Res.string.json_valid, lines)
                        } else when (flavour) {
                            JsonFlavour.Xray -> stringResource(Res.string.custom_json_invalid)
                            JsonFlavour.SingBox -> stringResource(Res.string.singbox_json_invalid)
                        }
                    },
                    onFailure = {
                        stringResource(Res.string.json_broken, it.message?.take(120).orEmpty())
                    },
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (usable && saveError == null) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.error,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )

            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(Res.string.custom_json_hint)) },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                ),
                isError = text.isNotBlank() && !usable,

                modifier = Modifier.fillMaxWidth().weight(1f),
            )

            Button(
                onClick = {
                    val warnings = dev.vexa.vpn.domain.config.ImportWarningSet(
                        insecureTls = dev.vexa.vpn.domain.config.InsecureTls.found(text),
                        leakRisks = when (flavour) {
                            JsonFlavour.Xray ->
                                dev.vexa.vpn.domain.config.RawConfigLeak.analyzeXray(text)
                            JsonFlavour.SingBox ->
                                dev.vexa.vpn.domain.config.RawConfigLeak.analyzeSingBox(text)
                        },
                    )
                    if (warnings.isEmpty) saveError = onSave(text.trim()) else pendingWarnings = warnings
                },
                enabled = usable,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                Text(stringResource(Res.string.action_save), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

private enum class JsonFlavour { Xray, SingBox }

private object JsonEditor {
    val json = kotlinx.serialization.json.Json { prettyPrint = false }
    val pretty = kotlinx.serialization.json.Json { prettyPrint = true }
}

private data class OvpnPrompt(val text: String, val name: String)

@Composable
private fun Modifier.springEntrance(index: Int, startedAt: Long, enabled: Boolean): Modifier {
    if (!enabled || currentTimeMillis() - startedAt > ENTRANCE_WINDOW_MS) return this
    val reveal = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(index.coerceAtMost(ENTRANCE_STAGGER_LIMIT) * ENTRANCE_STEP_MS)
        reveal.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.62f, stiffness = 380f))
    }
    return graphicsLayer {
        val v = reveal.value
        alpha = v.coerceIn(0f, 1f)
        translationY = (1f - v) * 26.dp.toPx()
        val s = 0.96f + 0.04f * v
        scaleX = s
        scaleY = s
    }
}

private const val ENTRANCE_WINDOW_MS = 800L
private const val ENTRANCE_STAGGER_LIMIT = 12
private const val ENTRANCE_STEP_MS = 45L

private fun singBoxFormLinkOf(profile: VpnProfile): String? {
    val source = profile.source as? dev.vexa.vpn.domain.config.ProfileSource.SingBox ?: return null
    source.link?.let { link -> return link.takeIf { dev.vexa.vpn.domain.config.SingBoxLinks.handles(it) } }
    val root = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(dev.vexa.vpn.domain.config.Jsonc.strip(source.json))
    }.getOrNull() as? kotlinx.serialization.json.JsonObject ?: return null
    if (root.containsKey("endpoints")) return null
    val outbound = (root["outbounds"] as? kotlinx.serialization.json.JsonArray)?.singleOrNull()
        as? kotlinx.serialization.json.JsonObject ?: return null
    if (!dev.vexa.vpn.domain.config.SingBoxLinks.formEditable(outbound)) return null
    val tag = (outbound["tag"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: profile.name
    return dev.vexa.vpn.domain.config.SingBoxLinks.build(outbound, tag)
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.ServerMenuItems(
    profile: VpnProfile,
    shareLink: String?,
    onShare: () -> Unit,
    onShareQr: () -> Unit,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onMoveGroup: (() -> Unit)?,
    onPingTcp: () -> Unit,
    onPingReal: () -> Unit,
    onDelete: () -> Unit,
    close: () -> Unit,
) {
    dev.vexa.vpn.ui.glass.VexaMenuItem(
        text = stringResource(Res.string.action_share),
        icon = Res.drawable.ic_ios_share,
        glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Share,

        enabled = shareLink != null,
        onClick = { close(); onShare() },
    )
    dev.vexa.vpn.ui.glass.VexaMenuItem(
        text = stringResource(Res.string.action_share_qr),
        icon = Res.drawable.ic_qr_code_2,
        glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Qr,
        enabled = shareLink != null,
        onClick = { close(); onShareQr() },
    )
    dev.vexa.vpn.ui.glass.VexaMenuItem(
        text = stringResource(Res.string.action_edit),
        icon = Res.drawable.ic_edit,
        glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Pencil,
        onClick = { close(); onEdit() },
    )
    dev.vexa.vpn.ui.glass.VexaMenuItem(
        text = stringResource(Res.string.servers_rename),
        icon = Res.drawable.ic_description,
        glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Doc,
        onClick = { close(); onRename() },
    )
    onMoveGroup?.let { move ->
        dev.vexa.vpn.ui.glass.VexaMenuItem(
            text = stringResource(Res.string.groups_move),
            icon = Res.drawable.ic_add_link,
            glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Folder,
            onClick = { close(); move() },
        )
    }

    if ((!profile.isManagedTunnel || profile.isSingBoxConfig) && !profile.isDnsBasedTunnel) {
        dev.vexa.vpn.ui.glass.VexaMenuItem(
            text = stringResource(Res.string.ping_tcp),
            icon = Res.drawable.ic_speed,
            glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Speed,
            onClick = { close(); onPingTcp() },
        )
        dev.vexa.vpn.ui.glass.VexaMenuItem(
            text = stringResource(Res.string.ping_real),
            icon = Res.drawable.ic_bolt,
            glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Bolt,
            onClick = { close(); onPingReal() },
        )
    }
    dev.vexa.vpn.ui.glass.VexaMenuDivider()
    dev.vexa.vpn.ui.glass.VexaMenuItem(
        text = stringResource(Res.string.action_delete),
        icon = Res.drawable.ic_delete,
        glassIcon = dev.vexa.vpn.ui.glass.GlassIcons.Trash,
        destructive = true,
        onClick = { close(); onDelete() },
    )
}

@Composable
private fun subscriptionUpdatedAgo(lastUpdated: Long): String? {
    if (lastUpdated <= 0L) return null
    val minutes = ((currentTimeMillis() - lastUpdated) / 60_000L).coerceAtLeast(0L).toInt()
    return when {
        minutes < 1 -> stringResource(Res.string.glass_updated_now)
        minutes < 60 -> stringResource(Res.string.glass_updated_minutes, minutes)
        minutes < 48 * 60 -> stringResource(Res.string.glass_updated_hours, minutes / 60)
        else -> stringResource(Res.string.glass_updated_days, minutes / (24 * 60))
    }
}

internal fun aetherSessionActive(profiles: List<dev.vexa.vpn.domain.config.VpnProfile>, activeId: String?): Boolean {
    val state = dev.vexa.vpn.core.VpnManager.status.value.state
    if (!state.isActive && !state.isTransitioning) return false
    val active = profiles.firstOrNull { it.id == activeId } ?: return false
    if (active.isAether) return true
    val (inner, outer) = active.crossChainSettings() ?: return false
    return profiles.any { (it.id == inner || it.id == outer) && it.isAether }
}
