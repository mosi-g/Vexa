package dev.cluvex.zedsecure.ui.platform

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

private const val COOKIE_URL = "https://account.protonvpn.com/api/"
private const val VERIFY_ORIGIN = "https://verify.proton.me"

private fun isProtonHttps(uri: android.net.Uri?): Boolean {
    if (uri?.scheme?.lowercase() != "https") return false
    val host = uri.host?.lowercase().orEmpty()
    return host == "proton.me" || host.endsWith(".proton.me") ||
        host == "protonvpn.com" || host.endsWith(".protonvpn.com")
}

/**
 * The session cookie header, only if it really carries a well-formed
 * `AUTH-<uid>=<value>` pair. The header is forwarded to the account
 * API as-is, so reject anything with control/non-ASCII characters
 * (header smuggling) or a malformed uid/value instead of trusting
 * a substring match.
 */
private fun sessionCookies(): String? {
    val raw = CookieManager.getInstance().getCookie(COOKIE_URL) ?: return null
    if (raw.length > 8192 || raw.any { it.code !in 32..126 }) return null
    val ok = raw.split(';').any { part ->
        val kv = part.trim()
        val eq = kv.indexOf('=')
        if (eq <= 0) return@any false
        val name = kv.substring(0, eq)
        val value = kv.substring(eq + 1)
        name.startsWith("AUTH-") &&
            name.removePrefix("AUTH-").let { uid ->
                uid.length in 8..128 && uid.all { it.isLetterOrDigit() || it == '-' || it == '_' }
            } &&
            value.length in 16..2048 &&
            value.all { it.code in 33..126 && it != ';' && it != ',' }
    }
    return raw.takeIf { ok }
}

/**
 * A verification token is forwarded as an HTTP header value, so it
 * must be bounded printable ASCII with no whitespace/control
 * characters; the type is a short identifier (`captcha`, …).
 * Anything else is rejected, never sanitised into acceptance.
 */
private fun validVerifyToken(token: String, type: String): Boolean =
    token.length in 8..4096 &&
        token.all { it.code in 33..126 && it != '"' && it != '\'' && it != ';' && it != ',' } &&
        type.length in 1..32 &&
        type.all { it.isLetterOrDigit() || it == '-' || it == '_' }

