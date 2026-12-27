package dev.cluvex.zedsecure.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.cluvex.zedsecure.data.config.ConfigRepository
import dev.cluvex.zedsecure.domain.config.HideMeApi
import dev.cluvex.zedsecure.domain.config.HideMeError
import dev.cluvex.zedsecure.domain.config.HideMeException
import dev.cluvex.zedsecure.shared.resources.Res
import dev.cluvex.zedsecure.shared.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/**
 * hide.me account sheet. Guest first (the official no-sign-up
 * flow: hide.me creates an account for this install), or
 * username/password for an existing account. The password is
 * exchanged for a token in memory and cleared from the field;
 * only the token is sealed in the repository, so refreshing
 * servers afterwards never asks for login again. Free locations
 * install as a subscription like the other accounts (shared
 * AccountSheet chrome, so every design renders it).
 */
@Composable
fun HideMeSheet(
    repository: ConfigRepository,
    existingSubId: String? = null,
    onDismiss: () -> Unit,
    onAdded: () -> Unit,
) {
    val subscriptions by repository.subscriptions.collectAsStateWithLifecycle()
    val account = existingSubId?.let { id -> subscriptions.firstOrNull { it.id == id } }
        ?: subscriptions.firstOrNull { it.isHideMe }
    var authTick by remember { mutableStateOf(0) }
    val auth = remember(account?.id, subscriptions, authTick) {
        repository.storedHideMeAuth(account?.id)
    }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val savedText = stringResource(Res.string.saved)
    val signedOutText = stringResource(Res.string.hideme_signed_out)
    val fetchingText = stringResource(Res.string.hideme_fetching)
    val authFailedText = stringResource(Res.string.hideme_auth_failed)
    val expiredText = stringResource(Res.string.hideme_expired)
    val bootstrapText = stringResource(Res.string.hideme_bootstrap)
    val upgradeText = stringResource(Res.string.hideme_upgrade)
    val failedText = stringResource(Res.string.hideme_failed)

    fun fail(e: Exception, signingIn: Boolean) {
        error = when ((e as? HideMeException)?.error) {
            HideMeError.AUTH -> if (signingIn) authFailedText else expiredText
            HideMeError.BOOTSTRAP -> bootstrapText
            HideMeError.UPGRADE -> upgradeText
            else -> failedText + (e.message?.let { " ($it)" } ?: "")
        }
    }

    fun run(signingIn: Boolean, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        notice = fetchingText
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                authTick++
                notice = savedText
                if (signingIn && existingSubId == null) onAdded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if ((e as? HideMeException)?.error == HideMeError.AUTH && !signingIn) {
                    repository.clearHideMeAuth(account?.id)
                    authTick++
                }
                notice = null
                fail(e, signingIn)
            } finally {
                busy = false
            }
        }
    }

    fun guest() = run(signingIn = true) {
        val api = HideMeApi()
        // Reuse the sealed install identifier when there is one,
        // so this install keeps the same guest account.
        val identifier = repository.storedHideMeAuth(account?.id)
            ?.deviceIdentifier?.takeIf { it.isNotBlank() }
            ?: HideMeApi.newDeviceIdentifier()
        val result = api.guestAccount(identifier)
        // Seal before installing: closing the sheet now must not
        // burn the guest account.
        repository.savePendingHideMeAuth(result.auth)
        repository.installHideMeSubscription(
            auth = result.auth,
            servers = result.servers,
            existingSubId = account?.id,
        )
    }

    fun signIn() {
        val user = username
        val pass = password
        password = ""
        run(signingIn = true) {
            val result = HideMeApi().loginAccount(user, pass)
            repository.savePendingHideMeAuth(result.auth)
            repository.installHideMeSubscription(
                auth = result.auth,
                servers = result.servers,
                existingSubId = account?.id,
            )
        }
    }

    fun refresh() {
        val stored = repository.storedHideMeAuth(account?.id) ?: return
        run(signingIn = false) {
            val result = HideMeApi().fetchAccount(stored)
            repository.installHideMeSubscription(
                auth = result.auth,
                servers = result.servers,
                existingSubId = account?.id,
            )
        }
    }

    AccountSheet(title = Res.string.hideme_add_title, onDismiss = onDismiss) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(Res.string.add_free_badge),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
            Text(
                stringResource(Res.string.hideme_free_access),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            stringResource(Res.string.hideme_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (auth != null) {
            if (auth.username.isNotBlank()) {
                Text(
                    stringResource(
                        if (auth.guest) Res.string.hideme_guest_account
                        else Res.string.hideme_account,
                        auth.username,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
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
            ) { Text(stringResource(Res.string.hideme_refresh)) }
            OutlinedButton(
                onClick = {
                    repository.clearHideMeAuth(account?.id)
                    account?.let { repository.removeSubscription(it.id) }
                    authTick++
                    notice = signedOutText
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(Res.string.hideme_sign_out)) }
        } else {
            Button(
                onClick = { guest() },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(Res.string.hideme_guest)) }
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text(stringResource(Res.string.hideme_username)) },
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(stringResource(Res.string.hideme_password)) },
                singleLine = true,
                enabled = !busy,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                onClick = { signIn() },
                enabled = !busy && username.isNotBlank() && password.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(Res.string.hideme_sign_in)) }
        }
        OutlinedButton(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(Res.string.close)) }
    }
}
