package dev.cluvex.zedsecure.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.cluvex.zedsecure.data.config.ConfigRepository
import dev.cluvex.zedsecure.domain.config.FirefoxApi
import dev.cluvex.zedsecure.domain.config.FirefoxError
import dev.cluvex.zedsecure.domain.config.FirefoxException
import dev.cluvex.zedsecure.domain.config.FirefoxQuota
import dev.cluvex.zedsecure.shared.resources.Res
import dev.cluvex.zedsecure.shared.resources.*
import dev.cluvex.zedsecure.ui.platform.FirefoxSignInDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/**
 * Firefox VPN account sheet. Browser sign-in only (Mozilla's page,
 * password never reaches the app); the refresh token is sealed in
 * the repository the moment sign-in succeeds, so refreshing
 * servers/quota afterwards never asks for login again. Servers
 * install as a subscription of Fastly-edge profiles, like the
 * other accounts in all five designs (shared AccountSheet chrome).
 */
@Composable
fun FirefoxSheet(
    repository: ConfigRepository,
    existingSubId: String? = null,
    onDismiss: () -> Unit,
    onAdded: () -> Unit,
) {
    val subscriptions by repository.subscriptions.collectAsStateWithLifecycle()
    val account = existingSubId?.let { id -> subscriptions.firstOrNull { it.id == id } }
        ?: subscriptions.firstOrNull { it.isFirefox }
    var authTick by remember { mutableStateOf(0) }
    val auth = remember(account?.id, subscriptions, authTick) {
        repository.storedFirefoxAuth(account?.id)
    }
    var busy by remember { mutableStateOf(false) }
    var showSignIn by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val savedText = stringResource(Res.string.saved)
    val signedOutText = stringResource(Res.string.firefox_signed_out)
    val verifyingText = stringResource(Res.string.firefox_verifying)
    val fetchingText = stringResource(Res.string.firefox_fetching)
    val expiredText = stringResource(Res.string.firefox_expired)
    val regionText = stringResource(Res.string.firefox_region)
    val quotaText = stringResource(Res.string.firefox_quota_exhausted)
    val failedText = stringResource(Res.string.firefox_failed)

    fun fail(e: Exception) {
        error = when ((e as? FirefoxException)?.error) {
            FirefoxError.EXPIRED, FirefoxError.NOT_SIGNED_IN -> expiredText
            FirefoxError.REGION -> regionText
            FirefoxError.QUOTA -> quotaText
            else -> failedText + (e.message?.let { " ($it)" } ?: "")
        }
    }

    fun refresh() {
        val stored = repository.storedFirefoxAuth(account?.id) ?: return
        if (busy) return
        busy = true
        error = null
        notice = fetchingText
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { FirefoxApi().fetchAccount(stored) }
                repository.installFirefoxSubscription(
                    auth = result.auth,
                    servers = result.servers,
                    existingSubId = account?.id,
                )
                authTick++
                notice = savedText
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if ((e as? FirefoxException)?.error == FirefoxError.EXPIRED) {
                    repository.clearFirefoxAuth(account?.id)
                    authTick++
                }
                notice = null
                fail(e)
            } finally {
                busy = false
            }
        }
    }

    fun onSession(sessionToken: String, email: String?) {
        if (busy) return
        busy = true
        error = null
        notice = verifyingText
        scope.launch {
            try {
                val api = FirefoxApi()
                // The page may still be waiting for the email code;
                // the dialog stays open while we poll (100 x 3 s,
                // the standalone app's device-proven budget).
                var verified = false
                for (attempt in 1..100) {
                    verified = withContext(Dispatchers.IO) {
                        runCatching { api.sessionVerified(sessionToken) }.getOrDefault(false)
                    }
                    if (verified) break
                    delay(3_000)
                }
                if (!verified) {
                    throw FirefoxException(
                        FirefoxError.NOT_SIGNED_IN, 0, "session not verified",
                    )
                }
                notice = fetchingText
                val fresh = withContext(Dispatchers.IO) {
                    api.exchangeSession(sessionToken, email.orEmpty())
                }
                // Seal before the fetch: closing the sheet now must
                // not burn the login.
                repository.savePendingFirefoxAuth(fresh)
                val result = withContext(Dispatchers.IO) { api.fetchAccount(fresh) }
                repository.installFirefoxSubscription(
                    auth = result.auth,
                    servers = result.servers,
                    existingSubId = account?.id,
                )
                authTick++
                showSignIn = false
                notice = savedText
                if (existingSubId == null) onAdded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = null
                fail(e)
            } finally {
                busy = false
            }
        }
    }

    AccountSheet(title = Res.string.firefox_add_title, onDismiss = onDismiss) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(Res.string.add_free_badge),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
            Text(
                stringResource(Res.string.firefox_free_access),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            stringResource(Res.string.firefox_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (auth != null) {
            if (auth.email.isNotBlank()) {
                Text(
                    stringResource(Res.string.firefox_account, auth.email),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                quotaLine(auth.quota),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (account != null) {
                Text(
                    stringResource(Res.string.servers_count, account.serverCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        notice?.let {
            Text(it, color = MaterialTheme.colorScheme.primary)
        }
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
        }
        if (busy) {
            CircularProgressIndicator()
        }
        if (auth != null) {
            Button(
                onClick = { refresh() },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(Res.string.firefox_refresh)) }
            OutlinedButton(
                onClick = {
                    repository.clearFirefoxAuth(account?.id)
                    account?.let { repository.removeSubscription(it.id) }
                    authTick++
                    notice = signedOutText
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(Res.string.firefox_sign_out)) }
        } else {
            Button(
                onClick = { showSignIn = true },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(Res.string.firefox_sign_in)) }
        }
        OutlinedButton(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(Res.string.close)) }
    }

    if (showSignIn) {
        FirefoxSignInDialog(
            title = stringResource(Res.string.firefox_add_title),
            body = stringResource(Res.string.firefox_signin_body),
            closeLabel = stringResource(Res.string.close),
            onSession = { token, email -> onSession(token, email) },
            onDismiss = { showSignIn = false },
        )
    }
}

@Composable
private fun quotaLine(quota: FirefoxQuota?): String = when {
    quota == null -> stringResource(Res.string.firefox_quota_unknown)
    quota.unlimited -> stringResource(Res.string.firefox_quota_unlimited)
    else -> stringResource(
        Res.string.firefox_quota_remaining,
        formatGb(quota.remainingBytes),
        formatGb(quota.limitBytes),
    )
}

private fun formatGb(bytes: Long): String {
    val gb = bytes / 1_000_000_000.0
    val whole = gb.toLong()
    val tenth = ((gb - whole) * 10).toLong()
    return if (tenth == 0L) "$whole GB" else "$whole.$tenth GB"
}
