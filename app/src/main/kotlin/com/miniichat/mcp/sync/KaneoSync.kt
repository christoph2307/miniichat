package com.miniichat.mcp.sync

import com.miniichat.mcp.McpProtocolError
import com.miniichat.mcp.McpToolResult
import com.miniichat.mcp.McpUnreachable
import com.miniichat.mcp.McpAuthRequired
import com.miniichat.plan.MatchKind
import com.miniichat.plan.PlanTask
import com.miniichat.projects.ItemKind
import com.miniichat.projects.ItemStatus
import com.miniichat.projects.Project
import com.miniichat.projects.ProjectItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

fun interface ToolCaller {
    /** Calls an MCP tool; throws on tool errors. */
    suspend fun call(name: String, args: JsonObject): McpToolResult
}

/** Local changes the sync wants the app to apply (saved through the project store, so undo/logs work). */
data class LocalChanges(
    val save: MutableList<ProjectItem> = mutableListOf(),
    val delete: MutableList<ProjectItem> = mutableListOf()
)

/**
 * Two-way sync between MiniiChat projects and Kaneo, started by hand.
 *
 * - Each project ↔ one Kaneo project (found by name the first time, else created).
 * - New / changed items are sent as Kaneo tasks (appointments too, with date and time in the description).
 * - Tasks moved to a "done" column in Kaneo are ticked off here (and reopened when moved back).
 * - Tasks created in Kaneo come in as new tasks of the project.
 * - Deleted here → deleted in Kaneo; deleted in Kaneo (and unchanged here) → deleted here.
 * When both sides changed, the phone wins.
 */
