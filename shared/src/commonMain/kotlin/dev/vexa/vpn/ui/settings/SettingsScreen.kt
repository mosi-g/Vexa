@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.animation.ExperimentalSharedTransitionApi::class,
)

package dev.vexa.vpn.ui.settings

import dev.vexa.vpn.ui.platform.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import dev.vexa.vpn.ui.motion.transitionDecoration
import org.jetbrains.compose.resources.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.*
import dev.vexa.vpn.platform.AppInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.vexa.vpn.ui.platform.AutomaticRendering
import dev.vexa.vpn.ui.platform.LocalPlatform
import dev.vexa.vpn.domain.model.AppLanguage
import dev.vexa.vpn.domain.model.AppSettings
import dev.vexa.vpn.domain.model.RenderingMode
import dev.vexa.vpn.domain.model.FragmentPackets
import dev.vexa.vpn.domain.model.HevLogLevel
import dev.vexa.vpn.domain.model.LogLevel
import dev.vexa.vpn.domain.model.NotifChip
import dev.vexa.vpn.domain.model.OutboundDomainResolve
import dev.vexa.vpn.domain.model.RunMode
import dev.vexa.vpn.domain.model.UiFontScale
import dev.vexa.vpn.domain.model.VpnBypassLan
import dev.vexa.vpn.domain.model.VpnInterfaceAddress
import dev.vexa.vpn.domain.model.SingBoxMuxProtocol
import dev.vexa.vpn.domain.model.SingBoxStack
import dev.vexa.vpn.domain.model.XudpQuic
import dev.vexa.vpn.ui.theme.toPersonalization
import dev.vexa.vpn.domain.config.LocalPorts
import dev.vexa.vpn.domain.config.LocalProxyAuth
import dev.vexa.vpn.domain.config.SingBoxTuning
import dev.vexa.vpn.domain.config.effectiveLanSocksPort
import dev.vexa.vpn.domain.config.effectiveLocalProxyPort
import dev.vexa.vpn.platform.secureRandomToken
import dev.vexa.vpn.ui.platform.appVerticalScroll

enum class SettingsPage {
    Root, Ui, Vpn, Core, Routing, PerApp, Mux, Fragment, Observatory, Advanced, Mode, Assets, SingBox,
    DnsProtocols, Tor, TorBridges, Ssh, Support, SpeedTest, Map, Privacy, Monitor, NavBar, DnsScanner, About, Cores, AetherSetup,
}

@Composable
fun SettingsScreen(
    settings: AppSettings,
    contentPadding: PaddingValues,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onLanguage: (AppLanguage) -> Unit,
    modifier: Modifier = Modifier,
    initialPage: SettingsPage = SettingsPage.Root,
    onInitialPageConsumed: () -> Unit = {},

    // Lets MainScaffold know which page is showing (the mandatory
    // DoH setup popup must not cover the setup page itself).
    onPageChanged: (SettingsPage) -> Unit = {},

    serverTargets: List<Pair<String, String>> = emptyList(),

    groupTargets: List<Pair<String, String>> = emptyList(),

    autoCountries: List<String> = emptyList(),

    // Selected profile, forwarded to RoutingScreen for its
    // "rules not applied to this profile" banner.
    activeProfile: dev.vexa.vpn.domain.config.VpnProfile? = null,

    dnsTunnelActive: Boolean = false,

    onDeepLinkBack: (() -> Unit)? = null,


    onReplaySetup: (() -> Unit)? = null,


    mtuHint: dev.vexa.vpn.data.net.MtuServerHint? = null,

    configRepository: dev.vexa.vpn.data.config.ConfigRepository? = null,
) {
    var page by rememberSaveable { mutableStateOf(SettingsPage.Root) }

    var deepLinked by rememberSaveable { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(initialPage) {
        if (initialPage != SettingsPage.Root) {
            page = initialPage
            deepLinked = true
            onInitialPageConsumed()
        }
    }

    androidx.compose.runtime.LaunchedEffect(page) { onPageChanged(page) }

    val goUp: () -> Unit = {
        when {
            deepLinked && onDeepLinkBack != null -> {
                deepLinked = false

                page = SettingsPage.Root
                onDeepLinkBack()
            }
            page == SettingsPage.TorBridges -> page = SettingsPage.Tor
            page == SettingsPage.NavBar -> page = SettingsPage.Ui
            else -> {
                deepLinked = false
                page = SettingsPage.Root
            }
        }
    }

    BackHandler(enabled = page != SettingsPage.Root) { goUp() }

    val stateHolder = rememberSaveableStateHolder()

    val goBack: (() -> Unit)? = if (page == SettingsPage.Root) null else goUp
    dev.vexa.vpn.ui.components.ProvidePageBack(goBack) {
    val sign = dev.vexa.vpn.ui.motion.layoutSign()
    val scrim = androidx.compose.ui.graphics.Color.Transparent
    val statusBar = contentPadding.calculateTopPadding()
    androidx.compose.animation.SharedTransitionLayout(Modifier.statusBarScrim(scrim, statusBar)) {
    val sharedScope = this
    androidx.compose.animation.AnimatedContent(
        targetState = page,
        transitionSpec = {
            dev.vexa.vpn.ui.motion.screenTransition(
                style = settings.screenTransition,
                forward = pageDepth(targetState) >= pageDepth(initialState),
                direction = sign,
                reduceMotion = settings.reduceMotion,
            ).using(androidx.compose.animation.SizeTransform(clip = false))
        },
        label = "settings-page",
    ) { shown ->
    val visibilityScope = this
    val decoration = transitionDecoration(
        style = settings.screenTransition,
        forward = pageDepth(shown) >= pageDepth(page),
        direction = sign,
        reduceMotion = settings.reduceMotion,
    )
    androidx.compose.foundation.layout.Box(decoration) {
    val artTransition = remember(sharedScope, visibilityScope) { ArtTransition(sharedScope, visibilityScope) }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalArtTransition provides artTransition.takeUnless { settings.reduceMotion },
        LocalBackupRepository provides configRepository,
    ) {
    stateHolder.SaveableStateProvider(shown) {
        when (shown) {
            SettingsPage.Root -> GlassRoot(
                settings = settings,
                contentPadding = contentPadding,
                modifier = modifier,
                onOpen = { page = it },
                onAbout = { page = SettingsPage.About },
                onReplaySetup = onReplaySetup,
            )
            SettingsPage.Ui -> UiPage(settings, contentPadding, modifier, onUpdate, onLanguage) { page = it }
            SettingsPage.NavBar -> NavBarSettingsPage(settings, contentPadding, modifier, onUpdate)
            SettingsPage.Vpn -> VpnPage(settings, contentPadding, modifier, onUpdate, mtuHint)
            SettingsPage.Core -> CorePage(settings, contentPadding, modifier, onUpdate)
            SettingsPage.Mux -> MuxPage(settings, contentPadding, modifier, onUpdate)
            SettingsPage.SingBox -> SingBoxPage(settings, contentPadding, modifier, onUpdate)
            SettingsPage.Fragment -> FragmentPage(settings, contentPadding, modifier, onUpdate)
            SettingsPage.Observatory -> ObservatoryPage(settings, contentPadding, modifier, onUpdate, autoCountries)
            SettingsPage.Advanced -> AdvancedPage(settings, contentPadding, modifier, onUpdate)
            SettingsPage.Mode -> ModePage(settings, contentPadding, modifier, onUpdate)
            SettingsPage.Routing -> RoutingScreen(
                settings, contentPadding, onUpdate, modifier, serverTargets, groupTargets,
                activeProfile = activeProfile,
            )
            SettingsPage.PerApp -> PerAppProxyScreen(settings, contentPadding, onUpdate, modifier)
            SettingsPage.Assets -> AssetsScreen(settings, contentPadding, modifier, onUpdate)
            SettingsPage.Cores -> CoresScreen(
                contentPadding, modifier,
                settings = settings, onUpdate = onUpdate,
            )
            SettingsPage.AetherSetup -> AetherSetupScreen(
                settings, contentPadding, modifier, onUpdate,
                repository = configRepository,
                onOpenCores = { page = SettingsPage.Cores },
            )
            SettingsPage.DnsProtocols -> DnsProtocolsPage(settings, contentPadding, modifier, onUpdate) { page = SettingsPage.DnsScanner }
            SettingsPage.About -> AboutPage(contentPadding, modifier)
            SettingsPage.DnsScanner -> DnsScannerPage(
                contentPadding,
                modifier,
                configRepository,
            )
            SettingsPage.Tor -> TorPage(settings, contentPadding, modifier, onUpdate) { page = it }
            SettingsPage.TorBridges -> TorBridgesScreen(settings, contentPadding, modifier, onUpdate)
            SettingsPage.Ssh -> SshPage(settings, contentPadding, modifier, onUpdate)
            SettingsPage.Support -> SupportPage(contentPadding, modifier)
            SettingsPage.Privacy -> PrivacyPage(settings, onUpdate, contentPadding, modifier)
            SettingsPage.Monitor -> LiveMonitorPage(contentPadding, modifier)
            SettingsPage.SpeedTest ->
                dev.vexa.vpn.ui.speedtest.SpeedTestScreen(contentPadding, modifier, dnsTunnelActive)
            SettingsPage.Map -> dev.vexa.vpn.ui.map.MapScreen(
                contentPadding = contentPadding,
                modifier = modifier,
                reduceMotion = settings.reduceMotion,
                ipApiUrl = settings.ipApiUrl,
                personalization = settings.toPersonalization(),
                savedOriginCode = if (settings.autoGeolocation) settings.verifiedOriginCode else "",
                savedOriginLabel = if (settings.autoGeolocation) settings.verifiedOriginLabel else "",
                autoGeolocation = settings.autoGeolocation,
            )
        }
    }
    }
    }
    }
    }
    }
}

private val ScrimFade = 14.dp

private fun Modifier.statusBarScrim(color: androidx.compose.ui.graphics.Color, height: androidx.compose.ui.unit.Dp): Modifier =
    if (height <= 0.dp) {
        this
    } else {
        drawWithContent {
            drawContent()
            val band = height.toPx()
            val fade = ScrimFade.toPx()
            drawRect(color, size = androidx.compose.ui.geometry.Size(size.width, band))
            drawRect(
                androidx.compose.ui.graphics.Brush.verticalGradient(listOf(color, color.copy(alpha = 0f)), startY = band, endY = band + fade),
                topLeft = androidx.compose.ui.geometry.Offset(0f, band),
                size = androidx.compose.ui.geometry.Size(size.width, fade),
            )
        }
    }

private fun pageDepth(page: SettingsPage): Int = when (page) {
    SettingsPage.Root -> 0
    SettingsPage.TorBridges, SettingsPage.NavBar -> 2
    else -> 1
}

