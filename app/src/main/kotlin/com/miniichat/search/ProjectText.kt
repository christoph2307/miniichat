package com.miniichat.search

import com.miniichat.projects.ItemKind
import com.miniichat.projects.ItemStatus
import com.miniichat.projects.Project
import com.miniichat.projects.ProjectItem
import com.miniichat.projects.Repeat

/** Tasks, appointments, to-dos and project descriptions as text. Labels in both languages: words are compared as well. */
object ProjectText {
    fun of(i: ProjectItem, project: Project?): String = buildString {
        append(when (i.kind) { ItemKind.TASK -> "Task / Aufgabe"; ItemKind.APPOINTMENT -> "Appointment / Termin"; ItemKind.TODO -> "To-do" })
        append(": ").append(i.title).append('\n')
        append("Status: ").append(when (i.status) { ItemStatus.OPEN -> "open / offen"; ItemStatus.DONE -> "done / erledigt"; ItemStatus.CANCELLED -> "cancelled / abgesagt" }).append('\n')
        val time = listOfNotNull(i.time, i.endTime).joinToString("–")
        val date = listOfNotNull(i.date, time.ifEmpty { null }).joinToString(" ")
        if (date.isNotEmpty()) append(if (i.kind == ItemKind.APPOINTMENT) "Date / Datum: " else "Due / Fällig: ").append(date).append('\n')
        if (i.repeat != Repeat.NONE) append("Repeats: ").append(i.repeat.key).append('\n')
        if (i.location.isNotBlank()) append("Place / Ort: ").append(i.location).append('\n')
        if (i.list.isNotBlank()) append("List / Liste: ").append(i.list).append('\n')
        project?.let { append("Project / Projekt: ").append(it.title).append('\n') }
        if (i.notes.isNotBlank()) append(i.notes.trim())
    }.trim()

    fun itemId(i: ProjectItem) = "item:${i.projectId}/${i.id}"

    /** Entries for everything but the notes of the projects, which are indexed as notes. */
    fun entries(projects: List<Project>, items: List<ProjectItem>): List<SearchIndex.Entry> {
        val byId = projects.associateBy { it.id }
        fun entry(id: String, title: String, project: String, text: String) =
            SearchIndex.Entry(Source(id, title, project, "${text.length}-${text.hashCode()}")) { text }
        return projects.filter { it.description.isNotBlank() }.map { entry("project:${it.id}", it.title, it.id, it.description.trim()) } +
            items.map { entry(itemId(it), it.title, it.projectId, of(it, byId[it.projectId])) }
    }

    /** What a chat of [project] has in its prompt already: the description and the open items. */
    fun inPrompt(project: Project, items: List<ProjectItem>): Set<String> =
        items.filter { it.projectId == project.id && it.isOpen }.mapTo(hashSetOf("project:${project.id}")) { itemId(it) }
}
