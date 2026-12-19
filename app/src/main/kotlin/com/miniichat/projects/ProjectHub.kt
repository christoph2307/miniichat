package com.miniichat.projects

import java.time.LocalDate
import java.util.Locale

/**
 * The single per-project Markdown page. It is GENERATED from the items on every change and
 * never edited by hand or by the model, so it cannot drift. Items use the Obsidian Tasks
 * syntax (`- [ ] title 📅 2026-12-12 ⏰ 09:00 ^A-k3f9a2`) so the page also works in Obsidian;
 * the trailing block id lets a tick in the app find the item again.
 */
object ProjectHub {

    /** Frontmatter flags of the hub note (in [com.miniichat.wiki.WikiNote.extra]). */
    const val TYPE_KEY = "type"
    const val TYPE_PROJECT = "project"
    const val GENERATED_KEY = "generated"
    const val PROJECT_KEY = "project"

    private val BLOCK_ID = Regex("\\s\\^([TAD]-[a-z0-9]{4,12})\\s*$")

    /** The item id at the end of a hub line, if any. */
    fun itemIdOfLine(line: String): String? = BLOCK_ID.find(line)?.groupValues?.get(1)

    private class L(de: Boolean) {
        val info = if (de) "Diese Seite wird aus den Einträgen des Projekts erzeugt. Ändern: im Projekt-Chat sagen oder in der Projektansicht antippen."
                   else "This page is generated from the project's items. To change it, say so in the project chat or tap the item in the project view."
        val stillOpen = if (de) "Noch offen" else "Still open"
        val appointments = if (de) "Termine" else "Appointments"
        val tasks = if (de) "Aufgaben" else "Tasks"
        val todos = if (de) "To-do-Listen" else "To-do lists"
        val defaultList = if (de) "Liste" else "List"
        val done = if (de) "Erledigt" else "Done"
        val notes = if (de) "Notizen" else "Notes"
        val nothing = if (de) "Noch nichts eingetragen." else "Nothing here yet."
    }

    private fun line(i: ProjectItem): String = buildString {
        append(if (i.isOpen) "- [ ] " else "- [x] ")
        append(i.title.replace("\n", " "))
        if (i.kind == ItemKind.APPOINTMENT && i.location.isNotBlank()) append(" 📍 ").append(i.location)
        if (i.repeat != Repeat.NONE) append(" 🔁 every ").append(
            when (i.repeat) { Repeat.DAILY -> "day"; Repeat.WEEKLY -> "week"; Repeat.MONTHLY -> "month"; else -> "year" })
        i.date?.let { append(" 📅 ").append(it) }
        i.time?.let { append(" ⏰ ").append(it) }
        i.endTime?.let { append("–").append(it) }
        if (!i.isOpen) i.completedAt?.let {
            append(" ✅ ").append(java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate())
        }
        append(" ^").append(i.id)
    }

    /**
     * Body of the hub note (without frontmatter).
     * @param noteTitles titles of the project's knowledge notes (linked as [[Title]])
     */
    fun render(project: Project, items: List<ProjectItem>, noteTitles: List<String>, today: LocalDate, locale: Locale = Locale.getDefault()): String {
        val l = L(locale.language == "de")
        val open = items.filter { it.isOpen }.sortedBy { it.sortKey }
        val sb = StringBuilder()
        sb.append("# ").append(project.icon).append(' ').append(project.title).append("\n\n")
        sb.append("> [!info] ").append(l.info).append("\n\n")
        if (project.description.isNotBlank()) sb.append(project.description.trim()).append("\n\n")

        val stillOpen = open.filter { it.kind != ItemKind.APPOINTMENT && it.localDate?.isBefore(today) == true }
        if (stillOpen.isNotEmpty()) {
            sb.append("## ").append(l.stillOpen).append('\n')
            stillOpen.forEach { sb.append(line(it)).append('\n') }
            sb.append('\n')
        }
        val appts = open.filter { it.kind == ItemKind.APPOINTMENT }
        if (appts.isNotEmpty()) {
            sb.append("## ").append(l.appointments).append('\n')
            appts.forEach { sb.append(line(it)).append('\n') }
            sb.append('\n')
        }
        val tasks = open.filter { it.kind == ItemKind.TASK && it !in stillOpen }
        if (tasks.isNotEmpty()) {
            sb.append("## ").append(l.tasks).append('\n')
            tasks.forEach { sb.append(line(it)).append('\n') }
            sb.append('\n')
        }
        val todos = items.filter { it.kind == ItemKind.TODO && it !in stillOpen }
        val lists = todos.groupBy { it.list.ifBlank { l.defaultList } }
        val openLists = lists.filter { (_, v) -> v.any { it.isOpen } }
        if (openLists.isNotEmpty()) {
            sb.append("## ").append(l.todos).append('\n')
            for ((name, entries) in openLists.toSortedMap(String.CASE_INSENSITIVE_ORDER)) {
                sb.append("### ").append(name).append('\n')
                // open first, then ticked ones of the same list (a shopping list keeps its context)
                (entries.filter { it.isOpen }.sortedBy { it.created } + entries.filter { !it.isOpen }.sortedBy { it.completedAt ?: 0 })
                    .forEach { sb.append(line(it)).append('\n') }
                sb.append('\n')
            }
        }
        val done = items.filter { !it.isOpen && !(it.kind == ItemKind.TODO && openLists.containsKey(it.list.ifBlank { l.defaultList })) }
            .sortedByDescending { it.completedAt ?: it.updated }.take(20)
        if (done.isNotEmpty()) {
            sb.append("## ").append(l.done).append('\n')
            done.forEach { sb.append(line(it)).append('\n') }
            sb.append('\n')
        }
        if (open.isEmpty() && done.isEmpty()) sb.append("_").append(l.nothing).append("_\n\n")
        if (noteTitles.isNotEmpty()) {
            sb.append("## ").append(l.notes).append('\n')
            noteTitles.sortedWith(String.CASE_INSENSITIVE_ORDER).forEach { sb.append("- [[").append(it).append("]]\n") }
            sb.append('\n')
        }
        return sb.toString().trimEnd() + "\n"
    }
}
