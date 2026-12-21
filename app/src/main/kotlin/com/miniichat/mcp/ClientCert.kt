package com.miniichat.mcp

import android.content.Context
import android.security.KeyChain
import okhttp3.OkHttpClient
import java.net.Socket
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * The company's client certificate (mutual TLS), taken from the Android certificate store.
 *
 * Chrome shows the certificate to the company's servers by itself, so the browser gets in; an app
 * only does when it is told which certificate to use. Without it every request the app makes is
 * turned away (often with a 404 or 400 from the gateway), including the token exchange after the
 * browser sign-in. One certificate for all services: chosen once, used for every connection.
 */
object ClientCert {
    private const val PREFS = "client_cert"
    private const val KEY = "alias"

    fun alias(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.takeIf { it.isNotBlank() }

    fun setAlias(context: Context, alias: String?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, alias.orEmpty()).apply()
    }

    /** Present the chosen certificate whenever a server asks for one. */
    fun apply(builder: OkHttpClient.Builder, context: Context): OkHttpClient.Builder {
        val app = context.applicationContext
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
        val trust = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
        val ssl = SSLContext.getInstance("TLS").apply { init(arrayOf(KeyManager(app)), arrayOf(trust), null) }
        return builder.sslSocketFactory(ssl.socketFactory, trust)
    }

    private class KeyManager(private val context: Context) : X509ExtendedKeyManager() {
        private fun current() = alias(context)
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = current()
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = current()
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = current()?.let { arrayOf(it) }
        override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
            alias?.let { runCatching { KeyChain.getCertificateChain(context, it) }.getOrNull() }
        override fun getPrivateKey(alias: String?): PrivateKey? =
            alias?.let { runCatching { KeyChain.getPrivateKey(context, it) }.getOrNull() }
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    }
}
