package com.miniichat.mcp

import com.miniichat.mcp.sync.KaneoSync
import com.miniichat.mcp.sync.MemorySyncState
import com.miniichat.mcp.sync.OutlineDoc
import com.miniichat.mcp.sync.OutlineSync
import com.miniichat.mcp.sync.ToolCaller
import com.miniichat.projects.ItemKind
import com.miniichat.projects.ItemStatus
import com.miniichat.projects.Project
import com.miniichat.projects.ProjectItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** In-memory Kaneo answering like its MCP tools (JSON text results). */
class FakeKaneo : ToolCaller {
    data class Task(val id: String, val projectId: String, var title: String, var description: String, var status: String, var dueDate: String?)
    val projects = mutableMapOf<String, String>()   // id → name
    val tasks = linkedMapOf<String, Task>()
    val calls = mutableListOf<String>()
    /** (source, target, type) */
    val relations = mutableListOf<Triple<String, String, String>>()
    val extra = mutableMapOf<String, Map<String, String?>>()   // task id → startDate, priority
    private var n = 0

    private fun ok(e: kotlinx.serialization.json.JsonElement) = McpToolResult(e.toString(), false)
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    override suspend fun call(name: String, args: JsonObject): McpToolResult {
        calls += name
        return when (name) {
            "list_projects" -> ok(buildJsonArray { projects.forEach { (id, nm) -> add(buildJsonObject { put("id", id); put("name", nm) }) } })
            "create_project" -> { val id = "P${++n}"; projects[id] = args.s("name")!!; ok(buildJsonObject { put("id", id); put("slug", args.s("slug")) }) }
            "list_project_columns" -> ok(buildJsonArray {
                listOf("to-do" to false, "in-progress" to false, "done" to true).forEachIndexed { i, (s, f) ->
                    add(buildJsonObject { put("id", "c$i"); put("slug", s); put("name", s); put("position", i); put("isFinal", f) })
                }
            })
            "list_tasks" -> {
                val pid = args.s("projectId")
                ok(buildJsonObject {
                    put("data", buildJsonObject {
                        put("columns", buildJsonArray {
                            listOf("to-do", "in-progress", "done").forEach { col ->
                                add(buildJsonObject {
                                    put("slug", col)
                                    put("tasks", JsonArray(tasks.values.filter { it.projectId == pid && it.status == col }.map { t ->
                                        buildJsonObject { put("id", t.id); put("title", t.title); put("description", t.description)
                                            put("status", t.status); t.dueDate?.let { put("dueDate", it) } }
                                    }))
                                })
                            }
                        })
                    })
                    put("pagination", buildJsonObject { put("page", 1); put("totalPages", 1) })
                })
            }
            "create_task" -> {
                val t = Task("K${++n}", args.s("projectId")!!, args.s("title")!!, args.s("description")!!, args.s("status")!!, args.s("dueDate"))
                tasks[t.id] = t; extra[t.id] = mapOf("startDate" to args.s("startDate"), "priority" to args.s("priority"))
                ok(buildJsonObject { put("id", t.id); put("number", n) })
            }
            "update_task" -> {
                val t = tasks[args.s("taskId")] ?: return McpToolResult("Task not found", true)
                args.s("title")?.let { t.title = it }; args.s("description")?.let { t.description = it }
                args.s("status")?.let { t.status = it }
                if (args.containsKey("dueDate")) t.dueDate = if (args["dueDate"] is JsonNull) null else args.s("dueDate")
                ok(buildJsonObject { put("id", t.id) })
            }
            "create_task_relation" -> {
                val r = Triple(args.s("sourceTaskId")!!, args.s("targetTaskId")!!, args.s("relationType")!!)
                if (r.first !in tasks || r.second !in tasks) return McpToolResult("Task not found", true)
                relations += r; ok(buildJsonObject { put("id", "R${relations.size}") })
            }
            "delete_task" -> { tasks.remove(args.s("taskId")); ok(buildJsonObject { put("success", true) }) }
            else -> McpToolResult("unknown tool $name", true)
        }
    }
}

class KaneoSyncTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val project = Project("p1", "Sf3 SuperFaser3")
    private fun task(id: String, title: String, date: String? = null, status: ItemStatus = ItemStatus.OPEN) =
        ProjectItem(id, "p1", ItemKind.TASK, title, status = status, date = date)

    private fun sync(k: FakeKaneo, st: MemorySyncState, items: List<ProjectItem>) =
        runBlocking { KaneoSync({ n, a -> k.call(n, a).also { if (it.isError) throw McpProtocolError(it.text) } }, st, "ws1", zone, { 1000L }).sync(listOf(project), items) }

    @Test fun createsProjectAndTasksOnce() {
        val k = FakeKaneo(); val st = MemorySyncState()
        val items = listOf(task("T-aaaa", "Arbeitspunkt ermitteln", "2027-01-10"),
            ProjectItem("A-bbbb", "p1", ItemKind.APPOINTMENT, "Teststand", date = "2027-01-20", time = "09:00", location = "Ulm"),
            task("T-old1", "Old finished", status = ItemStatus.DONE))
        val (r, local) = sync(k, st, items)
        assertEquals(2, r.created); assertEquals(1, k.projects.size); assertEquals("Sf3 SuperFaser3", k.projects.values.first())
        assertTrue(local.save.isEmpty())
        val appt = k.tasks.values.first { it.title == "Teststand" }
        assertTrue(appt.description.contains("📅 2027-01-20 09:00")); assertTrue(appt.description.contains("📍 Ulm"))
        assertEquals("2027-01-20T08:00:00Z", appt.dueDate)
        assertEquals("2027-01-10T11:00:00Z", k.tasks.values.first { it.title.startsWith("Arbeits") }.dueDate)
        // second run: nothing to do
        val (r2, _) = sync(k, st, items)
        assertEquals(0, r2.changed); assertEquals(2, k.tasks.size)
        assertEquals(0, k.calls.count { it == "create_project" } - 1)
    }

    @Test fun reusesExistingProjectByName() {
        val k = FakeKaneo(); k.projects["X1"] = "sf3 superfaser3"
        sync(k, MemorySyncState(), listOf(task("T-aaaa", "A")))
        assertEquals(1, k.projects.size); assertEquals("X1", k.tasks.values.first().projectId)
    }

    @Test fun pushesLocalChangesAndCompletion() {
        val k = FakeKaneo(); val st = MemorySyncState()
        val t = task("T-aaaa", "Call", "2027-01-10")
        sync(k, st, listOf(t))
        k.tasks.values.first().status = "in-progress"   // moved on the board, not done
        sync(k, st, listOf(t.copy(title = "Call landlord")))
        assertEquals("Call landlord", k.tasks.values.first().title)
        assertEquals("in-progress", k.tasks.values.first().status)   // column kept
        sync(k, st, listOf(t.copy(title = "Call landlord", status = ItemStatus.DONE)))
        assertEquals("done", k.tasks.values.first().status)
    }

    @Test fun pullsDoneAndNewTasks() {
        val k = FakeKaneo(); val st = MemorySyncState()
        val t = task("T-aaaa", "Order parts")
        sync(k, st, listOf(t))
        val pid = k.projects.keys.first()
        k.tasks.values.first().status = "done"
        k.tasks["K99"] = FakeKaneo.Task("K99", pid, "Created in Kaneo", "details", "to-do", "2027-02-01T11:00:00Z")
        val (r, local) = sync(k, st, listOf(t))
        assertEquals(1, r.pulledDone); assertEquals(1, r.pulledNew)
        assertEquals(ItemStatus.DONE, local.save.first { it.id == "T-aaaa" }.status)
        val imported = local.save.first { it.title == "Created in Kaneo" }
        assertEquals("2027-02-01", imported.date); assertEquals("details", imported.notes)
        // applying the local changes and syncing again changes nothing
        val (r2, local2) = sync(k, st, local.save.toList())
        assertEquals(0, r2.changed); assertTrue(local2.save.isEmpty())
    }

    @Test fun deletesBothWays() {
        val k = FakeKaneo(); val st = MemorySyncState()
        val a = task("T-aaaa", "A"); val b = task("T-bbbb", "B")
        sync(k, st, listOf(a, b))
        // A deleted on the phone, B deleted in Kaneo
        k.tasks.remove(k.tasks.values.first { it.title == "B" }.id)
        val (r, local) = sync(k, st, listOf(b))
        assertEquals(1, r.deletedRemote); assertEquals(0, k.tasks.size)
        assertEquals(listOf("T-bbbb"), local.delete.map { it.id })
    }

    @Test fun phoneWinsWhenBothChanged() {
        val k = FakeKaneo(); val st = MemorySyncState()
        val t = task("T-aaaa", "A")
        sync(k, st, listOf(t))
        k.tasks.values.first().status = "done"
        val (_, local) = sync(k, st, listOf(t.copy(title = "A2")))
        assertTrue(local.save.isEmpty())
        assertEquals("to-do", k.tasks.values.first().status); assertEquals("A2", k.tasks.values.first().title)
    }

    @Test fun projectKeys() {
        assertEquals("SS", KaneoSync.projectKey("Sf3 SuperFaser3"))
        assertEquals("UMZUG", KaneoSync.projectKey("Umzug"))
        assertEquals("XX", KaneoSync.projectKey("📁"))
    }
}

