package com.miniichat.search

/** Files embedded in a note (`![[name]]`) whose text is not completely in the note itself. */
object NoteFiles {
    private val EMBED = Regex("!\\[\\[([^\\]|]+)(?:\\|[^\\]]*)?]]")

    fun of(body: String): List<String> = EMBED.findAll(body).map { it.groupValues[1].trim() }.distinct().filter { name ->
        // a downloaded mail repeats the text of its attachments below "### name", long ones only in part
        val at = body.indexOf("\n### $name\n\n```\n")
        if (at < 0) return@filter true
        val start = body.indexOf("```\n", at) + 4
        val end = body.indexOf("\n```", start).let { if (it < 0) body.length else it }
        body.substring(start, end).trimEnd().endsWith("[…]")
    }.toList()
}
