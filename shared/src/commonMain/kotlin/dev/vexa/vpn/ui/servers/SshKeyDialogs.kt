package dev.vexa.vpn.ui.servers

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dev.vexa.vpn.core.SshHostKeys
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.ssh_key_changed_body
import dev.vexa.vpn.shared.resources.ssh_key_changed_dismiss
import dev.vexa.vpn.shared.resources.ssh_key_changed_title
import dev.vexa.vpn.shared.resources.ssh_tofu_body
import dev.vexa.vpn.shared.resources.ssh_tofu_reject
import dev.vexa.vpn.shared.resources.ssh_tofu_title
import dev.vexa.vpn.shared.resources.ssh_tofu_trust
import dev.vexa.vpn.ui.format.ltrIsolate
import org.jetbrains.compose.resources.stringResource

/**
 * Hosts the SSH host-key prompts at the app root, so a first
 * connection (or a changed key) is answered wherever the user is:
 *
 * - a first-connection key is shown with its SHA-256 fingerprint
 *   and trusted only on an explicit tap; dismissing refuses it;
 * - a changed key only warns — the connection has already been
 *   refused, and trusting the new key stays an edit-screen action
 *   after checking it out of band.
 */
@Composable
internal fun SshKeyDialogs() {
    val pending by SshHostKeys.pending.collectAsState()
    val changed by SshHostKeys.changedWarning.collectAsState()

    pending?.let { prompt ->
        AlertDialog(
            onDismissRequest = { SshHostKeys.answerPending(false) },
            title = { Text(stringResource(Res.string.ssh_tofu_title)) },
            text = {
                Text(
                    stringResource(
                        Res.string.ssh_tofu_body,
                        ltrIsolate(prompt.place),
                        prompt.key.type,
                        ltrIsolate(prompt.key.fingerprint),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { SshHostKeys.answerPending(true) }) {
                    Text(stringResource(Res.string.ssh_tofu_trust))
                }
            },
            dismissButton = {
                TextButton(onClick = { SshHostKeys.answerPending(false) }) {
                    Text(stringResource(Res.string.ssh_tofu_reject))
                }
            },
        )
    }

    if (pending == null) {
        changed?.let { warning ->
            AlertDialog(
                onDismissRequest = { SshHostKeys.dismissChangedWarning() },
                title = { Text(stringResource(Res.string.ssh_key_changed_title)) },
                text = {
                    Text(
                        stringResource(
                            Res.string.ssh_key_changed_body,
                            ltrIsolate(warning.place),
                            warning.trusted.joinToString("\n") { ltrIsolate(it.fingerprint) },
                            ltrIsolate("${warning.offered.type} ${warning.offered.fingerprint}"),
                        ),
                    )
                },
                confirmButton = {
                    TextButton(onClick = { SshHostKeys.dismissChangedWarning() }) {
                        Text(stringResource(Res.string.ssh_key_changed_dismiss))
                    }
                },
            )
        }
    }
}
