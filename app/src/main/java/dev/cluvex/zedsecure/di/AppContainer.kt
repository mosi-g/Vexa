package dev.cluvex.zedsecure.di

import android.content.Context
import dev.cluvex.zedsecure.BuildConfig
import dev.cluvex.zedsecure.core.CoreProbe
import dev.cluvex.zedsecure.core.LogcatTail
import dev.cluvex.zedsecure.core.VpnManager
import dev.cluvex.zedsecure.core.XrayController
import dev.cluvex.zedsecure.data.assets.GeoAssetsRepository
import dev.cluvex.zedsecure.data.config.ConfigRepository
import dev.cluvex.zedsecure.data.settings.SettingsRepository
import dev.cluvex.zedsecure.domain.model.ConnectionState
import dev.cluvex.zedsecure.platform.AndroidKeyValueStore
import dev.cluvex.zedsecure.platform.AppInfo
import dev.cluvex.zedsecure.platform.DeviceIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import libv2ray.Libv2ray

class AppContainer(context: Context) {
    val settingsRepository: SettingsRepository = SettingsRepository(context)
    val configRepository: ConfigRepository = ConfigRepository(AndroidKeyValueStore(context, "zed_configs"))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        dev.cluvex.zedsecure.core.SshHostKeys.attach(AndroidKeyValueStore(context, "zed_ssh_keys"))

        AppInfo.versionName = BuildConfig.VERSION_NAME

