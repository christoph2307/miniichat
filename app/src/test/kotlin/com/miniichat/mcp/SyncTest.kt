package com.miniichat.mcp

import com.miniichat.mcp.sync.Choice
import com.miniichat.mcp.sync.DiffKind
import com.miniichat.mcp.sync.Field
import com.miniichat.mcp.sync.KaneoReview
import com.miniichat.mcp.sync.LinkMode
import com.miniichat.mcp.sync.LinkMatch
import com.miniichat.mcp.sync.ProjectLinks
import com.miniichat.mcp.sync.RemoteSection
import com.miniichat.mcp.sync.ProjectTarget
import com.miniichat.mcp.sync.KaneoSync
import com.miniichat.mcp.sync.TaskDiff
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

    private fun engine(k: FakeKaneo, st: MemorySyncState) =
        KaneoSync({ n, a -> k.call(n, a).also { if (it.isError) throw McpProtocolError(it.text) } }, st, "ws1", zone, { 1000L })
    private fun compare(k: FakeKaneo, st: MemorySyncState, items: List<ProjectItem>) = runBlocking { engine(k, st).compare(listOf(project), items) }
    /** Compare + apply with the given choices; returns the phone's items afterwards. */
    private fun sync(k: FakeKaneo, st: MemorySyncState, items: List<ProjectItem>, choose: (TaskDiff) -> Choice = { Choice.SKIP }): Pair<KaneoReview, List<ProjectItem>> {
        val review = compare(k, st, items)
        val (_, local) = runBlocking { engine(k, st).apply(review, review.outgoing.associate { it.key to choose(it) }) }
        val del = local.delete.map { it.id }.toSet()
        val saved = local.save.associateBy { it.id }
        val out = items.filter { it.id !in del }.map { saved[it.id] ?: it } + local.save.filter { s -> items.none { it.id == s.id } }
        return review to out
    }
    private val push: (TaskDiff) -> Choice = { Choice.PUSH }

    @Test fun nothingIsWrittenToKaneoUnlessChosen() {
        val k = FakeKaneo(); val st = MemorySyncState()
        val items = listOf(task("T-aaaa", "Arbeitspunkt ermitteln", "2027-01-10"), task("T-bbbb", "Second"),
            task("T-old1", "Old finished", status = ItemStatus.DONE))
        val (r, _) = sync(k, st, items)
        assertEquals(listOf(DiffKind.NEW_PROJECT, DiffKind.NEW, DiffKind.NEW), r.outgoing.map { it.kind })
        assertTrue(r.incoming.isEmpty())
        assertTrue(k.projects.isEmpty()); assertTrue(k.tasks.isEmpty())
        assertTrue(k.calls.none { it.startsWith("create") || it.startsWith("update") || it.startsWith("delete") })
        // choose the project and one task
        sync(k, st, items) { d -> if (d.kind == DiffKind.NEW_PROJECT || d.key == "out:T-aaaa") Choice.PUSH else Choice.SKIP }
        assertEquals(1, k.projects.size); assertEquals(listOf("Arbeitspunkt ermitteln"), k.tasks.values.map { it.title })
        assertEquals("2027-01-10T11:00:00Z", k.tasks.values.first().dueDate)
        // the skipped one is offered again, the pushed one is in sync
        val (r3, _) = sync(k, st, items)
        assertEquals(listOf("out:T-bbbb"), r3.outgoing.map { it.key })
        assertTrue(r3.diffs.none { it.visible && it.key != "out:T-bbbb" })
    }

    @Test fun reusesExistingProjectByName() {
        val k = FakeKaneo(); k.projects["X1"] = "sf3 superfaser3"
        val st = MemorySyncState()
        val (r, _) = sync(k, st, listOf(task("T-aaaa", "A")), push)
        assertTrue(r.outgoing.none { it.kind == DiffKind.NEW_PROJECT })
        assertEquals(1, k.projects.size); assertEquals("X1", k.tasks.values.first().projectId)
        assertEquals("X1", st.get("p:p1"))
    }

    @Test fun linkingToAnotherKaneoProjectDeletesNothing() {
        val k = FakeKaneo(); val st = MemorySyncState()
        val items = sync(k, st, listOf(task("T-aaaa", "A"), task("T-bbbb", "B")), push).second
        val old = st.get("p:p1")!!
        k.projects["Z"] = "Other board"
        k.tasks["K50"] = FakeKaneo.Task("K50", "Z", "b", "from the board", "to-do", null)
        ProjectLinks.set(McpKind.KANEO, st, "p1", ProjectTarget(LinkMode.FIXED, "Z", "Other board"))
        val (r, after) = sync(k, st, items)
        assertTrue(r.incoming.none { it.visible })                       // nothing deleted, "B" not doubled
        assertEquals(setOf("out:T-aaaa" to DiffKind.NEW, "out:T-bbbb" to DiffKind.CHANGED), r.outgoing.map { it.key to it.kind }.toSet())
        assertEquals(2, after.size)
        // and back: the tasks are recognised, nothing is listed
        ProjectLinks.set(McpKind.KANEO, st, "p1", ProjectTarget(LinkMode.FIXED, old, "x"))
        assertTrue(compare(k, st, after).isEmpty)
    }

    @Test fun missingProjectIsCreatedExactlyWhenATaskIsSent() {
        val k = FakeKaneo(); val st = MemorySyncState()
        val review = compare(k, st, listOf(task("T-aaaa", "A"), task("T-bbbb", "B")))
        assertTrue(review.complete(emptyMap()).values.none { it == Choice.PUSH })
        assertTrue(review.complete(mapOf("out:T-aaaa" to Choice.DISCARD)).values.none { it == Choice.PUSH })
        runBlocking { engine(k, st).apply(review, review.complete(mapOf("out:T-bbbb" to Choice.PUSH))) }
        assertEquals(1, k.projects.size); assertEquals(listOf("B"), k.tasks.values.map { it.title })
    }

    @Test fun suggestsAKaneoProjectWithASimilarName() {
        val s = listOf("Moving 2027", "Order pumps", "Project B", "SuperFaser3").mapIndexed { i, n -> RemoteSection("K$i", n) }
        assertEquals("K0", LinkMatch.suggest("Moving", s, emptySet())?.id)
        assertEquals("K3", LinkMatch.suggest("Sf3 SuperFaser3", s, emptySet())?.id)
        assertEquals(null, LinkMatch.suggest("Moving", s, setOf("K0")))         // belongs to another project
        assertEquals(null, LinkMatch.suggest("Project A", s, emptySet()))
        assertEquals(null, LinkMatch.suggest("Taxes 2027", s, emptySet()))      // a year in common says nothing
        assertEquals("K1", LinkMatch.auto("order PUMPS", s, emptySet())?.id)
        assertEquals(null, LinkMatch.auto("Order pumps", s, setOf("K1")))
    }

    @Test fun switchedOffProjectIsNotCompared() {
        val k = FakeKaneo(); val st = MemorySyncState()
        ProjectLinks.set(McpKind.KANEO, st, "p1", ProjectTarget(LinkMode.OFF))
        assertTrue(compare(k, st, listOf(task("T-aaaa", "A"))).isEmpty)
        assertEquals(LinkMode.OFF, ProjectLinks.get(McpKind.KANEO, st, "p1").mode)
    }

    @Test fun kaneoChangesAreTakenOverWithoutAsking() {
        val k = FakeKaneo(); val st = MemorySyncState()
        var items = sync(k, st, listOf(task("T-aaaa", "Order parts", "2027-01-10")), push).second
        val kt = k.tasks.values.first()
        kt.title = "Order parts (Sfx)"; kt.dueDate = "2027-01-12T11:00:00Z"; kt.status = "done"
        k.tasks["K99"] = FakeKaneo.Task("K99", kt.projectId, "From the board", "Details", "to-do", null)
        val calls = k.calls.size
        val (r, after) = sync(k, st, items)
        assertEquals(setOf(DiffKind.CHANGED, DiffKind.NEW), r.incoming.filter { it.visible }.map { it.kind }.toSet())
        val t = after.first { it.id == "T-aaaa" }
        assertEquals("Order parts (Sfx)", t.title); assertEquals("2027-01-12", t.date); assertEquals(ItemStatus.DONE, t.status)
        val n = after.first { it.title == "From the board" }
        assertEquals("Details", n.notes); assertEquals(ItemStatus.OPEN, n.status)
        assertTrue(k.calls.drop(calls).none { it.startsWith("create") || it.startsWith("update") || it.startsWith("delete") })
        items = after
        assertTrue(compare(k, st, items).isEmpty)
    }

    @Test fun kaneoWinsWhenBothChanged() {
        val k = FakeKaneo(); val st = MemorySyncState()
        val items = sync(k, st, listOf(task("T-aaaa", "Call")), push).second
        k.tasks.values.first().title = "Call landlord"
        val (r, after) = sync(k, st, items.map { it.copy(title = "Call the landlord today") }, push)
        val d = r.incoming.single { it.visible }
        assertTrue(d.overridesPhone); assertTrue(r.outgoing.isEmpty())
        assertEquals("Call landlord", after.single().title); assertEquals("Call landlord", k.tasks.values.first().title)
        assertTrue(compare(k, st, after).isEmpty)
    }

    @Test fun phoneChangeSkippedPushedOrDiscarded() {
        val k = FakeKaneo(); val st = MemorySyncState()
        val items = sync(k, st, listOf(task("T-aaaa", "Call", "2027-01-10")), push).second
        k.tasks.values.first().status = "in-progress"   // moved on the board, not done
        val changed = items.map { it.copy(title = "Call landlord") }
        // skip: Kaneo untouched, still pending
        val (r1, a1) = sync(k, st, changed)
        val out = r1.outgoing.single()
        assertEquals(DiffKind.CHANGED, out.kind); assertEquals(Field.TITLE, out.changes.single().field)
        assertEquals("Call", out.changes.single().old); assertEquals("Call landlord", out.changes.single().new)
        assertEquals("Call", k.tasks.values.first().title); assertEquals("Call landlord", a1.single().title)
        // discard: the phone takes Kaneo's version
        val (_, a2) = sync(k, st, a1) { Choice.DISCARD }
        assertEquals("Call", a2.single().title); assertTrue(compare(k, st, a2).isEmpty)
        // push: written, column kept; ticking off moves it to done
        val (_, a3) = sync(k, st, a2.map { it.copy(title = "Call landlord") }, push)
        assertEquals("Call landlord", k.tasks.values.first().title); assertEquals("in-progress", k.tasks.values.first().status)
        val (r4, _) = sync(k, st, a3.map { it.copy(status = ItemStatus.DONE) }, push)
        assertEquals(DiffKind.DONE, r4.outgoing.single().kind); assertEquals("done", k.tasks.values.first().status)
    }

    @Test fun deletesOnlyWhenChosenAndFollowsKaneoDeletes() {
        val k = FakeKaneo(); val st = MemorySyncState()
        val items = sync(k, st, listOf(task("T-aaaa", "A"), task("T-bbbb", "B")), push).second
        // deleted on the phone: offered, not done by itself
        val (r1, _) = sync(k, st, items.filter { it.id != "T-aaaa" })
        assertEquals(DiffKind.DELETED, r1.outgoing.single().kind); assertEquals(2, k.tasks.size)
        // discard → it comes back from Kaneo
        val (_, back) = sync(k, st, items.filter { it.id != "T-aaaa" }) { Choice.DISCARD }
        assertEquals(setOf("A", "B"), back.map { it.title }.toSet())
        // push → deleted in Kaneo
        sync(k, st, back.filter { it.id != "T-aaaa" }, push)
        assertEquals(listOf("B"), k.tasks.values.map { it.title })
        // deleted in Kaneo → deleted here, even if changed here
        k.tasks.clear()
        val (r2, after) = sync(k, st, back.filter { it.id == "T-bbbb" }.map { it.copy(title = "B2") })
        assertTrue(r2.incoming.single { it.visible }.overridesPhone); assertTrue(after.isEmpty())
    }

    @Test fun appointmentsAndDateFormatsRoundTrip() {
        val k = FakeKaneo(); val st = MemorySyncState()
        val appt = ProjectItem("A-bbbb", "p1", ItemKind.APPOINTMENT, "Teststand", date = "2027-01-20", time = "09:00", endTime = "10:30",
            location = "Ulm", notes = "Bring the probe")
        val items = sync(k, st, listOf(appt), push).second
        val kt = k.tasks.values.first()
        assertTrue(kt.description.contains("📅 2027-01-20 09:00–10:30")); assertTrue(kt.description.contains("📍 Ulm"))
        assertEquals("2027-01-20T08:00:00Z", kt.dueDate)
        kt.dueDate = "2027-01-20T08:00:00.000Z"   // the server writes it its own way
        assertTrue(compare(k, st, items).isEmpty)
        // moved in Kaneo by editing the date line
        kt.description = kt.description.replace("09:00–10:30", "13:00–14:00")
        val (_, after) = sync(k, st, items)
        assertEquals("13:00", after.single().time); assertEquals("14:00", after.single().endTime)
        assertEquals("Bring the probe", after.single().notes); assertEquals("Ulm", after.single().location)
    }

    @Test fun projectKeys() {
        assertEquals("SS", KaneoSync.projectKey("Sf3 SuperFaser3"))
        assertEquals("UMZUG", KaneoSync.projectKey("Umzug"))
        assertEquals("XX", KaneoSync.projectKey("📁"))
    }
}

