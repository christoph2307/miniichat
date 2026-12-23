package com.miniichat.documents

import org.xml.sax.Attributes

/** Text, tables, pictures and speaker notes of each slide, without the original layout. */
internal class SlidesReader(private val zip: OfficeReader, private val main: String) {

    fun read(): Document {
        val rels = zip.relations(main)
        val slides = mutableListOf<String>()
        zip.parse(main, object : Xml() {
            override fun start(name: String, a: Attributes) {
                if (name == "sldId") a.getValue(OfficeReader.REL, "id")?.let { rels[it]?.target }?.let { slides += it }
            }
        })
        return Document(DocKind.POWERPOINT, slides.mapIndexed { i, s -> Section("Slide ${i + 1}", slide(s)) })
    }

    private fun slide(part: String): List<Block> {
        val rels = zip.relations(part)
        val blocks = shapes(part, rels, notes = false).toMutableList()
        // SmartArt keeps its text in a file of its own
        rels.values.filter { it.type.endsWith("/diagramData") }.forEach { blocks += shapes(it.target, emptyMap(), notes = false) }
        rels.values.firstOrNull { it.type.endsWith("/notesSlide") }?.let { n ->
            val notes = shapes(n.target, emptyMap(), notes = true).filterIsInstance<Block.Paragraph>()
            if (notes.isNotEmpty()) blocks += notes.mapIndexed { i, p ->
                p.copy(runs = p.runs.map { it.copy(italic = true) }.let { if (i == 0) listOf(Run("✎ ", italic = true)) + it else it }, marker = null, indent = 0)
            }
        }
        return blocks
    }

    private fun shapes(part: String, rels: Map<String, OfficeReader.Relation>, notes: Boolean): List<Block> {
        val titles = mutableListOf<Block>()
        val out = mutableListOf<Block>()
        zip.parse(part, object : Xml() {
            var type: String? = null          // placeholder of the current shape: title, body …
            var placeholder = false
            var runs: MutableList<Run>? = null
            var level = 0
            var marker: String? = null
            var bold = false; var italic = false; var inText = false
            var table: MutableList<List<String>>? = null
            var row: MutableList<String>? = null
            var cell: StringBuilder? = null
            var skip = 0

            override fun start(name: String, a: Attributes) {
                if (skip > 0) { if (name == "Fallback") skip++; return }
                when (name) {
                    "Fallback" -> skip++
                    "sp", "pic", "graphicFrame" -> { type = null; placeholder = false }
                    "ph" -> { placeholder = true; type = a.local("type") }
                    "p" -> { runs = mutableListOf(); level = 0; marker = if (placeholder && type in BODY) "•" else null }
                    "pPr" -> level = a.local("lvl")?.toIntOrNull()?.coerceIn(0, 8) ?: 0
                    "buNone" -> if (runs != null) marker = null
                    "buChar" -> if (runs != null) marker = "•"
                    "buAutoNum" -> if (runs != null) marker = "–"
                    "r", "fld" -> { bold = false; italic = false }
                    "rPr" -> { bold = a.local("b") in ON; italic = a.local("i") in ON }
                    "t" -> inText = true
                    "br" -> runs?.add(Run("\n"))
                    "tbl" -> table = mutableListOf()
                    "tr" -> row = mutableListOf()
                    "tc" -> cell = StringBuilder()
                    "blip" -> a.getValue(OfficeReader.REL, "embed")?.let { rels[it] }?.let { out += Block.Picture(it.target) }
                }
            }

            override fun end(name: String) {
                if (skip > 0) { if (name == "Fallback") skip--; return }
                when (name) {
                    "t" -> inText = false
                    "p" -> {
                        val r = runs.orEmpty()
                        runs = null
                        val text = r.joinToString("") { it.text }
                        val c = cell
                        when {
                            text.isBlank() -> {}
                            c != null -> { if (c.isNotEmpty()) c.append('\n'); c.append(text.trim()) }
                            // slide number, date and footer say nothing; on a notes page only the notes count
                            type in SKIPPED || (notes && type != "body") -> {}
                            type == "title" || type == "ctrTitle" -> titles += Block.Paragraph(r, heading = 1)
                            type == "subTitle" -> out += Block.Paragraph(r, heading = 3)
                            else -> out += Block.Paragraph(r, marker = marker, indent = if (marker != null) level else 0)
                        }
                    }
                    "tc" -> { row?.add(cell?.toString().orEmpty()); cell = null }
                    "tr" -> { row?.let { table?.add(it) }; row = null }
                    "tbl" -> { table?.takeIf { t -> t.any { r -> r.any { it.isNotBlank() } } }?.let { out += Block.Table(it) }; table = null }
                }
            }

            override fun text(s: String) { if (inText && skip == 0) runs?.add(Run(s, bold, italic)) }
        })
        return titles + out
    }

    private companion object {
        val BODY = setOf(null, "body", "obj")
        val SKIPPED = setOf("sldNum", "dt", "ftr", "hdr")
        val ON = setOf("1", "true")
    }
}
