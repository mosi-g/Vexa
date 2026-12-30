package dev.vexa.vpn.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.vexa.vpn.core.AetherCarrier
import dev.vexa.vpn.domain.model.AetherRouteTarget
import dev.vexa.vpn.domain.model.AppSettings
import dev.vexa.vpn.domain.model.aetherRouting
import dev.vexa.vpn.domain.model.withAetherRouting
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.*
import dev.vexa.vpn.ui.cores.CoreStoreUi
import dev.vexa.vpn.ui.cores.CoreUiState
import dev.vexa.vpn.ui.cores.LocalCoreStoreUi
import dev.vexa.vpn.ui.format.ltrIsolate
import dev.vexa.vpn.ui.glass.Glass
import dev.vexa.vpn.ui.glass.GlassType
import dev.vexa.vpn.ui.glass.glassModule
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * Settings → Over Aether. A setup card that actually connects
 * Aether and proves traffic flows, plus one switch per section
 * that then fetches and runs its configs inside Aether
 * (fail-closed when the core/carrier is unavailable).
 *
 * The DoH setup that used to live on this page moved to the top
 * of the Cores page: it only affects core downloads/updates and
 * nothing else in the app.
 */
@Composable
fun AetherSetupScreen(
    settings: AppSettings,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    store: CoreStoreUi? = LocalCoreStoreUi.current,
    repository: dev.vexa.vpn.data.config.ConfigRepository? = null,
    onOpenCores: () -> Unit = {},
) {
    SettingsPageScaffold(
        title = stringResource(Res.string.aethersetup_title),
        subtitle = stringResource(Res.string.aethersetup_subtitle),
        art = SettingsArts.Dns,
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        AetherSetupCard(store = store, onOpenCores = onOpenCores)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(Res.string.dohsetup_aether_warning),
            style = GlassType.subhead().copy(fontWeight = FontWeight.Bold),
            color = Glass.colors.red,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(Res.string.dohsetup_aether_ping_warning),
            style = GlassType.subhead().copy(fontWeight = FontWeight.Bold),
            color = Glass.colors.red,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(8.dp))
        // One switch per section: on means that section fetches
        // and runs its configs inside Aether. The legacy global
        // switch is folded into these (see AetherRouting).
        val aetherRouting = settings.aetherRouting()
        fun setAetherSection(target: AetherRouteTarget, value: Boolean) {
            val next = aetherRouting.with(target, value)
            onUpdate { it.withAetherRouting(next).copy(dohSetupDone = true) }
            repository?.applyAetherRouting(next)
        }
        SettingsGroup {
            SettingsSwitchRow(
                title = stringResource(Res.string.dohsetup_aether_subscriptions),
                summary = stringResource(Res.string.dohsetup_aether_subscriptions_sum),
                checked = aetherRouting.subscriptions,
            ) { v -> setAetherSection(AetherRouteTarget.Subscriptions, v) }
            SettingsSwitchRow(
                title = stringResource(Res.string.dohsetup_aether_windscribe),
                summary = stringResource(Res.string.dohsetup_aether_windscribe_sum),
                checked = aetherRouting.windscribe,
            ) { v -> setAetherSection(AetherRouteTarget.Windscribe, v) }
            SettingsSwitchRow(
                title = stringResource(Res.string.dohsetup_aether_proton),
                summary = stringResource(Res.string.dohsetup_aether_proton_sum),
                checked = aetherRouting.proton,
            ) { v -> setAetherSection(AetherRouteTarget.Proton, v) }
            SettingsSwitchRow(
                title = stringResource(Res.string.dohsetup_aether_firefox),
                summary = stringResource(Res.string.dohsetup_aether_firefox_sum),
                checked = aetherRouting.firefox,
            ) { v -> setAetherSection(AetherRouteTarget.Firefox, v) }
            SettingsSwitchRow(
                title = stringResource(Res.string.dohsetup_aether_psiphon),
                summary = stringResource(Res.string.dohsetup_aether_psiphon_sum),
                checked = aetherRouting.psiphon,
            ) { v -> setAetherSection(AetherRouteTarget.Psiphon, v) }
            SettingsSwitchRow(
                title = stringResource(Res.string.dohsetup_aether_tor),
                summary = stringResource(Res.string.dohsetup_aether_tor_sum),
                checked = aetherRouting.tor,
            ) { v -> setAetherSection(AetherRouteTarget.Tor, v) }
        }
        Spacer(Modifier.height(12.dp))
        // Geph has no Over Aether switch: its core cannot dial
        // through a proxy, so it is direct only. Say so plainly
        // instead of offering a switch that cannot work.
        Text(
            stringResource(Res.string.dohsetup_aether_geph_note),
            style = GlassType.footnote().copy(fontWeight = FontWeight.SemiBold),
            color = Glass.colors.label2,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(Res.string.aethersetup_reconnect_hint),
            style = GlassType.footnote().copy(fontWeight = FontWeight.SemiBold),
            color = Glass.colors.label2,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(Res.string.aethersetup_auto_help),
            style = GlassType.footnote(),
            color = Glass.colors.label2,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(16.dp))
    }
}

