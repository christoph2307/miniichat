package com.miniichat.mcp

import com.miniichat.util.tr
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/*
 * Minimal MCP client for the "Streamable HTTP" transport (JSON-RPC 2.0 over POST, answers as JSON or SSE).
 * Pure Kotlin: the HTTP layer is an interface, so it runs in JVM tests and on Android (OkHttp).
 */

data class HttpResponse(val code: Int, val headers: Map<String, List<String>>, val body: String) {
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
    val ok get() = code in 200..299
}

interface McpHttp {
    /** Throws [java.io.IOException] (or anything) when the host cannot be reached. */
    suspend fun request(method: String, url: String, headers: Map<String, String>, body: String? = null,
                        contentType: String? = null): HttpResponse
}

/** The server answered 401: sign in (OAuth) or check the token. */
open class McpAuthRequired(val wwwAuthenticate: String?, message: String = tr("Sign-in required", "Anmeldung nötig")) : Exception(message)

/**
 * A company login (Authentik or similar) in front of the server stopped the request: the server itself
 * never saw it, so neither its API key nor its OAuth token helps. Needs a login session ([GatewayLogin]).
 */
class McpGatewayLogin(val url: String, val loginHost: String) :
    McpAuthRequired(null, tr("The company login ($loginHost) stopped the request to $url", "Der Firmen-Login ($loginHost) hat die Anfrage an $url aufgehalten"))

/** The host could not be reached (no company Wi-Fi, VPN off, server down). */
class McpUnreachable(message: String, cause: Throwable? = null) : Exception(message, cause)

/** JSON-RPC error or unexpected HTTP status. */
class McpProtocolError(message: String) : Exception(message)

data class McpTool(
    val name: String,
    val title: String?,
    val description: String,
    val inputSchema: JsonObject,
    /** From the tool annotations: only reads, safe to call without asking. */
    val readOnly: Boolean = false,
    val destructive: Boolean = false
)

data class McpToolResult(val text: String, val isError: Boolean, val structured: JsonElement? = null) {
    /** All JSON objects found in the result (structured content or text parts that are JSON). */
    fun jsonValues(): List<JsonElement> {
        val out = mutableListOf<JsonElement>()
        structured?.let { out += it }
        val whole = runCatching { McpJson.parseToJsonElement(text.trim()) }.getOrNull()
        if (whole != null) out += whole
        else text.split("\n\n").forEach { part -> runCatching { McpJson.parseToJsonElement(part.trim()) }.getOrNull()?.let { out += it } }
        return out
    }
}

internal val McpJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

