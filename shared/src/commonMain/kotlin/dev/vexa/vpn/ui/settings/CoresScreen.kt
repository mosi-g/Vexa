package dev.vexa.vpn.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.*
import dev.vexa.vpn.domain.model.AppSettings
import dev.vexa.vpn.ui.cores.CoreDisplayOrder
import dev.vexa.vpn.ui.cores.CoreUiState
import dev.vexa.vpn.ui.cores.CoreStoreUi
import dev.vexa.vpn.ui.cores.CoreUiItem
import dev.vexa.vpn.ui.cores.DohTestState
import dev.vexa.vpn.ui.cores.LocalCoreStoreUi
import dev.vexa.vpn.ui.format.formatBytes
import dev.vexa.vpn.ui.format.ltrIsolate
import dev.vexa.vpn.ui.glass.Glass
import dev.vexa.vpn.ui.glass.GlassType
import dev.vexa.vpn.ui.glass.glassModule
import org.jetbrains.compose.resources.stringResource

/**
 * Settings → Cores. The DoH setup card sits at the very top --
 * its only place in the app, affecting core downloads/updates
 * and nothing else -- then the cores, required ones first
 * (zeptun, Xray, hev, tagged "Required"). Pure UI over
 * [CoreStoreUi]; when no store is provided yet it says so
 * instead of showing placeholder rows.
 */
@Composable
fun CoresScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    store: CoreStoreUi? = LocalCoreStoreUi.current,
    settings: AppSettings = AppSettings(),
    onUpdate: ((AppSettings) -> AppSettings) -> Unit = {},
) {
    SettingsPageScaffold(
        title = stringResource(Res.string.cores_title),
        subtitle = stringResource(Res.string.cores_subtitle),
        art = SettingsArts.Core,
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        if (store == null) {
            Text(
                stringResource(Res.string.cores_unavailable),
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@SettingsPageScaffold
        }
        LaunchedEffect(store) { store.refresh() }
        CoresDohSetupCard(store = store, settings = settings, onUpdate = onUpdate)
        Spacer(Modifier.height(12.dp))
        val cores by store.cores.collectAsState()
        if (cores.isEmpty()) {
            Text(
                stringResource(Res.string.cores_empty),
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CoreDisplayOrder.sorted(cores) { it.id }.forEach { core ->
                CoreRow(
                    core = core,
                    onDownload = { store.download(core.id) },
                    onUpdate = { store.update(core.id) },
                    onRemove = { store.remove(core.id) },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun CoreRow(
    core: CoreUiItem,
    onDownload: () -> Unit,
    onUpdate: () -> Unit,
    onRemove: () -> Unit,
) {
    val c = Glass.colors
    var confirmRemove by remember(core.id) { mutableStateOf(false) }
    val downloading = core.state == CoreUiState.Downloading

    // Compact card: name/status and one joined meta line on the left,
    // small action buttons beside them instead of a full-width row below.
    val meta = buildList<String> {
        add(
            if (core.installedVersion != null) {
                stringResource(Res.string.cores_installed_version, ltrIsolate(core.installedVersion))
            } else {
                stringResource(Res.string.cores_not_installed_version)
            },
        )
        core.availableVersion?.let { available ->
            add(stringResource(Res.string.cores_available_version, ltrIsolate(available)))
        }
        core.sizeBytes?.let { size ->
            add(stringResource(Res.string.cores_size, ltrIsolate(formatBytes(size))))
        }
    }.joinToString(" · ")
    val hasPrimaryAction = core.state == CoreUiState.NotInstalled ||
        core.state == CoreUiState.UpdateAvailable ||
        core.state == CoreUiState.Error

    Column(
        Modifier.fillMaxWidth().glassModule(c).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        core.name,
                        style = GlassType.subhead().copy(fontWeight = FontWeight.SemiBold),
                        color = c.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (CoreDisplayOrder.isRequired(core.id)) {
                        Text(
                            stringResource(Res.string.cores_required_tag),
                            style = GlassType.footnote().copy(fontWeight = FontWeight.Bold),
                            color = c.tint,
                            maxLines = 1,
                        )
                    }
                    Text(
                        statusLabel(core),
                        style = GlassType.footnote().copy(fontWeight = FontWeight.SemiBold),
                        color = when (core.state) {
                            CoreUiState.Installed -> c.green
                            CoreUiState.UpdateAvailable, CoreUiState.Downloading -> c.tint
                            CoreUiState.Error -> c.red
                            CoreUiState.NotInstalled, CoreUiState.Unavailable -> c.label3
                        },
                        maxLines = 1,
                    )
                }
                Text(meta, style = GlassType.footnote(), color = c.label2)
            }
            if (hasPrimaryAction || core.installedVersion != null) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    when (core.state) {
                        CoreUiState.NotInstalled -> CompactCoreButton(
                            stringResource(Res.string.cores_download),
                            onClick = onDownload,
                        )
                        CoreUiState.UpdateAvailable -> CompactCoreButton(
                            stringResource(Res.string.cores_update),
                            onClick = onUpdate,
                        )
                        CoreUiState.Error -> CompactCoreButton(
                            stringResource(Res.string.cores_retry),
                            onClick = if (core.installedVersion != null) onUpdate else onDownload,
                        )
                        CoreUiState.Installed, CoreUiState.Downloading,
                        CoreUiState.Unavailable -> Unit
                    }
                    if (core.installedVersion != null) {
                        CompactCoreButton(
                            stringResource(Res.string.cores_remove),
                            onClick = { confirmRemove = true },
                            enabled = !downloading,
                            outlined = true,
                        )
                    }
                }
            }
        }
        if (downloading) {
            val progress = core.downloadProgress
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = c.tint,
                    trackColor = c.separator,
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = c.tint,
                    trackColor = c.separator,
                )
            }
        }
        if ((core.state == CoreUiState.Error || core.state == CoreUiState.Unavailable) &&
            !core.errorMessage.isNullOrBlank()
        ) {
            Text(core.errorMessage, style = GlassType.footnote(), color = c.red)
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(Res.string.cores_remove_title, core.name)) },
            text = { Text(stringResource(Res.string.cores_remove_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    onRemove()
                }) { Text(stringResource(Res.string.cores_remove), color = c.red) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) {
                    Text(stringResource(Res.string.cores_cancel))
                }
            },
        )
    }
}