/** In-memory Outline. */
class FakeOutline : ToolCaller {
    val docs = linkedMapOf<String, Triple<String, String, String?>>()   // id → title, text, parent
    val collections = mutableMapOf<String, String>()
    private var n = 0
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    override suspend fun call(name: String, args: JsonObject): McpToolResult = when (name) {
        "list_collections" -> McpToolResult(collections.map { (id, nm) -> buildJsonObject { put("id", id); put("name", nm) }.toString() }.joinToString("\n\n"), false)
        "create_collection" -> { val id = "C${++n}"; collections[id] = args.s("name")!!; McpToolResult(buildJsonObject { put("id", id) }.toString(), false) }
        "create_document" -> { val id = "D${++n}"; docs[id] = Triple(args.s("title")!!, args.s("text").orEmpty(), args.s("parentDocumentId"))
            McpToolResult(buildJsonObject { put("success", true); put("id", id); put("url", "https://wiki/doc/$id") }.toString(), false) }
        "update_document" -> { val id = args.s("id")!!; val d = docs[id] ?: return McpToolResult("Document not found", true)
            docs[id] = Triple(args.s("title") ?: d.first, args.s("text")!!, d.third); McpToolResult("{\"success\":true}", false) }
        "delete_document" -> { docs.remove(args.s("id")); McpToolResult("{\"success\":true}", false) }
        else -> McpToolResult("unknown", true)
    }
}

class OutlineSyncTest {
    private fun run(o: FakeOutline, st: MemorySyncState, docs: List<OutlineDoc>) =
        runBlocking { OutlineSync({ n, a -> o.call(n, a).also { if (it.isError) throw McpProtocolError(it.text) } }, st, "MiniiChat").sync(docs) }

    @Test fun createsNestedDocsWithLinksAndUpdatesInPlace() {
        val o = FakeOutline(); val st = MemorySyncState()
        val docs = listOf(
            OutlineDoc("p1", "p1", "Umzug", "> [!info] Next\n> Van\n\n- [ ] Book van 📅 2027-01-10 ^A-k3f9a2\n\nSee [[Checklist]]", true),
            OutlineDoc("n1", "p1", "Checklist", "Boxes, tape. Back to [[Umzug|project]] and [[Unknown]].", false))
        val r = run(o, st, docs)
        assertEquals(2, r.created); assertEquals(1, o.collections.size)
        val hub = o.docs.values.first { it.first == "Umzug" }
        val note = o.docs.values.first { it.first == "Checklist" }
        assertEquals(o.docs.keys.first(), note.third)     // child of the hub page
        assertTrue(hub.second.contains(":::info")); assertTrue(!hub.second.contains("^A-k3f9a2"))
        assertTrue(hub.second.contains("[Checklist](https://wiki/doc/")); assertTrue(note.second.contains("[project](https://wiki/doc/"))
        assertTrue(note.second.contains("and Unknown."))
        // unchanged → nothing; changed → one update, same document
        assertEquals(0, run(o, st, docs).changed)
        val r3 = run(o, st, listOf(docs[0], docs[1].copy(markdown = "Boxes only")))
        assertEquals(1, r3.updated); assertEquals(2, o.docs.size)
        // deleted note goes to trash
        val r4 = run(o, st, listOf(docs[0]))
        assertEquals(1, r4.deletedRemote); assertEquals(1, o.docs.size)
    }

