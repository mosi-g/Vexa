package dev.vexa.vpn.data.settings

import android.content.Context
import android.content.SharedPreferences
import dev.vexa.vpn.crypto.AtRestSecret
import dev.vexa.vpn.domain.model.AppLanguage
import dev.vexa.vpn.domain.model.AppDesign
import dev.vexa.vpn.domain.model.AppSettings
import dev.vexa.vpn.domain.model.aetherRouting
import dev.vexa.vpn.domain.model.GlassPrefs
import dev.vexa.vpn.domain.model.DomainStrategy
import dev.vexa.vpn.domain.model.FragmentPackets
import dev.vexa.vpn.domain.model.GeoFilesSource
import dev.vexa.vpn.domain.model.HevLogLevel
import dev.vexa.vpn.domain.model.LogLevel
import dev.vexa.vpn.domain.model.OutboundDomainResolve
import dev.vexa.vpn.domain.model.RoutingMode
import dev.vexa.vpn.domain.model.RulesetItem
import dev.vexa.vpn.domain.model.RunMode
import dev.vexa.vpn.domain.model.ThemeMode
import dev.vexa.vpn.domain.model.VpnBypassLan
import dev.vexa.vpn.domain.model.VpnInterfaceAddress
import dev.vexa.vpn.domain.model.XudpQuic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

class SettingsRepository(context: Context) {
    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences = appContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Provider that last answered a DoH test/download, kept by
     *  the core store; evidence a setup already happened. */
    private fun contextCoreStoreProvider(): String? =
        appContext.getSharedPreferences("core_store", Context.MODE_PRIVATE)
            .getString("doh_last_provider", null)

