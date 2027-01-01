package dev.vexa.vpn.di

import android.content.Context
import dev.vexa.vpn.BuildConfig
import dev.vexa.vpn.core.CoreProbe
import dev.vexa.vpn.core.LogcatTail
import dev.vexa.vpn.core.VpnManager
import dev.vexa.vpn.core.XrayController
import dev.vexa.vpn.data.assets.GeoAssetsRepository
import dev.vexa.vpn.data.config.ConfigRepository
import dev.vexa.vpn.data.settings.SettingsRepository
import dev.vexa.vpn.domain.model.ConnectionState
import dev.vexa.vpn.platform.AndroidKeyValueStore
import dev.vexa.vpn.platform.AppInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AppContainer(context: Context) {
    val settingsRepository: SettingsRepository = SettingsRepository(context)
    val configRepository: ConfigRepository = ConfigRepository(AndroidKeyValueStore(context, "vexa_configs"))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        dev.vexa.vpn.core.SshHostKeys.attach(AndroidKeyValueStore(context, "vexa_ssh_keys"))

        AppInfo.versionName = BuildConfig.VERSION_NAME

        dev.vexa.vpn.data.net.AndroidMtuProbe.install(context)

        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
        VpnManager.deviceVpnProbe = { connectivity != null && anyVpnNetwork(connectivity) }
        CoreProbe.measureDelay = { url -> XrayController.measureDelay(url) }
        CoreProbe.measureDelayDetailed = { url -> XrayController.measureDelayDetailed(url) }
        CoreProbe.measureOutboundDelay = { cfg, url, timeoutMs, attempts ->
            // Temporary Xray process probe; -1 when the core is not
            // installed (never probe the server direct instead).
            dev.vexa.vpn.core.XrayController
                .measureOutboundDelay(cfg, url, timeoutMs, attempts)
        }
        dev.vexa.vpn.data.net.PingService.probeOptions = {
            dev.vexa.vpn.domain.config.XrayJsonBuilder.BuildOptions(useSystemCa = settingsRepository.settings.value.useSystemCa)
        }
        // Over-Aether ping probes and over-Aether section fetches
        // run their own short-lived Aether carrier: a free local
        // port (never the running tunnel's) and its own config
        // file, so it cannot disturb a live connection. Null on
        // unsupported devices or when the carrier never comes up;
        // callers then fail instead of going direct.
        val appContext = context.applicationContext
        val aetherCarrierStarter:
            suspend (dev.vexa.vpn.domain.config.AetherProfile) ->
                dev.vexa.vpn.core.AetherCarrier.Handle? = { settings ->
            if (!dev.vexa.vpn.core.AetherController.isSupported(appContext)) {
                null
            } else {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    val controller = dev.vexa.vpn.core.AetherController(appContext)
                    // Ephemeral, like the tunnel path: this
                    // temporary carrier is a working proxy.
                    val port = dev.vexa.vpn.core.LocalPortPicker.pickRandom()
                    val configDir = java.io.File(appContext.cacheDir, "aether-ping")
                    // Reuse the main connection's saved Aether state
                    // (filesDir/aether, incl. its WARP registration):
                    // a fresh config here would force a new WARP
                    // registration on every ping, which fails on a
                    // filtered network. The copy keeps the ping carrier
                    // from writing into the live tunnel's own config,
                    // and the MASQUE identity lands under the name
                    // Aether derives from the ping config name
                    // (aether-<port>-masque.toml) instead of being
                    // re-provisioned on every ping.
                    val configPath = dev.vexa.vpn.core.AetherPingFiles.prepare(
                        configDir = configDir,
                        savedDir = java.io.File(appContext.filesDir, "aether"),
                        port = port,
                        nowMs = System.currentTimeMillis(),
                    ).absolutePath
                    val arguments = dev.vexa.vpn.domain.config.AetherCommand.build(
                        settings, port, configPath,
                    )
                    val ready = runCatching {
                        controller.start(arguments) &&
                            controller.awaitReady(port, settings.readyBudgetMs)
                    }.getOrDefault(false)
                    if (ready && kotlinx.coroutines.currentCoroutineContext().isActive) {
                        dev.vexa.vpn.core.AetherCarrier.Handle(port) {
                            controller.stop()
                        }
                    } else {
                        // Failed to come up, or the caller was
                        // cancelled while it was starting: never
                        // leave the carrier process behind.
                        runCatching { controller.stop() }
                        null
                    }
                }
            }
        }
        dev.vexa.vpn.core.AetherCarrier.starter = aetherCarrierStarter
        dev.vexa.vpn.data.net.PingService.aetherCarrierStarter = { settings ->
            aetherCarrierStarter(settings)?.let { handle ->
                dev.vexa.vpn.data.net.PingService.CarrierHandle(handle.port) {
                    handle.close()
                }
            }
        }
        // Fetch carriers run the user's own Aether profile when
        // one exists, like the connection path's carrier choice.
        dev.vexa.vpn.core.AetherCarrier.profileProvider = {
            configRepository.aetherProfiles().firstOrNull()?.aetherSettings()
                ?: dev.vexa.vpn.core.AetherCarrier.defaultProfile()
        }

        // Rakhsh real-delay ping: start the embedded core on the
        // profile's route (promoted to primary, like a connection),
        // prove traffic through its SOCKS front, then measure the
        // delay URL through it — the mosi VPN route test. The core
        // is a singleton, so PingCoordinator runs routes one at a
        // time; when Rakhsh is the live connection its own SOCKS
        // front is measured instead of starting a second core.
        dev.vexa.vpn.data.net.PingService.rakhshProbe = { profile, url ->
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                val meta = dev.vexa.vpn.data.config.RakhshMeta.parse(profile.note)
                val livePort = VpnManager.activeSocksPort
                    ?.takeIf { VpnManager.activeKind.value == "rakhsh" }
                when {
                    meta == null -> -1L
                    livePort != null ->
                        dev.vexa.vpn.data.net.PingService.socksHttpDelay(url, livePort)
                    !dev.vexa.vpn.core.RakhshNativeBridge.isSupported(appContext) -> -1L
                    else -> {
                        val port = dev.vexa.vpn.core.LocalPortPicker.pickRandom()
                        val dir = java.io.File(appContext.cacheDir, "rakhsh-ping").apply { mkdirs() }
                        val file = java.io.File(dir, "entry-$port.toml")
                        var started = false
                        try {
                            val effective =
                                dev.vexa.vpn.data.config.RakhshToml.rewriteListenPort(
                                    dev.vexa.vpn.data.config.RakhshToml.promote(
                                        meta.toml, meta.route,
                                    ),
                                    port,
                                )
                            file.writeText(effective, Charsets.UTF_8)
                            file.setReadable(false, false); file.setReadable(true, true)
                            file.setWritable(false, false); file.setWritable(true, true)
                            started = dev.vexa.vpn.core.RakhshNativeBridge
                                .start(appContext, file.absolutePath) == 0
                            if (!started) {
                                -1L
                            } else {
                                // Wait for the SOCKS front to accept,
                                // prove the lane carries traffic
                                // (discarded), then measure.
                                val deadline = System.currentTimeMillis() + 20_000
                                var ready = false
                                while (!ready && System.currentTimeMillis() < deadline) {
                                    val accepting = runCatching {
                                        java.net.Socket().use {
                                            it.connect(
                                                java.net.InetSocketAddress("127.0.0.1", port), 300,
                                            )
                                        }
                                    }.isSuccess
                                    if (accepting &&
                                        dev.vexa.vpn.core.TunnelReadiness.verify(
                                            port, timeoutMs = 6_000,
                                        )
                                    ) {
                                        ready = true
                                    } else {
                                        runCatching { Thread.sleep(500) }
                                    }
                                }
                                if (!ready) {
                                    -1L
                                } else {
                                    // Two GETs, minimum — Xray's method,
                                    // so a Rakhsh route is not judged by
                                    // one cold SOCKS+TLS attempt.
                                    dev.vexa.vpn.data.net.PingService
                                        .socksHttpDelay(url, port)
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            -1L
                        } finally {
                            if (started) {
                                runCatching {
                                    dev.vexa.vpn.core.RakhshNativeBridge.stop()
                                }
                            }
                            runCatching { file.delete() }
                        }
                    }
                }
            }
        }

        // Firefox real-delay ping: one Guardian ProxyPass for the
        // whole batch, then each edge gets a short-lived CONNECT
        // bridge on a free loopback port and the delay URL is
        // measured through it (best of two, like every engine).
        // Edges run a few at a time so 34 servers do not serialize
        // behind one bridge, and never on the live tunnel's port.
        // Over Aether the pass fetch and every edge dial go through
        // the carrier SOCKS (two at a time, like other carrier
        // probes), never direct.
        dev.vexa.vpn.data.net.PingService.firefoxProbeBatch = { profiles, url, carrierPort, report ->
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                val bySub = profiles.groupBy { it.subscriptionId }
                for ((subId, batch) in bySub) {
                    val auth = configRepository.storedFirefoxAuth(subId.ifBlank { null })
                    if (auth == null) {
                        batch.forEach { report(it.id, -1) }
                        continue
                    }
                    val pass = try {
                        val (updated, token) =
                            dev.vexa.vpn.domain.config.FirefoxApi().passFor(auth, carrierPort)
                        configRepository.saveFirefoxAuth(subId.ifBlank { null }, updated)
                        token
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                    if (pass == null) {
                        batch.forEach { report(it.id, -1) }
                        continue
                    }
                    val permits = kotlinx.coroutines.sync.Semaphore(if (carrierPort != null) 2 else 4)
                    kotlinx.coroutines.coroutineScope<Unit> {
                        batch.map { profile ->
                            async(Dispatchers.IO) {
                                permits.acquire()
                                try {
                                    val settings = profile.firefoxSettings()
                                    if (settings == null || !settings.isValid) {
                                        report(profile.id, -1)
                                    } else {
                                        val port = dev.vexa.vpn.core.LocalPortPicker.pickRandom()
                                        // Fresh token per probe bridge;
                                        // registered so the delay GET
                                        // presents it to this port.
                                        val probeAuth = dev.vexa.vpn.domain.config
                                            .InternalSocketAuth.fresh()
                                        dev.vexa.vpn.domain.config.InternalSocketAuth
                                            .registerPort(port, probeAuth)
                                        val controller = dev.vexa.vpn.core.FirefoxController(
                                            appContext,
                                            settings,
                                            auth,
                                            protect = { true },
                                            onAuthUpdated = {
                                                configRepository.saveFirefoxAuth(
                                                    subId.ifBlank { null }, it,
                                                )
                                            },
                                            sharedPass = pass,
                                            upstreamSocksPort = carrierPort,
                                            localAuth = probeAuth,
                                        )
                                        try {
                                            val ms = if (controller.start(port)) {
                                                dev.vexa.vpn.data.net.PingService
                                                    .socksHttpDelay(url, port)
                                            } else {
                                                -1L
                                            }
                                            report(profile.id, if (ms > 0) ms.toInt() else -1)
                                        } finally {
                                            runCatching { controller.stop() }
                                            dev.vexa.vpn.domain.config.InternalSocketAuth
                                                .unregisterPort(port)
                                        }
                                    }
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    report(profile.id, -1)
                                } finally {
                                    permits.release()
                                }
                            }
                        }.forEach { it.await() }
                    }
                }
            }
        }

        // Auto-select now runs on the official Xray balancer +
        // observatory inside the child process. There is no live
        // member status or pinning API on that path (the fork's
        // autoSelectStatus/autoSelectPin are gone), so the UI shows
        // the session without a selected member and no pin buttons.
        dev.vexa.vpn.core.AutoSelect.readStatus = { null }
        dev.vexa.vpn.core.AutoSelect.pinMember = { _, _ -> false }
        dev.vexa.vpn.core.AutoSelect.networkChanged = {
            dev.vexa.vpn.core.XrayController.networkChanged()
        }
        dev.vexa.vpn.core.AutoSelect.supportsPinning = false
        // Connection feed: Xray access log (main, else front) plus
        // sing-box clash snapshots via SingBoxEngine's watcher.
        dev.vexa.vpn.core.ConnectionFeed.reader = { after ->
            dev.vexa.vpn.core.XrayController.accessRecords(after)
                ?: dev.vexa.vpn.core.FrontCore.accessRecords(after)
        }
        dev.vexa.vpn.core.ConnectionFeed.source = { active ->
            dev.vexa.vpn.core.SingBoxEngine.watchConnections(active)
        }
        TrafficAccountant(configRepository, scope)

        LogcatTail.register(scope)

        runCatching {
            val region = runCatching {
                val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
                listOfNotNull(
                    telephony?.simCountryIso,
                    telephony?.networkCountryIso,
                    android.content.res.Resources.getSystem().configuration.locales[0]?.country,
                ).map { it.trim().uppercase() }.firstOrNull { it.length == 2 }
            }.getOrNull()
            dev.vexa.vpn.domain.config.RoutingMigration
                .seedIfFresh(settingsRepository.settings.value, region)
                ?.let { seeded -> settingsRepository.update { seeded } }
            dev.vexa.vpn.domain.config.RoutingMigration
                .matchGeoSource(settingsRepository.settings.value, region)
                ?.let { matched -> settingsRepository.update { matched } }
        }

        scope.launch {
            runCatching {
                GeoAssetsRepository(context).seedBundled(context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime)
            }
            dev.vexa.vpn.data.assets.GeoAutoFetch.start(scope, GeoAssetsRepository(context), settingsRepository.settings)
        }

        scope.launch {
            combine(settingsRepository.settings, configRepository.subscriptions) { s, subs -> s to subs }
                .distinctUntilChangedBy { (s, subs) ->
                    Triple(
                        s.autoUpdateSubscriptions,
                        dev.vexa.vpn.domain.config.SubscriptionSchedule
                            .periodHours(subs, s.subscriptionUpdateIntervalHours),
                        subs.any { it.enabled },
                    )
                }
                .collect { (s, subs) ->
                    runCatching {
                        dev.vexa.vpn.core.SubscriptionUpdateScheduler.sync(context, s, subs)
                    }
                }
        }

        scope.launch {
            kotlinx.coroutines.delay(SUBSCRIPTION_FIRST_CHECK_MS)
            while (true) {
                runCatching {
                    dev.vexa.vpn.data.config.SubscriptionAutoUpdate
                        .runDue(configRepository, settingsRepository.settings.value)
                }
                kotlinx.coroutines.delay(SUBSCRIPTION_CHECK_MS)
            }
        }

        scope.launch {
            var counted = -1
            VpnManager.status.collect { s ->
                if (s.state == ConnectionState.Connected && s.sessionId != counted) {
                    counted = s.sessionId
                    settingsRepository.update { it.copy(successfulConnections = it.successfulConnections + 1) }
                    scope.launch {
                        kotlinx.coroutines.delay(SUBSCRIPTION_AFTER_CONNECT_MS)
                        runCatching {
                            dev.vexa.vpn.data.config.SubscriptionAutoUpdate
                                .runDue(configRepository, settingsRepository.settings.value)
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val SUBSCRIPTION_CHECK_MS = 15 * 60_000L
        const val SUBSCRIPTION_FIRST_CHECK_MS = 20_000L
        const val SUBSCRIPTION_AFTER_CONNECT_MS = 8_000L
    }
}

@Suppress("DEPRECATION")
private fun anyVpnNetwork(connectivity: android.net.ConnectivityManager): Boolean =
    connectivity.allNetworks.any { network ->
        connectivity.getNetworkCapabilities(network)
            ?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
    }

private class TrafficAccountant(
    private val repository: ConfigRepository,
    scope: CoroutineScope,
) {
    init {
        scope.launch {
            var session = -1
            var lastDown = 0L
            var lastUp = 0L
            var activeId: String? = null

            // Usage deltas are batched for up to FLUSH_EVERY_SECONDS
            // instead of copying the whole profile list on every 1s
            // stats tick. Totals and attribution are unchanged: the
            // batch flushes on the interval, when the credited profile
            // changes (auto-select member switch, new session), and on
            // disconnect, where it persists exactly as before. Usage
            // was already memory-only until disconnect, so batching
            // adds no new loss if the process dies mid-session; the
            // per-server usage label can lag by the batch interval.
            var pendingId: String? = null
            var pendingDown = 0L
            var pendingUp = 0L
            var pendingSinceSec = 0

            fun flush(persist: Boolean) {
                val id = pendingId
                when {
                    id != null && (pendingDown > 0 || pendingUp > 0 || persist) ->
                        repository.addUsage(id, pendingDown, pendingUp, persist)
                    persist -> activeId?.let { repository.addUsage(it, 0, 0, persist = true) }
                }
                pendingId = null
                pendingDown = 0
                pendingUp = 0
            }

            VpnManager.status.collect { s ->
                when (s.state) {
                    ConnectionState.Connected -> {
                        if (s.sessionId != session) {
                            flush(persist = false)
                            session = s.sessionId
                            lastDown = 0
                            lastUp = 0
                            activeId = repository.activeId.value
                        }

                        val autoMember = dev.vexa.vpn.core.AutoSelect.session.value
                            ?.takeIf { it.profileId == activeId }?.selectedProfileId
                        val id = autoMember ?: activeId ?: return@collect
                        val dDown = (s.totalDownload - lastDown).coerceAtLeast(0)
                        val dUp = (s.totalUpload - lastUp).coerceAtLeast(0)
                        if (dDown > 0 || dUp > 0) {
                            if (pendingId != null && pendingId != id) flush(persist = false)
                            if (pendingId == null) {
                                pendingId = id
                                pendingSinceSec = s.durationSeconds
                            }
                            pendingDown += dDown
                            pendingUp += dUp
                            lastDown = s.totalDownload
                            lastUp = s.totalUpload
                            if (s.durationSeconds - pendingSinceSec >= FLUSH_EVERY_SECONDS) {
                                flush(persist = false)
                            }
                        }
                    }
                    ConnectionState.Idle, ConnectionState.Error -> {
                        flush(persist = true)
                        activeId = null
                        session = -1
                        lastDown = 0
                        lastUp = 0
                    }
                    else -> Unit
                }
            }
        }
    }

    private companion object {
        const val FLUSH_EVERY_SECONDS = 10
    }
}
