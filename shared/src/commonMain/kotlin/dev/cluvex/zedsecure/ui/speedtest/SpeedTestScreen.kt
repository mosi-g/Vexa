@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.cluvex.zedsecure.ui.speedtest

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.cluvex.zedsecure.core.VpnManager
import dev.cluvex.zedsecure.data.net.SpeedTestEngine
import dev.cluvex.zedsecure.domain.model.ConnectionState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun SpeedTestScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,

    unsupported: Boolean = false,
) {
    val status by VpnManager.status.collectAsStateWithLifecycle()
    val connected = status.state == ConnectionState.Connected

    val socksPort = if (connected) VpnManager.activeSocksPort else null
    val viaDefaultRoute = connected && socksPort == null

    var saveData by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val engine = remember(connected, socksPort, saveData) {
        SpeedTestEngine(socksPort, dataLimitBytes = if (saveData) SpeedTestEngine.SAVER_LIMIT_BYTES else null)
    }
    val st by engine.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var job by remember(engine) { mutableStateOf<Job?>(null) }

    DisposableEffect(engine) {
        onDispose {
            engine.cancel()
            job?.cancel()
        }
    }

    GlassSpeedTestLayout(
        st = st,
        contentPadding = contentPadding,
        modifier = modifier,
        connected = connected,
        viaDefaultRoute = viaDefaultRoute,
        unsupported = unsupported,
        saveData = saveData,
        onSaveData = { saveData = it },
        onStart = { job = scope.launch { engine.run() } },
        onStop = { engine.cancel() },
    )
}
