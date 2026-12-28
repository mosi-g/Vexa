package dev.cluvex.zedsecure.ui.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.cluvex.zedsecure.core.VpnManager
import dev.cluvex.zedsecure.data.map.WorldMap
import dev.cluvex.zedsecure.domain.model.ConnectionState
import dev.cluvex.zedsecure.shared.resources.Res
import dev.cluvex.zedsecure.shared.resources.map_offline_here
import dev.cluvex.zedsecure.shared.resources.map_other_vpn
import dev.cluvex.zedsecure.shared.resources.map_sea_caspian
import dev.cluvex.zedsecure.shared.resources.map_sea_persian_gulf
import dev.cluvex.zedsecure.ui.theme.Personalization
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

@Composable
fun MapScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = false,
    ipApiUrl: String = "",
    personalization: Personalization = Personalization.Default,

    savedOriginCode: String = "",
    savedOriginLabel: String = "",
    autoGeolocation: Boolean = true,
    vm: MapViewModel = viewModel { MapViewModel() },
) {
    val status by VpnManager.status.collectAsStateWithLifecycle()
    val connected = status.state == ConnectionState.Connected

    val ownTunnel = status.state.isActive || status.state.isTransitioning

    var deviceVpn by remember { mutableStateOf(VpnManager.deviceVpnActive()) }
    dev.cluvex.zedsecure.ui.components.WhileStarted {
        while (true) {
            delay(VPN_POLL_MS)
            deviceVpn = withContext(Dispatchers.Default) { VpnManager.deviceVpnActive() }
        }
    }
    val vpnOn = ownTunnel || deviceVpn
    val countries by vm.countries.collectAsStateWithLifecycle()
    val info by vm.info.collectAsStateWithLifecycle()

    LaunchedEffect(ipApiUrl) { vm.preferredIpApiUrl = ipApiUrl.ifBlank { null } }

    val autoSession by dev.cluvex.zedsecure.core.AutoSelect.session.collectAsStateWithLifecycle()
    val exitGeneration = autoSession?.exitGeneration ?: 0

    // Auto-geolocation off: no automatic exit-IP location lookup.
    LaunchedEffect(connected, status.sessionId, vpnOn, exitGeneration, autoGeolocation) { if (vpnOn && autoGeolocation) vm.refresh() }

    val lookupIsExit = info.underVpn
    val originCode = savedOriginCode
    val originLabel = savedOriginLabel
    val exitCode = if (vpnOn && lookupIsExit) info.countryCode.orEmpty() else ""
    val exitLabel = if (vpnOn && lookupIsExit) locationLabel(info.city, info.country) else ""
    val needsVpnOff = vpnOn && savedOriginCode.isBlank()

    val origin = WorldMap.anchorOf(countries, originCode)
        ?.let { MapPoint(it.first, it.second, originLabel, originCode.uppercase()) }
    val exit = WorldMap.anchorOf(countries, exitCode)
        ?.let { MapPoint(it.first, it.second, exitLabel, exitCode.uppercase()) }

    val persianGulf = stringResource(Res.string.map_sea_persian_gulf)
    val caspian = stringResource(Res.string.map_sea_caspian)
    val labels = remember(persianGulf, caspian) {
        listOf(
            seaCaption(persianGulf, lon = 51.8f, lat = 26.8f, widthDegrees = 6.5f),
            seaCaption(caspian, lon = 50.9f, lat = 41.6f, widthDegrees = 4.0f),
        )
    }

    GlassMapLayout(
        contentPadding = contentPadding,
        modifier = modifier,
        countries = countries,
        origin = origin,
        exit = exit,
        labels = labels,
        reduceMotion = reduceMotion,
        vpnOn = vpnOn,
        connected = connected,
        info = info,
        originCode = originCode,
        originLabel = originLabel,
        exitCode = exitCode,
        exitLabel = exitLabel,
        savedOrigin = vpnOn && savedOriginCode.isNotBlank(),
        needsVpnOff = needsVpnOff,
        note = when {
            !vpnOn -> Res.string.map_offline_here
            deviceVpn && !ownTunnel && !needsVpnOff -> Res.string.map_other_vpn
            else -> null
        },
        serverName = status.serverName,
        onRefresh = { vm.refresh(force = true) },
    )
}

private fun seaCaption(text: String, lon: Float, lat: Float, widthDegrees: Float): MapLabel {
    val (x, y) = WorldMap.gridOf(lon, lat)
    return MapLabel(x, y, text, span = widthDegrees / 360f * WorldMap.WIDTH)
}

private fun locationLabel(city: String?, country: String?): String = listOfNotNull(
    city?.takeIf { it.isNotBlank() },
    country?.takeIf { it.isNotBlank() },
).joinToString(", ")

private const val VPN_POLL_MS = 2_000L
