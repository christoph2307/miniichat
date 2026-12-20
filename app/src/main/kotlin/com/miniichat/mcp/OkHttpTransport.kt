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
 */
class OkHttpTransport(connectTimeoutSec: Long = 5, readTimeoutSec: Long = 60) : McpHttp {
    private val http = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?, contentType: String?): HttpResponse =
        withContext(Dispatchers.IO) {
            val b = Request.Builder().url(url)
            headers.forEach { (k, v) -> b.header(k, v) }
            val rb = body?.toRequestBody((contentType ?: "application/json").toMediaType())
            b.method(method, if (method == "GET" || method == "HEAD") null else (rb ?: "".toRequestBody(null)))
            http.newCall(b.build()).execute().use { r ->
                HttpResponse(r.code, r.headers.toMultimap(), r.body?.string().orEmpty())
            }
        }
}