private class GlassEntry(
    val title: String,
    val value: String?,
    val art: SettingsArt,
    val words: List<String>,
    val busy: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
private fun GlassRoot(
    settings: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onOpen: (SettingsPage) -> Unit,
    onAbout: () -> Unit,
    onReplaySetup: (() -> Unit)?,
) {
    val query = dev.vexa.vpn.ui.glass.LocalGlassSearch.current?.query?.trim().orEmpty()
    val modeName = stringResource(
        when (settings.runMode) {
            dev.vexa.vpn.domain.model.RunMode.Vpn -> Res.string.glass_live_mode_vpn
            dev.vexa.vpn.domain.model.RunMode.ProxyOnly -> Res.string.glass_live_mode_proxy
            dev.vexa.vpn.domain.model.RunMode.SystemProxy -> Res.string.glass_live_mode_system
        },
    )
    val perAppValue = if (settings.perAppProxyEnabled) {
        stringResource(Res.string.per_app_selected, settings.perAppPackages.size)
    } else {
        stringResource(Res.string.per_app_mode_off)
    }
    val groups = listOf(
        listOf(
            GlassEntry(
                stringResource(Res.string.aethersetup_title),
                null,
                SettingsArts.Dns,
                listOf(
                    stringResource(Res.string.aethersetup_subtitle),
                    "Aether", "over aether",
                ),
            ) { onOpen(SettingsPage.AetherSetup) },
            GlassEntry(stringResource(Res.string.cores_title), null, SettingsArts.Core, listOf(stringResource(Res.string.cores_subtitle), "core", "download")) { onOpen(SettingsPage.Cores) },
            GlassEntry(stringResource(Res.string.privacy_title), null, SettingsArts.Privacy, listOf(stringResource(Res.string.screenshot_block_title))) { onOpen(SettingsPage.Privacy) },
        ),
        listOf(
            GlassEntry(stringResource(Res.string.title_mode_settings), modeName, SettingsArts.Mode, listOf(stringResource(Res.string.summary_mode_settings))) { onOpen(SettingsPage.Mode) },
            GlassEntry(stringResource(Res.string.title_vpn_settings), null, SettingsArts.Vpn, listOf(stringResource(Res.string.summary_vpn_settings), "MTU", "IPv6", "TUN")) { onOpen(SettingsPage.Vpn) },
            GlassEntry(stringResource(Res.string.title_core_settings), null, SettingsArts.Core, listOf(stringResource(Res.string.summary_core_settings))) { onOpen(SettingsPage.Core) },
            GlassEntry(stringResource(Res.string.routing_title), null, SettingsArts.Routing, listOf(stringResource(Res.string.routing_subtitle))) { onOpen(SettingsPage.Routing) },
            GlassEntry(stringResource(Res.string.title_dns_protocols), null, SettingsArts.Dns, listOf(stringResource(Res.string.summary_dns_protocols), "DNS")) { onOpen(SettingsPage.DnsProtocols) },
            GlassEntry(stringResource(Res.string.per_app_title), perAppValue, SettingsArts.PerApp, emptyList()) { onOpen(SettingsPage.PerApp) },
            GlassEntry(stringResource(Res.string.assets_title), null, SettingsArts.Assets, listOf(stringResource(Res.string.assets_subtitle))) { onOpen(SettingsPage.Assets) },
        ),
        listOf(
            GlassEntry(stringResource(Res.string.title_mux_settings), null, SettingsArts.Mux, listOf(stringResource(Res.string.summary_mux_settings))) { onOpen(SettingsPage.Mux) },
            GlassEntry(stringResource(Res.string.title_fragment_settings), null, SettingsArts.Fragment, listOf(stringResource(Res.string.summary_fragment_settings))) { onOpen(SettingsPage.Fragment) },
            GlassEntry(stringResource(Res.string.title_singbox_settings), null, SettingsArts.SingBox, listOf(stringResource(Res.string.summary_singbox_settings))) { onOpen(SettingsPage.SingBox) },
            GlassEntry(stringResource(Res.string.title_observatory_settings), null, SettingsArts.Observatory, listOf(stringResource(Res.string.summary_observatory_settings))) { onOpen(SettingsPage.Observatory) },
            GlassEntry(stringResource(Res.string.title_tor_settings), null, SettingsArts.Tor, listOf(stringResource(Res.string.summary_tor_settings))) { onOpen(SettingsPage.Tor) },
            GlassEntry(stringResource(Res.string.title_ssh_settings), null, SettingsArts.Ssh, listOf(stringResource(Res.string.summary_ssh_settings))) { onOpen(SettingsPage.Ssh) },
            GlassEntry(stringResource(Res.string.title_advanced), null, SettingsArts.Advanced, listOf(stringResource(Res.string.summary_advanced))) { onOpen(SettingsPage.Advanced) },
        ),
        buildList {
            add(GlassEntry(stringResource(Res.string.title_ui_settings), stringResource(Res.string.glass_design_name), SettingsArts.Appearance, listOf(stringResource(Res.string.summary_ui_settings), stringResource(Res.string.home_design_title))) { onOpen(SettingsPage.Ui) })
            add(GlassEntry(stringResource(Res.string.nav_style_title), null, SettingsArts.Mode, listOf(navTabsSummary(settings))) { onOpen(SettingsPage.NavBar) })
            add(GlassEntry(stringResource(Res.string.monitor_title), null, SettingsArts.Monitor, listOf(stringResource(Res.string.monitor_subtitle))) { onOpen(SettingsPage.Monitor) })
        },
        buildList {
            add(GlassEntry(stringResource(Res.string.title_speedtest), null, SettingsArts.SpeedTest, listOf(stringResource(Res.string.summary_speedtest))) { onOpen(SettingsPage.SpeedTest) })
            add(GlassEntry(stringResource(Res.string.map_title), null, SettingsArts.Map, listOf(stringResource(Res.string.map_settings_sub))) { onOpen(SettingsPage.Map) })
            add(GlassEntry(stringResource(Res.string.dnsscan_title), null, SettingsArts.Scanner, listOf(stringResource(Res.string.dnsscan_subtitle), "DNS", "resolver")) { onOpen(SettingsPage.DnsScanner) })
        },
    )
    androidx.compose.foundation.layout.Column(
        modifier
            .fillMaxWidth()
            .appVerticalScroll(rememberScrollState(), contentPadding)
            .padding(contentPadding),
    ) {
        Spacer(Modifier.height(8.dp))
        dev.vexa.vpn.ui.glass.GlassLargeTitle(stringResource(Res.string.settings_title), Modifier.padding(top = 6.dp))
        if (query.isEmpty()) {
            Spacer(Modifier.height(16.dp))
            dev.vexa.vpn.ui.glass.GlassGroup {
                GlassAppCard(onAbout)
            }
            groups.filter { it.isNotEmpty() }.forEach { group ->
                Spacer(Modifier.height(28.dp))
                dev.vexa.vpn.ui.glass.GlassGroup(inset = 58.dp) {
                    group.forEach { GlassEntryRow(it) }
                }
            }
        } else {
            val matches = groups.flatten().filter { entry ->
                entry.title.contains(query, ignoreCase = true) || entry.words.any { it.contains(query, ignoreCase = true) }
            }
            Spacer(Modifier.height(16.dp))
            if (matches.isEmpty()) {
                dev.vexa.vpn.ui.glass.GlassFooter(stringResource(Res.string.glass_no_results))
            } else {
                dev.vexa.vpn.ui.glass.GlassGroup(inset = 58.dp) {
                    matches.forEach { GlassEntryRow(it) }
                }
            }
        }
        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun GlassEntryRow(entry: GlassEntry) {
    dev.vexa.vpn.ui.glass.GlassRow(
        title = entry.title,
        value = entry.value,
        leading = { dev.vexa.vpn.ui.glass.GlassArtBadge(entry.art) },
        trailing = if (entry.busy) ({ dev.vexa.vpn.ui.glass.GlassBusy() }) else null,
        chevron = !entry.busy,
        onClick = entry.onClick,
    )
}

@Composable
private fun GlassAppCard(onClick: () -> Unit) {
    val c = dev.vexa.vpn.ui.glass.Glass.colors
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
    androidx.compose.foundation.layout.Row(
        Modifier
            .fillMaxWidth()
            .clickable(androidx.compose.runtime.remember { MutableInteractionSource() }, dev.vexa.vpn.ui.glass.glassRowIndication(), onClick = onClick)
            .heightIn(min = 76.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        androidx.compose.foundation.layout.Box(
            Modifier
                .size(56.dp)
                .clip(shape)
                .background(c.fill2),
            contentAlignment = Alignment.Center,
        ) {
            dev.vexa.vpn.ui.glass.GlassVMark(Modifier.size(34.dp))
        }
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            androidx.compose.material3.Text(
                stringResource(Res.string.app_name),
                style = dev.vexa.vpn.ui.glass.GlassType.title2().copy(fontSize = 20.sp, lineHeight = 25.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                color = c.label,
            )
            androidx.compose.material3.Text(
                stringResource(Res.string.glass_app_sub, AppInfo.versionName),
                style = dev.vexa.vpn.ui.glass.GlassType.footnote(),
                color = c.label2,
            )
        }
        androidx.compose.material3.Icon(
            dev.vexa.vpn.ui.glass.GlassIcons.ChevronRight,
            contentDescription = null,
            tint = c.label3,
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
private fun DnsProtocolsPage(
    s: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onOpenScanner: () -> Unit,
) {
    SettingsPageScaffold(
        title = stringResource(Res.string.title_dns_protocols),
        art = SettingsArts.Dns,
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        SettingsGroup {
            SettingsMenuRow(
                stringResource(Res.string.dnsscan_title),
                stringResource(Res.string.dnsscan_subtitle),
                art = SettingsArts.Scanner,
            ) { onOpenScanner() }
        }
        SettingsGroup(stringResource(Res.string.dns_remote_group)) {
            SettingsListRow(
                title = stringResource(Res.string.dns_remote_server),
                options = listOf(
                    "default" to stringResource(Res.string.dns_remote_default),
                    "custom" to stringResource(Res.string.dns_remote_custom),
                ),
                selected = s.remoteDnsMode,
                onSelected = { v -> onUpdate { it.copy(remoteDnsMode = v) } },
            )
            if (s.remoteDnsMode == "custom") {
                SettingsEditRow(
                    title = stringResource(Res.string.dns_remote_primary), value = s.remoteDnsPrimary, placeholder = "9.9.9.9",
                    onValueChanged = { v -> onUpdate { it.copy(remoteDnsPrimary = v) } },
                )
                SettingsEditRow(
                    title = stringResource(Res.string.dns_remote_fallback), value = s.remoteDnsFallback, placeholder = "8.8.8.8",
                    onValueChanged = { v -> onUpdate { it.copy(remoteDnsFallback = v) } },
                )
                if (!dev.vexa.vpn.domain.config.DnsMtuValidation
                        .isValidDnsEntry(s.remoteDnsPrimary, s.enableIpv6) ||
                    !dev.vexa.vpn.domain.config.DnsMtuValidation
                        .isValidDnsEntry(s.remoteDnsFallback, s.enableIpv6)
                ) {
                    SettingsInfoRow(
                        title = stringResource(Res.string.chain_dns_invalid_title),
                        body = stringResource(Res.string.chain_dns_invalid_body),
                    )
                }
            }
        }

        SettingsGroup(stringResource(Res.string.dns_behaviour_group)) {
            SettingsListRow(
                title = stringResource(Res.string.dns_workers),
                options = listOf(
                    "per_query" to stringResource(Res.string.dns_workers_per_query),
                    "two" to stringResource(Res.string.dns_workers_2),
                    "three" to stringResource(Res.string.dns_workers_3),
                    "five" to stringResource(Res.string.dns_workers_5),
                ),
                selected = s.dnsWorkerMode,
                onSelected = { v -> onUpdate { it.copy(dnsWorkerMode = v) } },
            )

            SettingsInfoRow(
                title = stringResource(Res.string.dns_prevent_fallback),
                body = stringResource(Res.string.dns_prevent_fallback_always),
            )
        }

        SettingsGroup {
            SettingsInfoRow(
                stringResource(Res.string.dns_protocols_about_title),
                stringResource(Res.string.dns_protocols_about_body),
            )
        }
    }
}

@Composable
private fun TorPage(
    s: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onOpen: (SettingsPage) -> Unit,
) {
    SettingsPageScaffold(
        title = stringResource(Res.string.title_tor_settings),
        art = SettingsArts.Tor,
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        SettingsGroup(stringResource(Res.string.tor_bridges_group)) {
            SettingsListRow(
                title = stringResource(Res.string.tor_bridges_mode),
                options = listOf(
                    "none" to stringResource(Res.string.tor_bridges_none),
                    "default" to stringResource(Res.string.tor_bridges_default),
                    "own" to stringResource(Res.string.tor_bridges_own),
                ),
                selected = s.torBridgesMode,
                onSelected = { v -> onUpdate { it.copy(torBridgesMode = v) } },
            )
            if (s.torBridgesMode != "none") {
                val transports = if (s.torBridgesMode == "own") {
                    listOf("obfs4", "obfs3", "scramblesuit", "meek_lite", "snowflake", "conjure", "webtunnel", "vanilla")
                } else {
                    listOf("obfs4", "obfs3", "meek_lite", "snowflake", "conjure", "webtunnel", "vanilla")
                }
                SettingsListRow(
                    title = stringResource(Res.string.tor_bridge_transport),
                    options = transports.map { it to it },
                    selected = s.torBridgeTransport,
                    onSelected = { v -> onUpdate { it.copy(torBridgeTransport = v) } },
                )
                if (s.torBridgeTransport == "snowflake") {
                    SettingsListRow(
                        title = stringResource(Res.string.tor_rendezvous),
                        options = listOf("amp" to "AMP", "cdn77" to "CDN77", "amazon" to "AMAZON"),
                        selected = s.torSnowflakeRendezvous,
                        onSelected = { v -> onUpdate { it.copy(torSnowflakeRendezvous = v) } },
                    )
                    SettingsEditRow(
                        title = stringResource(Res.string.tor_snowflake_stun_hint),
                        value = s.torSnowflakeStun,
                        onValueChanged = { v -> onUpdate { it.copy(torSnowflakeStun = v) } },
                    )
                }
                if (s.torBridgesMode == "own") {
                    SettingsEditRow(
                        title = stringResource(Res.string.tor_own_bridges),
                        value = s.torOwnBridges,
                        placeholder = "obfs4 1.2.3.4:443 CERT… iat-mode=0",
                        onValueChanged = { v -> onUpdate { it.copy(torOwnBridges = v) } },
                    )
                } else {
                    SettingsMenuRow(
                        stringResource(Res.string.tor_bridges_title),
                        stringResource(Res.string.tor_bridges_browse_sum),
                    ) { onOpen(SettingsPage.TorBridges) }
                }
            }
        }

        SettingsGroup(stringResource(Res.string.tor_nodes_group)) {
            SettingsEditRow(
                title = stringResource(Res.string.tor_entry_nodes_t),
                value = s.torEntryNodes, placeholder = "{de},{nl}",
                onValueChanged = { v -> onUpdate { it.copy(torEntryNodes = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.tor_exit_nodes_t),
                value = s.torExitNodes, placeholder = "{us},{gb}",
                onValueChanged = { v -> onUpdate { it.copy(torExitNodes = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.tor_exclude_nodes_t),
                value = s.torExcludeNodes, placeholder = "{ru},{cn}",
                onValueChanged = { v -> onUpdate { it.copy(torExcludeNodes = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.tor_exclude_exit_nodes_t),
                value = s.torExcludeExitNodes, placeholder = "{ru},{cn}",
                onValueChanged = { v -> onUpdate { it.copy(torExcludeExitNodes = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.tor_strict_nodes_t),
                summary = stringResource(Res.string.tor_strict_nodes_t_sum),
                checked = s.torStrictNodes,
                onCheckedChange = { v -> onUpdate { it.copy(torStrictNodes = v) } },
            )
        }

        SettingsGroup(stringResource(Res.string.tor_common_group)) {
            SettingsEditRow(
                title = stringResource(Res.string.tor_virtual_addr), value = s.torVirtualAddrNetwork,
                onValueChanged = { v -> onUpdate { it.copy(torVirtualAddrNetwork = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.tor_hardware_accel),
                summary = stringResource(Res.string.tor_hardware_accel_sum),
                checked = s.torHardwareAccel,
                onCheckedChange = { v -> onUpdate { it.copy(torHardwareAccel = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.tor_avoid_disk),
                summary = stringResource(Res.string.tor_avoid_disk_sum),
                checked = s.torAvoidDiskWrites,
                onCheckedChange = { v -> onUpdate { it.copy(torAvoidDiskWrites = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.tor_conn_padding),
                summary = stringResource(Res.string.tor_conn_padding_sum),
                checked = s.torConnectionPadding,
                onCheckedChange = { v -> onUpdate { it.copy(torConnectionPadding = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.tor_reduced_padding),
                summary = stringResource(Res.string.tor_reduced_padding_sum),
                checked = s.torReducedConnectionPadding,
                onCheckedChange = { v -> onUpdate { it.copy(torReducedConnectionPadding = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.tor_fascist),
                summary = stringResource(Res.string.tor_fascist_sum),
                checked = s.torFascistFirewall,
                onCheckedChange = { v -> onUpdate { it.copy(torFascistFirewall = v) } },
            )
            IntEditRow(stringResource(Res.string.tor_new_circuit), s.torNewCircuitPeriod) { v -> onUpdate { it.copy(torNewCircuitPeriod = v) } }
            IntEditRow(stringResource(Res.string.tor_max_dirtiness), s.torMaxCircuitDirtiness) { v -> onUpdate { it.copy(torMaxCircuitDirtiness = v) } }
            IntEditRow(stringResource(Res.string.tor_dormant_timeout), s.torDormantClientTimeout) { v -> onUpdate { it.copy(torDormantClientTimeout = v) } }
            SettingsSwitchRow(
                title = stringResource(Res.string.tor_distinct_subnets),
                summary = stringResource(Res.string.tor_distinct_subnets_sum),
                checked = s.torEnforceDistinctSubnets,
                onCheckedChange = { v -> onUpdate { it.copy(torEnforceDistinctSubnets = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.tor_track_host),
                summary = stringResource(Res.string.tor_track_host_sum),
                checked = s.torTrackHostExits,
                onCheckedChange = { v -> onUpdate { it.copy(torTrackHostExits = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.tor_client_ipv4), checked = s.torClientUseIPv4,
                onCheckedChange = { v -> onUpdate { it.copy(torClientUseIPv4 = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.tor_client_ipv6), checked = s.torClientUseIPv6,
                onCheckedChange = { v -> onUpdate { it.copy(torClientUseIPv6 = v) } },
            )
        }

        SettingsGroup(stringResource(Res.string.tor_isolation_group)) {
            SettingsSwitchRow(
                title = stringResource(Res.string.tor_isolate_addr_t),
                summary = stringResource(Res.string.tor_isolate_addr_t_sum),
                checked = s.torIsolateDestAddr,
                onCheckedChange = { v -> onUpdate { it.copy(torIsolateDestAddr = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.tor_isolate_port_t),
                summary = stringResource(Res.string.tor_isolate_port_t_sum),
                checked = s.torIsolateDestPort,
                onCheckedChange = { v -> onUpdate { it.copy(torIsolateDestPort = v) } },
            )
        }

    }
}

@Composable
private fun IntEditRow(title: String, value: Int, onChange: (Int) -> Unit) {
    SettingsEditRow(
        title = title,
        value = value.toString(),
        numeric = true,
        onValueChanged = { it.toIntOrNull()?.let(onChange) },
    )
}

@Composable
private fun SshPage(
    s: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    SettingsPageScaffold(
        title = stringResource(Res.string.title_ssh_settings),
        art = SettingsArts.Ssh,
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        SettingsGroup {
            SettingsListRow(
                title = stringResource(Res.string.ssh_cipher),
                options = listOf(
                    "auto" to stringResource(Res.string.ssh_cipher_auto),
                    "aes128-gcm@openssh.com" to "AES-128-GCM",
                    "chacha20-poly1305@openssh.com" to "ChaCha20-Poly1305",
                    "aes256-gcm@openssh.com" to "AES-256-GCM",
                    "aes128-ctr" to stringResource(Res.string.ssh_cipher_legacy),
                ),
                selected = s.sshCipher,
                onSelected = { v -> onUpdate { it.copy(sshCipher = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.ssh_compression),
                summary = stringResource(Res.string.ssh_compression_sum),
                checked = s.sshCompression,
                onCheckedChange = { v -> onUpdate { it.copy(sshCompression = v) } },
            )
            IntEditRow(stringResource(Res.string.ssh_max_channels), s.sshMaxChannels) { v ->
                onUpdate { it.copy(sshMaxChannels = v.coerceIn(1, 64)) }
            }
        }
        SshSavedKeys()
    }
}

@Composable
private fun UiPage(
    s: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onLanguage: (AppLanguage) -> Unit,
    onOpen: (SettingsPage) -> Unit,
) {
    SettingsPageScaffold(
        title = stringResource(Res.string.title_ui_settings),
        art = SettingsArts.Appearance,
        subtitle = stringResource(Res.string.summary_ui_settings),
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        dev.vexa.vpn.ui.glass.GlassAppearanceSection(s, onUpdate)
        dev.vexa.vpn.ui.glass.GlassLookSection(s, onUpdate)

        if (LocalPlatform.current.hasStatusNotification) {
            SettingsGroup(title = stringResource(Res.string.settings_group_notification)) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.title_pref_live_notif),
                    summary = stringResource(Res.string.summary_pref_live_notif),
                    checked = s.liveNotification,
                    onCheckedChange = { v -> onUpdate { it.copy(liveNotification = v) } },
                )
                SettingsListRow(
                    title = stringResource(Res.string.title_pref_notif_chip),
                    options = listOf(
                        NotifChip.Speed to stringResource(Res.string.notif_chip_opt_speed),
                        NotifChip.ConfigName to stringResource(Res.string.notif_chip_opt_name),
                        NotifChip.Duration to stringResource(Res.string.notif_chip_opt_duration),
                        NotifChip.Total to stringResource(Res.string.notif_chip_opt_total),
                        NotifChip.None to stringResource(Res.string.notif_chip_opt_none),
                    ),
                    selected = s.notifChip,
                    enabled = s.liveNotification,
                    onSelected = { v -> onUpdate { it.copy(notifChip = v) } },
                )
                SettingsListRow(
                    title = stringResource(Res.string.notif_style_title),
                    options = listOf(
                        dev.vexa.vpn.domain.model.NotifStyle.Bento to stringResource(Res.string.notif_style_bento),
                        dev.vexa.vpn.domain.model.NotifStyle.System to stringResource(Res.string.notif_style_system),
                    ),
                    selected = s.notifStyle,
                    enabled = !s.liveNotification,
                    onSelected = { v -> onUpdate { it.copy(notifStyle = v) } },
                )
                if (s.liveNotification) {
                    SettingsInfoRow(
                        title = stringResource(Res.string.notif_style_title),
                        body = stringResource(Res.string.notif_style_note),
                    )
                }
                SettingsSwitchRow(
                    title = stringResource(Res.string.title_pref_speed_enabled),
                    summary = stringResource(Res.string.summary_pref_speed_enabled),
                    checked = s.speedInNotification,
                    onCheckedChange = { v -> onUpdate { it.copy(speedInNotification = v) } },
                )
            }
        }

        SettingsGroup(title = stringResource(Res.string.settings_group_display)) {
            SettingsListRow(
                title = stringResource(Res.string.settings_language),
                options = listOf(
                    AppLanguage.System to stringResource(Res.string.settings_language_system),
                    AppLanguage.English to "English",
                    AppLanguage.Persian to "فارسی",
                    AppLanguage.Chinese to "中文",
                    AppLanguage.Russian to "Русский",
                    AppLanguage.Spanish to "Español",
                ),
                selected = s.language,
                onSelected = onLanguage,
            )
            SettingsListRow(
                title = stringResource(Res.string.personalize_font_size),
                options = listOf(
                    UiFontScale.Smallest to stringResource(Res.string.personalize_font_smallest),
                    UiFontScale.Smaller to stringResource(Res.string.personalize_font_smaller),
                    UiFontScale.Normal to stringResource(Res.string.personalize_font_normal),
                    UiFontScale.Larger to stringResource(Res.string.personalize_font_larger),
                    UiFontScale.Largest to stringResource(Res.string.personalize_font_largest),
                ),
                selected = s.uiFontScale,
                onSelected = { v -> onUpdate { it.copy(uiFontScale = v) } },
            )
            FontPicker(s.uiFont) { font -> onUpdate { it.copy(uiFont = font) } }
            ScaleRow(s.uiScale) { scale -> onUpdate { it.copy(uiScale = scale) } }
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_reduce_motion),
                summary = stringResource(Res.string.summary_pref_reduce_motion),
                checked = s.reduceMotion,
                onCheckedChange = { v -> onUpdate { it.copy(reduceMotion = v) } },
            )
            LocalPlatform.current.automaticRendering?.let { automatic ->
                SettingsListRow(
                    title = stringResource(Res.string.title_pref_rendering),
                    options = listOf(
                        RenderingMode.Auto to stringResource(Res.string.rendering_auto),
                        RenderingMode.Gpu to stringResource(Res.string.rendering_gpu),
                        RenderingMode.Software to stringResource(Res.string.rendering_software),
                    ),
                    selected = s.renderingMode,
                    onSelected = { v -> onUpdate { it.copy(renderingMode = v) } },
                )
                SettingsInfoRow(
                    stringResource(Res.string.title_pref_rendering),
                    stringResource(
                        when {
                            s.renderingMode != RenderingMode.Auto -> Res.string.rendering_sub_manual
                            automatic == AutomaticRendering.SoftwareWindows -> Res.string.rendering_sub_auto_windows
                            automatic == AutomaticRendering.SoftwareNvidiaWayland -> Res.string.rendering_sub_auto_nvidia
                            else -> Res.string.rendering_sub_auto_gpu
                        },
                    ),
                )
            }
        }

        SettingsGroup {
            SettingsSegment {
                TransitionPicker(
                    selected = s.screenTransition,
                    reduceMotion = s.reduceMotion,
                    onSelect = { style -> onUpdate { it.copy(screenTransition = style) } },
                )
            }
        }

        SettingsGroup {
            SettingsActionRow(
                title = stringResource(Res.string.nav_style_title),
                summary = navTabsSummary(s),
                art = SettingsArts.Mode,
                onClick = { onOpen(SettingsPage.NavBar) },
            )
        }

        SettingsGroup(title = stringResource(Res.string.settings_group_behaviour)) {
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_confirm_remove),
                summary = stringResource(Res.string.summary_pref_confirm_remove),
                checked = s.confirmRemove,
                onCheckedChange = { v -> onUpdate { it.copy(confirmRemove = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_group_all_display),
                summary = stringResource(Res.string.summary_pref_group_all_display),
                checked = s.groupAllDisplay,
                onCheckedChange = { v -> onUpdate { it.copy(groupAllDisplay = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_double_column_display),
                summary = stringResource(Res.string.summary_pref_double_column_display),
                checked = s.doubleColumnDisplay,
                onCheckedChange = { v -> onUpdate { it.copy(doubleColumnDisplay = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_home_after_select),
                summary = stringResource(Res.string.summary_pref_home_after_select),
                checked = s.homeAfterSelect,
                onCheckedChange = { v -> onUpdate { it.copy(homeAfterSelect = v) } },
            )
        }
    }
}

@Composable
private fun AdminAccessRow(access: dev.vexa.vpn.ui.platform.AdminAccess) {
    val platform = LocalPlatform.current
    val scope = rememberCoroutineScope()
    var remembered by remember { mutableStateOf(access.remembered) }
    var busy by remember { mutableStateOf(false) }
    val failed = stringResource(Res.string.settings_admin_remember_failed)
    SettingsSwitchRow(
        title = stringResource(Res.string.settings_admin_remember_title),
        summary = stringResource(Res.string.settings_admin_remember_body),
        checked = remembered,
        enabled = !busy,
        onCheckedChange = { on ->
            busy = true
            scope.launch {
                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { access.setRemembered(on) }
                remembered = access.remembered
                busy = false
                result.exceptionOrNull()?.let { platform.toast(failed + (it.message?.let { m -> ": $m" } ?: "")) }
            }
        },
    )
}

@Composable
private fun VpnPage(
    s: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,

    mtuHint: dev.vexa.vpn.data.net.MtuServerHint?,
) {
    val isVpn = s.isVpnMode
    val hevOn = isVpn
    SettingsPageScaffold(
        title = stringResource(Res.string.title_vpn_settings),
        art = SettingsArts.Vpn,
        subtitle = stringResource(Res.string.summary_vpn_settings),
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        SettingsGroup {
            val batteryPlatform = LocalPlatform.current
            batteryPlatform.adminAccess?.let { access -> AdminAccessRow(access) }
            if (batteryPlatform.supportsBatteryOptimization) {
                var exempt by remember { mutableStateOf(batteryPlatform.isIgnoringBatteryOptimizations) }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                    exempt = batteryPlatform.isIgnoringBatteryOptimizations
                }
                SettingsActionRow(
                    title = stringResource(Res.string.battery_opt_title),
                    summary = stringResource(
                        if (exempt) Res.string.battery_opt_off else Res.string.battery_opt_on,
                    ),
                    onClick = { batteryPlatform.openBatteryOptimizationSettings() },
                )
            }
            SettingsSwitchRow(
                title = stringResource(Res.string.kill_switch),
                summary = stringResource(Res.string.kill_switch_sum),
                checked = s.killSwitch,
                onCheckedChange = { v -> onUpdate { it.copy(killSwitch = v) } },
            )
            if (batteryPlatform.supportsVpnLockdownGuidance) {
                SettingsActionRow(
                    title = stringResource(Res.string.vpn_lockdown_title),
                    summary = stringResource(Res.string.vpn_lockdown_sum),
                    onClick = { batteryPlatform.openVpnSettings() },
                )
            }
            if (!batteryPlatform.isComputer) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.glass_net_change_title),
                    summary = stringResource(Res.string.glass_net_change_sum),
                    checked = s.reconnectOnNetworkChange,
                    onCheckedChange = { v -> onUpdate { it.copy(reconnectOnNetworkChange = v) } },
                )
                LocalProxyAuthRows(s, onUpdate)
            }
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_ipv6_enabled),
                summary = stringResource(Res.string.summary_pref_ipv6_enabled),
                checked = s.enableIpv6,
                onCheckedChange = { v -> onUpdate { it.copy(enableIpv6 = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_prefer_ipv6),
                summary = stringResource(Res.string.summary_pref_prefer_ipv6),
                checked = s.preferIpv6,
                onCheckedChange = { v -> onUpdate { it.copy(preferIpv6 = v) } },
            )
            SettingsListRow(
                title = stringResource(Res.string.title_pref_vpn_interface_address),
                options = VpnInterfaceAddress.entries.map { it to dev.vexa.vpn.ui.format.ltrIsolate(it.label) },
                selected = s.vpnInterfaceAddress,
                enabled = isVpn,
                onSelected = { v -> onUpdate { it.copy(vpnInterfaceAddress = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_vpn_mtu),
                value = s.vpnMtu.toString(),
                enabled = isVpn,
                numeric = true,
                onValueChanged = { v ->
                    v.toIntOrNull()?.let { mtu ->
                        onUpdate {
                            it.copy(
                                vpnMtu = dev.vexa.vpn.domain.config.DnsMtuValidation
                                    .clampTunMtu(mtu),
                            )
                        }
                    }
                },
            )

            SettingsSegment {
                MtuOptimizeRow(
                    enabled = isVpn,
                    serverHost = mtuHint?.host,
                    overhead = mtuHint?.overhead ?: dev.vexa.vpn.data.net.MtuOverheads.worstCase(),
                ) { mtu -> onUpdate { it.copy(vpnMtu = mtu) } }
            }
            SettingsListRow(
                title = stringResource(Res.string.title_pref_vpn_bypass_lan),
                options = listOf(
                    VpnBypassLan.FollowConfig to stringResource(Res.string.vpn_bypass_lan_follow_config),
                    VpnBypassLan.Bypass to stringResource(Res.string.vpn_bypass_lan_bypass),
                    VpnBypassLan.NotBypass to stringResource(Res.string.vpn_bypass_lan_not_bypass),
                ),
                selected = s.vpnBypassLan,
                enabled = isVpn,
                onSelected = { v -> onUpdate { it.copy(vpnBypassLan = v) } },
            )
        }

        SettingsGroup {
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_local_dns_enabled),
                summary = stringResource(Res.string.summary_pref_local_dns_enabled),
                checked = s.localDnsEnabled,
                enabled = isVpn,
                onCheckedChange = { v -> onUpdate { it.copy(localDnsEnabled = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_fake_dns_enabled),
                summary = stringResource(Res.string.summary_pref_fake_dns_enabled),
                checked = s.fakeDnsEnabled,
                enabled = isVpn && s.localDnsEnabled,
                onCheckedChange = { v -> onUpdate { it.copy(fakeDnsEnabled = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_vpn_dns),
                value = s.vpnDns,
                enabled = isVpn && !s.localDnsEnabled,
                onValueChanged = { v -> onUpdate { it.copy(vpnDns = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_append_http_proxy),
                summary = stringResource(Res.string.summary_pref_append_http_proxy),
                checked = s.appendHttpProxy,
                enabled = s.effectiveLocalProxy,
                onCheckedChange = { v -> onUpdate { it.copy(appendHttpProxy = v) } },
            )
        }

        if (LocalPlatform.current.choosesTunEngine && LocalPlatform.current.isComputer && LocalPlatform.current.isMac) {
            SettingsGroup {
                TunEngineRow(s, hevOn, onUpdate)
                SettingsInfoRow(
                    stringResource(Res.string.tun_engine_title),
                    stringResource(Res.string.tun_engine_sub_mac),
                )
            }
        } else if (LocalPlatform.current.choosesTunEngine && LocalPlatform.current.isComputer) {
            SettingsGroup {
                TunEngineRow(s, hevOn, onUpdate)
                SettingsInfoRow(
                    stringResource(Res.string.tun_engine_title),
                    stringResource(Res.string.tun_engine_sub_desktop),
                )
            }
        } else if (LocalPlatform.current.choosesTunEngine) {
            SettingsGroup {
                SettingsInfoRow(
                    stringResource(Res.string.title_pref_use_hev_tunnel),
                    stringResource(Res.string.summary_pref_hev_tunnel_always_on),
                )
                TunEngineRow(s, hevOn, onUpdate)
                SettingsInfoRow(
                    stringResource(Res.string.tun_engine_title),
                    stringResource(Res.string.tun_engine_sub),
                )
                SettingsListRow(
                    title = stringResource(Res.string.title_pref_hev_tunnel_loglevel),
                    options = HevLogLevel.entries.map { it to it.value },
                    selected = s.hevTunLogLevel,
                    enabled = hevOn,
                    onSelected = { v -> onUpdate { it.copy(hevTunLogLevel = v) } },
                )
                SettingsEditRow(
                    title = stringResource(Res.string.title_pref_hev_tunnel_rw_timeout),
                    value = s.hevTunRwTimeout,
                    enabled = hevOn,
                    placeholder = stringResource(Res.string.summary_pref_hev_tunnel_rw_timeout),
                    onValueChanged = { v -> onUpdate { it.copy(hevTunRwTimeout = v) } },
                )
            }
        }
    }
}

@Composable
private fun CorePage(
    s: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    val localProxy = s.effectiveLocalProxy
    SettingsPageScaffold(
        title = stringResource(Res.string.title_core_settings),
        art = SettingsArts.Core,
        subtitle = stringResource(Res.string.summary_core_settings),
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        SettingsGroup {
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_sniffing_enabled),
                summary = stringResource(Res.string.summary_pref_sniffing_enabled),
                checked = s.sniffingEnabled,
                onCheckedChange = { v -> onUpdate { it.copy(sniffingEnabled = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_route_only_enabled),
                summary = stringResource(Res.string.summary_pref_route_only_enabled),
                checked = s.routeOnly,
                onCheckedChange = { v -> onUpdate { it.copy(routeOnly = v) } },
            )
            SettingsListRow(
                title = stringResource(Res.string.title_core_loglevel),
                options = LogLevel.entries.map { it to it.value },
                selected = s.logLevel,
                onSelected = { v -> onUpdate { it.copy(logLevel = v) } },
            )
            SettingsListRow(
                title = stringResource(Res.string.title_outbound_domain_resolve_method),
                options = listOf(
                    OutboundDomainResolve.DoNotResolve to "Do not resolve",
                    OutboundDomainResolve.ResolveAndAddToHosts to "Resolve and add to DNS hosts",
                    OutboundDomainResolve.ResolveAndReplace to "Resolve and replace domain",
                ),
                selected = s.outboundDomainResolve,
                onSelected = { v -> onUpdate { it.copy(outboundDomainResolve = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_use_system_ca),
                summary = stringResource(Res.string.summary_pref_use_system_ca),
                checked = s.useSystemCa,
                onCheckedChange = { v -> onUpdate { it.copy(useSystemCa = v) } },
            )
        }

        SettingsGroup {
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_enable_local_proxy),
                summary = stringResource(Res.string.summary_pref_enable_local_proxy),
                checked = s.enableLocalProxy,

                enabled = !s.localProxyForced,
                onCheckedChange = { v ->
                    onUpdate {
                        it.copy(
                            enableLocalProxy = v,
                            appendHttpProxy = if (!v) false else it.appendHttpProxy,
                        )
                    }
                },
            )

            val portPlatform = LocalPlatform.current
            val badProxyPort = stringResource(Res.string.toast_local_proxy_port_invalid)
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_local_proxy_port),
                value = s.effectiveLocalProxyPort.toString(),
                enabled = localProxy,
                numeric = true,
                onValueChanged = { v ->
                    val port = v.trim().toIntOrNull()
                    val lan = s.effectiveLanSocksPort
                    if (port != null && LocalPorts.localProxyPort(port) == port && port != lan && port + 1 != lan && port != lan + 1) {
                        onUpdate { it.copy(localProxyPort = port) }
                    } else {
                        portPlatform.toast(badProxyPort)
                    }
                },
            )

            // Sharing without a password needs an explicit confirmation.
            var openShare by remember { mutableStateOf<((AppSettings) -> AppSettings)?>(null) }
            openShare?.let { apply ->
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { openShare = null },
                    title = { androidx.compose.material3.Text(stringResource(Res.string.lan_open_title)) },
                    text = { androidx.compose.material3.Text(stringResource(Res.string.lan_open_message)) },
                    confirmButton = {
                        androidx.compose.material3.TextButton(onClick = {
                            openShare = null
                            onUpdate(apply)
                        }) { androidx.compose.material3.Text(stringResource(Res.string.lan_open_confirm)) }
                    },
                    dismissButton = {
                        androidx.compose.material3.TextButton(onClick = { openShare = null }) {
                            androidx.compose.material3.Text(stringResource(Res.string.action_cancel))
                        }
                    },
                )
            }

            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_proxy_sharing_enabled),
                summary = stringResource(Res.string.summary_pref_proxy_sharing_enabled),
                checked = s.proxySharing,
                enabled = localProxy,
                onCheckedChange = { v ->
                    val change: (AppSettings) -> AppSettings = {
                        if (v && (it.socksUsername.isBlank() || it.socksPassword.isBlank())) {
                            it.copy(
                                proxySharing = true,
                                socksUsername = it.socksUsername.ifBlank { LAN_DEFAULT_USER },
                                socksPassword = it.socksPassword.ifBlank { secureRandomToken(LAN_PASSWORD_LENGTH) },
                            )
                        } else {
                            it.copy(proxySharing = v)
                        }
                    }
                    if (v && !s.lanShareAuth) openShare = change else onUpdate(change)
                },
            )
            if (s.proxySharing) {
                LanShareWarning()
                LanShareAddressRow(s)
            }
            val platform = LocalPlatform.current
            val invalidPort = stringResource(Res.string.toast_lan_port_invalid)
            val credentialRequired = stringResource(Res.string.toast_lan_credential_required)
            val sharing = localProxy && s.proxySharing
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_lan_port),
                value = s.effectiveLanSocksPort.toString(),
                enabled = sharing,
                numeric = true,
                onValueChanged = { v ->
                    val port = v.trim().toIntOrNull()

                    if (port != null && LocalPorts.lanSocksPort(port) == port) {
                        onUpdate { it.copy(socksPort = port) }
                    } else {
                        platform.toast(invalidPort)
                    }
                },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_lan_auth),
                summary = stringResource(Res.string.summary_pref_lan_auth),
                checked = s.lanShareAuth,
                enabled = sharing,
                onCheckedChange = { v ->
                    val change: (AppSettings) -> AppSettings = {
                        if (v && (it.socksUsername.isBlank() || it.socksPassword.isBlank())) {
                            it.copy(
                                lanShareAuth = true,
                                socksUsername = it.socksUsername.ifBlank { LAN_DEFAULT_USER },
                                socksPassword = it.socksPassword.ifBlank { secureRandomToken(LAN_PASSWORD_LENGTH) },
                            )
                        } else {
                            it.copy(lanShareAuth = v)
                        }
                    }
                    if (!v) openShare = change else onUpdate(change)
                },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_lan_username),
                value = s.socksUsername,
                enabled = sharing && s.lanShareAuth,
                onValueChanged = { v ->
                    if (v.isBlank()) platform.toast(credentialRequired)
                    else onUpdate { it.copy(socksUsername = v.trim()) }
                },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_lan_password),
                value = s.socksPassword,
                enabled = sharing && s.lanShareAuth,
                isPassword = true,
                onValueChanged = { v ->
                    if (v.isBlank()) platform.toast(credentialRequired)
                    else onUpdate { it.copy(socksPassword = v) }
                },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_socks_enable_udp),
                summary = stringResource(Res.string.summary_pref_socks_enable_udp),
                checked = s.socksEnableUdp,
                enabled = sharing,
                onCheckedChange = { v -> onUpdate { it.copy(socksEnableUdp = v) } },
            )
        }

        SettingsGroup {
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_remote_dns),
                value = s.remoteDns,
                placeholder = stringResource(Res.string.summary_pref_remote_dns),
                onValueChanged = { v -> onUpdate { it.copy(remoteDns = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_domestic_dns),
                value = s.directDns,
                onValueChanged = { v -> onUpdate { it.copy(directDns = v) } },
            )
            if (!dev.vexa.vpn.domain.config.DnsMtuValidation
                    .isValidDnsEntry(s.remoteDns, s.enableIpv6) ||
                !dev.vexa.vpn.domain.config.DnsMtuValidation
                    .isValidDnsEntry(s.directDns, s.enableIpv6)
            ) {
                SettingsInfoRow(
                    title = stringResource(Res.string.chain_dns_invalid_title),
                    body = stringResource(Res.string.chain_dns_invalid_body),
                )
            }
            dev.vexa.vpn.domain.model.RoutingPresets.regionDirectDns(s.regionCode)?.let { dns ->
                SettingsSwitchRow(
                    title = stringResource(Res.string.dns_region_title),
                    summary = stringResource(Res.string.dns_region_sum, "${dns.name} · ${dns.address}"),
                    checked = s.directDns.trim() == dns.address,
                    onCheckedChange = { on -> onUpdate { it.copy(directDns = if (on) dns.address else AppSettings().directDns) } },
                )
            }
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_dns_hosts),
                value = s.dnsHosts,
                placeholder = stringResource(Res.string.summary_pref_dns_hosts),
                onValueChanged = { v -> onUpdate { it.copy(dnsHosts = v) } },
            )
        }
    }
}

private const val LAN_DEFAULT_USER = "vexa"

private const val LAN_PASSWORD_LENGTH = 16

@Composable
private fun LanShareAddressRow(s: AppSettings) {
    val platform = LocalPlatform.current
    var addresses by remember { mutableStateOf(platform.lanIpv4Addresses()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { addresses = platform.lanIpv4Addresses() }
    val port = s.effectiveLanSocksPort
    val userLine = if (s.lanShareAuth) stringResource(Res.string.lan_share_user, s.socksUsername)
    else stringResource(Res.string.lan_share_no_auth)
    val none = stringResource(Res.string.lan_share_no_wifi)
    SettingsInfoRow(
        title = stringResource(Res.string.lan_share_connect_title),
        body = if (addresses.isEmpty()) {
            none
        } else {
            buildString {
                addresses.forEach { ip ->
                    appendLine("SOCKS5  $ip:$port")
                    if (s.appendHttpProxy) appendLine("HTTP  $ip:${port + 1}")
                }
                append(userLine)
            }
        },
    )
}

@Composable
private fun SingBoxPage(
    s: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    SettingsPageScaffold(
        title = stringResource(Res.string.title_singbox_settings),
        art = SettingsArts.SingBox,
        subtitle = stringResource(Res.string.summary_singbox_settings),
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        SettingsGroup(title = stringResource(Res.string.singbox_section_servers)) {
            SettingsSwitchRow(
                title = stringResource(Res.string.title_singbox_mux),
                summary = stringResource(Res.string.summary_singbox_mux),
                checked = s.singBoxMuxEnabled,
                onCheckedChange = { v -> onUpdate { it.copy(singBoxMuxEnabled = v) } },
            )
            SettingsListRow(
                title = stringResource(Res.string.title_singbox_mux_protocol),
                options = SingBoxMuxProtocol.entries.map { it to it.value },
                selected = s.singBoxMuxProtocol,
                enabled = s.singBoxMuxEnabled,
                onSelected = { v -> onUpdate { it.copy(singBoxMuxProtocol = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_singbox_mux_connections),
                value = s.singBoxMuxMaxConnections.toString(),
                enabled = s.singBoxMuxEnabled,
                numeric = true,
                onValueChanged = { v ->
                    v.toIntOrNull()?.coerceIn(0, 64)?.let { n -> onUpdate { it.copy(singBoxMuxMaxConnections = n) } }
                },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_singbox_mux_padding),
                summary = stringResource(Res.string.summary_singbox_mux_padding),
                checked = s.singBoxMuxPadding,
                enabled = s.singBoxMuxEnabled,
                onCheckedChange = { v -> onUpdate { it.copy(singBoxMuxPadding = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_singbox_brutal),
                summary = stringResource(Res.string.summary_singbox_brutal),
                checked = s.singBoxBrutalEnabled,
                enabled = s.singBoxMuxEnabled,
                onCheckedChange = { v -> onUpdate { it.copy(singBoxBrutalEnabled = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_singbox_brutal_up),
                value = s.singBoxBrutalUpMbps.toString(),
                enabled = s.singBoxMuxEnabled && s.singBoxBrutalEnabled,
                numeric = true,
                onValueChanged = { v ->
                    v.toIntOrNull()?.coerceIn(1, 10_000)?.let { n -> onUpdate { it.copy(singBoxBrutalUpMbps = n) } }
                },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_singbox_brutal_down),
                value = s.singBoxBrutalDownMbps.toString(),
                enabled = s.singBoxMuxEnabled && s.singBoxBrutalEnabled,
                numeric = true,
                onValueChanged = { v ->
                    v.toIntOrNull()?.coerceIn(1, 10_000)?.let { n -> onUpdate { it.copy(singBoxBrutalDownMbps = n) } }
                },
            )
        }

        SettingsGroup {
            SettingsSwitchRow(
                title = stringResource(Res.string.title_singbox_tls_fragment),
                summary = stringResource(Res.string.summary_singbox_tls_fragment),
                checked = s.singBoxTlsFragment,
                onCheckedChange = { v -> onUpdate { it.copy(singBoxTlsFragment = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_singbox_record_fragment),
                summary = stringResource(Res.string.summary_singbox_record_fragment),
                checked = s.singBoxTlsRecordFragment,
                onCheckedChange = { v -> onUpdate { it.copy(singBoxTlsRecordFragment = v) } },
            )
            SettingsListRow(
                title = stringResource(Res.string.title_singbox_utls),
                options = listOf("" to stringResource(Res.string.singbox_utls_off)) +
                    SingBoxTuning.FINGERPRINTS.map { it to it },
                selected = s.singBoxUtlsFingerprint,
                onSelected = { v -> onUpdate { it.copy(singBoxUtlsFingerprint = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_singbox_uot),
                summary = stringResource(Res.string.summary_singbox_uot),
                checked = s.singBoxUdpOverTcp,
                onCheckedChange = { v -> onUpdate { it.copy(singBoxUdpOverTcp = v) } },
            )
        }

        SettingsGroup(title = stringResource(Res.string.singbox_section_configs)) {
            SettingsListRow(
                title = stringResource(Res.string.title_singbox_stack),
                options = SingBoxStack.entries.map {
                    it to if (it == SingBoxStack.Auto) stringResource(Res.string.singbox_stack_auto) else it.value
                },
                selected = s.singBoxTunStack,
                onSelected = { v -> onUpdate { it.copy(singBoxTunStack = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_singbox_strict_route),
                summary = stringResource(Res.string.summary_singbox_strict_route),
                checked = s.singBoxStrictRoute,
                onCheckedChange = { v -> onUpdate { it.copy(singBoxStrictRoute = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_singbox_cache),
                summary = stringResource(Res.string.summary_singbox_cache),
                checked = s.singBoxStoreCache,
                onCheckedChange = { v -> onUpdate { it.copy(singBoxStoreCache = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_singbox_ntp),
                summary = stringResource(Res.string.summary_singbox_ntp),
                checked = s.singBoxNtpEnabled,
                onCheckedChange = { v -> onUpdate { it.copy(singBoxNtpEnabled = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_singbox_ntp_server),
                value = s.singBoxNtpServer,
                enabled = s.singBoxNtpEnabled,
                onValueChanged = { v -> onUpdate { it.copy(singBoxNtpServer = v.trim()) } },
            )
        }
    }
}

@Composable
private fun MuxPage(
    s: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    SettingsPageScaffold(
        title = stringResource(Res.string.title_mux_settings),
        art = SettingsArts.Mux,
        subtitle = stringResource(Res.string.summary_mux_settings),
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        SettingsGroup {
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_mux_enabled),
                summary = stringResource(Res.string.summary_pref_mux_enabled),
                checked = s.muxEnabled,
                onCheckedChange = { v -> onUpdate { it.copy(muxEnabled = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_mux_concurrency),
                value = s.muxConcurrency.toString(),
                enabled = s.muxEnabled,
                numeric = true,
                placeholder = stringResource(Res.string.summary_pref_mux_concurrency),
                onValueChanged = { v ->
                    v.toIntOrNull()?.coerceIn(-1, 1024)?.let { n ->
                        onUpdate { it.copy(muxConcurrency = n) }
                    }
                },
            )
            if (s.muxEnabled && s.muxConcurrency in 0..128) {
                SettingsInfoRow(
                    title = stringResource(Res.string.title_pref_mux_concurrency),
                    body = stringResource(Res.string.mux_concurrency_note),
                )
            }
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_mux_xudp_concurrency),
                value = s.muxXudpConcurrency.toString(),
                enabled = s.muxEnabled,
                numeric = true,
                onValueChanged = { v ->
                    v.toIntOrNull()?.coerceIn(-1, 1024)?.let { n ->
                        onUpdate { it.copy(muxXudpConcurrency = n) }
                    }
                },
            )
            SettingsListRow(
                title = stringResource(Res.string.title_pref_mux_xudp_quic),
                options = XudpQuic.entries.map { it to it.value },
                selected = s.muxXudpQuic,
                enabled = s.muxEnabled && s.muxXudpConcurrency >= 0,
                onSelected = { v -> onUpdate { it.copy(muxXudpQuic = v) } },
            )
        }
    }
}

@Composable
private fun FragmentPage(
    s: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    SettingsPageScaffold(
        title = stringResource(Res.string.title_fragment_settings),
        art = SettingsArts.Fragment,
        subtitle = stringResource(Res.string.summary_fragment_settings),
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        SettingsGroup {
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_fragment_enabled),
                checked = s.fragmentEnabled,
                onCheckedChange = { v -> onUpdate { it.copy(fragmentEnabled = v) } },
            )

            SettingsListRow(
                title = stringResource(Res.string.title_pref_fragment_packets),
                options = FragmentPackets.entries.map { it to it.value },
                selected = s.fragmentPackets,
                enabled = s.fragmentEnabled,
                onSelected = { v -> onUpdate { it.copy(fragmentPackets = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_fragment_length),
                value = s.fragmentLength,
                enabled = s.fragmentEnabled,
                placeholder = stringResource(Res.string.summary_pref_fragment_range),
                onValueChanged = { v -> onUpdate { it.copy(fragmentLength = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_fragment_interval),
                value = s.fragmentInterval,
                enabled = s.fragmentEnabled,
                placeholder = stringResource(Res.string.summary_pref_fragment_range),
                onValueChanged = { v -> onUpdate { it.copy(fragmentInterval = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_fragment_maxsplit),
                value = s.fragmentMaxSplit.toString(),
                enabled = s.fragmentEnabled,
                numeric = true,
                onValueChanged = { v ->
                    v.toIntOrNull()?.takeIf { it > 0 }?.let { n ->
                        onUpdate { it.copy(fragmentMaxSplit = n) }
                    }
                },
            )
        }
    }
}

@Composable
private fun ObservatoryPage(
    s: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    autoCountries: List<String>,
) {
    val seconds = stringResource(Res.string.auto_seconds, "%s")
    val minutes = stringResource(Res.string.auto_minutes, "%s")
    SettingsPageScaffold(
        title = stringResource(Res.string.title_observatory_settings),
        art = SettingsArts.Observatory,
        subtitle = stringResource(Res.string.summary_observatory_settings),
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        SettingsGroup {
            SettingsInfoRow(
                stringResource(Res.string.auto_how_title),
                stringResource(Res.string.auto_how_body),
            )
        }
        SettingsGroup {
            SettingsSwitchRow(
                title = stringResource(Res.string.auto_pref_retry),
                summary = stringResource(Res.string.auto_pref_retry_sum),
                checked = s.autoSelectRetry,
                onCheckedChange = { v -> onUpdate { it.copy(autoSelectRetry = v) } },
            )
            SettingsListRow(
                title = stringResource(Res.string.auto_pref_margin),
                options = listOf(15, 30, 50).map { it to "$it%" },
                selected = s.autoSelectSwitchMargin,
                onSelected = { v -> onUpdate { it.copy(autoSelectSwitchMargin = v) } },
            )
            SettingsListRow(
                title = stringResource(Res.string.auto_pref_check),
                options = listOf(15, 30, 60, 120).map { it to seconds.replace("%s", it.toString()) },
                selected = s.autoSelectCheckSeconds,
                onSelected = { v -> onUpdate { it.copy(autoSelectCheckSeconds = v) } },
            )
            SettingsListRow(
                title = stringResource(Res.string.auto_pref_sweep),
                options = listOf(5, 10, 20, 30).map { it to minutes.replace("%s", it.toString()) },
                selected = s.autoSelectSweepMinutes,
                onSelected = { v -> onUpdate { it.copy(autoSelectSweepMinutes = v) } },
            )
            var pickCountries by remember { mutableStateOf(false) }
            val excluded = s.autoSelectExcludedCountries
            SettingsActionRow(
                title = stringResource(Res.string.auto_pref_excluded),
                summary = if (excluded.isEmpty()) {
                    stringResource(Res.string.auto_pref_excluded_none)
                } else {
                    stringResource(
                        Res.string.auto_pref_excluded_sum,
                        excluded.joinToString(", ") { dev.vexa.vpn.ui.servers.countryName(it) },
                    )
                },
            ) { pickCountries = true }
            if (pickCountries) {
                ExcludedCountriesDialog(
                    available = autoCountries,
                    selected = excluded,
                    onDone = { picked ->
                        onUpdate { it.copy(autoSelectExcludedCountries = picked) }
                        pickCountries = false
                    },
                    onDismiss = { pickCountries = false },
                )
            }
        }
    }
}

@Composable
private fun AdvancedPage(
    s: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    val onComputer = LocalPlatform.current.isComputer
    SettingsPageScaffold(
        title = stringResource(Res.string.title_advanced),
        art = SettingsArts.Advanced,
        subtitle = stringResource(Res.string.summary_advanced),
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        SettingsGroup {
            SettingsSwitchRow(
                title = stringResource(if (onComputer) Res.string.auto_connect_at_start_title else Res.string.title_pref_is_booted),
                summary = stringResource(if (onComputer) Res.string.auto_connect_at_start_summary else Res.string.summary_pref_is_booted),
                checked = s.autoConnectOnBoot,
                onCheckedChange = { v -> onUpdate { it.copy(autoConnectOnBoot = v) } },
            )
            if (onComputer) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.start_in_tray_title),
                    summary = stringResource(Res.string.start_in_tray_summary),
                    checked = s.startInTray,
                    onCheckedChange = { v -> onUpdate { it.copy(startInTray = v) } },
                )
            }
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_delay_test_url),
                value = s.delayTestUrl,
                onValueChanged = { v -> onUpdate { it.copy(delayTestUrl = v) } },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_real_ping_concurrency),
                value = s.realPingConcurrency.toString(),
                numeric = true,
                onValueChanged = { v ->
                    v.toIntOrNull()?.coerceIn(1, 128)?.let { n ->
                        onUpdate { it.copy(realPingConcurrency = n) }
                    }
                },
            )
            SettingsEditRow(
                title = stringResource(Res.string.title_pref_ip_api_url),
                value = s.ipApiUrl,
                onValueChanged = { v -> onUpdate { it.copy(ipApiUrl = v) } },
            )
        }
        SettingsGroup {
            SettingsSwitchRow(
                title = stringResource(Res.string.settings_auto_update_subs),
                summary = stringResource(Res.string.settings_auto_update_subs_sub),
                checked = s.autoUpdateSubscriptions,
                onCheckedChange = { v -> onUpdate { it.copy(autoUpdateSubscriptions = v) } },
            )
            val hourOptions = (SUB_INTERVAL_PRESETS + s.subscriptionUpdateIntervalHours.coerceIn(1, 168))
                .distinct().sorted()
            SettingsListRow(
                title = stringResource(Res.string.settings_sub_interval),
                options = hourOptions.map { h -> h to subIntervalLabel(h) },
                selected = s.subscriptionUpdateIntervalHours.coerceIn(1, 168),
                enabled = s.autoUpdateSubscriptions,
                onSelected = { h -> onUpdate { it.copy(subscriptionUpdateIntervalHours = h) } },
            )
            if (s.autoUpdateSubscriptions) {
                SettingsInfoRow(
                    title = stringResource(Res.string.settings_sub_interval_provider_title),
                    body = stringResource(Res.string.settings_sub_interval_provider_body),
                )
            }
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_auto_test_after_update),
                checked = s.autoTestAfterUpdate,
                onCheckedChange = { v -> onUpdate { it.copy(autoTestAfterUpdate = v) } },
            )

            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_auto_remove_invalid),
                checked = s.autoRemoveInvalidAfterTest,
                onCheckedChange = { v -> onUpdate { it.copy(autoRemoveInvalidAfterTest = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_auto_sort_after_test),
                checked = s.autoSortAfterTest,
                onCheckedChange = { v -> onUpdate { it.copy(autoSortAfterTest = v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.auto_geolocation_title),
                summary = stringResource(Res.string.auto_geolocation_sum),
                checked = s.autoGeolocation,
                onCheckedChange = { v ->
                    onUpdate {
                        if (v) it.copy(autoGeolocation = true)
                        else it.copy(autoGeolocation = false, verifiedOriginCode = "", verifiedOriginLabel = "")
                    }
                },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.glass_detect_location_title),
                summary = stringResource(Res.string.glass_detect_location_sum),
                checked = s.detectServerLocation,
                enabled = s.autoGeolocation,
                onCheckedChange = { v -> onUpdate { it.copy(detectServerLocation = v) } },
            )
        }
        SettingsBackupGroup(s, onUpdate)
        ErrorReportGroup()
    }
}

private val LocalBackupRepository =
    androidx.compose.runtime.staticCompositionLocalOf<dev.vexa.vpn.data.config.ConfigRepository?> { null }

private enum class BackupAction { BackupAll, ExportSettings, Restore, ImportSettings }

@Composable
private fun SettingsBackupGroup(s: AppSettings, onUpdate: ((AppSettings) -> AppSettings) -> Unit) {
    val platform = LocalPlatform.current
    val scope = rememberCoroutineScope()
    val imported = stringResource(Res.string.settings_imported)
    val invalid = stringResource(Res.string.settings_import_invalid)
    val wrongPassword = stringResource(Res.string.backup_wrong_password)
    val corrupt = stringResource(Res.string.backup_corrupt)
    val repository = LocalBackupRepository.current

    // Export always goes through the password dialog (mandatory
    // password, no plaintext export); restore of an encrypted file
    // asks for its password; a legacy plaintext file needs an explicit
    // warning confirmation before anything is applied.
    var pendingAction by remember { mutableStateOf<BackupAction?>(null) }
    var pendingBytes by remember { mutableStateOf<ByteArray?>(null) }
    var legacyAction by remember { mutableStateOf<BackupAction?>(null) }
    var legacyBytes by remember { mutableStateOf<ByteArray?>(null) }

    fun applyRestoreText(text: String) {
        val repo = repository ?: return
        scope.launch {
            val backup = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                dev.vexa.vpn.data.config.AppBackup.read(text)
            }
            if (backup == null) {
                val settingsOnly = dev.vexa.vpn.domain.model.SettingsBackup.read(text)
                if (settingsOnly == null) {
                    platform.toast(invalid)
                } else {
                    onUpdate { settingsOnly }
                    platform.toast(imported)
                }
                return@launch
            }
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                repo.restoreBackup(backup.subscriptions, backup.profiles, backup.activeId)
            }
            backup.settings?.let { restored -> onUpdate { restored } }
            platform.toast(
                org.jetbrains.compose.resources.getString(Res.string.backup_restored, result.servers, result.subscriptions),
            )
        }
    }

    fun applySettingsText(text: String) {
        val restored = dev.vexa.vpn.domain.model.SettingsBackup.read(text)
        if (restored == null) {
            platform.toast(invalid)
        } else {
            onUpdate { restored }
            platform.toast(imported)
        }
    }

    fun pickFor(action: BackupAction) {
        scope.launch {
            val pick = platform.pickFileBytes() ?: return@launch
            val backup = dev.vexa.vpn.data.config.VexaBackup
            if (backup.isContainer(pick.bytes) && backup.requiresPassword(pick.bytes)) {
                pendingBytes = pick.bytes
                pendingAction = action
            } else {
                // Legacy unencrypted backup (plain JSON or a
                // passwordless old-format file): warn clearly first.
                legacyBytes = pick.bytes
                legacyAction = action
            }
        }
    }

    fun runWithPassword(action: BackupAction, password: String) {
        val bytes = pendingBytes
        pendingAction = null
        pendingBytes = null
        scope.launch {
            try {
                when (action) {
                    BackupAction.BackupAll -> {
                        val repo = repository ?: return@launch
                        val sealed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            val payload = dev.vexa.vpn.data.config.AppBackup.export(
                                settings = s,
                                subscriptions = repo.subscriptions.value,
                                profiles = repo.profiles.value,
                                activeId = repo.activeId.value,
                            )
                            dev.vexa.vpn.data.config.VexaBackup.seal(payload, password)
                        }
                        platform.saveFile(
                            dev.vexa.vpn.data.config.VexaBackup.FILE_NAME,
                            "application/octet-stream",
                            sealed,
                        )
                    }
                    BackupAction.ExportSettings -> {
                        val sealed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            dev.vexa.vpn.data.config.VexaBackup.seal(
                                dev.vexa.vpn.domain.model.SettingsBackup.export(s),
                                password,
                            )
                        }
                        platform.saveFile(
                            dev.vexa.vpn.data.config.VexaBackup.SETTINGS_FILE_NAME,
                            "application/octet-stream",
                            sealed,
                        )
                    }
                    BackupAction.Restore, BackupAction.ImportSettings -> {
                        val data = bytes ?: return@launch
                        // Decrypt + validate fully before applying:
                        // wrong password / corrupt file changes nothing.
                        val payload = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            dev.vexa.vpn.data.config.VexaBackup.open(data, password)
                        }
                        if (action == BackupAction.Restore) applyRestoreText(payload) else applySettingsText(payload)
                    }
                }
            } catch (e: dev.vexa.vpn.data.config.VexaBackup.VexaBackupException) {
                platform.toast(
                    when (e.failure) {
                        dev.vexa.vpn.data.config.VexaBackup.Failure.WrongPassword -> wrongPassword
                        dev.vexa.vpn.data.config.VexaBackup.Failure.NotEncryptedBackup -> invalid
                        else -> corrupt
                    },
                )
            }
        }
    }

    SettingsGroup(stringResource(Res.string.settings_backup_group)) {
        if (repository != null) {
            SettingsActionRow(
                title = stringResource(Res.string.backup_all_title),
                summary = stringResource(Res.string.backup_all_sum),
                onClick = { pendingAction = BackupAction.BackupAll },
            )
            SettingsActionRow(
                title = stringResource(Res.string.backup_restore_title),
                summary = stringResource(Res.string.backup_restore_sum),
                onClick = { pickFor(BackupAction.Restore) },
            )
        }
        SettingsActionRow(
            title = stringResource(Res.string.settings_export),
            summary = stringResource(Res.string.settings_export_sum),
            onClick = { pendingAction = BackupAction.ExportSettings },
        )
        SettingsActionRow(
            title = stringResource(Res.string.settings_import),
            summary = stringResource(Res.string.settings_import_sum),
            onClick = { pickFor(BackupAction.ImportSettings) },
        )
    }

    pendingAction?.let { action ->
        val exporting = action == BackupAction.BackupAll || action == BackupAction.ExportSettings
        var password by remember(action) { mutableStateOf("") }
        var confirm by remember(action) { mutableStateOf("") }
        val acceptable = if (exporting) {
            dev.vexa.vpn.data.config.VexaBackup.isPasswordAcceptable(password) && password == confirm
        } else {
            password.isNotEmpty()
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingAction = null; pendingBytes = null },
            title = {
                androidx.compose.material3.Text(
                    stringResource(
                        if (exporting) Res.string.backup_password_title else Res.string.backup_password_enter_title,
                    ),
                )
            },
            text = {
                dev.vexa.vpn.ui.platform.SecureWindow()
                androidx.compose.foundation.layout.Column {
                    androidx.compose.material3.Text(
                        stringResource(
                            if (exporting) Res.string.backup_password_body else Res.string.backup_password_enter_body,
                        ),
                    )
                    Spacer(Modifier.height(12.dp))
                    androidx.compose.material3.OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { androidx.compose.material3.Text(stringResource(Res.string.backup_password_label)) },
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (exporting) {
                        Spacer(Modifier.height(8.dp))
                        androidx.compose.material3.OutlinedTextField(
                            value = confirm,
                            onValueChange = { confirm = it },
                            label = { androidx.compose.material3.Text(stringResource(Res.string.backup_password_confirm_label)) },
                            singleLine = true,
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (password.isNotEmpty() &&
                            !dev.vexa.vpn.data.config.VexaBackup.isPasswordAcceptable(password)
                        ) {
                            Spacer(Modifier.height(8.dp))
                            androidx.compose.material3.Text(stringResource(Res.string.backup_password_too_short))
                        } else if (confirm.isNotEmpty() && password != confirm) {
                            Spacer(Modifier.height(8.dp))
                            androidx.compose.material3.Text(stringResource(Res.string.backup_password_mismatch))
                        }
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    enabled = acceptable,
                    onClick = { runWithPassword(action, password) },
                ) {
                    androidx.compose.material3.Text(
                        stringResource(if (exporting) Res.string.backup_password_export else Res.string.backup_password_restore),
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { pendingAction = null; pendingBytes = null },
                ) { androidx.compose.material3.Text(stringResource(Res.string.action_cancel)) }
            },
        )
    }

    legacyAction?.let { action ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { legacyAction = null; legacyBytes = null },
            title = { androidx.compose.material3.Text(stringResource(Res.string.backup_legacy_title)) },
            text = { androidx.compose.material3.Text(stringResource(Res.string.backup_legacy_body)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val bytes = legacyBytes
                    legacyAction = null
                    legacyBytes = null
                    // A legacy passwordless container still has to be
                    // opened; a plain-JSON legacy backup is read as-is.
                    val text = bytes?.let { data ->
                        if (dev.vexa.vpn.data.config.VexaBackup.isContainer(data)) {
                            runCatching {
                                dev.vexa.vpn.data.config.VexaBackup.open(data, "")
                            }.getOrNull()
                        } else {
                            data.decodeToString()
                        }
                    }
                    if (text == null) {
                        platform.toast(invalid)
                    } else if (action == BackupAction.Restore) {
                        applyRestoreText(text)
                    } else {
                        applySettingsText(text)
                    }
                }) { androidx.compose.material3.Text(stringResource(Res.string.backup_legacy_confirm)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { legacyAction = null; legacyBytes = null },
                ) { androidx.compose.material3.Text(stringResource(Res.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun ErrorReportGroup() {
    val platform = LocalPlatform.current
    val copied = stringResource(Res.string.error_report_copied)
    val labels = dev.vexa.vpn.core.ErrorReport.Labels(
        title = stringResource(Res.string.error_report_title),
        version = stringResource(Res.string.error_report_version),
        summary = stringResource(Res.string.error_report_summary),
        recentErrors = stringResource(Res.string.error_report_recent),
        noErrors = stringResource(Res.string.error_report_none),
        logTail = stringResource(Res.string.error_report_log),
        redactionNote = stringResource(Res.string.error_report_redacted_note),
    )
    SettingsGroup(stringResource(Res.string.error_report_group)) {
        SettingsActionRow(
            title = stringResource(Res.string.error_report_share),
            summary = stringResource(Res.string.error_report_sum),
            onClick = {
                platform.shareText(
                    dev.vexa.vpn.core.ErrorReport.fromLogBus(AppInfo.versionName, labels),
                )
            },
        )
        SettingsActionRow(
            title = stringResource(Res.string.error_report_copy),
            summary = stringResource(Res.string.error_report_sum),
            onClick = {
                platform.copyToClipboard(
                    dev.vexa.vpn.core.ErrorReport.fromLogBus(AppInfo.versionName, labels),
                )
                platform.toast(copied)
            },
        )
    }
}

private val SUB_INTERVAL_PRESETS = listOf(1, 3, 6, 12, 24, 48, 72, 168)

@Composable
private fun subIntervalLabel(hours: Int): String = when {
    hours == 1 -> stringResource(Res.string.settings_sub_interval_hour)
    hours == 24 -> stringResource(Res.string.settings_sub_interval_day)
    hours == 168 -> stringResource(Res.string.settings_sub_interval_week)
    hours % 24 == 0 -> stringResource(Res.string.settings_sub_interval_days, hours / 24)
    else -> stringResource(Res.string.settings_sub_interval_hours, hours)
}

@Composable
private fun TunEngineRow(
    s: AppSettings,
    enabled: Boolean,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    val platform = LocalPlatform.current
    if (!platform.choosesTunEngine) return
    if (platform.isComputer && platform.isMac) {
        SettingsListRow(
            title = stringResource(Res.string.tun_engine_title),
            options = listOf(
                false to stringResource(Res.string.tun_engine_zeptun_default),
                true to stringResource(Res.string.tun_engine_hev),
            ),
            selected = s.useHevOnMac,
            enabled = enabled,
            onSelected = { v -> onUpdate { it.copy(useHevOnMac = v) } },
        )
    } else {
        SettingsListRow(
            title = stringResource(Res.string.tun_engine_title),
            options = listOf(
                false to stringResource(Res.string.tun_engine_hev_default),
                true to "zeptun",
            ),
            selected = s.useZepTun,
            enabled = enabled,
            onSelected = { v -> onUpdate { it.copy(useZepTun = v) } },
        )
    }
}

/**
 * Local proxy password toggle plus, when on, the viewable
 * proxy-only credentials. Turning it on generates the pair
 * immediately so the password the proxy will demand is always
 * visible here (the service also generates on first
 * proxy-only start if it is still blank, e.g. after a restore).
 * The password row is a password edit row, so it is masked,
 * revealable, and screenshot-blocked like the LAN password.
 * Changes apply on the next connection.
 */
@Composable
private fun LocalProxyAuthRows(
    s: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    val platform = LocalPlatform.current
    val credentialRequired = stringResource(Res.string.local_proxy_credential_required)
    val regenerated = stringResource(Res.string.local_proxy_regenerated)
    SettingsSwitchRow(
        title = stringResource(Res.string.glass_proxy_auth_title),
        summary = stringResource(Res.string.glass_proxy_auth_sum),
        checked = s.localProxyAuth,
        onCheckedChange = { v ->
            onUpdate {
                val next = it.copy(localProxyAuth = v)
                if (v) LocalProxyAuth.withGeneratedCredentials(next) else next
            }
        },
    )
    if (!s.localProxyAuth) return
    // Auth is on by default with a blank pair until first use:
    // generate it as soon as these rows are shown so the
    // password is always viewable here, not only after the
    // first proxy-only connection generates it in the service.
    androidx.compose.runtime.LaunchedEffect(s.localProxyUsername, s.localProxyPassword) {
        if (LocalProxyAuth.storedCredentials(s) == null) {
            onUpdate { LocalProxyAuth.withGeneratedCredentials(it) }
        }
    }
    SettingsEditRow(
        title = stringResource(Res.string.local_proxy_username),
        value = s.localProxyUsername,
        onValueChanged = { v ->
            if (v.isBlank() || v.encodeToByteArray().size > 255) {
                platform.toast(credentialRequired)
            } else {
                onUpdate { it.copy(localProxyUsername = v.trim()) }
            }
        },
    )
    SettingsEditRow(
        title = stringResource(Res.string.local_proxy_password),
        value = s.localProxyPassword,
        isPassword = true,
        onValueChanged = { v ->
            if (v.isBlank() || v.encodeToByteArray().size > 255) {
                platform.toast(credentialRequired)
            } else {
                onUpdate { it.copy(localProxyPassword = v) }
            }
        },
    )
    SettingsActionRow(
        title = stringResource(Res.string.local_proxy_regenerate),
        summary = stringResource(Res.string.local_proxy_regenerate_sum),
    ) {
        onUpdate {
            it.copy(
                localProxyUsername = it.localProxyUsername.trim()
                    .ifBlank { LocalProxyAuth.DEFAULT_USER },
                localProxyPassword = LocalProxyAuth.generatedPassword(),
            )
        }
        platform.toast(regenerated)
    }
}

@Composable
private fun ModePage(
    s: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    SettingsPageScaffold(
        title = stringResource(Res.string.title_mode_settings),
        art = SettingsArts.Mode,
        subtitle = stringResource(Res.string.summary_mode_settings),
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        val desktop = LocalPlatform.current.supportsSystemProxy
        val tun = LocalPlatform.current.supportsTun
        SettingsGroup {
            SettingsListRow(
                title = stringResource(Res.string.title_mode),
                options = if (desktop) {
                    listOfNotNull(
                        RunMode.SystemProxy to stringResource(Res.string.mode_system_proxy),
                        RunMode.ProxyOnly to stringResource(Res.string.mode_socks),
                        (RunMode.Vpn to stringResource(Res.string.mode_tun)).takeIf { tun },
                    )
                } else {
                    listOf(
                        RunMode.Vpn to stringResource(Res.string.mode_vpn_explained),
                        RunMode.ProxyOnly to stringResource(Res.string.mode_proxy_explained),
                    )
                },
                selected = if (desktop && !tun && s.runMode == RunMode.Vpn) RunMode.SystemProxy else s.runMode,
                onSelected = { v -> onUpdate { it.copy(runMode = v) } },
            )
            if (s.runMode == RunMode.Vpn && (tun || !desktop)) {
                TunEngineRow(s, enabled = true, onUpdate = onUpdate)
            }
            if (desktop && tun && s.runMode == RunMode.Vpn) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.mode_tun_system_proxy),
                    summary = stringResource(Res.string.mode_tun_system_proxy_sum),
                    checked = s.tunSystemProxy,
                    onCheckedChange = { v -> onUpdate { it.copy(tunSystemProxy = v) } },
                )
            }
            if (s.runMode == RunMode.ProxyOnly) {
                val platform = LocalPlatform.current
                val copied = stringResource(Res.string.copied)
                val address = "127.0.0.1:${dev.vexa.vpn.core.VpnManager.activeSocksPort ?: s.effectiveLocalProxyPort}"
                SettingsActionRow(
                    title = stringResource(Res.string.mode_local_proxy_title),
                    summary = stringResource(Res.string.mode_local_proxy_body, address),
                ) {
                    platform.copyToClipboard(address)
                    platform.toast(copied)
                }
                LocalProxyAuthRows(s, onUpdate)
            }
            if (desktop) {
                SettingsInfoRow(
                    title = stringResource(Res.string.mode_system_proxy),
                    body = stringResource(Res.string.mode_system_proxy_body),
                )
                SettingsInfoRow(
                    title = stringResource(Res.string.mode_socks),
                    body = stringResource(Res.string.mode_socks_body),
                )
                SettingsInfoRow(
                    title = stringResource(Res.string.mode_tun),
                    body = stringResource(Res.string.mode_tun_body),
                )
            } else {
                SettingsInfoRow(
                    title = stringResource(Res.string.mode_vpn_explained),
                    body = stringResource(Res.string.mode_vpn_explained_body),
                )
                SettingsInfoRow(
                    title = stringResource(Res.string.mode_proxy_explained),
                    body = stringResource(Res.string.mode_proxy_explained_body),
                )
            }
        }
    }
}
