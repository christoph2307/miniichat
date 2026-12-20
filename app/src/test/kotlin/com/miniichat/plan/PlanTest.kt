package com.miniichat.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PlanParserTest {
    private val existing = listOf(
        ExistingTask("L:T-abc123", "Angebot einholen", "", false, "app"),
        ExistingTask("K:k-77", "Kickoff planen", "", false, "Kaneo")
    )

    @Test fun parsesFencedAnswerAndRepairs() {
        val answer = """Hier ist der Plan:
```json
{"summary": "Pumpe tauschen bis März.",
 "tasks": [
  {"key": "T1", "title": "Pumpe beschaffen", "estimateHours": 2, "priority": "HIGH"},
  {"key": "T1", "title": "Doppelter Schlüssel", "dependsOn": ["T1"]},
  {"key": "T2", "title": "Angebot Pumpe", "parent": "T1", "match": "same", "existing": "L:T-abc123"},
  {"key": "T3", "title": "Kickoff", "match": "enhance", "existing": "K:k-77", "enhancement": "Termin 12.01."},
  {"key": "T4", "title": "Unbekannt", "match": "same", "existing": "L:nope", "dependsOn": ["T5", "X9"], "due": "2027-03-01"},
  {"key": "T5", "title": "Zyklus", "dependsOn": ["T4"], "due": "März"},
  {"title": ""}
 ]}
```"""
        val p = PlanParser.parse(answer, "p1", existing, 1L)
        assertNotNull(p)
        p!!
        assertEquals("Pumpe tauschen bis März.", p.summary)
        assertEquals(listOf("T1", "T1-2", "T2", "T3", "T4", "T5"), p.tasks.map { it.key })
        assertEquals("high", p.tasks[0].priority)
        assertEquals(listOf("T1"), p.tasks[1].dependsOn)          // renamed duplicate may depend on the original
        assertEquals(MatchKind.SAME, p.tasks[2].match)
        assertEquals("T1", p.tasks[2].parent)
        assertEquals("Termin 12.01.", p.tasks[3].enhancement)
        assertEquals(MatchKind.NEW, p.tasks[4].match)            // unknown ref
        assertNull(p.tasks[4].existingRef)
        assertEquals(listOf("T5"), p.tasks[4].dependsOn)         // X9 unknown
        assertEquals("2027-03-01", p.tasks[4].due)
        assertEquals(emptyList<String>(), p.tasks[5].dependsOn)  // cycle T4 ↔ T5 broken
        assertNull(p.tasks[5].due)
        assertTrue(p.warnings.any { it.contains("circular") })
        assertTrue(p.tasks.all { it.review == Review.PENDING })
    }

    @Test fun noJson() {
        assertNull(PlanParser.parse("Ich kann keinen Plan erstellen.", "p", emptyList(), 0))
    }

    @Test fun parentCycleAndDependencyOnParent() {
        val t = PlanParser.repair(listOf(
            PlanTask("A", "A", parent = "B"),
            PlanTask("B", "B", parent = "A"),
            PlanTask("C", "C", parent = "A", dependsOn = listOf("A"))
        ))
        assertTrue(t[0].parent == null || t[1].parent == null)
        assertEquals(emptyList<String>(), t[2].dependsOn)
    }
}

class CriticalPathTest {
    @Test fun classicNetwork() {
        // A(3) → B(2) → D(4); A → C(1) → D
        val tasks = listOf(
            PlanTask("A", "A", estimateHours = 3.0),
            PlanTask("B", "B", estimateHours = 2.0, dependsOn = listOf("A")),
            PlanTask("C", "C", estimateHours = 1.0, dependsOn = listOf("A")),
            PlanTask("D", "D", estimateHours = 4.0, dependsOn = listOf("B", "C"))
        )
        val s = CriticalPath.compute(tasks)
        assertEquals(9.0, CriticalPath.totalHours(s), 1e-9)
        assertEquals(listOf("A", "B", "D"), CriticalPath.criticalChain(tasks, s))
        assertEquals(1.0, s["C"]!!.slack, 1e-9)
        assertEquals(5.0, s["D"]!!.es, 1e-9)
    }

    @Test fun parentsSpanTheirSubtasksAndPassDependencies() {
        val tasks = listOf(
            PlanTask("P", "Phase 1"),
            PlanTask("P1", "a", parent = "P", estimateHours = 2.0),
            PlanTask("P2", "b", parent = "P", estimateHours = 5.0),
            PlanTask("Q", "Phase 2", dependsOn = listOf("P")),
            PlanTask("Q1", "c", parent = "Q", estimateHours = 1.0),
            PlanTask("X", "loose")                       // no estimate → 1h default
        )
        val s = CriticalPath.compute(tasks)
        assertEquals(5.0, s["Q1"]!!.es, 1e-9)           // after all of phase 1
        assertEquals(0.0, s["P"]!!.es, 1e-9)
        assertEquals(5.0, s["P"]!!.ef, 1e-9)
        assertTrue(s["P"]!!.critical)
        assertFalse(s["P1"]!!.critical)
        assertFalse(s["X"]!!.estimated)
        assertEquals(listOf("P2", "Q1"), CriticalPath.criticalChain(tasks, s))
    }

