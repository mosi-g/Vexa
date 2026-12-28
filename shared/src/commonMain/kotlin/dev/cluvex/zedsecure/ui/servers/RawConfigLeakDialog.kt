package dev.cluvex.zedsecure.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import dev.cluvex.zedsecure.domain.config.ImportWarningSet
import dev.cluvex.zedsecure.domain.config.RawConfigLeak
import dev.cluvex.zedsecure.shared.resources.Res
import dev.cluvex.zedsecure.shared.resources.action_cancel
import dev.cluvex.zedsecure.shared.resources.import_warning_body
import dev.cluvex.zedsecure.shared.resources.import_warning_insecure_tls
import dev.cluvex.zedsecure.shared.resources.import_warning_title
import dev.cluvex.zedsecure.shared.resources.raw_leak_body
import dev.cluvex.zedsecure.shared.resources.raw_leak_default_direct
import dev.cluvex.zedsecure.shared.resources.raw_leak_direct_dns
import dev.cluvex.zedsecure.shared.resources.raw_leak_direct_rule
import dev.cluvex.zedsecure.shared.resources.raw_leak_import_anyway
import dev.cluvex.zedsecure.shared.resources.raw_leak_open_inbound
import dev.cluvex.zedsecure.shared.resources.raw_leak_plaintext_dns
import dev.cluvex.zedsecure.shared.resources.raw_leak_sniffing_off
import dev.cluvex.zedsecure.shared.resources.raw_leak_title
import dev.cluvex.zedsecure.shared.resources.subscription_http_warning_body
import dev.cluvex.zedsecure.shared.resources.subscription_http_warning_title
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
                    RawConfigLeak.Risk.OpenInbound -> Res.string.raw_leak_open_inbound
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/** Warning lines for a whole [ImportWarningSet], for dialog bodies. */
@Composable
internal fun ImportWarningLines(warnings: ImportWarningSet) {
    if (warnings.insecureTls) {
        Text(
            "• " + stringResource(Res.string.import_warning_insecure_tls),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (warnings.cleartextSubscription) {
        Text(
            "• " + stringResource(Res.string.subscription_http_warning_title) + ": " +
                stringResource(Res.string.subscription_http_warning_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
    RawConfigLeakRiskLines(warnings.leakRisks)
}

/**
 * Shared import-time confirmation: insecure TLS, an `http://`
 * subscription download, and/or raw-config leak risks. The user
 * decides explicitly; cancelling saves and downloads nothing.
 * There is no setting to disable this warning.
 */
@Composable
internal fun ImportWarningDialog(
    warnings: ImportWarningSet,
    onProceed: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(Res.string.import_warning_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(Res.string.import_warning_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ImportWarningLines(warnings)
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

/** A pending [ImportWarningDialog] plus what to do on each answer. */
internal class ImportWarningPrompt(
    val warnings: ImportWarningSet,
    val proceed: () -> Unit,
    val cancel: () -> Unit,
)

/**
 * Holds the pending import-warning dialog for a screen and adapts
 * it to the repository's suspend confirmer: [confirm] shows the
 * dialog and resumes with the user's answer. Cancelling (or the
 * screen going away) resumes false, so nothing is saved.
 */
internal class ImportWarningConfirmerState {
    var prompt by androidx.compose.runtime.mutableStateOf<ImportWarningPrompt?>(null)

    suspend fun confirm(warnings: ImportWarningSet): Boolean {
        if (warnings.isEmpty) return true
        return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            prompt = ImportWarningPrompt(
                warnings,
                proceed = { if (cont.isActive) cont.resumeWith(Result.success(true)) },
                cancel = { if (cont.isActive) cont.resumeWith(Result.success(false)) },
            )
            cont.invokeOnCancellation { prompt = null }
        }
    }

    @Composable
    fun Dialog() {
        prompt?.let { pending ->
            ImportWarningDialog(
                warnings = pending.warnings,
                onProceed = {
                    prompt = null
                    pending.proceed()
                },
                onCancel = {
                    prompt = null
                    pending.cancel()
                },
            )
        }
    }
}

@Composable
internal fun rememberImportWarningConfirmer(): ImportWarningConfirmerState =
    androidx.compose.runtime.remember { ImportWarningConfirmerState() }
