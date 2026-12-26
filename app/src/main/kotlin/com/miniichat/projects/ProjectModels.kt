package com.miniichat.projects

import com.miniichat.util.tr
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalTime

/** Id of the project that collects what is said on the Today screen. */
const val INBOX_ID = "inbox"

/**
 * A project: a virtual wiki folder `Projects/<title>` plus a generated hub note (id = [id])
 * and a set of structured items. Stored as `projects/<id>/project.md` (see [ProjectFiles]).
 */
@Serializable
data class Project(
    val id: String,
    val title: String,
    val description: String = "",
    val icon: String = "📁",
    val archived: Boolean = false,
    val created: Long = System.currentTimeMillis(),
    val updated: Long = System.currentTimeMillis()
) {
    /** Virtual wiki folder that holds the hub note and the project's knowledge notes. */
    val folder: String get() = folderFor(title)

    companion object {
        val ROOT_FOLDER: String get() = tr("Projects", "Projekte")
        fun folderFor(title: String) = "$ROOT_FOLDER/" + com.miniichat.wiki.WikiNote.sanitizeTitle(title)
    }
}

enum class ItemKind(val prefix: String) {
    TASK("T"), APPOINTMENT("A"), TODO("D");

    val key: String get() = name.lowercase()

    companion object {
        fun parse(s: String?): ItemKind? = when (s?.trim()?.lowercase()) {
            "task", "aufgabe", "t" -> TASK
            "appointment", "event", "termin", "meeting", "a" -> APPOINTMENT
            "todo", "to-do", "checklist", "list", "d" -> TODO
            else -> null
        }
    }
}

enum class ItemStatus { OPEN, DONE, CANCELLED;
    val key: String get() = name.lowercase()
    companion object {
        fun parse(s: String?): ItemStatus = when (s?.trim()?.lowercase()) {
            "done", "completed", "x" -> DONE
            "cancelled", "canceled" -> CANCELLED
            else -> OPEN
        }
    }
}

enum class Repeat { NONE, DAILY, WEEKLY, MONTHLY, YEARLY;
    val key: String get() = name.lowercase()
    companion object {
        fun parse(s: String?): Repeat = when (s?.trim()?.lowercase()) {
            "daily", "day", "täglich" -> DAILY
            "weekly", "week", "wöchentlich" -> WEEKLY
            "monthly", "month", "monatlich" -> MONTHLY
            "yearly", "year", "annually", "jährlich" -> YEARLY
            else -> NONE
        }
    }
}

/**
 * A task, appointment or to-do. One file per item (`projects/<pid>/items/<id>.md`) so that
 * edits on two devices touch different files and a git merge stays clean.
 * Dates and times are local "floating" values (no time zone), like a paper calendar.
 */
@Serializable
data class ProjectItem(
    val id: String,
    val projectId: String,
    val kind: ItemKind,
    val title: String,
    val status: ItemStatus = ItemStatus.OPEN,
    /** yyyy-MM-dd: due date (task/to-do) or day of the appointment. */
    val date: String? = null,
    /** HH:mm: start time (appointment) or due time (task). */
    val time: String? = null,
    /** HH:mm: end time of an appointment. */
    val endTime: String? = null,
    val location: String = "",
    /** Name of the to-do list this entry belongs to ("" = default list). */
    val list: String = "",
    val notes: String = "",
    /** Minutes before the start/due time at which to remind; null = defaults for the kind. */
    val remind: List<Int>? = null,
    val repeat: Repeat = Repeat.NONE,
    /** Reminders are silenced until this moment (epoch ms), set by "Snooze". */
    val snoozedUntil: Long? = null,
    val created: Long = System.currentTimeMillis(),
    val updated: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
    /** Where the item came from, e.g. "chat:<conversationId>/<messageId>". */
    val source: String = ""
) {
    val isOpen: Boolean get() = status == ItemStatus.OPEN
    val localDate: LocalDate? get() = date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val localTime: LocalTime? get() = time?.let { runCatching { LocalTime.parse(it) }.getOrNull() }

    /** Sort key: dated items by date/time, undated ones last. */
    val sortKey: String get() = (date ?: "9999-99-99") + " " + (time ?: "99:99") + " " + title.lowercase()

    companion object {
        private val ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"
        /** Short, readable, collision-safe across devices: "A-k3f9a2". */
        fun newId(kind: ItemKind, random: java.util.Random = java.security.SecureRandom()): String =
            kind.prefix + "-" + (1..6).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
        val ID_RE = Regex("^[TAD]-[a-z0-9]{4,12}$")
    }
}

/** Snapshot of one change, kept on the chat message so it can be undone. */
@Serializable
data class ItemChange(
    /** "add" | "update" | "complete" | "reopen" | "delete" | "project" */
    val op: String,
    val itemId: String = "",
    val summary: String,
    val before: ProjectItem? = null,
    val after: ProjectItem? = null,
    val projectBefore: Project? = null,
    val projectAfter: Project? = null,
    /** Something the model asked for that could not be done exactly (bad date, unknown id …). */
    val warning: String? = null
)
