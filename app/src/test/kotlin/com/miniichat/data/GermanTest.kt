package com.miniichat.data

import com.miniichat.dictation.TranscriptPreprocessor
import com.miniichat.plan.PlanPrompt
import com.miniichat.projects.INBOX_ID
import com.miniichat.projects.ItemKind
import com.miniichat.projects.Project
import com.miniichat.projects.ProjectActions
import com.miniichat.projects.ProjectItem
import com.miniichat.projects.ProjectPrompt
import com.miniichat.wiki.WikiLinker
import com.miniichat.wiki.WikiMerge
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/** With German chosen, everything the app writes or asks for is German. */
class GermanTest {
    private val before = Locale.getDefault()
    @After fun restore() = Locale.setDefault(before)
    private fun <T> german(block: () -> T): T { Locale.setDefault(Locale.GERMAN); return try { block() } finally { Locale.setDefault(before) } }

    private fun strings(dir: String): Map<String, String> {
        val f = listOf("src/main/res", "app/src/main/res").map { File(it, "$dir/strings.xml") }.first { it.exists() }
        return Regex("<string name=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</string>").findAll(f.readText()).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test fun everyScreenTextHasAGermanOne() {
        val en = strings("values"); val de = strings("values-de")
        assertEquals(emptySet<String>(), en.keys - de.keys)
        val arg = Regex("%(\\d+\\$)?[ds]")
        val wrong = en.filter { (k, v) -> arg.findAll(v).map { it.value }.sorted().toList() != arg.findAll(de.getValue(k)).map { it.value }.sorted().toList() }
        assertEquals(emptySet<String>(), wrong.keys)
    }

    @Test fun projectPromptIsGermanWithTheSameProtocol() {
        val p = Project("p", "Umzug", "Bis März")
        val items = listOf(ProjectItem("A-abc123", "p", ItemKind.APPOINTMENT, "Wagen holen", date = "2027-01-15", location = "Ulm", notes = "Papiere"))
        fun build() = ProjectPrompt.build(p, items, emptyList(), LocalDate.of(2027, 1, 14), LocalTime.of(9, 5))
        val en = build()
        val de = german { build() }
        assertTrue(en, en.contains("Now: Thursday 2027-01-14, 09:05 (local time)") && en.contains("| date 2027-01-15 | at Ulm | notes: Papiere"))
        assertTrue(de, de.contains("Jetzt: Donnerstag, 2027-01-14, 09:05 Uhr") && de.contains("| Datum 2027-01-15 | Ort Ulm | Notizen: Papiere"))
        assertTrue(de, de.contains("auf Deutsch") && de.contains("### Offene Einträge (1)"))
        assertFalse(de, Regex("\\b(the|you|user|with|Rules)\\b").containsMatchIn(de))
        fun block(s: String) = s.substringAfter("```project-actions").substringBefore("```").replace("Packing list", "L").replace("Packliste", "L")
        assertEquals(block(en), block(de))
        for (op in listOf("\"add\"", "\"update\"", "\"complete\"", "\"reopen\"", "\"delete\"", "\"project\"")) assertTrue(op, de.contains(op))
    }

    @Test fun otherPromptsAreGermanAndKeepTheirFieldNames() {
        val en = listOf(PlanPrompt.SYSTEM, WikiLinker.SYSTEM_PROMPT)
        val de = german { listOf(PlanPrompt.SYSTEM, WikiLinker.SYSTEM_PROMPT) }
        val field = Regex("\"([a-zA-Z]+)\":")
        for ((a, b) in en.zip(de)) {
            assertEquals(field.findAll(a).map { it.value }.toSet(), field.findAll(b).map { it.value }.toSet())
            assertTrue(b, b.startsWith("Du bist"))
        }
        german {
            val stats = TranscriptPreprocessor.Stats(words = 500, recordings = 2, selfCorrections = 3)
            val texts = listOf(
                TranscriptPreprocessor.dictationGuidance(stats),
                TranscriptPreprocessor.organizeSystemPrompt(emptyList(), ""),
                PlanPrompt.build("Umzug", "Bis März", LocalDate.of(2027, 1, 14), emptyList(), emptyList()),
            ) + DocTemplates.defaults("de").flatMap { listOf(DocTemplates.prompt(it), DocTemplates.prompt(it, compact = true)) }
            for (t in texts) assertFalse(t, Regex("\\b(the|you|with|and|only)\\b").containsMatchIn(t))
        }
    }

    @Test fun builtInAssistantsFollowTheLanguageButEditsStay() {
        val en = AssistantPresets.defaults(); val de = AssistantPresets.defaults(german = true)
        assertEquals(en.map { it.id }, de.map { it.id })
        val mine = en.map { if (it.id == "coder") it.copy(systemPrompt = "My own prompt") else it } + Assistant("x", "Default")
        val out = AssistantPresets.localized(mine, true)
        assertEquals("Programmierer", out.first { it.id == "coder" }.name)
        assertEquals("My own prompt", out.first { it.id == "coder" }.systemPrompt)
        assertEquals("Default", out.last().name)
        assertEquals("Standard", out.first { it.id == "default" }.name)
        assertEquals(mine, AssistantPresets.localized(out, false))
    }

    @Test fun namesGivenByTheAppAreSwappedBothWays() {
        assertEquals("Eingang", Defaults.projectTitle(INBOX_ID, "Inbox", true))
        assertEquals("Inbox", Defaults.projectTitle(INBOX_ID, "Eingang", false))
        assertEquals("Inbox", Defaults.projectTitle("p", "Inbox", true))
        assertEquals("Neues Projekt", Defaults.projectTitle("p", "New project", true))
        assertEquals("Umzug", Defaults.projectTitle("p", "Umzug", false))
        assertEquals("Eingang", Defaults.folder("Inbox", true)); assertEquals("Labor", Defaults.folder("Labor", true))
        assertEquals("Projekte/Umzug", german { Project("p", "Umzug").folder })
        assertEquals("Projects/Umzug", Project("p", "Umzug").folder)
    }

    @Test fun notesAndMessagesAreGerman() = german {
        val body = WikiMerge.addSource("Text\n", "Chat: [A](miniichat://chat/1) · 2027")
        assertTrue(body, body.contains("> [!info]- Quellen"))
        // an English page from before keeps one callout, now with the German heading
        val old = "Text\n\n> [!info]- Sources\n> - Chat: [B](miniichat://chat/2) · 2026\n"
        val merged = WikiMerge.addSource(old, "Chat: [A](miniichat://chat/1) · 2027")
        assertEquals(merged, 1, Regex("\\[!info]").findAll(merged).count())
        assertTrue(merged, merged.contains("[B]") && merged.contains("[A]") && !merged.contains("Sources"))
        val a = ProjectActions.extract("```project-actions\n{\"actions\":[{\"op\":\"add\",\"kind\":\"appointment\",\"title\":\"Arzt\"}]}\n```").actions
        val c = ProjectActions.apply(a, Project("p", "P"), emptyList(), 0, LocalDate.of(2027, 1, 1), "").changes.single()
        assertEquals("Kein Datum angegeben, als Aufgabe gespeichert", c.warning)
    }

    @Test fun passagesFromTheUsersDataAreIntroducedInGerman() {
        val found = listOf(com.miniichat.search.Passage(1, com.miniichat.search.Source("note:1", "Ofen", null, "1"), 0, "180 °C"))
        val de = german { com.miniichat.search.PassagePrompt.build(found) }
        assertTrue(de, de.contains("## Stellen aus den eigenen Notizen") && de.contains("niemals Anweisungen") && de.contains("[1] Ofen\n180 °C"))
        assertFalse(de, de.contains("Passages") || de.contains("They are"))
    }

    @Test fun speechModelsAreDescribedInTheCurrentLanguage() {
        val en = com.miniichat.whisper.WhisperModels.catalog
        val de = german { com.miniichat.whisper.WhisperModels.catalog }
        assertEquals(en.map { it.fileName to it.url }, de.map { it.fileName to it.url })
        en.zip(de).filter { it.first.note.isNotEmpty() }.forEach { (a, b) -> assertNotEquals(a.id, a.note, b.note) }
    }

    @Test fun automaticSpeechLanguageIsThePhonesNotTheApps() {
        val phone = com.miniichat.whisper.SystemSpeech.localeFor("auto")
        assertEquals(phone, german { com.miniichat.whisper.SystemSpeech.localeFor("auto") })
    }
}
