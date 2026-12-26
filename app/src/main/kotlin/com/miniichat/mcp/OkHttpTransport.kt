package com.miniichat.mcp

import com.miniichat.util.tr
import com.miniichat.util.abortOnCancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * OkHttp for MCP. Short connect timeout: company servers that are not reachable (wrong Wi-Fi)
 * should fail fast instead of blocking a chat or a sync for half a minute.
 *
 * SSE answers are read event by event and the stream is closed as soon as the JSON-RPC answer
 * has arrived: many servers keep the stream open (with keep-alive pings) after answering, and
 * reading it to the end would wait forever.
 */
class OkHttpTransport(
    connectTimeoutSec: Long = 5, readTimeoutSec: Long = 60,
    /** Company-login session for a URL as a Cookie header value, or null ([GatewayLogin]). */
    private val gatewayCookies: (String) -> String? = { null },
    /** Extra setup, e.g. the company's client certificate ([ClientCert]). */
    configure: (OkHttpClient.Builder) -> OkHttpClient.Builder = { it }
) : McpHttp {
    private val http = OkHttpClient.Builder()
        // HTTP/1.1 only, own pool: over HTTP/2 OkHttp reuses one connection for every host that shares
        // the IP address and a wildcard certificate (kaneo.example.com, outline.example.com behind one
        // reverse proxy / VPN gateway). Proxies that route by TLS SNI then send the request to the other
        // service, which answers 404, while the browser, which opens its own connection, works.
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(4, 1, TimeUnit.MINUTES))
        // internal hosts are usually IPv4 inside the VPN; a public IPv6 address of the same name may
        // reach a different server
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                Dns.SYSTEM.lookup(hostname).sortedBy { if (it is Inet4Address) 0 else 1 }
        })
        // remember which machine answered: tells a wrong route (app not in the VPN, public DNS) apart
        .addNetworkInterceptor { chain ->
            val ip = chain.connection()?.socket()?.inetAddress?.hostAddress
            val resp = chain.proceed(chain.request())
            if (ip == null) resp else resp.newBuilder().header(PEER, ip).build()
        }
        .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        // redirects are followed by hand: OkHttp would turn a redirected POST into a GET,
        // and a GET on an MCP path usually returns the web app's HTML page
        .followRedirects(false)
        .followSslRedirects(false)
        .let(configure)
        .build()

    /** Drop open connections, so the next request does a fresh TLS handshake (certificate changed). */
    fun reset() { http.connectionPool.evictAll() }

    /** The configured client (certificate, DNS, timeouts) for other requests, e.g. [AuthentikLogin]. */
    val client: OkHttpClient get() = http

    override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?, contentType: String?): HttpResponse =
        withContext(Dispatchers.IO) {
            var current = url.toHttpUrl()
            val hops = mutableListOf<String>()
            repeat(MAX_REDIRECTS + 1) {
                val b = Request.Builder().url(current).header("User-Agent", "MiniiChat")
                // redirects never leave the host (see below), so credentials stay where they belong
                headers.forEach { (k, v) -> b.header(k, v) }
                gatewayCookies(current.toString())?.let { b.header("Cookie", it) }
                val rb = body?.toRequestBody((contentType ?: "application/json").toMediaType())
                b.method(method, if (method == "GET" || method == "HEAD") null else (rb ?: "".toRequestBody(null)))
                val call = http.newCall(b.build())
                // answer, or the address to go on to
                val next: Any = abortOnCancel<Any?>(call::cancel) { call.execute().use { r ->
                    val loc = r.header("Location")
                    if (r.code in REDIRECTS && loc != null) current.resolve(loc)?.also { to ->
                        // a login page, not a moved address: sending the request on would post it to the
                        // login server, which answers 404
                        if (GatewayLogin.isLoginRedirect(current.host, to.host, to.encodedPath))
                            throw McpGatewayLogin(current.toString(), to.host)
                    }
                    else {
                        val type = r.header("Content-Type").orEmpty()
                        val text = if (type.contains("text/event-stream")) readSse(r) else r.body?.string().orEmpty()
                        if (r.code == 401 && GatewayLogin.isRejection(text)) throw McpGatewayLogin(current.toString(), current.host)
                        val h = r.headers.toMultimap().toMutableMap()
                        if (hops.isNotEmpty()) h[McpClient.FINAL_URL_HEADER] = listOf(current.toString())
                        // which machine answered: tells a wrong route (no VPN for this app, public DNS) apart
                        r.header(PEER)?.let { h[McpClient.PEER_HEADER] = listOf(it) }
                        HttpResponse(r.code, h, text)
                    }
                } } ?: throw java.io.IOException(tr("Bad redirect from $current", "Fehlerhafte Umleitung von $current"))
                if (next is HttpResponse) return@withContext next
                hops += current.toString()
                current = next as HttpUrl
            }
            throw java.io.IOException(tr("Too many redirects: ", "Zu viele Umleitungen: ") + hops.joinToString(" → "))
        }

    private companion object {
        const val PEER = "X-Miniichat-Peer"
        const val MAX_REDIRECTS = 5
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }

    /** Read SSE until an event carries a JSON-RPC answer (or the stream ends). */
    private fun readSse(r: okhttp3.Response): String {
        val src = r.body?.source() ?: return ""
        val out = StringBuilder()
        val data = StringBuilder()
        while (true) {
            val line = src.readUtf8Line() ?: break
            out.append(line).append('\n')
            when {
                line.isEmpty() -> {
                    if (data.isNotEmpty() && McpClient.isRpcAnswer(data.toString())) break
                    data.clear()
                }
                line.startsWith("data:") -> {
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(line.removePrefix("data:").removePrefix(" "))
                }
            }
        }
        return out.toString()
    }
}
