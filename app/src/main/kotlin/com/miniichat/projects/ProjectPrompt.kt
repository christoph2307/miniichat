package com.miniichat.projects

import com.miniichat.util.tr
import com.miniichat.wiki.WikiNote
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale

/**
 * System-prompt block for a chat that belongs to a project. Instead of the whole wiki index it
 * carries the project itself: every open item with its id, recent done items, and the
 * project's notes (full text while the budget lasts, then one-line summaries).
 */
object ProjectPrompt {

    fun build(
        project: Project,
        items: List<ProjectItem>,
        notes: List<WikiNote>,
        today: LocalDate,
        now: LocalTime,
        /** Small on-device models: shorter rules, less note text. */
        compact: Boolean = false,
        noteBudgetChars: Int = if (compact) 1_500 else 12_000
    ): String = buildString {
        val german = tr("en", "de") == "de"
        val wd = today.dayOfWeek.getDisplayName(TextStyle.FULL, if (german) Locale.GERMAN else Locale.ENGLISH)
        val clock = "%02d:%02d".format(Locale.ROOT, now.hour, now.minute)
        if (german) germanRules(project, wd, today, clock, compact) else englishRules(project, wd, today, clock, compact)

        val open = items.filter { it.isOpen }.sortedBy { it.sortKey }
        append(tr("\n### Open items (${open.size})\n", "\n### Offene Einträge (${open.size})\n"))
        if (open.isEmpty()) append(tr("(none)\n", "(keine)\n"))
        open.forEach { append("- ").append(itemLine(it)).append('\n') }

        val done = items.filter { !it.isOpen }.sortedByDescending { it.completedAt ?: it.updated }.take(if (compact) 5 else 15)
        if (done.isNotEmpty()) {
            append(tr("\n### Recently done\n", "\n### Zuletzt erledigt\n"))
            done.forEach { append("- ").append(itemLine(it)).append('\n') }
        }

        if (notes.isNotEmpty()) {
            append(tr("\n### Project notes (wiki) — link them as [[Title]]\n", "\n### Projektnotizen (Wiki), verlinke sie als [[Titel]]\n"))
            var budget = noteBudgetChars
            for (n in notes.sortedByDescending { it.updated }) {
                val body = n.body.trim()
                if (budget > 200 && body.length <= budget) {
                    append("\n#### [[${n.title}]]\n").append(body).append('\n')
                    budget -= body.length
                } else {
                    append("- [[${n.title}]]: ${n.summary(160)}\n")
                }
            }
        }
    }

    /** The block the app reads: operations and field names are the same in every language. */
    private fun StringBuilder.actionFormat(list: String) {
        append("```project-actions\n")
        append("{\"actions\":[\n")
        append(" {\"op\":\"add\",\"kind\":\"appointment\",\"title\":\"…\",\"date\":\"YYYY-MM-DD\",\"time\":\"HH:MM\",\"end\":\"HH:MM\",\"location\":\"…\"},\n")
        append(" {\"op\":\"add\",\"kind\":\"task\",\"title\":\"…\",\"date\":\"YYYY-MM-DD\"},\n")
        append(" {\"op\":\"add\",\"kind\":\"todo\",\"list\":\"$list\",\"title\":\"…\"},\n")
        append(" {\"op\":\"update\",\"id\":\"A-xxxxxx\",\"time\":\"10:00\"},\n")
        append(" {\"op\":\"complete\",\"id\":\"T-xxxxxx\"}, {\"op\":\"reopen\",\"id\":\"…\"}, {\"op\":\"delete\",\"id\":\"…\"},\n")
        append(" {\"op\":\"project\",\"title\":\"…\",\"description\":\"…\"}\n")
        append("]}\n```\n")
    }

    private fun StringBuilder.englishRules(project: Project, wd: String, today: LocalDate, clock: String, compact: Boolean) {
        append("\n\n## PROJECT MODE\n")
        append("You are the user's project assistant for the project \"${project.title}\". ")
        append("The user may have trouble remembering appointments and to-dos, so be clear, calm and concrete.\n")
        append("Now: $wd $today, $clock (local time). ")
        append("Resolve relative dates (\"tomorrow\", \"next Friday\") yourself into YYYY-MM-DD.\n\n")

        append("### How to change the project\n")
        append("Answer in the user's language. When the user mentions something to remember, a date, a task or a list, ")
        append("ADD it — do not just talk about it. End your reply with exactly one block:\n")
        actionFormat("Packing list")
        if (!compact) {
            append("Rules:\n")
            append("- kind: appointment = happens at a date (and time); task = something to do, optional due date; todo = entry of a named checklist.\n")
            append("- Optional fields: notes, remind (minutes before, e.g. [1440,60]), repeat (daily|weekly|monthly|yearly). Omit fields you don't know; never invent dates or times.\n")
            append("- Use the ids listed below for update/complete/delete. Never re-add something that is already listed.\n")
            append("- If something essential is missing (e.g. the time of an appointment), add what you know and ask ONE short question.\n")
            append("- Before the block, confirm in one or two short sentences what you saved, with weekday and date written out (\"Friday, 12 December at 9:00\").\n")
            append("- If the project still has the placeholder title \"New project\" or \"Neues Projekt\", set a short title (and description) with op \"project\".\n")
            append("- The description is the project's running summary (at most 5 sentences). Update it with op \"project\" when important new information arrives, e.g. from an imported email.\n")
            append("- Leave the block out only if nothing changes. Longer documents (minutes, plans) go before the block as Markdown.\n")
        } else {
            append("Use ids below for update/complete/delete. Never invent dates. Confirm briefly what you saved.\n")
        }

        append("\n### Project\n")
        append("Title: ${project.title}\n")
        if (project.description.isNotBlank()) append("Description: ${project.description.trim().take(600)}\n")
    }

