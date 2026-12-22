package com.miniichat.plan

import com.miniichat.util.tr
import com.miniichat.mcp.sync.KaneoSync
import com.miniichat.mcp.sync.ToolCaller
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.File

/** Collects project information from connected servers for the planner. */
object PlanSources {

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    private fun objects(e: JsonElement): List<JsonObject> = when (e) {
        is JsonArray -> e.filterIsInstance<JsonObject>()
        is JsonObject -> (e["data"] as? JsonArray)?.filterIsInstance<JsonObject>()
            ?: (e["documents"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: listOf(e)
        else -> emptyList()
    }

    /**
     * Outline: full-text search for [query], then the text of the best [maxDocs] hits,
     * skipping documents in [exclude] (the app's own synced pages).
     */
    suspend fun outline(tools: ToolCaller, query: String, exclude: Set<String>, maxDocs: Int = 5, maxChars: Int = 8000): List<PlanSource> {
        val hits = tools.call("list_documents", buildJsonObject { put("query", query); put("limit", 15) })
            .jsonValues().flatMap { objects(it) }
            .mapNotNull { o ->
                val doc = o["document"] as? JsonObject ?: o
                val id = doc.s("id") ?: return@mapNotNull null
                id to (doc.s("title") ?: "Outline")
            }
            .distinctBy { it.first }
            .filter { it.first !in exclude }
            .take(maxDocs)
        return hits.mapNotNull { (id, title) ->
            val r = runCatching {
                tools.call("fetch", buildJsonObject { put("resource", "document"); put("id", id); put("limit", maxChars) })
            }.getOrNull() ?: return@mapNotNull null
            val text = r.jsonValues().firstNotNullOfOrNull { v ->
                (v as? JsonObject)?.let { it.s("text") ?: (it["document"] as? JsonObject)?.s("text") ?: (it["data"] as? JsonObject)?.s("text") }
            } ?: r.text
            text.takeIf { it.isNotBlank() }?.let { PlanSource("Outline: $title", it.take(maxChars)) }
        }
    }

    /** Kaneo tasks that are not linked to a task in the app (linked ones are listed as app tasks). */
    fun kaneoExisting(tasks: List<KaneoSync.RemoteTask>, linked: (String) -> Boolean): List<ExistingTask> =
        tasks.filterNot { linked(it.id) }.map {
            ExistingTask("K:${it.id}", it.title, KaneoSync.stripFooter(it.description).take(500),
                done = it.status.contains("done", ignoreCase = true), where = "Kaneo")
        }

    /** Markdown note text for the model: embeds and wiki-link brackets removed. */
    fun noteText(body: String): String = body
        .replace(Regex("!\\[\\[([^\\]]+)]]"), tr("[file: $1]", "[Datei: $1]"))
        .replace(Regex("\\[\\[([^\\]|]+)\\|([^\\]]+)]]"), "$2")
        .replace(Regex("\\[\\[([^\\]]+)]]"), "$1")
        .trim()
}

/** Plans per project as JSON files: generated plans survive restarts until applied or discarded. */
class PlanStore(private val dir: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }

    fun load(projectId: String): Plan? = runCatching {
        json.decodeFromString(Plan.serializer(), File(dir, "$projectId.json").readText())
    }.getOrNull()

    fun save(plan: Plan) {
        dir.mkdirs()
        val f = File(dir, "${plan.projectId}.json")
        val tmp = File(dir, "${plan.projectId}.json.tmp")
        tmp.writeText(json.encodeToString(Plan.serializer(), plan))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    fun delete(projectId: String) { File(dir, "$projectId.json").delete() }
}

/** Local application of reviewed tasks (pure, so it can be tested). */
object PlanApply {
    /**
     * Items for the accepted tasks:
     * - NEW top-level tasks → TASK items; NEW subtasks → TODO items in a list named after the parent.
     * - ENHANCE of an app task → its notes get the enhancement appended (once).
     * - SAME → nothing changes; Kaneo-only tasks are not copied (the next sync brings them in).
     * Returns the items to save and the plan with item ids filled in.
     */
    fun apply(
        plan: Plan,
        existingItems: Map<String, com.miniichat.projects.ProjectItem>,
        newId: (com.miniichat.projects.ItemKind) -> String,
        slots: Map<String, Slot>,
        now: Long
    ): Pair<List<com.miniichat.projects.ProjectItem>, Plan> {
        val out = mutableListOf<com.miniichat.projects.ProjectItem>()
        val byKey = plan.tasks.associateBy { it.key }
        val tasks = plan.tasks.map { t ->
            if (t.review != Review.ACCEPTED) return@map t
            val refItem = t.existingRef?.takeIf { it.startsWith("L:") }?.let { existingItems[it.removePrefix("L:")] }
            when {
                t.match == MatchKind.NEW && t.itemId == null -> {
                    val parent = t.parent?.let { byKey[it] }
                    val kind = if (parent != null) com.miniichat.projects.ItemKind.TODO else com.miniichat.projects.ItemKind.TASK
                    val due = Schedule.due(t, slots[t.key], plan)
                    val notes = buildString {
                        if (t.description.isNotBlank()) append(t.description.trim())
                        t.estimateHours?.let { append(if (isNotEmpty()) "\n\n" else "").append("⏱ ").append(formatHours(it)) }
                        val deps = t.dependsOn.mapNotNull { byKey[it]?.title }
                        if (deps.isNotEmpty()) append(if (isNotEmpty()) "\n" else "").append("⛓ ").append(deps.joinToString(", "))
                        if (t.sources.isNotEmpty()) append(if (isNotEmpty()) "\n" else "").append("📎 ").append(t.sources.joinToString(", "))
                    }
                    val item = com.miniichat.projects.ProjectItem(
                        id = newId(kind), projectId = plan.projectId, kind = kind, title = t.title.take(300),
                        date = due?.toString(), list = parent?.title?.take(120).orEmpty(), notes = notes,
                        source = "plan:${plan.created}/${t.key}", created = now, updated = now
                    )
                    out += item
                    t.copy(itemId = item.id)
                }
                t.match == MatchKind.ENHANCE && refItem != null -> {
                    val add = t.enhancement.trim()
                    if (add.isNotEmpty() && !refItem.notes.contains(add)) {
                        val due = t.due?.takeIf { refItem.date == null }
                        out += refItem.copy(notes = listOf(refItem.notes.trim(), add).filter { it.isNotEmpty() }.joinToString("\n\n"),
                            date = due ?: refItem.date, updated = now)
                    }
                    t.copy(itemId = refItem.id)
                }
                t.match == MatchKind.SAME && refItem != null -> t.copy(itemId = refItem.id)
                else -> t
            }
        }
        return out to plan.copy(tasks = tasks)
    }

    fun formatHours(h: Double): String = if (h % 1.0 == 0.0) "${h.toInt()} h" else String.format(java.util.Locale.ROOT, "%.1f h", h)
}
