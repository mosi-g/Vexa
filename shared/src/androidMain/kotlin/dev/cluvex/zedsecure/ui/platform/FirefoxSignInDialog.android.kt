package dev.cluvex.zedsecure.ui.platform

import android.annotation.SuppressLint
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import dev.cluvex.zedsecure.shared.resources.Res
import dev.cluvex.zedsecure.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import org.json.JSONObject

private const val FIREFOX_SIGN_IN_URL =
    "https://accounts.firefox.com/?context=fx_desktop_v3&service=sync&action=email"
private const val FIREFOX_ORIGIN = "https://accounts.firefox.com"

private fun isFirefoxAccountsPage(url: String?): Boolean {
    val uri = runCatching { android.net.Uri.parse(url.orEmpty()) }.getOrNull()
    return uri?.scheme?.lowercase() == "https" &&
        uri.host?.lowercase() == "accounts.firefox.com" &&
        (uri.port == -1 || uri.port == 443)
}

/**
 * An FxA session token is hex (it is HKDF input downstream);
 * accept only bounded even-length hex, never an arbitrary string
 * a frame managed to push through the bridge.
 */
private fun validSessionToken(token: String): Boolean =
    token.length in 32..128 && token.length % 2 == 0 &&
        token.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

private fun validEmail(email: String): Boolean =
    email.length in 3..254 && '@' in email &&
        email.none { it.isWhitespace() || it.code < 33 || it.code == 127 }

