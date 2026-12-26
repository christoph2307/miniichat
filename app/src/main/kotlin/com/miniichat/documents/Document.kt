package com.miniichat.documents

import java.io.File

enum class DocKind(val extensions: Set<String>, val mimeType: String) {
    WORD(setOf("docx", "docm", "dotx"), "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    EXCEL(setOf("xlsx", "xlsm", "xltx"), "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    POWERPOINT(setOf("pptx", "pptm", "ppsx"), "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
    PDF(setOf("pdf"), "application/pdf");

    companion object {
        /** By name, else by type: mail servers often send application/octet-stream. */
        fun of(name: String, mimeType: String = ""): DocKind? {
            val ext = name.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { ext in it.extensions } ?: entries.firstOrNull { it.mimeType == mimeType.substringBefore(';').trim().lowercase() }
        }
    }
}

data class Run(val text: String, val bold: Boolean = false, val italic: Boolean = false)

sealed interface Block {
    /** [heading] 1..6, 0 = normal text; [marker]: "•", "1." … of a list item at depth [indent] */
    data class Paragraph(val runs: List<Run>, val heading: Int = 0, val marker: String? = null, val indent: Int = 0) : Block {
        val text: String get() = runs.joinToString("") { it.text }
    }
    data class Table(val rows: List<List<String>>) : Block
    /** Cells of a sheet; empty rows are left out, [Row.number] is the one shown in Excel. */
    data class Sheet(val rows: List<Row>, val columns: Int) : Block { data class Row(val number: Int, val cells: List<String>) }
    /** Name of the picture inside the file. */
    data class Picture(val entry: String) : Block
}

/** A sheet, a slide, a PDF page; Word files have one without a title. */
data class Section(val title: String, val blocks: List<Block>)

data class Document(val kind: DocKind, val sections: List<Section>, /** larger than what is read */ val truncated: Boolean = false) {

    /** Plain text for the AI: headings and lists as Markdown, tables with |. */
    fun asText(max: Int = Int.MAX_VALUE): String {
        val out = StringBuilder()
        fun row(cells: List<String>) = cells.joinToString(" | ", "| ", " |") { it.replace('\n', ' ').replace("|", "\\|").trim() }
        for (s in sections) {
            if (s.title.isNotBlank()) out.append("\n\n## ").append(s.title).append('\n')
            for (b in s.blocks) {
                if (out.length > max) return cut(out, max)
                when (b) {
                    is Block.Paragraph -> if (b.text.isNotBlank()) {
                        if (b.marker == null) out.append('\n')
                        out.append("  ".repeat(b.indent))
                        if (b.heading > 0) out.append("#".repeat(b.heading.coerceAtMost(6))).append(' ')
                        b.marker?.let { out.append(if (it.length == 1 && !it[0].isLetterOrDigit()) "-" else it).append(' ') }
                        out.append(b.text.trim()).append('\n')
                    }
                    is Block.Table -> { out.append('\n'); b.rows.forEach { out.append(row(it)).append('\n') } }
                    is Block.Sheet -> b.rows.forEach { r ->
                        if (out.length > max) return cut(out, max)
                        out.append(r.number).append(' ').append(row(r.cells)).append('\n')
                    }
                    is Block.Picture -> out.append("[picture]\n")
                }
            }
        }
        if (truncated) out.append("\n[…]")
        return cut(out, max)
    }

    private fun cut(s: StringBuilder, max: Int): String = s.toString().trim().let { if (it.length > max) it.take(max) + "\n[…]" else it }

    val hasText: Boolean get() = sections.any { s -> s.blocks.any { it is Block.Table || it is Block.Sheet || (it is Block.Paragraph && it.text.isNotBlank()) } }
}

/** Not readable; the message is for the log, the screen tells it in the user's language. */
class UnreadableDocument(message: String, val password: Boolean = false, cause: Throwable? = null) : Exception(message, cause)

object DocumentReader {
    /** Reads text, tables and pictures. Offline. Throws [UnreadableDocument]. */
    fun read(file: File): Document {
        val head = ByteArray(8)
        val n = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(-1)
        if (n < 4) throw UnreadableDocument("empty or missing file")
        try {
            return when {
                head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() -> OfficeReader(file).use { it.read() }
                // Office files with a password (and the formats before 2007) are OLE containers
                head[0] == 0xD0.toByte() && head[1] == 0xCF.toByte() ->
                    throw UnreadableDocument("old Office format or password", password = DocKind.of(file.name) != null)
                else -> PdfText.read(file)
            }
        } catch (e: UnreadableDocument) { throw e
        } catch (e: InterruptedException) { throw e   // the reader was closed
        } catch (e: Exception) {
            // some XML parsers wrap what is thrown while they run
            throw generateSequence(e as Throwable) { it.cause }.take(5).filterIsInstance<UnreadableDocument>().firstOrNull()
                ?: UnreadableDocument(e.message ?: e.javaClass.simpleName, cause = e)
        } catch (e: StackOverflowError) { throw UnreadableDocument("nested too deeply", cause = e)
        } catch (e: OutOfMemoryError) { throw UnreadableDocument("too large", cause = e) }
    }
}
