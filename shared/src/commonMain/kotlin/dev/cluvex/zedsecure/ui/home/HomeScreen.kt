@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
)

package dev.cluvex.zedsecure.ui.home

import dev.cluvex.zedsecure.platform.currentTimeMillis
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.cluvex.zedsecure.data.net.NetworkInfo
import dev.cluvex.zedsecure.data.net.NetworkInfoRepository
import dev.cluvex.zedsecure.domain.model.ConnectionState
import dev.cluvex.zedsecure.ui.connection.ConnectionViewModel

/**
 * The active server as the home screen presents it; GlassHome
 * consumes this type.
 */
@Immutable
data class HomeActiveServer(
    val name: String,
    val detail: String?,
    val country: String?,
    val engine: String,
    val locked: Boolean,
    val subscription: dev.cluvex.zedsecure.domain.config.Subscription? = null,
)

@Composable
fun HomeScreen(
    connectionVm: ConnectionViewModel,
    contentPadding: PaddingValues,
    exitGeneration: Int = 0,
    onToggleConnection: () -> Unit,
    onBrowseConfigs: () -> Unit,
    modifier: Modifier = Modifier,
    lockedNote: String? = null,
    localProxyAddress: String? = null,
    reduceMotion: Boolean = false,
    showConnectionInfo: Boolean = true,
    ipApiUrl: String = "",
    delayTestUrl: String = "",
    showLocation: Boolean = false,
    originCode: String = "",
    originLabel: String = "",
    homeVm: HomeViewModel = viewModel { HomeViewModel() },
    activeServer: HomeActiveServer? = null,
    onOpenSpeedTest: (() -> Unit)? = null,
    onOpenMap: (() -> Unit)? = null,
) {
    val ui by connectionVm.ui.collectAsStateWithLifecycle()
    val live = ui.state == ConnectionState.Connected
    val held by homeVm.info.collectAsStateWithLifecycle()

    val exitKey = NetworkInfoRepository.exitKey(ui.sessionId, exitGeneration)
    val locating = live && showConnectionInfo
    val blank = remember(locating) { NetworkInfo(loading = locating, pingLoading = locating, placeLoading = locating) }
    val heldInfo = held.takeIf { it.exitKey == exitKey } ?: blank

    // Real download traffic in this session is proof the tunnel is
    // online, whatever the one-shot delay/geo probes concluded while
    // it was still coming up; latch it so the fault banner cannot
    // reappear between bursts. The threshold sits well above a
    // WireGuard handshake's worth of bytes.
    var trafficSeen by remember(ui.sessionId) { mutableStateOf(false) }
    LaunchedEffect(live, ui.totalDownload) {
        if (live && ui.totalDownload > 32_768L) trafficSeen = true
    }
    val info = remember(heldInfo, live, activeServer?.country, activeServer?.name, trafficSeen) {
        if (!live) {
            heldInfo
        } else {
            // Exit info is shown exactly as the lookup returned it;
            // no country is ever filled in from the server name.
            heldInfo.let { if (trafficSeen && it.fault != null) it.copy(fault = null) else it }
        }
    }

    LaunchedEffect(live, exitKey, showConnectionInfo, ipApiUrl, delayTestUrl) {
        homeVm.preferredIpApiUrl = ipApiUrl.ifBlank { null }
        homeVm.preferredDelayUrl = delayTestUrl.ifBlank { null }
        if (locating) homeVm.refresh(settleDelayMs = 300, exitKey = exitKey) else homeVm.clear()
    }

    // The ping above the flag refreshes every four seconds while
    // connected AND the app is in the foreground: WhileStarted stops
    // the loop when the app is backgrounded (composition survives
    // backgrounding, so a plain LaunchedEffect would keep probing
    // the network every four seconds), and onDispose stops it when
    // Home leaves composition (tab switch).
    dev.cluvex.zedsecure.ui.components.WhileStarted(live, showConnectionInfo) {
        if (live && showConnectionInfo) {
            homeVm.startPingLoop()
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                homeVm.stopPingLoop()
            }
        }
    }

    var laser by remember { mutableIntStateOf(0) }

    var statusTaps by remember { mutableIntStateOf(0) }
    var statusLastTap by remember { mutableLongStateOf(0L) }
    var showLogs by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current

    Box(modifier.fillMaxSize()) {
        val budget = dev.cluvex.zedsecure.ui.theme.LocalMotionBudget.current
        dev.cluvex.zedsecure.ui.glass.GlassHome(
            ui = ui,
            info = info,
            active = activeServer,
            showLocation = showLocation,
            lockedNote = lockedNote,
            localProxyAddress = localProxyAddress,
            showConnectionInfo = showConnectionInfo,
            originCode = originCode,
            originLabel = originLabel,
            animate = !reduceMotion && budget != dev.cluvex.zedsecure.ui.theme.MotionBudget.Paused,
            contentPadding = contentPadding,
            onToggleConnection = onToggleConnection,
            onBrowseConfigs = onBrowseConfigs,
            onOpenSpeedTest = onOpenSpeedTest,
            onOpenMap = onOpenMap,
            onRefreshInfo = { homeVm.refresh(force = true) },
            onShowLogs = { showLogs = true },
            onStatusTap = {
                val now = currentTimeMillis()
                statusTaps = if (now - statusLastTap < TAP_WINDOW_MS) statusTaps + 1 else 1
                statusLastTap = now
                if (statusTaps >= 3) {
                    statusTaps = 0
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    laser++
                }
            },
        )
        dev.cluvex.zedsecure.ui.easteregg.LaserBounce(
            trigger = laser,
            color = MaterialTheme.colorScheme.primary,
            reduceMotion = reduceMotion,
        )
    }
    if (showLogs) LogSheet(onDismiss = { showLogs = false })
}

private const val TAP_WINDOW_MS = 1_200L
