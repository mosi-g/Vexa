package dev.vexa.vpn.ui.settings

import androidx.compose.runtime.Composable
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.lan_share_warning_body
import dev.vexa.vpn.shared.resources.lan_share_warning_title
import org.jetbrains.compose.resources.stringResource

/** Shown wherever LAN sharing can be switched on: it opens only
 *  on Wi-Fi/hotspot, and that traffic is not encrypted. */
@Composable
internal fun LanShareWarning() {
    SettingsInfoRow(
        title = stringResource(Res.string.lan_share_warning_title),
        body = stringResource(Res.string.lan_share_warning_body),
    )
}
