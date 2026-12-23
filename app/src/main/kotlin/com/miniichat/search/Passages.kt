package com.miniichat.search

/** Splits a text into passages of about [SIZE] characters, along headings, paragraphs and sentences. */
object Passages {
    /** Fits the 512 tokens of the embedding model, also in German. */
    const val SIZE = 1000
    private const val OVERLAP = 120
    private const val MAX_PER_DOC = 2000

    private val HEADING = Regex("^#{1,6}\\s+(.+)$")

    fun split(text: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var heading = ""
        /** [cur] holds more than the heading and the repeated end of the last passage */
        var fresh = false

        fun begin(tail: String) {
            cur.setLength(0)
            if (heading.isNotEmpty()) cur.append(heading).append('\n')
            cur.append(tail)
            fresh = false
        }
        fun flush(overlap: Boolean) {
            val t = cur.toString().trim()
            if (fresh && t.isNotEmpty()) out += t
            begin(if (overlap && fresh) tail(t) else "")
        }

        for (line in text.lineSequence()) {
            if (out.size >= MAX_PER_DOC) break
            val l = line.trimEnd()
            if (l.isBlank()) { if (fresh) cur.append('\n'); continue }
            if (l.trim() == "```") continue
            val h = HEADING.matchEntire(l.trim())
            if (h != null) {
                // a short section stays together with the next one
                if (cur.length > SIZE / 3) { heading = h.groupValues[1].trim(); flush(overlap = false) }
                else { heading = h.groupValues[1].trim(); cur.append(heading).append('\n') }
                continue
            }
            for (piece in pieces(l)) {
                if (fresh && cur.length + piece.length > SIZE) flush(overlap = true)
                cur.append(piece).append('\n')
                fresh = true
            }
        }
        flush(overlap = false)
        return out.take(MAX_PER_DOC)
    }

    /** The end of a passage from the start of a sentence or word on: repeated in the next one. */
    private fun tail(t: String): String {
        if (t.length <= OVERLAP * 2) return ""
        val s = t.takeLast(OVERLAP)
        val at = s.indexOfFirst { it == '\n' }.takeIf { it >= 0 } ?: Regex("[.!?]\\s").find(s)?.range?.last ?: s.indexOf(' ')
        return if (at < 0) "" else s.substring(at + 1).trim().let { if (it.isEmpty()) "" else it + "\n" }
    }

    /** Very long lines (dictations, PDF text) by sentences, at the latest after [SIZE] characters. */
    private fun pieces(line: String): List<String> {
        if (line.length <= SIZE / 2) return listOf(line)
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        for (s in line.split(Regex("(?<=[.!?;:|])\\s+"))) {
            if (cur.isNotEmpty() && cur.length + s.length > SIZE / 2) { out += cur.toString(); cur.setLength(0) }
            var rest = s
            while (rest.length > SIZE / 2) {
                val cut = rest.lastIndexOf(' ', SIZE / 2).takeIf { it > SIZE / 4 } ?: (SIZE / 2)
                out += rest.substring(0, cut); rest = rest.substring(cut).trimStart()
            }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(rest)
        }
        if (cur.isNotBlank()) out += cur.toString()
        return out
    }
}
