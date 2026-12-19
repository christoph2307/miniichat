package com.miniichat.projects

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

/** What is due when, across all projects (Today screen, digest, reminders). */
object Agenda {

    data class Entry(val item: ProjectItem, val project: Project?)

    data class Day(
        /** Open tasks/to-dos whose date has passed. Shown gently as "still open". */
        val stillOpen: List<Entry>,
        /** Appointments today, by time. */
        val appointments: List<Entry>,
        /** Tasks/to-dos due today. */
        val due: List<Entry>,
        /** The next days (excluding today), by date/time. */
        val upcoming: List<Entry>,
        /** Open tasks without a date. */
        val someday: List<Entry>
    ) {
        val isEmpty get() = stillOpen.isEmpty() && appointments.isEmpty() && due.isEmpty() && upcoming.isEmpty() && someday.isEmpty()
    }

    fun advance(d: LocalDate, r: Repeat): LocalDate = when (r) {
        Repeat.DAILY -> d.plusDays(1)
        Repeat.WEEKLY -> d.plusWeeks(1)
        Repeat.MONTHLY -> d.plusMonths(1)
        Repeat.YEARLY -> d.plusYears(1)
        Repeat.NONE -> d
    }

    fun day(items: List<ProjectItem>, projects: List<Project>, today: LocalDate, days: Int = 7): Day {
        val pm = projects.associateBy { it.id }
        val active = items.filter { it.isOpen && pm[it.projectId]?.archived != true }
        fun e(i: ProjectItem) = Entry(i, pm[i.projectId])
        val dated = active.filter { it.localDate != null }
        return Day(
            stillOpen = dated.filter { it.kind != ItemKind.APPOINTMENT && it.localDate!!.isBefore(today) }.sortedBy { it.sortKey }.map(::e),
            appointments = dated.filter { it.kind == ItemKind.APPOINTMENT && it.localDate == today }.sortedBy { it.sortKey }.map(::e),
            due = dated.filter { it.kind != ItemKind.APPOINTMENT && it.localDate == today }.sortedBy { it.sortKey }.map(::e),
            upcoming = dated.filter { it.localDate!!.isAfter(today) && !it.localDate!!.isAfter(today.plusDays(days.toLong())) }
                .sortedBy { it.sortKey }.map(::e),
            someday = active.filter { it.localDate == null && it.kind == ItemKind.TASK }.sortedBy { it.created }.map(::e)
        )
    }

    // ───────────────────────── reminders ─────────────────────────

    data class Reminder(
        /** Stable identity of this reminder occurrence. */
        val key: String,
        val at: Long,
        val title: String,
        val text: String,
        val itemId: String? = null,
        val projectId: String? = null
    )

    /** Default lead times in minutes. */
    val APPOINTMENT_DEFAULT = listOf(24 * 60, 60, 15)
    val TASK_TIMED_DEFAULT = listOf(60, 0)
    val ALL_DAY_EVE = LocalTime.of(18, 0)
    val MORNING = LocalTime.of(8, 0)
    val TASK_DAY_TIME = LocalTime.of(9, 0)

    /**
     * All reminders with `from < at <= to`.
     * @param digestTime time of the daily overview ("Today: …"), null = off
     */
    fun reminders(
        items: List<ProjectItem>,
        projects: List<Project>,
        from: Long,
        to: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        digestTime: LocalTime? = MORNING,
        locale: Locale = Locale.getDefault()
    ): List<Reminder> {
        val pm = projects.associateBy { it.id }
        val out = mutableListOf<Reminder>()
        fun ms(dt: LocalDateTime) = dt.atZone(zone).toInstant().toEpochMilli()
        fun add(r: Reminder) { if (r.at in (from + 1)..to) out += r }

        for (i in items) {
            if (!i.isOpen) continue
            val p = pm[i.projectId]
            if (p?.archived == true) continue
            val d = i.localDate ?: continue
            val t = i.localTime
            val prefix = p?.let { "${it.icon} ${it.title}" } ?: ""
            val whenText = ProjectActions.formatDate(d, i.time, locale) + (i.endTime?.let { "–$it" } ?: "") +
                (if (i.location.isNotBlank()) " · ${i.location}" else "")
            val snooze = i.snoozedUntil
            val instants = mutableListOf<Pair<String, Long>>()
            val start = LocalDateTime.of(d, t ?: if (i.kind == ItemKind.APPOINTMENT) MORNING else TASK_DAY_TIME)
            val offsets = i.remind ?: when {
                i.kind == ItemKind.APPOINTMENT && t != null -> APPOINTMENT_DEFAULT
                i.kind == ItemKind.APPOINTMENT -> null   // all-day: evening before + morning
                t != null -> TASK_TIMED_DEFAULT
                else -> listOf(0)
            }
            if (offsets == null) {
                instants += "eve" to ms(LocalDateTime.of(d.minusDays(1), ALL_DAY_EVE))
                instants += "morning" to ms(LocalDateTime.of(d, MORNING))
            } else offsets.forEach { o -> instants += "m$o" to ms(start.minusMinutes(o.toLong())) }

            for ((tag, at) in instants) {
                if (snooze != null && at < snooze) continue
                add(Reminder("${i.id}|${i.date}|${i.time}|$tag", at, i.title, listOf(whenText, prefix).filter { it.isNotBlank() }.joinToString(" · "), i.id, i.projectId))
            }
            if (snooze != null) add(Reminder("${i.id}|snooze|$snooze", snooze, i.title,
                listOf(whenText, prefix).filter { it.isNotBlank() }.joinToString(" · "), i.id, i.projectId))
        }

        if (digestTime != null) {
            var day = java.time.Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
            val last = java.time.Instant.ofEpochMilli(to).atZone(zone).toLocalDate()
            while (!day.isAfter(last)) {
                val at = ms(LocalDateTime.of(day, digestTime))
                if (at in (from + 1)..to) digest(items, projects, day, locale)?.let { (title, text) ->
                    out += Reminder("digest|$day", at, title, text)
                }
                day = day.plusDays(1)
            }
        }
        return out.sortedBy { it.at }
    }

    /** "Today: 09:00 Van · 2 tasks due · 1 still open", or null when there is nothing. */
    fun digest(items: List<ProjectItem>, projects: List<Project>, day: LocalDate, locale: Locale = Locale.getDefault()): Pair<String, String>? {
        val d = day(items, projects, day, days = 0)
        if (d.appointments.isEmpty() && d.due.isEmpty() && d.stillOpen.isEmpty()) return null
        val de = locale.language == "de"
        val parts = mutableListOf<String>()
        d.appointments.forEach { parts += listOfNotNull(it.item.time, it.item.title).joinToString(" ") }
        d.due.forEach { parts += "☐ " + it.item.title }
        if (d.stillOpen.isNotEmpty()) parts += if (de) "${d.stillOpen.size} noch offen" else "${d.stillOpen.size} still open"
        return (if (de) "Heute" else "Today") to parts.joinToString(" · ")
    }
}