class McpClient(
    private val url: String,
    private val http: McpHttp,
    /** Called before every request (OAuth tokens may be refreshed in between). */
    private val authHeaders: suspend () -> Map<String, String> = { emptyMap() },
    private val clientName: String = "MiniiChat",
    private val clientVersion: String = "1"
) {
    private var sessionId: String? = null
    private var protocolVersion: String? = null
    private var initialized = false
    private var nextId = 1

    val serverInfo: JsonObject? get() = _serverInfo
    private var _serverInfo: JsonObject? = null
    /** Usage hints the server sends with `initialize` ("instructions"). */
    var instructions: String? = null
        private set

    suspend fun initialize() {
        val result = rpcRaw("initialize", buildJsonObject {
            put("protocolVersion", PROTOCOL_VERSION)
            put("capabilities", JsonObject(emptyMap()))
            put("clientInfo", buildJsonObject { put("name", clientName); put("version", clientVersion) })
        }).jsonObject
        protocolVersion = result["protocolVersion"]?.jsonPrimitive?.contentOrNull ?: PROTOCOL_VERSION
        _serverInfo = result["serverInfo"] as? JsonObject
        instructions = result["instructions"]?.jsonPrimitive?.contentOrNull
        initialized = true
        notify("notifications/initialized")
    }

    suspend fun listTools(): List<McpTool> {
        ensureInit()
        val tools = mutableListOf<McpTool>()
        var cursor: String? = null
        var pages = 0
        do {
            val res = rpc("tools/list", if (cursor == null) JsonObject(emptyMap()) else buildJsonObject { put("cursor", cursor) }).jsonObject
            res["tools"]?.jsonArray?.forEach { t -> parseTool(t.jsonObject)?.let { tools += it } }
            cursor = res["nextCursor"]?.jsonPrimitive?.contentOrNull
            pages++
        } while (cursor != null && pages < 20)
        return tools
    }

    suspend fun callTool(name: String, arguments: JsonObject): McpToolResult {
        ensureInit()
        val res = rpc("tools/call", buildJsonObject { put("name", name); put("arguments", arguments) }).jsonObject
        val text = res["content"]?.jsonArray.orEmpty().mapNotNull { c ->
            val o = c as? JsonObject ?: return@mapNotNull null
            when (o["type"]?.jsonPrimitive?.contentOrNull) {
                "text" -> o["text"]?.jsonPrimitive?.contentOrNull
                "resource" -> (o["resource"] as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                "resource_link" -> o["uri"]?.jsonPrimitive?.contentOrNull?.let { "[${o["name"]?.jsonPrimitive?.contentOrNull ?: it}]($it)" }
                "image" -> "[image]"
                else -> null
            }
        }.joinToString("\n\n")
        val isError = res["isError"]?.jsonPrimitive?.booleanOrNull == true
        return McpToolResult(text, isError, res["structuredContent"])
    }

    /** Convenience for sync code: call a tool and fail on tool errors. */
    suspend fun callOk(name: String, arguments: JsonObject): McpToolResult {
        val r = callTool(name, arguments)
        if (r.isError) throw McpProtocolError("$name: ${r.text.take(300)}")
        return r
    }

    private suspend fun ensureInit() { if (!initialized) initialize() }

    private suspend fun rpc(method: String, params: JsonObject): JsonElement = try {
        rpcRaw(method, params)
    } catch (e: SessionExpired) {
        // the server forgot our session: start a new one and repeat once
        sessionId = null; initialized = false
        initialize()
        rpcRaw(method, params)
    }

    private class SessionExpired : Exception()

    private suspend fun rpcRaw(method: String, params: JsonObject): JsonElement {
        val id = nextId++
        val body = buildJsonObject {
            put("jsonrpc", "2.0"); put("id", id); put("method", method); put("params", params)
        }.toString()
        val resp = post(body)
        if (resp.code == 404 && sessionId != null && method != "initialize") throw SessionExpired()
        checkStatus(resp)
        resp.header("Mcp-Session-Id")?.let { sessionId = it }
        val msg = parseResponse(resp, id) ?: throw McpProtocolError(noAnswer(method, resp, url))
        (msg["error"] as? JsonObject)?.let { e ->
            throw McpProtocolError("${e["message"]?.jsonPrimitive?.contentOrNull ?: "error"} (${e["code"]})")
        }
        return msg["result"] ?: JsonNull
    }

    private suspend fun notify(method: String) {
        val body = buildJsonObject { put("jsonrpc", "2.0"); put("method", method) }.toString()
        runCatching { post(body) }
    }

    private suspend fun post(body: String): HttpResponse {
        val headers = buildMap {
            put("Accept", "application/json, text/event-stream")
            sessionId?.let { put("Mcp-Session-Id", it) }
            protocolVersion?.let { put("MCP-Protocol-Version", it) }
            putAll(authHeaders())
        }
        return try {
            http.request("POST", url, headers, body, "application/json")
        } catch (e: McpAuthRequired) { throw e
        } catch (e: Exception) {
            throw McpUnreachable(e.message ?: e.javaClass.simpleName, e)
        }
    }

    private fun checkStatus(resp: HttpResponse) {
        if (resp.code == 401) throw McpAuthRequired(resp.header("WWW-Authenticate"))
        if (resp.code == 403) throw McpAuthRequired(resp.header("WWW-Authenticate"), tr("Access denied (403)", "Zugriff verweigert (403)"))
        if (!resp.ok) throw McpProtocolError(httpError(resp, url))
    }

    companion object {
        const val PROTOCOL_VERSION = "2025-06-18"
        /** Set by the transport when redirects were followed: the address that finally answered. */
        const val FINAL_URL_HEADER = "X-Mcp-Final-Url"
        /** Set by the transport: the IP address that answered. */
        const val PEER_HEADER = "X-Mcp-Peer"

        /** An HTTP error in words: who answered, what it said, and what a 404 usually means here. */
        fun httpError(resp: HttpResponse, url: String): String {
            val body = resp.body.trim()
            val looksHtml = body.startsWith("<", true)
            val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(body)?.groupValues?.get(1)?.replace(Regex("\\s+"), " ")?.trim()?.take(80)
            val said = when {
                body.isEmpty() -> tr("empty body", "leere Antwort")
                looksHtml -> tr("web page", "Webseite") + (title?.takeIf { it.isNotEmpty() }?.let { " \"$it\"" } ?: "")
                else -> body.replace(Regex("\\s+"), " ").take(200)
            }
            val who = listOfNotNull(resp.header(PEER_HEADER)?.let { "IP $it" }, resp.header("Server")?.let { "server $it" })
                .joinToString(", ")
            val target = resp.header(FINAL_URL_HEADER) ?: url
            val hint = if (resp.code == 404) when {
                body.contains("not_found") || body.contains("Not found. MCP") ->
                    tr(" Outline answered itself: MCP is probably switched off for the workspace (Outline settings → AI / MCP).", " Outline hat selbst geantwortet: MCP ist für den Arbeitsbereich vermutlich abgeschaltet (Outline-Einstellungen → KI / MCP).")
                else -> tr(" Check the address and path. If they are right, something in front of the server answered " +
                    "(reverse proxy, VPN gateway).",
                    " Prüfe Adresse und Pfad. Wenn sie stimmen, hat etwas vor dem Server geantwortet (Reverse Proxy, VPN-Gateway).")
            } else ""
            return tr("HTTP ${resp.code} from $target", "HTTP ${resp.code} von $target") + (if (who.isNotEmpty()) " ($who)" else "") + ": $said.$hint"
        }

        /** The JSON-RPC message answering [id], from a JSON or SSE body. */
        fun parseResponse(resp: HttpResponse, id: Int): JsonObject? {
            val type = resp.header("Content-Type").orEmpty()
            val messages: List<JsonElement> = if (type.contains("text/event-stream") || resp.body.trimStart().startsWith("event:") ||
                resp.body.trimStart().startsWith("data:")) {
                sseData(resp.body).mapNotNull { runCatching { McpJson.parseToJsonElement(it) }.getOrNull() }
            } else listOfNotNull(runCatching { McpJson.parseToJsonElement(resp.body) }.getOrNull())
            val flat = messages.flatMap { if (it is JsonArray) it.toList() else listOf(it) }.filterIsInstance<JsonObject>()
            return flat.firstOrNull { (it["id"] as? JsonPrimitive)?.contentOrNull == id.toString() }
                ?: flat.firstOrNull { it.containsKey("result") || it.containsKey("error") }
        }

        /** Why a 2xx reply held no JSON-RPC answer, in words the user can act on. */
        fun noAnswer(method: String, resp: HttpResponse, url: String = ""): String {
            val type = resp.header("Content-Type").orEmpty().substringBefore(';').trim()
            val body = resp.body.trim()
            val looksHtml = type.contains("html") || body.startsWith("<!doctype", true) || body.startsWith("<html", true)
            val finalUrl = resp.header(FINAL_URL_HEADER)
            val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(body)?.groupValues?.get(1)?.replace(Regex("\\s+"), " ")?.trim()?.take(80)
            return when {
                looksHtml -> tr("No answer to $method: a web page came back", "Keine Antwort auf $method: Es kam eine Webseite zurück") +
                    (title?.takeIf { it.isNotEmpty() }?.let { " (\"$it\")" } ?: "") + tr(", not the MCP endpoint", ", nicht der MCP-Endpunkt") +
                    (if (finalUrl != null) tr(". The request to $url was redirected to $finalUrl: a sign-in page or proxy " +
                        "in front of the server, or a different address.", ". Die Anfrage an $url wurde nach $finalUrl umgeleitet: " +
                        "eine Anmeldeseite oder ein Proxy vor dem Server, oder eine andere Adresse.")
                    else tr(" from $url. Check the address and MCP path; a sign-in page or proxy in front of the server shows the same.",
                        " von $url. Prüfe Adresse und MCP-Pfad; eine Anmeldeseite oder ein Proxy vor dem Server zeigt dasselbe.")) + " (HTTP ${resp.code})"
                body.isEmpty() -> tr("No answer to $method: the server replied HTTP ${resp.code} with an empty body",
                    "Keine Antwort auf $method: Der Server antwortete mit HTTP ${resp.code} ohne Inhalt") +
                    (if (type.isNotEmpty()) " ($type)" else "") + tr(". It may only speak the older SSE transport or the MCP path is wrong.",
                    ". Vielleicht spricht er nur das ältere SSE-Protokoll, oder der MCP-Pfad ist falsch.")
                else -> tr("No answer to $method (HTTP ${resp.code}", "Keine Antwort auf $method (HTTP ${resp.code}") + (if (type.isNotEmpty()) ", $type" else "") +
                    "): " + body.replace(Regex("\\s+"), " ").take(200)
            }
        }

        /** True for an SSE data payload that is a JSON-RPC answer (has an id and a result or error). */
        fun isRpcAnswer(data: String): Boolean {
            val el = runCatching { McpJson.parseToJsonElement(data) }.getOrNull() ?: return false
            val list = if (el is JsonArray) el.toList() else listOf(el)
            return list.any { it is JsonObject && it["id"] != null && it["id"] !is JsonNull && (it.containsKey("result") || it.containsKey("error")) }
        }

        /** Data payloads of an SSE stream (multi-line data joined with \n). */
        fun sseData(body: String): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            fun flush() { if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() } }
            body.replace("\r\n", "\n").split('\n').forEach { line ->
                when {
                    line.isEmpty() -> flush()
                    line.startsWith("data:") -> {
                        if (cur.isNotEmpty()) cur.append('\n')
                        cur.append(line.removePrefix("data:").removePrefix(" "))
                    }
                }
            }
            flush()
            return out
        }

        fun parseTool(o: JsonObject): McpTool? {
            val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return null
            val ann = o["annotations"] as? JsonObject
            return McpTool(
                name = name,
                title = o["title"]?.jsonPrimitive?.contentOrNull ?: ann?.get("title")?.jsonPrimitive?.contentOrNull,
                description = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                inputSchema = (o["inputSchema"] as? JsonObject) ?: buildJsonObject { put("type", "object") },
                readOnly = ann?.get("readOnlyHint")?.jsonPrimitive?.booleanOrNull == true,
                destructive = ann?.get("destructiveHint")?.jsonPrimitive?.booleanOrNull == true
            )
        }
    }
}

/** Small JSON helpers for reading tool results. */
internal fun JsonElement?.str(key: String): String? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull
internal fun JsonElement?.obj(key: String): JsonObject? = (this as? JsonObject)?.get(key) as? JsonObject
internal fun JsonElement?.arr(key: String): JsonArray? = (this as? JsonObject)?.get(key) as? JsonArray