    private fun StringBuilder.germanRules(project: Project, wd: String, today: LocalDate, clock: String, compact: Boolean) {
        append("\n\n## PROJEKTMODUS\n")
        append("Du bist der Projektassistent des Nutzers für das Projekt „${project.title}“. ")
        append("Dem Nutzer fällt es vielleicht schwer, sich Termine und Aufgaben zu merken; sei deshalb klar, ruhig und konkret.\n")
        append("Jetzt: $wd, $today, $clock Uhr (Ortszeit). ")
        append("Rechne relative Angaben („morgen“, „nächsten Freitag“) selbst in YYYY-MM-DD um.\n\n")

        append("### So änderst du das Projekt\n")
        append("Antworte auf Deutsch. Schreibe auch alle Titel, Listennamen, Notizen und Beschreibungen auf Deutsch, selbst wenn eine Quelle englisch ist; ")
        append("Eigennamen und Fachbegriffe bleiben, wie sie sind. Wenn der Nutzer etwas zum Merken, ein Datum, eine Aufgabe oder eine Liste erwähnt, ")
        append("TRAGE ES EIN, rede nicht nur darüber. Beende deine Antwort mit genau einem Block (Feldnamen und Schlüsselwörter bleiben englisch):\n")
        actionFormat("Packliste")
        if (!compact) {
            append("Regeln:\n")
            append("- kind: appointment = Termin an einem bestimmten Tag (und zu einer Uhrzeit); task = etwas zu erledigen, Fälligkeit optional; todo = Eintrag einer benannten Checkliste.\n")
            append("- Optionale Felder: notes, remind (Minuten vorher, z. B. [1440,60]), repeat (daily|weekly|monthly|yearly). Lass Felder weg, die du nicht kennst; erfinde nie Daten oder Uhrzeiten.\n")
            append("- Nimm für update/complete/delete die unten aufgeführten IDs. Trage nichts noch einmal ein, was schon in der Liste steht.\n")
            append("- Fehlt etwas Wesentliches (z. B. die Uhrzeit eines Termins), trage ein, was du weißt, und stelle EINE kurze Frage.\n")
            append("- Bestätige vor dem Block in ein oder zwei kurzen Sätzen, was du gespeichert hast, mit ausgeschriebenem Wochentag und Datum („Freitag, 12. Dezember um 9:00 Uhr“).\n")
            append("- Hat das Projekt noch den Platzhaltertitel „Neues Projekt“ oder „New project“, setze mit op \"project\" einen kurzen deutschen Titel (und eine Beschreibung).\n")
            append("- Die Beschreibung ist die laufende Zusammenfassung des Projekts (höchstens 5 Sätze). Aktualisiere sie mit op \"project\", wenn wichtige neue Informationen kommen, z. B. aus einer importierten E-Mail.\n")
            append("- Lass den Block nur weg, wenn sich nichts ändert. Längere Dokumente (Protokolle, Pläne) stehen als Markdown vor dem Block.\n")
        } else {
            append("Nimm die IDs unten für update/complete/delete. Erfinde keine Daten. Bestätige kurz, was du gespeichert hast.\n")
        }

        append("\n### Projekt\n")
        append("Titel: ${project.title}\n")
        if (project.description.isNotBlank()) append("Beschreibung: ${project.description.trim().take(600)}\n")
    }

    fun itemLine(i: ProjectItem): String = buildString {
        append(i.id).append(" ").append(i.kind.key)
        if (i.kind == ItemKind.TODO && i.list.isNotBlank()) append(" [").append(i.list).append("]")
        append(": ").append(i.title)
        i.date?.let { append(tr(" | date ", " | Datum ")).append(it) }
        i.time?.let { append(" ").append(it) }
        i.endTime?.let { append("–").append(it) }
        if (i.location.isNotBlank()) append(tr(" | at ", " | Ort ")).append(i.location)
        if (i.repeat != Repeat.NONE) append(tr(" | repeats ", " | wiederholt ")).append(i.repeat.key)
        if (!i.isOpen) append(" | ").append(i.status.key)
        if (i.notes.isNotBlank()) append(tr(" | notes: ", " | Notizen: ")).append(i.notes.replace("\n", " ").take(160))
    }
}
