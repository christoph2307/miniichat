package com.miniichat.mcp.sync

import com.miniichat.export.OutlineMarkdown
import com.miniichat.mcp.McpProtocolError
import com.miniichat.mcp.sync.KaneoSync.Companion.s
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A wiki note to mirror into Outline. Project hub pages are parents of the project's notes. */
data class OutlineDoc(
    val noteId: String,
    val projectId: String,
    val title: String,
    /** Obsidian-flavoured Markdown body (converted to Outline syntax here). */
    val markdown: String,
    val isHub: Boolean
)

/**
 * Pushes project pages and project notes into one Outline collection via Outline's MCP server.
 * Documents are created once and then updated in place (ids kept in [state]); `[[links]]` between
 * synced notes become real Outline links. Notes deleted on the phone go to Outline's trash.
 */
class OutlineSync(
    private val tools: ToolCaller,
    private val state: SyncState,
    private val collectionName: String
) {
    suspend fun sync(docs: List<OutlineDoc>): SyncReport {
        val report = SyncReport()
        val collection = collectionId()
        val hubs = docs.filter { it.isHub }
        val notes = docs.filter { !it.isHub }

        // 1. make sure every document exists (hubs first: they are the parents) so links can point anywhere
        for (d in hubs + notes) {
            if (state.get("d:${d.noteId}") != null) continue
            val parent = if (d.isHub) null else hubs.firstOrNull { it.projectId == d.projectId }?.let { state.get("d:${it.noteId}") }
            try { create(d, collection, parent); report.created++ }
            catch (e: McpProtocolError) { report.errors += "${d.title}: ${e.message}" }
        }

        // 2. write content where it changed
        val byTitle = docs.associateBy { it.title.lowercase() }
        for (d in hubs + notes) {
            val id = state.get("d:${d.noteId}") ?: continue
            val text = render(d.markdown) { t -> byTitle[t.lowercase()]?.let { state.get("u:${it.noteId}") } }
            val hash = stableHash(d.title + "\u0001" + text)
            if (state.get("h:${d.noteId}") == hash) continue
            try {
                tools.call("update_document", buildJsonObject {
                    put("id", id); put("title", d.title); put("text", text); put("editMode", "replace")
                })
                state.put("h:${d.noteId}", hash)
                if (state.get("new:${d.noteId}") == null) report.updated++ else state.remove("new:${d.noteId}")
            } catch (e: McpProtocolError) {
                if (e.message.orEmpty().contains("not found", ignoreCase = true)) {
                    // deleted in Outline: create it again next time
                    listOf("d:", "u:", "h:").forEach { state.remove(it + d.noteId) }
                }
                report.errors += "${d.title}: ${e.message}"
            }
        }

        // 3. deleted on the phone → Outline trash
        val present = docs.map { it.noteId }.toSet()
        for (key in state.keys("d:")) {
            val noteId = key.removePrefix("d:")
            if (noteId in present) continue
            val id = state.get(key) ?: continue
            runCatching { tools.call("delete_document", buildJsonObject { put("id", id) }) }
                .onSuccess { report.deletedRemote++ }
            listOf("d:", "u:", "h:").forEach { state.remove(it + noteId) }
        }
        return report
    }

    private suspend fun collectionId(): String {
        state.get("collection:$collectionName")?.let { return it }
        val found = tools.call("list_collections", buildJsonObject { put("query", collectionName) }).jsonValues()
            .flatMap { KaneoSync.objects(it) }
            .firstOrNull { it.s("name").equals(collectionName, ignoreCase = true) }?.s("id")
        val id = found ?: tools.call("create_collection", buildJsonObject {
            put("name", collectionName)
            put("description", "Projects and notes from MiniiChat (updated by sync).")
        }).jsonValues().firstNotNullOfOrNull { KaneoSync.findId(it) }
            ?: throw McpProtocolError("Could not create the Outline collection")
        state.put("collection:$collectionName", id)
        return id
    }

    private suspend fun create(d: OutlineDoc, collection: String, parent: String?) {
        val r = tools.call("create_document", buildJsonObject {
            put("title", d.title)
            put("text", "")
            if (parent != null) put("parentDocumentId", parent) else put("collectionId", collection)
            put("publish", true)
        })
        val o = r.jsonValues().filterIsInstance<JsonObject>().firstOrNull { KaneoSync.findId(it) != null }
            ?: throw McpProtocolError("create_document: no id")
        state.put("d:${d.noteId}", KaneoSync.findId(o)!!)
        o.s("url")?.let { state.put("u:${d.noteId}", it) }
        state.put("new:${d.noteId}", "1")
    }

    companion object {
        private val LINK = Regex("(!?)\\[\\[([^\\]|#]+)(#[^\\]|]*)?(?:\\|([^\\]]+))?]]")

        /** Outline Markdown with `[[links]]` → `[text](url)` for synced notes, plain text otherwise. */
        fun render(markdown: String, urlOf: (String) -> String?): String =
            LINK.replace(OutlineMarkdown.convert(markdown).trim()) { m ->
                val embed = m.groupValues[1] == "!"
                val target = m.groupValues[2].trim()
                val label = m.groupValues[4].ifBlank { target }
                when {
                    embed -> "📎 $label"
                    else -> urlOf(target)?.let { "[$label]($it)" } ?: label
                }
            }
    }
}
