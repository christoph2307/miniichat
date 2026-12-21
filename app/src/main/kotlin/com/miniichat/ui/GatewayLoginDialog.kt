package com.miniichat.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.security.KeyChain
import android.webkit.ClientCertRequest
import android.webkit.CookieManager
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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

/**
 * The company login (Authentik) in front of a server. Opens the server's own address; the login page
 * comes up by itself. Once the server's page loads with a login session, [onDone] gets true.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GatewayLoginDialog(url: String, clientCert: String?, onDone: (Boolean) -> Unit) {
    val target = remember(url) { Uri.parse(url).host.orEmpty() }
    var host by remember(url) { mutableStateOf(target) }
    var finished by remember(url) { mutableStateOf(false) }
    fun finish(ok: Boolean) { if (!finished) { finished = true; onDone(ok) } }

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
            }
            AndroidView(modifier = Modifier.fillMaxWidth().weight(1f), factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView, u: String?, favicon: android.graphics.Bitmap?) {
                            host = Uri.parse(u.orEmpty()).host.orEmpty()
                        }

                        override fun onPageFinished(view: WebView, u: String?) {
                            val at = Uri.parse(u.orEmpty())
                            if (!at.host.equals(target, ignoreCase = true) || GatewayLogin.isLoginPath(at.path)) return
                            val cookies = CookieManager.getInstance()
                            if (GatewayLogin.sessionCookies(cookies.getCookie(url)) == null) return
                            cookies.flush()
                            finish(true)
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
                    loadUrl(url)
                }
            }, onRelease = { it.stopLoading(); it.destroy() })
        }
    }
}