    @Test fun survivesCycleThroughParents() {
        // A is child of P; P depends on B; B depends on A → cycle after expansion; must not hang
        val tasks = listOf(PlanTask("P", "P", dependsOn = listOf("B")), PlanTask("A", "A", parent = "P"), PlanTask("B", "B", dependsOn = listOf("A")))
        val s = CriticalPath.compute(tasks)
        assertEquals(3, s.size)
    }
}

class ScheduleTest {
    @Test fun workdays() {
        val fri = LocalDate.of(2026, 12, 18)
        assertEquals(LocalDate.of(2026, 12, 21), Schedule.addWorkdays(fri, 1))
        assertEquals(LocalDate.of(2026, 12, 21), Schedule.addWorkdays(LocalDate.of(2026, 12, 19), 0)) // Saturday → Monday
        // 6h days: es 4h ef 10h → day 0 .. day 1
        val (s, e) = Schedule.dates(Slot(4.0, 10.0, 4.0, 10.0, true), fri, 6.0)
        assertEquals(fri, s)
        assertEquals(LocalDate.of(2026, 12, 21), e)
    }

    @Test fun dueDatePrefersDeadline() {
        val plan = Plan("p", 0, tasks = emptyList(), startDate = "2026-12-21", hoursPerDay = 8.0)
        val slot = Slot(0.0, 16.0, 0.0, 16.0, true)
        assertEquals(LocalDate.of(2026, 12, 22), Schedule.due(PlanTask("a", "a"), slot, plan))
        assertEquals(LocalDate.of(2027, 1, 5), Schedule.due(PlanTask("a", "a", due = "2027-01-05"), slot, plan))
        assertNull(Schedule.due(PlanTask("a", "a"), slot, plan.copy(startDate = null)))
    }
}

class PlanPromptTest {
    @Test fun budgetCutsLaterSources() {
        val text = PlanPrompt.build("Pumpe", "Austausch", LocalDate.of(2026, 12, 20),
            listOf(PlanSource("Mail: A", "x".repeat(3000)), PlanSource("Mail: B", "y".repeat(3000)), PlanSource("Chat", "z")),
            listOf(ExistingTask("L:T-1", "Alt", "", true, "app")), budget = 4000)
        assertTrue(text.contains("ref L:T-1 [app, done] Alt"))
        assertTrue(text.contains("## Mail: A"))
        assertTrue(text.length < 4600)
        assertTrue(text.contains("further sources omitted") || !text.contains("## Chat"))
    }
}

class PlanApplyTest {
    @Test fun appliesOnlyAcceptedTasks() {
        val old = com.miniichat.projects.ProjectItem("T-old111", "p", com.miniichat.projects.ItemKind.TASK, "Angebot", notes = "x")
        val plan = Plan("p", 5, tasks = listOf(
            PlanTask("T1", "Pumpe", review = Review.ACCEPTED, estimateHours = 2.0),
            PlanTask("T2", "Datenblatt", parent = "T1", dependsOn = listOf("T3"), review = Review.ACCEPTED, sources = listOf("Mail: A")),
            PlanTask("T3", "Angebot", match = MatchKind.ENHANCE, existingRef = "L:T-old111", enhancement = "Frist 10.01.", review = Review.ACCEPTED),
            PlanTask("T4", "Abgelehnt", review = Review.REJECTED),
            PlanTask("T5", "Offen")
        ), startDate = "2026-12-21", hoursPerDay = 6.0)
        var n = 0
        val (items, applied) = PlanApply.apply(plan, mapOf(old.id to old), { k -> "${k.prefix}-new${++n}" }, CriticalPath.compute(plan.tasks), 9)
        assertEquals(listOf("Pumpe", "Datenblatt", "Angebot"), items.map { it.title })
        assertEquals(com.miniichat.projects.ItemKind.TODO, items[1].kind)
        assertEquals("Pumpe", items[1].list)
        assertTrue(items[1].notes.contains("⛓ Angebot"))
        assertEquals("x\n\nFrist 10.01.", items[2].notes)
        assertEquals("2026-12-21", items[0].date)
        assertEquals(listOf("T-new1", "D-new2", "T-old111", null, null), applied.tasks.map { it.itemId })
        // applying again creates nothing new
        val (again, _) = PlanApply.apply(applied, mapOf(old.id to items[2]), { "x" }, emptyMap(), 10)
        assertEquals(0, again.size)
    }
}

class PlanSourcesTest {
    @Test fun outlineSearchAndFetch() = kotlinx.coroutines.runBlocking {
        val calls = mutableListOf<String>()
        val tools = com.miniichat.mcp.sync.ToolCaller { name, args ->
            calls += name
            when (name) {
                "list_documents" -> com.miniichat.mcp.McpToolResult(
                    """[{"document":{"id":"d1","title":"Pumpe Spezifikation"},"context":"…"},{"document":{"id":"own","title":"Pumpe"}}]""", false)
                else -> com.miniichat.mcp.McpToolResult("""{"id":"d1","title":"Pumpe Spezifikation","text":"Förderhöhe 30 m"}""", false)
            }
        }
        val s = PlanSources.outline(tools, "Pumpe", exclude = setOf("own"))
        assertEquals(1, s.size)
        assertEquals("Outline: Pumpe Spezifikation", s[0].label)
        assertEquals("Förderhöhe 30 m", s[0].text)
        assertEquals(listOf("list_documents", "fetch"), calls)
    }

    @Test fun noteText() {
        assertEquals("[file: a.pdf] siehe Projekt X", PlanSources.noteText("![[a.pdf]] siehe [[Projekt X]]"))
    }
}
