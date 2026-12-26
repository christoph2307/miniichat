package com.miniichat.email

import com.miniichat.util.tr
import java.nio.charset.Charset
import java.util.Base64

/** An email reduced to what a project needs. */
data class Email(
    val subject: String,
    val from: String = "",
    val to: String = "",
    val date: String = "",
    val body: String,
    /** File names of attachments. */
    val attachments: List<String> = emptyList(),
    /** Attachment contents (empty for shared mail text). */
    val files: List<EmailAttachment> = emptyList()
) {
    /** The text sent to the model: headers, then the body (long mails are cut). */
    fun asText(maxBody: Int = 12_000): String = buildString {
        append(tr("Subject: ", "Betreff: ")).append(subject.ifBlank { tr("(no subject)", "(kein Betreff)") }).append('\n')
        if (from.isNotBlank()) append(tr("From: ", "Von: ")).append(from).append('\n')
        if (to.isNotBlank()) append(tr("To: ", "An: ")).append(to).append('\n')
        if (date.isNotBlank()) append(tr("Date: ", "Datum: ")).append(date).append('\n')
        if (attachments.isNotEmpty()) append(tr("Attachments: ", "Anhänge: ")).append(attachments.joinToString(", ")).append('\n')
        append('\n')
        val b = body.trim()
        append(if (b.length > maxBody) b.take(maxBody) + "\n[…]" else b)
    }
}

/** One decoded attachment. */
class EmailAttachment(val name: String, val mimeType: String, val bytes: ByteArray) {
    /** Text-like attachments whose content can go to the model directly. */
    val isText: Boolean get() = isText(name, mimeType)

    fun text(max: Int = 20_000): String? = if (!isText) null else
        String(bytes, Charsets.UTF_8).let { if (mimeType == "text/html") EmailParser.htmlToText(it) else it }
            .let { if (it.length > max) it.take(max) + "\n[…]" else it }

    companion object {
        private val TEXT_TYPES = setOf("application/json", "application/xml", "application/csv", "text/csv", "application/x-yaml")
        private val TEXT_EXT = setOf("txt", "md", "csv", "json", "xml", "yaml", "yml", "log", "ics", "vcf", "html", "htm")

        fun isText(name: String, mimeType: String): Boolean = mimeType.startsWith("text/") || mimeType in TEXT_TYPES ||
            name.substringAfterLast('.', "").lowercase() in TEXT_EXT
    }
}

/**
 * Minimal RFC 822 / MIME reader for `.eml` files and shared mail text: headers with encoded words,
 * multipart bodies (text/plain preferred, else text/html turned into text), base64 and
 * quoted-printable, any charset the JVM knows.
 */
object EmailParser {
    private val LATIN1: Charset = Charsets.ISO_8859_1

    /** Parse a raw `.eml` file. Returns null when it does not look like an email. */
    fun parse(bytes: ByteArray): Email? {
        val raw = String(bytes, LATIN1)  // byte-preserving; parts are decoded with their own charset
        val (headers, body) = split(raw)
        if (headers.isEmpty() || (headers["from"] == null && headers["subject"] == null && headers["date"] == null)) return null
        val attachments = mutableListOf<EmailAttachment>()
        val text = partText(headers, body, attachments) ?: ""
        return Email(
            subject = decodeWords(headers["subject"].orEmpty()).trim(),
            from = decodeWords(headers["from"].orEmpty()).trim(),
            to = decodeWords(headers["to"].orEmpty()).trim(),
            date = headers["date"].orEmpty().trim(),
            body = cleanBody(text),
            attachments = attachments.map { it.name },
            files = attachments
        )
    }

    /** Text shared by a mail app (subject in EXTRA_SUBJECT, mail in EXTRA_TEXT). */
    fun fromShared(subject: String?, text: String): Email {
        // some apps share the headers as plain lines at the top
        val lines = text.replace("\r\n", "\n").lines()
        var from = ""; var date = ""; var subj = subject.orEmpty(); var to = ""
        var start = 0
        for ((i, l) in lines.withIndex()) {
            val m = Regex("^(From|Von|Date|Datum|Subject|Betreff|To|An):\\s*(.*)$", RegexOption.IGNORE_CASE).matchEntire(l.trim())
            if (m == null) { if (l.isNotBlank() || i > 8) break else continue }
            when (m.groupValues[1].lowercase()) {
                "from", "von" -> from = m.groupValues[2]
                "date", "datum" -> date = m.groupValues[2]
                "subject", "betreff" -> if (subj.isBlank()) subj = m.groupValues[2]
                "to", "an" -> to = m.groupValues[2]
            }
            start = i + 1
        }
        val body = lines.drop(start).joinToString("\n")
        return Email(subject = subj.trim(), from = from.trim(), to = to.trim(), date = date.trim(), body = cleanBody(body))
    }

    // ─────────────── internals ───────────────

    /** Headers (lower-case keys, unfolded) and the rest. */
    internal fun split(raw: String): Pair<Map<String, String>, String> {
        val text = raw.replace("\r\n", "\n")
        val end = text.indexOf("\n\n").let { if (it < 0) text.length else it }
        val head = text.substring(0, end)
        val body = if (end + 2 <= text.length) text.substring(minOf(end + 2, text.length)) else ""
        val map = LinkedHashMap<String, String>()
        var key: String? = null
        for (line in head.split("\n")) {
            if ((line.startsWith(" ") || line.startsWith("\t")) && key != null) {
                map[key] = map[key] + " " + line.trim()
            } else {
                val c = line.indexOf(':')
                if (c <= 0) continue
                key = line.substring(0, c).trim().lowercase()
                if (!map.containsKey(key)) map[key] = line.substring(c + 1).trim()
            }
        }
        return map to body
    }