/** Small action button for the compact core card (32dp tall, tight padding). */
@Composable
private fun CompactCoreButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    outlined: Boolean = false,
) {
    val modifier = Modifier.height(32.dp)
    val contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
    val textStyle = GlassType.footnote().copy(fontWeight = FontWeight.SemiBold)
    if (outlined) {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            contentPadding = contentPadding,
        ) {
            Text(label, style = textStyle, maxLines = 1)
        }
    } else {
        Button(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            contentPadding = contentPadding,
        ) {
            Text(label, style = textStyle, maxLines = 1)
        }
    }
}

@Composable
private fun statusLabel(core: CoreUiItem): String = when (core.state) {
    CoreUiState.NotInstalled -> stringResource(Res.string.cores_status_not_installed)
    CoreUiState.Installed -> stringResource(Res.string.cores_status_installed)
    CoreUiState.UpdateAvailable -> stringResource(Res.string.cores_status_update)
    CoreUiState.Error -> stringResource(Res.string.cores_status_error)
    CoreUiState.Unavailable -> stringResource(Res.string.cores_status_unavailable)
    CoreUiState.Downloading -> {
        val progress = core.downloadProgress
        if (progress != null) {
            stringResource(
                Res.string.cores_status_downloading_percent,
                ltrIsolate((progress.coerceIn(0f, 1f) * 100).toInt().toString()),
            )
        } else {
            stringResource(Res.string.cores_status_downloading)
        }
    }
}



/**
 * DoH setup for core downloads only, at the top of the Cores
 * page -- its only place in the app. If cores do not come down
 * or do not update, set this up (test + switch) and continue;
 * it affects nothing else.
 */
@Composable
private fun CoresDohSetupCard(
    store: CoreStoreUi,
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    val c = Glass.colors
    var testState by remember(store) { mutableStateOf(store.dohTestState.value) }
    var lastProvider by remember(store) { mutableStateOf(store.lastDohProvider.value) }
    LaunchedEffect(store) { store.dohTestState.collect { testState = it } }
    LaunchedEffect(store) { store.lastDohProvider.collect { lastProvider = it } }
    val status = testState.status
    val provider = testState.provider ?: lastProvider
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).glassModule(c)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            stringResource(Res.string.cores_doh_title),
            style = GlassType.headline(),
            color = c.label,
        )
        Text(
            stringResource(Res.string.cores_doh_setup_body),
            style = GlassType.subhead(),
            color = c.label2,
        )
        val (statusText, statusColor) = when (status) {
            DohTestState.Status.Testing ->
                stringResource(Res.string.dohsetup_status_testing) to c.tint
            DohTestState.Status.Ok -> (
                if (provider.isNullOrBlank()) {
                    stringResource(Res.string.dohsetup_status_ok_plain)
                } else {
                    stringResource(Res.string.dohsetup_status_ok, ltrIsolate(provider))
                }
                ) to c.green
            DohTestState.Status.Failed -> (
                if (testState.error.isNullOrBlank()) {
                    stringResource(Res.string.dohsetup_status_failed)
                } else {
                    stringResource(
                        Res.string.dohsetup_status_failed_detail,
                        ltrIsolate(testState.error!!),
                    )
                }
                ) to c.red
            DohTestState.Status.Idle -> (
                if (provider.isNullOrBlank()) {
                    stringResource(Res.string.dohsetup_status_not_tested)
                } else {
                    stringResource(Res.string.dohsetup_status_connected, ltrIsolate(provider))
                }
                ) to if (provider.isNullOrBlank()) c.label2 else c.green
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (status == DohTestState.Status.Testing) {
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
            Button(
                onClick = { store.testDoh() },
                enabled = status != DohTestState.Status.Testing,
            ) {
                Text(stringResource(Res.string.dohsetup_test_button))
            }
        }
        SettingsSwitchRow(
            title = stringResource(Res.string.dohsetup_route_cores),
            summary = stringResource(Res.string.dohsetup_route_cores_sum),
            checked = settings.dohRouteCores,
        ) { v ->
            onUpdate { it.copy(dohRouteCores = v, dohSetupDone = true) }
            store.setDohEnabled(v)
        }
    }
}
