package dev.cluvex.zedsecure.ui

import dev.cluvex.zedsecure.ui.platform.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.kyant.backdrop.backdrops.layerBackdrop
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.cluvex.zedsecure.data.config.ConfigRepository
import dev.cluvex.zedsecure.domain.config.effectiveLocalProxyPort
import dev.cluvex.zedsecure.shared.resources.Res
import dev.cluvex.zedsecure.shared.resources.auto_group_all
import dev.cluvex.zedsecure.shared.resources.auto_title_for
import dev.cluvex.zedsecure.domain.model.AppLanguage
import dev.cluvex.zedsecure.domain.model.AppSettings
import dev.cluvex.zedsecure.ui.servers.ServersScreen
import dev.cluvex.zedsecure.ui.theme.toPersonalization
import dev.cluvex.zedsecure.ui.connection.ConnectionViewModel
import dev.cluvex.zedsecure.ui.easteregg.SpaceScreen
import dev.cluvex.zedsecure.ui.home.HomeScreen
import dev.cluvex.zedsecure.ui.motion.transitionDecoration
import dev.cluvex.zedsecure.ui.navigation.TopDestination
import dev.cluvex.zedsecure.ui.settings.SettingsScreen

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MainScaffold(
    settings: AppSettings,
    configRepository: ConfigRepository,
    onToggleConnection: () -> Unit,

    onActiveServerChanged: () -> Unit = {},
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onLanguage: (AppLanguage) -> Unit,

    appVersion: String = "",
) {
    val platform = dev.cluvex.zedsecure.ui.platform.LocalPlatform.current
    var current by rememberSaveable { mutableStateOf(TopDestination.Home) }

    var setupDone by rememberSaveable {
        mutableStateOf(settings.onboardingVersion >= dev.cluvex.zedsecure.ui.onboarding.ONBOARDING_VERSION)
    }
    var replaySetup by rememberSaveable { mutableStateOf(false) }
    var spaceUnlocked by rememberSaveable { mutableStateOf(false) }

    var deepLinkOrigin by rememberSaveable { mutableStateOf<TopDestination?>(null) }

    var pendingSettingsPage by rememberSaveable {
        mutableStateOf(dev.cluvex.zedsecure.ui.settings.SettingsPage.Root)
    }
    val tabs = androidx.compose.runtime.remember(settings.navTabs, platform.supportsPerAppProxy) {
        val available = dev.cluvex.zedsecure.domain.model.NavTab.entries
            .filter { it != dev.cluvex.zedsecure.domain.model.NavTab.Apps || platform.supportsPerAppProxy }
            .toSet()
        dev.cluvex.zedsecure.domain.model.NavTabs.parse(settings.navTabs, available).map { TopDestination.of(it) }
    }
    fun orderOf(destination: TopDestination): Int = tabs.indexOf(destination).takeIf { it >= 0 } ?: (tabs.size + destination.ordinal)
    var glassMini by rememberSaveable { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(current) {
        glassMini = false
    }
    androidx.compose.runtime.LaunchedEffect(platform) {
        platform.droppedFiles.collect { if (it.isNotEmpty()) current = TopDestination.Servers }
    }
    val glassSearch = androidx.compose.runtime.remember { dev.cluvex.zedsecure.ui.glass.GlassSearchState() }

    // Home country for the map, read offline from the mobile network or SIM.
    // No request leaves the device and no city is stored.
    androidx.compose.runtime.LaunchedEffect(platform, settings.autoGeolocation) {
        if (!settings.autoGeolocation) {
            // Master switch off: forget the remembered home country and
            // do not read SIM/mobile-network country at all.
            onUpdateSettings { it.copy(verifiedOriginCode = "", verifiedOriginLabel = "") }
            return@LaunchedEffect
        }
        val code = listOfNotNull(platform.mobileNetworkCountry, platform.simCountry)
            .map { it.trim().uppercase() }
            .firstOrNull { it.length == 2 }
        onUpdateSettings {
            if (code == null) {
                // Drop a city saved by an older version; keep the country.
                it.copy(verifiedOriginLabel = it.verifiedOriginLabel.substringAfterLast(", "))
            } else {
                it.copy(
                    verifiedOriginCode = code,
                    verifiedOriginLabel = dev.cluvex.zedsecure.platform.countryDisplayName(code, english = true) ?: code,
                )
            }
        }
    }
    val glassShrink = settings.glass.shrinkTabBar
    val glassScroll = androidx.compose.runtime.remember(glassShrink) {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPostScroll(
                consumed: androidx.compose.ui.geometry.Offset,
                available: androidx.compose.ui.geometry.Offset,
                source: androidx.compose.ui.input.nestedscroll.NestedScrollSource,
            ): androidx.compose.ui.geometry.Offset {
                if (glassShrink) {
                    if (consumed.y < -4f) glassMini = true else if (consumed.y > 4f || available.y > 24f) glassMini = false
                }
                return androidx.compose.ui.geometry.Offset.Zero
            }
        }
    }
    val connectionVm: ConnectionViewModel = viewModel { ConnectionViewModel() }
    val homeVm: dev.cluvex.zedsecure.ui.home.HomeViewModel = viewModel { dev.cluvex.zedsecure.ui.home.HomeViewModel() }
    val effectsSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()

    val profiles by configRepository.profiles.collectAsStateWithLifecycle()
    val subscriptions by configRepository.subscriptions.collectAsStateWithLifecycle()
    val activeId by configRepository.activeId.collectAsStateWithLifecycle()

    val activeProfile = androidx.compose.runtime.remember(profiles, subscriptions, activeId) {
        activeId?.let { configRepository.profile(it) }
    }
    val autoSession by dev.cluvex.zedsecure.core.AutoSelect.session.collectAsStateWithLifecycle()
    val exitGeneration = autoSession?.takeIf { it.profileId == activeProfile?.id }?.exitGeneration ?: 0

    val lockedNote = activeProfile?.takeIf { it.isLocked }?.note

    val mtuHint = androidx.compose.runtime.remember(activeProfile) {
        val parsed = activeProfile?.linkServer
        val host = parsed?.address?.takeIf { it.isNotBlank() } ?: activeProfile?.address.orEmpty()
        dev.cluvex.zedsecure.data.net.MtuServerHint(
            host = host,
            overhead = parsed
                ?.let { dev.cluvex.zedsecure.data.net.MtuOverheads.ofServer(it) }
                ?: dev.cluvex.zedsecure.data.net.MtuOverheads.worstCase(),
        )
    }

    dev.cluvex.zedsecure.ui.servers.DeepLinkImportHost(
        repository = configRepository,
        onImported = { current = TopDestination.Servers },
    )

    BackHandler(enabled = current != TopDestination.Home) { current = TopDestination.Home }

    BackHandler(enabled = glassSearch.active) { glassSearch.close() }


    if (spaceUnlocked) {
        SpaceScreen(onExit = { spaceUnlocked = false })
        return
    }

    if (!setupDone) {
        dev.cluvex.zedsecure.ui.onboarding.OnboardingFlow(
            settings = settings,
            onUpdate = onUpdateSettings,
            onLanguage = onLanguage,
            replay = replaySetup || settings.onboardingVersion > 0,
            onFinish = {
                onUpdateSettings {
                    it.copy(onboardingVersion = dev.cluvex.zedsecure.ui.onboarding.ONBOARDING_VERSION)
                }
                setupDone = true
                replaySetup = false
            },
        )
        return
    }

    val serverTargets = androidx.compose.runtime.remember(profiles) {
        profiles.filter { it.standardLink != null }.map { it.id to it.name }
    }
    val groupTargets = listOf(
        dev.cluvex.zedsecure.domain.config.AutoSelectIds.ALL to
            stringResource(Res.string.auto_title_for, stringResource(Res.string.auto_group_all)),
    ) + subscriptions.map { sub ->
        dev.cluvex.zedsecure.domain.config.AutoSelectIds.of(sub.id) to stringResource(Res.string.auto_title_for, sub.name)
    }

    val glassChrome = dev.cluvex.zedsecure.ui.glass.rememberGlassChrome()
    Box(Modifier.fillMaxSize()) {
    dev.cluvex.zedsecure.ui.glass.GlassWallpaperLayer(glassChrome.wall)
    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) { scaffoldPadding ->
      val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
      val innerPadding = PaddingValues(
          start = scaffoldPadding.calculateStartPadding(layoutDirection),
          top = scaffoldPadding.calculateTopPadding(),
          end = scaffoldPadding.calculateEndPadding(layoutDirection),
          bottom = scaffoldPadding.calculateBottomPadding() +
              dev.cluvex.zedsecure.ui.glass.GlassTabBarHeight + dev.cluvex.zedsecure.ui.glass.GlassTabBarMargin + 10.dp,
      )
      androidx.compose.foundation.layout.Box(
          Modifier
              .fillMaxSize()
              .nestedScroll(glassScroll)
              .layerBackdrop(glassChrome.page),
      ) {
      androidx.compose.runtime.CompositionLocalProvider(
          dev.cluvex.zedsecure.ui.glass.LocalGlassSearch provides glassSearch,
      ) {
        val sign = dev.cluvex.zedsecure.ui.motion.layoutSign()
        AnimatedContent(
            targetState = current,
            transitionSpec = {
                dev.cluvex.zedsecure.ui.motion.screenTransition(
                    style = settings.screenTransition,
                    forward = orderOf(targetState) >= orderOf(initialState),
                    direction = sign,
                    reduceMotion = settings.reduceMotion,
                ).using(SizeTransform(clip = false))
            },
            label = "top-destination",
            modifier = Modifier.fillMaxSize(),
        ) { dest ->

            val decoration = transitionDecoration(
                style = settings.screenTransition,
                forward = orderOf(dest) >= orderOf(current),
                direction = sign,
                reduceMotion = settings.reduceMotion,
            )
            Box(decoration) {
            when (dest) {
                TopDestination.Home -> {
                  val homeName = activeProfile?.let { p ->
                      if (p.isAutoSelect) {
                          stringResource(
                              Res.string.auto_title_for,
                              dev.cluvex.zedsecure.ui.servers.autoSelectGroupLabel(p),
                          )
                      } else p.name
                  }
                  val homeDetail = activeProfile?.takeIf { it.isAutoSelect }?.let { p ->
                      autoSession?.takeIf { it.profileId == p.id }?.let { session ->
                          dev.cluvex.zedsecure.ui.servers.autoSelectLiveLine(session) { id ->
                              profiles.firstOrNull { it.id == id }?.name
                          }
                      }
                  }
                  HomeScreen(
                    connectionVm = connectionVm,
                    homeVm = homeVm,
                    exitGeneration = exitGeneration,
                    lockedNote = lockedNote,
                    localProxyAddress = if (settings.runMode == dev.cluvex.zedsecure.domain.model.RunMode.ProxyOnly) {
                        "127.0.0.1:${dev.cluvex.zedsecure.core.VpnManager.activeSocksPort ?: settings.effectiveLocalProxyPort}"
                    } else null,
                    reduceMotion = settings.reduceMotion,

                    showConnectionInfo = activeProfile?.isDnsTunnel != true,
                    ipApiUrl = settings.ipApiUrl,
                    delayTestUrl = settings.delayTestUrl,

                    originCode = settings.verifiedOriginCode,
                    originLabel = settings.verifiedOriginLabel,
                    showLocation = settings.autoGeolocation && settings.detectServerLocation,
                    contentPadding = innerPadding,
                    onToggleConnection = onToggleConnection,

                    onBrowseConfigs = { current = TopDestination.Servers },
                    activeServer = activeProfile?.let { p ->
                        dev.cluvex.zedsecure.ui.home.HomeActiveServer(
                            name = homeName ?: p.name,
                            detail = homeDetail ?: p.transportLabel.removeSuffix(" · sing-box"),
                            country = dev.cluvex.zedsecure.domain.config.ProfileCountry.of(p),
                            engine = autoSession
                                ?.takeIf { p.isAutoSelect && it.profileId == p.id }
                                ?.selectedProfileId
                                ?.let { id -> profiles.firstOrNull { it.id == id } }
                                ?.engineLabel
                                ?: p.engineLabel,
                            locked = p.isLocked,
                            subscription = p.subscriptionId.ifBlank { p.autoSelectSettings()?.subscriptionId.orEmpty() }
                                .takeIf { it.isNotBlank() }
                                ?.let { id -> subscriptions.firstOrNull { it.id == id } },
                        )
                    },
                    onOpenSpeedTest = {
                        if (TopDestination.SpeedTest in tabs) {
                            current = TopDestination.SpeedTest
                        } else {
                            deepLinkOrigin = current
                            pendingSettingsPage = dev.cluvex.zedsecure.ui.settings.SettingsPage.SpeedTest
                            current = TopDestination.Settings
                        }
                    },
                    onOpenMap = {
                        if (TopDestination.Map in tabs) {
                            current = TopDestination.Map
                        } else {
                            deepLinkOrigin = current
                            pendingSettingsPage = dev.cluvex.zedsecure.ui.settings.SettingsPage.Map
                            current = TopDestination.Settings
                        }
                    },
                  )
                }
                TopDestination.Servers -> ServersScreen(
                    repository = configRepository,
                    contentPadding = innerPadding,
                    twoColumns = settings.doubleColumnDisplay,
                    showAllGroup = settings.groupAllDisplay,
                    confirmRemove = settings.confirmRemove,
                    realPingConcurrency = settings.realPingConcurrency,
                    delayTestUrl = settings.delayTestUrl,
                    autoTestAfterUpdate = settings.autoTestAfterUpdate,
                    autoRemoveInvalidAfterTest = settings.autoRemoveInvalidAfterTest,
                    autoSortAfterTest = settings.autoSortAfterTest,
                    personalization = settings.toPersonalization(),
                    reduceMotion = settings.reduceMotion,
                    onServerActivated = {
                        if (settings.homeAfterSelect) current = TopDestination.Home

                        onActiveServerChanged()
                    },
                    detectServerLocation = settings.autoGeolocation && settings.detectServerLocation,
                    onDetectServerLocation = { v -> onUpdateSettings { it.copy(detectServerLocation = v) } },
                    dnsPoolEnabled = settings.dnsPoolEnabled,
                    dnsPoolText = settings.dnsPoolText,
                    dnsPoolFullVerification = settings.dnsPoolFullVerification,
                    onDnsPoolChange = { enabled, poolText, verify ->
                        onUpdateSettings {
                            it.copy(
                                dnsPoolEnabled = enabled,
                                dnsPoolText = poolText,
                                dnsPoolFullVerification = verify,
                            )
                        }
                    },
                )
                TopDestination.Subscriptions -> dev.cluvex.zedsecure.ui.navigation.SubscriptionsTabPage(configRepository, innerPadding)
                TopDestination.Logs -> dev.cluvex.zedsecure.ui.navigation.LogsTabPage(innerPadding)
                TopDestination.SpeedTest -> dev.cluvex.zedsecure.ui.components.ProvidePageBack(null) {
                    dev.cluvex.zedsecure.ui.speedtest.SpeedTestScreen(
                        contentPadding = innerPadding,
                        unsupported = activeProfile?.isDnsBasedTunnel == true,
                    )
                }
                TopDestination.Map -> dev.cluvex.zedsecure.ui.components.ProvidePageBack(null) {
                    dev.cluvex.zedsecure.ui.map.MapScreen(
                        contentPadding = innerPadding,
                        reduceMotion = settings.reduceMotion,
                        ipApiUrl = settings.ipApiUrl,
                        personalization = settings.toPersonalization(),
                        savedOriginCode = if (settings.autoGeolocation) settings.verifiedOriginCode else "",
                        savedOriginLabel = if (settings.autoGeolocation) settings.verifiedOriginLabel else "",
                        autoGeolocation = settings.autoGeolocation,
                    )
                }
                TopDestination.Routing -> dev.cluvex.zedsecure.ui.components.ProvidePageBack(null) {
                    dev.cluvex.zedsecure.ui.settings.RoutingScreen(
                        settings,
                        innerPadding,
                        onUpdateSettings,
                        Modifier,
                        serverTargets,
                        groupTargets,
                        activeProfile = activeProfile,
                    )
                }
                TopDestination.Apps -> dev.cluvex.zedsecure.ui.components.ProvidePageBack(null) {
                    dev.cluvex.zedsecure.ui.settings.PerAppProxyScreen(settings, innerPadding, onUpdateSettings, Modifier)
                }
                TopDestination.Settings -> SettingsScreen(
                    settings = settings,
                    configRepository = configRepository,
                    contentPadding = innerPadding,
                    onUpdate = onUpdateSettings,
                    onLanguage = onLanguage,
                    initialPage = pendingSettingsPage,
                    onDeepLinkBack = deepLinkOrigin?.let { origin ->
                        {
                            current = origin
                            deepLinkOrigin = null
                        }
                    },
                    onInitialPageConsumed = {
                        pendingSettingsPage = dev.cluvex.zedsecure.ui.settings.SettingsPage.Root
                    },

                    serverTargets = serverTargets,
                    autoCountries = androidx.compose.runtime.remember(profiles) {
                        profiles.mapNotNull { dev.cluvex.zedsecure.domain.config.ProfileCountry.of(it) }.distinct()
                    },
                    groupTargets = groupTargets,
                    activeProfile = activeProfile,
                    dnsTunnelActive = activeProfile?.isDnsBasedTunnel == true,

                    onReplaySetup = {
                        replaySetup = true
                        setupDone = false
                    },

                    mtuHint = mtuHint,
                )
            }
            }
        }

      }
      }
    }

    dev.cluvex.zedsecure.ui.glass.GlassTopEdge(glassChrome.combined, Modifier.align(Alignment.TopCenter))
    dev.cluvex.zedsecure.ui.glass.GlassTabBar(
        tabs = tabs,
        current = current,
        onSelect = {
            glassSearch.close()
            current = it
        },
        backdrop = glassChrome.combined,
        minimized = glassMini,
        onExpand = { glassMini = false },
        search = glassSearch,
        onOpenSearch = {
            if (current != TopDestination.Servers && current != TopDestination.Settings) current = TopDestination.Servers
            glassSearch.active = true
        },
        modifier = Modifier.align(Alignment.BottomCenter),
        tilt = dev.cluvex.zedsecure.ui.glass.rememberGlassTilt(settings.glass.motionHighlights),
    )
    }
}

private fun languageEnglishName(language: AppLanguage): String = when (language) {
    AppLanguage.Persian -> "Persian"
    AppLanguage.Chinese -> "Chinese"
    AppLanguage.Russian -> "Russian"
    AppLanguage.Spanish -> "Spanish"
    AppLanguage.English -> "English"

    AppLanguage.System -> "the language the user writes in"
}

private fun languageNativeName(language: AppLanguage): String = when (language) {
    AppLanguage.Persian -> "فارسی"
    AppLanguage.Chinese -> "中文"
    AppLanguage.Russian -> "Русский"
    AppLanguage.Spanish -> "Español"
    AppLanguage.English -> "English"
    AppLanguage.System -> ""
}
