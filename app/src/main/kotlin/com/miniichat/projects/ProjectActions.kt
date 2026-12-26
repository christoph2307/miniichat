package com.miniichat.projects

import com.miniichat.util.tr
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * The model never edits files. It answers in plain language and appends ONE fenced block
 *
 * ```project-actions
 * {"actions":[{"op":"add","kind":"appointment","title":"Pick up van","date":"2026-12-12","time":"09:00"}]}
 * ```
 *
 * which the app validates and applies like [com.miniichat.wiki.WikiLinker.validate] does for links:
 * unknown ids are dropped, dates/times are normalised, duplicates are skipped, and every applied
 * change is recorded as an [ItemChange] so the user can undo it with one tap.
 */
object ProjectActions {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    data class Parsed(val actions: List<JsonObject>, val visibleText: String, val hadBlock: Boolean, val error: String? = null)

    private val FENCE = Regex("```[ \\t]*([A-Za-z_-]*)[ \\t]*\\n([\\s\\S]*?)(?:\\n```|\\z)")

    /** Find the actions block; [Parsed.visibleText] is the reply without it. */
    fun extract(content: String): Parsed {
        val fences = FENCE.findAll(content).toList()
        val m = fences.firstOrNull { it.groupValues[1].equals("project-actions", true) }
            ?: fences.firstOrNull { it.groupValues[1].lowercase() in setOf("json", "") && it.groupValues[2].contains("\"actions\"") }
            ?: return Parsed(emptyList(), content.trim(), false)
        val visible = (content.substring(0, m.range.first) + content.substring(m.range.last + 1)).trim()
        val body = m.groupValues[2].trim()
        return runCatching {
            val el = json.parseToJsonElement(body)
            val arr = when (el) {
                is JsonObject -> el["actions"] as? JsonArray ?: JsonArray(listOf(el))
                is JsonArray -> el
                else -> JsonArray(emptyList())
            }
            Parsed(arr.filterIsInstance<JsonObject>(), visible, true)
        }.getOrElse { Parsed(emptyList(), visible, true, tr("Could not read the actions block: ${it.message}", "Der Aktionsblock ist nicht lesbar: ${it.message}")) }
    }

    /** Hide a (possibly still streaming) actions block from the displayed text. */
    fun stripForDisplay(content: String): String {
        val i = content.indexOf("```project-actions")
        if (i >= 0) return content.substring(0, i).trimEnd()
        return extract(content).let { if (it.hadBlock) it.visibleText else content }
    }

    data class Result(
        val project: Project,
        val items: List<ProjectItem>,
        val changes: List<ItemChange>
    )

    private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.trim()
    private fun JsonObject.has(k: String) = containsKey(k)
    private fun JsonObject.isNull(k: String) = this[k] is JsonNull || (this[k] as? JsonPrimitive)?.contentOrNull?.isBlank() == true
    private fun JsonObject.ints(k: String): List<Int>? = when (val v = this[k]) {
        is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.intOrNull ?: (it as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull() }
        is JsonPrimitive -> v.intOrNull?.let { listOf(it) } ?: v.contentOrNull?.split(',')?.mapNotNull { it.trim().toIntOrNull() }
        else -> null
    }?.filter { it in 0..(60 * 24 * 14) }?.distinct()

