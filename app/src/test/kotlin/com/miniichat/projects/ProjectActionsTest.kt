package com.miniichat.projects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

class ProjectActionsTest {
    private val today = LocalDate.of(2026, 12, 19)
    private val project = Project(id = "p1234567", title = "Moving house")
    private var counter = 0
    private val ids: (ItemKind) -> String = { k -> "${k.prefix}-id${counter++}x" }

    private fun run(reply: String, items: List<ProjectItem> = emptyList()): ProjectActions.Result {
        val parsed = ProjectActions.extract(reply)
        return ProjectActions.apply(parsed.actions, project, items, 1000L, today, "chat:c/m", Locale.ENGLISH, ids)
    }

    @Test fun extractsBlockAndHidesIt() {
        val reply = "Saved: van on Friday.\n\n```project-actions\n{\"actions\":[{\"op\":\"add\",\"kind\":\"task\",\"title\":\"Call landlord\"}]}\n```"
        val p = ProjectActions.extract(reply)
        assertTrue(p.hadBlock)
        assertEquals(1, p.actions.size)
        assertEquals("Saved: van on Friday.", p.visibleText)
        assertEquals("Saved: van on Friday.", ProjectActions.stripForDisplay(reply))
        // while streaming, the half-written block is hidden too
        assertEquals("Saved.", ProjectActions.stripForDisplay("Saved.\n```project-actions\n{\"acti"))
    }

    @Test fun plainJsonFenceIsAccepted() {
        val p = ProjectActions.extract("ok\n```json\n{\"actions\":[{\"op\":\"add\",\"title\":\"x\"}]}\n```")
        assertEquals(1, p.actions.size)
    }

    @Test fun noBlockMeansNoChanges() {
        val p = ProjectActions.extract("Just talking. ```kotlin\nval x = 1\n```")
        assertFalse(p.hadBlock)
        assertTrue(p.actions.isEmpty())
    }

    @Test fun addNormalisesDatesAndTimes() {
        val r = run("```project-actions\n{\"actions\":[{\"op\":\"add\",\"kind\":\"termin\",\"title\":\"Van\",\"date\":\"2027-1-2\",\"time\":\"9 Uhr\",\"location\":\"Depot\"}]}\n```")
        val i = r.items.single()
        assertEquals(ItemKind.APPOINTMENT, i.kind)
        assertEquals("2027-01-02", i.date)
        assertEquals("09:00", i.time)
        assertEquals("chat:c/m", i.source)
        assertEquals("add", r.changes.single().op)
        assertNull(r.changes.single().warning)
    }

    @Test fun appointmentWithoutDateBecomesTaskWithWarning() {
        val r = run("```project-actions\n{\"actions\":[{\"op\":\"add\",\"kind\":\"appointment\",\"title\":\"Dentist\"}]}\n```")
        assertEquals(ItemKind.TASK, r.items.single().kind)
        assertNotNull(r.changes.single().warning)
    }

    @Test fun duplicatesAreSkipped() {
        val first = run("```project-actions\n{\"actions\":[{\"op\":\"add\",\"kind\":\"todo\",\"list\":\"Packing\",\"title\":\"Tape\"}]}\n```")
        val again = run("```project-actions\n{\"actions\":[{\"op\":\"add\",\"kind\":\"todo\",\"list\":\"packing\",\"title\":\"tape\"}]}\n```", first.items)
        assertEquals(1, again.items.size)
        assertEquals("skip", again.changes.single().op)
    }

    @Test fun updateCompleteDeleteAndUndo() {
        val base = run("```project-actions\n{\"actions\":[" +
            "{\"op\":\"add\",\"kind\":\"appointment\",\"title\":\"Van\",\"date\":\"2026-12-20\",\"time\":\"09:00\"}," +
            "{\"op\":\"add\",\"kind\":\"task\",\"title\":\"Call landlord\"}]}\n```")
        val van = base.items.first { it.title == "Van" }
        val call = base.items.first { it.title == "Call landlord" }
        val r = run("```project-actions\n{\"actions\":[" +
            "{\"op\":\"update\",\"id\":\"${van.id}\",\"time\":\"10:30\"}," +
            "{\"op\":\"complete\",\"id\":\"${call.id}\"}," +
            "{\"op\":\"delete\",\"id\":\"A-doesnotexist\"}]}\n```", base.items)
        assertEquals("10:30", r.items.first { it.id == van.id }.time)
        assertEquals(ItemStatus.DONE, r.items.first { it.id == call.id }.status)
        val (_, restored) = ProjectActions.undo(r.changes, project, r.items)
        assertEquals(base.items.toSet(), restored.toSet())
    }

