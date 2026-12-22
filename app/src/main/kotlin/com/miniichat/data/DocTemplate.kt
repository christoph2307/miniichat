package com.miniichat.data

import com.miniichat.util.tr
import kotlinx.serialization.Serializable

/**
 * A document template: the target structure the model has to fill. Selected per chat
 * (top bar chip / start screen); its skeleton and rules are appended to the system prompt.
 */
@Serializable
data class DocTemplate(
    val id: String,
    val name: String,
    val icon: String = "📄",
    /** One line shown in pickers. */
    val description: String = "",
    /** Default wiki folder for documents made with this template. */
    val folder: String = "",
    val tags: List<String> = emptyList(),
    /** Markdown skeleton: headings (and tables / task lists) in the required order. */
    val structure: String = "",
    /** Extra rules for this kind of document. */
    val instructions: String = "",
    val builtIn: Boolean = false,
    /** "de" / "en": the document is written in this language. Blank = language of the input. */
    val language: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

object DocTemplates {
    const val NONE = ""

    val LANGUAGES = listOf("de", "en")

    /** "auto" → app language ("de"/"en"), else the system language; German or English. */
    fun resolveLanguage(setting: String, appLanguage: String): String {
        if (setting in LANGUAGES) return setting
        if (appLanguage in LANGUAGES) return appLanguage
        return if (java.util.Locale.getDefault().language == "de") "de" else "en"
    }

    /** Built-in templates in [language] ("de" or "en"). */
    fun defaults(language: String = "en"): List<DocTemplate> =
        if (language == "de") germanDefaults() else englishDefaults()

    private fun englishDefaults(): List<DocTemplate> = listOf(
        DocTemplate(
            id = "project_status",
            name = "Project status",
            icon = "📊",
            description = "Where the project stands: progress, risks, next steps",
            folder = "Projects",
            tags = listOf("project", "status"),
            builtIn = true,
            language = "en",
            structure = """
                # <Project name> — Status <date>

                ## Summary
                <2–4 sentences: overall state, most important change since the last update>

                **Status:** 🟢 on track | 🟡 at risk | 🔴 blocked — <one-line reason>

                ## Goals & scope

                ## Progress since last update
                - …

                ## Milestones
                | Milestone | Due | Status |
                |---|---|---|

                ## Risks & issues
                | Risk / issue | Impact | Mitigation | Owner |
                |---|---|---|---|

                ## Decisions

                ## Next steps
                - [ ] <task> — <owner>, <due>

                ## Open questions
            """.trimIndent(),
            instructions = "Pick exactly one status light and justify it. Put every concrete to-do into Next steps as a " +
                "task with owner and due date when they were mentioned. Keep the summary readable for a manager."
        ),
        DocTemplate(
            id = "meeting_prep",
            name = "Meeting preparation",
            icon = "🗓️",
            description = "Agenda, goals, questions and materials before a meeting",
            folder = "Meetings",
            tags = listOf("meeting", "preparation"),
            builtIn = true,
            language = "en",
            structure = """
                # Preparation: <meeting title>

                | | |
                |---|---|
                | Date / time | |
                | Location / link | |
                | Participants | |

                ## Goal of the meeting
                <what must be true after the meeting>

                ## Agenda
                | # | Topic | Time | Lead |
                |---|---|---|---|

                ## Background & context

                ## Points to raise / questions
                ### <agenda topic>
                - …

                ## Decisions needed

                ## To prepare / bring
                - [ ] …

                ## Sensitive topics & risks
            """.trimIndent(),
            instructions = "Group the points to raise under the agenda topic they belong to. " +
                "Phrase questions as questions. Suggest realistic time slots only if a total duration was given."
        ),
        DocTemplate(
            id = "meeting_minutes",
            name = "Meeting minutes",
            icon = "📝",
            description = "Who, what was discussed, decisions and action items",
            folder = "Meetings",
            tags = listOf("meeting", "minutes"),
            builtIn = true,
            language = "en",
            structure = """
                # Minutes: <meeting title> — <date>

                | | |
                |---|---|
                | Date / time | |
                | Participants | |
                | Absent | |
                | Minutes by | |

                ## Agenda

                ## Discussion
                ### <topic>
                <summary of what was said, who said it when it matters>

                ## Decisions
                - …

                ## Action items
                | Task | Owner | Due |
                |---|---|---|

                ## Open issues

                ## Next meeting
            """.trimIndent(),
            instructions = "Dictated minutes are often recorded out of order: collect everything said about one topic under " +
                "that topic. A decision is only what was actually agreed; proposals go to Discussion or Open issues. " +
                "Every action item needs a task, an owner and a due date (write [?] if missing)."
        ),
        DocTemplate(
            id = "experiment_summary",
            name = "Experiment summary",
            icon = "🧪",
            description = "Aim, setup, procedure, results and conclusions of an experiment",
            folder = "Experiments",
            tags = listOf("experiment"),
            builtIn = true,
            language = "en",
            structure = """
                # <Experiment title> — <date>

                ## Objective / hypothesis

                ## Materials & setup
                - …

                ## Procedure
                1. …

                ## Observations

                ## Results
                | Sample / condition | Measurement | Value | Unit |
                |---|---|---|---|

                ## Analysis

                ## Deviations & issues

                ## Conclusion

                ## Next steps
                - [ ] …
            """.trimIndent(),
            instructions = "Write the procedure in the order it was performed, not the order it was dictated. " +
                "Copy numbers and units exactly as stated; never invent values. Mark uncertain terms with [?]. " +
                "Describe photos factually (setups, gels, plots, instrument screens)."
        )
    )

    private fun germanDefaults(): List<DocTemplate> = listOf(
        DocTemplate(
            id = "project_status",
            name = "Projektstatus",
            icon = "📊",
            description = "Stand des Projekts: Fortschritt, Risiken, nächste Schritte",
            folder = "Projekte",
            tags = listOf("projekt", "status"),
            builtIn = true,
            language = "de",
            structure = """
                # <Projektname> — Status <Datum>

                ## Zusammenfassung
                <2–4 Sätze: Gesamtstand, wichtigste Änderung seit dem letzten Update>

                **Status:** 🟢 im Plan | 🟡 gefährdet | 🔴 blockiert — <Begründung in einer Zeile>

                ## Ziele & Umfang

                ## Fortschritt seit dem letzten Update
                - …

                ## Meilensteine
                | Meilenstein | Fällig | Status |
                |---|---|---|

                ## Risiken & Probleme
                | Risiko / Problem | Auswirkung | Maßnahme | Verantwortlich |
                |---|---|---|---|

                ## Entscheidungen

                ## Nächste Schritte
                - [ ] <Aufgabe> — <Verantwortlich>, <Termin>

                ## Offene Fragen
            """.trimIndent(),
            instructions = "Wähle genau eine Statusampel und begründe sie. Jede konkrete Aufgabe kommt als Aufgabe unter " +
                "Nächste Schritte, mit Verantwortlichem und Termin, wenn sie genannt wurden. Die Zusammenfassung muss " +
                "für eine Führungskraft verständlich sein."
        ),
        DocTemplate(
            id = "meeting_prep",
            name = "Meeting-Vorbereitung",
            icon = "🗓️",
            description = "Agenda, Ziele, Fragen und Unterlagen vor einem Meeting",
            folder = "Meetings",
            tags = listOf("meeting", "vorbereitung"),
            builtIn = true,
            language = "de",
            structure = """
                # Vorbereitung: <Meeting-Titel>

                | | |
                |---|---|
                | Datum / Uhrzeit | |
                | Ort / Link | |
                | Teilnehmende | |

                ## Ziel des Meetings
                <was nach dem Meeting feststehen muss>

                ## Agenda
                | # | Thema | Zeit | Leitung |
                |---|---|---|---|

                ## Hintergrund & Kontext

                ## Punkte / Fragen
                ### <Agendapunkt>
                - …

                ## Nötige Entscheidungen

                ## Vorzubereiten / mitzubringen
                - [ ] …

                ## Heikle Themen & Risiken
            """.trimIndent(),
            instructions = "Ordne jeden Punkt dem Agendapunkt zu, zu dem er gehört. Formuliere Fragen als Fragen. " +
                "Schlage Zeitfenster nur vor, wenn eine Gesamtdauer genannt wurde."
        ),
        DocTemplate(
            id = "meeting_minutes",
            name = "Meeting-Protokoll",
            icon = "📝",
            description = "Wer, was besprochen wurde, Entscheidungen und Aufgaben",
            folder = "Meetings",
            tags = listOf("meeting", "protokoll"),
            builtIn = true,
            language = "de",
            structure = """
                # Protokoll: <Meeting-Titel> — <Datum>

                | | |
                |---|---|
                | Datum / Uhrzeit | |
                | Teilnehmende | |
                | Abwesend | |
                | Protokoll | |

                ## Agenda

                ## Besprechung
                ### <Thema>
                <Zusammenfassung des Gesagten; wer es gesagt hat, wenn es wichtig ist>

                ## Entscheidungen
                - …

                ## Aufgaben
                | Aufgabe | Verantwortlich | Termin |
                |---|---|---|

                ## Offene Punkte

                ## Nächstes Meeting
            """.trimIndent(),
            instructions = "Diktierte Protokolle sind oft ungeordnet: fasse alles zu einem Thema unter diesem Thema zusammen. " +
                "Eine Entscheidung ist nur, was wirklich beschlossen wurde; Vorschläge gehören zu Besprechung oder " +
                "Offene Punkte. Jede Aufgabe braucht Aufgabe, Verantwortlichen und Termin (fehlt etwas: [?])."
        ),
        DocTemplate(
            id = "experiment_summary",
            name = "Versuchszusammenfassung",
            icon = "🧪",
            description = "Ziel, Aufbau, Durchführung, Ergebnisse und Fazit eines Versuchs",
            folder = "Versuche",
            tags = listOf("versuch"),
            builtIn = true,
            language = "de",
            structure = """
                # <Versuchstitel> — <Datum>

                ## Ziel / Hypothese

                ## Material & Aufbau
                - …

                ## Durchführung
                1. …

                ## Beobachtungen

                ## Ergebnisse
                | Probe / Bedingung | Messgröße | Wert | Einheit |
                |---|---|---|---|

                ## Auswertung

                ## Abweichungen & Probleme

                ## Fazit

                ## Nächste Schritte
                - [ ] …
            """.trimIndent(),
            instructions = "Beschreibe die Durchführung in der Reihenfolge, in der sie stattfand, nicht in der Reihenfolge " +
                "des Diktats. Übernimm Zahlen und Einheiten exakt; erfinde nie Werte. Markiere unsichere Begriffe mit [?]. " +
                "Beschreibe Fotos sachlich (Aufbauten, Gele, Diagramme, Gerätebildschirme)."
        )
    )

    /**
     * Instruction block appended to the system prompt. Kept compact so small on-device
     * models can follow it too.
     */
    fun prompt(t: DocTemplate, compact: Boolean = false): String = buildString {
        val lang = when (t.language) { "de" -> "German (Deutsch)"; "en" -> "English"; else -> null }
        if (tr("en", "de") == "de") { germanPrompt(t, compact); return@buildString }
        append("\n\n---\nOUTPUT TEMPLATE: ").append(t.name).append('\n')
        if (compact) {
            // short version for small on-device models
            append("Fill this Markdown template with the user's input. Keep its sections and order. ")
            append("Use only facts from the input; write \"—\" for empty sections and [?] for unclear items. ")
            append(if (lang != null) "Write in $lang.\n" else "Write in the language of the input.\n")
        } else {
            append("Write the result as ONE Markdown document that follows this template: same sections, same order. ")
            append("Fill each section only with information from the user's input (text, dictation, photos). ")
            append("If a section has no information write \"—\"; mark uncertain items with [?]; never invent facts, names, dates or numbers. ")
            if (lang != null) append("Write the whole document in $lang and keep the template's headings, even if the input is in another language. ")
            else append("Write in the language of the user's input and translate the headings into that language. ")
            append("Replace the <placeholders>; drop table rows that would stay empty.\n")
        }
        if (t.instructions.isNotBlank()) append(t.instructions.trim()).append('\n')
        if (t.folder.isNotBlank() || t.tags.isNotEmpty()) {
            append("Wiki frontmatter defaults: ")
            if (t.folder.isNotBlank()) append("folder: ").append(t.folder).append("  ")
            if (t.tags.isNotEmpty()) append("tags: [").append(t.tags.joinToString(", ")).append(']')
            append('\n')
        }
        append("<template>\n").append(t.structure.trim()).append("\n</template>\n")
    }

    private fun StringBuilder.germanPrompt(t: DocTemplate, compact: Boolean) {
        val lang = if (t.language == "en") "Englisch" else "Deutsch"
        append("\n\n---\nAUSGABEVORLAGE: ").append(t.name).append('\n')
        if (compact) {
            append("Fülle diese Markdown-Vorlage mit den Angaben des Nutzers. Behalte Abschnitte und Reihenfolge bei. ")
            append("Nimm nur Fakten aus der Eingabe; schreibe „—“ in leere Abschnitte und [?] bei Unklarem. Schreibe auf $lang.\n")
        } else {
            append("Schreibe das Ergebnis als EIN Markdown-Dokument nach dieser Vorlage: gleiche Abschnitte, gleiche Reihenfolge. ")
            append("Fülle jeden Abschnitt nur mit Angaben aus der Eingabe des Nutzers (Text, Diktat, Fotos). ")
            append("Gibt es zu einem Abschnitt nichts, schreibe „—“; markiere Unsicheres mit [?]; erfinde nie Fakten, Namen, Daten oder Zahlen. ")
            append("Schreibe das ganze Dokument auf $lang, auch wenn die Eingabe in einer anderen Sprache ist")
            append(if (t.language.isBlank()) ", und übersetze die Überschriften ins Deutsche. " else ", und behalte die Überschriften der Vorlage. ")
            append("Ersetze die <Platzhalter>; lass Tabellenzeilen weg, die leer bleiben würden.\n")
        }
        if (t.instructions.isNotBlank()) append(t.instructions.trim()).append('\n')
        if (t.folder.isNotBlank() || t.tags.isNotEmpty()) {
            append("Vorgaben für das Wiki-Frontmatter: ")
            if (t.folder.isNotBlank()) append("folder: ").append(t.folder).append("  ")
            if (t.tags.isNotEmpty()) append("tags: [").append(t.tags.joinToString(", ")).append(']')
            append('\n')
        }
        append("<template>\n").append(t.structure.trim()).append("\n</template>\n")
    }
}