    /**
     * Apply [actions] to the project's items.
     * @param items the project's current items (any status)
     */
    fun apply(
        actions: List<JsonObject>,
        project: Project,
        items: List<ProjectItem>,
        now: Long,
        today: LocalDate,
        source: String,
        locale: Locale = Locale.getDefault(),
        newId: (ItemKind) -> String = { ProjectItem.newId(it) }
    ): Result {
        fun t(en: String, de: String) = if (locale.language == "de") de else en
        var proj = project
        val map = LinkedHashMap<String, ProjectItem>().apply { items.forEach { put(it.id, it) } }
        val changes = mutableListOf<ItemChange>()

        fun findId(a: JsonObject): ProjectItem? {
            val id = a.s("id") ?: return null
            map[id]?.let { return it }
            // tolerate case / missing prefix
            return map.values.firstOrNull { it.id.equals(id, true) || it.id.substringAfter('-').equals(id.substringAfter('-'), true) }
        }

        for (a in actions) {
            val op = a.s("op")?.lowercase() ?: a.s("action")?.lowercase() ?: continue
            when (op) {
                "add", "create", "new" -> {
                    var warn: String? = null
                    var kind = ItemKind.parse(a.s("kind") ?: a.s("type")) ?: ItemKind.TASK
                    val title = (a.s("title") ?: a.s("text")).orEmpty().take(200)
                    if (title.isBlank()) continue
                    val rawDate = a.s("date")
                    var date = rawDate?.let { Dates.normDate(it) }
                    if (rawDate != null && date == null) warn = t("Could not read the date \"$rawDate\"", "Datum „$rawDate“ nicht lesbar")
                    val rawTime = a.s("time")
                    val time = rawTime?.let { Dates.normTime(it) }
                    if (rawTime != null && time == null) warn = t("Could not read the time \"$rawTime\"", "Uhrzeit „$rawTime“ nicht lesbar")
                    if (kind == ItemKind.APPOINTMENT && date == null) {
                        kind = ItemKind.TASK
                        warn = (warn?.let { "$it. " } ?: "") + t("No date given, saved as a task", "Kein Datum angegeben, als Aufgabe gespeichert")
                    }
                    if (date != null && LocalDate.parse(date).isBefore(today.minusDays(1)) && kind == ItemKind.APPOINTMENT) {
                        warn = t("Date lies in the past", "Das Datum liegt in der Vergangenheit")
                    }
                    val dup = map.values.firstOrNull {
                        it.isOpen && it.kind == kind && it.title.equals(title, true) && it.date == date &&
                            (kind != ItemKind.TODO || it.list.equals(a.s("list").orEmpty(), true))
                    }
                    if (dup != null) {
                        changes += ItemChange("skip", dup.id, t("Already there: ", "Schon vorhanden: ") + describe(dup, locale), warning = "duplicate")
                        continue
                    }
                    val item = ProjectItem(
                        id = newId(kind).let { var id = it; while (map.containsKey(id)) id = newId(kind); id },
                        projectId = project.id,
                        kind = kind,
                        title = title,
                        date = date,
                        time = time,
                        endTime = a.s("end")?.let { Dates.normTime(it) },
                        location = a.s("location").orEmpty(),
                        list = if (kind == ItemKind.TODO) a.s("list").orEmpty().take(80) else "",
                        notes = a.s("notes").orEmpty(),
                        remind = a.ints("remind"),
                        repeat = Repeat.parse(a.s("repeat")),
                        created = now, updated = now, source = source
                    )
                    map[item.id] = item
                    changes += ItemChange("add", item.id, "+ " + describe(item, locale), after = item, warning = warn)
                }
                "update", "edit", "change", "move" -> {
                    val old = findId(a) ?: run {
                        changes += ItemChange("skip", a.s("id").orEmpty(), t("Not found: ", "Nicht gefunden: ") + (a.s("id") ?: "?"), warning = "unknown id")
                        null
                    } ?: continue
                    var warn: String? = null
                    var n = old
                    a.s("title")?.takeIf { it.isNotBlank() }?.let { n = n.copy(title = it.take(200)) }
                    ItemKind.parse(a.s("kind"))?.let { n = n.copy(kind = it) }
                    if (a.has("date")) {
                        if (a.isNull("date")) n = n.copy(date = null)
                        else Dates.normDate(a.s("date")!!)?.let { n = n.copy(date = it) } ?: run { warn = t("Could not read the date \"${a.s("date")}\"", "Datum „${a.s("date")}“ nicht lesbar") }
                    }
                    if (a.has("time")) {
                        if (a.isNull("time")) n = n.copy(time = null)
                        else Dates.normTime(a.s("time")!!)?.let { n = n.copy(time = it) } ?: run { warn = t("Could not read the time \"${a.s("time")}\"", "Uhrzeit „${a.s("time")}“ nicht lesbar") }
                    }
                    if (a.has("end")) n = n.copy(endTime = if (a.isNull("end")) null else a.s("end")?.let { Dates.normTime(it) })
                    a.s("location")?.let { n = n.copy(location = it) }
                    a.s("list")?.let { n = n.copy(list = it.take(80)) }
                    a.s("notes")?.let { n = n.copy(notes = it) }
                    a.ints("remind")?.let { n = n.copy(remind = it) }
                    a.s("repeat")?.let { n = n.copy(repeat = Repeat.parse(it)) }
                    if (n == old) continue
                    n = n.copy(updated = now, snoozedUntil = if (n.date != old.date || n.time != old.time) null else n.snoozedUntil)
                    map[n.id] = n
                    changes += ItemChange("update", n.id, "✎ " + describe(n, locale), before = old, after = n, warning = warn)
                }
                "complete", "done", "check", "tick" -> {
                    val old = findId(a) ?: continue
                    if (!old.isOpen) continue
                    val n = complete(old, now)
                    map[n.id] = n
                    val summary = if (n.isOpen) "✓ ${old.title} · ${t("next", "nächstes Mal")}: ${formatDate(n.localDate, n.time, locale)}"
                                  else "✓ ${old.title}"
                    changes += ItemChange("complete", n.id, summary, before = old, after = n)
                }
                "reopen", "uncheck", "undo" -> {
                    val old = findId(a) ?: continue
                    if (old.isOpen) continue
                    val n = old.copy(status = ItemStatus.OPEN, completedAt = null, updated = now)
                    map[n.id] = n
                    changes += ItemChange("reopen", n.id, "↺ ${n.title}", before = old, after = n)
                }
                "delete", "remove", "cancel" -> {
                    val old = findId(a) ?: continue
                    map.remove(old.id)
                    changes += ItemChange("delete", old.id, "✗ ${describe(old, locale)}", before = old)
                }
                "project", "set_project", "rename_project", "update_project" -> {
                    val before = proj
                    a.s("title")?.takeIf { it.isNotBlank() }?.let { proj = proj.copy(title = com.miniichat.wiki.WikiNote.sanitizeTitle(it).take(80)) }
                    a.s("description")?.let { proj = proj.copy(description = it) }
                    a.s("icon")?.takeIf { it.isNotBlank() && it.length <= 8 }?.let { proj = proj.copy(icon = it) }
                    if (proj != before) {
                        proj = proj.copy(updated = now)
                        changes += ItemChange("project", summary = "${proj.icon} ${proj.title}", projectBefore = before, projectAfter = proj)
                    }
                }
            }
        }
        return Result(proj, map.values.toList(), changes)
    }