/**
 * Proton's own sign-in page in a WebView, kept on Proton hosts. The
 * password is typed there and never read; only the session cookie
 * (`AUTH-<uid>`, scoped to /api/) is handed to the account API, the
 * same way the dashboard itself calls it.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun ProtonSignInDialog(
    url: String,
    title: String,
    body: String,
    doneLabel: String,
    closeLabel: String,
    onSession: (cookies: String, userAgent: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var userAgent by remember { mutableStateOf("") }
    var reported by remember { mutableStateOf(false) }
    fun maybeReport() {
        if (reported) return
        val cookies = sessionCookies() ?: return
        reported = true
        onSession(cookies, userAgent)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            dev.cluvex.zedsecure.ui.platform.SecureWindow()
            Column {
                WebViewTunnelWarning()
                Box(Modifier.fillMaxWidth().height(520.dp)) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode =
                                android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.safeBrowsingEnabled = true
                            userAgent = settings.userAgentString.orEmpty()
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean = !isProtonHttps(request?.url)

                                override fun onPageFinished(view: WebView?, visitedUrl: String?) {
                                    val uri = runCatching {
                                        android.net.Uri.parse(visitedUrl.orEmpty())
                                    }.getOrNull()
                                    val path = uri?.path?.lowercase().orEmpty()
                                    // Signed-in account area (not a login step).
                                    // Scheme, host and path are checked
                                    // separately so a look-alike host, a
                                    // cleartext downgrade or a query string
                                    // cannot fake the account page.
                                    if (uri?.scheme?.lowercase() == "https" &&
                                        uri.host?.lowercase() == "account.protonvpn.com" &&
                                        "/login" !in path && "/signup" !in path &&
                                        "/reset" !in path && "/authorize" !in path &&
                                        "/verify" !in path && "/recovery" !in path
                                    ) {
                                        maybeReport()
                                    }
                                }
                            }
                            loadUrl(url)
                        }
                    },
                )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { maybeReport(); if (!reported) onDismiss() }) {
                Text(doneLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(closeLabel) }
        },
        modifier = Modifier.padding(8.dp),
        titleContentColor = MaterialTheme.colorScheme.onSurface,
    )
}

/**
 * Official verify.proton.me check in a WebView, locked to Proton
 * hosts over https. The result reaches the app only through an
 * origin-restricted [WebViewCompat.addWebMessageListener]: the
 * bridge object exists solely in frames whose origin is
 * https://verify.proton.me, and a message is accepted only from
 * that exact origin in the main frame. The injected listener in
 * turn forwards a page `postMessage` only when `event.origin` is
 * a Proton https origin and `event.source` is the page itself
 * (success message) or one of its direct child frames (embedded
 * captcha frame). No `addJavascriptInterface` fallback: on a
 * WebView too old for WebMessageListener (< 83) the check fails
 * closed instead of exposing an origin-less bridge to every frame.
 * Nothing is solved automatically, the user does the check.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun ProtonVerifyDialog(
    challenge: String,
    methods: List<String>,
    title: String,
    body: String,
    closeLabel: String,
    onSolved: (token: String, type: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var reported by remember { mutableStateOf(false) }
    val url = remember(challenge, methods) {
        "https://verify.proton.me?embed=true&token=" +
            java.net.URLEncoder.encode(challenge, "UTF-8") +
            // Method names come from the API response; only plain
            // identifiers may reach the URL, never raw separators.
            "&methods=" + methods.filter { m ->
                m.length in 1..32 && m.all { it.isLetterOrDigit() || it == '-' || it == '_' }
            }.joinToString(",") + "&theme=2&vpn=true"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            dev.cluvex.zedsecure.ui.platform.SecureWindow()
            Column {
                WebViewTunnelWarning()
                Box(Modifier.fillMaxWidth().height(520.dp)) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode =
                                android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.safeBrowsingEnabled = true
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            if (WebViewFeature.isFeatureSupported(
                                    WebViewFeature.WEB_MESSAGE_LISTENER,
                                )
                            ) {
                                WebViewCompat.addWebMessageListener(
                                    this,
                                    "ZedVerify",
                                    setOf(VERIFY_ORIGIN),
                                ) { _, message: WebMessageCompat, sourceOrigin, isMainFrame, _ ->
                                    // Defence in depth on top of the origin
                                    // rule: exact origin, main frame only,
                                    // string payload of bounded size, then
                                    // token/type shape validation.
                                    if (!isMainFrame || reported) return@addWebMessageListener
                                    val originOk =
                                        sourceOrigin.scheme?.lowercase() == "https" &&
                                            sourceOrigin.host?.lowercase() == "verify.proton.me" &&
                                            (sourceOrigin.port == -1 || sourceOrigin.port == 443)
                                    val data = message.data
                                    if (!originOk || data.isNullOrEmpty() || data.length > 8192) {
                                        return@addWebMessageListener
                                    }
                                    val parsed = runCatching { JSONObject(data) }.getOrNull()
                                        ?: return@addWebMessageListener
                                    val token = parsed.optString("token")
                                    val type = parsed.optString("type").ifBlank { "captcha" }
                                    if (!validVerifyToken(token, type)) {
                                        return@addWebMessageListener
                                    }
                                    reported = true
                                    onSolved(token, type)
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean = !isProtonHttps(request?.url)

                                override fun onPageFinished(view: WebView?, visitedUrl: String?) {
                                    // Inject only into the verify page
                                    // itself, never into another Proton
                                    // page the flow may pass through.
                                    val uri = runCatching {
                                        android.net.Uri.parse(visitedUrl.orEmpty())
                                    }.getOrNull()
                                    if (uri?.scheme?.lowercase() != "https" ||
                                        uri.host?.lowercase() != "verify.proton.me"
                                    ) {
                                        return
                                    }
                                    view?.evaluateJavascript(
                                        """
                                        (function(){
                                          if (window.__zedVerify) return; window.__zedVerify = true;
                                          function protonOrigin(o){
                                            return o === 'https://verify.proton.me' ||
                                              /^https:\/\/[a-z0-9-]+\.proton\.me${'$'}/.test(o);
                                          }
                                          window.addEventListener('message', function(e){
                                            try {
                                              if (!protonOrigin(e.origin)) return;
                                              var fromSelf = e.source === window;
                                              if (!fromSelf) {
                                                var child = false;
                                                for (var i = 0; i < window.frames.length; i++) {
                                                  if (window.frames[i] === e.source) { child = true; break; }
                                                }
                                                if (!child) return;
                                              }
                                              var d = typeof e.data === 'string' ? JSON.parse(e.data) : e.data;
                                              if (!d || typeof d !== 'object') return;
                                              if (d.type === 'HUMAN_VERIFICATION_SUCCESS' && fromSelf &&
                                                  e.origin === 'https://verify.proton.me' &&
                                                  d.payload && typeof d.payload.token === 'string') {
                                                ZedVerify.postMessage(JSON.stringify({
                                                  token: d.payload.token,
                                                  type: typeof d.payload.type === 'string' ? d.payload.type : 'captcha'
                                                }));
                                              } else if (d.type === 'pm_captcha' &&
                                                  typeof d.token === 'string') {
                                                ZedVerify.postMessage(JSON.stringify({
                                                  token: d.token, type: 'captcha'
                                                }));
                                              }
                                            } catch (err) {}
                                          });
                                        })();
                                        """.trimIndent(),
                                        null,
                                    )
                                }
                            }
                            loadUrl(url)
                        }
                    },
                )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(closeLabel) }
        },
        modifier = Modifier.padding(8.dp),
        titleContentColor = MaterialTheme.colorScheme.onSurface,
    )
}