/**
 * Mozilla sign-in in a WebView, ported from the standalone proof
 * app where this exact contract was device-tested: the page speaks
 * WebChannel as CustomEvents, the detail may arrive as a string or
 * an object, every command with a messageId must be answered or
 * the page hangs after Sign in, and the session token is accepted
 * only while the page really is accounts.firefox.com. The bridge
 * is an origin-restricted WebMessageListener (the object exists
 * only in https://accounts.firefox.com frames, messages are taken
 * only from that exact origin in the main frame); there is no
 * addJavascriptInterface fallback, so a WebView too old for
 * WebMessageListener (< 83) fails closed. Main-frame navigation
 * is https-only. The dialog
 * is NOT closed on session capture: verification (email code /
 * confirmation link) finishes on the page while the caller polls.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun FirefoxSignInDialog(
    title: String,
    body: String,
    closeLabel: String,
    onSession: (sessionToken: String, email: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var status by remember { mutableStateOf(body) }
    val loadingText = stringResource(Res.string.firefox_signin_loading)
    val readyText = stringResource(Res.string.firefox_signin_ready)
    val capturedText = stringResource(Res.string.firefox_signin_captured)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            dev.cluvex.zedsecure.ui.platform.SecureWindow()
            Column {
                Text(
                    status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                WebViewTunnelWarning()
                AndroidView(
                    modifier = Modifier.fillMaxWidth().height(480.dp),
                    factory = { context ->
                        WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode =
                                WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.safeBrowsingEnabled = true
                            settings.javaScriptCanOpenWindowsAutomatically = true
                            settings.setSupportMultipleWindows(true)
                            clearCache(true)
                            settings.cacheMode = WebSettings.LOAD_NO_CACHE
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webChromeClient = object : WebChromeClient() {
                                override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                                    if (msg.messageLevel() == ConsoleMessage.MessageLevel.ERROR &&
                                        !msg.message().contains("sentry", ignoreCase = true)
                                    ) {
                                        status = msg.message().take(160)
                                    }
                                    return true
                                }

                                override fun onProgressChanged(view: WebView, newProgress: Int) {
                                    if (newProgress < 100) status = loadingText
                                }
                            }
                            val self = this
                            if (WebViewFeature.isFeatureSupported(
                                    WebViewFeature.WEB_MESSAGE_LISTENER,
                                )
                            ) {
                                WebViewCompat.addWebMessageListener(
                                    this,
                                    "AndroidBridge",
                                    setOf(FIREFOX_ORIGIN),
                                ) { _, message: WebMessageCompat, sourceOrigin, isMainFrame, _ ->
                                    // Exact origin + main frame only, on
                                    // top of the origin rule that already
                                    // keeps the bridge object out of every
                                    // other frame (iframes included).
                                    if (!isMainFrame) return@addWebMessageListener
                                    val originOk =
                                        sourceOrigin.scheme?.lowercase() == "https" &&
                                            sourceOrigin.host?.lowercase() ==
                                                "accounts.firefox.com" &&
                                            (sourceOrigin.port == -1 ||
                                                sourceOrigin.port == 443)
                                    val json = message.data
                                    if (!originOk || json.isNullOrEmpty() ||
                                        json.length > 65536
                                    ) {
                                        return@addWebMessageListener
                                    }
                                    runCatching {
                                        val root = JSONObject(json)
                                        val msg = root.optJSONObject("message") ?: root
                                        val command = msg.optString("command")
                                        val messageId = msg.optString("messageId")
                                        // Only well-formed WebChannel
                                        // identifiers are answered; the
                                        // reply is built as JSON and
                                        // quoted, never interpolated, so
                                        // a crafted command/messageId
                                        // cannot inject script into the
                                        // page through the reply path.
                                        val commandOk = command.length in 1..64 &&
                                            command.all {
                                                it.isLetterOrDigit() || it == ':' ||
                                                    it == '_' || it == '-'
                                            }
                                        val messageIdOk = messageId.length in 1..128 &&
                                            messageId.all {
                                                it.isLetterOrDigit() || it == '.' ||
                                                    it == '_' || it == '-'
                                            }
                                        // Two-way contract: answer every
                                        // command or the page waits forever.
                                        if (commandOk && messageIdOk) {
                                            val data = if (command == "fxaccounts:fxa_status") {
                                                JSONObject()
                                                    .put("capabilities", JSONObject())
                                                    .put("signedInUser", JSONObject.NULL)
                                            } else {
                                                JSONObject().put("ok", true)
                                            }
                                            val reply = JSONObject()
                                                .put("id", "account_updates")
                                                .put(
                                                    "message",
                                                    JSONObject()
                                                        .put("command", command)
                                                        .put("messageId", messageId)
                                                        .put("data", data),
                                                )
                                                .toString()
                                            val js = "(function(){var d=JSON.parse(" +
                                                JSONObject.quote(reply) + ");" +
                                                "window.dispatchEvent(new CustomEvent(" +
                                                "'WebChannelMessageToContent',{detail:d}));" +
                                                "document.dispatchEvent(new CustomEvent(" +
                                                "'WebChannelMessageToContent',{detail:d}));})();"
                                            self.post { self.evaluateJavascript(js, null) }
                                        }
                                        if (command == "fxaccounts:login") {
                                            val data = msg.optJSONObject("data")
                                                ?: return@runCatching
                                            val token = data.optString("sessionToken")
                                            if (validSessionToken(token)) {
                                                val email = data.optString("email")
                                                    .takeIf { validEmail(it) }
                                                self.post {
                                                    if (isFirefoxAccountsPage(self.url)) {
                                                        status = capturedText
                                                        onSession(token, email)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            val hookJs = """
                                (function() {
                                  if (window.__bridgeInstalled) return;
                                  if (location.origin !== 'https://accounts.firefox.com') return;
                                  window.__bridgeInstalled = true;
                                  var __onChannel = function(e) {
                                    try { var d = e.detail;
                                      AndroidBridge.postMessage(typeof d === 'string' ? d : JSON.stringify(d)); } catch (err) {}
                                  };
                                  window.addEventListener('WebChannelMessageToChrome', __onChannel);
                                  document.addEventListener('WebChannelMessageToChrome', __onChannel);
                                  setInterval(function() {
                                    document.querySelectorAll('input').forEach(function(el) {
                                      if (el.value && !el.__synced) {
                                        el.__synced = true;
                                        el.dispatchEvent(new Event('input', {bubbles: true}));
                                        el.dispatchEvent(new Event('change', {bubbles: true}));
                                      }
                                    });
                                  }, 500);
                                })();
                                """.trimIndent()
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    // https main-frame navigation only:
                                    // no cleartext downgrade and no
                                    // javascript:/data:/file: pages in a
                                    // sign-in dialog. (Host is not pinned
                                    // so Mozilla's own redirects / SSO
                                    // providers keep working; the bridge
                                    // stays origin-locked regardless.)
                                    return request?.url?.scheme?.lowercase() != "https"
                                }

                                override fun onReceivedError(
                                    view: WebView,
                                    request: WebResourceRequest,
                                    error: WebResourceError,
                                ) {
                                    if (request.isForMainFrame) {
                                        status = "${error.errorCode} ${error.description}"
                                    }
                                }

                                override fun onReceivedHttpError(
                                    view: WebView,
                                    request: WebResourceRequest,
                                    response: WebResourceResponse,
                                ) {
                                    if (request.url.path?.contains("login") == true ||
                                        request.url.path?.contains("account") == true
                                    ) {
                                        status = "HTTP ${response.statusCode}"
                                    }
                                }

                                override fun onPageStarted(
                                    view: WebView,
                                    url: String,
                                    favicon: android.graphics.Bitmap?,
                                ) {
                                    status = loadingText
                                    if (isFirefoxAccountsPage(url)) {
                                        view.evaluateJavascript(hookJs, null)
                                    }
                                }

                                override fun onPageFinished(view: WebView, url: String) {
                                    status = readyText
                                    if (isFirefoxAccountsPage(url)) {
                                        view.evaluateJavascript(hookJs, null)
                                    }
                                }
                            }
                            loadUrl(FIREFOX_SIGN_IN_URL)
                        }
                    },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(closeLabel) }
        },
    )
}