    @Test fun reusesCollectionByName() {
        val o = FakeOutline(); o.collections["X"] = "miniichat"
        run(o, MemorySyncState(), listOf(OutlineDoc("p1", "p1", "A", "a", true)))
        assertEquals(1, o.collections.size)
    }
}

class KaneoPlanPushTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val project = Project("p1", "Pumpe")

    @Test fun pushesTasksRelationsAndEnhancements() = runBlocking {
        val k = FakeKaneo()
        val st = MemorySyncState()
        val sync = KaneoSync(k, st, "ws", zone) { 1000L }
        // a task that exists only in Kaneo and one that exists locally and was synced before
        k.projects["P0"] = "Pumpe"
        val existingItem = ProjectItem("T-old111", "p1", ItemKind.TASK, "Angebot einholen")
        sync.sync(listOf(project), listOf(existingItem))
        val oldTaskId = st.get("i:T-old111")!!
        k.tasks["K50"] = FakeKaneo.Task("K50", "P0", "Kickoff", "Agenda", "to-do", null)   // created in Kaneo since

        val parent = ProjectItem("T-par111", "p1", ItemKind.TASK, "Pumpe beschaffen", date = "2027-01-15")
        val child = ProjectItem("D-chi111", "p1", ItemKind.TODO, "Datenblatt prüfen", list = "Pumpe beschaffen")
        val enhanced = existingItem.copy(notes = "Frist: 10.01.")
        val push = listOf(
            KaneoSync.PlanPush(com.miniichat.plan.PlanTask("T2", "Datenblatt prüfen", parent = "T1", dependsOn = listOf("T3")), child),
            KaneoSync.PlanPush(com.miniichat.plan.PlanTask("T1", "Pumpe beschaffen", priority = "high"), parent, java.time.LocalDate.of(2027, 1, 4)),
            KaneoSync.PlanPush(com.miniichat.plan.PlanTask("T3", "Angebot einholen", match = com.miniichat.plan.MatchKind.ENHANCE,
                existingRef = "L:T-old111", enhancement = "Frist: 10.01."), enhanced),
            KaneoSync.PlanPush(com.miniichat.plan.PlanTask("T4", "Kickoff", match = com.miniichat.plan.MatchKind.ENHANCE,
                existingRef = "K:K50", enhancement = "Termin 12.01.", dependsOn = listOf("T3")), null)
        )
        val r = sync.pushPlan(project, push)
        assertEquals(r.errors.toString(), 0, r.errors.size)
        assertEquals(2, r.created)
        assertEquals(2, r.updated)
        val parentId = st.get("i:T-par111")!!
        val childId = st.get("i:D-chi111")!!
        assertEquals("high", k.extra[parentId]!!["priority"])
        assertEquals("2027-01-04T07:00:00Z", k.extra[parentId]!!["startDate"])
        assertTrue(k.tasks[oldTaskId]!!.description.startsWith("Frist: 10.01."))
        assertEquals("Agenda\n\nTermin 12.01.", k.tasks["K50"]!!.description)
        assertEquals(setOf(
            Triple(parentId, childId, "subtask"),
            Triple(oldTaskId, childId, "blocks"),
            Triple(oldTaskId, "K50", "blocks")
        ), k.relations.toSet())

        // pushing again adds nothing; a following sync does not duplicate the pushed tasks
        val again = sync.pushPlan(project, push)
        assertEquals("nothing to do", again.summary())
        assertEquals(3, k.relations.size)
        val before = k.tasks.size
        val (rep, local) = sync.sync(listOf(project), listOf(enhanced, parent, child))
        assertEquals(before, k.tasks.size)
        assertEquals(0, rep.created)
        // K50 was never linked to an item, so the sync brings it in as a new task
        assertEquals(listOf("Kickoff"), local.save.map { it.title })
    }

    @Test fun appendKeepsFooterLast() {
        assertEquals("Text\n\nNeu\n\n— MiniiChat T-1", KaneoSync.appendText("Text\n\n— MiniiChat T-1", "Neu"))
        assertEquals("Neu", KaneoSync.appendText("", "Neu"))
    }
}