    @Test fun undoOfAddRemovesItem() {
        val r = run("```project-actions\n{\"actions\":[{\"op\":\"add\",\"title\":\"x\"}]}\n```")
        assertTrue(ProjectActions.undo(r.changes, project, r.items).second.isEmpty())
    }

    @Test fun completingRepeatingItemMovesItOn() {
        val i = ProjectItem("T-abcdef", project.id, ItemKind.TASK, "Water plants", date = "2026-12-19", repeat = Repeat.WEEKLY)
        val n = ProjectActions.complete(i, 5L)
        assertTrue(n.isOpen)
        assertEquals("2026-12-26", n.date)
    }

    @Test fun projectTitleCanBeSet() {
        val r = run("```project-actions\n{\"actions\":[{\"op\":\"project\",\"title\":\"Umzug\",\"description\":\"Nach Berlin\"}]}\n```")
        assertEquals("Umzug", r.project.title)
        assertEquals("project", r.changes.single().op)
        assertEquals("Moving house", ProjectActions.undo(r.changes, r.project, r.items).first.title)
    }

    @Test fun brokenJsonReportsError() {
        val p = ProjectActions.extract("x\n```project-actions\n{\"actions\":[{op:add\n```")
        assertTrue(p.hadBlock)
        assertNotNull(p.error)
    }
}

class ProjectFilesTest {
    @Test fun itemRoundTrip() {
        val i = ProjectItem(
            id = "A-k3f9a2", projectId = "p1", kind = ItemKind.APPOINTMENT, title = "Pick up: van \"big\"",
            date = "2026-12-12", time = "09:00", endTime = "10:00", location = "Depot #3", notes = "Bring licence.\nAnd cash.",
            remind = listOf(60, 15), repeat = Repeat.WEEKLY, created = 1_700_000_000_000, updated = 1_700_000_100_000,
            source = "chat:a/b"
        )
        val back = ProjectFiles.parseItem(ProjectFiles.writeItem(i), "x", "y")
        assertEquals(i, back)
    }

    @Test fun projectRoundTrip() {
        val p = Project("p1", "Umzug: Berlin", "Alles für den Umzug.", "🚚", false, 1_700_000_000_000, 1_700_000_000_500)
        assertEquals(p, ProjectFiles.parseProject(ProjectFiles.writeProject(p), "x"))
    }

    @Test fun lenientTimes() {
        assertEquals("14:30", Dates.normTime("14.30"))
        assertEquals("21:00", Dates.normTime("9pm"))
        assertNull(Dates.normTime("25:00"))
        assertEquals("2026-12-24", Dates.normDate("24.12.2026"))
        assertNull(Dates.normDate("next week"))
    }
}

class AgendaTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val p = Project("p1", "Home")
    private fun ms(d: LocalDate, h: Int, m: Int = 0) = LocalDateTime.of(d, LocalTime.of(h, m)).atZone(zone).toInstant().toEpochMilli()
    private val d = LocalDate.of(2026, 12, 19)

    @Test fun dayGrouping() {
        val items = listOf(
            ProjectItem("A-aaaa01", "p1", ItemKind.APPOINTMENT, "Doctor", date = d.toString(), time = "10:00"),
            ProjectItem("T-aaaa02", "p1", ItemKind.TASK, "Pay rent", date = d.minusDays(2).toString()),
            ProjectItem("T-aaaa03", "p1", ItemKind.TASK, "Call mum", date = d.toString()),
            ProjectItem("T-aaaa04", "p1", ItemKind.TASK, "Someday"),
            ProjectItem("A-aaaa05", "p1", ItemKind.APPOINTMENT, "Party", date = d.plusDays(3).toString()),
            ProjectItem("T-aaaa06", "p1", ItemKind.TASK, "Done", date = d.toString(), status = ItemStatus.DONE)
        )
        val day = Agenda.day(items, listOf(p), d)
        assertEquals(listOf("Pay rent"), day.stillOpen.map { it.item.title })
        assertEquals(listOf("Doctor"), day.appointments.map { it.item.title })
        assertEquals(listOf("Call mum"), day.due.map { it.item.title })
        assertEquals(listOf("Party"), day.upcoming.map { it.item.title })
        assertEquals(listOf("Someday"), day.someday.map { it.item.title })
    }

    @Test fun appointmentDefaultsAndSnooze() {
        val a = ProjectItem("A-aaaa01", "p1", ItemKind.APPOINTMENT, "Doctor", date = d.toString(), time = "10:00")
        val all = Agenda.reminders(listOf(a), listOf(p), ms(d.minusDays(2), 0), ms(d, 23), zone, digestTime = null)
        assertEquals(listOf(ms(d.minusDays(1), 10), ms(d, 9), ms(d, 9, 45)), all.map { it.at })
        val snoozed = a.copy(snoozedUntil = ms(d, 9, 55))
        val s = Agenda.reminders(listOf(snoozed), listOf(p), ms(d, 9, 30), ms(d, 23), zone, digestTime = null)
        assertEquals(listOf(ms(d, 9, 55)), s.map { it.at })
    }

    @Test fun allDayAppointmentAndDigest() {
        val a = ProjectItem("A-aaaa01", "p1", ItemKind.APPOINTMENT, "Moving day", date = d.toString())
        val r = Agenda.reminders(listOf(a), listOf(p), ms(d.minusDays(1), 12), ms(d, 12), zone, digestTime = LocalTime.of(7, 30), locale = Locale.ENGLISH)
        assertEquals(listOf(ms(d.minusDays(1), 18), ms(d, 7, 30), ms(d, 8)), r.map { it.at })
        val digest = r.first { it.key.startsWith("digest") }
        assertEquals("Today", digest.title)
        assertTrue(digest.text.contains("Moving day"))
    }

    @Test fun doneAndArchivedAreSilent() {
        val a = ProjectItem("A-aaaa01", "p1", ItemKind.APPOINTMENT, "Doctor", date = d.toString(), time = "10:00", status = ItemStatus.DONE)
        val b = ProjectItem("A-aaaa02", "p2", ItemKind.APPOINTMENT, "Old", date = d.toString(), time = "10:00")
        val r = Agenda.reminders(listOf(a, b), listOf(p, Project("p2", "x", archived = true)), ms(d.minusDays(2), 0), ms(d, 23), zone, digestTime = null)
        assertTrue(r.isEmpty())
    }
}

class ProjectHubTest {
    @Test fun rendersObsidianTasksWithBlockIds() {
        val p = Project("p1", "Moving house", "To Berlin.", "🚚")
        val items = listOf(
            ProjectItem("A-aaaa01", "p1", ItemKind.APPOINTMENT, "Van", date = "2026-12-20", time = "09:00", location = "Depot"),
            ProjectItem("D-aaaa02", "p1", ItemKind.TODO, "Tape", list = "Packing"),
            ProjectItem("T-aaaa03", "p1", ItemKind.TASK, "Call landlord", status = ItemStatus.DONE, completedAt = 1_700_000_000_000)
        )
        val md = ProjectHub.render(p, items, listOf("Contract"), LocalDate.of(2026, 12, 19), Locale.ENGLISH)
        assertTrue(md, md.contains("- [ ] Van 📍 Depot 📅 2026-12-20 ⏰ 09:00 ^A-aaaa01"))
        assertTrue(md, md.contains("### Packing\n- [ ] Tape ^D-aaaa02"))
        assertTrue(md, md.contains("## Done\n- [x] Call landlord"))
        assertTrue(md, md.contains("- [[Contract]]"))
        assertEquals("A-aaaa01", ProjectHub.itemIdOfLine("- [ ] Van 📅 2026-12-20 ^A-aaaa01"))
    }

    @Test fun promptListsIds() {
        val p = Project("p1", "Home")
        val s = ProjectPrompt.build(p, listOf(ProjectItem("T-aaaa03", "p1", ItemKind.TASK, "Call")), emptyList(),
            LocalDate.of(2026, 12, 19), LocalTime.of(14, 5))
        assertTrue(s.contains("T-aaaa03 task: Call"))
        assertTrue(s.contains("Saturday 2026-12-19, 14:05"))
    }
}
