package dev.cluvex.zedsecure.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import dev.cluvex.zedsecure.domain.config.RawConfigLeak
import dev.cluvex.zedsecure.shared.resources.Res
import dev.cluvex.zedsecure.shared.resources.action_cancel
import dev.cluvex.zedsecure.shared.resources.raw_leak_body
import dev.cluvex.zedsecure.shared.resources.raw_leak_default_direct
import dev.cluvex.zedsecure.shared.resources.raw_leak_direct_dns
import dev.cluvex.zedsecure.shared.resources.raw_leak_direct_rule
import dev.cluvex.zedsecure.shared.resources.raw_leak_import_anyway
import dev.cluvex.zedsecure.shared.resources.raw_leak_plaintext_dns
import dev.cluvex.zedsecure.shared.resources.raw_leak_sniffing_off
import dev.cluvex.zedsecure.shared.resources.raw_leak_title
import org.jetbrains.compose.resources.stringResource

/** One warning line per detected leak risk, for dialog bodies. */
@Composable
internal fun RawConfigLeakRiskLines(risks: List<RawConfigLeak.Risk>) {
    for (risk in risks) {
        Text(
            "• " + stringResource(
                when (risk) {
                    RawConfigLeak.Risk.DefaultDirect -> Res.string.raw_leak_default_direct
                    RawConfigLeak.Risk.DirectRoutingRule -> Res.string.raw_leak_direct_rule
                    RawConfigLeak.Risk.PlaintextDns -> Res.string.raw_leak_plaintext_dns
                    RawConfigLeak.Risk.DirectDns -> Res.string.raw_leak_direct_dns
                    RawConfigLeak.Risk.SniffingOff -> Res.string.raw_leak_sniffing_off
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/**
 * Import-time warning for a raw config whose own routing/DNS can
 * leak (see [RawConfigLeak]). The user decides: import anyway, or
 * cancel and nothing is stored.
 */
@Composable
internal fun RawConfigLeakDialog(
    risks: List<RawConfigLeak.Risk>,
    onProceed: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(Res.string.raw_leak_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(Res.string.raw_leak_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                RawConfigLeakRiskLines(risks)
            }
        },
        confirmButton = {
            TextButton(onClick = onProceed) {
                Text(stringResource(Res.string.raw_leak_import_anyway))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(stringResource(Res.string.action_cancel))
            }
        },
    )
}
