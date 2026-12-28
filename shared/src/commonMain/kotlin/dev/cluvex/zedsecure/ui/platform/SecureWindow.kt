package dev.cluvex.zedsecure.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Selective screenshot blocking, secure by default.
 *
 * Only sensitive sections are blocked: account sheets, sign-in
 * dialogs, password / export / import / backup dialogs, QR codes
 * of configs, and screens showing credentials, tokens or keys.
 * Normal screens (home, servers, settings browsing) stay
 * screenshot-able, per the product decision — this is NOT an
 * app-wide FLAG_SECURE.
 *
 * A sensitive composable calls [SecureWindow] inside its own
 * content. While it is present (and the setting is on), the
 * platform implementation holds FLAG_SECURE on its window and
 * on the hosting activity window, ref-counted so nested
 * sensitive surfaces (a dialog over a sheet) do not clear each
 * other's protection when one of them closes.
 *
 * [enabled] mirrors the persisted `blockScreenshots` setting
 * (default on). It starts on so a sensitive section opened
 * before the settings flow has emitted is still protected, and
 * MainActivity keeps it in sync when the user flips the toggle
 * in Settings > Privacy to allow screenshots everywhere.
 */
object ScreenshotGuard {
    var enabled: Boolean by mutableStateOf(true)
}

/**
 * Holds screenshot blocking for as long as this composable is
 * in the composition and [ScreenshotGuard] is enabled. Call it
 * inside the sensitive surface's content (inside the sheet /
 * dialog, not next to it) so its own window is covered too.
 * No-op on platforms without a screenshot-blocking window flag.
 */
@Composable
expect fun SecureWindow()
