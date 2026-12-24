package com.miniichat.documents

import com.miniichat.email.EmailAttachment
import com.miniichat.email.EmailParser
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/** Plain text files: .txt, .md, .csv, .json, .html … */
object TextFile {
    private const val MAX_BYTES = 2 * 1024 * 1024

    fun matches(name: String, mimeType: String): Boolean = DocKind.of(name, mimeType) == null && EmailAttachment.isText(name, mimeType)

    fun read(file: File, name: String, mimeType: String): String {
        val bytes = file.inputStream().use { s ->
            val buf = ByteArray(minOf(file.length(), MAX_BYTES.toLong()).toInt())
            var n = 0
            while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r < 0) break; n += r }
            buf.copyOf(n)
        }
        val html = mimeType.startsWith("text/html") || name.substringAfterLast('.').lowercase() in setOf("html", "htm")
        return decode(bytes, cut = file.length() > bytes.size).let { if (html) EmailParser.htmlToText(it) else it }
    }

    /** UTF-8, UTF-16 with a byte order mark, else Windows-1252. "" for binary data. @param cut the last character may be incomplete */
    fun decode(b: ByteArray, cut: Boolean = false): String {
        fun at(i: Int) = b.getOrNull(i)?.toInt()?.and(0xFF)
        if ((at(0) == 0xFF && at(1) == 0xFE) || (at(0) == 0xFE && at(1) == 0xFF)) return String(b, Charsets.UTF_16)
        if (b.any { it == 0.toByte() }) return ""
        // up to 3 bytes of a character that was cut in half
        for (less in 0..(if (cut) minOf(3, b.size) else 0)) try {
            return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b, 0, b.size - less)).toString().removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) { }
        return String(b, charset("windows-1252"))
    }
}
