package dev.cluvex.zedsecure.ui.platform

import android.annotation.SuppressLint
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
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
import dev.cluvex.zedsecure.shared.resources.Res
import dev.cluvex.zedsecure.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import org.json.JSONObject

private const val FIREFOX_SIGN_IN_URL =
    "https://accounts.firefox.com/?context=fx_desktop_v3&service=sync&action=email"

/**
 * Mozilla sign-in in a WebView, ported from the standalone proof
 * app where this exact contract was device-tested: the page speaks
 * WebChannel as CustomEvents, the detail may arrive as a string or
 * an object, every command with a messageId must be answered or
 * the page hangs after Sign in, and the session token is accepted
 * only while the page really is accounts.firefox.com. The dialog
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
                            addJavascriptInterface(object {
                                @JavascriptInterface
                                fun onWebChannel(json: String) {
                                    runCatching {
                                        val root = JSONObject(json)
                                        val message = root.optJSONObject("message") ?: root
                                        val command = message.optString("command")
                                        val messageId = message.optString("messageId")
                                        // Two-way contract: answer every
                                        // command or the page waits forever.
                                        if (messageId.isNotEmpty()) {
                                            val data = if (command == "fxaccounts:fxa_status") {
                                                "{\"capabilities\":{},\"signedInUser\":null}"
                                            } else {
                                                "{\"ok\":true}"
                                            }
                                            val reply = "{\"id\":\"account_updates\"," +
                                                "\"message\":{\"command\":\"$command\"," +
                                                "\"messageId\":\"$messageId\",\"data\":$data}}"
                                            val js = "(function(){var d=$reply;" +
                                                "window.dispatchEvent(new CustomEvent(" +
                                                "'WebChannelMessageToContent',{detail:d}));" +
                                                "document.dispatchEvent(new CustomEvent(" +
                                                "'WebChannelMessageToContent',{detail:d}));})();"
                                            self.post { self.evaluateJavascript(js, null) }
                                        }
                                        if (command == "fxaccounts:login") {
                                            val data = message.optJSONObject("data") ?: return
                                            val token = data.optString("sessionToken")
                                            if (token.isNotEmpty()) {
                                                val email = data.optString("email")
                                                    .ifEmpty { null }
                                                self.post {
                                                    if (self.url?.startsWith(
                                                            "https://accounts.firefox.com/",
                                                        ) == true
                                                    ) {
                                                        status = capturedText
                                                        onSession(token, email)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }, "AndroidBridge")
                            val hookJs = """
                                (function() {
                                  if (window.__bridgeInstalled) return;
                                  window.__bridgeInstalled = true;
                                  var __onChannel = function(e) {
                                    try { var d = e.detail;
                                      AndroidBridge.onWebChannel(typeof d === 'string' ? d : JSON.stringify(d)); } catch (err) {}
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
                                    view.evaluateJavascript(hookJs, null)
                                }

                                override fun onPageFinished(view: WebView, url: String) {
                                    status = readyText
                                    view.evaluateJavascript(hookJs, null)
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
