package com.miniichat.ui

import com.miniichat.util.tr
import android.annotation.SuppressLint
import android.net.Uri
import android.security.KeyChain
import android.net.http.SslError
import android.view.ViewGroup
import android.webkit.ClientCertRequest
import android.webkit.ConsoleMessage
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.miniichat.R
import com.miniichat.mcp.GatewayLogin
import com.miniichat.util.AppLog
import kotlinx.coroutines.launch

/**
 * The company login (Authentik) in front of a server. Opens the server's own address; the login page
 * comes up by itself. After every page [check] asks the server whether it lets the app through now
 * (null: yes, otherwise why not); then [onDone] gets true. "Done" runs the same check by hand.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GatewayLoginDialog(url: String, clientCert: String?, check: suspend (page: String) -> String?, onDone: (Boolean) -> Unit) {
    val target = remember(url) { Uri.parse(url).host.orEmpty() }
    var host by remember(url) { mutableStateOf(target) }
    var finished by remember(url) { mutableStateOf(false) }
    var progress by remember(url) { mutableStateOf(0) }
    var problem by remember(url) { mutableStateOf<String?>(null) }
    /** Shown in the window and kept in the error log. Without the query: it can hold login codes. */
    fun report(what: String, at: Uri?) {
        val line = what + (at?.let { " — ${it.host.orEmpty()}${it.path.orEmpty()}" } ?: "")
        problem = line
        AppLog.e("company login: $line (WebView ${WebView.getCurrentWebViewPackage()?.versionName})")
    }
    val scope = rememberCoroutineScope()
    var web by remember(url) { mutableStateOf<WebView?>(null) }
    fun finish(ok: Boolean) { if (!finished) { finished = true; onDone(ok) } }

    fun checkNow(page: String?, byHand: Boolean) {
        val at = Uri.parse(page.orEmpty())
        // still on the login itself
        if (!byHand && (GatewayLogin.isLoginPath(at.path) || at.path.orEmpty().contains("/if/flow/"))) return
        scope.launch {
            val why = check(page.orEmpty())
            if (why == null) finish(true) else if (byHand || at.host.equals(target, ignoreCase = true)) problem = why
        }
    }

    Dialog(onDismissRequest = { finish(false) },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.gateway_login_title), style = MaterialTheme.typography.titleMedium)
                    // the address being shown, so the user sees where the password goes
                    Text(host, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { finish(false) }) { Text(stringResource(R.string.cancel)) }
                TextButton(onClick = { checkNow(web?.url, true) }) { Text(stringResource(R.string.company_login_done)) }
            }
            if (progress in 0..99) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
            problem?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 8,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
            AndroidView(modifier = Modifier.fillMaxWidth().weight(1f), factory = { ctx ->
                WebView(ctx).apply {
                    web = this
                    // without this the WebView counts as "wrap content": it lays pages out with zero height,
                    // and a page sized to the screen (Authentik's login) shows nothing but its background
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView, newProgress: Int) { progress = newProgress }
                        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                            if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR)
                                report(m.message().substringBefore('?').take(300), Uri.parse(m.sourceId().orEmpty()))
                            return true
                        }
                    }
                    // the server's start page: the MCP address answers a browser with a JSON error after the login
                    val start = Uri.parse(url).buildUpon().path("/").clearQuery().fragment(null).build().toString()
                    webViewClient = object : WebViewClient() {
                        private var sentOn = false

                        override fun onPageStarted(view: WebView, u: String?, favicon: android.graphics.Bitmap?) {
                            problem = null
                            host = Uri.parse(u.orEmpty()).host.orEmpty()
                        }

                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) =
                            report("${error.description} (${error.errorCode})", request.url)

                        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                            // the server's own page may well answer 401/404 to a browser: only the login's files matter
                            if (!request.url.host.equals(target, ignoreCase = true)) report("HTTP ${response.statusCode}", request.url)
                        }

                        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                            handler.cancel()
                            report(tr("Certificate not trusted (${error.primaryError})", "Zertifikat nicht vertrauenswürdig (${error.primaryError})"), Uri.parse(error.url))
                        }

                        override fun onPageFinished(view: WebView, u: String?) {
                            val at = Uri.parse(u.orEmpty())
                            // logged in, but left on Authentik's home page: go on to the server, once
                            if (!sentOn && at.path.orEmpty().contains("/if/user")) { sentOn = true; view.loadUrl(start); return }
                            checkNow(u, false)
                        }

                        override fun onReceivedClientCertRequest(view: WebView, request: ClientCertRequest) {
                            if (clientCert == null) { request.cancel(); return }
                            // the certificate store must not be read on the main thread
                            Thread {
                                val key = runCatching { KeyChain.getPrivateKey(ctx, clientCert) }.getOrNull()
                                val chain = runCatching { KeyChain.getCertificateChain(ctx, clientCert) }.getOrNull()
                                view.post { if (key != null && chain != null) request.proceed(key, chain) else request.cancel() }
                            }.start()
                        }
                    }
                    loadUrl(start)
                }
            }, onRelease = { it.stopLoading(); it.destroy() })
        }
    }
}
