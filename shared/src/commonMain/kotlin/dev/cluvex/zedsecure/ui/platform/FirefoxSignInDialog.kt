package dev.cluvex.zedsecure.ui.platform

import androidx.compose.runtime.Composable

/**
 * Mozilla's own sign-in page (Firefox desktop sync context) in a
 * WebView. The page announces the session over WebChannel
 * ("fxaccounts:login"); [onSession] receives the session token and
 * account email. The password and any email code are typed on
 * Mozilla's page and never read by the app. The dialog stays open
 * after [onSession] so the verification step can finish on the
 * page; the caller dismisses it once the session is verified. On
 * platforms without a WebView this explains Firefox needs Android.
 */
@Composable
expect fun FirefoxSignInDialog(
    title: String,
    body: String,
    closeLabel: String,
    onSession: (sessionToken: String, email: String?) -> Unit,
    onDismiss: () -> Unit,
)
