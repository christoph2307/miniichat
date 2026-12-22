package com.miniichat.mcp.sync

import com.miniichat.util.tr
import com.miniichat.export.OutlineMarkdown
import com.miniichat.mcp.McpProtocolError
import com.miniichat.mcp.sync.KaneoSync.Companion.s
import kotlinx.serialization.json.JsonArray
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
 * A project can have its own place ([ProjectLinks]: another collection, or below a page); its page moves there.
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
        val active = docs.filter { state.get("off:${it.projectId}") == null }
        val hubs = active.filter { it.isHub }
        val notes = active.filter { !it.isHub }
        // documents that stand directly at the project's place; the others are below the project's page
        fun isRoot(d: OutlineDoc) = d.isHub || hubs.none { it.projectId == d.projectId }

        // 1. make sure every document exists (hubs first: they are the parents) so links can point anywhere
        for (d in hubs + notes) {
            if (state.get("d:${d.noteId}") != null) continue
            try {
                val hub = hubs.firstOrNull { it.projectId == d.projectId }?.let { state.get("d:${it.noteId}") }
                create(d, if (isRoot(d) || hub == null) place(d.projectId) else Place("", null, hub))
                if (isRoot(d)) state.put("at:${d.noteId}", placeKey(d.projectId))
                report.created++
            } catch (e: McpProtocolError) { report.errors += "${d.title}: ${e.message}" }
        }

        // the project was given another place: move its page (the notes below move along)
        for (d in (hubs + notes).filter { isRoot(it) }) {
            val id = state.get("d:${d.noteId}") ?: continue
            val key = placeKey(d.projectId)
            if ((state.get("at:${d.noteId}") ?: DEFAULT_PLACE) == key) continue
            try {
                val to = place(d.projectId)
                tools.call("move_document", buildJsonObject {
                    put("id", id)
                    if (to.pageId != null) put("parentDocumentId", to.pageId) else put("collectionId", to.collectionId)
                })
                state.put("at:${d.noteId}", key)
                report.updated++
            } catch (e: McpProtocolError) { report.errors += "${d.title}: ${e.message}" }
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
                    listOf("d:", "u:", "h:", "at:").forEach { state.remove(it + d.noteId) }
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
            listOf("d:", "u:", "h:", "at:").forEach { state.remove(it + noteId) }
        }
        return report
    }

    private data class Place(val key: String, val collectionId: String?, val pageId: String?)

    private fun placeKey(projectId: String): String = state.get("op:$projectId")?.let { "page:$it" }
        ?: state.get("oc:$projectId")?.let { "collection:$it" } ?: DEFAULT_PLACE

    private suspend fun place(projectId: String): Place {
        val key = placeKey(projectId)
        state.get("op:$projectId")?.let { return Place(key, null, it) }
        return Place(key, state.get("oc:$projectId") ?: collectionId(), null)
    }

    /** All collections the user can see. */
    suspend fun listCollections(): List<RemoteSection> {
        val out = linkedMapOf<String, RemoteSection>()
        var offset = 0
        while (offset < 2000) {
            val page = tools.call("list_collections", buildJsonObject { put("limit", 100); put("offset", offset) }).jsonValues()
                .flatMap { KaneoSync.objects(it) }.mapNotNull { o -> o.s("id")?.let { RemoteSection(it, o.s("name") ?: it) } }
            val before = out.size
            page.forEach { out[it.id] = it }
            if (page.size < 100 || out.size == before) break
            offset += 100
        }
        return out.values.toList()
    }

    /** The pages of a collection as an indented list, without the ones this app wrote itself. */
    suspend fun listPages(collectionId: String): List<RemoteSection> {
        val own = state.keys("d:").mapNotNull { state.get(it) }.toSet()
        val out = mutableListOf<RemoteSection>()
        fun walk(o: JsonObject, depth: Int) {
            val id = o.s("id") ?: return
            if (id in own) return
            out += RemoteSection(id, o.s("title")?.ifBlank { null } ?: "—", depth)
            (o["children"] as? JsonArray)?.filterIsInstance<JsonObject>()?.forEach { walk(it, depth + 1) }
        }
        tools.call("list_collection_documents", buildJsonObject { put("collectionId", collectionId) }).jsonValues()
            .flatMap { KaneoSync.objects(it) }.forEach { walk(it, 0) }
        return out
    }

    private suspend fun collectionId(): String {
        state.get("collection:$collectionName")?.let { return it }
        val found = tools.call("list_collections", buildJsonObject { put("query", collectionName) }).jsonValues()
            .flatMap { KaneoSync.objects(it) }
            .firstOrNull { it.s("name").equals(collectionName, ignoreCase = true) }?.s("id")
        val id = found ?: tools.call("create_collection", buildJsonObject {
            put("name", collectionName)
            put("description", tr("Projects and notes from MiniiChat (updated by sync).", "Projekte und Notizen aus MiniiChat (wird beim Abgleich aktualisiert)."))
        }).jsonValues().firstNotNullOfOrNull { KaneoSync.findId(it) }
            ?: throw McpProtocolError(tr("Could not create the Outline collection", "Die Outline-Sammlung lässt sich nicht anlegen"))
        state.put("collection:$collectionName", id)
        return id
    }

    private suspend fun create(d: OutlineDoc, at: Place) {
        val r = tools.call("create_document", buildJsonObject {
            put("title", d.title)
            put("text", "")
            if (at.pageId != null) put("parentDocumentId", at.pageId) else put("collectionId", at.collectionId)
            put("publish", true)
        })
        val o = r.jsonValues().filterIsInstance<JsonObject>().firstOrNull { KaneoSync.findId(it) != null }
            ?: throw McpProtocolError(tr("create_document: no id", "create_document: keine ID"))
        state.put("d:${d.noteId}", KaneoSync.findId(o)!!)
        o.s("url")?.let { state.put("u:${d.noteId}", it) }
        state.put("new:${d.noteId}", "1")
    }

    companion object {
        private const val DEFAULT_PLACE = "default"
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