    private fun param(header: String, name: String): String? =
        Regex("(?i)(?:^|;)\\s*$name\\*?=\\s*(\"([^\"]*)\"|[^;\\s]+)").find(header)?.let { m ->
            (m.groups[2]?.value ?: m.groupValues[1]).trim('"')
        }

    private fun charsetOf(contentType: String): Charset =
        param(contentType, "charset")?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8

    /** Decode one leaf part into text (or null for attachments / non-text). */
    private fun partText(headers: Map<String, String>, body: String, attachments: MutableList<EmailAttachment>): String? {
        val ct = headers["content-type"].orEmpty().ifBlank { "text/plain" }
        val type = ct.substringBefore(';').trim().lowercase()
        if (type.startsWith("multipart/")) {
            val boundary = param(ct, "boundary") ?: return body
            val parts = body.split("--$boundary").drop(1).filterNot { it.startsWith("--") }
                .map { split(it.removePrefix("\n")) }
            val texts = parts.map { (h, b) -> (h["content-type"].orEmpty().substringBefore(';').trim().lowercase()) to (h to b) }
            if (type == "multipart/alternative") {
                val pick = texts.firstOrNull { it.first == "text/plain" } ?: texts.firstOrNull { it.first == "text/html" }
                    ?: texts.firstOrNull { it.first.startsWith("multipart/") }
                return pick?.let { (_, hb) -> partText(hb.first, hb.second, attachments) }
            }
            return texts.mapNotNull { (_, hb) -> partText(hb.first, hb.second, attachments) }
                .filter { it.isNotBlank() }.joinToString("\n\n").ifBlank { null }
        }
        val disp = headers["content-disposition"].orEmpty()
        val fileName = param(disp, "filename") ?: param(ct, "name")
        val bytes by lazy {
            when (headers["content-transfer-encoding"].orEmpty().trim().lowercase()) {
                "base64" -> runCatching { Base64.getMimeDecoder().decode(body.trim()) }.getOrElse { body.toByteArray(LATIN1) }
                "quoted-printable" -> quotedPrintable(body)
                else -> body.toByteArray(LATIN1)
            }
        }
        if (disp.lowercase().startsWith("attachment") || (fileName != null && !type.startsWith("text/"))) {
            val name = fileName?.let { decodeWords(it) }?.substringAfterLast('/')?.substringAfterLast('\\')
                ?.ifBlank { null } ?: "attachment-${attachments.size + 1}"
            val data = if (type.startsWith("text/")) String(bytes, charsetOf(ct)).toByteArray(Charsets.UTF_8) else bytes
            attachments += EmailAttachment(name, type, data)
            return null
        }
        if (!type.startsWith("text/") && type != "message/rfc822") return null
        if (type == "message/rfc822") return parse(bytes)?.asText()
        val text = String(bytes, charsetOf(ct))
        return if (type == "text/html") htmlToText(text) else text
    }

    internal fun quotedPrintable(s: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val t = s.replace("=\r\n", "").replace("=\n", "")
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c == '=' && i + 2 < t.length) {
                val v = t.substring(i + 1, i + 3).toIntOrNull(16)
                if (v != null) { out.write(v); i += 3; continue }
            }
            out.write(c.code and 0xFF)
            i++
        }
        return out.toByteArray()
    }

    /** `=?utf-8?B?…?=` / `=?iso-8859-1?Q?…?=` words in headers. */
    internal fun decodeWords(s: String): String {
        val joined = s.replace(Regex("\\?=\\s+=\\?"), "?==?")
        return Regex("=\\?([^?]+)\\?([bBqQ])\\?([^?]*)\\?=").replace(joined) { m ->
            val cs = runCatching { Charset.forName(m.groupValues[1]) }.getOrElse { Charsets.UTF_8 }
            val data = m.groupValues[3]
            val bytes = if (m.groupValues[2].equals("B", true)) runCatching { Base64.getDecoder().decode(data) }.getOrElse { data.toByteArray() }
            else quotedPrintable(data.replace('_', ' '))
            String(bytes, cs)
        }
    }

    internal fun htmlToText(html: String): String {
        var t = html.replace(Regex("(?is)<(script|style|head)[^>]*>.*?</\\1>"), "")
        t = t.replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(p|div|tr|h[1-6]|li|table)>"), "\n")
            .replace(Regex("(?i)<li[^>]*>"), "• ")
            .replace(Regex("<[^>]+>"), "")
        t = t.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        t = Regex("&#(\\d+);").replace(t) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: "" }
        return t.lines().joinToString("\n") { it.trimEnd() }
    }

    /** Tidy whitespace and drop long quoted reply chains (">" lines after the first 40). */
    internal fun cleanBody(text: String): String {
        val lines = text.replace("\r\n", "\n").replace('\u00A0', ' ').lines()
        var quoted = 0
        val kept = lines.filter { l -> if (l.trimStart().startsWith(">")) { quoted++; quoted <= 40 } else true }
        return kept.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
    }
}