    private val _settings = MutableStateFlow(read().also {
        dev.vexa.vpn.domain.model.DohRoutingState.update(
            dev.vexa.vpn.domain.model.DohRouting(cores = it.dohRouteCores),
            // Tor master: account sections only, not Psiphon alone.
            overAether = it.aetherRouting().tor,
        )
        dev.vexa.vpn.domain.model.AetherRoutingState.update(it.aetherRouting())
    })
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun read(): AppSettings {
        val d = AppSettings()
        // AI assistant removed: drop its stored settings and API keys.
        if (prefs.contains("ai_settings")) prefs.edit().remove("ai_settings").apply()
        if (!prefs.getBoolean(KEY_ROUTING_DEFAULTS_MIGRATED, false)) {
            val edit = prefs.edit()
            if (prefs.getString("direct_dns", null) == LEGACY_DIRECT_DNS) edit.putString("direct_dns", d.directDns)
            if (prefs.getString("domain_strategy", null) == DomainStrategy.IpIfNonMatch.name) {
                edit.putString("domain_strategy", d.domainStrategy.name)
            }
            if (prefs.getString("tor_rendezvous", null) == LEGACY_RENDEZVOUS) edit.putString("tor_rendezvous", d.torSnowflakeRendezvous)
            edit.putBoolean(KEY_ROUTING_DEFAULTS_MIGRATED, true).apply()
        }
        if (!prefs.getBoolean(KEY_LEAK_SAFE_DNS, false)) {
            // Plaintext "domestic" DNS (system resolver via localhost,
            // or plain UDP to 8.8.8.8/223.5.5.5) leaked query names to
            // the ISP. Move untouched defaults to encrypted DoH;
            // a resolver the user picked themselves is left alone.
            val stored = prefs.getString("direct_dns", null)
            if (stored == null || stored in setOf("localhost", "8.8.8.8", LEGACY_DIRECT_DNS)) {
                prefs.edit().putString("direct_dns", d.directDns)
                    .putBoolean(KEY_LEAK_SAFE_DNS, true).apply()
            } else {
                prefs.edit().putBoolean(KEY_LEAK_SAFE_DNS, true).apply()
            }
        }
        if (!prefs.getBoolean(KEY_HEV_DEFAULT, false)) {
            prefs.edit().putBoolean("use_zeptun", false).putBoolean(KEY_HEV_DEFAULT, true).apply()
        }
        // Liquid Glass is the only design. The stored app_design
        // value is never parsed (any legacy value -- Bento / Pixel /
        // Old / Noir / garbage -- loads as Glass below), and the
        // removed designs' keys are dropped so they cannot come
        // back on a downgrade/restore. Idempotent: once the keys
        // are gone this is four contains() checks per read.
        if (prefs.contains("app_design") || prefs.contains("bento_prefs") ||
            prefs.contains("noir_prefs") || prefs.contains(KEY_LEGACY_DESIGN_INTRO)
        ) {
            prefs.edit()
                .remove("app_design")
                .remove("bento_prefs")
                .remove("noir_prefs")
                .remove(KEY_LEGACY_DESIGN_INTRO)
                .apply()
        }
        // DoH setup flag migration: installs that already did the
        // setup (a provider answered, or routes were changed from
        // their defaults) but never recorded the flag -- it used
        // to depend on the Finish button -- count as done, so the
        // mandatory popup does not come back after an update. A
        // fresh install (defaults, no provider) still sees it once.
        val dohRoutingStored = dev.vexa.vpn.domain.model.DohRouting(
            cores = prefs.getBoolean("doh_route_cores", d.dohRouteCores),
        )
        // Legacy subscription/account DoH switches from older
        // builds: never applied again (that traffic is direct
        // now), but an old "on" still proves setup was visited,
        // so the popup migration below keeps working. The stale
        // keys are left in prefs and simply ignored from here on.
        val legacyDohRouteChosen = listOf(
            "doh_route_subscriptions", "doh_route_windscribe",
            "doh_route_proton", "doh_route_firefox", "doh_route_amnezia",
        ).any { prefs.getBoolean(it, false) }
        val routeOverAetherStored = prefs.getBoolean("route_over_aether", d.routeOverAether)
        val dohSetupDoneStored =
            if (prefs.contains("doh_setup_done")) prefs.getBoolean("doh_setup_done", false) else null
        val dohSetupDoneResolved = dev.vexa.vpn.domain.model.DohSetupLogic.resolveSetupDone(
            storedFlag = dohSetupDoneStored,
            lastProvider = contextCoreStoreProvider(),
            routing = dohRoutingStored,
            routeOverAether = routeOverAetherStored,
            legacyRouteChosen = legacyDohRouteChosen,
        )
        if (dohSetupDoneResolved && dohSetupDoneStored != true) {
            prefs.edit().putBoolean("doh_setup_done", true).apply()
        }
        return AppSettings(

            themeMode = prefs.enum("theme_mode", d.themeMode),
            dynamicColor = prefs.getBoolean("dynamic_color", d.dynamicColor),
            accentColor = prefs.getInt("accent_color", d.accentColor),
            colorStyle = prefs.enum("color_style", d.colorStyle),
            colorContrast = prefs.enum("color_contrast", d.colorContrast),
            appDesign = AppDesign.Glass,
            amoledBlack = prefs.getBoolean("amoled_black", d.amoledBlack),
            language = prefs.enum("language", d.language),

            customDownloadColor = prefs.argb("custom_color_download"),
            customUploadColor = prefs.argb("custom_color_upload"),
            customDownloadTileColor = prefs.argb("custom_color_download_tile"),
            customUploadTileColor = prefs.argb("custom_color_upload_tile"),
            customConnectColor = prefs.argb("custom_color_connect"),
            customConnectedColor = prefs.argb("custom_color_connected"),
            customTapHintColor = prefs.argb("custom_color_tap_hint"),
            customServerCardColor = prefs.argb("custom_color_server_card"),
            customServerActiveColor = prefs.argb("custom_color_server_active"),
            customConfigCardColor = prefs.argb("custom_color_config_card"),
            customConfigCardTextColor = prefs.argb("custom_color_config_card_text"),
            connectButtonStyle = prefs.enum("connect_button_style", d.connectButtonStyle),
            navBarStyle = prefs.enum("nav_bar_style", d.navBarStyle),
            navTabs = prefs.getString("nav_tabs", d.navTabs) ?: d.navTabs,
            regionCode = prefs.getString("region_code", d.regionCode) ?: d.regionCode,
            themeProfileId = prefs.getString("theme_profile_id", null),
            cardCornerStyle = prefs.enum("card_corner_style", d.cardCornerStyle),
            listDensity = prefs.enum("list_density", d.listDensity),
            uiFontScale = prefs.enum("ui_font_scale", d.uiFontScale),
            uiFont = prefs.enum("ui_font", d.uiFont),
            uiScale = dev.vexa.vpn.domain.model.UiScale.clamp(prefs.getFloat("ui_scale", d.uiScale)),
            showServerPing = prefs.getBoolean("show_server_ping", d.showServerPing),
            showServerUsage = prefs.getBoolean("show_server_usage", d.showServerUsage),
            monospaceAddress = prefs.getBoolean("monospace_address", d.monospaceAddress),
            speedInNotification = prefs.getBoolean("speed_notif", d.speedInNotification),
            liveNotification = prefs.getBoolean("live_notif", d.liveNotification),
            notifChip = prefs.enum("notif_chip", d.notifChip),
            notifStyle = prefs.enum("notif_style", d.notifStyle),
            onboardingVersion = prefs.getInt("onboarding_version", d.onboardingVersion),
            dohSetupDone = dohSetupDoneResolved,
            dohRouteCores = dohRoutingStored.cores,
            routeOverAether = routeOverAetherStored,
            // Per-section over-Aether switches; absent = never
            // touched, inherits the legacy global switch above.
            aetherRouteSubscriptions = prefs.boolOrNull("aether_route_subscriptions"),
            aetherRouteWindscribe = prefs.boolOrNull("aether_route_windscribe"),
            aetherRouteProton = prefs.boolOrNull("aether_route_proton"),
            aetherRouteFirefox = prefs.boolOrNull("aether_route_firefox"),
            aetherRoutePsiphon = prefs.boolOrNull("aether_route_psiphon"),
            aetherRouteTor = prefs.boolOrNull("aether_route_tor"),
            screenTransition = prefs.enum("screen_transition", d.screenTransition),
            confirmRemove = prefs.getBoolean("confirm_remove", d.confirmRemove),
            homeAfterSelect = prefs.getBoolean("home_after_select", d.homeAfterSelect),
            showTrafficTiles = prefs.getBoolean("traffic_tiles", d.showTrafficTiles),
            trafficTilesAboveHero = prefs.getBoolean("traffic_tiles_top", d.trafficTilesAboveHero),
            trafficTileSize = prefs.enum("traffic_tile_size", d.trafficTileSize),
            trafficCardStyle = prefs.enum("traffic_card_style", d.trafficCardStyle),
            doubleColumnDisplay = prefs.getBoolean("double_column", d.doubleColumnDisplay),
            groupAllDisplay = prefs.getBoolean("group_all", d.groupAllDisplay),
            reduceMotion = prefs.getBoolean("reduce_motion", d.reduceMotion),
            speedFabAtEnd = prefs.getBoolean("speed_fab_at_end", d.speedFabAtEnd),
            speedFabY = prefs.getFloat("speed_fab_y", d.speedFabY),
            verifiedOriginCode = prefs.str("checked_origin_code", d.verifiedOriginCode),
            verifiedOriginLabel = prefs.str("checked_origin_label", d.verifiedOriginLabel),

            runMode = prefs.enum("run_mode", d.runMode),

            enableIpv6 = prefs.getBoolean("ipv6", d.enableIpv6),
            preferIpv6 = prefs.getBoolean("prefer_ipv6", d.preferIpv6),
            useSystemCa = prefs.getBoolean("use_system_ca", d.useSystemCa),
            localDnsEnabled = prefs.getBoolean("local_dns", d.localDnsEnabled),
            fakeDnsEnabled = prefs.getBoolean("fake_dns", d.fakeDnsEnabled),
            vpnDns = prefs.str("vpn_dns", d.vpnDns),
            appendHttpProxy = prefs.getBoolean("append_http_proxy", d.appendHttpProxy),
            vpnBypassLan = prefs.enum("vpn_bypass_lan", d.vpnBypassLan),
            vpnInterfaceAddress = prefs.enum("vpn_iface_addr", d.vpnInterfaceAddress),
            vpnMtu = prefs.getInt("vpn_mtu", d.vpnMtu),
            useZepTun = prefs.getBoolean("use_zeptun", d.useZepTun),
            hevTunLogLevel = prefs.enum("hev_log_level", d.hevTunLogLevel),
            hevTunRwTimeout = prefs.str("hev_rw_timeout", d.hevTunRwTimeout),

            sniffingEnabled = prefs.getBoolean("sniffing", d.sniffingEnabled),
            routeOnly = prefs.getBoolean("route_only", d.routeOnly),
            enableLocalProxy = prefs.getBoolean("enable_local_proxy", d.enableLocalProxy),
            proxySharing = prefs.getBoolean("proxy_sharing", d.proxySharing),
            dynamicSocksPort = prefs.getBoolean("dynamic_socks_port", d.dynamicSocksPort),
            socksPort = prefs.getInt("socks_port", d.socksPort),
            localProxyPort = prefs.getInt("local_proxy_port", d.localProxyPort),
            socksUsername = prefs.str("socks_username", d.socksUsername),
            socksPassword = readSealedSecret("socks_password"),
            lanShareAuth = prefs.getBoolean("lan_share_auth", d.lanShareAuth),
            socksEnableUdp = prefs.getBoolean("socks_udp", d.socksEnableUdp),
            remoteDns = prefs.str("remote_dns", d.remoteDns),
            directDns = prefs.str("direct_dns", d.directDns),
            dnsHosts = prefs.str("dns_hosts", d.dnsHosts),
            logLevel = prefs.enum("log_level", d.logLevel),
            outboundDomainResolve = prefs.enum("outbound_resolve", d.outboundDomainResolve),

            domainStrategy = prefs.enum("domain_strategy", d.domainStrategy),
            routingMode = prefs.enum("routing_mode", d.routingMode),
            blockAds = prefs.getBoolean("block_ads", d.blockAds),
            customProxyRules = prefs.str("custom_proxy_rules", d.customProxyRules),
            customDirectRules = prefs.str("custom_direct_rules", d.customDirectRules),
            customBlockRules = prefs.str("custom_block_rules", d.customBlockRules),
            rulesets = prefs.rulesets("rulesets", d.rulesets),
            routingMigrated = prefs.getBoolean("routing_migrated", d.routingMigrated),
            routingSeeded = prefs.getBoolean("routing_seeded", d.routingSeeded),

            perAppProxyEnabled = prefs.getBoolean("per_app", d.perAppProxyEnabled),
            perAppBypassMode = prefs.getBoolean("per_app_bypass", d.perAppBypassMode),
            perAppPackages = prefs.getStringSet("per_app_set", null) ?: d.perAppPackages,

            singBoxMuxEnabled = prefs.getBoolean("sb_mux", d.singBoxMuxEnabled),
            singBoxMuxProtocol = prefs.enum("sb_mux_protocol", d.singBoxMuxProtocol),
            singBoxMuxMaxConnections = prefs.getInt("sb_mux_connections", d.singBoxMuxMaxConnections),
            singBoxMuxPadding = prefs.getBoolean("sb_mux_padding", d.singBoxMuxPadding),
            singBoxBrutalEnabled = prefs.getBoolean("sb_brutal", d.singBoxBrutalEnabled),
            singBoxBrutalUpMbps = prefs.getInt("sb_brutal_up", d.singBoxBrutalUpMbps),
            singBoxBrutalDownMbps = prefs.getInt("sb_brutal_down", d.singBoxBrutalDownMbps),
            singBoxTlsFragment = prefs.getBoolean("sb_tls_fragment", d.singBoxTlsFragment),
            singBoxTlsRecordFragment = prefs.getBoolean("sb_record_fragment", d.singBoxTlsRecordFragment),
            singBoxUtlsFingerprint = prefs.getString("sb_utls", d.singBoxUtlsFingerprint) ?: d.singBoxUtlsFingerprint,
            singBoxUdpOverTcp = prefs.getBoolean("sb_uot", d.singBoxUdpOverTcp),
            singBoxTunStack = prefs.enum("sb_stack", d.singBoxTunStack),
            singBoxStrictRoute = prefs.getBoolean("sb_strict_route", d.singBoxStrictRoute),
            singBoxStoreCache = prefs.getBoolean("sb_cache", d.singBoxStoreCache),
            singBoxNtpEnabled = prefs.getBoolean("sb_ntp", d.singBoxNtpEnabled),
            singBoxNtpServer = prefs.getString("sb_ntp_server", d.singBoxNtpServer) ?: d.singBoxNtpServer,
            muxEnabled = prefs.getBoolean("mux", d.muxEnabled),
            muxConcurrency = prefs.getInt("mux_concurrency", d.muxConcurrency),
            muxXudpConcurrency = prefs.getInt("mux_xudp_concurrency", d.muxXudpConcurrency),
            muxXudpQuic = prefs.enum("mux_xudp_quic", d.muxXudpQuic),

            fragmentEnabled = prefs.getBoolean("fragment", d.fragmentEnabled),
            fragmentPackets = prefs.enum("fragment_packets", d.fragmentPackets),
            fragmentLength = prefs.str("fragment_length", d.fragmentLength),
            fragmentInterval = prefs.str("fragment_interval", d.fragmentInterval),
            fragmentMaxSplit = prefs.getInt("fragment_maxsplit", d.fragmentMaxSplit),

            autoSelectCheckSeconds = prefs.getInt("auto_check_seconds", d.autoSelectCheckSeconds),
            autoSelectSweepMinutes = prefs.getInt("auto_sweep_minutes", d.autoSelectSweepMinutes),
            autoSelectSwitchMargin = prefs.getInt("auto_switch_margin", d.autoSelectSwitchMargin),
            autoSelectRetry = prefs.getBoolean("auto_retry", d.autoSelectRetry),
            autoSelectExcludedCountries = prefs.getString("auto_excluded_countries", null)
                ?.split(',')?.map { it.trim().uppercase() }?.filter { it.length == 2 }
                ?: d.autoSelectExcludedCountries,

            autoConnectOnBoot = prefs.getBoolean("auto_connect_boot", d.autoConnectOnBoot),
            delayTestUrl = prefs.str("delay_url", d.delayTestUrl),
            realPingConcurrency = prefs.getInt("real_ping_concurrency", d.realPingConcurrency),
            ipApiUrl = prefs.str("ip_api", d.ipApiUrl),
            useRealDelayForTests = prefs.getBoolean("real_delay", d.useRealDelayForTests),

            lastUpdateCheckMs = prefs.getLong("last_update_check", d.lastUpdateCheckMs),
            dismissedUpdateVersion = prefs.str("dismissed_update_version", d.dismissedUpdateVersion),
            dismissedUpdateAtMs = prefs.getLong("dismissed_update_at", d.dismissedUpdateAtMs),
            successfulConnections = prefs.getInt("successful_connections", d.successfulConnections),
            ratePromptLastShownMs = prefs.getLong("rate_prompt_last", d.ratePromptLastShownMs),
            rateNeverAsk = prefs.getBoolean("rate_never_ask", d.rateNeverAsk),

            geoFilesSource = prefs.enum("geo_source", d.geoFilesSource),
            geoSourceMatched = prefs.getBoolean("geo_source_matched", d.geoSourceMatched),

            autoUpdateSubscriptions = prefs.getBoolean("auto_sub", d.autoUpdateSubscriptions),
            subscriptionUpdateIntervalHours = prefs.getInt("sub_interval", d.subscriptionUpdateIntervalHours),
            autoTestAfterUpdate = prefs.getBoolean("auto_test_after_update", d.autoTestAfterUpdate),
            autoRemoveInvalidAfterTest = prefs.getBoolean("auto_remove_invalid", d.autoRemoveInvalidAfterTest),
            autoSortAfterTest = prefs.getBoolean("auto_sort_after_test", d.autoSortAfterTest),

            dnsGlobalResolverEnabled = prefs.getBoolean("dns_override", d.dnsGlobalResolverEnabled),
            dnsGlobalResolvers = prefs.str("dns_override_list", d.dnsGlobalResolvers),
            dnsPoolEnabled = prefs.getBoolean("dns_pool", d.dnsPoolEnabled),
            dnsPoolText = prefs.str("dns_pool_text", d.dnsPoolText),
            dnsPoolFullVerification = prefs.getBoolean("dns_pool_verify", d.dnsPoolFullVerification),
            remoteDnsMode = prefs.str("remote_dns_mode", d.remoteDnsMode),
            remoteDnsPrimary = prefs.str("remote_dns_primary", d.remoteDnsPrimary),
            remoteDnsFallback = prefs.str("remote_dns_fallback", d.remoteDnsFallback),
            dnsWorkerMode = prefs.str("dns_worker_mode", d.dnsWorkerMode),
            preventDnsFallback = prefs.getBoolean("prevent_dns_fallback", d.preventDnsFallback),

            torBridgesMode = prefs.str("tor_bridges_mode", d.torBridgesMode),
            torBridgeTransport = prefs.str("tor_bridge_transport", d.torBridgeTransport),
            torOwnBridges = prefs.str("tor_own_bridges", d.torOwnBridges),
            torEntryNodes = prefs.str("tor_entry", d.torEntryNodes),
            torExitNodes = prefs.str("tor_exit", d.torExitNodes),
            torExcludeNodes = prefs.str("tor_exclude", d.torExcludeNodes),
            torExcludeExitNodes = prefs.str("tor_exclude_exit", d.torExcludeExitNodes),
            torStrictNodes = prefs.getBoolean("tor_strict", d.torStrictNodes),
            torVirtualAddrNetwork = prefs.str("tor_vaddr", d.torVirtualAddrNetwork),
            torHardwareAccel = prefs.getBoolean("tor_hwaccel", d.torHardwareAccel),
            torAvoidDiskWrites = prefs.getBoolean("tor_avoiddisk", d.torAvoidDiskWrites),
            torConnectionPadding = prefs.getBoolean("tor_padding", d.torConnectionPadding),
            torReducedConnectionPadding = prefs.getBoolean("tor_reduced_padding", d.torReducedConnectionPadding),
            torFascistFirewall = prefs.getBoolean("tor_fascist", d.torFascistFirewall),
            torNewCircuitPeriod = prefs.getInt("tor_new_circuit", d.torNewCircuitPeriod),
            torMaxCircuitDirtiness = prefs.getInt("tor_max_dirty", d.torMaxCircuitDirtiness),
            torDormantClientTimeout = prefs.getInt("tor_dormant", d.torDormantClientTimeout),
            torEnforceDistinctSubnets = prefs.getBoolean("tor_distinct", d.torEnforceDistinctSubnets),
            torTrackHostExits = prefs.getBoolean("tor_track_host", d.torTrackHostExits),
            torClientUseIPv4 = prefs.getBoolean("tor_ipv4", d.torClientUseIPv4),
            torClientUseIPv6 = prefs.getBoolean("tor_ipv6", d.torClientUseIPv6),
            torIsolateUid = prefs.getBoolean("tor_iso_uid", d.torIsolateUid),
            torIsolateDestAddr = prefs.getBoolean("tor_iso_addr", d.torIsolateDestAddr),
            torIsolateDestPort = prefs.getBoolean("tor_iso_port", d.torIsolateDestPort),
            torSnowflakeRendezvous = prefs.str("tor_rendezvous", d.torSnowflakeRendezvous),
            torSnowflakeStun = prefs.str("tor_stun", d.torSnowflakeStun),
            torEnabledBridges = prefs.str("tor_enabled_bridges", d.torEnabledBridges),

            sshCipher = prefs.str("ssh_cipher", d.sshCipher),
            sshCompression = prefs.getBoolean("ssh_compression", d.sshCompression),
            sshMaxChannels = prefs.getInt("ssh_max_channels", d.sshMaxChannels),

            killSwitch = prefs.getBoolean("kill_switch", d.killSwitch),
            blockScreenshots = prefs.getBoolean("block_screenshots", d.blockScreenshots),
            blockScreenshotsWholeApp = prefs.getBoolean("block_screenshots_whole_app", d.blockScreenshotsWholeApp),

            glass = prefs.getString("glass_prefs", null)
                ?.let { runCatching { prefsJson.decodeFromString(GlassPrefs.serializer(), it) }.getOrNull() }
                ?: d.glass,
            detectServerLocation = prefs.getBoolean("detect_server_location", d.detectServerLocation),
            autoGeolocation = prefs.getBoolean("auto_geolocation", d.autoGeolocation),
            localProxyAuth = prefs.getBoolean("local_proxy_auth", d.localProxyAuth),
            localProxyUsername = prefs.str("local_proxy_username", d.localProxyUsername),
            localProxyPassword = readSealedSecret("local_proxy_password"),
            reconnectOnNetworkChange = prefs.getBoolean("reconnect_on_network_change", d.reconnectOnNetworkChange),

        )
    }


