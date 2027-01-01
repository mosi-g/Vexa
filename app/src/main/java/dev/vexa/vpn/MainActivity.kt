package dev.vexa.vpn

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.IntentCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.vexa.vpn.core.AndroidVpn
import dev.vexa.vpn.core.StartPlanner
import dev.vexa.vpn.core.VpnManager
import dev.vexa.vpn.core.platform.LocaleManager
import dev.vexa.vpn.data.config.ConfigRepository
import dev.vexa.vpn.data.settings.SettingsRepository
import dev.vexa.vpn.domain.model.ThemeMode
import dev.vexa.vpn.platform.AndroidPlatform
import dev.vexa.vpn.ui.MainScaffold
import dev.vexa.vpn.ui.platform.FilePick
import dev.vexa.vpn.ui.platform.LocalPlatform
import dev.vexa.vpn.ui.theme.VexaTheme
import kotlinx.coroutines.CompletableDeferred

class MainActivity : ComponentActivity() {
    private val configRepository: ConfigRepository
        get() = (application as VexaApp).container.configRepository

    private val settingsRepository: SettingsRepository
        get() = (application as VexaApp).container.settingsRepository

    private var pendingStart: StartPlanner.Plan.Start? = null

    private val planner by lazy { StartPlanner(this) }

    // Planning a start can do network work before the tunnel
    // exists. It must never latch the connect button: the job is
    // stored so a
    // second press or a server switch cancels it, a generation
    // token keeps a superseded plan from starting the VPN or
    // clearing a newer plan's state, and a timeout bounds how
    // long the button stays in Connecting even if the underlying
    // blocking socket work ignores cancellation.
    private var planningJob: Job? = null
    private var planningGeneration = 0

