package com.miniichat.mcp

import com.miniichat.util.tr
import com.miniichat.mcp.sync.ToolCaller
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URLEncoder

/*
 * Outline and Kaneo without MCP: their normal REST APIs with an API key.
 *
 * The sync engines talk in MCP tool calls (list_tasks, create_document, …). This adapter answers the
 * same calls with plain HTTP requests and returns what the MCP tools would return, so both ways run
 * through the same, tested sync code. The Kaneo mapping follows Kaneo's own MCP tools, which are thin
 * wrappers over its REST API (packages/mcp/src/tools/register.ts in the Kaneo repository).
 */
class RestToolCaller(
    private val kind: McpKind,
    /** API origin, e.g. https://kaneo.example.com or https://wiki.example.com (no /api). */
    base: String,
    private val http: McpHttp,
    private val headers: suspend () -> Map<String, String>
) : ToolCaller {
    private val base = apiBase(base)

    override suspend fun call(name: String, args: JsonObject): McpToolResult = when (kind) {
        McpKind.KANEO -> kaneo(name, args)
        McpKind.OUTLINE -> outline(name, args)
        McpKind.OTHER -> throw McpProtocolError(tr("No REST API for other servers", "Keine REST-API für andere Server"))
    }

    /** A cheap authenticated request: proves address and key work. */
    suspend fun check(): String = when (kind) {
        McpKind.KANEO -> {
            val ws = KaneoSyncHelpers.objects(request("GET", "/api/auth/organization/list"))
            tr("${ws.size} workspaces", "${ws.size} Arbeitsbereiche")
        }
        McpKind.OUTLINE -> {
            val info = request("POST", "/api/auth.info", JsonObject(emptyMap()))
            val user = ((info as? JsonObject)?.get("data") as? JsonObject)?.get("user") as? JsonObject
            user?.get("name")?.jsonPrimitive?.contentOrNull ?: "OK"
        }
        McpKind.OTHER -> "OK"
    }

    // ── Kaneo ──

    private suspend fun kaneo(name: String, a: JsonObject): McpToolResult {
        val data: JsonElement = when (name) {
            "list_workspaces" -> request("GET", "/api/auth/organization/list")
            "list_projects" -> request("GET", "/api/project?workspaceId=" + enc(a.str("workspaceId")))
            "create_project" -> request("POST", "/api/project", buildJsonObject {
                put("name", a.str("name")); put("workspaceId", a.str("workspaceId"))
                put("icon", a.str("icon")); put("slug", a.str("slug"))
            })
            "list_project_columns" -> request("GET", "/api/column/" + enc(a.str("projectId")))
            "list_tasks" -> {
                val q = a.filterKeys { it != "projectId" }.entries.filter { it.value !is JsonNull }
                    .joinToString("&") { (k, v) -> enc(k) + "=" + enc((v as? JsonPrimitive)?.contentOrNull ?: v.toString()) }
                withTaskPagination(request("GET", "/api/task/tasks/" + enc(a.str("projectId")) + if (q.isEmpty()) "" else "?$q"))
            }
            "create_task" -> request("POST", "/api/task/" + enc(a.str("projectId")), buildJsonObject {
                put("title", a.str("title")); put("description", a.str("description"))
                put("priority", a.str("priority").ifBlank { "no-priority" }); put("status", a.str("status"))
                a.opt("startDate")?.let { put("startDate", it) }
                a.opt("dueDate")?.let { put("dueDate", it) }
                a.opt("userId")?.let { put("userId", it) }
            })
            "update_task" -> {
                val id = a.str("taskId")
                val existing = request("GET", "/api/task/" + enc(id)) as? JsonObject
                    ?: throw McpProtocolError(tr("update_task: task $id not found", "update_task: Aufgabe $id nicht gefunden"))
                request("PUT", "/api/task/" + enc(id), fullTaskUpdate(existing, a))
            }
            "delete_task" -> request("DELETE", "/api/task/" + enc(a.str("taskId")))
            "create_task_relation" -> request("POST", "/api/task-relation", buildJsonObject {
                put("sourceTaskId", a.str("sourceTaskId")); put("targetTaskId", a.str("targetTaskId"))
                put("relationType", a.str("relationType"))
            })
            else -> throw McpProtocolError(tr("$name is not available over the Kaneo API", "$name gibt es in der Kaneo-API nicht"))
        }
        return McpToolResult(data.toString(), false)
    }

    // ── Outline (RPC-style API: POST /api/<method> with a JSON body, answers in "data") ──

    private suspend fun outline(name: String, a: JsonObject): McpToolResult {
        val method = when (name) {
            "list_collections" -> "collections.list"
            "create_collection" -> "collections.create"
            "create_document" -> "documents.create"
            "update_document" -> "documents.update"
            "delete_document" -> "documents.delete"
            "move_document" -> "documents.move"
            "list_collection_documents" -> "collections.documents"
            else -> throw McpProtocolError(tr("$name is not available over the Outline API", "$name gibt es in der Outline-API nicht"))
        }
        val body = when (name) {
            "list_collections" -> buildJsonObject { put("limit", 100); a["offset"]?.let { put("offset", it) } }
            "list_collection_documents" -> buildJsonObject { put("id", a.str("collectionId")) }
            // the API replaces the whole text; "editMode" is an MCP-only option
            "update_document" -> JsonObject(a.filterKeys { it != "editMode" })
            else -> a
        }
        val r = request("POST", "/api/$method", body)
        var data = (r as? JsonObject)?.get("data") ?: r
        // document links: the API answers with a path ("/doc/…"), the sync wants a full URL
        if (data is JsonObject) {
            val url = data.str("url")
            if (url.startsWith("/")) data = JsonObject(data + ("url" to JsonPrimitive(base + url)))
        }
        return McpToolResult(data.toString(), false)
    }

    // ── HTTP ──

    private suspend fun request(method: String, path: String, body: JsonObject? = null): JsonElement {
        val auth = headers()
        val h = auth + mapOf("Accept" to "application/json") +
            // Kaneo reads API keys from x-api-key as well as from the Bearer header
            (if (kind == McpKind.KANEO) auth.entries.firstOrNull { it.key.equals("Authorization", true) }
                ?.value?.removePrefix("Bearer ")?.let { mapOf("x-api-key" to it.trim()) }.orEmpty() else emptyMap())
        suspend fun send(headers: Map<String, String>) =
            http.request(method, base + path, headers, body?.toString(), if (body != null) "application/json" else null)
        val resp = try {
            // a token from a sign-in is no API key: Kaneo refuses it as x-api-key but takes it as Bearer
            send(h).let { if (it.code == 401 && h.containsKey("x-api-key") && auth.containsKey("Authorization")) send(h - "x-api-key") else it }
        } catch (e: McpAuthRequired) { throw e
        } catch (e: Exception) {
            throw McpUnreachable(e.message ?: e.javaClass.simpleName, e)
        }
        val text = resp.body.trim()
        // only real JSON counts (a web page must not slip through as a bare literal)
        val parsed = if (text.isEmpty()) JsonNull
            else runCatching { McpJson.parseToJsonElement(text) }.getOrNull()?.takeIf { it is JsonObject || it is JsonArray }
        val message = ((parsed as? JsonObject)?.let { it.str("message").ifBlank { it.str("error") } }).orEmpty()
        when {
            resp.code == 401 -> throw McpAuthRequired(null, tr("API key rejected (401)", "API-Schlüssel abgelehnt (401)") + if (message.isNotBlank()) ": $message" else "")
            resp.code == 403 -> throw McpAuthRequired(null, tr("Access denied (403)", "Zugriff verweigert (403)") + if (message.isNotBlank()) ": $message" else "")
            !resp.ok -> throw McpProtocolError(McpClient.httpError(resp, base + path))
            parsed == null -> throw McpProtocolError(McpClient.noAnswer(path, resp, base + path).replace("MCP endpoint", "API").replace("der MCP-Endpunkt", "die API"))
        }
        return parsed!!
    }

    companion object {
        /** The API origin from whatever was entered (web address, …/api, …/mcp or …/api/mcp). */
        fun apiBase(address: String): String {
            var b = address.trim().trimEnd('/').let { if (it.startsWith("http")) it else "https://$it" }
            listOf("/api/mcp", "/mcp", "/api").forEach { if (b.endsWith(it)) b = b.removeSuffix(it) }
            return b.trimEnd('/')
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        private fun JsonObject.str(k: String): String = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        private fun JsonObject.opt(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

        /** Like Kaneo's MCP: page info first, so callers see whether more pages follow. */
        fun withTaskPagination(payload: JsonElement): JsonElement {
            val o = payload as? JsonObject ?: return payload
            val p = o["pagination"] as? JsonObject ?: return payload
            val page = (p["page"] as? JsonPrimitive)?.intOrNull ?: return payload
            val total = (p["totalPages"] as? JsonPrimitive)?.intOrNull ?: return payload
            return JsonObject(linkedMapOf<String, JsonElement>(
                "totalPages" to JsonPrimitive(total),
                "hasMorePages" to JsonPrimitive(page < total),
                "nextPage" to if (page < total) JsonPrimitive(page + 1) else JsonNull
            ) + o)
        }

        /** Kaneo's PUT /api/task/{id} wants the whole task: merge the patch into the current task. */
        fun fullTaskUpdate(existing: JsonObject, patch: JsonObject): JsonObject {
            fun pick(k: String): String? = (patch[k] as? JsonPrimitive)?.contentOrNull ?: (existing[k] as? JsonPrimitive)?.contentOrNull
            val position = (patch["position"] as? JsonPrimitive)?.doubleOrNull ?: (existing["position"] as? JsonPrimitive)?.doubleOrNull
                ?: throw McpProtocolError(tr("Cannot update task: missing position", "Aufgabe lässt sich nicht ändern: position fehlt"))
            val title = pick("title") ?: throw McpProtocolError(tr("Cannot update task: missing title", "Aufgabe lässt sich nicht ändern: title fehlt"))
            val status = pick("status") ?: throw McpProtocolError(tr("Cannot update task: missing status", "Aufgabe lässt sich nicht ändern: status fehlt"))
            val description = when (val d = patch["description"]) {
                null -> (existing["description"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                is JsonNull -> ""
                else -> (d as? JsonPrimitive)?.contentOrNull.orEmpty()
            }
            return buildJsonObject {
                put("title", title); put("description", description); put("status", status)
                put("priority", pick("priority") ?: "no-priority")
                put("projectId", pick("projectId") ?: throw McpProtocolError(tr("Cannot update task: missing projectId", "Aufgabe lässt sich nicht ändern: projectId fehlt")))
                if (position == Math.floor(position)) put("position", position.toLong()) else put("position", position)
                for (k in listOf("startDate", "dueDate")) {
                    val v = if (patch.containsKey(k)) patch[k] else existing[k]
                    (v as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { put(k, it) }
                }
                val user = if (patch.containsKey("userId")) (patch["userId"] as? JsonPrimitive)?.contentOrNull ?: ""
                    else (existing["userId"] as? JsonPrimitive)?.contentOrNull
                user?.let { put("userId", it) }
            }
        }
    }
}

/** List helpers shared with the sync engines' parsing. */
internal object KaneoSyncHelpers {
    fun objects(e: JsonElement): List<JsonObject> = when (e) {
        is JsonArray -> e.filterIsInstance<JsonObject>()
        is JsonObject -> (e["data"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: listOf(e)
        else -> emptyList()
    }
}