    /**
     * A proxy password from preferences, opened from its sealed
     * at-rest form ([AtRestSecret]: Android Keystore `ks2:` bound
     * to this settings key). A value stored by an older build in
     * plain text, `ks1:` or legacy `zsx:` form is migrated on
     * read: it is rewritten sealed immediately, but only after
     * the sealed form round-trips to the same password, so
     * migration can never lose the credential; a seal failure is
     * reported (SealAlerts + log) and the original value stays
     * for the next attempt — never a silent weaker rewrite. An
     * unreadable sealed value (restored prefs from another
     * device, dropped Keystore key) opens as blank and is
     * reported; the proxy-only pair is then regenerated on next
     * start and the LAN pair on next sharing enable, instead of
     * silently running open.
     */
    private fun readSealedSecret(key: String): String {
        val raw = prefs.getString(key, null) ?: return ""
        if (raw.isEmpty()) return ""
        val context = "settings:$key"
        val opened = AtRestSecret.open(raw, context)
        if (opened.isNotEmpty() && !AtRestSecret.isCurrent(raw)) {
            try {
                val sealed = AtRestSecret.sealRaw(opened, context)
                if (!prefs.edit().putString(key, sealed).commit()) {
                    dev.vexa.vpn.core.AppLog.w(
                        "SettingsRepository",
                        "sealed $key verified but prefs write failed; legacy value kept",
                    )
                }
            } catch (e: dev.vexa.vpn.crypto.SealException) {
                dev.vexa.vpn.core.AppLog.e(
                    "SettingsRepository", "could not migrate $key to sealed storage", e,
                )
            }
        }
        return opened
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        // appDesign can only be Glass (single-entry enum), including
        // after a backup restore naming a removed design.
        // Setup done is one-way: a backup restore from before the
        // flag existed must not bring the mandatory popup back.
        val transformed = transform(_settings.value)
        val next = transformed.copy(
            appDesign = AppDesign.Glass,
            dohSetupDone = transformed.dohSetupDone || _settings.value.dohSetupDone,
        )
        dev.vexa.vpn.domain.model.DohRoutingState.update(
            dev.vexa.vpn.domain.model.DohRouting(cores = next.dohRouteCores),
            overAether = next.aetherRouting().tor,
        )
        dev.vexa.vpn.domain.model.AetherRoutingState.update(next.aetherRouting())
        _settings.value = next
        persist(next)
    }

