package com.miniichat.export

import com.miniichat.util.tr

/**
 * Turns the wiki's Obsidian-flavoured Markdown into Markdown that Outline renders properly.
 * Wikilinks and embeds are left alone (the Outline target resolves them to documents / uploads).
 *
 *  • `> [!info] Title` callouts      → Outline notices (`:::info` … `:::`)
 *  • ` ^A-k3f9a2` block ids          → removed (Outline has no block references)
 *  • `[[Note#^A-k3f9a2]]`            → `[[Note]]`
 *  • `%% comment %%`                 → removed
 *  • ```` ```dataview ```` / ```` ```tasks ```` queries → a short hint (Outline cannot run them)
 *  • Obsidian Tasks fields (📅 2026-01-14 ⏰ 08:00 ✅ …) → readable "· 14 Jan 2026, 08:00"
 */
object OutlineMarkdown {
    private val COMMENT = Regex("%%[\\s\\S]*?%%")
    private val BLOCK_ID = Regex("[ \\t]\\^[A-Za-z0-9-]{2,40}[ \\t]*$", RegexOption.MULTILINE)
    private val BLOCK_REF = Regex("\\[\\[([^\\]|#\\n]+)#\\^[A-Za-z0-9-]+(\\|[^\\]\\n]*)?]]")
    private val QUERY = Regex("```(dataview|dataviewjs|tasks|query)\\b[\\s\\S]*?```")
    private val CALLOUT_HEAD = Regex("^>\\s*\\[!([A-Za-z-]+)][+-]?\\s*(.*)$")
    private val TASK_DATE = Regex("\\s*(📅|⏳|🛫|✅)\\s*(\\d{4}-\\d{2}-\\d{2})")
    private val TASK_TIME = Regex("\\s*⏰\\s*(\\d{1,2}:\\d{2})(?:–(\\d{1,2}:\\d{2}))?")
    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    private val MONTHS_DE = listOf("Jan.", "Feb.", "März", "Apr.", "Mai", "Juni", "Juli", "Aug.", "Sep.", "Okt.", "Nov.", "Dez.")

    fun convert(markdown: String): String {
        var t = markdown.replace("\r\n", "\n")
        t = COMMENT.replace(t, "")
        t = QUERY.replace(t, tr("_(Obsidian query: not available in Outline)_", "_(Obsidian-Abfrage: in Outline nicht verfügbar)_"))
        t = BLOCK_REF.replace(t) { m -> "[[" + m.groupValues[1] + m.groupValues[2] + "]]" }
        t = BLOCK_ID.replace(t, "")
        t = callouts(t)
        t = t.lines().joinToString("\n") { line -> if (line.trimStart().startsWith("- [")) taskFields(line) else line }
        return t.replace(Regex("\n{3,}"), "\n\n").trim() + "\n"
    }

    private fun noticeType(obsidian: String): String = when (obsidian.lowercase()) {
        "tip", "hint", "important" -> "tip"
        "success", "check", "done" -> "success"
        "warning", "caution", "attention", "danger", "error", "bug", "failure", "fail", "missing" -> "warning"
        else -> "info"
    }

    /** `> [!type] Title` plus its `>` lines → `:::type` block. Ordinary quotes stay quotes. */
    private fun callouts(text: String): String {
        val lines = text.split("\n")
        val out = ArrayList<String>(lines.size)
        var i = 0
        while (i < lines.size) {
            val head = CALLOUT_HEAD.matchEntire(lines[i].trimEnd())
            if (head == null) { out += lines[i]; i++; continue }
            out += ":::" + noticeType(head.groupValues[1])
            head.groupValues[2].trim().takeIf { it.isNotEmpty() }?.let { out += "**$it**" }
            i++
            while (i < lines.size && lines[i].startsWith(">")) {
                out += lines[i].removePrefix(">").removePrefix(" ")
                i++
            }
            out += ":::"
        }
        return out.joinToString("\n")
    }

    private fun readableDate(iso: String): String {
        val p = iso.split("-")
        val m = p.getOrNull(1)?.toIntOrNull() ?: return iso
        val d = p.getOrNull(2)?.toIntOrNull() ?: return iso
        return if (tr("en", "de") == "de") "$d. ${MONTHS_DE.getOrElse(m - 1) { "" }} ${p[0]}" else "$d ${MONTHS.getOrElse(m - 1) { "" }} ${p[0]}"
    }

    /** `- [ ] Van 📅 2026-01-10 ⏰ 09:00` → `- [ ] Van · 10 Jan 2026, 09:00` (done date in brackets). */
    private fun taskFields(line: String): String {
        var due: String? = null
        var done: String? = null
        var rest = TASK_DATE.replace(line) { m ->
            if (m.groupValues[1] == "✅") done = readableDate(m.groupValues[2]) else if (due == null) due = readableDate(m.groupValues[2])
            ""
        }
        var time: String? = null
        rest = TASK_TIME.replace(rest) { m ->
            time = m.groupValues[1] + (m.groupValues[2].takeIf { it.isNotEmpty() }?.let { "–$it" } ?: "")
            ""
        }
        val whenText = listOfNotNull(due, time).joinToString(", ")
        return rest.trimEnd() +
            (if (whenText.isNotEmpty()) " · $whenText" else "") +
            (done?.let { tr(" (done $it)", " (erledigt $it)") } ?: "")
    }
}