        DeviceIdentity.id = runCatching {
            android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ANDROID_ID,
            )
        }.getOrNull().orEmpty()

        dev.cluvex.zedsecure.data.net.AndroidMtuProbe.install(context)

        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
        VpnManager.deviceVpnProbe = { connectivity != null && anyVpnNetwork(connectivity) }
        CoreProbe.measureDelay = { url -> XrayController.measureDelay(url) }
        CoreProbe.measureDelayDetailed = { url -> XrayController.measureDelayDetailed(url) }
        CoreProbe.measureOutboundDelay = { cfg, url ->
            // The core is no longer warmed up at app startup; make
            // sure its environment exists before calling into it.
            if (dev.cluvex.zedsecure.core.XrayController.coreSupported &&
                dev.cluvex.zedsecure.core.XrayController.ensureInitialized()
            ) {
                runCatching { Libv2ray.measureOutboundDelay(cfg, url) }.getOrDefault(-1L)
            } else {
                -1L
            }
        }
        dev.cluvex.zedsecure.data.net.PingService.probeOptions = {
            dev.cluvex.zedsecure.domain.config.XrayJsonBuilder.BuildOptions(useSystemCa = settingsRepository.settings.value.useSystemCa)
        }
        // Over-Aether ping probes run their own short-lived Aether
        // carrier: a free local port (never the running tunnel's) and
        // its own config file, so it cannot disturb a live connection.
        // Null on unsupported devices or when the carrier never comes
        // up; PingService then fails those profiles instead of
        // probing them direct.
        val appContext = context.applicationContext
        dev.cluvex.zedsecure.data.net.PingService.aetherCarrierStarter = { settings ->
            if (!dev.cluvex.zedsecure.core.AetherController.isSupported(appContext)) {
                null
            } else {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    val controller = dev.cluvex.zedsecure.core.AetherController(appContext)
                    // Ephemeral, like the tunnel path: this
                    // temporary carrier is a working proxy.
                    val port = dev.cluvex.zedsecure.core.LocalPortPicker.pickRandom()
                    val configDir = java.io.File(appContext.cacheDir, "aether-ping").apply { mkdirs() }
                    val configPath = java.io.File(configDir, "aether-$port.toml").absolutePath
                    // Reuse the main connection's saved Aether state
                    // (filesDir/aether, incl. its WARP registration):
                    // a fresh config here would force a new WARP
                    // registration on every ping, which fails on a
                    // filtered network. The copy keeps the ping carrier
                    // from writing into the live tunnel's own config.
                    val saved = java.io.File(appContext.filesDir, "aether")
                    saved.listFiles()?.filter { it.isFile }?.forEach {
                        runCatching { it.copyTo(java.io.File(configDir, it.name), overwrite = true) }
                    }
                    java.io.File(saved, "aether.toml").takeIf { it.isFile }?.let {
                        runCatching { it.copyTo(java.io.File(configPath), overwrite = true) }
                    }
                    val arguments = dev.cluvex.zedsecure.domain.config.AetherCommand.build(
                        settings, port, configPath,
                    )
                    val ready = runCatching {
                        controller.start(arguments) &&
                            controller.awaitReady(port, settings.readyBudgetMs)
                    }.getOrDefault(false)
                    if (ready && kotlinx.coroutines.currentCoroutineContext().isActive) {
                        dev.cluvex.zedsecure.data.net.PingService.CarrierHandle(port) {
                            controller.stop()
                        }
                    } else {
                        // Failed to come up, or the ping was cancelled
                        // while it was starting: never leave the
                        // carrier process behind.
                        runCatching { controller.stop() }
                        null
                    }
                }
            }
        }

        // Rakhsh real-delay ping: start the embedded core on the
        // profile's route (promoted to primary, like a connection),
        // prove traffic through its SOCKS front, then measure the
        // delay URL through it — the mosi VPN route test. The core
        // is a singleton, so PingCoordinator runs routes one at a
        // time; when Rakhsh is the live connection its own SOCKS
        // front is measured instead of starting a second core.
        dev.cluvex.zedsecure.data.net.PingService.rakhshProbe = { profile, url ->
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                val meta = dev.cluvex.zedsecure.data.config.RakhshMeta.parse(profile.note)
                val livePort = VpnManager.activeSocksPort
                    ?.takeIf { VpnManager.activeKind.value == "rakhsh" }
                when {
                    meta == null -> -1L
                    livePort != null ->
                        dev.cluvex.zedsecure.data.net.PingService.socksHttpDelay(url, livePort)
                    !dev.cluvex.zedsecure.core.RakhshNativeBridge.isSupported(appContext) -> -1L
                    else -> {
                        val port = dev.cluvex.zedsecure.core.LocalPortPicker.pick(10931)
                        val dir = java.io.File(appContext.cacheDir, "rakhsh-ping").apply { mkdirs() }
                        val file = java.io.File(dir, "entry-$port.toml")
                        var started = false
                        try {
                            val effective =
                                dev.cluvex.zedsecure.data.config.RakhshToml.rewriteListenPort(
                                    dev.cluvex.zedsecure.data.config.RakhshToml.promote(
                                        meta.toml, meta.route,
                                    ),
                                    port,
                                )
                            file.writeText(effective, Charsets.UTF_8)
                            file.setReadable(false, false); file.setReadable(true, true)
                            file.setWritable(false, false); file.setWritable(true, true)
                            started = dev.cluvex.zedsecure.core.RakhshNativeBridge
                                .start(file.absolutePath) == 0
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
                                        dev.cluvex.zedsecure.core.TunnelReadiness.verify(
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
                                    dev.cluvex.zedsecure.data.net.PingService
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
                                    dev.cluvex.zedsecure.core.RakhshNativeBridge.stop()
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
        dev.cluvex.zedsecure.data.net.PingService.firefoxProbeBatch = { profiles, url, report ->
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
                            dev.cluvex.zedsecure.domain.config.FirefoxApi().passFor(auth)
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
                    val permits = kotlinx.coroutines.sync.Semaphore(4)
                    kotlinx.coroutines.coroutineScope<Unit> {
                        batch.map { profile ->
                            async(Dispatchers.IO) {
                                permits.acquire()
                                try {
                                    val settings = profile.firefoxSettings()
                                    if (settings == null || !settings.isValid) {
                                        report(profile.id, -1)
                                    } else {
                                        val port = dev.cluvex.zedsecure.core.LocalPortPicker.pick(
                                            dev.cluvex.zedsecure.domain.config.LocalPorts.FIREFOX + 10,
                                        )
                                        val controller = dev.cluvex.zedsecure.core.FirefoxController(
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
                                        )
                                        try {
                                            val ms = if (controller.start(port)) {
                                                dev.cluvex.zedsecure.data.net.PingService
                                                    .socksHttpDelay(url, port)
                                            } else {
                                                -1L
                                            }
                                            report(profile.id, if (ms > 0) ms.toInt() else -1)
                                        } finally {
                                            runCatching { controller.stop() }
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

        // These only report on a live core; with lazy warm-up they
        // must not load it just to answer "nothing" before the first
        // connection (e.g. opening the log sheet's sites tab).
        val coreReady = {
            dev.cluvex.zedsecure.core.XrayController.coreSupported &&
                dev.cluvex.zedsecure.core.XrayController.isInitialized
        }
        dev.cluvex.zedsecure.core.AutoSelect.readStatus = {
            if (coreReady()) runCatching { Libv2ray.autoSelectStatus() }.getOrNull() else null
        }
        dev.cluvex.zedsecure.core.AutoSelect.pinMember = { group, member ->
            if (coreReady()) runCatching { Libv2ray.autoSelectPin(group, member) }.getOrDefault(false) else false
        }
        dev.cluvex.zedsecure.core.AutoSelect.networkChanged = {
            if (coreReady()) runCatching { Libv2ray.autoSelectNetworkChanged() }
        }
        dev.cluvex.zedsecure.core.AutoSelect.supportsPinning = true
        dev.cluvex.zedsecure.core.ConnectionFeed.reader = { after ->
            if (coreReady()) runCatching { Libv2ray.recentConnections(after) }.getOrNull() else null
        }
        dev.cluvex.zedsecure.core.ConnectionFeed.source = { active ->
            dev.cluvex.zedsecure.core.SingBoxEngine.watchConnections(active)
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
            dev.cluvex.zedsecure.domain.config.RoutingMigration
                .seedIfFresh(settingsRepository.settings.value, region)
                ?.let { seeded -> settingsRepository.update { seeded } }
            dev.cluvex.zedsecure.domain.config.RoutingMigration
                .matchGeoSource(settingsRepository.settings.value, region)
                ?.let { matched -> settingsRepository.update { matched } }
        }

        scope.launch {
            runCatching {
                GeoAssetsRepository(context).seedBundled(context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime)
            }
            dev.cluvex.zedsecure.data.assets.GeoAutoFetch.start(scope, GeoAssetsRepository(context), settingsRepository.settings)
        }

        scope.launch {
            combine(settingsRepository.settings, configRepository.subscriptions) { s, subs -> s to subs }
                .distinctUntilChangedBy { (s, subs) ->
                    Triple(
                        s.autoUpdateSubscriptions,
                        dev.cluvex.zedsecure.domain.config.SubscriptionSchedule
                            .periodHours(subs, s.subscriptionUpdateIntervalHours),
                        subs.any { it.enabled },
                    )
                }
                .collect { (s, subs) ->
                    runCatching {
                        dev.cluvex.zedsecure.core.SubscriptionUpdateScheduler.sync(context, s, subs)
                    }
                }
        }

        scope.launch {
            kotlinx.coroutines.delay(SUBSCRIPTION_FIRST_CHECK_MS)
            while (true) {
                runCatching {
                    dev.cluvex.zedsecure.data.config.SubscriptionAutoUpdate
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
                            dev.cluvex.zedsecure.data.config.SubscriptionAutoUpdate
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

                        val autoMember = dev.cluvex.zedsecure.core.AutoSelect.session.value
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
