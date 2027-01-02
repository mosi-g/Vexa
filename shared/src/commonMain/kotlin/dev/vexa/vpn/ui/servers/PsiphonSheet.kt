@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.vexa.vpn.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.*
import dev.vexa.vpn.domain.config.PsiphonConfigBuilder
import dev.vexa.vpn.domain.config.PsiphonProfile
import dev.vexa.vpn.domain.config.VpnProfile
import dev.vexa.vpn.ui.components.PickerField
import dev.vexa.vpn.ui.platform.appVerticalScroll

@Composable
fun PsiphonSheet(
    initial: PsiphonProfile? = null,
    initialName: String = "",
    aetherProfiles: List<VpnProfile> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (name: String, PsiphonProfile) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    // Over Aether is controlled only from the setup page's
    // Psiphon section switch.
    val overAether = dev.vexa.vpn.domain.model.AetherRoutingState
        .enabled(dev.vexa.vpn.domain.model.AetherRouteTarget.Psiphon)
    var aetherProfileId by remember {
        mutableStateOf(
            initial?.aetherProfileId?.ifBlank { aetherProfiles.firstOrNull()?.id.orEmpty() }
                ?: aetherProfiles.firstOrNull()?.id.orEmpty(),
        )
    }
    var country by remember { mutableStateOf(initial?.country ?: "") }
    // Normalize so legacy/unknown saved modes land on a picker option.
    var mode by remember {
        mutableStateOf(PsiphonConfigBuilder.mode(initial?.mode ?: PsiphonConfigBuilder.MODE_AUTO))
    }
    var workers by remember {
        mutableStateOf(PsiphonConfigBuilder.snapWorkers(initial?.workers ?: PsiphonConfigBuilder.DEFAULT_WORKERS))
    }
    var cdnIps by remember { mutableStateOf(initial?.cdnIps ?: "") }
    var cdnSni by remember { mutableStateOf(initial?.cdnSni ?: "") }
    val isValid = PsiphonConfigBuilder.isValid(mode, cdnIps, cdnSni)

    ModalBottomSheet(
        onDismissRequest = onDismiss,

        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
    ) {
        dev.vexa.vpn.ui.platform.SecureWindow()
        Column(
            Modifier
                .fillMaxWidth()
                .appVerticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(Res.string.psiphon_add_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(Res.string.manual_remark)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            PsiphonCountryField(
                selected = country,
                onSelect = { country = it },
            )
            PickerField(
                label = stringResource(Res.string.psiphon_mode),
                options = PsiphonConfigBuilder.MODES.map { it to it },
                selected = mode,
                onSelect = { mode = it },
            )
            if (mode == PsiphonConfigBuilder.MODE_CDN ||
                mode == PsiphonConfigBuilder.MODE_CDN_AUTO
            ) {
                OutlinedTextField(
                    value = cdnIps,
                    onValueChange = { cdnIps = it },
                    label = { Text(stringResource(Res.string.psiphon_cdn_ips)) },
                    placeholder = { Text("1.2.3.4, 5.6.7.8") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = cdnSni,
                    onValueChange = { cdnSni = it },
                    label = { Text(stringResource(Res.string.psiphon_cdn_sni)) },
                    placeholder = { Text("example.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(Res.string.psiphon_cdn_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            PickerField(
                label = stringResource(Res.string.psiphon_workers),
                options = PsiphonConfigBuilder.WORKERS.map { it to it.toString() },
                selected = workers,
                onSelect = { workers = it },
            )
            Text(
                stringResource(Res.string.psiphon_workers_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                enabled = isValid,
                onClick = {
                    onSave(
                        name.trim(),
                        PsiphonProfile(
                            country = country.trim(),
                            mode = mode,
                            cdnIps = cdnIps.trim(),
                            cdnSni = cdnSni.trim(),
                            workers = workers,
                            overAether = overAether,
                            aetherProfileId = aetherProfileId,
                        ),
                    )
                },
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                Text(stringResource(Res.string.action_save), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