/**
 * Over Aether setup card: the button actually starts an Aether
 * carrier (the same short-lived mechanism section fetches use)
 * and proves an HTTPS request flows through it, then reports
 * connecting / connected / failed-with-reason. When the Aether
 * core is not installed it says so plainly and offers the Cores
 * page instead of pretending; nothing here ever falls back to a
 * direct connection.
 */
@Composable
private fun AetherSetupCard(
    store: CoreStoreUi?,
    onOpenCores: () -> Unit,
) {
    val c = Glass.colors
    val scope = rememberCoroutineScope()
    var connecting by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<AetherCarrier.TestResult?>(null) }
    var cores by remember(store) { mutableStateOf(store?.cores?.value.orEmpty()) }
    LaunchedEffect(store) { store?.cores?.collect { cores = it } }
    val aetherCore = cores.firstOrNull { it.id == "aether" }
    val coreMissing = aetherCore != null &&
        aetherCore.state == CoreUiState.NotInstalled
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).glassModule(c)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            stringResource(Res.string.dohsetup_aether_setup_title),
            style = GlassType.headline(),
            color = c.label,
        )
        Text(
            stringResource(Res.string.dohsetup_aether_setup_body),
            style = GlassType.subhead(),
            color = c.label2,
        )
        val (statusText, statusColor) = when {
            connecting ->
                stringResource(Res.string.dohsetup_aether_setup_connecting) to c.tint
            coreMissing ->
                stringResource(Res.string.dohsetup_aether_setup_not_installed) to c.red
            result is AetherCarrier.TestResult.Ok ->
                stringResource(Res.string.dohsetup_aether_setup_ok) to c.green
            result is AetherCarrier.TestResult.Unavailable ->
                stringResource(Res.string.dohsetup_aether_setup_unavailable) to c.red
            result is AetherCarrier.TestResult.Failed ->
                stringResource(
                    Res.string.dohsetup_aether_setup_failed,
                    ltrIsolate((result as AetherCarrier.TestResult.Failed).reason),
                ) to c.red
            else -> null to c.label2
        }
        if (statusText != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (connecting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = c.tint,
                        strokeWidth = 2.dp,
                    )
                }
                Text(
                    statusText,
                    style = GlassType.subhead().copy(fontWeight = FontWeight.SemiBold),
                    color = statusColor,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            if (coreMissing) {
                Button(onClick = onOpenCores) {
                    Text(stringResource(Res.string.cores_open))
                }
            } else {
                Button(
                    onClick = {
                        connecting = true
                        result = null
                        scope.launch {
                            result = AetherCarrier.testConnection()
                            connecting = false
                        }
                    },
                    enabled = !connecting,
                ) {
                    Text(stringResource(Res.string.dohsetup_aether_setup_button))
                }
            }
        }
    }
}