class KaneoSync(
    private val tools: ToolCaller,
    private val state: SyncState,
    private val workspaceId: String,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val now: () -> Long = System::currentTimeMillis
) {
    data class RemoteTask(val id: String, val title: String, val description: String, val status: String, val dueDate: String?)
    data class Columns(val open: String, val done: String, val final: Set<String>)

    suspend fun sync(projects: List<Project>, items: List<ProjectItem>): Pair<SyncReport, LocalChanges> {
        val report = SyncReport()
        val local = LocalChanges()
        if (workspaceId.isBlank()) throw McpProtocolError("Choose a Kaneo workspace first")
        var existing: List<Pair<String, String>>? = null
        for (p in projects.filter { !it.archived }) {
            try {
                val pid = state.get("p:${p.id}") ?: run {
                    val list = existing ?: listProjects().also { existing = it }
                    val found = list.firstOrNull { it.second.equals(p.title, ignoreCase = true) }?.first
                    (found ?: createProject(p, list.map { it.second })).also { state.put("p:${p.id}", it) }
                }
                syncProject(p, pid, items.filter { it.projectId == p.id }, report, local)
            } catch (e: McpUnreachable) { throw e
            } catch (e: McpAuthRequired) { throw e
            } catch (e: Exception) {
                report.errors += "${p.title}: ${e.message}"
            }
        }
        return report to local
    }

    private suspend fun syncProject(p: Project, kaneoProject: String, items: List<ProjectItem>, report: SyncReport, local: LocalChanges) {
        val cols = columns(kaneoProject)
        val remote = listTasks(kaneoProject).associateBy { it.id }
        val byItem = items.associateBy { it.id }

        // 1. local items
        for (item in items) {
            val taskId = state.get("i:${item.id}")
            val hash = itemHash(item)
            if (taskId == null) {
                if (!item.isOpen) continue          // old finished items stay local
                val t = createTask(kaneoProject, item, cols)
                remember(item, t, hash, if (item.isOpen) cols.open else cols.done)
                report.created++
                continue
            }
            val r = remote[taskId]
            val changedHere = state.get("h:${item.id}") != hash
            if (r == null) {
                // gone in Kaneo
                if (changedHere) {
                    forget(item.id, taskId)
                    if (item.isOpen) { remember(item, createTask(kaneoProject, item, cols), hash, cols.open); report.created++ }
                } else {
                    forget(item.id, taskId); local.delete += item; report.deletedLocal++
                }
                continue
            }
            val remoteDone = r.status in cols.final
            if (changedHere) {
                val status = when {
                    !item.isOpen -> cols.done
                    remoteDone -> cols.open
                    else -> null   // keep its column on the board
                }
                updateTask(taskId, item, status)
                remember(item, taskId, hash, status ?: r.status)
                report.updated++
            } else if (r.status != state.get("s:${item.id}")) {
                val lastDone = state.get("s:${item.id}") in cols.final
                val updated = when {
                    remoteDone && item.isOpen -> item.copy(status = ItemStatus.DONE, completedAt = now(), updated = now()).also { report.pulledDone++ }
                    !remoteDone && !item.isOpen && lastDone -> item.copy(status = ItemStatus.OPEN, completedAt = null, updated = now())
                    else -> null
                }
                if (updated != null) local.save += updated
                remember(updated ?: item, taskId, itemHash(updated ?: item), r.status)
            }
        }

        // 2. deleted here → delete in Kaneo
        for (key in state.keys("i:")) {
            val itemId = key.removePrefix("i:")
            if (state.get("ip:$itemId") != p.id || byItem.containsKey(itemId)) continue
            val taskId = state.get(key) ?: continue
            if (remote.containsKey(taskId)) {
                runCatching { tools.call("delete_task", buildJsonObject { put("taskId", taskId) }) }
                    .onSuccess { report.deletedRemote++ }
                    .onFailure { report.errors += "delete $taskId: ${it.message}" }
            }
            forget(itemId, taskId)
        }

        // 3. new in Kaneo → new task here
        for (r in remote.values) {
            if (state.get("t:${r.id}") != null) continue
            val item = ProjectItem(
                id = ProjectItem.newId(ItemKind.TASK), projectId = p.id, kind = ItemKind.TASK,
                title = r.title.ifBlank { "Kaneo task" },
                status = if (r.status in cols.final) ItemStatus.DONE else ItemStatus.OPEN,
                date = r.dueDate?.let { dueToLocal(it)?.first?.toString() },
                time = r.dueDate?.let { dueToLocal(it)?.second?.toString() },
                notes = stripFooter(r.description).take(2000),
                source = "kaneo:${r.id}",
                completedAt = if (r.status in cols.final) now() else null
            )
            local.save += item
            remember(item, r.id, itemHash(item), r.status)
            report.pulledNew++
        }
    }

    // ── reviewed plan → Kaneo ──

    /** One reviewed plan task: [item] is its task in the app (new or existing), null for a Kaneo-only task. */
    data class PlanPush(val task: PlanTask, val item: ProjectItem?, val startDate: LocalDate? = null)

    data class PlanPushReport(
        var created: Int = 0, var updated: Int = 0, var relations: Int = 0,
        val errors: MutableList<String> = mutableListOf(),
        /** Plan key → Kaneo task id. */
        val taskIds: MutableMap<String, String> = linkedMapOf()
    ) {
        fun summary() = buildList {
            if (created > 0) add("$created created")
            if (updated > 0) add("$updated updated")
            if (relations > 0) add("$relations links")
            if (errors.isNotEmpty()) add("${errors.size} errors")
        }.joinToString(", ").ifEmpty { "nothing to do" }
    }

    /**
     * Push reviewed plan tasks: creates missing tasks (linked like synced ones, so a later sync does not
     * duplicate them), updates enhanced tasks, then adds "subtask" (parent → child) and "blocks"
     * (dependency → task) relations. Pushing the same plan again only adds what is missing.
     */
    suspend fun pushPlan(project: Project, push: List<PlanPush>): PlanPushReport {
        if (workspaceId.isBlank()) throw McpProtocolError("Choose a Kaneo workspace first")
        val report = PlanPushReport()
        val pid = state.get("p:${project.id}") ?: run {
            val list = listProjects()
            (list.firstOrNull { it.second.equals(project.title, ignoreCase = true) }?.first
                ?: createProject(project, list.map { it.second })).also { state.put("p:${project.id}", it) }
        }
        val cols = columns(pid)
        var remote: Map<String, RemoteTask>? = null
        val byKey = push.associateBy { it.task.key }
        fun depth(p: PlanPush): Int { var d = 0; var c = p.task.parent; while (c != null && d < 10) { d++; c = byKey[c]?.task?.parent }; return d }

        for (p in push.sortedBy { depth(it) }) {
            val t = p.task
            try {
                val item = p.item
                val id: String? = when {
                    item != null -> {
                        val linked = state.get("i:${item.id}")
                        if (linked != null) {
                            val hash = itemHash(item)
                            if (state.get("h:${item.id}") != hash) {
                                updateTask(linked, item, null)
                                remember(item, linked, hash, state.get("s:${item.id}") ?: cols.open)
                                report.updated++
                            }
                            linked
                        } else {
                            createTask(pid, item, cols, p.startDate, t.priority).also {
                                remember(item, it, itemHash(item), if (item.isOpen) cols.open else cols.done)
                                report.created++
                            }
                        }
                    }
                    t.existingRef?.startsWith("K:") == true -> {
                        val kid = t.existingRef.removePrefix("K:")
                        val add = t.enhancement.trim()
                        if (t.match == MatchKind.ENHANCE && add.isNotEmpty()) {
                            val all = remote ?: listTasks(pid).associateBy { it.id }.also { remote = it }
                            val cur = all[kid]?.description.orEmpty()
                            if (!cur.contains(add)) {
                                tools.call("update_task", buildJsonObject { put("taskId", kid); put("description", appendText(cur, add)) })
                                report.updated++
                            }
                        }
                        kid
                    }
                    else -> null
                }
                if (id != null) report.taskIds[t.key] = id
            } catch (e: McpUnreachable) { throw e
            } catch (e: McpAuthRequired) { throw e
            } catch (e: Exception) { report.errors += "${t.title}: ${e.message}" }
        }

        suspend fun relate(source: String, target: String, type: String) {
            val key = "r:$source>$target:$type"
            if (state.get(key) != null || source == target) return
            try {
                tools.call("create_task_relation", buildJsonObject {
                    put("sourceTaskId", source); put("targetTaskId", target); put("relationType", type)
                })
                report.relations++
            } catch (e: McpUnreachable) { throw e
            } catch (e: McpAuthRequired) { throw e
            } catch (e: Exception) {
                if (e.message?.contains("exist", ignoreCase = true) != true) { report.errors += "$type: ${e.message}"; return }
            }
            state.put(key, "1")
        }
        for (p in push) {
            val child = report.taskIds[p.task.key] ?: continue
            p.task.parent?.let { report.taskIds[it] }?.let { relate(it, child, "subtask") }
            p.task.dependsOn.mapNotNull { report.taskIds[it] }.forEach { relate(it, child, "blocks") }
        }
        return report
    }

    private fun remember(item: ProjectItem, taskId: String, hash: String, status: String) {
        state.put("i:${item.id}", taskId); state.put("t:$taskId", item.id); state.put("ip:${item.id}", item.projectId)
        state.put("h:${item.id}", hash); state.put("s:${item.id}", status)
    }

    private fun forget(itemId: String, taskId: String) {
        listOf("i:", "h:", "s:", "ip:").forEach { state.remove(it + itemId) }
        state.remove("t:$taskId")
    }

    // ── Kaneo tools ──

    private suspend fun listProjects(): List<Pair<String, String>> {
        val r = tools.call("list_projects", buildJsonObject { put("workspaceId", workspaceId) })
        return r.jsonValues().flatMap { objects(it) }.mapNotNull { o ->
            val id = o.s("id") ?: return@mapNotNull null
            val name = o.s("name") ?: return@mapNotNull null
            id to name
        }
    }

    private suspend fun createProject(p: Project, taken: List<String>): String {
        val base = projectKey(p.title)
        var lastError: Exception? = null
        for (attempt in 0 until 4) {
            val slug = if (attempt == 0) base else base.take(4) + (attempt + 1)
            try {
                val r = tools.call("create_project", buildJsonObject {
                    put("name", p.title); put("workspaceId", workspaceId); put("icon", "Layout"); put("slug", slug)
                })
                return r.jsonValues().firstNotNullOfOrNull { findId(it) } ?: throw McpProtocolError("create_project: no id")
            } catch (e: McpProtocolError) { lastError = e }
        }
        throw lastError ?: McpProtocolError("create_project failed")
    }

    private suspend fun columns(projectId: String): Columns {
        val r = tools.call("list_project_columns", buildJsonObject { put("projectId", projectId) })
        val cols = r.jsonValues().flatMap { objects(it) }.filter { it.s("slug") != null }
            .sortedBy { (it["position"] as? JsonPrimitive)?.intOrNull ?: 0 }
        if (cols.isEmpty()) return Columns("to-do", "done", setOf("done"))
        val final = cols.filter { (it["isFinal"] as? JsonPrimitive)?.booleanOrNull == true }.mapNotNull { it.s("slug") }.toSet()
            .ifEmpty { setOfNotNull(cols.firstOrNull { it.s("slug") == "done" }?.s("slug") ?: cols.last().s("slug")) }
        val open = cols.firstOrNull { it.s("slug") !in final }?.s("slug") ?: cols.first().s("slug")!!
        return Columns(open, final.first(), final)
    }

    suspend fun listTasks(projectId: String): List<RemoteTask> {
        val out = linkedMapOf<String, RemoteTask>()
        var page = 1
        var pages = 1
        do {
            val r = tools.call("list_tasks", buildJsonObject { put("projectId", projectId); put("page", page); put("limit", 100) })
            for (v in r.jsonValues()) {
                val data = (v as? JsonObject)?.get("data") as? JsonObject ?: v as? JsonObject ?: continue
                val buckets = buildList {
                    (data["columns"] as? JsonArray)?.forEach { c -> ((c as? JsonObject)?.get("tasks") as? JsonArray)?.let { add(it) } }
                    (data["plannedTasks"] as? JsonArray)?.let { add(it) }
                    (data["tasks"] as? JsonArray)?.let { add(it) }
                }
                buckets.flatten().filterIsInstance<JsonObject>().forEach { t ->
                    val id = t.s("id") ?: return@forEach
                    out[id] = RemoteTask(id, t.s("title").orEmpty(), t.s("description").orEmpty(), t.s("status").orEmpty(), t.s("dueDate"))
                }
                pages = ((v as? JsonObject)?.get("pagination") as? JsonObject)?.get("totalPages")
                    ?.let { (it as? JsonPrimitive)?.intOrNull } ?: pages
            }
            page++
        } while (page <= pages && page <= 50)
        return out.values.toList()
    }

    private suspend fun createTask(projectId: String, item: ProjectItem, cols: Columns, startDate: LocalDate? = null,
                                   priority: String = "no-priority"): String {
        val r = tools.call("create_task", buildJsonObject {
            put("projectId", projectId)
            put("title", item.title.take(500))
            put("description", description(item))
            put("priority", priority)
            put("status", if (item.isOpen) cols.open else cols.done)
            startDate?.let { put("startDate", ZonedDateTime.of(it, LocalTime.of(8, 0), zone).toInstant().toString()) }
            dueDate(item)?.let { put("dueDate", it) }
        })
        return r.jsonValues().firstNotNullOfOrNull { findId(it) } ?: throw McpProtocolError("create_task: no id")
    }

    private suspend fun updateTask(taskId: String, item: ProjectItem, status: String?) {
        tools.call("update_task", buildJsonObject {
            put("taskId", taskId)
            put("title", item.title.take(500))
            put("description", description(item))
            status?.let { put("status", it) }
            val due = dueDate(item)
            if (due != null) put("dueDate", due) else put("dueDate", kotlinx.serialization.json.JsonNull)
        })
    }

    // ── mapping ──

    fun description(item: ProjectItem): String = buildString {
        if (item.notes.isNotBlank()) append(item.notes.trim()).append("\n\n")
        if (item.kind == ItemKind.APPOINTMENT) {
            append("📅 ").append(item.date ?: "")
            item.time?.let { append(" ").append(it) }
            item.endTime?.let { append("–").append(it) }
            append("\n")
        }
        if (item.location.isNotBlank()) append("📍 ").append(item.location).append("\n")
        if (item.list.isNotBlank()) append("☑ ").append(item.list).append("\n")
        append(FOOTER).append(item.id)
    }.trim()

    fun dueDate(item: ProjectItem): String? {
        val d = item.localDate ?: return null
        val t = item.localTime ?: LocalTime.of(12, 0)
        return ZonedDateTime.of(d, t, zone).toInstant().toString()
    }

    fun dueToLocal(iso: String): Pair<LocalDate, LocalTime?>? = runCatching {
        val z = Instant.parse(iso).atZone(zone)
        z.toLocalDate() to z.toLocalTime().takeIf { !(it.hour == 12 && it.minute == 0) }?.withSecond(0)?.withNano(0)
    }.getOrNull() ?: runCatching { LocalDate.parse(iso.take(10)) to null }.getOrNull()

    companion object {
        const val FOOTER = "— MiniiChat "

        fun itemHash(i: ProjectItem): String = stableHash(listOf(i.title, i.notes, i.date, i.time, i.endTime, i.location, i.list,
            i.status.key, i.kind.key).joinToString("\u0001"))

        /** Add text to a task description, above the MiniiChat footer if there is one. */
        fun appendText(description: String, add: String): String {
            val lines = description.trimEnd().lines()
            val footer = lines.lastOrNull()?.takeIf { it.startsWith(FOOTER) }
            val body = (if (footer != null) lines.dropLast(1) else lines).joinToString("\n").trimEnd()
            return listOf(body, add.trim(), footer).filter { !it.isNullOrBlank() }.joinToString("\n\n")
        }

        fun stripFooter(d: String): String = d.lines().filterNot { it.startsWith(FOOTER) }.joinToString("\n").trim()

        /** "Sf3 SuperFaser3" → "SS3"; letters/digits only, 2–5 characters. */
        fun projectKey(title: String): String {
            val words = title.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
            val k = if (words.size >= 2) words.joinToString("") { it.take(1) } else words.firstOrNull().orEmpty()
            return k.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }.take(5).padEnd(2, 'X')
        }

        internal fun objects(e: JsonElement): List<JsonObject> = when (e) {
            is JsonArray -> e.filterIsInstance<JsonObject>()
            is JsonObject -> (e["data"] as? JsonArray)?.filterIsInstance<JsonObject>()
                ?: (e["projects"] as? JsonArray)?.filterIsInstance<JsonObject>()
                ?: (e["columns"] as? JsonArray)?.filterIsInstance<JsonObject>()
                ?: listOf(e)
            else -> emptyList()
        }

        internal fun findId(e: JsonElement): String? = (e as? JsonObject)?.let { o ->
            o.s("id") ?: (o["data"] as? JsonObject)?.s("id") ?: (o["task"] as? JsonObject)?.s("id") ?: (o["project"] as? JsonObject)?.s("id")
        }

        internal fun JsonObject.s(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
