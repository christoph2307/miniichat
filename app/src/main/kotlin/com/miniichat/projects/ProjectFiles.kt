package com.miniichat.projects

import com.miniichat.util.tr
import com.miniichat.wiki.Frontmatter
import java.time.Instant

/**
 * Markdown + YAML frontmatter encoding of projects and items, readable in Obsidian
 * (Dataview can query the fields). The body of an item file is its free-text notes.
 *
 * ```
 * ---
 * id: A-k3f9a2
 * project: 3f2a…
 * kind: appointment
 * title: Pick up the van
 * status: open
 * date: 2026-12-12
 * time: "09:00"
 * remind: [60, 15]
 * ---
 * Bring driving licence.
 * ```
 */
object ProjectFiles {

    private fun quote(s: String): String =
        if (s.isEmpty() || s.any { it in ":#[]{},&*!|>'\"%@`" } || s != s.trim() || s.toIntOrNull() != null)
            "\"" + s.replace("\"", "\\\"").replace("\n", " ") + "\"" else s

    private fun ts(ms: Long) = Instant.ofEpochMilli(ms).toString()
    private fun parseTs(v: Any?): Long? = (v as? String)?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
    private fun str(f: Map<String, Any>, k: String): String = (f[k] as? String).orEmpty().trim()
    private fun strOrNull(f: Map<String, Any>, k: String): String? = str(f, k).ifBlank { null }

    fun writeItem(i: ProjectItem): String = buildString {
        append("---\n")
        append("id: ").append(i.id).append('\n')
        append("project: ").append(i.projectId).append('\n')
        append("kind: ").append(i.kind.key).append('\n')
        append("title: ").append(quote(i.title)).append('\n')
        append("status: ").append(i.status.key).append('\n')
        i.date?.let { append("date: ").append(it).append('\n') }
        i.time?.let { append("time: \"").append(it).append("\"\n") }
        i.endTime?.let { append("end: \"").append(it).append("\"\n") }
        if (i.location.isNotBlank()) append("location: ").append(quote(i.location)).append('\n')
        if (i.list.isNotBlank()) append("list: ").append(quote(i.list)).append('\n')
        i.remind?.let { append("remind: ").append(it.joinToString(", ", "[", "]")).append('\n') }
        if (i.repeat != Repeat.NONE) append("repeat: ").append(i.repeat.key).append('\n')
        i.snoozedUntil?.let { append("snoozed: ").append(ts(it)).append('\n') }
        append("created: ").append(ts(i.created)).append('\n')
        append("updated: ").append(ts(i.updated)).append('\n')
        i.completedAt?.let { append("completed: ").append(ts(it)).append('\n') }
        if (i.source.isNotBlank()) append("source: ").append(quote(i.source)).append('\n')
        append("---\n")
        if (i.notes.isNotBlank()) append('\n').append(i.notes.trimEnd()).append('\n')
    }

    fun parseItem(text: String, fallbackId: String, fallbackProject: String): ProjectItem? {
        val p = Frontmatter.split(text)
        if (!p.hadFrontmatter) return null
        val f = p.fields
        val kind = ItemKind.parse(f["kind"] as? String) ?: return null
        val now = System.currentTimeMillis()
        return ProjectItem(
            id = strOrNull(f, "id")?.takeIf { ProjectItem.ID_RE.matches(it) } ?: fallbackId,
            projectId = strOrNull(f, "project") ?: fallbackProject,
            kind = kind,
            title = str(f, "title").ifBlank { tr("Untitled", "Ohne Titel") },
            status = ItemStatus.parse(f["status"] as? String),
            date = strOrNull(f, "date")?.let { Dates.normDate(it) },
            time = strOrNull(f, "time")?.let { Dates.normTime(it) },
            endTime = strOrNull(f, "end")?.let { Dates.normTime(it) },
            location = str(f, "location"),
            list = str(f, "list"),
            notes = p.body.trim(),
            remind = (f["remind"] as? List<*>)?.mapNotNull { it?.toString()?.trim()?.toIntOrNull() }
                ?: strOrNull(f, "remind")?.split(',')?.mapNotNull { it.trim().toIntOrNull() },
            repeat = Repeat.parse(f["repeat"] as? String),
            snoozedUntil = parseTs(f["snoozed"]),
            created = parseTs(f["created"]) ?: now,
            updated = parseTs(f["updated"]) ?: now,
            completedAt = parseTs(f["completed"]),
            source = str(f, "source")
        )
    }

    fun writeProject(p: Project): String = buildString {
        append("---\n")
        append("id: ").append(p.id).append('\n')
        append("title: ").append(quote(p.title)).append('\n')
        append("icon: ").append(quote(p.icon)).append('\n')
        if (p.archived) append("archived: true\n")
        append("created: ").append(ts(p.created)).append('\n')
        append("updated: ").append(ts(p.updated)).append('\n')
        append("---\n")
        if (p.description.isNotBlank()) append('\n').append(p.description.trimEnd()).append('\n')
    }

    fun parseProject(text: String, fallbackId: String): Project? {
        val p = Frontmatter.split(text)
        if (!p.hadFrontmatter) return null
        val f = p.fields
        val now = System.currentTimeMillis()
        return Project(
            id = strOrNull(f, "id") ?: fallbackId,
            title = str(f, "title").ifBlank { tr("Project", "Projekt") },
            description = p.body.trim(),
            icon = str(f, "icon").ifBlank { "📁" },
            archived = str(f, "archived").equals("true", true),
            created = parseTs(f["created"]) ?: now,
            updated = parseTs(f["updated"]) ?: now
        )
    }
}

/** Lenient date/time normalisation for model output ("2026-1-5", "9:00", "9 Uhr", "14.30"). */
object Dates {
    fun normDate(s: String): String? {
        val t = s.trim().take(10)
        Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$").matchEntire(t)?.let { m ->
            return runCatching {
                java.time.LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()).toString()
            }.getOrNull()
        }
        // German style 12.12.2026
        Regex("^(\\d{1,2})\\.(\\d{1,2})\\.(\\d{4})$").matchEntire(s.trim())?.let { m ->
            return runCatching {
                java.time.LocalDate.of(m.groupValues[3].toInt(), m.groupValues[2].toInt(), m.groupValues[1].toInt()).toString()
            }.getOrNull()
        }
        return null
    }

    fun normTime(s: String): String? {
        val t = s.trim().lowercase().removeSuffix("uhr").removeSuffix("h").trim()
        val m = Regex("^(\\d{1,2})(?:[:.](\\d{2}))?(?::\\d{2})?\\s*(am|pm)?$").matchEntire(t) ?: return null
        var h = m.groupValues[1].toInt()
        val min = m.groupValues[2].ifEmpty { "0" }.toInt()
        when (m.groupValues[3]) { "pm" -> if (h < 12) h += 12; "am" -> if (h == 12) h = 0 }
        if (h !in 0..23 || min !in 0..59) return null
        return String.format(java.util.Locale.ROOT, "%02d:%02d", h, min)
    }
}
