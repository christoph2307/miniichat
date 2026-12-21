package com.miniichat.mcp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Records requests and answers with a function. */
class FakeHttp(val answer: (method: String, url: String, headers: Map<String, String>, body: String?) -> HttpResponse) : McpHttp {
    val calls = mutableListOf<Triple<String, String, Map<String, String>>>()
    val bodies = mutableListOf<String?>()
    override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?, contentType: String?): HttpResponse {
        calls += Triple(method, url, headers); bodies += body
        return answer(method, url, headers, body)
    }
}

fun json(body: String, vararg headers: Pair<String, String>) =
    HttpResponse(200, (listOf("Content-Type" to "application/json") + headers).associate { it.first to listOf(it.second) }, body)

fun rpcId(body: String?): Int = (McpJson.parseToJsonElement(body!!).jsonObject["id"]?.jsonPrimitive?.contentOrNull ?: "0").toInt()
fun rpcMethod(body: String?): String = McpJson.parseToJsonElement(body!!).jsonObject["method"]!!.jsonPrimitive.content

class McpClientTest {

    private fun server(tools: String = """[{"name":"list_documents","description":"Search","annotations":{"readOnlyHint":true},"inputSchema":{"type":"object","properties":{"query":{"type":"string"}}}},{"name":"delete_document","annotations":{"destructiveHint":true}}]""") =
        FakeHttp { _, _, _, body ->
            val id = rpcId(body)
            when (rpcMethod(body)) {
                "initialize" -> json("""{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-06-18","serverInfo":{"name":"t"},"capabilities":{}}}""",
                    "Mcp-Session-Id" to "S1")
                "notifications/initialized" -> HttpResponse(202, emptyMap(), "")
                "tools/list" -> json("""{"jsonrpc":"2.0","id":$id,"result":{"tools":$tools}}""")
                "tools/call" -> HttpResponse(200, mapOf("Content-Type" to listOf("text/event-stream")),
                    "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"{\\\"id\\\":\\\"doc1\\\"}\"}]}}\n\n")
                else -> HttpResponse(400, emptyMap(), "")
            }
        }

    @Test fun initializesListsAndCallsTools() = runBlocking {
        val http = server()
        val c = McpClient("https://x/mcp", http, authHeaders = { mapOf("Authorization" to "Bearer k") })
        val tools = c.listTools()
        assertEquals(listOf("list_documents", "delete_document"), tools.map { it.name })
        assertTrue(tools[0].readOnly); assertTrue(tools[1].destructive)
        val r = c.callTool("list_documents", buildJsonObject { put("query", "a") })
        assertFalse(r.isError)
        assertEquals("doc1", r.jsonValues().first().str("id"))
        // session id and auth are sent after initialize
        val last = http.calls.last().third
        assertEquals("S1", last["Mcp-Session-Id"]); assertEquals("Bearer k", last["Authorization"])
        assertEquals("2025-06-18", last["MCP-Protocol-Version"])
    }

    @Test fun unauthorizedBecomesAuthRequired() = runBlocking {
        val http = FakeHttp { _, _, _, _ -> HttpResponse(401, mapOf("WWW-Authenticate" to listOf("Bearer resource_metadata=\"https://x/.well-known/oauth-protected-resource/api/mcp\"")), "") }
        try { McpClient("https://x/api/mcp", http).listTools(); fail() } catch (e: McpAuthRequired) {
            assertEquals("https://x/.well-known/oauth-protected-resource/api/mcp", McpOAuth.resourceMetadataUrl(e.wwwAuthenticate))
        }
    }

    @Test fun networkErrorBecomesUnreachable() = runBlocking {
        val http = FakeHttp { _, _, _, _ -> throw java.net.UnknownHostException("kaneo.intra") }
        try { McpClient("https://kaneo.intra/api/mcp", http).listTools(); fail() } catch (e: McpUnreachable) { }
    }

    @Test fun reinitializesWhenSessionExpired() = runBlocking {
        var expired = false
        var inits = 0
        val http = FakeHttp { _, _, h, body ->
            val id = rpcId(body)
            when (rpcMethod(body)) {
                "initialize" -> { inits++; json("""{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-06-18"}}""", "Mcp-Session-Id" to "S$inits") }
                "notifications/initialized" -> HttpResponse(202, emptyMap(), "")
                else -> if (!expired && h["Mcp-Session-Id"] == "S1") { expired = true; HttpResponse(404, emptyMap(), "") }
                    else json("""{"jsonrpc":"2.0","id":$id,"result":{"tools":[]}}""")
            }
        }
        assertEquals(0, McpClient("https://x/mcp", http).listTools().size)
        assertEquals(2, inits)
    }

    @Test fun parsesSseWithMultiLineData() {
        val d = McpClient.sseData("event: message\ndata: {\"a\":\ndata: 1}\n\n: comment\ndata: {\"b\":2}\n")
        assertEquals(listOf("{\"a\":\n1}", "{\"b\":2}"), d)
    }

    @Test fun jsonRpcErrorIsReported() = runBlocking {
        val http = FakeHttp { _, _, _, body ->
            val id = rpcId(body)
            if (rpcMethod(body) == "initialize") json("""{"jsonrpc":"2.0","id":$id,"result":{}}""")
            else json("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"Method not found"}}""")
        }
        try { McpClient("https://x/mcp", http).listTools(); fail() } catch (e: McpProtocolError) {
            assertTrue(e.message!!.contains("Method not found"))
        }
    }
}

class McpOAuthTest {
    @Test fun discoversRegistersAndBuildsPkceUrl() = runBlocking {
        val http = FakeHttp { m, url, _, _ ->
            when {
                url == "https://k.example/.well-known/oauth-protected-resource/api/mcp" ->
                    json("""{"resource":"https://k.example/api/mcp","authorization_servers":["https://k.example/api"]}""")
                url == "https://k.example/.well-known/oauth-authorization-server/api" ->
                    json("""{"issuer":"https://k.example/api","authorization_endpoint":"https://k.example/api/mcp/authorize","token_endpoint":"https://k.example/api/mcp/token","registration_endpoint":"https://k.example/api/mcp/register"}""")
                url.endsWith("/register") && m == "POST" -> json("""{"client_id":"cid"}""")
                url.endsWith("/token") -> json("""{"access_token":"AT","refresh_token":"RT","expires_in":3600}""")
                else -> HttpResponse(404, emptyMap(), "")
            }
        }
        val p = McpOAuth.begin(http, "https://k.example/api/mcp", null)
        assertEquals("cid", p.clientId)
        assertTrue(p.url.startsWith("https://k.example/api/mcp/authorize?response_type=code&client_id=cid"))
        assertTrue(p.url.contains("code_challenge_method=S256"))
        assertTrue(p.url.contains("redirect_uri=miniichat%3A%2F%2Foauth%2Fcallback"))
        val reg = http.bodies[http.calls.indexOfFirst { it.second.endsWith("/register") }]!!
        assertTrue(reg.contains("miniichat://oauth/callback"))

        val t = McpOAuth.exchange(http, p, "CODE", now = 1000)
        assertEquals("AT", t.accessToken); assertEquals("RT", t.refreshToken); assertEquals(1000 + 3_600_000, t.expiresAt)
        val tokenBody = http.bodies.last()!!
        assertTrue(tokenBody.contains("code_verifier=${p.verifier}")); assertTrue(tokenBody.contains("grant_type=authorization_code"))
    }

