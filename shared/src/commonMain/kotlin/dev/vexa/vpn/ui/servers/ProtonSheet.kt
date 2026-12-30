@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.vexa.vpn.ui.servers

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.vexa.vpn.data.config.ConfigRepository
import dev.vexa.vpn.domain.config.ProtonApi
import dev.vexa.vpn.domain.config.ProtonError
import dev.vexa.vpn.domain.config.ProtonException
import dev.vexa.vpn.domain.config.ProtonMeta
import dev.vexa.vpn.domain.config.Subscription
import dev.vexa.vpn.domain.config.ProtonResult
import dev.vexa.vpn.domain.config.ProtonStoredAuth
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.*
import dev.vexa.vpn.domain.config.ProtonVerificationException
import dev.vexa.vpn.ui.platform.ProtonSignInDialog
import dev.vexa.vpn.ui.platform.ProtonVerifyDialog
import dev.vexa.vpn.ui.platform.appVerticalScroll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * Proton VPN, free: sign in once on Proton's official page (the
 * password never reaches the app) or take a credentialless guest
 * account, then every server the account may use is installed as
 * WireGuard configs inside one subscription, like Windscribe. The
 * guest/account session is persisted sealed, so refresh reuses the
 * same account and only an expired session signs in (or mints a
 * fresh guest) again.
 *
 * With [existingSubId] this is the "Check account" sheet: it opens
 * and stays open showing the account details, and fetching servers
 * again is an explicit button — never an automatic fetch that
 * installs and closes the sheet. Only a brand-new account calls
 * [onAdded] (and closes) after its first install.
 */
