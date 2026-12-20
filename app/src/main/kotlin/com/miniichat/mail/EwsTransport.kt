package com.miniichat.mail

import com.miniichat.mcp.HttpResponse
import com.miniichat.mcp.McpHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * HTTP for Exchange Web Services. Answers the server's login challenge (NTLM, NTLM inside Negotiate,
 * or Basic). NTLM authenticates a connection, so HTTP/1.1 with one kept-alive connection is used
 * and the handshake runs on it.
 */
class EwsTransport(private val login: String, private val password: String) : McpHttp {
    private val authenticator = Authenticator { _, response ->
        var prior = response.priorResponse
        var count = 1
        while (prior != null) { count++; prior = prior.priorResponse }
        if (count > 4) return@Authenticator null
        val header = Ntlm.nextAuthorization(response.headers("WWW-Authenticate"), response.request.header("Authorization"), login, password)
            ?: return@Authenticator null
        response.request.newBuilder().header("Authorization", header).build()
    }

    private val http = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(1, 5, TimeUnit.MINUTES))
        .authenticator(authenticator)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?, contentType: String?): HttpResponse =
        withContext(Dispatchers.IO) {
            val b = Request.Builder().url(url).header("Connection", "keep-alive")
            headers.forEach { (k, v) -> b.header(k, v) }
            val rb = (body ?: "").toRequestBody((contentType ?: "text/xml; charset=utf-8").toMediaType())
            b.method(method, if (method == "GET") null else rb)
            http.newCall(b.build()).execute().use { r ->
                HttpResponse(r.code, r.headers.toMultimap(), r.body?.string().orEmpty())
            }
        }
}
