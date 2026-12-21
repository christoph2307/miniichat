package com.miniichat.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
        .followRedirects(true)
        .build()

    override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?, contentType: String?): HttpResponse =
        withContext(Dispatchers.IO) {
            val b = Request.Builder().url(url)
            headers.forEach { (k, v) -> b.header(k, v) }
            val rb = body?.toRequestBody((contentType ?: "application/json").toMediaType())
            b.method(method, if (method == "GET" || method == "HEAD") null else (rb ?: "".toRequestBody(null)))
            http.newCall(b.build()).execute().use { r ->
                val type = r.header("Content-Type").orEmpty()
                val text = if (type.contains("text/event-stream")) readSse(r) else r.body?.string().orEmpty()
                HttpResponse(r.code, r.headers.toMultimap(), text)
            }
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