    private val vpnPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val start = pendingStart
            pendingStart = null
            if (result.resultCode == RESULT_OK && start != null) {
                AndroidVpn.start(this, start.configJson, start.remark, start.socksPort, start.kind, start.engine, chain = start.chain)
            } else if (result.resultCode != RESULT_OK) {
                VpnManager.onDisconnected()
                toast(getString(R.string.vpn_permission_denied))
            }
        }

    private var pendingIkev2Remark: String? = null
    private val ikev2ConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val remark = pendingIkev2Remark
            pendingIkev2Remark = null
            if (result.resultCode == RESULT_OK && remark != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    dev.vexa.vpn.core.Ikev2Controller.startProvisioned(this@MainActivity, remark)
                }
            } else {
                dev.vexa.vpn.core.Ikev2Controller.forgetProvisionedProfile(this)
                VpnManager.onDisconnected()
                if (result.resultCode != RESULT_OK) toast(getString(R.string.vpn_permission_denied))
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private var filePickPending: CompletableDeferred<FilePick?>? = null
    private val filePickLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val pending = filePickPending
            filePickPending = null
            if (uri == null) { pending?.complete(null); return@registerForActivityResult }
            lifecycleScope.launch {
                val bytes = readFile(uri, MAX_PICKED_BYTES)
                val name = displayNameOf(uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
                pending?.complete(if (bytes != null) FilePick(name, bytes) else null)
            }
        }

    private suspend fun readFile(uri: Uri, limit: Int): ByteArray? {
        val read = withContext(Dispatchers.IO) {
            runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(64 * 1024)
                    while (out.size() <= limit) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                    }
                    out
                }
            }.getOrNull()
        } ?: return null
        if (read.size() <= limit) return read.toByteArray()
        toast(getString(R.string.file_too_large, limit / (1024 * 1024)))
        return null
    }

    private fun displayNameOf(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()

    private var qrScanPending: ((String?) -> Unit)? = null
    private val qrScanLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val pending = qrScanPending
            qrScanPending = null
            pending?.invoke(
                result.data?.getStringExtra(dev.vexa.vpn.qr.QrScanActivity.EXTRA_RESULT)
                    ?.takeIf { result.resultCode == RESULT_OK },
            )
        }

    private var imagePickPending: CompletableDeferred<ByteArray?>? = null
    private val imagePickLauncher =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            val pending = imagePickPending
            imagePickPending = null
            lifecycleScope.launch { pending?.complete(uri?.let { readFile(it, MAX_PICKED_BYTES) }) }
        }

    private suspend fun pickImage(): ByteArray? {
        imagePickPending?.complete(null)
        val deferred = CompletableDeferred<ByteArray?>()
        imagePickPending = deferred
        imagePickLauncher.launch(
            androidx.activity.result.PickVisualMediaRequest(
                ActivityResultContracts.PickVisualMedia.ImageOnly,
            ),
        )
        return deferred.await()
    }

    private fun scanQr(onResult: (String?) -> Unit) {
        qrScanPending?.invoke(null)
        qrScanPending = onResult
        qrScanLauncher.launch(Intent(this, dev.vexa.vpn.qr.QrScanActivity::class.java))
    }

    private suspend fun pickFile(): FilePick? {
        filePickPending?.complete(null)
        val deferred = CompletableDeferred<FilePick?>()
        filePickPending = deferred
        filePickLauncher.launch(arrayOf("*/*"))
        return deferred.await()
    }

    private var certInstallPending: CompletableDeferred<dev.vexa.vpn.ui.servers.CertInstallResult>? = null
    private val certInstallLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val pending = certInstallPending
            certInstallPending = null
            pending?.complete(
                if (result.resultCode == RESULT_OK) {
                    dev.vexa.vpn.ui.servers.CertInstallResult.Installed
                } else {
                    dev.vexa.vpn.ui.servers.CertInstallResult.Cancelled
                }
            )
        }

    private suspend fun installCredential(
        bytes: ByteArray,
        suggestedName: String,
    ): dev.vexa.vpn.ui.servers.CertInstallResult {
        certInstallPending?.complete(dev.vexa.vpn.ui.servers.CertInstallResult.Cancelled)
        val deferred = CompletableDeferred<dev.vexa.vpn.ui.servers.CertInstallResult>()
        certInstallPending = deferred
        val intent = android.security.KeyChain.createInstallIntent().apply {
            putExtra(android.security.KeyChain.EXTRA_PKCS12, bytes)
            if (suggestedName.isNotBlank()) {
                putExtra(android.security.KeyChain.EXTRA_NAME, suggestedName)
            }
        }
        return runCatching { certInstallLauncher.launch(intent); deferred.await() }
            .getOrElse {
                certInstallPending = null
                dev.vexa.vpn.ui.servers.CertInstallResult.Unsupported
            }
    }

    private val androidPlatform by lazy { AndroidPlatform(this, ::pickFile, ::scanQr, ::pickImage) }

    override fun attachBaseContext(newBase: Context) {
        val tag = SettingsRepository.readLanguageTag(newBase)
        super.attachBaseContext(LocaleManager.wrap(newBase, tag))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        LocaleManager.reassert(SettingsRepository.readLanguageTag(this))
    }

    override fun onResume() {
        super.onResume()
        runCatching { dev.vexa.vpn.core.Ikev2Controller.resync(this) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
        handleConnectRequest(intent)
    }

    private fun handleDeepLink(intent: Intent?): Boolean {
        if (intent?.action != Intent.ACTION_VIEW) return false
        val data = intent.data ?: return false
        val scheme = data.scheme?.lowercase() ?: return false
        if (scheme !in dev.vexa.vpn.domain.config.DeepLinkParser.SCHEMES) return false
        val request = dev.vexa.vpn.domain.config.DeepLinkParser.parse(intent.dataString.orEmpty())
        if (request == null) {
            toast(getString(R.string.config_invalid))
        } else {
            dev.vexa.vpn.core.DeepLinkBus.request(request)
        }
        return true
    }

    private fun handleConnectRequest(intent: Intent?) {
        if (intent?.action != dev.vexa.vpn.core.VpnNotifications.ACTION_CONNECT) return
        val trusted = dev.vexa.vpn.core.LocalSecrets.isConnectRequest(this, intent)
        intent.action = null
        dev.vexa.vpn.core.LocalSecrets.forget(intent)
        if (!trusted || VpnManager.status.value.state.isActive) return
        toggleConnection()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The Lantern edit sheet (shared UI) reads the core's fetched
        // server list from here; shared code has no filesDir of its own.
        dev.vexa.vpn.platform.LanternServersFile.register(
            java.io.File(filesDir, "lantern/servers.json").absolutePath,
        )
        // The Lantern sheet's fetch-servers button: connect the core
        // on its own to fetch its list, then install the subscription
        // from it right away — no Save, no prior connection needed.
        dev.vexa.vpn.platform.LanternFetch.fetch = {
            withContext(Dispatchers.IO) {
                dev.vexa.vpn.core.LanternController.fetchServers(this@MainActivity)
            }
        }
        dev.vexa.vpn.platform.LanternFetch.install = { selectedTag ->
            configRepository.installLanternSubscription(selectedTag = selectedTag).serverCount
        }
        // The Geph sheet's core actions (shared UI has no Context):
        // free-account registration, the broker exit list and secret
        // validation, all through a temporary dry-run query engine.
        dev.vexa.vpn.platform.GephBridge.isSupported = {
            dev.vexa.vpn.core.GephController.isSupported(this@MainActivity)
        }
        dev.vexa.vpn.platform.GephBridge.register = { onProgress ->
            dev.vexa.vpn.core.GephController.registerFreeAccount(
                this@MainActivity,
                onProgress = onProgress,
            )
        }
        dev.vexa.vpn.platform.GephBridge.fetchExits = {
            dev.vexa.vpn.core.GephController.fetchExits(this@MainActivity)
        }
        dev.vexa.vpn.platform.GephBridge.validateSecret = { secret ->
            when (val check = dev.vexa.vpn.core.GephController
                .validateSecret(this@MainActivity, secret)) {
                is dev.vexa.vpn.core.GephController.SecretCheck.Valid ->
                    dev.vexa.vpn.platform.GephSecretCheck.Valid(check.account)
                is dev.vexa.vpn.core.GephController.SecretCheck.WrongSecret ->
                    dev.vexa.vpn.platform.GephSecretCheck.WrongSecret
                is dev.vexa.vpn.core.GephController.SecretCheck.Unreachable ->
                    dev.vexa.vpn.platform.GephSecretCheck.Unreachable(check.reason)
            }
        }
        dev.vexa.vpn.core.Ikev2CertBridgeAndroid.install(this)
        dev.vexa.vpn.core.CertImportAndroid.installer = ::installCredential
        dev.vexa.vpn.core.CertImportAndroid.install()
        maybeRequestNotificationPermission()

        if (savedInstanceState == null) {
            handleDeepLink(intent)
            handleConnectRequest(intent)
        }
        val repo = (application as VexaApp).container.settingsRepository
        // Screenshot blocking is selective, not app-wide: only
        // sensitive sections (account sheets, sign-in / password /
        // export dialogs, credential screens) hold FLAG_SECURE via
        // SecureWindow() while they are present. Here we only keep
        // the guard's on/off state in sync with the persisted
        // setting (secure default on); the activity window itself
        // is never flagged from here, so home / servers / settings
        // stay screenshot-able.
        dev.vexa.vpn.ui.platform.ScreenshotGuard.enabled =
            repo.settings.value.blockScreenshots
        dev.vexa.vpn.ui.platform.setWholeAppScreenshotBlock(
            window,
            repo.settings.value.blockScreenshots &&
                repo.settings.value.blockScreenshotsWholeApp,
        )
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        setContent {
            val settings by repo.settings.collectAsStateWithLifecycle()
            androidx.compose.runtime.LaunchedEffect(settings.blockScreenshots) {
                dev.vexa.vpn.ui.platform.ScreenshotGuard.enabled =
                    settings.blockScreenshots
            }
            androidx.compose.runtime.LaunchedEffect(
                settings.blockScreenshots,
                settings.blockScreenshotsWholeApp,
            ) {
                dev.vexa.vpn.ui.platform.setWholeAppScreenshotBlock(
                    window,
                    settings.blockScreenshots && settings.blockScreenshotsWholeApp,
                )
            }
            val dark = when (settings.themeMode) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            val langTag = settings.language.tag ?: resources.configuration.locales[0].language
            val systemDark = isSystemInDarkTheme()
            androidx.compose.runtime.LaunchedEffect(systemDark, dark) {
                val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                // Glass (Vexa Liquid Glass) is always dark neon, so its bars
                // always take light icons.
                bars.isAppearanceLightStatusBars = false
                bars.isAppearanceLightNavigationBars = false
            }
            VexaTheme(
                darkTheme = dark,
                glass = settings.glass,
                animateColors = !settings.reduceMotion,
                languageTag = langTag,
                fontScale = settings.uiFontScale.scale,
                font = settings.uiFont,
                uiScale = settings.uiScale,
            ) {
                CompositionLocalProvider(
                    LocalPlatform provides androidPlatform,
                    dev.vexa.vpn.ui.theme.LocalMotionBudget provides rememberMotionBudget(),
                ) {
                    MainScaffold(
                        settings = settings,
                        configRepository = configRepository,
                        onToggleConnection = ::toggleConnection,
                        onActiveServerChanged = ::switchActiveServer,
                        onUpdateSettings = repo::update,
                        onLanguage = { lang ->
                            repo.update { it.copy(language = lang) }
                            recreate()
                        },
                        appVersion = dev.vexa.vpn.BuildConfig.VERSION_NAME,
                    )

                    // Explicit Keystore seal failure surface: sealing
                    // is fail-closed, so the user must see that a
                    // save/migration did not happen (and that no
                    // plaintext fallback was written).
                    val sealFailure by dev.vexa.vpn.crypto.SealAlerts.latest
                        .collectAsStateWithLifecycle()
                    sealFailure?.let { failure ->
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = { dev.vexa.vpn.crypto.SealAlerts.dismiss() },
                            title = {
                                androidx.compose.material3.Text(
                                    getString(R.string.seal_failed_title),
                                )
                            },
                            text = {
                                androidx.compose.material3.Text(
                                    getString(R.string.seal_failed_body) + "\n\n" +
                                        getString(R.string.seal_failed_detail, failure.detail),
                                )
                            },
                            confirmButton = {
                                androidx.compose.material3.TextButton(
                                    onClick = { dev.vexa.vpn.crypto.SealAlerts.dismiss() },
                                ) {
                                    androidx.compose.material3.Text(
                                        getString(android.R.string.ok),
                                    )
                                }
                            },
                        )
                    }

                    dev.vexa.vpn.ui.OpenConnectAuthDialog()
                    dev.vexa.vpn.ui.OpenConnectCertTrustDialog(
                        onRemember = { hash ->
                            configRepository.activeProfile()?.let {
                                configRepository.rememberOpenConnectCert(it.id, hash)
                            }
                        },
                    )
                    dev.vexa.vpn.ui.OpenConnectSsoDialog()
                }
            }
        }
    }

    private val switchStopTimeoutMs = 8_000L

    private val PLAN_TIMEOUT_MS = 45_000L

    private val switchSettleMs = 350L

    private fun switchActiveServer() {
        // Private DNS gate on a switch too: a resolver turned on
        // mid-session must not silently carry into the new one.
        val target0 = configRepository.activeProfile()
        if (target0 != null && VpnManager.status.value.state.isActive &&
            privateDnsBlocks(target0)
        ) {
            showPrivateDnsDialog { switchActiveServer() }
            return
        }
        if (planningJob?.isActive == true) {
            // The user picked another server while the previous
            // pick was still being planned (planning can take a
            // while on a filtered network). Drop the
            // stale plan instead of letting it latch the button,
            // and carry the connect intent to the new pick.
            cancelPlanning()
            toggleConnection()
            return
        }
        if (!VpnManager.status.value.state.isActive) return
        val target = configRepository.activeProfile()
        if (target != null && canSwitchWithoutGap(target)) {
            AndroidVpn.switchActive(this)
            return
        }
        lifecycleScope.launch {
            // Stop-and-restart switch: the stop clears the
            // session-only Private DNS confirmation, but this is
            // the same user intent, so carry it across.
            val privateDnsConfirmed =
                dev.vexa.vpn.core.PrivateDnsStatus.isConfirmedForSession
            toggleConnection()
            val stopped = withTimeoutOrNull(switchStopTimeoutMs) {
                VpnManager.status.first { !it.state.isActive && !it.state.isTransitioning }
                true
            } != null
            if (!stopped) {
                toast(getString(R.string.switch_server_timeout))
                return@launch
            }

            delay(switchSettleMs)
            if (privateDnsConfirmed) {
                dev.vexa.vpn.core.PrivateDnsStatus.confirmForSession()
            }
            toggleConnection()
        }
    }

    /**
     * System IKEv2 runs outside our VpnService and proxy-only mode has no
     * TUN, so neither can be covered by the service's blocking interface.
     * The live session is checked, not just the current setting: changing
     * RunMode while a proxy-only session is up must not turn that session
     * into a supposedly TUN-backed one.
     */
    private fun canSwitchWithoutGap(target: dev.vexa.vpn.domain.config.VpnProfile): Boolean =
        dev.vexa.vpn.core.ServerSwitchPolicy.canSwitchWithoutGap(
            liveSessionHasTun = VpnManager.activeSessionHasTun ||
                (VpnManager.status.value.state ==
                    dev.vexa.vpn.domain.model.ConnectionState.Connected &&
                    VpnManager.activeKind.value == VpnManager.KIND_OPENCONNECT),
            liveKind = VpnManager.activeKind.value,
            ikev2Active = dev.vexa.vpn.core.Ikev2Controller.isActive,
            targetSystemIkev2 = target.isSystemIkev2,
            proxyOnlyMode = settingsRepository.settings.value.runMode ==
                dev.vexa.vpn.domain.model.RunMode.ProxyOnly,
            vpnPermissionGranted = runCatching { VpnService.prepare(this) == null }
                .getOrDefault(false),
        )

    private fun cancelPlanning() {
        planningGeneration++
        planningJob?.cancel()
        planningJob = null
        if (VpnManager.status.value.state.isTransitioning) {
            VpnManager.onDisconnected()
        }
    }

    private fun toggleConnection() {
        // A press while planning cancels the plan. Planning shows
        // as Connecting (set below), so without this branch the
        // press would go to AndroidVpn.stop for a service that
        // never started, and the plan would still start the VPN
        // when it eventually returned.
        if (planningJob?.isActive == true) {
            cancelPlanning()
            return
        }
        val state = VpnManager.status.value.state
        if (state.isActive || state.isTransitioning) {
            if (dev.vexa.vpn.core.Ikev2Controller.isActive) {
                dev.vexa.vpn.core.Ikev2Controller.stop(this)
                return
            }
            dev.vexa.vpn.core.PrivateDnsStatus.clearConfirmation()
            AndroidVpn.stop(this)
            return
        }
        val profile = configRepository.activeProfile()
        if (profile == null) {
            toast(getString(R.string.select_config_first))
            return
        }
        // Private DNS gate before planning, with the session-only
        // confirmation. Tile/boot starts have no dialog and are
        // blocked by the planner/service with a notification.
        if (privateDnsBlocks(profile)) {
            showPrivateDnsDialog { toggleConnection() }
            return
        }
        val mine = ++planningGeneration
        // Visible immediately: on a filtered network the planning
        // below can take tens of seconds, and a button
        // that looks dead invites force-closing the app.
        VpnManager.onStarting(profile.name)
        planningJob = lifecycleScope.launch {
            // async + timeout, not withContext: the planner's
            // network work is blocking socket IO inside
            // runBlocking, which coroutine cancellation cannot
            // interrupt. On timeout the deferred is abandoned
            // (its socket timeouts bound it, and the generation
            // check keeps its result from ever starting the VPN)
            // instead of holding the button hostage.
            val deferred = async(Dispatchers.IO) {
                try {
                    planner.plan(profile)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    StartPlanner.Plan.Failure(getString(R.string.config_invalid))
                }
            }
            val plan = withTimeoutOrNull(PLAN_TIMEOUT_MS) { deferred.await() }
            if (plan == null) deferred.cancel()
            if (mine != planningGeneration) return@launch
            planningJob = null
            if (plan == null) {
                VpnManager.onDisconnected()
                toast(getString(R.string.plan_timeout))
                return@launch
            }
            when (plan) {
                is StartPlanner.Plan.Ikev2 -> startIkev2(plan.remark, plan.profile)
                is StartPlanner.Plan.Failure -> {
                    VpnManager.onDisconnected()
                    toast(plan.message)
                }
                is StartPlanner.Plan.Start -> {
                    if (plan.proxyOnly) {
                        AndroidVpn.start(this@MainActivity, plan.configJson, plan.remark, plan.socksPort, plan.kind, plan.engine, proxyOnly = true, chain = plan.chain)
                        return@launch
                    }
                    val consent = VpnService.prepare(this@MainActivity)
                    if (consent != null) {
                        pendingStart = plan
                        vpnPermissionLauncher.launch(consent)
                    } else {
                        AndroidVpn.start(this@MainActivity, plan.configJson, plan.remark, plan.socksPort, plan.kind, plan.engine, chain = plan.chain)
                    }
                }
            }
        }
    }

    private fun privateDnsBlocks(
        profile: dev.vexa.vpn.domain.config.VpnProfile,
    ): Boolean {
        val settings = settingsRepository.settings.value
        val proxyOnly = settings.runMode ==
            dev.vexa.vpn.domain.model.RunMode.ProxyOnly &&
            !profile.isOpenConnect && !profile.isSystemIkev2 &&
            !profile.isSingBoxConfig && !profile.isCrossChain
        return dev.vexa.vpn.core.PrivateDnsStatus.decide(this, proxyOnly) is
            dev.vexa.vpn.domain.config.PrivateDnsGate.Decision.Block
    }

    /**
     * Session-only Private DNS confirmation: "connect anyway"
     * confirms for this connect session in memory only (never
     * persisted), then [proceed] re-runs the connect/switch,
     * which now passes the gate.
     */
    private fun showPrivateDnsDialog(proceed: () -> Unit) {
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.private_dns_title)
            .setMessage(R.string.private_dns_body)
            .setPositiveButton(R.string.private_dns_connect_anyway) { _, _ ->
                dev.vexa.vpn.core.PrivateDnsStatus.confirmForSession()
                proceed()
            }
            .setNeutralButton(R.string.private_dns_open_settings) { _, _ ->
                val intent = Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { startActivity(intent) }.onFailure {
                    runCatching {
                        startActivity(
                            Intent(android.provider.Settings.ACTION_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun startIkev2(remark: String, ikev2: dev.vexa.vpn.domain.config.Ikev2Profile) {
        val controller = dev.vexa.vpn.core.Ikev2Controller
        if (!controller.isSupportedSdk) {
            VpnManager.onDisconnected()
            toast(getString(R.string.ikev2_requires_android11))
            return
        }
        if (!controller.isSupported(this)) {
            VpnManager.onDisconnected()
            toast(getString(R.string.ikev2_requires_ipsec))
            return
        }

        if (VpnManager.status.value.state.isActive) AndroidVpn.stop(this)
        VpnManager.onStarting(remark)

        controller.note("connect requested for $remark (server=${ikev2.server}, auth=${ikev2.effectiveAuth})")
        lifecycleScope.launch(Dispatchers.IO) {
            val consent = try {
                controller.provision(this@MainActivity, ikev2)
            } catch (e: dev.vexa.vpn.core.Ikev2Exception) {
                controller.note("provision refused", e.cause ?: e)
                withContext(Dispatchers.Main) { VpnManager.onError(getString(e.messageRes)) }
                return@launch
            } catch (e: Exception) {
                controller.note("provision threw", e)
                withContext(Dispatchers.Main) {
                    VpnManager.onError(e.message ?: getString(R.string.ikev2_failed_generic))
                }
                return@launch
            }
            if (consent != null) {
                withContext(Dispatchers.Main) {
                    pendingIkev2Remark = remark
                    ikev2ConsentLauncher.launch(consent)
                }
            } else {
                controller.startProvisioned(this@MainActivity, remark)
            }
        }
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val MAX_PICKED_BYTES = 64 * 1024 * 1024
    }
}

@androidx.compose.runtime.Composable
private fun rememberMotionBudget(): dev.vexa.vpn.ui.theme.MotionBudget {
    val context = androidx.compose.ui.platform.LocalContext.current
    val power = remember(context) { context.getSystemService(android.os.PowerManager::class.java) }
    var saver by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(power?.isPowerSaveMode == true) }
    androidx.compose.runtime.DisposableEffect(context, power) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, intent: android.content.Intent) {
                saver = power?.isPowerSaveMode == true
            }
        }
        val registered = runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                context,
                receiver,
                android.content.IntentFilter(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.isSuccess
        saver = power?.isPowerSaveMode == true
        onDispose { if (registered) runCatching { context.unregisterReceiver(receiver) } }
    }
    return if (saver) dev.vexa.vpn.ui.theme.MotionBudget.Paused else dev.vexa.vpn.ui.theme.MotionBudget.Throttled
}
