package com.miniichat.mcp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RestApiTest {
    private data class Call(val method: String, val url: String, val headers: Map<String, String>, val body: String?)

    private fun json(code: Int, body: String) = HttpResponse(code, mapOf("Content-Type" to listOf("application/json")), body)

    @Test fun apiBaseStripsMcpAndApiPaths() {
        assertEquals("https://k.firma.de", RestToolCaller.apiBase("k.firma.de/api/mcp"))
        assertEquals("https://k.firma.de", RestToolCaller.apiBase("https://k.firma.de/api/"))
        assertEquals("https://wiki.firma.de", RestToolCaller.apiBase("https://wiki.firma.de/mcp"))
        assertEquals("https://k.firma.de", McpServerConfig.endpointFor(McpKind.KANEO, "https://k.firma.de", api = true))
    }

    @Test fun kaneoCallsMapToRestWithApiKey() = runBlocking {
        val calls = mutableListOf<Call>()
        val http = FakeHttp { m, u, h, b ->
            calls += Call(m, u, h, b)
            when {
                u.contains("/api/task/tasks/p1") -> json(200, """{"data":[{"id":"t1"}],"pagination":{"page":1,"totalPages":2}}""")
                m == "GET" && u.endsWith("/api/task/t1") -> json(200,
                    """{"id":"t1","title":"Old","description":"d","status":"to-do","priority":"low","projectId":"p1","position":3,"dueDate":"2026-01-10T00:00:00.000Z"}""")
                m == "PUT" -> json(200, """{"id":"t1"}""")
                else -> json(200, "[]")
            }
        }
        val api = RestToolCaller(McpKind.KANEO, "https://k.firma.de/api/mcp", http) { mapOf("Authorization" to "Bearer KEY") }
        val list = api.call("list_tasks", buildJsonObject { put("projectId", "p1"); put("page", 1); put("limit", 100) })
        assertEquals("https://k.firma.de/api/task/tasks/p1?page=1&limit=100", calls[0].url)
        assertEquals("KEY", calls[0].headers["x-api-key"])
        val o = list.jsonValues().first().jsonObject
        assertEquals("true", o["hasMorePages"]!!.jsonPrimitive.content)
        assertEquals("2", o["nextPage"]!!.jsonPrimitive.content)

        api.call("update_task", buildJsonObject { put("taskId", "t1"); put("title", "New"); put("status", "done") })
        val put = calls.last()
        assertEquals("PUT", put.method)
        val body = kotlinx.serialization.json.Json.parseToJsonElement(put.body!!).jsonObject
        assertEquals("New", body["title"]!!.jsonPrimitive.content)
        assertEquals("done", body["status"]!!.jsonPrimitive.content)
        assertEquals("low", body["priority"]!!.jsonPrimitive.content)
        assertEquals("d", body["description"]!!.jsonPrimitive.content)
        assertEquals("3", body["position"]!!.jsonPrimitive.content)
        assertEquals("2026-01-10T00:00:00.000Z", body["dueDate"]!!.jsonPrimitive.content)
    }

    @Test fun kaneoKeyUsesTheApiEvenWhenMcpIsChosen() = runBlocking {
        val calls = mutableListOf<Call>()
        // like Kaneo: the MCP address knows no API keys
        val http = FakeHttp { m, u, h, b ->
            calls += Call(m, u, h, b)
            if (u.endsWith("/api/mcp")) json(401, """{"error":"invalid_token"}""") else json(200, """[{"id":"w1"}]""")
        }
        val s = McpServerConfig("1", "Kaneo", McpKind.KANEO, "https://k.firma.de/api/mcp", auth = McpAuthType.BEARER, token = "KEY")
        assertEquals("1 workspaces", McpConnection(s, http).rest!!.check())
        assertEquals("https://k.firma.de/api/auth/organization/list", calls.single().url)
        // the browser sign-in keeps using MCP
        assertEquals(null, McpConnection(s.copy(auth = McpAuthType.OAUTH), http).rest)
    }

    @Test fun kaneoSessionTokenIsSentAsBearerOnly() = runBlocking {
        val http = FakeHttp { _, _, h, _ -> if (h.containsKey("x-api-key")) json(401, "{}") else json(200, "[]") }
        assertEquals("0 workspaces", RestToolCaller(McpKind.KANEO, "https://k.firma.de", http) { mapOf("Authorization" to "Bearer T") }.check())
    }

    @Test fun outlineUsesRpcApiAndFullUrls() = runBlocking {
        val calls = mutableListOf<Call>()
        val http = FakeHttp { m, u, h, b ->
            calls += Call(m, u, h, b)
            json(200, """{"data":{"id":"doc1","url":"/doc/plan-abc"}}""")
        }
        val api = RestToolCaller(McpKind.OUTLINE, "https://wiki.firma.de", http) { mapOf("Authorization" to "Bearer K") }
        val r = api.call("create_document", buildJsonObject { put("title", "Plan"); put("text", ""); put("collectionId", "c1"); put("publish", true) })
        assertEquals("POST", calls[0].method)
        assertEquals("https://wiki.firma.de/api/documents.create", calls[0].url)
        val o = r.jsonValues().first() as JsonObject
        assertEquals("doc1", o["id"]!!.jsonPrimitive.contentOrNull)
        assertEquals("https://wiki.firma.de/doc/plan-abc", o["url"]!!.jsonPrimitive.contentOrNull)
        api.call("update_document", buildJsonObject { put("id", "doc1"); put("text", "x"); put("editMode", "replace") })
        assertTrue(!calls.last().body!!.contains("editMode"))
    }

    @Test fun rejectedKeyAndWebPageAreClear() = runBlocking {
        val api401 = RestToolCaller(McpKind.KANEO, "https://k", FakeHttp { _, _, _, _ -> json(401, """{"message":"Invalid token"}""") }) { emptyMap() }
        try { api401.call("list_workspaces", JsonObject(emptyMap())); fail() } catch (e: McpAuthRequired) {
            assertTrue(e.message!!.contains("Invalid token"))
        }
        val html = RestToolCaller(McpKind.OUTLINE, "https://w", FakeHttp { _, _, _, _ ->
            HttpResponse(200, mapOf("Content-Type" to listOf("text/html")), "<html><title>Login</title></html>") }) { emptyMap() }
        try { html.call("list_collections", JsonObject(emptyMap())); fail() } catch (e: McpProtocolError) {
            assertTrue(e.message!!, e.message!!.contains("Login"))
        }
    }
}
