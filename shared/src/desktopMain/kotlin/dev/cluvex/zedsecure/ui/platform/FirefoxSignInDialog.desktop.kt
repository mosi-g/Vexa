package dev.cluvex.zedsecure.ui.platform

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/** Firefox sign-in needs the Android WebView WebChannel for now. */
@Composable
actual fun FirefoxSignInDialog(
    title: String,
    body: String,
    closeLabel: String,
    onSession: (sessionToken: String, email: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(closeLabel) }
        },
    )
}
