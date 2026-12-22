package com.miniichat.api

import com.miniichat.data.AppSettings
import com.miniichat.data.ProviderConfig
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetSocketAddress

class LlmClientTest {
    @Test fun extraFieldsKeepTheirType() {
        assertEquals("5", coerceToJson("5").toString())
        assertEquals("0.5", coerceToJson("0.5").toString())
        assertEquals("true", coerceToJson("True").toString())
        for (s in listOf("high", "NaN", "1d", "007", "")) assertEquals("\"$s\"", coerceToJson(s).toString())
    }

    @Test fun errorWithStatus200() {
        fun e(s: String) = errorIn(Json.parseToJsonElement(s).jsonObject)
        assertEquals("quota", e("""{"error":{"message":"quota","code":429}}"""))
        assertEquals("busy", e("""{"error":"busy"}"""))
        assertNull(e("""{"error":null,"choices":[]}"""))
        assertNull(e("""{"choices":[]}"""))
    }

    @Test fun errorInTheStreamKeepsTheTextBefore() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/chat/completions") { ex ->
            val b = ("data: {\"choices\":[{\"delta\":{\"content\":\"Hello\"}}]}\n\n" +
                "data: {\"error\":{\"message\":\"overloaded\"}}\n\n").toByteArray()
            ex.responseHeaders.add("Content-Type", "text/event-stream")
            ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.write(b); ex.close()
        }
        server.start()
        try {
            val p = ProviderConfig(id = "p", name = "p", baseUrl = "http://127.0.0.1:${server.address.port}", apiKey = "k", models = emptyList(), createdAt = 0)
            val got = StringBuilder()
            val error = runCatching {
                LlmClient().chatStream(p, AppSettings(), "m", listOf(ChatMessage("user", "hi"))).collect { got.append(it) }
            }.exceptionOrNull()
            assertEquals("Hello", got.toString())
            assertEquals("overloaded", error?.message)
        } finally { server.stop(0) }
    }
}