class FakeOutline : ToolCaller {
    val docs = linkedMapOf<String, Triple<String, String, String?>>()   // id → title, text, parent
    val collections = mutableMapOf<String, String>()
    val moves = mutableListOf<Triple<String, String?, String?>>()
    private var n = 0
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    override suspend fun call(name: String, args: JsonObject): McpToolResult = when (name) {
        "list_collections" -> McpToolResult(collections.map { (id, nm) -> buildJsonObject { put("id", id); put("name", nm) }.toString() }.joinToString("\n\n"), false)
        "create_collection" -> { val id = "C${++n}"; collections[id] = args.s("name")!!; McpToolResult(buildJsonObject { put("id", id) }.toString(), false) }
        "create_document" -> { val id = "D${++n}"; docs[id] = Triple(args.s("title")!!, args.s("text").orEmpty(), args.s("parentDocumentId"))
            McpToolResult(buildJsonObject { put("success", true); put("id", id); put("url", "https://wiki/doc/$id") }.toString(), false) }
        "update_document" -> { val id = args.s("id")!!; val d = docs[id] ?: return McpToolResult("Document not found", true)
            docs[id] = Triple(args.s("title") ?: d.first, args.s("text")!!, d.third); McpToolResult("{\"success\":true}", false) }
        "move_document" -> { val id = args.s("id")!!; moves += Triple(id, args.s("collectionId"), args.s("parentDocumentId")); McpToolResult("{\"success\":true}", false) }
        "list_collection_documents" -> McpToolResult("""[{"id":"X1","title":"Team","children":[{"id":"X2","title":"Pumps","children":[]},{"id":"D1","title":"own","children":[]}]}]""", false)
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

    @Test fun projectGetsItsOwnPlaceAndMovesThere() {
        val o = FakeOutline(); val st = MemorySyncState()
        val docs = listOf(OutlineDoc("p1", "p1", "A", "a", true), OutlineDoc("n1", "p1", "N", "n", false))
        run(o, st, docs)
        ProjectLinks.set(McpKind.OUTLINE, st, "p1", ProjectTarget(LinkMode.FIXED, "C9", "Team", "X2", "Pumps"))
        run(o, st, docs)
        // only the project's page moves, once; its notes are below it
        assertEquals(listOf(Triple("D2", null, "X2")), o.moves.toList())
        assertEquals(0, run(o, st, docs).changed)
        ProjectLinks.set(McpKind.OUTLINE, st, "p1", ProjectTarget())
        run(o, st, docs)
        assertEquals(Triple("D2", "C1", null), o.moves.last())
    }

    @Test fun linkedProjectNeedsNoDefaultCollection() {
        val o = FakeOutline(); val st = MemorySyncState()
        ProjectLinks.set(McpKind.OUTLINE, st, "p1", ProjectTarget(LinkMode.FIXED, "C9", "Team"))
        assertEquals(1, run(o, st, listOf(OutlineDoc("p1", "p1", "A", "a", true))).created)
        assertTrue(o.collections.isEmpty()); assertTrue(o.moves.isEmpty())
    }

    @Test fun switchedOffProjectStaysInOutline() {
        val o = FakeOutline(); val st = MemorySyncState()
        val docs = listOf(OutlineDoc("p1", "p1", "A", "a", true))
        run(o, st, docs)
        ProjectLinks.set(McpKind.OUTLINE, st, "p1", ProjectTarget(LinkMode.OFF))
        assertEquals(0, run(o, st, docs.map { it.copy(markdown = "b") }).changed)
        assertEquals(1, o.docs.size)
    }

    @Test fun pagesAreListedIndentedWithoutOwnOnes() {
        val st = MemorySyncState().apply { put("d:n1", "D1") }; val o = FakeOutline()
        val r = runBlocking { OutlineSync({ n, a -> o.call(n, a) }, st, "x").listPages("C1") }
        assertEquals(listOf("Team" to 0, "Pumps" to 1), r.map { it.name to it.depth })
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
        sync.compare(listOf(project), listOf(existingItem)).let { rv -> sync.apply(rv, rv.outgoing.associate { it.key to Choice.PUSH }) }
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
        val review = sync.compare(listOf(project), listOf(enhanced, parent, child))
        assertTrue(review.outgoing.toString(), review.outgoing.isEmpty())
        val (rep, local) = sync.apply(review, emptyMap())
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
