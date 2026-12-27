package dev.cluvex.zedsecure.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.cluvex.zedsecure.data.config.ConfigRepository
import dev.cluvex.zedsecure.shared.resources.Res
import dev.cluvex.zedsecure.shared.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * Residential VPN account sheet. There is no account to sign into:
 * the sheet is the explicit bandwidth-sharing consent (default off,
 * unchecked every time it is first shown) plus install/withdraw.
 * Agreeing installs the 120 country profiles as a subscription;
 * withdrawing stops sharing and removes them. The consent text
 * states plainly that the phone becomes an exit node for others
 * while idle/charging, Wi-Fi preferred.
 */
@Composable
fun ResidentialSheet(
    repository: ConfigRepository,
    existingSubId: String? = null,
    onDismiss: () -> Unit,
    onAdded: () -> Unit,
) {
    val subscriptions by repository.subscriptions.collectAsStateWithLifecycle()
    val account = existingSubId?.let { id -> subscriptions.firstOrNull { it.id == id } }
        ?: subscriptions.firstOrNull { it.isResidential }
    val consentOn = remember(account?.id, subscriptions) {
        repository.residentialConsent(account?.id)
    }
    var agreed by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val withdrawnText = stringResource(Res.string.residential_withdrawn)
    val savedText = stringResource(Res.string.saved)

    AccountSheet(title = Res.string.residential_add_title, onDismiss = onDismiss) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(Res.string.add_free_badge),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
            Text(
                stringResource(Res.string.residential_free_access),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            stringResource(Res.string.residential_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(Res.string.residential_consent_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Text(
            stringResource(Res.string.residential_consent_body),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            stringResource(Res.string.residential_unavailable),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        notice?.let {
            Text(it, color = MaterialTheme.colorScheme.primary)
        }
        if (account != null && consentOn) {
            Text(
                stringResource(Res.string.residential_enabled_note),
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedButton(
                onClick = {
                    repository.installResidentialSubscription(existingSubId = account.id)
                    notice = savedText
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(Res.string.residential_refresh)) }
            Button(
                onClick = {
                    repository.withdrawResidentialConsent(account.id)
                    notice = withdrawnText
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(Res.string.residential_withdraw)) }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(checked = agreed, onCheckedChange = { agreed = it })
                Text(
                    stringResource(Res.string.residential_consent_check),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Button(
                onClick = {
                    repository.installResidentialSubscription(
                        consent = true,
                        existingSubId = account?.id,
                    )
                    if (existingSubId == null) onAdded() else notice = savedText
                },
                enabled = agreed,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(Res.string.residential_enable)) }
        }
        OutlinedButton(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(Res.string.close)) }
    }
}