    private fun persist(s: AppSettings) {
        // Seal both proxy passwords before touching prefs: if the
        // Keystore seal fails, nothing is persisted at all (the
        // previous settings stay intact) and the failure is
        // surfaced — never a plaintext/obfuscated password write.
        val sealedSocksPassword: String
        val sealedLocalProxyPassword: String
        try {
            sealedSocksPassword =
                if (s.socksPassword.isBlank()) "" else AtRestSecret.sealRaw(s.socksPassword, "settings:socks_password")
            sealedLocalProxyPassword =
                if (s.localProxyPassword.isBlank()) "" else AtRestSecret.sealRaw(s.localProxyPassword, "settings:local_proxy_password")
        } catch (e: dev.vexa.vpn.crypto.SealException) {
            dev.vexa.vpn.core.AppLog.e(
                "SettingsRepository", "could not seal proxy password; settings not persisted", e,
            )
            return
        }
        prefs.edit().apply {
            putString("theme_mode", s.themeMode.name)
            putBoolean("dynamic_color", s.dynamicColor)
            putInt("accent_color", s.accentColor)
            putString("color_style", s.colorStyle.name)
            putString("color_contrast", s.colorContrast.name)
            // Removed-design keys stay deleted (see read()).
            remove("app_design")
            remove("bento_prefs")
            remove("noir_prefs")
            putBoolean("amoled_black", s.amoledBlack)
            putString("language", s.language.name)
            putArgb("custom_color_download", s.customDownloadColor)
            putArgb("custom_color_upload", s.customUploadColor)
            putArgb("custom_color_download_tile", s.customDownloadTileColor)
            putArgb("custom_color_upload_tile", s.customUploadTileColor)
            putArgb("custom_color_connect", s.customConnectColor)
            putArgb("custom_color_connected", s.customConnectedColor)
            putArgb("custom_color_tap_hint", s.customTapHintColor)
            putArgb("custom_color_server_card", s.customServerCardColor)
            putArgb("custom_color_server_active", s.customServerActiveColor)
            putArgb("custom_color_config_card", s.customConfigCardColor)
            putArgb("custom_color_config_card_text", s.customConfigCardTextColor)
            putString("connect_button_style", s.connectButtonStyle.name)
            putString("nav_bar_style", s.navBarStyle.name)
            putString("nav_tabs", s.navTabs)
            putString("region_code", s.regionCode)
            putString("theme_profile_id", s.themeProfileId)
            putString("card_corner_style", s.cardCornerStyle.name)
            putString("list_density", s.listDensity.name)
            putString("ui_font_scale", s.uiFontScale.name)
            putString("ui_font", s.uiFont.name)
            putFloat("ui_scale", s.uiScale)
            putBoolean("show_server_ping", s.showServerPing)
            putBoolean("show_server_usage", s.showServerUsage)
            putBoolean("monospace_address", s.monospaceAddress)
            putBoolean("speed_notif", s.speedInNotification)
            putBoolean("live_notif", s.liveNotification)
            putString("notif_chip", s.notifChip.name)
            putString("notif_style", s.notifStyle.name)
            putInt("onboarding_version", s.onboardingVersion)
            putBoolean("doh_setup_done", s.dohSetupDone)
            putBoolean("doh_route_cores", s.dohRouteCores)
            putBoolean("route_over_aether", s.routeOverAether)
            putBoolOrRemove("aether_route_subscriptions", s.aetherRouteSubscriptions)
            putBoolOrRemove("aether_route_windscribe", s.aetherRouteWindscribe)
            putBoolOrRemove("aether_route_proton", s.aetherRouteProton)
            putBoolOrRemove("aether_route_firefox", s.aetherRouteFirefox)
            putBoolOrRemove("aether_route_psiphon", s.aetherRoutePsiphon)
            putBoolOrRemove("aether_route_tor", s.aetherRouteTor)
            // Amnezia over-Aether section removed in v28: clear
            // any stored flag so it can never chain again.
            remove("aether_route_amnezia")
            // Geph Over Aether switch removed in 2.0.3 (direct
            // only, labelled as such): clear any stored flag.
            remove("aether_route_geph")
            putString("screen_transition", s.screenTransition.name)
            putBoolean("confirm_remove", s.confirmRemove)
            putBoolean("home_after_select", s.homeAfterSelect)
            putBoolean("traffic_tiles", s.showTrafficTiles)
            putBoolean("traffic_tiles_top", s.trafficTilesAboveHero)
            putString("traffic_tile_size", s.trafficTileSize.name)
            putString("traffic_card_style", s.trafficCardStyle.name)
            putBoolean("double_column", s.doubleColumnDisplay)
            putBoolean("group_all", s.groupAllDisplay)
            putBoolean("reduce_motion", s.reduceMotion)
            putBoolean("speed_fab_at_end", s.speedFabAtEnd)
            putFloat("speed_fab_y", s.speedFabY)
            putString("checked_origin_code", s.verifiedOriginCode)
            putString("checked_origin_label", s.verifiedOriginLabel)

            remove("real_origin_code")
            remove("real_origin_label")

            putString("run_mode", s.runMode.name)

            putBoolean("ipv6", s.enableIpv6)
            putBoolean("prefer_ipv6", s.preferIpv6)
            putBoolean("use_system_ca", s.useSystemCa)
            putBoolean("local_dns", s.localDnsEnabled)
            putBoolean("fake_dns", s.fakeDnsEnabled)
            putString("vpn_dns", s.vpnDns)
            putBoolean("append_http_proxy", s.appendHttpProxy)
            putString("vpn_bypass_lan", s.vpnBypassLan.name)
            putString("vpn_iface_addr", s.vpnInterfaceAddress.name)
            putInt("vpn_mtu", s.vpnMtu)
            putBoolean("use_zeptun", s.useZepTun)
            putString("hev_log_level", s.hevTunLogLevel.name)
            putString("hev_rw_timeout", s.hevTunRwTimeout)

            putBoolean("sniffing", s.sniffingEnabled)
            putBoolean("route_only", s.routeOnly)
            putBoolean("enable_local_proxy", s.enableLocalProxy)
            putBoolean("proxy_sharing", s.proxySharing)
            putBoolean("dynamic_socks_port", s.dynamicSocksPort)
            putInt("socks_port", s.socksPort)
            putInt("local_proxy_port", s.localProxyPort)
            putString("socks_username", s.socksUsername)
            putString("socks_password", sealedSocksPassword)
            putBoolean("lan_share_auth", s.lanShareAuth)
            putBoolean("socks_udp", s.socksEnableUdp)
            putString("remote_dns", s.remoteDns)
            putString("direct_dns", s.directDns)
            putString("dns_hosts", s.dnsHosts)
            putString("log_level", s.logLevel.name)
            putString("outbound_resolve", s.outboundDomainResolve.name)

            putString("domain_strategy", s.domainStrategy.name)
            putString("routing_mode", s.routingMode.name)
            putBoolean("block_ads", s.blockAds)
            putString("custom_proxy_rules", s.customProxyRules)
            putString("custom_direct_rules", s.customDirectRules)
            putString("custom_block_rules", s.customBlockRules)
            putString("rulesets", json.encodeToString(RULESETS, s.rulesets))
            putBoolean("routing_migrated", s.routingMigrated)
            putBoolean("routing_seeded", s.routingSeeded)

            putBoolean("per_app", s.perAppProxyEnabled)
            putBoolean("per_app_bypass", s.perAppBypassMode)
            putStringSet("per_app_set", s.perAppPackages)

            putBoolean("sb_mux", s.singBoxMuxEnabled)
            putString("sb_mux_protocol", s.singBoxMuxProtocol.name)
            putInt("sb_mux_connections", s.singBoxMuxMaxConnections)
            putBoolean("sb_mux_padding", s.singBoxMuxPadding)
            putBoolean("sb_brutal", s.singBoxBrutalEnabled)
            putInt("sb_brutal_up", s.singBoxBrutalUpMbps)
            putInt("sb_brutal_down", s.singBoxBrutalDownMbps)
            putBoolean("sb_tls_fragment", s.singBoxTlsFragment)
            putBoolean("sb_record_fragment", s.singBoxTlsRecordFragment)
            putString("sb_utls", s.singBoxUtlsFingerprint)
            putBoolean("sb_uot", s.singBoxUdpOverTcp)
            putString("sb_stack", s.singBoxTunStack.name)
            putBoolean("sb_strict_route", s.singBoxStrictRoute)
            putBoolean("sb_cache", s.singBoxStoreCache)
            putBoolean("sb_ntp", s.singBoxNtpEnabled)
            putString("sb_ntp_server", s.singBoxNtpServer)
            putBoolean("mux", s.muxEnabled)
            putInt("mux_concurrency", s.muxConcurrency)
            putInt("mux_xudp_concurrency", s.muxXudpConcurrency)
            putString("mux_xudp_quic", s.muxXudpQuic.name)

            putBoolean("fragment", s.fragmentEnabled)
            putString("fragment_packets", s.fragmentPackets.name)
            putString("fragment_length", s.fragmentLength)
            putString("fragment_interval", s.fragmentInterval)
            putInt("fragment_maxsplit", s.fragmentMaxSplit)

            putInt("auto_check_seconds", s.autoSelectCheckSeconds)
            putInt("auto_sweep_minutes", s.autoSelectSweepMinutes)
            putInt("auto_switch_margin", s.autoSelectSwitchMargin)
            putBoolean("auto_retry", s.autoSelectRetry)
            putString("auto_excluded_countries", s.autoSelectExcludedCountries.joinToString(","))

            putBoolean("auto_connect_boot", s.autoConnectOnBoot)
            putString("delay_url", s.delayTestUrl)
            putInt("real_ping_concurrency", s.realPingConcurrency)
            putString("ip_api", s.ipApiUrl)
            putBoolean("real_delay", s.useRealDelayForTests)

            putLong("last_update_check", s.lastUpdateCheckMs)
            putString("dismissed_update_version", s.dismissedUpdateVersion)
            putLong("dismissed_update_at", s.dismissedUpdateAtMs)
            putInt("successful_connections", s.successfulConnections)
            putLong("rate_prompt_last", s.ratePromptLastShownMs)
            putBoolean("rate_never_ask", s.rateNeverAsk)

            putString("geo_source", s.geoFilesSource.name)
            putBoolean("geo_source_matched", s.geoSourceMatched)

            putBoolean("auto_sub", s.autoUpdateSubscriptions)
            putInt("sub_interval", s.subscriptionUpdateIntervalHours)
            putBoolean("auto_test_after_update", s.autoTestAfterUpdate)
            putBoolean("auto_remove_invalid", s.autoRemoveInvalidAfterTest)
            putBoolean("auto_sort_after_test", s.autoSortAfterTest)

            putBoolean("dns_override", s.dnsGlobalResolverEnabled)
            putString("dns_override_list", s.dnsGlobalResolvers)
            putBoolean("dns_pool", s.dnsPoolEnabled)
            putString("dns_pool_text", s.dnsPoolText)
            putBoolean("dns_pool_verify", s.dnsPoolFullVerification)
            putString("remote_dns_mode", s.remoteDnsMode)
            putString("remote_dns_primary", s.remoteDnsPrimary)
            putString("remote_dns_fallback", s.remoteDnsFallback)
            putString("dns_worker_mode", s.dnsWorkerMode)
            putBoolean("prevent_dns_fallback", s.preventDnsFallback)

            putString("tor_bridges_mode", s.torBridgesMode)
            putString("tor_bridge_transport", s.torBridgeTransport)
            putString("tor_own_bridges", s.torOwnBridges)
            putString("tor_entry", s.torEntryNodes)
            putString("tor_exit", s.torExitNodes)
            putString("tor_exclude", s.torExcludeNodes)
            putString("tor_exclude_exit", s.torExcludeExitNodes)
            putBoolean("tor_strict", s.torStrictNodes)
            putString("tor_vaddr", s.torVirtualAddrNetwork)
            putBoolean("tor_hwaccel", s.torHardwareAccel)
            putBoolean("tor_avoiddisk", s.torAvoidDiskWrites)
            putBoolean("tor_padding", s.torConnectionPadding)
            putBoolean("tor_reduced_padding", s.torReducedConnectionPadding)
            putBoolean("tor_fascist", s.torFascistFirewall)
            putInt("tor_new_circuit", s.torNewCircuitPeriod)
            putInt("tor_max_dirty", s.torMaxCircuitDirtiness)
            putInt("tor_dormant", s.torDormantClientTimeout)
            putBoolean("tor_distinct", s.torEnforceDistinctSubnets)
            putBoolean("tor_track_host", s.torTrackHostExits)
            putBoolean("tor_ipv4", s.torClientUseIPv4)
            putBoolean("tor_ipv6", s.torClientUseIPv6)
            putBoolean("tor_iso_uid", s.torIsolateUid)
            putBoolean("tor_iso_addr", s.torIsolateDestAddr)
            putBoolean("tor_iso_port", s.torIsolateDestPort)
            putString("tor_rendezvous", s.torSnowflakeRendezvous)
            putString("tor_stun", s.torSnowflakeStun)
            putString("tor_enabled_bridges", s.torEnabledBridges)

            putString("ssh_cipher", s.sshCipher)
            putBoolean("ssh_compression", s.sshCompression)
            putInt("ssh_max_channels", s.sshMaxChannels)

            putBoolean("kill_switch", s.killSwitch)
            putBoolean("block_screenshots", s.blockScreenshots)
            putBoolean("block_screenshots_whole_app", s.blockScreenshotsWholeApp)

            putString("glass_prefs", prefsJson.encodeToString(GlassPrefs.serializer(), s.glass))
            putBoolean("detect_server_location", s.detectServerLocation)
            putBoolean("auto_geolocation", s.autoGeolocation)
            putBoolean("local_proxy_auth", s.localProxyAuth)
            putString("local_proxy_username", s.localProxyUsername)
            putString("local_proxy_password", sealedLocalProxyPassword)
            putBoolean("reconnect_on_network_change", s.reconnectOnNetworkChange)
        }.apply()
    }

