@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.vexa.vpn.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vexa.vpn.data.config.ConfigRepository
import dev.vexa.vpn.domain.config.VpnProfile
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.*
import dev.vexa.vpn.ui.platform.LocalPlatform
import dev.vexa.vpn.ui.settings.DnsScannerPage
import dev.vexa.vpn.ui.settings.ScanPick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ResolverScanTools(
    repository: ConfigRepository?,
    domain: String,
    recordType: String,
    profile: () -> VpnProfile?,
    onAddResolvers: ((List<String>) -> Unit)? = null,
) {
    val platform = LocalPlatform.current
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(false) }
    val canScan = platform.dnsScanner != null
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (canScan) {
            FilledTonalButton(
                onClick = { scanning = true },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Icon(painterResource(Res.drawable.ic_fill_radar), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(Res.string.dnsscan_find), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        OutlinedButton(
            onClick = {
                scope.launch {
                    val local = withContext(Dispatchers.Default) { platform.systemDnsServers() }
                    if (local.isEmpty()) {
                        platform.toast(getString(Res.string.dnsscan_local_none))
                    } else {
                        // Found resolvers go into this config's own list.
                        onAddResolvers?.invoke(local)
                        platform.toast(getString(Res.string.dnsscan_local_added, local.size))
                    }
                }
            },
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Icon(painterResource(Res.drawable.ic_fill_router), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(Res.string.dnsscan_local), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    OutlinedButton(
        onClick = {
            scope.launch {
                val picked = platform.pickFileBytes() ?: return@launch
                val found = withContext(Dispatchers.Default) {
                    parseResolverFile(picked.bytes.decodeToString())
                }
                if (found.isEmpty()) {
                    platform.toast(getString(Res.string.resolver_import_none))
                } else {
                    onAddResolvers?.invoke(found)
                    platform.toast(getString(Res.string.resolver_import_added, found.size))
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Icon(painterResource(Res.drawable.ic_upload), contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(Res.string.resolver_import_file), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (scanning) {
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { scanning = false }, sheetState = state) {
            DnsScannerPage(
                contentPadding = PaddingValues(bottom = 24.dp),
                modifier = Modifier.fillMaxWidth().fillMaxHeight(0.94f),
                repository = repository,
                pick = ScanPick(
                    domain = domain.trim(),
                    recordType = recordType,
                    profile = profile(),
                    onApply = { list ->
                        if (list.isNotEmpty()) onAddResolvers?.invoke(list)
                        scanning = false
                    },
                ),
            )
        }
    }
}


/** Extract resolver addresses from a user file: one per line,
 *  CSV, JSON, or free text. IPv4 (optionally host:port) and
 *  bracketed/plain IPv6 are kept; duplicates and invalid IPv4
 *  octets are dropped, order preserved. */
internal fun parseResolverFile(text: String): List<String> {
    val ipv4 = Regex("""(?<![0-9.])(\d{1,3}(?:\.\d{1,3}){3})(?::(\d{1,5}))?(?![0-9.])""")
    val found = linkedSetOf<String>()
    ipv4.findAll(text).forEach { m ->
        val ip = m.groupValues[1]
        if (ip.split('.').all { it.toInt() in 0..255 }) {
            val port = m.groupValues[2].toIntOrNull()
            found += if (port != null && port in 1..65535) "$ip:$port" else ip
        }
    }
    // Plain/bracketed IPv6 tokens (must contain :: or >=4 groups).
    Regex("""\[?([0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7})\]?""").findAll(text).forEach { m ->
        val ip = m.groupValues[1]
        if (ip.contains("::") || ip.count { it == ':' } >= 4) found += ip.lowercase()
    }
    return found.toList()
}
