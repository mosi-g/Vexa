package dev.vexa.vpn.core

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.Looper
import android.os.ParcelFileDescriptor
import dev.vexa.vpn.core.AppLog as Log
import dev.amirzr.flutter_v2ray_client.v2ray.core.HevTunCore
import dev.vexa.vpn.R
import dev.vexa.vpn.data.settings.SettingsRepository
import dev.vexa.vpn.domain.config.LocalPorts
import dev.vexa.vpn.domain.config.RoutingMigration
import dev.vexa.vpn.domain.model.AppSettings
import dev.vexa.vpn.domain.model.RulesetItem
import dev.vexa.vpn.domain.model.VpnBypassLan
import dev.vexa.vpn.domain.model.VpnInterfaceAddress
import dev.vexa.vpn.domain.config.XrayJsonBuilder
import dev.vexa.vpn.domain.config.effectiveLocalProxyPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

class VexaVpnService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tun: ParcelFileDescriptor? = null
    private var statsJob: Job? = null
    private var notifSettingsJob: Job? = null
    private var lastDownBps = 0L
    private var lastUpBps = 0L
    private var lastTotalDown = 0L
    private var lastTotalUp = 0L
    private var remark: String = ""
    private val notifications by lazy { VpnNotifications(this) }

    private var stage: VpnNotifications.Stage = VpnNotifications.Stage.Preparing

    private var connectWhen: Long = 0L

    private var showSpeed: Boolean = true
    private var livePromotion: Boolean = true
    private var bentoCard: Boolean = false
    private var notifChip: dev.vexa.vpn.domain.model.NotifChip =
        dev.vexa.vpn.domain.model.NotifChip.Speed
    private var psiphon: PsiphonController? = null
    private var dnsTunnel: DnsTunnelController? = null
    private var masterDns: MasterDnsController? = null
    private var tor: dev.vexa.vpn.core.tor.TorController? = null
    private var aether: AetherController? = null
    private var outerAether: AetherController? = null
    private var lantern: LanternController? = null
    private var outerLantern: LanternController? = null
    private var geph: GephController? = null
    private var outerGeph: GephController? = null
    private var firefox: FirefoxController? = null
    private var outerFirefox: FirefoxController? = null
    private var ssh: SshController? = null
    @Volatile private var rakhshStarted = false
    private var rakhshConfigFile: java.io.File? = null

    private var openConnect: OpenConnectController? = null
    private var singBox: SingBoxEngine? = null

    private var singBoxLastUp = 0L
    private var singBoxLastDown = 0L
    private var kind: String = VpnManager.KIND_XRAY
    private var engineName: String = dev.vexa.vpn.domain.config.VpnProfile.ENGINE_XRAY

    private var outerPsiphon: PsiphonController? = null
    private var outerTor: dev.vexa.vpn.core.tor.TorController? = null
    private var outerSsh: SshController? = null
    private var outerDnsTunnel: DnsTunnelController? = null
    private var outerMasterDns: MasterDnsController? = null
    private var outerSingBox: SingBoxEngine? = null
    private var crossOuterKind: String? = null
    private var crossInnerKind: String? = null
    private var crossOuterName: String = ""
    private var crossInnerName: String = ""

    // True for proxy/cross/over-Aether chain sessions: one hop
    // failing holds traffic and retries (like the kill switch)
    // instead of tearing the session down to a direct connection.
    @Volatile private var chainSession = false
    @Volatile private var carrierOnFront = false

    // True when a per-app "only selected apps" split selection is
    // active: those apps were singled out to exit through the
    // tunnel while the rest intentionally stay direct, so an
    // engine failure holds (blocks) traffic like the kill switch
    // instead of letting the selected apps leak direct. Explicit
    // bypass mode does not set this; see SplitTunnelGuard.
    @Volatile private var splitIncludeSession = false

    @Volatile private var userStop = false
    private var killSwitchEnabled = false

    // True from the moment a VPN (non-proxy-only) session is asked
    // for until the user explicitly stops it or the system revokes
    // it. The kill switch keys off this, not off `connected`, so a
    // failure during connect/switch/rebuild also holds traffic
    // instead of silently falling back to direct.
    @Volatile private var sessionIntent = false

    private var killSwitchActive = false

    @Volatile private var reconnecting = false
    private var geoReloadJob: Job? = null
    private var holdWatch: android.net.ConnectivityManager.NetworkCallback? = null
    private val holdNetworks = java.util.Collections.synchronizedSet(HashSet<android.net.Network>())
    private var retryJob: Job? = null
    private var attemptJob: Job? = null
    @Volatile private var attemptStartedAt = 0L
    private var retryDelayMs = RETRY_FIRST_MS

    private var connected = false

    // Verified-exit gate: Connected is announced only after the
    // tunnel exit has been probed through the tunnel and matched
    // the expectation for this session (ExitVerification). The
    // expectation and the pre-connect direct-IP baseline are
    // captured in startTunnel, before any engine can carry the
    // app's own sockets.
    @Volatile private var exitExpectation = ExitVerification.Expectation()
    @Volatile private var directIpBaseline: String? = null
    private var directIpJob: Job? = null
    @Volatile private var exitVerifiedGeneration = -1
    @Volatile private var exitVerifyingGeneration = -1

    private var proxyOnly = false
    private var localAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials? = null

    // True when localAuth is the ephemeral TUN pair; the stored
    // proxy-only pair must never be reused as TUN credentials
    // (it is viewable and long-lived), and vice versa a
    // regenerated stored password must apply on the next
    // proxy-only start instead of a cached pair.
    private var localAuthEphemeral = false

    private var autoSelectSession = false
    private var lastAutoSelectedId: String? = null
    private var lastAutoExitGeneration = -1
    private var sessionNetworkWatch: android.net.ConnectivityManager.NetworkCallback? = null
    private var sessionNetworkJob: Job? = null
    private var reverifyJob: Job? = null
    private var networkWatch: android.net.ConnectivityManager.NetworkCallback? = null
    private var networkTypeWatch: android.net.ConnectivityManager.NetworkCallback? = null
    private var underlyingWatch: android.net.ConnectivityManager.NetworkCallback? = null
    @Volatile private var underlyingNetwork: android.net.Network? = null
    private var underlyingJob: kotlinx.coroutines.Job? = null
    private var networkTypeJob: Job? = null
    @Volatile private var builtNetworkType: String? = null
    @Volatile private var swappingCore = false

    // True while a server switch holds traffic on the blocking TUN and
    // plans the next profile. Late failures of the engines being replaced
    // must not end the switch.
    @Volatile private var switchHold = false

    private val startLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Start-generation token. Every start intent (UI/tile command,
     * always-on/widget planning, kill-switch retry) claims a new
     * generation; a stop invalidates the current one. Async
     * completions (a plan that took 45s, an engine that came up
     * late) must present the generation they were claimed under:
     * if a newer intent or a stop superseded them, they neither
     * start a tunnel nor touch the newer session's state. This
     * complements startMark/stopRequests, which only distinguish
     * "stopped since" and cannot tell two starts apart — a stale
     * retry plan used to become legitimate again the moment a
     * manual start reset startMark.
     */
    private val startGeneration = java.util.concurrent.atomic.AtomicInteger()

    @Volatile private var tunnelGeneration = 0

    /** Identity of the last tunnel actually started, for dedupe. */
    @Volatile private var lastStartKey: String? = null

    private fun claimStart(fromRetry: Boolean = false): Int {
        // A manual/always-on intent supersedes a pending
        // kill-switch retry; the retry's own claim must not cancel
        // the job it is running in.
        if (!fromRetry) {
            retryJob?.cancel()
            retryJob = null
        }
        attemptJob?.cancel()
        attemptJob = null
        switchHold = false
        startMark = stopRequests.get()
        return startGeneration.incrementAndGet()
    }

    private fun isCurrentStart(generation: Int): Boolean =
        !sealed && generation == startGeneration.get() && stopRequests.get() == startMark

    private fun startKeyOf(configJson: String, kind: String, socksPort: Int, proxyOnly: Boolean): String =
        "$kind|$proxyOnly|$socksPort|${configJson.length}|${configJson.hashCode()}"

    private var hevIpv4: String = VpnInterfaceAddress.Option2.ipv4Client
    private var hevIpv6: String? = null
    private var hevLogLevel: String = HevTunCore.DEFAULT_LOG_LEVEL
    private var hevRwTimeout: String = HevTunCore.DEFAULT_RW_TIMEOUT

    private var useZepTun: Boolean = true

    private var localProxyPort: Int = LocalPorts.XRAY_SOCKS

    override fun attachBaseContext(base: Context) {
        val tag = SettingsRepository.readLanguageTag(base)
        super.attachBaseContext(dev.vexa.vpn.core.platform.LocaleManager.wrap(base, tag))
    }

    override fun onCreate() {
        super.onCreate()
        current = this
        VpnSocketGuard.service = this
        notifications.createChannel()
        watchScreen()

        XrayController.warmUp(this)
        // The stats loop slows down while the app is backgrounded;
        // tick at once when it returns so the UI is not stale.
        VpnManager.onAppForegrounded = { statsWake.trySend(Unit) }
        XrayController.onCoreShutdown = { onTunnelFailed(null) }
        FrontCore.onLost = { onTunnelFailed(null) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastCommandId = startId
        val command = intent?.getStringExtra(VpnManager.EXTRA_COMMAND)

        if (command != VpnManager.CMD_STOP) {
            val wentForeground = runCatching {
                startInForeground(
                    if (connected) connectedNotification(0, 0, 0, 0) else connectingNotification(),
                )
            }.isSuccess
            if (!wentForeground) {
                Log.w(TAG, "could not enter the foreground; standing down")
                VpnManager.onError(getString(R.string.engine_missing_config))
                stopSelf()
                return START_NOT_STICKY
            }
        }
        when {
            command == VpnManager.CMD_START -> {
                var sealFailed = false
                val config = intent.getStringExtra(VpnManager.EXTRA_CONFIG)
                    ?: intent.getStringExtra(VpnManager.EXTRA_CONFIG_PATH)?.let { path ->
                        // Sealed handoff (ks2: in noBackupFilesDir,
                        // see AndroidVpn). The file is deleted either
                        // way; an unreadable seal is an explicit
                        // error, never a plaintext fallback.
                        val file = java.io.File(path)
                        try {
                            dev.vexa.vpn.platform.SealedFile.openFile(
                                file, AndroidVpn.PENDING_CONTEXT,
                            )
                        } catch (e: dev.vexa.vpn.crypto.SealException) {
                            sealFailed = true
                            Log.e(TAG, "sealed pending config cannot be opened", e)
                            null
                        } finally {
                            runCatching { file.delete() }
                        }
                    }
                remark = intent.getStringExtra(VpnManager.EXTRA_REMARK).orEmpty()
                val socksPort = intent.getIntExtra(VpnManager.EXTRA_SOCKS_PORT, LocalPorts.XRAY_SOCKS)
                kind = intent.getStringExtra(VpnManager.EXTRA_KIND) ?: VpnManager.KIND_XRAY
                engineName = intent.getStringExtra(VpnManager.EXTRA_ENGINE) ?: dev.vexa.vpn.domain.config.VpnProfile.ENGINE_XRAY
                proxyOnly = intent.getBooleanExtra(VpnManager.EXTRA_PROXY_ONLY, false)
                chainSession = intent.getBooleanExtra(VpnManager.EXTRA_CHAIN, false)
                if (config.isNullOrBlank()) {
                    VpnManager.onError(
                        getString(
                            if (sealFailed) R.string.seal_failed_body
                            else R.string.engine_missing_config,
                        ),
                    )
                    stopForeground(Service.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }

                // Duplicate start (double-tap, tile + UI, widget +
                // UI) for the session already connecting/connected:
                // restarting the same tunnel only drops traffic.
                // A server switch stops first, so it never hits this.
                val startKey = startKeyOf(config, kind, socksPort, proxyOnly)
                if (startKey == lastStartKey && VpnManager.status.value.state.isActive) {
                    LogBus.append("I/Duplicate start for the live session ignored")
                    return START_STICKY
                }

                if (Ikev2Controller.isActive) Ikev2Controller.stop(this)

                resetSessionState()
                stage = VpnNotifications.Stage.Preparing
                val generation = claimStart()
                startInForeground(connectingNotification())
                scope.launch {
                    startLock.withLock {
                        if (!isCurrentStart(generation)) {
                            LogBus.append("I/Superseded start dropped before it reached the tunnel")
                            return@withLock
                        }
                        awaitTeardown()
                        // Stop leftover engines even with no TUN:
                        // a proxy-only session has cores but no
                        // interface, and leaving them up runs two
                        // cores at once.
                        if (enginesRunning()) stopEngines()
                        startTunnel(config, socksPort, kind, generation)
                    }
                }
            }
            command == VpnManager.CMD_STOP -> {
                userStop = true; sessionIntent = false
                // Session-only Private DNS confirmation ends with
                // the session; the next connect asks again.
                PrivateDnsStatus.clearConfirmation()
                stopEverything()
            }

            command == VpnManager.CMD_START_ACTIVE -> startActiveProfile(allowProxyOnly = true)

            command == VpnManager.CMD_SWITCH_ACTIVE -> switchActiveProfile()

            intent?.action == VpnService.SERVICE_INTERFACE -> startActiveProfile(allowProxyOnly = false)

            intent == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isAlwaysOn ->
                startActiveProfile(allowProxyOnly = false)
            else -> stopEverything()
        }
        return START_STICKY
    }

    private fun startActiveProfile(allowProxyOnly: Boolean) {
        val state = VpnManager.status.value.state
        if (state.isActive || state.isTransitioning) {
            startInForeground(if (connected) connectedNotification(0, 0, 0, 0) else connectingNotification())
            return
        }
        if (Ikev2Controller.isActive) Ikev2Controller.stop(this)
        resetSessionState()
        val container = (application as dev.vexa.vpn.VexaApp).container
        killSwitchEnabled = container.settingsRepository.settings.value.killSwitch
        splitIncludeSession = dev.vexa.vpn.domain.config.SplitTunnelGuard
            .perAppIncludeActive(container.settingsRepository.settings.value)
        sessionIntent = !allowProxyOnly ||
            container.settingsRepository.settings.value.runMode != dev.vexa.vpn.domain.model.RunMode.ProxyOnly
        val activeProfile = container.configRepository.activeProfile()
        chainSession = activeProfile?.isProxyChain == true || activeProfile?.isCrossChain == true
        remark = activeProfile?.name.orEmpty()
        kind = VpnManager.KIND_XRAY
        engineName = activeProfile?.engineLabel ?: dev.vexa.vpn.domain.config.VpnProfile.ENGINE_XRAY
        proxyOnly = false
        stage = VpnNotifications.Stage.Preparing
        val generation = claimStart()
        // Visible (and traffic-blocking) from the claim, not from
        // the end of planning: while planning ran with the state
        // still Idle, a second widget/tile/UI start planned in
        // parallel and both tunnels raced.
        VpnManager.onStarting(remark)

        startInForeground(connectingNotification())
        scope.launch {
            // Bounded planning (planning can do blocking network
            // IO): abandon on timeout so always-on/tile starts
            // cannot sit in Connecting forever.
            val deferred = async(Dispatchers.IO) {
                StartPlanner(this@VexaVpnService).planActive(allowProxyOnly)
            }
            val plan = withTimeoutOrNull(PLAN_TIMEOUT_MS) { deferred.await() }
            if (plan == null) {
                deferred.cancel()
                if (isCurrentStart(generation)) {
                    VpnManager.onError(getString(R.string.plan_timeout))
                    stopEverything()
                }
                return@launch
            }
            if (!isCurrentStart(generation)) return@launch
            when (plan) {
                is StartPlanner.Plan.Start -> {
                    if (!plan.proxyOnly && runCatching { prepare(this@VexaVpnService) != null }.getOrDefault(true)) {
                        VpnManager.onError(getString(R.string.vpn_permission_denied))
                        stopEverything()
                        return@launch
                    }
                    startLock.withLock {
                        if (!isCurrentStart(generation)) return@withLock
                        awaitTeardown()
                        if (enginesRunning()) stopEngines()
                        remark = plan.remark
                        kind = plan.kind
                        engineName = plan.engine
                        proxyOnly = plan.proxyOnly
                        chainSession = plan.chain
                        startTunnel(plan.configJson, plan.socksPort, plan.kind, generation)
                    }
                }
                is StartPlanner.Plan.Ikev2 -> {
                    VpnManager.onError(getString(R.string.engine_ikev2_needs_app))
                    stopEverything()
                }
                is StartPlanner.Plan.Failure -> {
                    // A chain that cannot even be planned (loop,
                    // missing/incompatible hop) holds traffic with
                    // the reason shown; it never falls back direct.
                    // Same for an active per-app split selection:
                    // the selected apps must not exit direct just
                    // because planning failed.
                    if (plan.privateDnsBlocked) postPrivateDnsAlert()
                    if ((chainSession || splitIncludeSession) && sessionIntent) {
                        onTunnelFailed(plan.message)
                    }
                    else {
                        VpnManager.onError(plan.message)
                        stopEverything()
                    }
                }
            }
        }
    }

    /**
     * Server switch without a direct-traffic gap: the fresh blocking TUN
     * replaces the session TUN before the old engines stop, stays up while
     * the new profile is planned, and is replaced by the new session TUN
     * in [startTunnel]. Until that fresh interface exists, nothing about
     * the live session is mutated: if it cannot be established, or the
     * live session is no longer eligible, the switch aborts and the
     * previous connection keeps running instead of falling through to a
     * direct teardown. A failed plan after the block is up goes through
     * [onTunnelFailed], so the kill switch, chain and split rules decide
     * whether the block stays.
     */
    private fun switchActiveProfile() {
        val container = (application as dev.vexa.vpn.VexaApp).container
        val settings = container.settingsRepository.settings.value
        val profile = container.configRepository.activeProfile()
        if (profile == null || !canSwitchWithoutGap(profile, settings)) {
            LogBus.append("W/Server switch not started: live session is not eligible; previous session kept")
            VpnManager.onWarning(getString(R.string.switch_not_started))
            return
        }
        val previousGeneration = startGeneration.get()
        val previousStartMark = startMark
        val hadAttemptJob = attemptJob?.isActive == true
        val generation = claimStart()
        if (generation != previousGeneration + 1) {
            // Another intent claimed the session in between; it owns it now.
            LogBus.append("W/Server switch dropped; a newer intent owns the session")
            return
        }
        switchHold = true
        scope.launch {
            val held = startLock.withLock {
                if (!isCurrentStart(generation)) return@launch
                awaitTeardown()
                if (!isCurrentStart(generation)) return@launch
                if (!canSwitchWithoutGap(profile, settings)) {
                    abortSwitchBeforeBlock(
                        generation, previousGeneration, previousStartMark,
                        hadAttemptJob, "live session changed before the block went up",
                    )
                    return@launch
                }
                val blocking = establishBlockingTun()
                if (!isCurrentStart(generation)) {
                    // Disconnect landed while the block was going up.
                    if (userStop) dropLateStart()
                    return@launch
                }
                if (!blocking) {
                    abortSwitchBeforeBlock(
                        generation, previousGeneration, previousStartMark,
                        hadAttemptJob, "fresh blocking TUN could not be established",
                    )
                    return@launch
                }
                // Commit point: traffic is fully blocked on the fresh
                // interface, so the old session state can be replaced.
                userStop = false
                sessionIntent = true
                proxyOnly = false
                killSwitchActive = false
                reconnecting = false
                killSwitchEnabled = settings.killSwitch
                splitIncludeSession =
                    dev.vexa.vpn.domain.config.SplitTunnelGuard.perAppIncludeActive(settings)
                chainSession = profile.isProxyChain || profile.isCrossChain
                stopHoldWatch()
                resetSessionState()
                remark = profile.name
                engineName = profile.engineLabel
                stage = VpnNotifications.Stage.Preparing
                VpnManager.onStarting(remark)
                startInForeground(connectingNotification())
                if (enginesRunning()) stopEngines()
                true
            }
            if (!held) return@launch
            LogBus.append("I/Server switch: traffic is blocked until the new tunnel is up")
            // Not a child of this job: planning can block in socket IO.
            val deferred = scope.async(Dispatchers.IO) {
                runCatching { StartPlanner(this@VexaVpnService).planActive(allowProxyOnly = false) }
                    .getOrNull()
            }
            val plan = withTimeoutOrNull(PLAN_TIMEOUT_MS) { deferred.await() }
            if (plan == null) deferred.cancel()
            if (!isCurrentStart(generation)) return@launch
            when (plan) {
                is StartPlanner.Plan.Start -> startLock.withLock {
                    if (!isCurrentStart(generation)) return@withLock
                    remark = plan.remark
                    kind = plan.kind
                    engineName = plan.engine
                    proxyOnly = plan.proxyOnly
                    chainSession = plan.chain
                    switchHold = false
                    startTunnel(plan.configJson, plan.socksPort, plan.kind, generation)
                }
                is StartPlanner.Plan.Ikev2 ->
                    failSwitch(generation, getString(R.string.engine_ikev2_needs_app))
                is StartPlanner.Plan.Failure -> failSwitch(generation, plan.message)
                null -> failSwitch(generation, getString(R.string.plan_timeout))
            }
        }
    }

    /** Service-side eligibility, rechecked at execution time (the UI
     * snapshot can be stale by the time the command runs). */
    private fun canSwitchWithoutGap(
        profile: dev.vexa.vpn.domain.config.VpnProfile,
        settings: dev.vexa.vpn.domain.model.AppSettings,
    ): Boolean =
        VpnManager.status.value.state.isActive &&
            ServerSwitchPolicy.canSwitchWithoutGap(
                liveSessionHasTun = VpnManager.activeSessionHasTun || tun != null ||
                    (connected && kind == VpnManager.KIND_OPENCONNECT),
                liveKind = VpnManager.activeKind.value ?: kind,
                ikev2Active = Ikev2Controller.isActive,
                targetSystemIkev2 = profile.isSystemIkev2,
                proxyOnlyMode = settings.runMode ==
                    dev.vexa.vpn.domain.model.RunMode.ProxyOnly,
                vpnPermissionGranted = runCatching { prepare(this) == null }
                    .getOrDefault(false),
            )

    /**
     * Abort a switch before the commit point: the fresh block never went
     * up, the old engines and TUN were never touched, so restore the
     * previous generation and keep the previous session running. The
     * reconnect-attempt deadline that claimStart cancelled is re-armed.
     */
    private fun abortSwitchBeforeBlock(
        generation: Int,
        previousGeneration: Int,
        previousStartMark: Int,
        hadAttemptJob: Boolean,
        reason: String,
    ) {
        if (!isCurrentStart(generation) || userStop) return
        switchHold = false
        startGeneration.set(previousGeneration)
        startMark = previousStartMark
        if (hadAttemptJob && reconnecting && !connected) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - attemptStartedAt
            val remaining = (RECONNECT_ATTEMPT_MS - elapsed).coerceAtLeast(0L)
            attemptJob = scope.launch {
                delay(remaining)
                if (previousGeneration == startGeneration.get() &&
                    reconnecting && !connected && !userStop
                ) {
                    LogBus.append(
                        "W/Kill switch: the reconnect did not finish in " +
                            "${RECONNECT_ATTEMPT_MS / 1000}s; trying again",
                    )
                    onTunnelFailed(null)
                }
            }
        }
        LogBus.append("W/Server switch not started: $reason; previous session kept")
        VpnManager.onWarning(getString(R.string.switch_not_started))
    }

    private fun failSwitch(generation: Int, reason: String) {
        if (!isCurrentStart(generation)) return
        switchHold = false
        onTunnelFailed(reason)
    }

    private fun startTunnel(configJson: String, socksPort: Int, kind: String, generation: Int) {
        awaitTeardown()
        if (!isCurrentStart(generation)) {
            // Stopped or superseded while planning/queueing. The
            // newer intent (or the stop) owns the state now; do
            // not clear it from here.
            LogBus.append("I/Stale start dropped; a newer session or a stop owns the tunnel")
            return
        }
        tunnelGeneration = generation
        lastStartKey = startKeyOf(configJson, kind, socksPort, proxyOnly)
        val settings = SettingsRepository(this).settings.value
        killSwitchEnabled = settings.killSwitch
        splitIncludeSession =
            dev.vexa.vpn.domain.config.SplitTunnelGuard.perAppIncludeActive(settings)
        sessionIntent = !proxyOnly
        userStop = false
        killSwitchActive = false
        connected = false
        exitExpectation = exitExpectationFor(configJson, kind)
        exitVerifiedGeneration = -1
        exitVerifyingGeneration = -1
        // OpenConnect puts this app inside its TUN, so its
        // baseline must be captured before the engine starts or
        // the probe itself would exit through the tunnel and
        // look like a direct-exit mismatch. startTunnel never
        // runs on the main thread, so blocking here is bounded
        // by the probe budget and usually returns in ~1s.
        captureDirectIpBaseline(
            generation,
            blocking = kind == VpnManager.KIND_OPENCONNECT,
        )
        showSpeed = settings.speedInNotification
        livePromotion = settings.liveNotification
        notifChip = settings.notifChip
        bentoCard = !settings.liveNotification && settings.notifStyle == dev.vexa.vpn.domain.model.NotifStyle.Bento
        val iface = settings.vpnInterfaceAddress
        hevIpv4 = iface.ipv4Client
        hevIpv6 = if (settings.enableIpv6) iface.ipv6Client else null
        // Per-app split is enforced by the TUN builder's allow/disallow
        // lists; upstream hev has no per-flow callback to check owners.
        useZepTun = settings.useZepTun && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        localProxyPort = settings.effectiveLocalProxyPort
        hevLogLevel = settings.hevTunLogLevel.value
        hevRwTimeout = settings.hevTunRwTimeout
        // Local proxy auth: the internal socket token always
        // exists and guards every internal hop (Firefox/SSH/Tor
        // proxy/carrier/sidecar/probe), whatever the user toggle
        // says. TUN mode always keeps ephemeral per-session
        // front credentials — no external app is meant to dial
        // that front. Only the deliberate user-facing proxy-only
        // front follows the Settings toggle: on = the stored
        // viewable pair (generated first when blank, so apps can
        // be given the password from Settings > Mode), off =
        // that front alone stays open. The same credentials
        // cover the SOCKS inbound and the HTTP inbound at
        // port+1 (see LocalProxyAuth.secureXray). Internal
        // probes present the right pair per port, so exit
        // verification and readiness keep working. This never
        // touches the TUN/kill-switch path: with auth on and a
        // wrong password an external app simply gets no proxy.
        // The token is reused across in-session rebuilds/retries
        // (live hops keep working) and ends with the session.
        dev.vexa.vpn.domain.config.InternalSocketAuth.current
            ?: dev.vexa.vpn.domain.config.InternalSocketAuth.begin()
        localAuth = when (
            dev.vexa.vpn.domain.config.LocalProxyAuth.decide(settings, proxyOnly)
        ) {
            dev.vexa.vpn.domain.config.LocalProxyAuth.Decision.Off -> {
                dev.vexa.vpn.domain.config.LocalProxyAuth.end()
                localAuthEphemeral = false
                null
            }
            dev.vexa.vpn.domain.config.LocalProxyAuth.Decision.Ephemeral -> {
                val existing = localAuth?.takeIf { localAuthEphemeral }
                localAuthEphemeral = true
                existing?.also {
                    dev.vexa.vpn.domain.config.LocalProxyAuth.beginWith(it)
                } ?: dev.vexa.vpn.domain.config.LocalProxyAuth.begin()
            }
            dev.vexa.vpn.domain.config.LocalProxyAuth.Decision.Stored,
            dev.vexa.vpn.domain.config.LocalProxyAuth.Decision.GenerateAndStore -> {
                localAuthEphemeral = false
                val credentials = storedLocalProxyCredentials(settings)
                LogBus.append(
                    "I/Proxy-only local proxy requires the password from Settings > Mode",
                )
                dev.vexa.vpn.domain.config.LocalProxyAuth.beginWith(credentials)
            }
        }

        if (proxyOnly) {
            if (kind == VpnManager.KIND_XRAY) { startProxyOnly(configJson, socksPort); return }
            if (kind in StartPlanner.PROXY_ENGINES) { startEngineProxyOnly(configJson, settings); return }
            proxyOnly = false
        }

        // Private DNS gate in the service too (the planner checks
        // before planning; a CMD_START config can reach here
        // without planning, and Private DNS may have been turned
        // on while planning ran). Proxy-only returned above.
        val gate = PrivateDnsStatus.decide(this, proxyOnly = false)
        if (gate is dev.vexa.vpn.domain.config.PrivateDnsGate.Decision.Block) {
            LogBus.append(
                "E/Private DNS gate (service): mode=${gate.snapshot.mode} " +
                    "active=${gate.snapshot.active}; refusing to start",
            )
            postPrivateDnsAlert()
            // Existing hold rules decide: kill-switch/chain/split
            // sessions hold and retry (the retry planner re-checks
            // the gate), others stop with the reason shown. Either
            // way no tunnel starts over a leaking resolver.
            onTunnelFailed(getString(R.string.private_dns_blocked))
            return
        }

        if (kind == VpnManager.KIND_OPENCONNECT) { startOpenConnect(configJson, settings); return }

        val dnsInChain = kind == VpnManager.KIND_DNS_TUNNEL || kind == VpnManager.KIND_MASTERDNS ||
            (kind == VpnManager.KIND_CROSS_CHAIN && crossChainHasDnsTunnel(configJson))
        val tunMtu = dev.vexa.vpn.domain.config.DnsMtuValidation.effectiveTunMtu(
            settings.vpnMtu,
            chain = chainSession || kind == VpnManager.KIND_CROSS_CHAIN,
            dnsTunnel = dnsInChain,
        )

        val bypassLan = shouldBypassLan(settings, configJson, kind)

        val descriptor = try {
            Builder().apply {
                setSession(remark.ifBlank { "Vexa" })
                setMtu(tunMtu)

                addAddress(iface.ipv4Router, 30)
                // IPv6 capture-always: address and routes are
                // installed whether or not the IPv6 setting is
                // on, so IPv6 cannot bypass the TUN on a
                // dual-stack network. With the setting off the
                // bridge gets no IPv6 (hevIpv6 stays null) and
                // captured IPv6 is dropped inside the TUN.
                addAddress(iface.ipv6Router, 126)
                addLanAwareRoutes(bypassLan)
                if (!settings.enableIpv6) {
                    LogBus.append(
                        "I/IPv6 setting is off: capturing IPv6 in the TUN and dropping it " +
                            "(no leak; apps may pause before falling back to IPv4)",
                    )
                }
                applyAppRules(settings)

                if (kind == VpnManager.KIND_XRAY) {
                    val vpnDns = if (settings.localDnsEnabled) emptyList()
                    else vpnDnsServers(settings.vpnDns, settings.enableIpv6)
                    if (vpnDns.isNotEmpty()) vpnDns.forEach { runCatching { addDnsServer(it) } }
                    else addDnsServersFrom(configJson, settings.enableIpv6)
                } else {
                    // Validate as IP literals of an enabled family: a
                    // lone IPv6 DNS server would unblock IPv6 with no
                    // IPv6 route (fall-through to the real network),
                    // and garbage values would leave the VPN network
                    // with no DNS at all (system-resolver fallback).
                    val custom = if (settings.remoteDnsMode == "custom") {
                        vpnDnsServers(
                            listOf(settings.remoteDnsPrimary, settings.remoteDnsFallback)
                                .joinToString(","),
                            settings.enableIpv6,
                        )
                    } else emptyList()
                    val dnsServers = custom.ifEmpty { listOf("8.8.8.8", "1.1.1.1") }
                    dnsServers.forEach { runCatching { addDnsServer(it) } }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setMetered(false)
            }.establish()
        } catch (e: Exception) {
            Log.e(TAG, "establish failed", e)
            null
        }
        if (descriptor == null) {
            VpnManager.onError(getString(R.string.engine_no_interface))
            stopEverything()
            return
        }
        val held = tun
        tun = descriptor
        VpnManager.activeSessionHasTun = true
        if (held != null && held !== descriptor) runCatching { held.close() }
        advance(VpnNotifications.Stage.Interface)

        VpnManager.setActiveKind(kind)

        when (kind) {
            VpnManager.KIND_PSIPHON -> startPsiphon(configJson, descriptor, tunMtu)
            VpnManager.KIND_DNS_TUNNEL -> startDnsTunnel(configJson, descriptor, tunMtu, settings)
            VpnManager.KIND_MASTERDNS -> startMasterDns(configJson, descriptor, tunMtu, settings)
            VpnManager.KIND_TOR -> startTor(settings, descriptor, tunMtu)
            VpnManager.KIND_SSH -> startSsh(configJson, descriptor, tunMtu, settings)
            VpnManager.KIND_CROSS_CHAIN -> startCrossChain(configJson, descriptor, tunMtu, settings)
            VpnManager.KIND_AETHER -> startAether(configJson, descriptor, tunMtu)
            VpnManager.KIND_LANTERN -> startLantern(descriptor, tunMtu, lanternTagOf(configJson))
            VpnManager.KIND_GEPH -> startGeph(descriptor, tunMtu, configJson)
            VpnManager.KIND_FIREFOX -> startFirefox(descriptor, tunMtu, configJson)
            StartPlanner.KIND_RAKHSH -> startRakhsh(configJson, descriptor, tunMtu)
            VpnManager.KIND_SINGBOX -> startSingBox(configJson, settings, descriptor, tunMtu)
            else -> startXray(configJson, socksPort, descriptor, tunMtu)
        }
    }

    private fun startSsh(
        configJson: String,
        descriptor: ParcelFileDescriptor?,
        tunMtu: Int,
        appSettings: AppSettings,
    ) {
        val sshProfile = try {
            kotlinx.serialization.json.Json.decodeFromString(
                dev.vexa.vpn.domain.config.SshProfile.serializer(), configJson,
            )
        } catch (e: Exception) {
            Log.e(TAG, "bad SSH config", e)
            VpnManager.onError(getString(R.string.engine_invalid_config_ssh))
            stopEverything(); return
        }
        armConnectDeadline("SSH", SSH_CONNECT_TIMEOUT_MS) { !connected }
        scope.launch {
            val controller = SshController(
                profile = sshProfile,
                cipher = appSettings.sshCipher,
                compression = appSettings.sshCompression,
                // Kernel-ephemeral port + internal token: the
                // bridge is an internal hop, not a fixed slot.
                listenPort = 0,
                maxListenPort = 0,
                localAuth = internalAuth(),
            )
            ssh = controller
            val port = controller.start()
            if (ssh !== controller) return@launch
            if (port < 0) {
                VpnManager.onError(engineFailed(R.string.engine_failed_ssh, controller.lastError))
                stopEverything(); return@launch
            }
            dev.vexa.vpn.domain.config.InternalSocketAuth
                .registerPort(port, internalAuth())
            bridgeEngine(descriptor, port, tunMtu, engineAuth = internalAuth())
        }
    }

    private fun startTor(settings: AppSettings, descriptor: ParcelFileDescriptor?, tunMtu: Int) {
        val bridged = java.util.concurrent.atomic.AtomicBoolean(false)
        val generation = tunnelGeneration
        lateinit var controller: dev.vexa.vpn.core.tor.TorController
        controller = dev.vexa.vpn.core.tor.TorController(
            context = this@VexaVpnService,
            settings = settings,
            onBootstrapped = {
                // socksPort is the authenticated proxy in front of
                // Tor's unix socket; Tor has no TCP listener.
                if (generation == startGeneration.get() &&
                    bridged.compareAndSet(false, true)
                ) bridgeEngine(
                    descriptor, controller.socksPort, tunMtu,
                    onion = true, engineAuth = internalAuth(),
                )
            },
            onProgress = { pct -> LogBus.append("I/Tor bootstrap $pct%") },
            onStopped = { reason ->
                if (generation == startGeneration.get()) onTunnelFailed(reason)
            },
            localAuth = internalAuth(),
        )
        tor = controller
        if (!controller.start()) stopEverything() else armTorBootstrapDeadline(bridged)
    }

    private fun startDnsTunnel(
        configJson: String,
        descriptor: ParcelFileDescriptor?,
        tunMtu: Int,
        appSettings: AppSettings,
    ) {
        val dnsProfile = try {
            kotlinx.serialization.json.Json.decodeFromString(
                dev.vexa.vpn.domain.config.DnsTunnelProfile.serializer(), configJson,
            )
        } catch (e: Exception) {
            Log.e(TAG, "bad DNS-tunnel config", e)
            VpnManager.onError(getString(R.string.engine_invalid_config_dnstunnel))
            stopEverything(); return
        }
        val controller = DnsTunnelController(
            dnsProfile,
            // Ephemeral: the core cannot authenticate, so its
            // port must not be a predictable slot.
            listenPort = 0,
            maxListenPort = 0,
            // Process cores (dnstt/cottendns) exec from the core
            // store and keep generated configs under filesDir/dnscore.
            context = this@VexaVpnService,
            workDir = java.io.File(filesDir, "dnscore"),
            onEncryptionMethodProven = { method ->
                persistDnsTunnelMethod(dnsProfile, method)
            },
        )
        dnsTunnel = controller
        val port = controller.start()
        if (port < 0) {
            VpnManager.onError(engineFailed(R.string.engine_failed_dnstunnel, controller.lastError))
            stopEverything(); return
        }

        val upstreamPort = if (dnsProfile.sshEnabled && dnsProfile.sshHost.isNotBlank()) {
            val sshProfile = dev.vexa.vpn.domain.config.SshProfile(
                host = dnsProfile.sshHost,
                port = dnsProfile.sshPort,
                username = dnsProfile.sshUsername,
                authType = dnsProfile.sshAuthType,
                password = dnsProfile.sshPassword,
                privateKey = dnsProfile.sshPrivateKey,
                keyPassphrase = dnsProfile.sshKeyPassphrase,
                hostKey = dnsProfile.sshHostKey,
            )
            val sshController = SshController(
                profile = sshProfile,
                cipher = appSettings.sshCipher,
                compression = appSettings.sshCompression,
                listenPort = 0,
                maxListenPort = 0,
                localAuth = internalAuth(),
                proxySocksHost = "127.0.0.1",
                proxySocksPort = port,
                proxySocksUser = dnsProfile.socksUser,
                proxySocksPass = dnsProfile.socksPass,
                through = dnsProfile.domain,
            )
            ssh = sshController
            val sshPort = sshController.start()
            if (sshPort < 0) {
                VpnManager.onError(engineFailed(R.string.engine_failed_ssh_over_dns, sshController.lastError))
                stopEverything(); return
            }
            Log.i(TAG, "DNS+SSH: SSH SOCKS on $sshPort (via DNS tunnel $port)")
            sshPort
        } else {
            port
        }

        if (upstreamPort != port) {
            dev.vexa.vpn.domain.config.InternalSocketAuth
                .registerPort(upstreamPort, internalAuth())
        }
        bridgeEngine(
            descriptor, upstreamPort, tunMtu,
            unreachable = R.string.dns_tunnel_unreachable,
            // SSH-over-DNS front demands the token; the DNS core
            // itself cannot authenticate (phase-B skip).
            engineAuth = if (upstreamPort != port) internalAuth() else null,
        )
    }

    private fun startMasterDns(
        configJson: String,
        descriptor: ParcelFileDescriptor?,
        tunMtu: Int,
        appSettings: AppSettings,
    ) {
        val profile = try {
            kotlinx.serialization.json.Json.decodeFromString(
                dev.vexa.vpn.domain.config.MasterDnsProfile.serializer(), configJson,
            )
        } catch (e: Exception) {
            Log.e(TAG, "bad MasterDNS config", e)
            VpnManager.onError(getString(R.string.engine_invalid_config_masterdns))
            stopEverything(); return
        }

        // Resolvers are per-config, stored on the profile itself.
        val effective = profile
        val controller = MasterDnsController(
            effective, this, filesDir,
            listenPort = 0,
            maxListenPort = 0,
            onEncryptionMethodProven = { method ->
                persistMasterDnsMethod(profile, method)
            },
        )
        masterDns = controller
        val port = controller.startWithAutoMethod(
            MASTERDNS_IDLE_TIMEOUT_MS, MASTERDNS_MAX_WAIT_MS,
        )
        if (port < 0) {
            if (controller.stopped) return
            VpnManager.onError(masterDnsError(controller))
            stopEverything(); return
        }
        bridgeEngine(descriptor, port, tunMtu)
    }

    /** Auto-try proved a different CottenDNS encryption method:
     *  save it on the matching stored profile so the next connect
     *  uses it directly. */
    private fun persistDnsTunnelMethod(
        profile: dev.vexa.vpn.domain.config.DnsTunnelProfile,
        method: Int,
    ) {
        runCatching {
            val repo = (application as dev.vexa.vpn.VexaApp).container.configRepository
            val match = repo.profiles.value.firstOrNull { candidate ->
                val s = candidate.dnsTunnelSettings()
                s != null && s.engine == profile.engine && s.domain == profile.domain
            } ?: return
            repo.addDnsTunnel(
                match.dnsTunnelSettings()!!.copy(encryptionMethod = method),
                match.name,
                match.id,
            )
            Log.i(TAG, "persisted cottendns encryption-method $method on profile ${match.name}")
        }
    }

    private fun persistMasterDnsMethod(
        profile: dev.vexa.vpn.domain.config.MasterDnsProfile,
        method: Int,
    ) {
        runCatching {
            val repo = (application as dev.vexa.vpn.VexaApp).container.configRepository
            val match = repo.profiles.value.firstOrNull { candidate ->
                val s = candidate.masterDnsSettings()
                s != null && s.domains == profile.domains
            } ?: return
            repo.addMasterDns(
                match.masterDnsSettings()!!.copy(encryptionMethod = method),
                match.name,
                match.id,
            )
            Log.i(TAG, "persisted masterdns encryption-method $method on profile ${match.name}")
        }
    }

    private fun masterDnsError(c: MasterDnsController): String = when (val f = c.failure) {
        is MasterDnsController.Failure.NoUsableResolver ->
            getString(R.string.masterdns_no_resolver, f.tried)
        is MasterDnsController.Failure.SessionRefused ->
            getString(R.string.masterdns_session_refused, f.usable, f.reason.ifBlank { "—" })
        is MasterDnsController.Failure.Stalled ->
            getString(R.string.masterdns_stalled, f.checked, f.total, f.usable)
        is MasterDnsController.Failure.Other ->
            getString(R.string.masterdns_failed_reason, f.reason.take(200))
        null -> getString(R.string.masterdns_failed)
    }

    private fun startOpenConnect(configJson: String, appSettings: AppSettings) {
        val generation = tunnelGeneration
        VpnManager.setActiveKind(kind)
        val profile = try {
            kotlinx.serialization.json.Json.decodeFromString(
                dev.vexa.vpn.domain.config.OpenConnectProfile.serializer(), configJson,
            )
        } catch (e: Exception) {
            Log.e(TAG, "bad OpenConnect config", e)
            VpnManager.onError(getString(R.string.engine_invalid_config_openconnect))
            stopEverything(); return
        }
        val controller = OpenConnectController(
            service = this,
            profile = profile,
            filesDir = filesDir,
            onLog = { level, msg -> Log.println(if (level <= 0) Log.ERROR else Log.INFO, "OpenConnect", msg) },

            configureBuilder = { b -> b.applyAppRules(appSettings, selfInTunnel = true) },

            fallbackDns = appSettings.vpnDns.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() },
            enableIpv6 = appSettings.enableIpv6,
            // No SOCKS: the TUN carries this app, so the exit
            // probe is a plain socket through the tunnel.
            onUp = {
                if (generation == startGeneration.get()) {
                    VpnManager.activeSessionHasTun = true
                    verifyExitThen(null) { finishConnected() }
                }
            },
            onDown = { reason ->
                if (generation == startGeneration.get()) onTunnelFailed(reason)
            },
        )
        openConnect = controller
        // Pre-hold: a full-block TUN holds other apps' traffic
        // during the gateway handshake/auth, until the
        // OpenConnect TUN atomically replaces it in onSetupTun.
        // The exit probe then runs with traffic already inside
        // the tunnel (libopenconnect owns the fd; there is no
        // bridge to withhold, and a self-only TUN would send
        // other apps direct), so Connected is still gated on
        // verification and a failed decision holds traffic.
        if (!establishBlockingTun()) {
            LogBus.append("E/OpenConnect pre-hold TUN could not be established; not starting unheld")
            openConnect = null
            VpnManager.onError(getString(R.string.engine_no_interface))
            stopEverything()
            return
        }
        LogBus.append("I/OpenConnect: traffic held until the gateway tunnel is up")
        if (!controller.start()) stopEverything()
        else armConnectDeadline("OpenConnect", OPENCONNECT_CONNECT_TIMEOUT_MS) { !connected }
    }

    private fun startSingBox(
        configJson: String,
        appSettings: AppSettings,
        descriptor: ParcelFileDescriptor,
        tunMtu: Int,
    ) {
        if (tun !== descriptor) {
            LogBus.append("I/Stale sing-box start dropped; its TUN is no longer the live one")
            return
        }
        val generation = tunnelGeneration
        VpnManager.setActiveKind(kind)
        advance(VpnNotifications.Stage.Engine)
        val engine = SingBoxEngine(
            service = this,
            session = remark,
            settings = appSettings,
            onLog = { LogBus.append(it) },
            onStopped = { reason ->
                if (generation == startGeneration.get()) onTunnelFailed(reason)
            },
        )
        singBox = engine
        singBoxLastUp = 0L
        singBoxLastDown = 0L
        // TUN front is always ephemeral-authenticated; a config
        // that cannot be secured fails closed, never starts open.
        val securedJson = dev.vexa.vpn.domain.config.LocalProxyAuth
            .secureSingBox(configJson, localAuth ?: internalAuth())
        if (securedJson == null) {
            VpnManager.onError(getString(R.string.config_invalid))
            stopEverything(); return
        }
        if (dev.vexa.vpn.domain.config.InsecureTls.found(configJson)) {
            LogBus.append("W/TLS certificate verification is OFF for a server in this config; it can be impersonated")
        }
        armConnectDeadline("sing-box", SINGBOX_START_TIMEOUT_MS) { !connected }
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val socksPort = try {
                engine.start(securedJson)
            } catch (e: Exception) {
                if (singBox !== engine) return@launch
                Log.e(TAG, "sing-box failed to start", e)
                VpnManager.onError(engineFailed(R.string.engine_singbox_failed, e.message))
                stopEverything()
                return@launch
            }
            if (singBox !== engine) return@launch
            advance(VpnNotifications.Stage.Tunnel)
            // Verify before bridging, like Xray: the TUN captures
            // other apps' traffic but nothing forwards it until the
            // exit decision. sing-box is a child process serving
            // SOCKS now; hev/zeptun bridges the TUN onto it.
            verifyExitThen(socksPort) {
                if (!bridge(descriptor, socksPort, tunMtu, pipeline = true)) return@verifyExitThen
                VpnManager.activeSocksPort = socksPort
                finishConnected()
            }
        }
    }

    private fun engineFailed(res: Int, reason: String?): String =
        reason?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { getString(R.string.engine_failed_with_reason, getString(res), it.take(240)) }
            ?: getString(res)

    private fun coreStartError(error: String? = XrayController.lastError): String {
        val raw = error ?: return getString(R.string.core_start_failed)

        Regex("failed to (?:check|load) code ([^ ]+) from ([^ :]+)").find(raw)?.let { m ->
            return getString(R.string.core_geo_code_missing, m.groupValues[1], m.groupValues[2])
        }

        Regex("failed to open (geoip[^ :]*\\.dat|geosite[^ :]*\\.dat)").find(raw)?.let { m ->
            return getString(R.string.core_geo_file_missing, m.groupValues[1])
        }
        return getString(R.string.core_start_failed_reason, raw.take(240))
    }

    private fun startEngineProxyOnly(configJson: String, settings: AppSettings) {
        killSwitchEnabled = false
        sessionIntent = false
        VpnManager.activeSessionHasTun = false
        VpnManager.setActiveKind(kind)
        val dns = kind == VpnManager.KIND_DNS_TUNNEL || kind == VpnManager.KIND_MASTERDNS
        val mtu = dev.vexa.vpn.domain.config.DnsMtuValidation.effectiveTunMtu(settings.vpnMtu, chain = false, dnsTunnel = dns)
        when (kind) {
            VpnManager.KIND_PSIPHON -> startPsiphon(configJson, null, mtu)
            VpnManager.KIND_DNS_TUNNEL -> startDnsTunnel(configJson, null, mtu, settings)
            VpnManager.KIND_MASTERDNS -> startMasterDns(configJson, null, mtu, settings)
            VpnManager.KIND_TOR -> startTor(settings, null, mtu)
            VpnManager.KIND_SSH -> startSsh(configJson, null, mtu, settings)
            VpnManager.KIND_AETHER -> startAether(configJson, null, mtu)
            VpnManager.KIND_LANTERN -> startLantern(null, mtu, lanternTagOf(configJson))
            VpnManager.KIND_GEPH -> startGeph(null, mtu, configJson)
            VpnManager.KIND_FIREFOX -> startFirefox(null, mtu, configJson)
            StartPlanner.KIND_RAKHSH -> startRakhsh(configJson, null, mtu)
        }
    }

    /**
     * The stored proxy-only credentials, generating and
     * persisting any blank half first (through the container
     * repository, so the settings UI flow sees the same pair
     * the proxy will demand). Falls back to the generated pair
     * in memory if persistence fails, rather than starting an
     * open proxy the user believes is password-protected.
     */
    private fun storedLocalProxyCredentials(
        settings: AppSettings,
    ): dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials {
        dev.vexa.vpn.domain.config.LocalProxyAuth.storedCredentials(settings)
            ?.let { return it }
        val generated =
            dev.vexa.vpn.domain.config.LocalProxyAuth.withGeneratedCredentials(settings)
        val persisted = runCatching {
            val repo = (application as dev.vexa.vpn.VexaApp)
                .container.settingsRepository
            repo.update {
                dev.vexa.vpn.domain.config.LocalProxyAuth.withGeneratedCredentials(it)
            }
            dev.vexa.vpn.domain.config.LocalProxyAuth
                .storedCredentials(repo.settings.value)
        }.getOrNull()
        return persisted
            ?: dev.vexa.vpn.domain.config.LocalProxyAuth.storedCredentials(generated)
            ?: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials(
                dev.vexa.vpn.domain.config.LocalProxyAuth.DEFAULT_USER,
                dev.vexa.vpn.domain.config.LocalProxyAuth.generatedPassword(),
            )
    }

    private fun startProxyOnly(configJson: String, socksPort: Int) {
        killSwitchEnabled = false
        sessionIntent = false
        VpnManager.activeSessionHasTun = false
        VpnManager.setActiveKind(kind)
        advance(VpnNotifications.Stage.Engine)
        val secured = ported(configJson, socksPort)
        if (secured == null || !XrayController.start(secured, openFrontPort(socksPort))) {
            VpnManager.onError(coreStartError())
            stopEverything()
            return
        }
        onXrayStarted()
        VpnManager.activeSocksPort = socksPort
        verifyExitThen(socksPort) { finishConnected() }
    }

    private fun vpnDnsServers(value: String, ipv6: Boolean): List<String> =
        dev.vexa.vpn.domain.config.DnsMtuValidation.sanitizeDnsServers(value, ipv6)

    private fun startXray(configJson: String, preferredPort: Int, descriptor: ParcelFileDescriptor, tunMtu: Int) {
        if (tun !== descriptor) {
            LogBus.append("I/Stale Xray start dropped; its TUN is no longer the live one")
            return
        }
        val socksPort = freePairFor(preferredPort)
        val secured = ported(configJson, socksPort)
        if (secured == null || !XrayController.start(secured, openFrontPort(socksPort))) {
            VpnManager.onError(coreStartError())
            stopEverything()
            return
        }
        onXrayStarted()

        // Verify before bridging: the TUN captures other apps'
        // traffic but nothing forwards it until the exit decision.
        verifyExitThen(socksPort) {
            if (!bridge(descriptor, socksPort, tunMtu, pipeline = true)) return@verifyExitThen
            VpnManager.activeSocksPort = socksPort
            finishConnected()
        }
    }

    /** The session internal socket token; never absent. */
    private fun internalAuth(): dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials =
        dev.vexa.vpn.domain.config.InternalSocketAuth.ensure()

    /**
     * Front config on [port], every loopback inbound secured.
     * Null = fail closed: the caller must not start the core.
     * With no front pair (proxy-only password off) the front
     * itself is the one deliberate open inbound; everything
     * else still takes the internal token.
     */
    private fun ported(json: String, port: Int): String? {
        val moved = XrayJsonBuilder.withLocalPorts(json, LocalPorts.XRAY_SOCKS, port)
        val credentials = localAuth ?: internalAuth()
        return dev.vexa.vpn.domain.config.LocalProxyAuth.secureXray(
            moved, credentials, port,
            openPort = if (localAuth == null) port else null,
        )
    }

    /** Open-front port to hand the transform, when applicable. */
    private fun openFrontPort(port: Int): Int? =
        if (localAuth == null) port else null

    /**
     * Token an inner hop must present to a carrier of [outerKind],
     * or null when that core cannot authenticate its listener
     * (random loopback port + authenticated front is the
     * mitigation; see SECURITY.md phase-B table).
     */
    private fun carrierAuthFor(
        outerKind: String?,
    ): dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials? =
        when (outerKind) {
            VpnManager.KIND_PSIPHON, VpnManager.KIND_AETHER,
            VpnManager.KIND_LANTERN, VpnManager.KIND_GEPH,
            VpnManager.KIND_DNS_TUNNEL, VpnManager.KIND_MASTERDNS,
            StartPlanner.KIND_RAKHSH -> null
            // Tor proxy, SSH, Firefox and the Xray carrier all
            // demand the internal token.
            else -> internalAuth()
        }

    private fun freePairFor(preferred: Int): Int {
        val deadline = System.currentTimeMillis() + PORT_WAIT_MS
        while (true) {
            if (LocalPortPicker.isFree(preferred) && LocalPortPicker.isFree(preferred + 1)) return preferred
            if (System.currentTimeMillis() >= deadline) break
            Thread.sleep(PORT_RETRY_MS)
        }
        return LocalPortPicker.pickPair(preferred + 2).also {
            LogBus.append("W/Engine port $preferred is taken by another app; using $it")
        }
    }

    private fun onXrayStarted() {
        autoSelectSession = AutoSelect.activate()
        lastAutoSelectedId = null
        lastAutoExitGeneration = -1
        if (!autoSelectSession) return
        LogBus.append("I/Auto-select: started over ${AutoSelect.session.value?.memberProfiles?.size ?: 0} servers")
        watchNetworkChanges()
    }

    private fun pollAutoSelect() {
        val events = AutoSelect.poll()
        val session = AutoSelect.session.value ?: return
        val container = (application as dev.vexa.vpn.VexaApp).container
        val selectedId = session.selectedProfileId ?: return
        container.configRepository.rememberAutoSelectPick(session.profileId, selectedId)
        val picked = container.configRepository.profile(selectedId) ?: return
        val label = getString(R.string.auto_notif_remark, picked.name)
        events.forEach { e ->
            val from = session.memberProfiles[e.from]?.let { container.configRepository.profile(it)?.name } ?: e.from
            val to = session.memberProfiles[e.to]?.let { container.configRepository.profile(it)?.name } ?: e.to
            LogBus.append("I/Auto-select: ${e.reason} $from -> $to")
        }
        // A member switch changes the exit underneath a Connected
        // session: re-verify before announcing the new member.
        // The first observation is the initial pick the connect
        // gate already verified, not a switch.
        val switched = connected && (
            (lastAutoSelectedId == null && session.exitGeneration > 0) ||
                (lastAutoSelectedId != null &&
                    (selectedId != lastAutoSelectedId ||
                        session.exitGeneration != lastAutoExitGeneration ||
                        events.isNotEmpty()))
            )
        lastAutoSelectedId = selectedId
        lastAutoExitGeneration = session.exitGeneration
        if (switched) {
            reverifyExit(ExitReverification.Trigger.AutoSelectSwitch) {
                if (connected && (label != remark || picked.engineLabel != engineName)) {
                    remark = label
                    engineName = picked.engineLabel
                    VpnManager.onConnected(remark)
                }
            }
        } else if (connected && (label != remark || picked.engineLabel != engineName)) {
            remark = label
            engineName = picked.engineLabel
            VpnManager.onConnected(remark)
        }
    }

    private fun watchNetworkChanges() {
        if (networkWatch != null) return
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            private var current: android.net.Network? = null
            private var pending: Job? = null

            override fun onAvailable(network: android.net.Network) {
                val previous = current
                current = network

                if (previous == null || previous == network) return
                pending?.cancel()

                pending = scope.launch {
                    delay(NETWORK_SETTLE_MS)
                    LogBus.append("I/Auto-select: network changed, re-measuring every server")
                    AutoSelect.networkChanged()
                }
            }
        }
        UnderlyingNetwork.watch(this, callback)
            .onSuccess { networkWatch = callback }
            .onFailure { Log.w(TAG, "network watch unavailable", it) }
    }

    private fun stopAutoSelectSession() {
        networkWatch?.let { UnderlyingNetwork.unwatch(this, it) }
        networkWatch = null
        if (autoSelectSession) AutoSelect.end()
        autoSelectSession = false
    }

    private fun aetherSettingsOf(configJson: String): dev.vexa.vpn.domain.config.AetherProfile? = runCatching {
        kotlinx.serialization.json.Json.decodeFromString(dev.vexa.vpn.domain.config.AetherProfile.serializer(), configJson)
    }.getOrNull()

    private fun startAether(configJson: String, descriptor: ParcelFileDescriptor?, tunMtu: Int) {
        val settings = aetherSettingsOf(configJson)
        if (settings == null) {
            VpnManager.onError(getString(R.string.config_invalid)); stopEverything(); return
        }
        val controller = AetherController(this)
        aether = controller
        val enginePort = LocalPortPicker.pickRandom()
        val port = freePairFor(localProxyPort)
        val egress = XrayJsonBuilder.aetherEgress(
            LocalPortPicker.pickRandom(setOf(enginePort, port, port + 1)),
            settings,
        )
        val front = runCatching { StartPlanner(this).engineFront(enginePort, udp = true, egress = egress) }
            .onFailure { Log.e(TAG, "the routing front could not be built", it) }
            .getOrNull()
        val securedFront = front?.let { ported(it, port) }
        if (securedFront == null ||
            !FrontCore.start(this, securedFront, openFrontPort(port))
        ) {
            VpnManager.onError(coreStartError(FrontCore.lastError))
            stopEverything(); return
        }
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val arguments = dev.vexa.vpn.domain.config.AetherCommand.build(
                settings, enginePort, controller.configPath, upstream = egress.upstream,
            )
            if (!controller.start(arguments) || !controller.awaitReady(enginePort, settings.readyBudgetMs)) {
                if (aether !== controller) return@launch
                VpnManager.onError(controller.failureMessage())
                stopEverything(); return@launch
            }
            if (aether !== controller) return@launch
            verifyExitThen(port) {
                if (descriptor != null) {
                    if (!bridge(descriptor, port, tunMtu, pipeline = true)) return@verifyExitThen
                } else {
                    advance(VpnNotifications.Stage.Engine)
                }
                VpnManager.activeSocksPort = port
                finishConnected()
            }
        }
    }

    private fun startAetherEngine(
        configJson: String,
        upstreamPort: Int?,
        tcpOnlyUpstream: Boolean,
        outer: Boolean,
        // Token for an authenticated carrier; null when the
        // carrier core cannot authenticate.
        upstreamAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials? = null,
        onReady: (Int) -> Unit,
    ) {
        val settings = aetherSettingsOf(configJson) ?: return onReady(-1)
        if (tcpOnlyUpstream && !settings.overMasque) {
            VpnManager.onError(getString(R.string.crosschain_udp_unsupported, "WireGuard", engineLabel(crossOuterKind)))
            stopEverything(); return
        }
        val controller = AetherController(this)
        if (outer) outerAether = controller else aether = controller
        val enginePort = LocalPortPicker.pickRandom(setOfNotNull(upstreamPort))
        val carrier = upstreamPort?.let {
            val userinfo = upstreamAuth?.let { auth -> "${auth.user}:${auth.pass}@" }.orEmpty()
            "socks5://$userinfo" + "127.0.0.1:$it"
        }
        val handshake = carrier != null && settings.carrierIsHandshake
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val arguments = dev.vexa.vpn.domain.config.AetherCommand.build(
                settings,
                enginePort,
                controller.configPath,
                upstream = carrier.takeUnless { handshake },
                handshakeVia = carrier.takeIf { handshake },
                tcpOnlyUpstream = tcpOnlyUpstream && !handshake,
            )
            val ok = controller.start(arguments) && controller.awaitReady(enginePort, settings.readyBudgetMs)
            if ((if (outer) outerAether else aether) !== controller) return@launch
            if (ok) {
                onReady(enginePort)
            } else {
                VpnManager.onError(controller.failureMessage())
                stopEverything()
            }
        }
    }

    /** The pinned radiance server tag from the engine config; blank = auto-select. */
    private fun lanternTagOf(configJson: String): String = runCatching {
        kotlinx.serialization.json.Json.decodeFromString(
            dev.vexa.vpn.domain.config.ProfileSource.Lantern.serializer(), configJson,
        ).serverTag
    }.getOrDefault("")

    private fun startLantern(descriptor: ParcelFileDescriptor?, tunMtu: Int, serverTag: String) {
        val controller = LanternController(this)
        lantern = controller
        // Backend ports are ephemeral, not the well-known
        // LocalPorts slots: Lantern's listeners take no
        // password, so a predictable port would bypass the
        // authenticated front (see LocalPortPicker.pickRandom).
        val port = LocalPortPicker.pickRandom()
        val httpPort = LocalPortPicker.pickRandom(setOf(port))
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (!controller.start(port, httpPort, serverTag) || !controller.awaitReady()) {
                if (lantern !== controller) return@launch
                VpnManager.onError(controller.failureMessage())
                stopEverything(); return@launch
            }
            if (lantern !== controller) return@launch
            bridgeEngine(descriptor, port, tunMtu)
        }
    }

    /** Lantern as a cross-chain carrier: ready means its SOCKS port carries traffic. */
    private fun startLanternEngine(outer: Boolean, serverTag: String, onReady: (Int) -> Unit) {
        val controller = LanternController(this)
        if (outer) outerLantern = controller else lantern = controller
        // Backend ports are ephemeral, not the well-known
        // LocalPorts slots: Lantern's listeners take no
        // password, so a predictable port would bypass the
        // authenticated front (see LocalPortPicker.pickRandom).
        val port = LocalPortPicker.pickRandom()
        val httpPort = LocalPortPicker.pickRandom(setOf(port))
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = controller.start(port, httpPort, serverTag) && controller.awaitReady()
            if ((if (outer) outerLantern else lantern) !== controller) return@launch
            if (ok) {
                onReady(port)
            } else {
                VpnManager.onError(controller.failureMessage())
                stopEverything()
            }
        }
    }

    /** The Geph profile (with its unsealed secret) from the engine config. */
    private fun gephProfileOf(configJson: String): dev.vexa.vpn.domain.config.GephProfile? =
        runCatching {
            kotlinx.serialization.json.Json.decodeFromString(
                dev.vexa.vpn.domain.config.GephProfile.serializer(), configJson,
            )
        }.getOrNull()?.takeIf { it.isValid }

    private fun startGeph(descriptor: ParcelFileDescriptor?, tunMtu: Int, configJson: String) {
        val profile = gephProfileOf(configJson)
        if (profile == null) {
            VpnManager.onError(getString(R.string.config_invalid)); stopEverything(); return
        }
        if (!GephController.isSupported(this)) {
            VpnManager.onError(getString(R.string.geph_missing)); stopEverything(); return
        }
        val controller = GephController(this)
        geph = controller
        // Ephemeral backend port (see Lantern above) and no
        // HTTP listener at all: the front only dials Geph's
        // SOCKS port, so an unauthenticated HTTP proxy on
        // loopback would be pure extra surface.
        val port = LocalPortPicker.pickRandom()
        val httpPort = 0
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (!controller.start(profile, port, httpPort) || !controller.awaitReady()) {
                if (geph !== controller) return@launch
                VpnManager.onError(controller.failureMessage())
                stopEverything(); return@launch
            }
            if (geph !== controller) return@launch
            bridgeEngine(descriptor, port, tunMtu)
        }
    }

    /** Geph as a cross-chain carrier: ready means its SOCKS port carries traffic. */
    private fun startGephEngine(outer: Boolean, configJson: String, onReady: (Int) -> Unit) {
        val profile = gephProfileOf(configJson)
        if (profile == null || !GephController.isSupported(this)) {
            VpnManager.onError(
                getString(if (profile == null) R.string.config_invalid else R.string.geph_missing),
            )
            stopEverything(); return
        }
        val controller = GephController(this)
        if (outer) outerGeph = controller else geph = controller
        // Ephemeral backend port (see Lantern above) and no
        // HTTP listener at all: the front only dials Geph's
        // SOCKS port, so an unauthenticated HTTP proxy on
        // loopback would be pure extra surface.
        val port = LocalPortPicker.pickRandom()
        val httpPort = 0
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = controller.start(profile, port, httpPort) && controller.awaitReady()
            if ((if (outer) outerGeph else geph) !== controller) return@launch
            if (ok) {
                onReady(port)
            } else {
                VpnManager.onError(controller.failureMessage())
                stopEverything()
            }
        }
    }





    /** Firefox edge pin + subscription id from the engine config. */
    private fun firefoxConfigOf(
        configJson: String,
    ): Pair<String, dev.vexa.vpn.domain.config.FirefoxProfile>? =
        runCatching {
            val wrapper = org.json.JSONObject(configJson)
            val profile = kotlinx.serialization.json.Json.decodeFromString(
                dev.vexa.vpn.domain.config.FirefoxProfile.serializer(),
                wrapper.getJSONObject("profile").toString(),
            )
            wrapper.optString("subscriptionId") to profile
        }.getOrNull()?.takeIf { it.second.isValid }

    private fun newFirefoxController(
        subscriptionId: String,
        profile: dev.vexa.vpn.domain.config.FirefoxProfile,
        upstreamSocksPort: Int? = null,
        upstreamAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials? = null,
    ): FirefoxController? {
        val repository = (application as dev.vexa.vpn.VexaApp)
            .container.configRepository
        val auth = repository.storedFirefoxAuth(subscriptionId) ?: return null
        return FirefoxController(
            context = this@VexaVpnService,
            profile = profile,
            initialAuth = auth,
            protect = { socket -> runCatching { protect(socket) }.getOrDefault(false) },
            onAuthUpdated = { updated -> repository.saveFirefoxAuth(subscriptionId, updated) },
            upstreamSocksPort = upstreamSocksPort,
            localAuth = internalAuth(),
            upstreamAuth = upstreamAuth,
        )
    }

    private fun startFirefox(descriptor: ParcelFileDescriptor?, tunMtu: Int, configJson: String) {
        val (subscriptionId, profile) = firefoxConfigOf(configJson) ?: run {
            VpnManager.onError(getString(R.string.config_invalid)); stopEverything(); return
        }
        val controller = newFirefoxController(subscriptionId, profile) ?: run {
            VpnManager.onError(getString(R.string.firefox_missing)); stopEverything(); return
        }
        firefox = controller
        val port = LocalPortPicker.pickRandom()
        dev.vexa.vpn.domain.config.InternalSocketAuth
            .registerPort(port, internalAuth())
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (!controller.start(port) || !controller.awaitReady(port)) {
                if (firefox !== controller) return@launch
                VpnManager.onError(controller.failureMessage())
                stopEverything(); return@launch
            }
            if (firefox !== controller) return@launch
            bridgeEngine(descriptor, port, tunMtu, udp = false, engineAuth = internalAuth())
        }
    }

    /**
     * Firefox as a cross-chain hop: ready means its SOCKS port
     * carries traffic. As the inner hop ([upstreamSocksPort] set)
     * the bridge dials its edge through the carrier -- the
     * Firefox-over-Aether shape; as the carrier it dials direct.
     */
    private fun startFirefoxEngine(
        outer: Boolean,
        configJson: String,
        upstreamSocksPort: Int? = null,
        upstreamAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials? = null,
        onReady: (Int) -> Unit,
    ) {
        val parsed = firefoxConfigOf(configJson)
        val controller = parsed?.let { (subscriptionId, profile) ->
            newFirefoxController(subscriptionId, profile, upstreamSocksPort, upstreamAuth)
        }
        if (controller == null) {
            VpnManager.onError(
                getString(
                    if (parsed == null) R.string.config_invalid else R.string.firefox_missing,
                ),
            )
            stopEverything(); return
        }
        if (outer) outerFirefox = controller else firefox = controller
        val port = LocalPortPicker.pickRandom()
        dev.vexa.vpn.domain.config.InternalSocketAuth
            .registerPort(port, internalAuth())
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = controller.start(port) && controller.awaitReady(port)
            if ((if (outer) outerFirefox else firefox) !== controller) return@launch
            if (ok) {
                onReady(port)
            } else {
                VpnManager.onError(controller.failureMessage())
                stopEverything()
            }
        }
    }

    /**
     * Rakhsh (mosi VPN) on its JNI core from the store (librakhsh_jni.so,
     * native/rakhsh-jni): the profile's entry TOML is written to a
     * private runtime file with its route promoted to primary (the
     * other routes stay as failover links) and the loopback mixed
     * inbound moved to this run's SOCKS port, then the core is started
     * on that file and the TUN bridged onto its SOCKS port through the
     * usual routing front once traffic provably flows. A missing core
     * is an explicit error, never a fake connection.
     */
    private fun startRakhsh(configJson: String, descriptor: ParcelFileDescriptor?, tunMtu: Int) {
        startRakhshEngine(configJson) { port ->
            if (port <= 0) stopEverything()
            else bridgeEngine(descriptor, port, tunMtu, udp = true)
        }
    }

    /**
     * Rakhsh as a chain carrier (or standalone): ready means its
     * mixed SOCKS port provably carries traffic. The lanes dial
     * the peer direct -- there is no upstream option -- so Rakhsh
     * can carry a chain but can never be the exit hop. One native
     * runtime exists, so it also cannot be both hops at once.
     */
    private fun startRakhshEngine(configJson: String, onReady: (Int) -> Unit) {
        val wrapper = runCatching { JSONObject(configJson) }.getOrNull()
        val toml = wrapper?.optString("toml").orEmpty()
        val carrier = wrapper?.optString("carrier").orEmpty()
        val address = wrapper?.optString("address").orEmpty()
        if (toml.isBlank() || carrier.isBlank() || address.isBlank()) {
            VpnManager.onError(getString(R.string.config_invalid)); onReady(-1); return
        }
        if (!RakhshNativeBridge.isSupported(this)) {
            VpnManager.onError(getString(R.string.rakhsh_missing)); onReady(-1); return
        }
        advance(VpnNotifications.Stage.Engine)
        val mark = startMark
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // Random port: the Rakhsh core cannot authenticate
            // its mixed inbound (phase-B skip), so it must not
            // sit at a predictable slot behind the front.
            val port = LocalPortPicker.pickRandom()
            val runtime = try {
                val dir = java.io.File(filesDir, "rakhsh").apply { mkdirs() }
                val file = java.io.File(dir, "entry.runtime.toml")
                val effective = dev.vexa.vpn.data.config.RakhshToml.rewriteListenPort(
                    dev.vexa.vpn.data.config.RakhshToml.promote(
                        toml,
                        dev.vexa.vpn.data.config.RakhshToml.Route(carrier, address),
                    ),
                    port,
                )
                file.writeText(effective, Charsets.UTF_8)
                // Owner-only: the runtime copy holds the tunnel secrets.
                file.setReadable(false, false); file.setReadable(true, true)
                file.setWritable(false, false); file.setWritable(true, true)
                file
            } catch (e: Exception) {
                Log.e(TAG, "rakhsh runtime config could not be written", e)
                null
            }
            if (runtime == null) {
                VpnManager.onError(getString(R.string.rakhsh_invalid, "runtime config"))
                onReady(-1); return@launch
            }
            rakhshConfigFile = runtime
            if (stopRequests.get() != mark) {
                runCatching { runtime.delete() }
                return@launch
            }
            val rc = RakhshNativeBridge.start(this@VexaVpnService, runtime.absolutePath)
            if (rc != 0) {
                Log.e(TAG, "rakhsh core refused to start (code $rc)")
                VpnManager.onError(
                    if (rc == RakhshNativeBridge.LOAD_FAILED) {
                        getString(R.string.rakhsh_missing)
                    } else {
                        getString(R.string.rakhsh_start_failed, rc)
                    },
                )
                onReady(-1); return@launch
            }
            rakhshStarted = true
            if (!awaitRakhshReady(port, mark)) {
                if (stopRequests.get() != mark) return@launch
                VpnManager.onError(getString(R.string.rakhsh_timeout))
                onReady(-1); return@launch
            }
            if (stopRequests.get() != mark || !rakhshStarted) return@launch
            onReady(port)
        }
    }

    /**
     * Waits until the core's SOCKS port provably carries traffic (the
     * inbound can open before a lane is up), like Lantern's readiness
     * proof. False on timeout or when this session was superseded.
     */
    private fun awaitRakhshReady(port: Int, mark: Int): Boolean {
        val end = System.currentTimeMillis() + RAKHSH_READY_BUDGET_MS
        while (System.currentTimeMillis() < end) {
            if (stopRequests.get() != mark) return false
            val accepting = runCatching {
                java.net.Socket().use {
                    it.connect(java.net.InetSocketAddress("127.0.0.1", port), 300)
                }
            }.isSuccess
            if (accepting && TunnelReadiness.verify(port, timeoutMs = 6_000)) return true
            runCatching { Thread.sleep(1_000) }
        }
        return false
    }

    private fun stopRakhsh() {
        if (rakhshStarted) {
            rakhshStarted = false
            RakhshNativeBridge.stop()
        }
        rakhshConfigFile?.let { runCatching { it.delete() } }
        rakhshConfigFile = null
    }

    private fun startPsiphon(configJson: String, descriptor: ParcelFileDescriptor?, tunMtu: Int) {
        val socksPort = java.util.concurrent.atomic.AtomicInteger(0)
        val bridged = java.util.concurrent.atomic.AtomicBoolean(false)
        val generation = tunnelGeneration
        val controller = PsiphonController(
            service = this,
            configJson = configJson,
            onSocksPort = { port -> socksPort.set(port) },
            onEstablished = {
                if (generation == startGeneration.get() &&
                    bridged.compareAndSet(false, true)
                ) bridgeEngine(descriptor, socksPort.get(), tunMtu)
            },
            onStopped = { reason ->
                if (generation == startGeneration.get()) onTunnelFailed(reason)
            },
        )
        psiphon = controller
        if (!controller.start()) stopEverything()
        else armConnectDeadline("Psiphon", PSIPHON_CONNECT_TIMEOUT_MS) { !bridged.get() }
    }

    private fun bridgeEngine(
        descriptor: ParcelFileDescriptor?,
        enginePort: Int,
        tunMtu: Int,
        onion: Boolean = false,
        unreachable: Int? = null,
        udp: Boolean = false,
        // Token the front presents to an authenticated engine
        // hop (Firefox/SSH/Tor proxy); null for cores that
        // cannot authenticate their listener.
        engineAuth: dev.vexa.vpn.domain.config.LocalProxyAuth.Credentials? = null,
    ) {
        if (descriptor != null && tun !== descriptor) {
            // Engine from a superseded session came up late:
            // bridging it would restart the front core under the
            // live session. Drop it without touching state.
            LogBus.append("I/Stale engine bridge dropped; its TUN is no longer the live one")
            return
        }
        if (enginePort <= 0) {
            VpnManager.onError(
                if (kind == VpnManager.KIND_CROSS_CHAIN) {
                    getString(
                        R.string.chain_exit_failed,
                        crossInnerName.ifBlank { engineLabel(crossInnerKind) },
                    )
                } else {
                    getString(R.string.crosschain_inner_failed)
                },
            )
            stopEverything(); return
        }
        val front = runCatching {
            StartPlanner(this).engineFront(enginePort, onion, udp, engineAuth = engineAuth)
        }
            .onFailure { Log.e(TAG, "the routing front could not be built", it) }
            .getOrNull()
        val port = freePairFor(localProxyPort)
        val securedFront = front?.let { ported(it, port) }
        if (securedFront == null ||
            !FrontCore.start(this, securedFront, openFrontPort(port))
        ) {
            VpnManager.onError(coreStartError(FrontCore.lastError))
            stopEverything(); return
        }
        if (unreachable != null && !TunnelReadiness.verify(port)) {
            VpnManager.onError(getString(unreachable))
            stopEverything(); return
        }
        // Verify the exit through the front SOCKS before bridging
        // the TUN: until the decision, other apps' traffic is
        // captured by the TUN but forwarded nowhere.
        verifyExitThen(port) {
            if (descriptor != null) {
                if (!bridge(descriptor, port, tunMtu, pipeline = true)) return@verifyExitThen
            } else {
                advance(VpnNotifications.Stage.Engine)
            }
            VpnManager.activeSocksPort = port
            finishConnected()
        }
    }

    private fun bridge(
        descriptor: ParcelFileDescriptor,
        socksPort: Int,
        tunMtu: Int,
        pipeline: Boolean = false,
    ): Boolean {
        if (tun !== descriptor) {
            LogBus.append("I/Stale TUN bridge dropped; a newer session owns the interface")
            return false
        }
        advance(VpnNotifications.Stage.Engine)

        val startHev = {
            HevTunCore.start(
                context = this@VexaVpnService,
                tun = descriptor,
                socksPort = socksPort,
                mtu = tunMtu,
                ipv4 = hevIpv4,
                ipv6 = hevIpv6,
                preferIpv6 = hevIpv6 != null,
                socksUser = localAuth?.user,
                socksPass = localAuth?.pass,
                pipeline = pipeline,
                logLevel = hevLogLevel,
                rwTimeout = hevRwTimeout,
            )
        }
        var onZepTun = false
        val ok = if (useZepTun) {
            onZepTun = ZepTunCore.start(
                service = this,
                tun = descriptor,
                socksPort = socksPort,
                mtu = tunMtu,
                ipv4 = hevIpv4,
                ipv6 = hevIpv6,
                socksUser = localAuth?.user,
                socksPass = localAuth?.pass,
                pipeline = pipeline,
                logLevel = hevLogLevel,
                rwTimeout = hevRwTimeout,
            )
            if (onZepTun) {
                LogBus.append("I/tun zeptun ${ZepTunCore.version} carrying the tunnel")
                true
            } else {
                Log.w(TAG, "zeptun did not start; falling back to hev")
                LogBus.append("W/tun zeptun did not start, falling back to hev")
                startHev()
            }
        } else {
            startHev()
        }

        if (ok && onZepTun) {
            scope.launch {
                kotlinx.coroutines.delay(ZEPTUN_PROOF_MS)
                if (tun !== descriptor) return@launch
                if (!ZepTunCore.carryingTraffic()) {
                    LogBus.append("W/tun zeptun carried nothing (${ZepTunCore.stats()}), switching to hev")
                    Log.w(TAG, "zeptun carried nothing (${ZepTunCore.stats()}); switching to hev")
                    ZepTunCore.stop()
                    if (!startHev()) {
                        VpnManager.onError(getString(R.string.engine_failed_tunnel))
                        stopEverything()
                    }
                }
            }
        }

        if (!ok) {
            VpnManager.onError(getString(R.string.engine_failed_tunnel))
            stopEverything()
        } else {
            advance(VpnNotifications.Stage.Tunnel)
        }
        return ok
    }

    private fun advance(next: VpnNotifications.Stage) {
        if (connected) return
        stage = next
        runCatching { notify(connectingNotification()) }
        VexaWidgetProvider.refresh(this, force = true)
    }

    private fun connectingNotification(): android.app.Notification =
        notifications.build(
            server = remark,
            phase = VpnNotifications.Phase.Connecting(stage),
            protocolLabel = protocolLabel(),
            livePromotion = livePromotion,
        )

    private fun protocolLabel(): String {
        val label = when (kind) {
            VpnManager.KIND_PSIPHON -> "Psiphon"
            VpnManager.KIND_DNS_TUNNEL -> "DNS"
            VpnManager.KIND_MASTERDNS -> "MasterDNS"
            VpnManager.KIND_TOR -> "Tor"
            VpnManager.KIND_SSH -> "SSH"
            VpnManager.KIND_OPENCONNECT -> "OpenConnect"
            VpnManager.KIND_SINGBOX -> "sing-box"
            VpnManager.KIND_IKEV2 -> "IKEv2"
            VpnManager.KIND_AETHER -> "Aether"
            VpnManager.KIND_LANTERN -> "Lantern"
            VpnManager.KIND_GEPH -> "Geph"
            VpnManager.KIND_FIREFOX -> "Firefox"
            StartPlanner.KIND_RAKHSH -> "Rakhsh"

            VpnManager.KIND_CROSS_CHAIN ->
                "${engineLabel(crossInnerKind)} → ${engineLabel(crossOuterKind)}"
            else -> engineName
        }
        return if (proxyOnly) "$label · Proxy" else label
    }

    private fun engineLabel(k: String?): String = when (k) {
        VpnManager.KIND_PSIPHON -> "Psiphon"
        VpnManager.KIND_DNS_TUNNEL -> "DNS"
        VpnManager.KIND_MASTERDNS -> "MasterDNS"
        VpnManager.KIND_TOR -> "Tor"
        VpnManager.KIND_SSH -> "SSH"
        VpnManager.KIND_AETHER -> "Aether"
        VpnManager.KIND_LANTERN -> "Lantern"
        VpnManager.KIND_GEPH -> "Geph"
        VpnManager.KIND_FIREFOX -> "Firefox"
        StartPlanner.KIND_RAKHSH -> "Rakhsh"
        else -> "Xray"
    }

    /**
     * Expectation for this session's exit. Pinned exit countries
     * come from the engine config itself; the server country from
     * the active profile, but only when that profile is plainly
     * the one being started (not auto-select, not a chain whose
     * exit is its inner hop, remark matching) — otherwise the
     * expectation would be a guess, and a guessed expectation
     * failing closed is worse than the weaker any-exit check.
     */
    private fun exitExpectationFor(
        configJson: String,
        kind: String,
    ): ExitVerification.Expectation {
        val pinned = when (kind) {
            VpnManager.KIND_PSIPHON -> runCatching {
                JSONObject(configJson).optString("EgressRegion")
            }.getOrNull()
            VpnManager.KIND_GEPH -> gephProfileOf(configJson)?.exitCountry
            VpnManager.KIND_FIREFOX -> firefoxConfigOf(configJson)?.second?.countryCode
                ?.takeUnless { it.equals("REC", ignoreCase = true) }
            else -> null
        }
        val profile = runCatching {
            (application as dev.vexa.vpn.VexaApp)
                .container.configRepository.activeProfile()
        }.getOrNull()
        val plainProfile = profile?.takeIf {
            !it.isAutoSelect && !it.isProxyChain && !it.isCrossChain &&
                (remark.isBlank() || remark == it.name)
        }
        // The one exception: a standalone DoH profile is DNS-only
        // with direct egress by design, so its exit IP equals the
        // direct IP and AnyExit would always reject it. Only this
        // profile type gets the DnsOnly expectation; every other
        // engine keeps the not-direct check.
        if (kind == VpnManager.KIND_XRAY &&
            plainProfile?.dnsTunnelSettings()?.isDohOnly == true
        ) {
            return ExitVerification.Expectation(
                strength = ExitVerification.Strength.DnsOnly,
            )
        }
        val serverCountry = plainProfile
            ?.let { dev.vexa.vpn.domain.config.ProfileCountry.of(it) }
        return ExitVerification.expectationFor(kind, pinned, serverCountry)
    }

    /**
     * Pre-connect direct-IP baseline, captured while this app's
     * sockets still leave direct (it is excluded from its own
     * TUN and from the kill-switch hold TUN; a previous
     * OpenConnect session is stopped before startTunnel runs).
     * The lookup services are the ones the app already queries
     * for IP details while disconnected. A failed capture only
     * weakens the check to country/reachability; it never blocks
     * the connect by itself.
     */
    private fun captureDirectIpBaseline(generation: Int, blocking: Boolean = false) {
        directIpJob?.cancel()
        directIpBaseline = null
        if (blocking) {
            directIpBaseline = kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                dev.vexa.vpn.data.net.ExitProbe
                    .fetch(socksPort = null, budgetMs = DIRECT_BASELINE_BUDGET_MS)?.ip
            }
            return
        }
        directIpJob = scope.launch(Dispatchers.IO) {
            val ip = dev.vexa.vpn.data.net.ExitProbe
                .fetch(socksPort = null, budgetMs = DIRECT_BASELINE_BUDGET_MS)?.ip
            if (generation == tunnelGeneration) directIpBaseline = ip
        }
    }

    /**
     * The verified-exit gate. [socksPort] is the tunnel's local
     * SOCKS; null means the tunnel carries this app itself
     * (OpenConnect), so a plain socket already exits through it.
     * [onVerified] runs only after the observed exit matches the
     * session expectation; callers bridge the TUN and announce
     * Connected inside it, so for bridged engines (Xray, sing-box
     * behind hev/zeptun, engine fronts) other apps' traffic stays
     * captured-but-unforwarded (held) until the decision.
     * OpenConnect is pre-held on a blocking TUN during its
     * handshake, but once its TUN is up libopenconnect owns the
     * fd and traffic flows through the tunnel during the probe;
     * Connected is still not announced, and a failed decision
     * holds traffic via the kill-switch TUN.
     */
    private fun verifyExitThen(socksPort: Int?, onVerified: () -> Unit) {
        val generation = tunnelGeneration
        val sessionId = VpnManager.status.value.sessionId
        if (exitVerifiedGeneration == generation) {
            onVerified()
            return
        }
        if (exitVerifyingGeneration == generation) return
        exitVerifyingGeneration = generation
        advance(VpnNotifications.Stage.VerifyingExit)
        LogBus.append(
            "I/Exit verification: probing the tunnel exit " +
                "(expectation=${exitExpectation.strength}" +
                (exitExpectation.countryCode?.let { " $it" } ?: "") + ")",
        )
        scope.launch(Dispatchers.IO) {
            withTimeoutOrNull(DIRECT_BASELINE_BUDGET_MS) { directIpJob?.join() }
            val exit = dev.vexa.vpn.data.net.ExitProbe.fetch(socksPort)
            val decision = ExitVerification.decide(
                exitExpectation,
                directIpBaseline,
                exit,
            )
            if (!isCurrentStart(generation) || killSwitchActive || userStop) {
                // Stopped, superseded, or a connect deadline held
                // traffic while probing: that owner decides the
                // state now; this decision must not announce or
                // tear down over it.
                LogBus.append("I/Exit verification result dropped; the session moved on")
                return@launch
            }
            when (decision) {
                is ExitVerification.Decision.Verified -> {
                    exitVerifiedGeneration = generation
                    LogBus.append(
                        "I/Exit verification: exit ${decision.exit.ip}" +
                            (decision.exit.countryCode?.let { " ($it)" } ?: "") +
                            " verified",
                    )
                    decision.unexpectedFrom?.let { listed ->
                        val actual = decision.exit.countryCode
                        LogBus.append(
                            "W/Exit country differs from the server's listed country " +
                                "($listed -> ${actual ?: "unknown"})",
                        )
                        if (actual != null) {
                            VpnManager.onWarning(
                                getString(R.string.exit_country_warning, listed, actual),
                                sessionId = sessionId,
                            )
                        }
                    }
                    onVerified()
                }
                else -> failExitVerification(decision)
            }
        }
    }

    /**
     * Fail closed on a wrong or unverifiable exit: hold traffic
     * with the kill-switch mechanism even when the kill switch
     * setting is off (a wrong exit is a security failure, not a
     * dropped tunnel), and surface the reason. The hold's retry
     * replans the same profile with backoff; the user can always
     * disconnect to stop it. Proxy-only sessions have no TUN
     * traffic to hold, so they fail with the error instead of
     * announcing a proxy whose exit is wrong.
     */
    private fun failExitVerification(decision: ExitVerification.Decision) {
        val reason = when (decision) {
            is ExitVerification.Decision.Mismatch.Country -> getString(
                R.string.exit_mismatch_country,
                decision.expected,
                decision.actual,
            )
            is ExitVerification.Decision.Mismatch.EqualsDirect ->
                getString(R.string.exit_equals_direct)
            else -> getString(R.string.exit_unverifiable)
        }
        LogBus.append("E/Exit verification failed: $reason")
        if (!proxyOnly && sessionIntent && ensureKillSwitchTun()) {
            holdTraffic(reason)
        } else {
            VpnManager.onError(reason)
            stopEverything()
        }
    }

    private fun postPrivateDnsAlert() {
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(
                VpnNotifications.ALERT_NOTIFICATION_ID,
                notifications.buildAlert(
                    getString(R.string.private_dns_title),
                    getString(R.string.private_dns_blocked),
                ),
            )
        }
    }

    /**
     * Re-verify the exit of a Connected session whose exit may
     * have changed: auto-select member switch or underlying
     * network change. Detect-and-close (traffic already flows;
     * see ExitReverification): a definite mismatch holds traffic
     * immediately, an unverifiable probe retries a bounded number
     * of times with a warning, then holds. [onVerified] runs only
     * on a verified exit. A newer re-verify supersedes an older
     * one; a stop/new session drops the result.
     */
    private fun reverifyExit(
        trigger: ExitReverification.Trigger,
        onVerified: () -> Unit = {},
    ) {
        if (!connected || userStop || killSwitchActive) return
        val generation = tunnelGeneration
        val sessionId = VpnManager.status.value.sessionId
        val socksPort = if (kind == VpnManager.KIND_OPENCONNECT) null
        else VpnManager.activeSocksPort
        if (kind != VpnManager.KIND_OPENCONNECT && socksPort == null) {
            LogBus.append(
                "W/Exit re-verification ($trigger): no SOCKS port to probe through; " +
                    "holding traffic rather than trusting the exit",
            )
            failReverify()
            return
        }
        reverifyJob?.cancel()
        reverifyJob = scope.launch(Dispatchers.IO) {
            // Let a core rebuild / member switch settle first.
            while (swappingCore) delay(SWAP_POLL_MS)
            var attempt = 0
            while (attempt < ExitReverification.MAX_ATTEMPTS) {
                attempt++
                // Bridged engines exclude this app from the TUN,
                // so the direct baseline can be recaptured on the
                // current network; OpenConnect carries the app,
                // so its pre-connect baseline is the only one.
                if (trigger == ExitReverification.Trigger.NetworkChange &&
                    kind != VpnManager.KIND_OPENCONNECT
                ) {
                    dev.vexa.vpn.data.net.ExitProbe
                        .fetch(socksPort = null, budgetMs = DIRECT_BASELINE_BUDGET_MS)
                        ?.ip?.let { directIpBaseline = it }
                }
                val exit = dev.vexa.vpn.data.net.ExitProbe.fetch(socksPort)
                val decision = ExitVerification.decide(
                    exitExpectation,
                    directIpBaseline,
                    exit,
                )
                if (!isCurrentStart(generation) || !connected ||
                    killSwitchActive || userStop
                ) {
                    LogBus.append("I/Exit re-verification result dropped; the session moved on")
                    return@launch
                }
                when (ExitReverification.actionFor(decision, attempt)) {
                    ExitReverification.Action.Continue -> {
                        val verified = decision as ExitVerification.Decision.Verified
                        LogBus.append(
                            "I/Exit re-verification ($trigger): exit ${verified.exit.ip}" +
                                (verified.exit.countryCode?.let { " ($it)" } ?: "") +
                                " verified",
                        )
                        onVerified()
                        return@launch
                    }
                    ExitReverification.Action.Retry -> {
                        LogBus.append(
                            "W/Exit re-verification ($trigger) attempt $attempt/" +
                                "${ExitReverification.MAX_ATTEMPTS}: exit unverifiable; retrying",
                        )
                        VpnManager.onWarning(
                            getString(R.string.exit_reverify_unverifiable),
                            sessionId = sessionId,
                        )
                        delay(REVERIFY_RETRY_MS)
                        if (!isCurrentStart(generation) || !connected || userStop) {
                            return@launch
                        }
                    }
                    ExitReverification.Action.Close -> {
                        LogBus.append(
                            "E/Exit re-verification ($trigger) failed: $decision; holding traffic",
                        )
                        failReverify()
                        return@launch
                    }
                }
            }
        }
    }

    /**
     * Close a session whose re-verified exit is wrong or stays
     * unverifiable: hold traffic on the blocking TUN (even with
     * the kill switch off, like the initial gate) and let the
     * retry replan; proxy-only has nothing to hold and stops.
     */
    private fun failReverify() {
        val reason = getString(R.string.exit_reverify_failed)
        if (!proxyOnly && sessionIntent && ensureKillSwitchTun()) {
            holdTraffic(reason)
        } else {
            VpnManager.onError(reason)
            stopEverything()
        }
    }

    /**
     * Session network watcher: on an underlying-network change,
     * re-check the Private DNS gate (activation is per-network)
     * and re-verify the exit. Also re-checks Private DNS when
     * link properties change on the same network. Registered for
     * every connected session, not only Xray/auto-select.
     */
    private fun watchSessionNetwork() {
        if (sessionNetworkWatch != null) return
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            private var current: android.net.Network? = null

            override fun onAvailable(network: android.net.Network) {
                val previous = current
                current = network
                if (previous == null || previous == network) return
                sessionNetworkJob?.cancel()
                sessionNetworkJob = scope.launch {
                    delay(NETWORK_SETTLE_MS)
                    if (!connected || userStop || killSwitchActive) return@launch
                    LogBus.append("I/Network changed; re-checking Private DNS and re-verifying the exit")
                    if (!recheckPrivateDns()) return@launch
                    reverifyExit(ExitReverification.Trigger.NetworkChange)
                }
            }

            override fun onLinkPropertiesChanged(
                network: android.net.Network,
                linkProperties: android.net.LinkProperties,
            ) {
                if (network != current) return
                sessionNetworkJob?.cancel()
                sessionNetworkJob = scope.launch {
                    delay(NETWORK_SETTLE_MS)
                    if (!connected || userStop || killSwitchActive) return@launch
                    recheckPrivateDns()
                }
            }
        }
        UnderlyingNetwork.watch(this, callback)
            .onSuccess { sessionNetworkWatch = callback }
            .onFailure { Log.w(TAG, "session network watch unavailable", it) }
    }

    private fun stopSessionNetworkWatch() {
        sessionNetworkJob?.cancel()
        sessionNetworkJob = null
        reverifyJob?.cancel()
        reverifyJob = null
        sessionNetworkWatch?.let { UnderlyingNetwork.unwatch(this, it) }
        sessionNetworkWatch = null
    }

    /**
     * Private DNS re-check mid-session. False when it now blocks
     * unconfirmed: traffic is held (the resolver is leaking names
     * outside the TUN) and the retry planner re-checks the gate,
     * so the hold lasts until Private DNS is off or the user
     * disconnects and confirms.
     */
    private fun recheckPrivateDns(): Boolean {
        val gate = PrivateDnsStatus.decide(this, proxyOnly)
        if (gate !is dev.vexa.vpn.domain.config.PrivateDnsGate.Decision.Block) return true
        LogBus.append(
            "E/Private DNS gate (network change): mode=${gate.snapshot.mode} " +
                "active=${gate.snapshot.active}; holding traffic",
        )
        postPrivateDnsAlert()
        val reason = getString(R.string.private_dns_blocked)
        if (!proxyOnly && sessionIntent && ensureKillSwitchTun()) {
            holdTraffic(reason)
        } else {
            VpnManager.onError(reason)
            stopEverything()
        }
        return false
    }

    private fun finishConnected() {
        if (tunnelGeneration != startGeneration.get()) {
            // An engine from a superseded session came up late.
            // The newer session owns the TUN and the state; this
            // completion must neither mark it connected nor tear
            // it down (dropLateStart would close its TUN).
            LogBus.append("I/Late engine completion from a superseded session ignored")
            return
        }
        if (sealed || stopRequests.get() != startMark) {
            dropLateStart()
            return
        }
        if (exitVerifiedGeneration != tunnelGeneration) {
            // Invariant: every engine path reaches here through
            // verifyExitThen. Refuse rather than announce an
            // unverified exit if a future path forgets the gate.
            LogBus.append("E/Connected announcement refused: exit not verified for this session")
            return
        }
        connected = true
        dev.vexa.vpn.domain.model.RouteFailoverState.reset()
        if (reconnecting) LogBus.append("I/Kill switch: reconnected; traffic flows through the VPN again")
        reconnecting = false
        stopHoldWatch()
        retryDelayMs = RETRY_FIRST_MS
        geoReloadJob?.cancel()
        geoReloadJob = scope.launch {
            dev.vexa.vpn.data.assets.GeoAutoFetch.ready.collect { reloadForGeoFiles() }
        }
        stage = VpnNotifications.Stage.Connected
        connectWhen = System.currentTimeMillis()
        watchNotificationSettings()
        VpnManager.onConnected(remark)
        notify(connectedNotification(0, 0, 0, 0))
        VexaWidgetProvider.refresh(this, force = true)
        startStatsLoop()
        watchNetworkType()
        watchUnderlyingNetwork()
        watchSessionNetwork()
    }

    private fun watchUnderlyingNetwork() {
        if (underlyingWatch != null || (kind != VpnManager.KIND_XRAY && kind != VpnManager.KIND_CROSS_CHAIN)) return
        val rebuilds = kind == VpnManager.KIND_XRAY && SettingsRepository(this).settings.value.reconnectOnNetworkChange
        underlyingNetwork = null
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                val previous = underlyingNetwork
                underlyingNetwork = network
                if (previous == null || previous == network) return
                underlyingJob?.cancel()
                underlyingJob = scope.launch {
                    delay(NETWORK_SETTLE_MS)
                    while (swappingCore) delay(SWAP_POLL_MS)
                    if (rebuilds && !autoSelectSession) rebuildForNetworkChange() else moveSingBoxServers()
                }
            }
        }
        UnderlyingNetwork.watch(this, callback)
            .onSuccess { underlyingWatch = callback }
            .onFailure { Log.w(TAG, "network change watch unavailable", it) }
    }

    private fun stopUnderlyingWatch() {
        underlyingJob?.cancel()
        underlyingJob = null
        underlyingWatch?.let { UnderlyingNetwork.unwatch(this, it) }
        underlyingWatch = null
        underlyingNetwork = null
    }

    private fun moveSingBoxServers() {
        if (!connected) return
        // Process cores re-dial on the new network themselves; there
        // is no in-process connection table to move anymore.
        XrayController.networkChanged()
    }

    private fun rebuildForNetworkChange() {
        if (!connected || kind != VpnManager.KIND_XRAY || swappingCore || killSwitchActive || reconnecting) return
        networkTypeJob?.cancel()
        val plan = StartPlanner(this).planActive(allowProxyOnly = proxyOnly)
        val sameSession = plan is StartPlanner.Plan.Start && plan.kind == VpnManager.KIND_XRAY &&
            plan.proxyOnly == proxyOnly && plan.remark == remark &&
            plan.socksPort == (VpnManager.activeSocksPort ?: plan.socksPort)
        if (!sameSession) {
            LogBus.append("W/Network: the network changed; reconnect to move the tunnel onto it")
            return
        }
        swappingCore = true
        val started = try {
            val startPlan = plan as StartPlanner.Plan.Start
            val config = ported(startPlan.configJson, startPlan.socksPort)
            (config != null &&
                XrayController.start(config, openFrontPort(startPlan.socksPort))) || run {
                Thread.sleep(SWAP_RETRY_MS)
                config != null &&
                    XrayController.start(config, openFrontPort(startPlan.socksPort))
            }
        } finally {
            swappingCore = false
        }
        if (started) {
            builtNetworkType = NetworkKind.current(this)
            LogBus.append("I/Network: the network changed; the tunnel was rebuilt on the new one")
        } else {
            VpnManager.onError(coreStartError())
            stopEverything()
        }
    }

    private fun watchNetworkType() {
        if (networkTypeWatch != null || kind != VpnManager.KIND_XRAY || autoSelectSession) return
        val settings = SettingsRepository(this).settings.value
        val dependent = dev.vexa.vpn.domain.config.RoutingMigration.effectiveRulesets(settings)
            .any { it.enabled && it.networkType.isNotEmpty() }
        if (!dependent) return
        builtNetworkType = NetworkKind.current(this)
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                val type = NetworkKind.of(caps) ?: return
                if (type == builtNetworkType) return
                networkTypeJob?.cancel()
                networkTypeJob = scope.launch {
                    delay(NETWORK_SETTLE_MS)
                    rebuildForNetworkType(type)
                }
            }
        }
        UnderlyingNetwork.watch(this, callback)
            .onSuccess { networkTypeWatch = callback }
            .onFailure { Log.w(TAG, "network type watch unavailable", it) }
    }

    private fun stopNetworkTypeWatch() {
        networkTypeJob?.cancel()
        networkTypeJob = null
        networkTypeWatch?.let { UnderlyingNetwork.unwatch(this, it) }
        networkTypeWatch = null
    }

    private fun rebuildForNetworkType(type: String) {
        if (!connected || kind != VpnManager.KIND_XRAY || autoSelectSession) return
        underlyingJob?.cancel()
        val plan = StartPlanner(this).planActive(allowProxyOnly = proxyOnly)
        val sameSession = plan is StartPlanner.Plan.Start && plan.kind == VpnManager.KIND_XRAY &&
            plan.proxyOnly == proxyOnly && plan.remark == remark &&
            plan.socksPort == (VpnManager.activeSocksPort ?: plan.socksPort)
        if (!sameSession) {
            builtNetworkType = type
            LogBus.append("W/Routing: the network is now $type; reconnect to use the rules for it")
            return
        }
        swappingCore = true
        val started = try {
            (plan as StartPlanner.Plan.Start).let { startPlan ->
                ported(startPlan.configJson, startPlan.socksPort)?.let { secured ->
                    XrayController.start(secured, openFrontPort(startPlan.socksPort))
                } ?: false
            }
        } finally {
            swappingCore = false
        }
        if (started) {
            builtNetworkType = type
            LogBus.append("I/Routing: the network is now $type; the rules for it are in use")
        } else {
            VpnManager.onError(coreStartError())
            stopEverything()
        }
    }

    private fun reloadForGeoFiles() {
        if (!connected || kind != VpnManager.KIND_XRAY) return
        if (autoSelectSession) {
            LogBus.append("I/Routing: geo files arrived; reconnect to use the rules that need them")
            return
        }
        val plan = StartPlanner(this).planActive(allowProxyOnly = proxyOnly)
        val sameSession = plan is StartPlanner.Plan.Start && plan.kind == VpnManager.KIND_XRAY &&
            plan.proxyOnly == proxyOnly && plan.remark == remark &&
            plan.socksPort == (VpnManager.activeSocksPort ?: plan.socksPort)
        if (!sameSession) {
            LogBus.append("I/Routing: geo files arrived; reconnect to use the rules that need them")
            return
        }
        swappingCore = true
        val started = try {
            (plan as StartPlanner.Plan.Start).let { startPlan ->
                ported(startPlan.configJson, startPlan.socksPort)?.let { secured ->
                    XrayController.start(secured, openFrontPort(startPlan.socksPort))
                } ?: false
            }
        } finally {
            swappingCore = false
        }
        if (started) {
            LogBus.append("I/Routing: geo files loaded; every routing rule is in use now")
        } else {
            VpnManager.onError(coreStartError())
            stopEverything()
        }
    }

    private fun connectedNotification(
        downBps: Long,
        upBps: Long,
        totalDown: Long,
        totalUp: Long,
    ): android.app.Notification = notifications.build(
        server = remark,
        phase = VpnNotifications.Phase.Connected,
        protocolLabel = protocolLabel(),
        downBps = downBps,
        upBps = upBps,
        totalDown = totalDown,
        totalUp = totalUp,
        connectedAt = connectWhen,
        showSpeed = showSpeed,
        livePromotion = livePromotion,
        chip = notifChip,
        bentoCard = bentoCard,
    )

    private var lastUidRx = -1L
    private var lastUidTx = -1L

    private fun uidTrafficDelta(): Pair<Long, Long> {
        val uid = android.os.Process.myUid()
        val rx = android.net.TrafficStats.getUidRxBytes(uid)
        val tx = android.net.TrafficStats.getUidTxBytes(uid)
        val unsupported = android.net.TrafficStats.UNSUPPORTED.toLong()
        if (rx == unsupported || tx == unsupported) return 0L to 0L
        val delta = if (lastUidRx < 0) {
            0L to 0L
        } else {
            (rx - lastUidRx).coerceAtLeast(0) to (tx - lastUidTx).coerceAtLeast(0)
        }
        lastUidRx = rx
        lastUidTx = tx
        return delta
    }

    private val powerManager by lazy { getSystemService(POWER_SERVICE) as android.os.PowerManager }

    private fun startStatsLoop() {
        statsJob?.cancel()
        statsJob = scope.launch {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            var lastTickAt = startedAt
            var elapsed: Int
            var totalDown = 0L
            var totalUp = 0L

            var waitMs = dev.vexa.vpn.domain.power.PowerPolicy.cadence(screenOn = true).tickMs
            var lastPollSec = 0
            var lastNotifySec = 0
            var wasAwake = true
            var shownKey: String? = null
            while (isActive) {
                kotlinx.coroutines.withTimeoutOrNull(waitMs) { statsWake.receive() }
                val running = when (kind) {
                    VpnManager.KIND_PSIPHON -> psiphon?.isRunning == true
                    VpnManager.KIND_DNS_TUNNEL -> dnsTunnel?.isRunning == true
                    VpnManager.KIND_MASTERDNS -> masterDns?.isRunning == true
                    VpnManager.KIND_TOR -> tor?.isRunning == true
                    VpnManager.KIND_SSH -> ssh?.isRunning == true
                    VpnManager.KIND_OPENCONNECT -> openConnect?.isRunning == true
                    VpnManager.KIND_SINGBOX -> singBox?.isRunning == true
                    VpnManager.KIND_AETHER -> aether?.isRunning == true
                    VpnManager.KIND_LANTERN -> lantern?.isRunning == true
                    VpnManager.KIND_GEPH -> geph?.isRunning == true
                    VpnManager.KIND_FIREFOX -> firefox?.isRunning == true
                    StartPlanner.KIND_RAKHSH -> rakhshStarted

                    VpnManager.KIND_CROSS_CHAIN ->
                        engineAlive(crossInnerKind, outer = false) && engineAlive(crossOuterKind, outer = true)
                    else -> swappingCore || XrayController.isRunning
                }
                if (!running) {
                    onTunnelFailed(
                        if (kind == VpnManager.KIND_CROSS_CHAIN) {
                            val outerAlive = engineAlive(crossOuterKind, outer = true)
                            if (!outerAlive) {
                                getString(
                                    R.string.chain_carrier_failed,
                                    crossOuterName.ifBlank { engineLabel(crossOuterKind) },
                                )
                            } else {
                                getString(
                                    R.string.chain_exit_failed,
                                    crossInnerName.ifBlank { engineLabel(crossInnerKind) },
                                )
                            }
                        } else if (chainSession) {
                            getString(R.string.chain_failed, remark)
                        } else {
                            null
                        },
                    )
                    break
                }
                val now = android.os.SystemClock.elapsedRealtime()
                val spanMs = (now - lastTickAt).coerceAtLeast(1L)
                lastTickAt = now
                elapsed = ((now - startedAt) / 1000).toInt()
                val awake = runCatching { powerManager.isInteractive }.getOrDefault(true)
                val cadence = dev.vexa.vpn.domain.power.PowerPolicy.cadence(
                    screenOn = awake,
                    appForeground = VpnManager.appInForeground,
                )
                waitMs = cadence.tickMs

                val pollEvery = cadence.autoPollSeconds
                if (autoSelectSession && elapsed - lastPollSec >= pollEvery) {
                    lastPollSec = elapsed
                    pollAutoSelect()
                }

                val (down, up) = if (FrontCore.isRunning && !carrierOnFront) FrontCore.readTrafficDelta() else when (kind) {
                    VpnManager.KIND_XRAY -> XrayController.readTrafficDelta()

                    VpnManager.KIND_PSIPHON -> uidTrafficDelta()
                    VpnManager.KIND_OPENCONNECT -> { openConnect?.pokeStats(); openConnect?.trafficDelta() ?: (0L to 0L) }

                    VpnManager.KIND_SINGBOX -> singBox?.let { engine ->
                        val down = (engine.downlinkTotal - singBoxLastDown).coerceAtLeast(0)
                        val up = (engine.uplinkTotal - singBoxLastUp).coerceAtLeast(0)
                        singBoxLastDown = engine.downlinkTotal
                        singBoxLastUp = engine.uplinkTotal
                        down to up
                    } ?: (0L to 0L)

                    else -> XrayController.readTrafficDelta()
                }
                totalDown += down
                totalUp += up

                val downBps = down * 1000L / spanMs
                val upBps = up * 1000L / spanMs
                VpnManager.onMetrics(elapsed, downBps, upBps, totalDown, totalUp)
                lastDownBps = downBps
                lastUpBps = upBps
                lastTotalDown = totalDown
                lastTotalUp = totalUp

                if (!awake) {
                    wasAwake = false
                    continue
                }
                val woke = !wasAwake
                wasAwake = true
                if (woke || elapsed - lastNotifySec >= cadence.notifySeconds) {
                    lastNotifySec = elapsed
                    if (showSpeed) {
                        val key = notificationKey(downBps, upBps, totalDown, totalUp, elapsed)
                        if (woke || key != shownKey) {
                            shownKey = key
                            notify(connectedNotification(downBps, upBps, totalDown, totalUp))
                        }
                    }
                    VexaWidgetProvider.refresh(this@VexaVpnService)
                }
            }
        }
    }

    private val notifyLock = Any()
    @Volatile private var foregroundShown = false

    private fun notify(notification: android.app.Notification) {
        synchronized(notifyLock) {
            if (!foregroundShown) return
            getSystemService(NotificationManager::class.java)?.notify(VpnNotifications.NOTIFICATION_ID, notification)
        }
    }

    private val statsWake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private var screenReceiver: android.content.BroadcastReceiver? = null

    private fun watchScreen() {
        if (screenReceiver != null) return
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                statsWake.trySend(Unit)
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                this, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.onSuccess { screenReceiver = receiver }
    }

    private fun unwatchScreen() {
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
    }

    private fun notificationKey(downBps: Long, upBps: Long, totalDown: Long, totalUp: Long, elapsed: Int): String =
        listOf(
            dev.vexa.vpn.ui.format.formatRate(downBps), dev.vexa.vpn.ui.format.formatRate(upBps),
            dev.vexa.vpn.ui.format.formatBytes(totalDown), dev.vexa.vpn.ui.format.formatBytes(totalUp),
            remark, engineName, elapsed / 60,
        ).joinToString("|")

    private fun VpnService.Builder.applyAppRules(settings: AppSettings, selfInTunnel: Boolean = false) {
        val self = packageName
        if (!settings.perAppProxyEnabled) {
            if (!selfInTunnel) runCatching { addDisallowedApplication(self) }
            return
        }
        if (settings.perAppPackages.isEmpty()) {
            if (settings.perAppBypassMode) {
                // Exclude mode with an empty list = all apps, as labelled.
                if (!selfInTunnel) runCatching { addDisallowedApplication(self) }
                return
            }
            // Include mode with nothing selected must NOT silently become
            // "all apps". Fail closed: only this app is allowed into the
            // tunnel, so no user app is proxied until apps are picked.
            Log.e(
                TAG,
                "Per-app include mode with no apps selected: refusing to tunnel all apps; " +
                    "only $self is allowed. Select apps or switch per-app mode off.",
            )
            LogBus.append(
                "E/Per-app include mode has no apps selected, so no app will use the tunnel. " +
                    "Pick apps in Per-app proxy, or switch it off.",
            )
            runCatching { addAllowedApplication(self) }
            return
        }
        if (settings.perAppBypassMode) {
            val excluded = if (selfInTunnel) settings.perAppPackages - self
            else settings.perAppPackages + self
            excluded.forEach { pkg ->
                runCatching { addDisallowedApplication(pkg) }
            }
        } else {
            var applied = 0
            settings.perAppPackages.forEach { pkg ->
                if (pkg == self && !selfInTunnel) return@forEach
                if (runCatching { addAllowedApplication(pkg) }.isSuccess) applied++
            }
            if (selfInTunnel && self !in settings.perAppPackages) {
                if (runCatching { addAllowedApplication(self) }.isSuccess) applied++
            }
            if (dev.vexa.vpn.domain.config.SplitTunnelGuard
                    .needsSelfOnlyFallback(applied)
            ) {
                // Every selected package failed to add (uninstalled
                // or renamed, or only this app was selected). A
                // builder with no allowed application tunnels EVERY
                // app, silently widening the split selection; allow
                // only self so no user app enters the tunnel.
                Log.e(
                    TAG,
                    "Per-app include list applied to no app; refusing to tunnel " +
                        "all apps, only $self is allowed.",
                )
                LogBus.append(
                    "E/None of the per-app selected apps could be added " +
                        "(uninstalled?), so no app will use the tunnel.",
                )
                runCatching { addAllowedApplication(self) }
            }
        }
    }



    private fun VpnService.Builder.addLanAwareRoutes(bypassLan: Boolean) {
        if (bypassLan) {
            LAN_BYPASS_ROUTES.forEach { cidr ->
                val slash = cidr.indexOf('/')
                runCatching { addRoute(cidr.substring(0, slash), cidr.substring(slash + 1).toInt()) }
            }
        } else {
            addRoute("0.0.0.0", 0)
        }
        // IPv6 routes are unconditional (capture-always); the
        // IPv6 setting only decides forwarding vs dropping.
        dev.vexa.vpn.domain.config.Ipv6Capture.tunRoutes(bypassLan)
            .forEach { route -> runCatching { addRoute(route.address, route.prefixLength) } }
    }

    private fun shouldBypassLan(settings: AppSettings, configJson: String, kind: String): Boolean =
        when (settings.vpnBypassLan) {
            VpnBypassLan.Bypass -> true
            VpnBypassLan.NotBypass -> false
            VpnBypassLan.FollowConfig ->
                if (kind == VpnManager.KIND_XRAY) {
                    configRoutesPrivateDirect(configJson)
                } else {
                    RoutingMigration.effectiveRulesets(settings).any { rule ->
                        rule.enabled && rule.outboundTag == RulesetItem.OUTBOUND_DIRECT &&
                            (rule.domain.any(::isPrivateMatcher) || rule.ip.any(::isPrivateMatcher))
                    }
                }
        }

    private fun configRoutesPrivateDirect(configJson: String): Boolean = runCatching {
        val root = JSONObject(configJson)

        val xray = root.optJSONObject("xray") ?: root
        val rules = xray.optJSONObject("routing")?.optJSONArray("rules") ?: return false
        for (i in 0 until rules.length()) {
            val rule = rules.optJSONObject(i) ?: continue
            if (rule.optString("outboundTag") != "direct") continue
            for (key in arrayOf("domain", "ip")) {
                val arr = rule.optJSONArray(key) ?: continue
                for (j in 0 until arr.length()) {
                    if (isPrivateMatcher(arr.optString(j))) return true
                }
            }
        }
        false
    }.getOrDefault(false)

    private fun isPrivateMatcher(entry: String): Boolean =
        entry == "geoip:private" || entry == "geosite:private" ||
            entry == "192.168.0.0/16" || entry == "10.0.0.0/8" || entry == "172.16.0.0/12"

    private fun VpnService.Builder.addDnsServersFrom(configJson: String, ipv6: Boolean) {
        var added = false
        runCatching {
            val dns = JSONObject(configJson).optJSONObject("dns") ?: return@runCatching
            val servers = dns.optJSONArray("servers") ?: return@runCatching
            for (i in 0 until servers.length()) {
                val entry = servers.opt(i)
                val addr = when (entry) {
                    is String -> entry
                    is JSONObject -> entry.optString("address").ifBlank { null }
                    else -> null
                }
                // IP literals of an enabled family only: a lone IPv6
                // DNS server unblocks IPv6 fall-through when IPv6 is
                // off, and a hostname/private resolver must not become
                // the system DNS for the tunnel.
                if (addr != null && XrayJsonBuilder.isIpLiteral(addr) &&
                    (ipv6 || !addr.contains(':')) && !isPrivateIpLiteral(addr)
                ) {
                    runCatching { addDnsServer(addr); added = true }
                }
            }
        }
        if (!added) {
            runCatching { addDnsServer("1.1.1.1") }
            runCatching { addDnsServer("8.8.8.8") }
        }
    }

    private fun isPrivateIpLiteral(addr: String): Boolean {
        if (addr.contains(':')) {
            val lower = addr.lowercase()
            return lower == "::1" || lower.startsWith("fe8") || lower.startsWith("fe9") ||
                lower.startsWith("fea") || lower.startsWith("feb") ||
                lower.startsWith("fc") || lower.startsWith("fd")
        }
        val parts = addr.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return true
        val (a, b) = parts
        return a == 10 || a == 127 || (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) || (a == 169 && b == 254) || a == 0
    }

    private fun watchNotificationSettings() {
        notifSettingsJob?.cancel()
        val repository = (application as dev.vexa.vpn.VexaApp).container.settingsRepository
        notifSettingsJob = scope.launch {
            repository.settings
                .map { s ->
                    listOf(s.speedInNotification, s.liveNotification, s.notifChip, s.notifStyle, s.accentColor, s.dynamicColor)
                }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    val s = repository.settings.value
                    showSpeed = s.speedInNotification
                    livePromotion = s.liveNotification
                    notifChip = s.notifChip
                    bentoCard = !s.liveNotification && s.notifStyle == dev.vexa.vpn.domain.model.NotifStyle.Bento
                    if (connected) notify(connectedNotification(lastDownBps, lastUpBps, lastTotalDown, lastTotalUp))
                }
        }
    }

    /** Whether any engine/core from a previous session is still up. */
    private fun enginesRunning(): Boolean =
        psiphon != null || dnsTunnel != null || masterDns != null || tor != null ||
            aether != null || outerAether != null || lantern != null || outerLantern != null ||
            geph != null || outerGeph != null || firefox != null || outerFirefox != null ||
            ssh != null || openConnect != null || singBox != null ||
            outerPsiphon != null || outerTor != null || outerSsh != null ||
            outerDnsTunnel != null || outerMasterDns != null || outerSingBox != null ||
            rakhshStarted ||
            XrayController.isRunning || FrontCore.isRunning

    private fun stopEngines() {
        geoReloadJob?.cancel()
        geoReloadJob = null
        notifSettingsJob?.cancel()
        notifSettingsJob = null
        statsJob?.cancel()
        stopNetworkTypeWatch()
        stopUnderlyingWatch()
        stopSessionNetworkWatch()
        stopAutoSelectSession()
        // Front/Xray first: while they run, a dead engine SOCKS makes
        // Xray flood app/dns EOF errors for the whole teardown.
        XrayController.stop()
        FrontCore.stop()
        ZepTunCore.stop()
        HevTunCore.stop()
        psiphon?.stop(); psiphon = null
        dnsTunnel?.stop(); dnsTunnel = null
        masterDns?.stop(); masterDns = null
        tor?.stop(); tor = null
        aether?.stop(); aether = null
        outerAether?.stop(); outerAether = null
        lantern?.stop(); lantern = null
        outerLantern?.stop(); outerLantern = null
        geph?.stop(); geph = null
        outerGeph?.stop(); outerGeph = null
        firefox?.stop(); firefox = null
        outerFirefox?.stop(); outerFirefox = null
        ssh?.stop(); ssh = null
        stopRakhsh()
        openConnect?.stop(); openConnect = null
        singBox?.stop(); singBox = null
        outerPsiphon?.stop(); outerPsiphon = null
        outerTor?.stop(); outerTor = null
        outerSsh?.stop(); outerSsh = null
        outerDnsTunnel?.stop(); outerDnsTunnel = null
        outerMasterDns?.stop(); outerMasterDns = null
        outerSingBox?.stop(); outerSingBox = null
    }

    private fun resetSessionState() {
        statsJob?.cancel()
        statsJob = null
        connected = false
        connectWhen = 0L
        crossInnerKind = null
        crossOuterKind = null
        crossInnerName = ""
        crossOuterName = ""
        carrierOnFront = false

        lastUidRx = -1L
        lastUidTx = -1L
    }

    private val stopRequests = java.util.concurrent.atomic.AtomicInteger()

    @Volatile private var startMark = 0

    @Volatile private var lastCommandId = 0

    @Volatile private var latestStopId = 0

    @Volatile private var sealed = false

    private val teardownLock = java.util.concurrent.locks.ReentrantLock()

    private val teardownDone = teardownLock.newCondition()

    private var teardownsPending = 0

    private val teardownRunner = java.util.concurrent.ThreadPoolExecutor(
        0, 1, 5L, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue<Runnable>(),
    ) { task -> Thread(task, "vexa-teardown") }

    private val ownsEngines: Boolean
        get() = current.let { it == null || it === this }

    private fun stopEverything() {
        if (!ownsEngines) {
            LogBus.append("I/A newer session owns the tunnel; the old one is not stopping it")
            return
        }
        // Central fail-closed gate: every engine-start failure
        // funnels through here, so a kill-switch, chain, or
        // per-app split-include session holds traffic instead of
        // tearing the TUN down to a direct connection. Only an
        // explicit user stop (userStop) releases it.
        if (dev.vexa.vpn.domain.config.SplitTunnelGuard.holdOnFailure(
                userStop = userStop,
                sessionIntent = sessionIntent,
                proxyOnly = proxyOnly,
                killSwitchEnabled = killSwitchEnabled,
                chainSession = chainSession,
                splitIncludeSession = splitIncludeSession,
            ) && ensureKillSwitchTun()
        ) {
            holdTraffic(null)
            return
        }
        stopRequests.incrementAndGet()
        // Invalidate any in-flight plan/engine completion, and
        // reset the session flags so a later failure callback
        // cannot resurrect a hold for a session that is over.
        startGeneration.incrementAndGet()
        lastStartKey = null
        killSwitchActive = false
        switchHold = false
        VpnManager.activeSessionHasTun = false
        sessionIntent = false
        splitIncludeSession = false
        latestStopId = lastCommandId
        stopHoldWatch()
        reconnecting = false
        localAuth = null
        localAuthEphemeral = false
        dev.vexa.vpn.domain.config.LocalProxyAuth.end()
        dev.vexa.vpn.domain.config.InternalSocketAuth.end()
        val tunToClose = tun
        tun = null
        connected = false
        VpnManager.onDisconnected(keepError = !userStop)
        statsJob?.cancel()
        synchronized(notifyLock) { foregroundShown = false }
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(VpnNotifications.NOTIFICATION_ID) }
        VexaWidgetProvider.refresh(this, force = true)

        beginTeardown()
        if (Looper.myLooper() != Looper.getMainLooper()) {
            teardown(tunToClose)
            return
        }
        runTeardown { teardown(tunToClose) }
    }

    private fun dropLateStart() {
        if (!ownsEngines) {
            LogBus.append("I/A newer session owns the tunnel; ignoring a late start from the old one")
            return
        }
        LogBus.append("I/Disconnect came while connecting; closing what was still starting")
        val late = tun
        tun = null
        switchHold = false
        VpnManager.activeSessionHasTun = false
        connected = false
        VpnManager.onDisconnected(keepError = true)
        beginTeardown()
        runTeardown { teardown(late) }
    }

    private fun runTeardown(work: () -> Unit) {
        runCatching { teardownRunner.execute { work() } }
            .onFailure { Thread({ work() }, "vexa-teardown").start() }
    }

    private fun beginTeardown() {
        teardownLock.lock()
        try {
            teardownsPending++
        } finally {
            teardownLock.unlock()
        }
    }

    private fun teardown(tunToClose: ParcelFileDescriptor?) {
        val began = android.os.SystemClock.elapsedRealtime()
        try {
            if (ownsEngines) {
                runCatching { stopEngines() }.onFailure { Log.w(TAG, "stopping the engines failed", it) }
            }
            runCatching { tunToClose?.close() }
        } finally {
            teardownLock.lock()
            try {
                teardownsPending = (teardownsPending - 1).coerceAtLeast(0)
                teardownDone.signalAll()
            } finally {
                teardownLock.unlock()
            }
        }
        val took = android.os.SystemClock.elapsedRealtime() - began
        if (took >= SLOW_TEARDOWN_MS) LogBus.append("W/Disconnect: closing the engines took ${took}ms")
        synchronized(notifyLock) {
            if (!foregroundShown) {
                runCatching { getSystemService(NotificationManager::class.java)?.cancel(VpnNotifications.NOTIFICATION_ID) }
            }
        }
        val stopId = latestStopId
        if (stopId == 0) stopSelf() else stopSelfResult(stopId)
    }

    private fun awaitTeardown() {
        if (Looper.myLooper() == Looper.getMainLooper()) return
        val deadline = android.os.SystemClock.elapsedRealtime() + TEARDOWN_WAIT_MS
        teardownLock.lock()
        try {
            while (teardownsPending > 0) {
                val left = deadline - android.os.SystemClock.elapsedRealtime()
                if (left <= 0) {
                    LogBus.append("W/Disconnect: the last session is still closing after ${TEARDOWN_WAIT_MS / 1000}s; connecting anyway")
                    return
                }
                runCatching { teardownDone.await(left, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    .onFailure { return }
            }
        } finally {
            teardownLock.unlock()
        }
    }

    private fun armTorBootstrapDeadline(bridged: java.util.concurrent.atomic.AtomicBoolean) {
        armConnectDeadline("Tor", TOR_BOOTSTRAP_TIMEOUT_MS) { !bridged.get() }
    }

    /**
     * Explicit connect deadline for callback-driven engines that
     * have no bounded awaitReady of their own. Fires only while
     * this generation still owns the session and it is still
     * connecting, so a deadline armed by a superseded session can
     * never kill its replacement.
     */
    private fun armConnectDeadline(label: String, timeoutMs: Long, stillPending: () -> Boolean) {
        val generation = tunnelGeneration
        scope.launch {
            kotlinx.coroutines.delay(timeoutMs)
            if (generation == startGeneration.get() && stillPending() &&
                VpnManager.status.value.state.isTransitioning
            ) {
                LogBus.append("E/$label connect timed out after ${timeoutMs / 1000}s")
                onTunnelFailed(
                    if (label == "Tor") getString(R.string.tor_bootstrap_timeout)
                    else getString(R.string.engine_connect_timeout, label),
                )
            }
        }
    }

    /**
     * Establish a fresh full-block interface and report only that
     * fresh success. A server switch must use this result: if the
     * fresh interface cannot be created, the old session TUN may
     * still carry LAN bypass routes or per-app exclusions, so it
     * must not be treated as proof that traffic is fully blocked.
     */
    private fun establishBlockingTun(): Boolean {
        // Always establish a fresh full-block interface instead of
        // reusing the session TUN: the session TUN may carry LAN
        // bypass routes and per-app exclusions, which would keep
        // leaking during the hold. establish() atomically replaces
        // the old interface, so there is no direct-traffic window;
        // the old fd is closed only after the new one exists.
        val held = tun
        val fresh = runCatching {
            val b = Builder()
                .setSession(getString(R.string.kill_switch))
                .setMtu(1400)
                .addAddress("10.111.222.1", 32)
                .addAddress("fd00:111:222::1", 128)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .addDnsServer("1.1.1.1")

            runCatching { b.addDisallowedApplication(packageName) }
            b.establish()
        }.getOrElse {
            Log.w(TAG, "kill-switch tun failed", it)
            null
        }
        if (fresh == null) {
            VpnManager.activeSessionHasTun = held != null
            return false
        }
        tun = fresh
        VpnManager.activeSessionHasTun = true
        if (held != null && held !== fresh) runCatching { held.close() }
        return true
    }

    /**
     * Kill-switch hold fallback: a fresh blocking interface is
     * preferred, but if establishing it fails while an older TUN is
     * still up, keeping that interface is safer than tearing it
     * down to direct traffic. This weaker result is only for the
     * failure hold, never for claiming a gapless server switch.
     */
    private fun ensureKillSwitchTun(): Boolean =
        establishBlockingTun() || tun != null

    private fun onTunnelFailed(reason: String?) {
        if (userStop || killSwitchActive || swappingCore || switchHold) return
        // Chain isolation: a failed carrier/hop holds traffic and
        // retries with the reason shown, exactly like the kill
        // switch, even when the kill switch itself is off. The
        // alternative (close the TUN) silently leaks direct. An
        // active per-app split selection holds the same way: the
        // selected apps fail closed, never direct.
        if (dev.vexa.vpn.domain.config.SplitTunnelGuard.holdOnFailure(
                userStop = userStop,
                sessionIntent = sessionIntent,
                proxyOnly = proxyOnly,
                killSwitchEnabled = killSwitchEnabled,
                chainSession = chainSession,
                splitIncludeSession = splitIncludeSession,
            ) && ensureKillSwitchTun()
        ) {
            holdTraffic(reason)
        } else {
            if (reason != null) VpnManager.onError(reason)
            stopEverything()
        }
    }

    private fun holdTraffic(reason: String?) {
        killSwitchActive = true
        // The blocking TUN excludes this app, so its own sensitive
        // traffic must fail closed until the tunnel is back.
        VpnManager.trafficHeld = true
        reconnecting = false
        connected = false
        stopEngines()
        ensureKillSwitchTun()
        VpnManager.onError(reason ?: VpnManager.status.value.error ?: getString(R.string.kill_switch))
        runCatching {
            notify(
                notifications.build(
                    server = remark,
                    phase = VpnNotifications.Phase.Failed(
                        reason = getString(R.string.notif_kill_switch_body),
                    ),
                    protocolLabel = protocolLabel(),
                ),
            )
        }
        VexaWidgetProvider.refresh(this, force = true)
        // Automatic over-Aether failover: the next retry plan
        // rotates to the next Aether carrier (never direct).
        if (chainSession) {
            dev.vexa.vpn.domain.model.RouteFailoverState.noteCarrierFailure()
            LogBus.append("I/Over Aether: carrier failed; retrying on the next carrier")
        }
        watchForNetwork()
        scheduleRetry(retryDelayMs)
        retryDelayMs = (retryDelayMs * 2).coerceAtMost(RETRY_MAX_MS)
    }

    private fun watchForNetwork() {
        if (holdWatch != null) return
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val request = android.net.NetworkRequest.Builder()
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                val fresh = holdNetworks.add(network)
                if (fresh) networkCameBack()
            }

            override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                if (caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) && holdNetworks.add(network)) {
                    networkCameBack()
                }
            }

            override fun onLost(network: android.net.Network) {
                holdNetworks.remove(network)
            }
        }
        holdNetworks.clear()
        runCatching { cm.registerNetworkCallback(request, callback) }
            .onSuccess { holdWatch = callback }
            .onFailure { Log.w(TAG, "kill-switch network watch unavailable", it) }
    }

    private fun networkCameBack() {
        if (userStop) return
        if (reconnecting) {
            val running = android.os.SystemClock.elapsedRealtime() - attemptStartedAt
            if (running < STALE_ATTEMPT_MS) return
            LogBus.append("I/Kill switch: the network changed during a reconnect; starting it again")
            retryDelayMs = RETRY_FIRST_MS
            onTunnelFailed(null)
            return
        }
        if (!killSwitchActive) return
        retryDelayMs = RETRY_FIRST_MS
        scheduleRetry(NETWORK_SETTLE_MS)
    }

    private fun stopHoldWatch() {
        retryJob?.cancel()
        retryJob = null
        attemptJob?.cancel()
        attemptJob = null
        holdWatch?.let { cb ->
            runCatching { getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        }
        holdWatch = null
        holdNetworks.clear()
    }

    private fun scheduleRetry(delayMs: Long) {
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(delayMs)
            retryFromHold()
        }
    }

    private suspend fun retryFromHold() {
        if (userStop || !killSwitchActive || reconnecting) return
        // A manual/always-on start already claimed the session:
        // the retry must not plan over it.
        if (VpnManager.status.value.state.isActive) return
        if (holdWatch != null && holdNetworks.isEmpty()) {
            LogBus.append("I/Kill switch: no network yet; reconnecting once one is back")
            return
        }
        LogBus.append("I/Kill switch: reconnecting")
        reconnecting = true
        val generation = claimStart(fromRetry = true)
        attemptStartedAt = android.os.SystemClock.elapsedRealtime()
        attemptJob = scope.launch {
            delay(RECONNECT_ATTEMPT_MS)
            if (generation == startGeneration.get() && reconnecting && !connected && !userStop) {
                LogBus.append("W/Kill switch: the reconnect did not finish in ${RECONNECT_ATTEMPT_MS / 1000}s; trying again")
                onTunnelFailed(null)
            }
        }
        stage = VpnNotifications.Stage.Preparing
        runCatching { notify(connectingNotification()) }
        // Bounded planning, like every other connect path: this
        // used to plan inline with no cap, so hung planning held
        // the reconnect (and the kill-switch TUN) indefinitely.
        // Abandon the deferred on timeout; the generation check
        // keeps its result from ever starting.
        val deferred = scope.async(Dispatchers.IO) {
            runCatching { StartPlanner(this@VexaVpnService).planActive(allowProxyOnly = false) }
                .getOrNull()
        }
        val plan = withTimeoutOrNull(PLAN_TIMEOUT_MS) { deferred.await() }
        if (plan == null) deferred.cancel()
        if (!isCurrentStart(generation)) return
        when (plan) {
            is StartPlanner.Plan.Start -> {
                VpnManager.onStarting(plan.remark)
                startLock.withLock {
                    if (!isCurrentStart(generation)) return@withLock
                    awaitTeardown()
                    if (enginesRunning()) stopEngines()
                    remark = plan.remark
                    kind = plan.kind
                    engineName = plan.engine
                    proxyOnly = plan.proxyOnly
                    chainSession = plan.chain
                    startTunnel(plan.configJson, plan.socksPort, plan.kind, generation)
                }
            }
            is StartPlanner.Plan.Ikev2 -> holdTraffic(getString(R.string.engine_ikev2_needs_app))
            is StartPlanner.Plan.Failure -> holdTraffic(plan.message)
            null -> holdTraffic(getString(R.string.plan_timeout))
        }
    }

    override fun onRevoke() {
        userStop = true
        sessionIntent = false
        stopEverything()
    }

    override fun onDestroy() {
        synchronized(notifyLock) {
            foregroundShown = false
            sealed = true
        }
        if (current === this) current = null
        startGeneration.incrementAndGet()
        lastStartKey = null
        killSwitchActive = false
        switchHold = false
        VpnManager.activeSessionHasTun = false
        sessionIntent = false
        reconnecting = false
        stopHoldWatch()
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(VpnNotifications.NOTIFICATION_ID) }
        val leftover = tun
        tun = null
        connected = false
        if (leftover != null) VpnManager.onDisconnected(keepError = true)
        // Always tear the engines down, not only when a TUN is
        // left: a proxy-only session has running cores and no TUN,
        // and destroying the service used to orphan them.
        beginTeardown()
        runTeardown { teardown(leftover) }
        if (VpnSocketGuard.service === this) VpnSocketGuard.service = null
        VpnManager.onAppForegrounded = null
        unwatchScreen()
        XrayController.onCoreShutdown = null
        FrontCore.onLost = null
        scope.cancel()
        super.onDestroy()
    }

    override fun dump(fd: java.io.FileDescriptor, writer: java.io.PrintWriter, args: Array<out String>?) {
        writer.println("engine=$kind tun=${tun != null} core=${XrayController.isRunning}")
        writer.println("crypto=" + XrayController.cryptoAcceleration())
        writer.println(ZepTunCore.stats())
        writer.println()
        writer.println(XrayController.runtimeReport(if (args?.contains("all") == true) 40 else 12))
    }

    private fun startInForeground(notification: android.app.Notification) {
        runCatching { notifications.createChannel() }
        synchronized(notifyLock) { foregroundShown = true }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(VpnNotifications.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(VpnNotifications.NOTIFICATION_ID, notification)
        }
    }

    private fun crossChainHasDnsTunnel(wrapper: String): Boolean = runCatching {
        val o = JSONObject(wrapper)
        val dns = setOf(VpnManager.KIND_DNS_TUNNEL, VpnManager.KIND_MASTERDNS)
        o.optString("innerKind") in dns || o.optString("outerKind") in dns
    }.getOrDefault(false)

    private fun engineAlive(k: String?, outer: Boolean): Boolean = when (k) {
        VpnManager.KIND_PSIPHON -> (if (outer) outerPsiphon else psiphon)?.isRunning == true
        VpnManager.KIND_DNS_TUNNEL -> (if (outer) outerDnsTunnel else dnsTunnel)?.isRunning == true
        VpnManager.KIND_MASTERDNS -> (if (outer) outerMasterDns else masterDns)?.isRunning == true
        VpnManager.KIND_SINGBOX -> (if (outer) outerSingBox else singBox)?.isRunning == true
        VpnManager.KIND_TOR -> (if (outer) outerTor else tor)?.isRunning == true
        VpnManager.KIND_SSH -> (if (outer) outerSsh else ssh)?.isRunning == true
        VpnManager.KIND_AETHER -> (if (outer) outerAether else aether)?.isRunning == true
        VpnManager.KIND_LANTERN -> (if (outer) outerLantern else lantern)?.isRunning == true
        VpnManager.KIND_GEPH -> (if (outer) outerGeph else geph)?.isRunning == true
        VpnManager.KIND_FIREFOX -> (if (outer) outerFirefox else firefox)?.isRunning == true
        StartPlanner.KIND_RAKHSH -> rakhshStarted
        else -> if (outer && carrierOnFront) FrontCore.isRunning else XrayController.isRunning
    }

    private fun startCrossChain(
        wrapper: String,
        descriptor: ParcelFileDescriptor,
        tunMtu: Int,
        settings: AppSettings,
    ) {
        val parsed = runCatching { JSONObject(wrapper) }.getOrNull()
        if (parsed == null) {
            VpnManager.onError(getString(R.string.config_invalid)); stopEverything(); return
        }
        val innerKind = parsed.optString("innerKind")
        val outerKind = parsed.optString("outerKind")
        val innerConfig = parsed.optString("inner")
        val outerConfig = parsed.optString("outer")
        crossInnerKind = innerKind
        crossOuterKind = outerKind
        crossInnerName = parsed.optString("innerName")
        crossOuterName = parsed.optString("outerName")
        chainSession = true
        Log.i(TAG, "cross chain: $innerKind through $outerKind")

        // A carrier engine throwing here must fail the chain, not
        // crash the process: hold traffic, show the hop, retry.
        runCatching {
            startCrossOuter(outerKind, outerConfig, settings) { carrierPort ->
                if (carrierPort <= 0) {
                    onTunnelFailed(
                        getString(
                            R.string.chain_carrier_failed,
                            crossOuterName.ifBlank { engineLabel(outerKind) },
                        ),
                    )
                } else {
                    Log.i(TAG, "cross chain: carrier up on $carrierPort")
                    runCatching {
                        startCrossInner(innerKind, innerConfig, carrierPort, descriptor, tunMtu, settings)
                    }.onFailure { e ->
                        Log.e(TAG, "cross chain inner failed to start", e)
                        onTunnelFailed(
                            getString(
                                R.string.chain_exit_failed,
                                crossInnerName.ifBlank { engineLabel(innerKind) },
                            ),
                        )
                    }
                }
            }
        }.onFailure { e ->
            Log.e(TAG, "cross chain carrier failed to start", e)
            onTunnelFailed(
                getString(
                    R.string.chain_carrier_failed,
                    crossOuterName.ifBlank { engineLabel(outerKind) },
                ),
            )
        }
    }

    private fun startCrossOuter(
        outerKind: String,
        config: String,
        settings: AppSettings,
        onReady: (Int) -> Unit,
    ) {
        when (outerKind) {
            VpnManager.KIND_PSIPHON -> {
                val bridged = java.util.concurrent.atomic.AtomicBoolean(false)
                val socks = java.util.concurrent.atomic.AtomicInteger(
                    dev.vexa.vpn.domain.config.PsiphonConfigBuilder.socksPortOf(config) ?: 0,
                )
                val c = PsiphonController(
                    service = this,
                    configJson = config,
                    onSocksPort = { port -> socks.set(port) },

                    onEstablished = {
                        if (bridged.compareAndSet(false, true)) onReady(socks.get())
                    },
                    onStopped = { reason -> onTunnelFailed(reason) },
                )
                outerPsiphon = c
                if (!c.start()) { onReady(-1) }
            }
            VpnManager.KIND_TOR -> {
                val bridged = java.util.concurrent.atomic.AtomicBoolean(false)
                lateinit var c: dev.vexa.vpn.core.tor.TorController
                c = dev.vexa.vpn.core.tor.TorController(
                    context = this@VexaVpnService,
                    settings = settings,
                    onBootstrapped = {
                        if (bridged.compareAndSet(false, true)) onReady(c.socksPort)
                    },
                    onProgress = { pct -> LogBus.append("I/Tor bootstrap $pct%") },
                    onStopped = { reason -> onTunnelFailed(reason) },
                    localAuth = internalAuth(),
                )
                outerTor = c
                if (!c.start()) onReady(-1) else armTorBootstrapDeadline(bridged)
            }
            VpnManager.KIND_SSH -> {
                val p = runCatching {
                    kotlinx.serialization.json.Json.decodeFromString(
                        dev.vexa.vpn.domain.config.SshProfile.serializer(), config,
                    )
                }.getOrNull() ?: return onReady(-1)
                scope.launch {
                    val c = SshController(
                        profile = p,
                        cipher = settings.sshCipher,
                        compression = settings.sshCompression,
                        listenPort = 0,
                        maxListenPort = 0,
                        localAuth = internalAuth(),
                    )
                    outerSsh = c
                    val port = c.start()
                    if (port > 0) {
                        dev.vexa.vpn.domain.config.InternalSocketAuth
                            .registerPort(port, internalAuth())
                        onReady(port)
                    } else {
                        onTunnelFailed(
                            engineFailed(R.string.crosschain_outer_failed, c.lastError) +
                                " (" + crossOuterName.ifBlank { engineLabel(outerKind) } + ")",
                        )
                    }
                }
            }
            VpnManager.KIND_AETHER -> startAetherEngine(config, upstreamPort = null, tcpOnlyUpstream = false, outer = true, onReady = onReady)
            VpnManager.KIND_LANTERN -> startLanternEngine(outer = true, serverTag = lanternTagOf(config), onReady = onReady)
            VpnManager.KIND_GEPH -> startGephEngine(outer = true, configJson = config, onReady = onReady)
            VpnManager.KIND_FIREFOX -> startFirefoxEngine(outer = true, configJson = config, onReady = onReady)
            VpnManager.KIND_DNS_TUNNEL -> {
                // CottenDNS/dnstt as carrier: TCP only and slow,
                // but a real SOCKS hop. A profile with SSH-over-DNS
                // keeps that layer: the exit dials through the SSH
                // SOCKS, which itself rides the DNS tunnel.
                val p = runCatching {
                    kotlinx.serialization.json.Json.decodeFromString(
                        dev.vexa.vpn.domain.config.DnsTunnelProfile.serializer(), config,
                    )
                }.getOrNull() ?: return onReady(-1)
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val c = DnsTunnelController(
                        p,
                        listenPort = 0,
                        maxListenPort = 0,
                        context = this@VexaVpnService,
                        workDir = java.io.File(filesDir, "dnscore"),
                        onEncryptionMethodProven = { method ->
                            persistDnsTunnelMethod(p, method)
                        },
                    )
                    outerDnsTunnel = c
                    val port = c.start()
                    if (port < 0) {
                        onTunnelFailed(
                            engineFailed(R.string.crosschain_outer_failed, c.lastError) +
                                " (" + crossOuterName.ifBlank { engineLabel(outerKind) } + ")",
                        )
                        return@launch
                    }
                    if (p.sshEnabled && p.sshHost.isNotBlank()) {
                        val sshController = SshController(
                            profile = dev.vexa.vpn.domain.config.SshProfile(
                                host = p.sshHost,
                                port = p.sshPort,
                                username = p.sshUsername,
                                authType = p.sshAuthType,
                                password = p.sshPassword,
                                privateKey = p.sshPrivateKey,
                                keyPassphrase = p.sshKeyPassphrase,
                                hostKey = p.sshHostKey,
                            ),
                            cipher = settings.sshCipher,
                            compression = settings.sshCompression,
                            listenPort = 0,
                            maxListenPort = 0,
                            localAuth = internalAuth(),
                            proxySocksHost = "127.0.0.1",
                            proxySocksPort = port,
                            proxySocksUser = p.socksUser,
                            proxySocksPass = p.socksPass,
                            through = p.domain,
                        )
                        outerSsh = sshController
                        val sshPort = sshController.start()
                        if (sshPort < 0) {
                            onTunnelFailed(
                                engineFailed(R.string.engine_failed_ssh_over_dns, sshController.lastError),
                            )
                            return@launch
                        }
                        dev.vexa.vpn.domain.config.InternalSocketAuth
                            .registerPort(sshPort, internalAuth())
                        // The hop the exit dials is the SSH layer,
                        // which demands the internal token.
                        crossOuterKind = VpnManager.KIND_SSH
                        onReady(sshPort)
                    } else {
                        onReady(port)
                    }
                }
            }
            VpnManager.KIND_MASTERDNS -> {
                // MasterDNS as carrier: same TCP-only SOCKS hop as
                // CottenDNS. Ready means the core's SOCKS port is
                // open after its MTU scan + session setup.
                val p = runCatching {
                    kotlinx.serialization.json.Json.decodeFromString(
                        dev.vexa.vpn.domain.config.MasterDnsProfile.serializer(), config,
                    )
                }.getOrNull() ?: return onReady(-1)
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val c = MasterDnsController(
                        p, this@VexaVpnService, filesDir,
                        listenPort = 0,
                        maxListenPort = 0,
                        onEncryptionMethodProven = { method ->
                            persistMasterDnsMethod(p, method)
                        },
                    )
                    outerMasterDns = c
                    val port = c.startWithAutoMethod(
                        MASTERDNS_IDLE_TIMEOUT_MS, MASTERDNS_MAX_WAIT_MS,
                    )
                    if (port < 0) {
                        if (!c.stopped) {
                            onTunnelFailed(
                                masterDnsError(c) +
                                    " (" + crossOuterName.ifBlank { engineLabel(outerKind) } + ")",
                            )
                        }
                    } else {
                        onReady(port)
                    }
                }
            }
            VpnManager.KIND_SINGBOX -> {
                // Full sing-box config as carrier: its prepared
                // loopback mixed inbound is the hop, token-secured.
                val secured = dev.vexa.vpn.domain.config.LocalProxyAuth
                    .secureSingBox(config, internalAuth())
                if (secured == null) {
                    VpnManager.onError(getString(R.string.config_invalid))
                    onReady(-1)
                    return
                }
                val engine = SingBoxEngine(
                    service = this,
                    session = crossOuterName.ifBlank { "sing-box carrier" },
                    settings = settings,
                    onLog = { LogBus.append(it) },
                    onStopped = { reason -> onTunnelFailed(reason) },
                )
                outerSingBox = engine
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val port = runCatching { engine.start(secured) }.getOrElse { e ->
                        Log.e(TAG, "sing-box carrier failed to start", e)
                        -1
                    }
                    if (outerSingBox !== engine) return@launch
                    if (port > 0) {
                        dev.vexa.vpn.domain.config.InternalSocketAuth
                            .registerPort(port, internalAuth())
                        onReady(port)
                    } else {
                        onTunnelFailed(
                            getString(
                                R.string.chain_carrier_failed,
                                crossOuterName.ifBlank { engineLabel(outerKind) },
                            ),
                        )
                    }
                }
            }
            StartPlanner.KIND_RAKHSH -> startRakhshEngine(config, onReady)

            else -> {
                // Random port, internal token on every loopback
                // inbound: the carrier is an internal hop, never
                // an open proxy at a known slot. Unsecurable =
                // fail closed.
                val carrierPort = LocalPortPicker.pickRandom()
                val moved = XrayJsonBuilder.withSocksPort(config, LocalPorts.XRAY_SOCKS, carrierPort)
                val carrier = dev.vexa.vpn.domain.config.LocalProxyAuth
                    .secureXray(moved, internalAuth(), carrierPort)
                val onFront = crossInnerKind !in ENGINE_INNERS
                carrierOnFront = onFront
                if (carrier != null) {
                    dev.vexa.vpn.domain.config.InternalSocketAuth
                        .registerPort(carrierPort, internalAuth())
                }
                val started = carrier != null && if (onFront) {
                    FrontCore.start(this, carrier)
                } else {
                    XrayController.start(carrier)
                }
                if (!started) {
                    VpnManager.onError(coreStartError(if (onFront) FrontCore.lastError else XrayController.lastError))
                    onReady(-1)
                } else {
                    onReady(carrierPort)
                }
            }
        }
    }

    private fun startCrossInner(
        innerKind: String,
        config: String,
        carrierPort: Int,
        descriptor: ParcelFileDescriptor,
        tunMtu: Int,
        settings: AppSettings,
    ) {
        when (innerKind) {
            VpnManager.KIND_AETHER -> startAetherEngine(
                config,
                upstreamPort = carrierPort,
                upstreamAuth = carrierAuthFor(crossOuterKind),
                tcpOnlyUpstream = crossOuterKind in TCP_ONLY_CARRIERS,
                outer = false,
            ) { port -> bridgeEngine(descriptor, port, tunMtu, udp = true) }
            VpnManager.KIND_SINGBOX -> {
                // Full sing-box config as exit: every outbound,
                // endpoint and DNS server is detoured through the
                // carrier SOCKS (fail closed when nothing can be).
                val patched = runCatching {
                    dev.vexa.vpn.domain.config.SingBoxConfigs.withCarrierProxy(
                        config, carrierPort, carrierAuthFor(crossOuterKind),
                    )
                }.getOrNull()
                val secured = patched?.let {
                    dev.vexa.vpn.domain.config.LocalProxyAuth.secureSingBox(it, internalAuth())
                }
                if (secured == null) {
                    VpnManager.onError(getString(R.string.config_invalid))
                    stopEverything(); return
                }
                val engine = SingBoxEngine(
                    service = this,
                    session = crossInnerName.ifBlank { "sing-box exit" },
                    settings = settings,
                    onLog = { LogBus.append(it) },
                    onStopped = { reason -> onTunnelFailed(reason) },
                )
                singBox = engine
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val port = runCatching { engine.start(secured) }.getOrElse { e ->
                        Log.e(TAG, "sing-box exit failed to start", e)
                        -1
                    }
                    if (singBox !== engine) return@launch
                    bridgeEngine(descriptor, port, tunMtu, engineAuth = internalAuth())
                }
            }
            VpnManager.KIND_DNS_TUNNEL, VpnManager.KIND_MASTERDNS,
            VpnManager.KIND_LANTERN, VpnManager.KIND_GEPH,
            VpnManager.KIND_OPENCONNECT, StartPlanner.KIND_RAKHSH -> {
                // No upstream-proxy setting in these cores: running
                // them here would dial direct around the carrier.
                // The planner rejects them; this is the backstop.
                VpnManager.onError(
                    getString(
                        R.string.crosschain_bad_dialer,
                        crossInnerName.ifBlank { engineLabel(innerKind) },
                    ),
                )
                stopEverything(); return
            }
            VpnManager.KIND_SSH -> {
                val p = runCatching {
                    kotlinx.serialization.json.Json.decodeFromString(
                        dev.vexa.vpn.domain.config.SshProfile.serializer(), config,
                    )
                }.getOrNull()
                if (p == null) { VpnManager.onError(getString(R.string.config_invalid)); stopEverything(); return }
                scope.launch {
                    val c = SshController(
                        profile = p,
                        cipher = settings.sshCipher,
                        compression = settings.sshCompression,
                        listenPort = 0,
                        maxListenPort = 0,
                        localAuth = internalAuth(),
                        proxySocksHost = "127.0.0.1",
                        proxySocksPort = carrierPort,
                        proxySocksUser = carrierAuthFor(crossOuterKind)?.user.orEmpty(),
                        proxySocksPass = carrierAuthFor(crossOuterKind)?.pass.orEmpty(),
                    )
                    ssh = c
                    val port = c.start()
                    if (port > 0) {
                        dev.vexa.vpn.domain.config.InternalSocketAuth
                            .registerPort(port, internalAuth())
                        bridgeEngine(descriptor, port, tunMtu, engineAuth = internalAuth())
                    } else {
                        onTunnelFailed(
                            engineFailed(R.string.crosschain_inner_failed, c.lastError) +
                                " (" + crossInnerName.ifBlank { engineLabel(innerKind) } + ")",
                        )
                    }
                }
            }
            VpnManager.KIND_TOR -> {
                val bridged = java.util.concurrent.atomic.AtomicBoolean(false)
                lateinit var c: dev.vexa.vpn.core.tor.TorController
                c = dev.vexa.vpn.core.tor.TorController(
                    context = this@VexaVpnService,
                    settings = settings,
                    onBootstrapped = {
                        if (bridged.compareAndSet(false, true)) bridgeEngine(
                            descriptor, c.socksPort, tunMtu,
                            onion = true, engineAuth = internalAuth(),
                        )
                    },
                    onProgress = { pct -> LogBus.append("I/Tor bootstrap $pct%") },
                    onStopped = { reason -> onTunnelFailed(reason) },
                    upstreamSocksPort = carrierPort,
                    localAuth = internalAuth(),
                    upstreamAuth = carrierAuthFor(crossOuterKind),
                )
                tor = c
                if (!c.start()) {
                    onTunnelFailed(
                        getString(
                            R.string.chain_exit_failed,
                            crossInnerName.ifBlank { engineLabel(innerKind) },
                        ),
                    )
                } else armTorBootstrapDeadline(bridged)
            }
            VpnManager.KIND_PSIPHON -> {
                val patched = runCatching {
                    dev.vexa.vpn.domain.config.PsiphonConfigBuilder
                        .withUpstreamProxy(config, carrierPort, carrierAuthFor(crossOuterKind))
                }.getOrNull()
                if (patched == null) { VpnManager.onError(getString(R.string.config_invalid)); stopEverything(); return }
                val bridged = java.util.concurrent.atomic.AtomicBoolean(false)
                val socks = java.util.concurrent.atomic.AtomicInteger(
                    dev.vexa.vpn.domain.config.PsiphonConfigBuilder.socksPortOf(config) ?: 0,
                )
                val c = PsiphonController(
                    service = this,
                    configJson = patched,
                    onSocksPort = { port -> socks.set(port) },
                    onEstablished = {
                        if (bridged.compareAndSet(false, true)) bridgeEngine(descriptor, socks.get(), tunMtu)
                    },
                    onStopped = { reason -> onTunnelFailed(reason) },
                )
                psiphon = c
                if (!c.start()) {
                    onTunnelFailed(
                        getString(
                            R.string.chain_exit_failed,
                            crossInnerName.ifBlank { engineLabel(innerKind) },
                        ),
                    )
                }
            }
            VpnManager.KIND_FIREFOX -> {
                // Firefox inner (over Aether): the bridge dials its
                // edge through the carrier SOCKS and renews its
                // ProxyPass the same way; ready = traffic flows.
                startFirefoxEngine(
                    outer = false,
                    configJson = config,
                    upstreamSocksPort = carrierPort,
                    upstreamAuth = carrierAuthFor(crossOuterKind),
                ) { port ->
                    bridgeEngine(descriptor, port, tunMtu, udp = false, engineAuth = internalAuth())
                }
            }

            else -> {
                val patched = runCatching {
                    dev.vexa.vpn.domain.config.XrayJsonBuilder
                        .withCarrierProxy(config, carrierPort, carrierAuthFor(crossOuterKind))
                }.getOrNull()
                if (patched == null) {
                    VpnManager.onError(getString(R.string.config_invalid)); stopEverything(); return
                }
                val port = freePairFor(localProxyPort)
                val secured = ported(patched, port)
                if (secured == null || !XrayController.start(secured, openFrontPort(port))) {
                    VpnManager.onError(coreStartError()); stopEverything(); return
                }

                verifyExitThen(port) {
                    if (bridge(descriptor, port, tunMtu, pipeline = true)) {
                        VpnManager.activeSocksPort = port
                        finishConnected()
                    } else {
                        onTunnelFailed(
                            getString(
                                R.string.chain_exit_failed,
                                crossInnerName.ifBlank { engineLabel(innerKind) },
                            ),
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "VexaVpnService"

        private val ENGINE_INNERS = setOf(
            VpnManager.KIND_DNS_TUNNEL, VpnManager.KIND_SSH, VpnManager.KIND_TOR, VpnManager.KIND_PSIPHON,
            VpnManager.KIND_AETHER, VpnManager.KIND_FIREFOX, VpnManager.KIND_SINGBOX,
        )

        /** Carriers whose SOCKS hop relays TCP only. */
        private val TCP_ONLY_CARRIERS = setOf(
            VpnManager.KIND_TOR, VpnManager.KIND_PSIPHON,
            VpnManager.KIND_LANTERN, VpnManager.KIND_GEPH,
            VpnManager.KIND_DNS_TUNNEL, VpnManager.KIND_MASTERDNS,
            VpnManager.KIND_SSH, VpnManager.KIND_FIREFOX,
            VpnManager.KIND_SINGBOX,
        )

        private const val ZEPTUN_PROOF_MS = 6_000L

        private const val TEARDOWN_WAIT_MS = 15_000L

        @Volatile private var current: VexaVpnService? = null

        private const val SLOW_TEARDOWN_MS = 3_000L
        private const val PORT_WAIT_MS = 4_000L
        private const val PORT_RETRY_MS = 200L

        private const val NETWORK_SETTLE_MS = 1_500L
        private const val REVERIFY_RETRY_MS = 10_000L
        private const val SWAP_POLL_MS = 100L
        private const val SWAP_RETRY_MS = 1_000L
        private const val RETRY_FIRST_MS = 3_000L
        private const val RECONNECT_ATTEMPT_MS = 150_000L
        private const val STALE_ATTEMPT_MS = 8_000L
        private const val RETRY_MAX_MS = 60_000L


        private const val MASTERDNS_IDLE_TIMEOUT_MS = 30_000L

        private const val MASTERDNS_MAX_WAIT_MS = 120_000L

        // ---- Connect deadlines, per engine ----
        // Planning (every path: UI, tile, always-on, retry) is
        // capped at PLAN_TIMEOUT_MS. Engine start/connect is then
        // bounded per engine, here or in its controller:
        //   Xray/front  synchronous startLoop (no async wait)
        //   sing-box    SINGBOX_START_TIMEOUT_MS (deadline job)
        //   SSH         SSH_CONNECT_TIMEOUT_MS (JSch connect is
        //               itself capped at 30s inside SshController)
        //   Tor         TOR_BOOTSTRAP_TIMEOUT_MS
        //   Psiphon     PSIPHON_CONNECT_TIMEOUT_MS
        //   OpenConnect OPENCONNECT_CONNECT_TIMEOUT_MS (includes
        //               interactive auth/SSO time)
        //   Rakhsh      RAKHSH_READY_BUDGET_MS
        //   DNS tunnel  90s core-ready budget in its controller
        //   MasterDNS   MASTERDNS_IDLE/MAX_WAIT below
        //   Aether      profile readyBudgetMs (45s..300s by scan)
        //   Lantern     90s ready budget in its controller
        //   Geph        90s ready budget in its controller
        //   Firefox     traffic-proof verify in its controller
        //   IKEv2       45s in Ikev2Controller
        // A kill-switch reconnect attempt as a whole is bounded
        // by RECONNECT_ATTEMPT_MS above.
        private const val PLAN_TIMEOUT_MS = 45_000L

        // Pre-connect direct-IP baseline probe budget; runs in
        // parallel with engine start, verification waits at most
        // this long for it before deciding without a baseline.
        private const val DIRECT_BASELINE_BUDGET_MS = 15_000L

        private const val TOR_BOOTSTRAP_TIMEOUT_MS = 120_000L

        private const val PSIPHON_CONNECT_TIMEOUT_MS = 180_000L

        private const val OPENCONNECT_CONNECT_TIMEOUT_MS = 300_000L

        private const val SINGBOX_START_TIMEOUT_MS = 60_000L

        private const val SSH_CONNECT_TIMEOUT_MS = 60_000L

        private const val RAKHSH_READY_BUDGET_MS = 60_000L

        private const val MTU = 1500

        private val LAN_BYPASS_ROUTES = listOf(
            "0.0.0.0/5", "8.0.0.0/7", "11.0.0.0/8", "12.0.0.0/6", "16.0.0.0/4",
            "32.0.0.0/3", "64.0.0.0/2", "128.0.0.0/3", "160.0.0.0/5", "168.0.0.0/6",
            "172.0.0.0/12", "172.32.0.0/11", "172.64.0.0/10", "172.128.0.0/9", "173.0.0.0/8",
            "174.0.0.0/7", "176.0.0.0/4", "192.0.0.0/9", "192.128.0.0/11", "192.160.0.0/13",
            "192.169.0.0/16", "192.170.0.0/15", "192.172.0.0/14", "192.176.0.0/12",
            "192.192.0.0/10", "193.0.0.0/8", "194.0.0.0/7", "196.0.0.0/6", "200.0.0.0/5",
            "208.0.0.0/4", "240.0.0.0/4",
        )
    }
}

/**
 * JNI bridge to the Rakhsh entry core (librakhsh_jni.so from the
 * core store, built from native/rakhsh-jni). The native side keeps
 * one runtime: [start] returns 0 when it started, a negative code
 * when it refused (already running, bad config path), and
 * [LOAD_FAILED] when the core is not installed or unloadable, which
 * the planner/service report as "core not installed". Loading and
 * nativeStart run under the store crash marker: a process death
 * inside native code quarantines that version and rolls back to
 * prev on next launch. A JNI core update takes effect on the next
 * app process start (a loaded .so cannot be swapped in-process).
 */
object RakhshNativeBridge {
    const val LOAD_FAILED = -100

    @Volatile private var loaded: Boolean? = null
    @Volatile private var appContext: Context? = null

    fun isSupported(context: Context): Boolean {
        appContext = context.applicationContext
        return dev.vexa.vpn.core.store.CoreLauncher.isInstalled(
            context, dev.vexa.vpn.core.store.CoreIds.RAKHSH,
        )
    }

    private fun ensureLoaded(context: Context): Boolean {
        loaded?.let { return it }
        val ok = runCatching {
            dev.vexa.vpn.core.store.CoreLauncher.loadJni(
                context, dev.vexa.vpn.core.store.CoreIds.RAKHSH,
            )
        }.isSuccess
        // Only cache success: installing the core after a failed
        // attempt must work without an app restart.
        if (ok) loaded = true
        return ok
    }

    /** 0 = entry runtime started, negative = failure. */
    fun start(context: Context, configPath: String): Int {
        appContext = context.applicationContext
        if (!ensureLoaded(context)) return LOAD_FAILED
        val store = dev.vexa.vpn.core.store.CoreStore
        val id = dev.vexa.vpn.core.store.CoreIds.RAKHSH
        store.beginJniUse(id)
        try {
            return runCatching { nativeStart(configPath) }.getOrDefault(LOAD_FAILED)
        } finally {
            store.endJniUse(id)
        }
    }

    fun stop() {
        if (loaded == true) runCatching { nativeStop() }
    }

    private external fun nativeStart(configPath: String): Int

    private external fun nativeStop(): Int
}