    private fun SharedPreferences.str(key: String, fallback: String): String =
        getString(key, null) ?: fallback

    /** Stored boolean, or null when the key was never written. */
    private fun SharedPreferences.boolOrNull(key: String): Boolean? =
        if (contains(key)) getBoolean(key, false) else null

    private fun SharedPreferences.Editor.putBoolOrRemove(key: String, value: Boolean?) {
        if (value == null) remove(key) else putBoolean(key, value)
    }

    private fun SharedPreferences.rulesets(key: String, fallback: List<RulesetItem>): List<RulesetItem> {
        val raw = getString(key, null) ?: return fallback
        return runCatching { json.decodeFromString(RULESETS, raw) }.getOrDefault(fallback)
    }

    private fun SharedPreferences.argb(key: String): Long? =
        getLong(key, -1L).takeIf { it >= 0L }

    private fun SharedPreferences.Editor.putArgb(key: String, value: Long?) {
        putLong(key, value ?: -1L)
    }

    private inline fun <reified T : Enum<T>> SharedPreferences.enum(key: String, fallback: T): T {
        val name = getString(key, null) ?: return fallback
        return runCatching { enumValueOf<T>(name) }.getOrDefault(fallback)
    }

    companion object {
        private const val PREFS_NAME = "vexa_settings"
        private const val KEY_ROUTING_DEFAULTS_MIGRATED = "routing_defaults_migrated"
        private const val KEY_LEAK_SAFE_DNS = "leak_safe_dns_migrated"
        private const val KEY_LEGACY_DESIGN_INTRO = "bento_design_intro"
        private const val KEY_HEV_DEFAULT = "hev_default_tun"
        private const val LEGACY_RENDEZVOUS = "amp"
        private const val LEGACY_DIRECT_DNS = "223.5.5.5"

        private val json = Json { ignoreUnknownKeys = true }
        private val prefsJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
        private val RULESETS = ListSerializer(RulesetItem.serializer())

        /** For windows outside MainActivity (QR scanner) that must
         *  apply FLAG_SECURE before any settings flow exists. */
        fun readBlockScreenshots(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean("block_screenshots", true)

        fun readLanguageTag(context: Context): String? {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val name = prefs.getString("language", null) ?: return null
            return runCatching { AppLanguage.valueOf(name).tag }.getOrNull()
        }
    }
}