    /** Mark done; a repeating item moves on to its next date instead. */
    fun complete(item: ProjectItem, now: Long): ProjectItem {
        val d = item.localDate
        if (item.repeat == Repeat.NONE || d == null)
            return item.copy(status = ItemStatus.DONE, completedAt = now, updated = now, snoozedUntil = null)
        val next = Agenda.advance(d, item.repeat)
        return item.copy(date = next.toString(), completedAt = now, updated = now, snoozedUntil = null)
    }

    /** Undo [changes] (newest first). Returns the restored project and items. */
    fun undo(changes: List<ItemChange>, project: Project, items: List<ProjectItem>): Pair<Project, List<ProjectItem>> {
        var proj = project
        val map = LinkedHashMap<String, ProjectItem>().apply { items.forEach { put(it.id, it) } }
        for (c in changes.asReversed()) {
            when {
                c.op == "project" -> c.projectBefore?.let { proj = it.copy(updated = System.currentTimeMillis()) }
                c.op == "skip" -> {}
                c.before == null && c.after != null -> map.remove(c.after.id)
                c.before != null -> map[c.before.id] = c.before
            }
        }
        return proj to map.values.toList()
    }

    fun describe(i: ProjectItem, locale: Locale = Locale.getDefault()): String {
        val kind = when (i.kind) { ItemKind.APPOINTMENT -> "📅"; ItemKind.TASK -> "☐"; ItemKind.TODO -> "•" }
        val list = if (i.kind == ItemKind.TODO && i.list.isNotBlank()) " (${i.list})" else ""
        val whenStr = if (i.date != null || i.time != null) " · " + formatDate(i.localDate, i.time, locale) else ""
        val end = i.endTime?.let { "–$it" } ?: ""
        val loc = if (i.location.isNotBlank()) " · 📍 ${i.location}" else ""
        return "$kind ${i.title}$list$whenStr$end$loc"
    }

    /** "Fri 12 Dec 09:00" (or "Fr. 12. Dez. 09:00"), year only when not this year. */
    fun formatDate(d: LocalDate?, time: String?, locale: Locale = Locale.getDefault(), today: LocalDate = LocalDate.now()): String {
        val datePart = d?.let {
            val wd = it.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
            val pattern = (if (locale.language == "de") "d. MMM" else "d MMM") + (if (it.year == today.year) "" else " yyyy")
            "$wd ${it.format(DateTimeFormatter.ofPattern(pattern, locale))}"
        }
        return listOfNotNull(datePart, time).joinToString(" ")
    }
}