    @Test fun pkceChallengeMatchesRfcExample() {
        // RFC 7636 appendix B
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", McpOAuth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test fun refreshesExpiredTokenBeforeRequest() = runBlocking {
        val http = FakeHttp { _, url, h, body ->
            if (url.endsWith("/token")) json("""{"access_token":"NEW","expires_in":60}""")
            else {
                val id = rpcId(body)
                if (rpcMethod(body) == "initialize") {
                    assertEquals("Bearer NEW", h["Authorization"])
                    json("""{"jsonrpc":"2.0","id":$id,"result":{}}""")
                } else json("""{"jsonrpc":"2.0","id":$id,"result":{"tools":[]}}""")
            }
        }
        var saved: McpServerConfig? = null
        val cfg = McpServerConfig("1", "Kaneo", McpKind.KANEO, "https://k/api/mcp", McpAuthType.OAUTH,
            oauthClientId = "c", oauthTokenEndpoint = "https://k/token", oauthAccessToken = "OLD", oauthRefreshToken = "R", oauthExpiresAt = 5)
        val conn = McpConnection(cfg, http, onConfigChanged = { saved = it }, now = { 1_000_000 })
        conn.client.listTools()
        assertEquals("NEW", saved!!.oauthAccessToken); assertEquals("R", saved!!.oauthRefreshToken)
    }

    @Test fun endpointDefaults() {
        assertEquals("https://wiki.firma.de/mcp", McpServerConfig.endpointFor(McpKind.OUTLINE, "wiki.firma.de/"))
        assertEquals("https://k.firma.de/api/mcp", McpServerConfig.endpointFor(McpKind.KANEO, "https://k.firma.de"))
        assertEquals("https://k.firma.de/api/mcp", McpServerConfig.endpointFor(McpKind.KANEO, "https://k.firma.de/api"))
    }

    @Test fun missingAnswerSaysWhatCameBack() {
        val html = HttpResponse(200, mapOf("Content-Type" to listOf("text/html")), "<!DOCTYPE html><html></html>")
        assertTrue(McpClient.noAnswer("initialize", html).contains("web page"))
        val login = HttpResponse(200, mapOf("Content-Type" to listOf("text/html"), McpClient.FINAL_URL_HEADER to listOf("https://sso.firma.de/login")),
            "<html><head><title>Sign in</title></head></html>")
        val m = McpClient.noAnswer("initialize", login, "https://k.firma.de/api/mcp")
        assertTrue(m, m.contains("\"Sign in\"") && m.contains("https://sso.firma.de/login"))
        val empty = HttpResponse(202, emptyMap(), "")
        assertTrue(McpClient.noAnswer("initialize", empty).contains("empty body"))
        assertTrue(McpClient.isRpcAnswer("""{"jsonrpc":"2.0","id":1,"result":{}}"""))
        assertFalse(McpClient.isRpcAnswer("""{"jsonrpc":"2.0","method":"notifications/progress"}"""))
        assertFalse(McpClient.isRpcAnswer("ping"))
    }

    @Suppress("unused") private fun unused(o: JsonObject) = o
}
