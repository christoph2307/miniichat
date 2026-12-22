package com.miniichat.mcp.sync

import com.miniichat.util.tr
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
 * Kaneo is the source of truth for tasks; the phone follows it. Syncing is started by hand and has
 * two steps: [compare] (read-only) lists the differences, [apply] takes over every change made in
 * Kaneo and writes only the phone changes the user chose (create / update / delete) to Kaneo.
 *
 * - Each project ↔ one Kaneo project (found by name, or created when chosen).
 * - Appointments are tasks with date and time in the description.
 * - When both sides changed a task, Kaneo wins.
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

    // ── review: Kaneo wins, the phone follows; only chosen phone changes are written to Kaneo ──

    /**
     * Compare the phone with Kaneo without changing anything (read-only calls). Changes made in Kaneo
     * are always taken over; phone changes are listed for review and only written when chosen.
     */
    suspend fun compare(projects: List<Project>, items: List<ProjectItem>): KaneoReview {
        if (workspaceId.isBlank()) throw McpProtocolError(tr("Choose a Kaneo workspace first", "Wähle zuerst einen Kaneo-Arbeitsbereich"))
        val diffs = mutableListOf<TaskDiff>()
        val links = mutableListOf<ProjectLink>()
        val errors = mutableListOf<String>()
        var existing: List<Pair<String, String>>? = null
        // a Kaneo project belongs to one phone project only
        val taken = projects.mapNotNull { state.get("p:${it.id}") }.toMutableSet()
        for (p in projects.filter { !it.archived && state.get("off:${it.id}") == null }) {
            try {
                val own = items.filter { it.projectId == p.id }
                val linked = state.get("p:${p.id}")
                val byName = if (linked == null) {
                    val list = existing ?: listProjects().also { existing = it }
                    list.firstOrNull { it.second.equals(p.title, ignoreCase = true) && it.first !in taken }?.first?.also { taken += it }
                } else null
                val kid = linked ?: byName
                if (kid == null) {
                    // not in Kaneo yet: offer to create the project with its open tasks
                    val open = own.filter { it.isOpen && state.get("i:${it.id}") == null }
                    if (open.isEmpty()) continue
                    val pk = "proj:${p.id}"
                    links += ProjectLink(p, null, null, false)
                    diffs += TaskDiff(pk, p.id, Dir.TO_KANEO, DiffKind.NEW_PROJECT, p.title)
                    open.forEach { i -> diffs += TaskDiff("out:${i.id}", p.id, Dir.TO_KANEO, DiffKind.NEW, i.title,
                        fieldsOf(i), needsProject = pk, item = i) }
                    continue
                }
                val cols = columns(kid)
                links += ProjectLink(p, kid, cols, byName != null, if (byName != null) p.title else state.get("ln:${p.id}").orEmpty())
                compareProject(p, cols, listTasks(kid), own, diffs)
            } catch (e: McpUnreachable) { throw e
            } catch (e: McpAuthRequired) { throw e
            } catch (e: Exception) {
                errors += "${p.title}: ${e.message}"
            }
        }
        return KaneoReview(links, diffs, errors)
    }

    private fun compareProject(p: Project, cols: Columns, remoteList: List<RemoteTask>, items: List<ProjectItem>, diffs: MutableList<TaskDiff>) {
        val remote = remoteList.associateBy { it.id }
        val byItem = items.associateBy { it.id }
        val same = matchUnlinked(items, remoteList, cols)
        for (item in items) {
            val taskId = state.get("i:${item.id}") ?: same[item.id]
            if (taskId == null) {
                if (item.isOpen) diffs += TaskDiff("out:${item.id}", p.id, Dir.TO_KANEO, DiffKind.NEW, item.title, fieldsOf(item), item = item)
                continue
            }
            val changedHere = state.get("h:${item.id}") != itemHash(item)
            val r = remote[taskId]
            if (r == null) {
                diffs += TaskDiff("in:$taskId", p.id, Dir.FROM_KANEO, DiffKind.DELETED, item.title,
                    overridesPhone = changedHere, item = item, taskId = taskId)
                continue
            }
            val asKaneo = fromRemote(item, r, cols)
            // Kaneo changed: its task (read as a phone item) differs from what both sides had at the last sync
            val remoteChanged = state.get("rf:${item.id}")?.let { it != fieldsHash(asKaneo) } ?: (fieldChanges(item, asKaneo).isNotEmpty() && !changedHere)
            if (remoteChanged) {
                val ch = fieldChanges(item, asKaneo)
                diffs += TaskDiff("in:$taskId", p.id, Dir.FROM_KANEO, kindOf(ch, asKaneo), r.title.ifBlank { item.title }, ch,
                    overridesPhone = changedHere && ch.isNotEmpty(), item = item, result = asKaneo, taskId = taskId, remote = r)
            } else if (changedHere) {
                val ch = fieldChanges(asKaneo, item)
                if (ch.isEmpty()) diffs += TaskDiff("in:$taskId", p.id, Dir.FROM_KANEO, DiffKind.CHANGED, item.title,
                    item = item, result = item, taskId = taskId, remote = r)   // same on both sides: just remember
                else diffs += TaskDiff("out:${item.id}", p.id, Dir.TO_KANEO, kindOf(ch, item), item.title, ch,
                    item = item, result = asKaneo, taskId = taskId, remote = r)
            }
        }
        // deleted on the phone
        for (key in state.keys("i:")) {
            val itemId = key.removePrefix("i:")
            if (state.get("ip:$itemId") != p.id || byItem.containsKey(itemId)) continue
            val taskId = state.get(key) ?: continue
            val r = remote[taskId]
            val back = r?.let { newFromRemote(p.id, it, cols, itemId) }
            when {
                r == null || back == null -> diffs += TaskDiff("gone:$itemId", p.id, Dir.FROM_KANEO, DiffKind.FORGET, itemId, taskId = taskId)
                state.get("rf:$itemId")?.let { it != fieldsHash(back) } == true -> {
                    // changed in Kaneo after it was deleted here: Kaneo wins, it comes back
                    diffs += TaskDiff("in:$taskId", p.id, Dir.FROM_KANEO, DiffKind.NEW, back.title, fieldsOf(back),
                        overridesPhone = true, result = back, taskId = taskId, remote = r)
                }
                else -> diffs += TaskDiff("out:$itemId", p.id, Dir.TO_KANEO, DiffKind.DELETED, r.title,
                    result = back, taskId = taskId, remote = r)
            }
        }
        // new in Kaneo
        for (r in remoteList) {
            if (state.get("t:${r.id}") != null || r.id in same.values) continue
            val item = newFromRemote(p.id, r, cols, ProjectItem.newId(ItemKind.TASK))
            diffs += TaskDiff("in:${r.id}", p.id, Dir.FROM_KANEO, DiffKind.NEW, item.title, fieldsOf(item), result = item, taskId = r.id, remote = r)
        }
    }

    /**
     * Tasks that are on both sides but not linked (a project linked to another Kaneo project and back, or filled on
     * both sides before): same origin first, then the same title. They are compared instead of listed twice.
     */
    private fun matchUnlinked(items: List<ProjectItem>, remote: List<RemoteTask>, cols: Columns): Map<String, String> {
        val free = remote.filter { state.get("t:${it.id}") == null }.toMutableList()
        val open = items.filter { state.get("i:${it.id}") == null }
        val out = linkedMapOf<String, String>()
        fun take(rule: (ProjectItem, RemoteTask) -> Boolean) = open.filter { it.id !in out }.forEach { i ->
            free.firstOrNull { rule(i, it) }?.let { out[i.id] = it.id; free -= it }
        }
        take { i, r -> i.source == "kaneo:${r.id}" || r.description.lines().any { it.trim() == FOOTER + i.id } }
        take { i, r -> i.title.trim().equals(r.title.trim(), ignoreCase = true) && i.isOpen == (r.status !in cols.final) }
        return out
    }

    /**
     * Apply a review: every change from Kaneo is taken over; each phone change is written to Kaneo
     * ([Choice.PUSH]), replaced by Kaneo's version ([Choice.DISCARD]) or left for later ([Choice.SKIP]).
     */
    suspend fun apply(review: KaneoReview, choices: Map<String, Choice>): Pair<SyncReport, LocalChanges> {
        val report = SyncReport()
        val local = LocalChanges()
        review.links.filter { it.foundByName && it.kaneoId != null }.forEach { state.put("p:${it.project.id}", it.kaneoId!!) }
        val cols = review.links.filter { it.kaneoId != null }.associate { it.project.id to it.cols!! }.toMutableMap()
        val kaneoIds = review.links.filter { it.kaneoId != null }.associate { it.project.id to it.kaneoId!! }.toMutableMap()

        // 1. Kaneo → phone, always
        for (d in review.incoming) {
            when (d.kind) {
                DiffKind.DELETED -> { d.item?.let { local.delete += it }; forget(d.item?.id ?: continue, d.taskId!!); report.deletedLocal++ }
                DiffKind.FORGET -> forget(d.title, d.taskId!!)
                else -> {
                    val res = d.result ?: continue
                    if (d.changes.isNotEmpty() || d.kind == DiffKind.NEW) {
                        local.save += res
                        if (d.kind == DiffKind.NEW) report.pulledNew++ else if (d.kind == DiffKind.DONE) report.pulledDone++ else report.pulledChanged++
                    }
                    remember(res, d.taskId!!, itemHash(res), d.remote!!.status, fieldsHash(res))
                }
            }
        }

        // 2. phone → Kaneo, only what was chosen
        val all = review.outgoing
        for (pd in all.filter { it.kind == DiffKind.NEW_PROJECT && choices[it.key] == Choice.PUSH }) {
            val link = review.links.first { it.project.id == pd.projectId }
            try {
                val kid = createProject(link.project, emptyList())
                state.put("p:${pd.projectId}", kid)
                kaneoIds[pd.projectId] = kid
                cols[pd.projectId] = columns(kid)
                report.createdProjects++
            } catch (e: McpUnreachable) { throw e
            } catch (e: Exception) { report.errors += "${pd.title}: ${e.message}" }
        }
        for (d in all.filter { it.kind != DiffKind.NEW_PROJECT }) {
            val choice = choices[d.key] ?: Choice.SKIP
            if (choice == Choice.SKIP) continue
            try {
                if (choice == Choice.DISCARD) {
                    when (d.kind) {
                        DiffKind.NEW -> d.item?.let { local.delete += it }
                        else -> d.result?.let { res ->
                            local.save += res
                            remember(res, d.taskId!!, itemHash(res), d.remote!!.status, fieldsHash(res))
                        }
                    }
                    report.discarded++
                    continue
                }
                val kid = kaneoIds[d.projectId]
                val c = cols[d.projectId]
                when (d.kind) {
                    DiffKind.NEW -> {
                        val item = d.item ?: continue
                        if (kid == null || c == null) { report.errors += tr("${item.title}: project is not in Kaneo", "${item.title}: Das Projekt ist nicht in Kaneo"); continue }
                        val t = createTask(kid, item, c)
                        remember(item, t, itemHash(item), if (item.isOpen) c.open else c.done, fieldsHash(item))
                        report.created++
                    }
                    DiffKind.DELETED -> {
                        tools.call("delete_task", buildJsonObject { put("taskId", d.taskId!!) })
                        forget(d.key.removePrefix("out:"), d.taskId!!)
                        report.deletedRemote++
                    }
                    else -> {
                        val item = d.item ?: continue
                        val r = d.remote!!
                        val remoteDone = c != null && r.status in c.final
                        val status = when {
                            c == null -> null
                            !item.isOpen -> c.done
                            remoteDone -> c.open
                            else -> null   // keep its column on the board
                        }
                        updateTask(d.taskId!!, item, status)
                        remember(item, d.taskId, itemHash(item), status ?: r.status, fieldsHash(item))
                        report.updated++
                    }
                }
            } catch (e: McpUnreachable) { throw e
            } catch (e: McpAuthRequired) { throw e
            } catch (e: Exception) { report.errors += "${d.title}: ${e.message}" }
        }
        return report to local
    }

    /** The phone's item as Kaneo has it now (Kaneo's title, description, due date and column). */
    fun fromRemote(base: ProjectItem, r: RemoteTask, cols: Columns): ProjectItem {
        val done = r.status in cols.final
        val d = parseDescription(r.description)
        val due = r.dueDate?.let { dueToLocal(it) }
        val appt = base.kind == ItemKind.APPOINTMENT && d.date != null
        return base.copy(
            title = r.title.ifBlank { base.title },
            notes = d.notes,
            date = if (appt) d.date else due?.first?.toString(),
            time = if (appt) d.time else due?.second?.toString(),
            endTime = if (appt) d.end else base.endTime,
            location = d.location,
            list = d.list,
            status = when { done -> ItemStatus.DONE; base.status == ItemStatus.CANCELLED -> ItemStatus.CANCELLED; else -> ItemStatus.OPEN },
            completedAt = if (done) (base.completedAt ?: now()) else null,
            updated = if (base.title == r.title && !done == base.isOpen) base.updated else now()
        )
    }

    private fun newFromRemote(projectId: String, r: RemoteTask, cols: Columns, id: String): ProjectItem {
        val d = parseDescription(r.description)
        val base = ProjectItem(id = id, projectId = projectId, kind = if (d.date != null) ItemKind.APPOINTMENT else ItemKind.TASK,
            title = r.title.ifBlank { tr("Kaneo task", "Kaneo-Aufgabe") }, source = "kaneo:${r.id}")
        return fromRemote(base, r, cols).copy(notes = d.notes.take(2000))
    }

    /** [fields]: the task as both sides had it after this sync ([fieldsHash]), to see later changes in Kaneo. */
    private fun remember(item: ProjectItem, taskId: String, hash: String, status: String, fields: String) {
        remember(item, taskId, hash, status)
        state.put("rf:${item.id}", fields)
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
            if (created > 0) add(tr("$created created", "$created angelegt"))
            if (updated > 0) add(tr("$updated updated", "$updated aktualisiert"))
            if (relations > 0) add(tr("$relations links", "$relations Verknüpfungen"))
            if (errors.isNotEmpty()) add(tr("${errors.size} errors", "${errors.size} Fehler"))
        }.joinToString(", ").ifEmpty { tr("nothing to do", "nichts zu tun") }
    }

    /**
     * Push reviewed plan tasks: creates missing tasks (linked like synced ones, so a later sync does not
     * duplicate them), updates enhanced tasks, then adds "subtask" (parent → child) and "blocks"
     * (dependency → task) relations. Pushing the same plan again only adds what is missing.
     */
    suspend fun pushPlan(project: Project, push: List<PlanPush>): PlanPushReport {
        if (workspaceId.isBlank()) throw McpProtocolError(tr("Choose a Kaneo workspace first", "Wähle zuerst einen Kaneo-Arbeitsbereich"))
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
                                remember(item, linked, hash, state.get("s:${item.id}") ?: cols.open, fieldsHash(item))
                                report.updated++
                            }
                            linked
                        } else {
                            createTask(pid, item, cols, p.startDate, t.priority).also {
                                remember(item, it, itemHash(item), if (item.isOpen) cols.open else cols.done, fieldsHash(item))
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
        listOf("i:", "h:", "s:", "ip:", "rf:").forEach { state.remove(it + itemId) }
        state.remove("t:$taskId")
    }

    // ── Kaneo tools ──

    suspend fun listProjects(): List<Pair<String, String>> {
        if (workspaceId.isBlank()) throw McpProtocolError(tr("Choose a Kaneo workspace first", "Wähle zuerst einen Kaneo-Arbeitsbereich"))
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
                return r.jsonValues().firstNotNullOfOrNull { findId(it) } ?: throw McpProtocolError(tr("create_project: no id", "create_project: keine ID"))
            } catch (e: McpProtocolError) { lastError = e }
        }
        throw lastError ?: McpProtocolError(tr("create_project failed", "create_project fehlgeschlagen"))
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
        return r.jsonValues().firstNotNullOfOrNull { findId(it) } ?: throw McpProtocolError(tr("create_task: no id", "create_task: keine ID"))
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

        /** The fields a Kaneo task carries, normalised (what survives the trip phone → Kaneo → phone). */
        fun fieldsHash(i: ProjectItem): String = stableHash(listOf(i.title.take(500), i.notes.trim(), i.date, i.time,
            if (i.kind == ItemKind.APPOINTMENT) i.endTime else "", i.location.trim(), i.list.trim(), i.isOpen.toString()).joinToString("\u0001"))

        data class ParsedDescription(val notes: String, val date: String?, val time: String?, val end: String?,
                                     val location: String, val list: String)

        /** Split a task description written by [description] back into notes, appointment, place and list. */
        fun parseDescription(desc: String): ParsedDescription {
            var date: String? = null; var time: String? = null; var end: String? = null
            var location = ""; var list = ""
            val notes = mutableListOf<String>()
            for (line in desc.lines()) {
                when {
                    line.startsWith(FOOTER) -> {}
                    line.startsWith("📅 ") -> {
                        val m = Regex("""(\d{4}-\d{2}-\d{2})(?:\s+(\d{1,2}:\d{2}))?(?:\s*[–-]\s*(\d{1,2}:\d{2}))?""").find(line)
                        if (m != null) { date = m.groupValues[1]; time = m.groupValues[2].ifBlank { null }; end = m.groupValues[3].ifBlank { null } }
                        else notes += line
                    }
                    line.startsWith("📍 ") -> location = line.removePrefix("📍 ").trim()
                    line.startsWith("☑ ") -> list = line.removePrefix("☑ ").trim()
                    else -> notes += line
                }
            }
            return ParsedDescription(notes.joinToString("\n").trim(), date, time, end, location, list)
        }

        /** Human-readable fields of an item, for "new" entries. */
        fun fieldsOf(i: ProjectItem): List<FieldChange> = fieldChanges(i.copy(title = i.title, notes = "", date = null, time = null,
            endTime = null, location = "", list = "", status = ItemStatus.OPEN), i).filter { it.field != Field.TITLE }

        /** What differs between [from] and [to], field by field. */
        fun fieldChanges(from: ProjectItem, to: ProjectItem): List<FieldChange> = buildList {
            fun due(i: ProjectItem) = listOfNotNull(i.date, i.time?.let { t -> t + (i.endTime?.let { "–$it" } ?: "") }).joinToString(" ")
            if (from.title != to.title) add(FieldChange(Field.TITLE, from.title, to.title))
            if (due(from) != due(to)) add(FieldChange(Field.DUE, due(from), due(to)))
            if (from.isOpen != to.isOpen) add(FieldChange(Field.STATUS, if (from.isOpen) "open" else "done", if (to.isOpen) "open" else "done"))
            if (from.location != to.location) add(FieldChange(Field.LOCATION, from.location, to.location))
            if (from.list != to.list) add(FieldChange(Field.LIST, from.list, to.list))
            if (from.notes.trim() != to.notes.trim()) add(FieldChange(Field.NOTES, from.notes.trim(), to.notes.trim()))
        }

        internal fun kindOf(ch: List<FieldChange>, after: ProjectItem): DiffKind =
            if (ch.size == 1 && ch[0].field == Field.STATUS) (if (after.isOpen) DiffKind.REOPENED else DiffKind.DONE) else DiffKind.CHANGED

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
