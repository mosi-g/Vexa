package dev.cluvex.zedsecure.ui.platform

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.cluvex.zedsecure.core.VpnManager
import dev.cluvex.zedsecure.shared.resources.Res
import dev.cluvex.zedsecure.shared.resources.webview_tunnel_warning
import org.jetbrains.compose.resources.stringResource

/**
 * Warns, inside a sign-in WebView dialog, when a tunnel session is
 * up but the WebView cannot use it: the app is excluded from the
 * TUN and AndroidX WebKit's ProxyController (the supported way to
 * point a WebView at the local SOCKS) is not in the dependency
 * catalog, so the page would see the real IP and link it to the
 * account. Shown only in that state — disconnected sign-in and
 * tunnels that carry the app itself (OpenConnect/IKEv2) need no
 * warning. Remove this once ProxyController is wired: add
 * androidx.webkit to the version catalog, set the proxy override
 * to socks://127.0.0.1:<activeSocksPort> before loadUrl while
 * connected, and clear it on disconnect.
 */
@Composable
internal fun WebViewTunnelWarning() {
    val route = VpnManager.appTrafficRoute()
    val exposed = route is VpnManager.AppTrafficRoute.ViaSocks ||
        route is VpnManager.AppTrafficRoute.Blocked
    if (!exposed) return
    Text(
        stringResource(Res.string.webview_tunnel_warning),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}
