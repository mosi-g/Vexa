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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.*
import dev.vexa.vpn.domain.config.VpnProfile
import dev.vexa.vpn.ui.platform.appVerticalScroll
import org.jetbrains.compose.resources.stringResource

@Composable
fun TorSheet(
    initialName: String = "",
    initialOverAether: Boolean = false,
    aetherProfiles: List<VpnProfile> = emptyList(),
    initialAetherProfileId: String = "",
    onDismiss: () -> Unit,
    onSave: (name: String, overAether: Boolean, aetherProfileId: String) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    // Over Aether is controlled only from the setup page's Tor
    // section switch.
    val overAether = dev.vexa.vpn.domain.model.AetherRoutingState
        .enabled(dev.vexa.vpn.domain.model.AetherRouteTarget.Tor)
    var aetherProfileId by remember {
        mutableStateOf(initialAetherProfileId.ifBlank { aetherProfiles.firstOrNull()?.id.orEmpty() })
    }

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
                stringResource(Res.string.tor_add_title),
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

            Button(
                onClick = { onSave(name.trim(), overAether, aetherProfileId) },
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                Text(stringResource(Res.string.action_save), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