@Composable
fun ProtonSheet(
    repository: ConfigRepository,
    existingSubId: String? = null,
    initialOverAether: Boolean = false,
    initialMode: String? = null,
    initialAetherProfileId: String = "",
    onDismiss: () -> Unit,
    onAdded: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    // No Mode picker: Proton profiles are always WireGuard, direct
    // or over Aether per the Over Aether section switch (the only
    // control). A legacy HTTPS-proxy install converts back to
    // WireGuard on the next fetch/refresh.
    val overAether = dev.vexa.vpn.domain.model.AetherRoutingState.enabled(
        dev.vexa.vpn.domain.model.AetherRouteTarget.Proton,
    )
    val mode = if (overAether) Subscription.MODE_AETHER else Subscription.MODE_DIRECT
    val aetherProfiles = remember { repository.aetherProfiles() }
    val aetherProfileId = initialAetherProfileId
        .ifBlank { aetherProfiles.firstOrNull()?.id.orEmpty() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // Servers installed by an explicit fetch in this sheet; shown as a
    // summary while the sheet stays open (existing account only).
    var installedCount by remember { mutableStateOf<Int?>(null) }
    val subscriptions by repository.subscriptions.collectAsStateWithLifecycle()
    val account = existingSubId?.let { id -> subscriptions.firstOrNull { it.id == id } }
    val storedAuth = remember(existingSubId, account?.lastUpdated, installedCount, error) {
        repository.storedProtonAuth(existingSubId)
    }
    var signInUrl by remember { mutableStateOf<String?>(null) }
    val guestApi = remember { ProtonApi() }
    var verify by remember { mutableStateOf<ProtonVerificationException?>(null) }

    val errNotSignedIn = stringResource(Res.string.proton_err_not_signed_in)
    val errExpired = stringResource(Res.string.proton_err_expired)
    val errNoServers = stringResource(Res.string.proton_err_no_servers)
    val errNetwork = stringResource(Res.string.proton_err_network)
    val errConfig = stringResource(Res.string.proton_err_config)
    val errGuest = stringResource(Res.string.proton_err_guest)
    val errProxyCredential = stringResource(Res.string.proton_err_proxy_credential)

    fun install(result: ProtonResult, auth: ProtonStoredAuth?) {
        val sub = repository.installProtonSubscription(
            entries = result.entries,
            premium = result.premium,
            overAether = overAether,
            existingSubId = existingSubId,
            // Persisted sealed so the next refresh reuses this account.
            auth = auth,
            aetherProfileId = aetherProfileId,
            mode = mode,
        )
        if (existingSubId == null) {
            onAdded()
        } else {
            // Check-account sheet: stay open, just report the count.
            installedCount = sub.serverCount
        }
    }

    fun fetch(cookies: String, userAgent: String, onExpired: (() -> Unit)? = null) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val result = ProtonApi().fetchServers(cookies, userAgent, mode)
                install(
                    result,
                    ProtonStoredAuth(guest = false, cookies = cookies, userAgent = userAgent),
                )
            } catch (e: ProtonException) {
                if (e.error == ProtonError.EXPIRED || e.error == ProtonError.NOT_SIGNED_IN) {
                    repository.clearProtonAuth(existingSubId)
                }
                if (e.error == ProtonError.EXPIRED && onExpired != null) {
                    // Saved session died: only now ask for sign-in again.
                    onExpired()
                } else {
                    error = when (e.error) {
                        ProtonError.NOT_SIGNED_IN -> errNotSignedIn
                        ProtonError.EXPIRED -> errExpired
                        ProtonError.NO_SERVERS -> errNoServers
                        ProtonError.NETWORK -> errNetwork
                        ProtonError.GUEST_DISABLED -> errGuest
                        ProtonError.PROXY_CREDENTIAL -> errProxyCredential
                        ProtonError.CONFIG -> errConfig +
                            if (e.detail.isBlank()) "" else " (${e.detail})"
                    }
                }
            } catch (e: Exception) {
                error = errNetwork
            } finally {
                busy = false
            }
        }
    }

    fun guest(verification: Pair<String, String>? = null) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val result = guestApi.createGuest(verification, mode)
                install(result, guestApi.currentGuestAuth)
            } catch (e: ProtonVerificationException) {
                verify = e
            } catch (e: ProtonException) {
                error = when (e.error) {
                    ProtonError.GUEST_DISABLED -> errGuest
                    ProtonError.NO_SERVERS -> errNoServers
                    ProtonError.NETWORK -> errNetwork
                    ProtonError.EXPIRED -> errExpired
                    ProtonError.PROXY_CREDENTIAL -> errProxyCredential
                    else -> errConfig + if (e.detail.isBlank()) "" else " (${e.detail})"
                }
            } catch (e: Exception) {
                error = errNetwork
            } finally {
                busy = false
            }
        }
    }

    /** Refresh the persisted guest account; a fresh guest only on expiry. */
    fun refreshGuest(auth: ProtonStoredAuth) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val result = ProtonApi().fetchGuest(auth.uid, auth.token, mode)
                install(result, auth)
                // The sheet stays open now, so busy must clear here
                // (the expired branch below hands over to guest()).
                busy = false
            } catch (e: ProtonException) {
                busy = false
                if (e.error == ProtonError.EXPIRED) {
                    repository.clearProtonAuth(existingSubId)
                    guest()
                } else {
                    error = when (e.error) {
                        ProtonError.NO_SERVERS -> errNoServers
                        ProtonError.NETWORK -> errNetwork
                        ProtonError.GUEST_DISABLED -> errGuest
                        ProtonError.PROXY_CREDENTIAL -> errProxyCredential
                    else -> errConfig + if (e.detail.isBlank()) "" else " (${e.detail})"
                    }
                }
            } catch (e: Exception) {
                busy = false
                error = errNetwork
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
    ) {
        dev.vexa.vpn.ui.platform.SecureWindow()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .appVerticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(Res.string.proton_add_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            if (existingSubId == null) {
                Text(
                    stringResource(Res.string.proton_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                // Account details from the installed subscription and
                // the saved session — shown without any fetch.
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(Res.string.windscribe_account),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            account?.name?.takeIf { it.isNotBlank() }
                                ?: stringResource(Res.string.proton_add_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            stringResource(
                                if (account?.windscribePremium == true) {
                                    Res.string.windscribe_premium
                                } else {
                                    Res.string.windscribe_free
                                },
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        stringResource(
                            when {
                                storedAuth == null -> Res.string.proton_session_none
                                storedAuth.guest -> Res.string.proton_account_guest
                                else -> Res.string.proton_account_signed_in
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        stringResource(Res.string.servers_count, account?.serverCount ?: 0),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (overAether) {
                Text(
                    stringResource(Res.string.proton_mode_aether_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (error != null) {
                Text(error!!, color = MaterialTheme.colorScheme.error)
            }
            installedCount?.let { count ->
                Text(
                    stringResource(Res.string.subs_updated, count),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (busy) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text(stringResource(Res.string.proton_fetching))
                }
            }
            if (existingSubId != null && storedAuth != null) {
                // Explicit re-fetch with the saved session; the sheet
                // stays open and only an expired sign-in reopens the
                // sign-in page (an expired guest mints a fresh one).
                Button(
                    onClick = {
                        val stored = repository.storedProtonAuth(existingSubId)
                        when {
                            stored == null -> signInUrl = ProtonApi.SIGN_IN_URL
                            stored.guest -> refreshGuest(stored)
                            else -> fetch(stored.cookies, stored.userAgent) {
                                signInUrl = ProtonApi.SIGN_IN_URL
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(Res.string.account_fetch_servers)) }
            }
            if (existingSubId == null || storedAuth?.guest != true) {
                val guestButton: @Composable () -> Unit = {
                    Text(stringResource(Res.string.proton_guest))
                }
                if (existingSubId == null) {
                    Button(
                        onClick = {
                            // Same guest account as last time, not a new
                            // one, unless Proton says it expired.
                            val stored = repository.storedProtonAuth(existingSubId)
                            if (stored != null && stored.guest) refreshGuest(stored) else guest()
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { guestButton() }
                } else {
                    OutlinedButton(
                        onClick = { guest() },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { guestButton() }
                }
            }
            OutlinedButton(
                onClick = {
                    val stored = repository.storedProtonAuth(existingSubId)
                    if (existingSubId == null && stored != null && !stored.guest) {
                        fetch(stored.cookies, stored.userAgent) {
                            signInUrl = ProtonApi.SIGN_IN_URL
                        }
                    } else {
                        // Existing account: this is the re-login /
                        // switch-account path, so go straight to the
                        // sign-in page instead of fetching silently.
                        signInUrl = ProtonApi.SIGN_IN_URL
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(Res.string.proton_sign_in)) }
            if (existingSubId != null) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(Res.string.close)) }
            }
        }
    }

    signInUrl?.let { url ->
        ProtonSignInDialog(
            url = url,
            title = stringResource(Res.string.proton_add_title),
            body = stringResource(Res.string.proton_android_only),
            doneLabel = stringResource(Res.string.proton_done),
            closeLabel = stringResource(Res.string.close),
            onSession = { cookies, userAgent ->
                signInUrl = null
                fetch(cookies, userAgent)
            },
            onDismiss = { signInUrl = null },
        )
    }

    verify?.let { challenge ->
        ProtonVerifyDialog(
            challenge = challenge.challenge,
            methods = challenge.methods,
            title = stringResource(Res.string.proton_add_title),
            body = stringResource(Res.string.proton_android_only),
            closeLabel = stringResource(Res.string.close),
            onSolved = { token, type ->
                verify = null
                guest(token to type)
            },
            onDismiss = { verify = null },
        )
    }
}
