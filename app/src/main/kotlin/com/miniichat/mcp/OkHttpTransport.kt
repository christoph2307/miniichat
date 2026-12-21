package com.miniichat.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * OkHttp for MCP. Short connect timeout: company servers that are not reachable (wrong Wi-Fi)
 * should fail fast instead of blocking a chat or a sync for half a minute.
 *
 * SSE answers are read event by event and the stream is closed as soon as the JSON-RPC answer
 * has arrived: many servers keep the stream open (with keep-alive pings) after answering, and
 * reading it to the end would wait forever.
 */
class OkHttpTransport(connectTimeoutSec: Long = 5, readTimeoutSec: Long = 60) : McpHttp {
    private val http = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        // redirects are followed by hand: OkHttp would turn a redirected POST into a GET,
        // and a GET on an MCP path usually returns the web app's HTML page
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?, contentType: String?): HttpResponse =
        withContext(Dispatchers.IO) {
            var current = url.toHttpUrl()
            val firstHost = current.host
            val hops = mutableListOf<String>()
            repeat(MAX_REDIRECTS + 1) {
                val b = Request.Builder().url(current)
                // credentials only go to the host they were entered for
                headers.forEach { (k, v) -> if (current.host == firstHost || !k.equals("Authorization", true)) b.header(k, v) }
                val rb = body?.toRequestBody((contentType ?: "application/json").toMediaType())
                b.method(method, if (method == "GET" || method == "HEAD") null else (rb ?: "".toRequestBody(null)))
                val next = http.newCall(b.build()).execute().use { r ->
                    val loc = r.header("Location")
                    if (r.code in REDIRECTS && loc != null) current.resolve(loc)
                    else {
                        val type = r.header("Content-Type").orEmpty()
                        val text = if (type.contains("text/event-stream")) readSse(r) else r.body?.string().orEmpty()
                        val h = r.headers.toMultimap().toMutableMap()
                        if (hops.isNotEmpty()) h[McpClient.FINAL_URL_HEADER] = listOf(current.toString())
                        return@withContext HttpResponse(r.code, h, text)
                    }
                } ?: throw java.io.IOException("Bad redirect from $current")
                hops += current.toString()
                current = next
            }
            throw java.io.IOException("Too many redirects: " + hops.joinToString(" → "))
        }

    private companion object {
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
