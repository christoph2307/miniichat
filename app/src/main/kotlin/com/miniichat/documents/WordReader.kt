package com.miniichat.documents

import org.xml.sax.Attributes

internal class WordReader(private val zip: OfficeReader, private val main: String) {
    private class Style(var name: String = "", var basedOn: String? = null, var outline: Int? = null, var num: String? = null, var level: Int = 0)
    private class Level(var format: String = "decimal", var text: String = "%1.", var start: Int = 1)

    private val styles = HashMap<String, Style>()
    private var defaultStyle: String? = null
    private val numbering = HashMap<String, Map<Int, Level>>()
    private val counters = HashMap<String, IntArray>()

    fun read(): Document {
        val rels = zip.relations(main)
        rels.values.firstOrNull { it.type.endsWith("/styles") }?.let { readStyles(it.target) }
        rels.values.firstOrNull { it.type.endsWith("/numbering") }?.let { readNumbering(it.target) }
        val sections = mutableListOf(Section("", body(main)))
        // letterheads and addresses are often only there
        fun extra(type: String) = rels.values.filter { it.type.endsWith(type) }.map { body(it.target) }
            .filter { b -> b.any { it !is Block.Paragraph || it.text.isNotBlank() } }.distinct().flatten()
        val margins = extra("/header") + extra("/footer")
        if (margins.isNotEmpty()) sections += Section("Header and footer", margins)
        val notes = extra("/footnotes") + extra("/endnotes")
        if (notes.isNotEmpty()) sections += Section("Footnotes", notes)
        return Document(DocKind.WORD, sections)
    }

    private fun readStyles(part: String) = zip.parse(part, object : Xml() {
        var s: Style? = null
        override fun start(name: String, a: Attributes) {
            when (name) {
                "style" -> {
                    s = Style().also { styles[a.local("styleId").orEmpty()] = it }
                    if (a.local("type") == "paragraph" && a.local("default") == "1") defaultStyle = a.local("styleId")
                }
                "name" -> s?.name = a.local("val").orEmpty().lowercase()
                "basedOn" -> s?.basedOn = a.local("val")
                "outlineLvl" -> s?.outline = a.local("val")?.toIntOrNull()
                "numId" -> s?.num = a.local("val")
                "ilvl" -> s?.level = a.local("val")?.toIntOrNull() ?: 0
            }
        }
        override fun end(name: String) { if (name == "style") s = null }
    })

    private fun readNumbering(part: String) {
        val abstracts = HashMap<String, HashMap<Int, Level>>()
        zip.parse(part, object : Xml() {
            var levels: HashMap<Int, Level>? = null
            var level: Level? = null
            var num: String? = null
            override fun start(name: String, a: Attributes) {
                val v = a.local("val")
                when (name) {
                    "abstractNum" -> levels = HashMap<Int, Level>().also { abstracts[a.local("abstractNumId").orEmpty()] = it }
                    "num" -> { num = a.local("numId"); levels = null }
                    "abstractNumId" -> num?.let { numbering[it] = abstracts[v] ?: emptyMap() }
                    "lvl" -> level = Level().also { l -> levels?.put(a.local("ilvl")?.toIntOrNull() ?: 0, l) }
                    "numFmt" -> level?.format = v ?: "decimal"
                    "lvlText" -> level?.text = v.orEmpty()
                    "start" -> level?.start = v?.toIntOrNull() ?: 1
                }
            }
            override fun end(name: String) { if (name == "lvl") level = null }
        })
    }

    /** First value found in the style or the ones it is based on. */
    private fun <T> inherited(id: String?, get: (Style) -> T?): T? {
        var s = styles[id ?: defaultStyle]
        repeat(12) {
            val st = s ?: return null
            get(st)?.let { return it }
            s = st.basedOn?.let(styles::get)
        }
        return null
    }

    private fun headingOf(style: String?): Int = inherited(style) { s ->
        when {
            s.name == "title" -> 1
            s.name == "subtitle" -> 2
            s.name.startsWith("heading ") -> s.name.removePrefix("heading ").toIntOrNull()
            else -> s.outline?.takeIf { it < 9 }?.plus(1)
        }
    }?.coerceIn(1, 6) ?: 0

    private fun marker(num: String, level: Int): String? {
        val levels = numbering[num] ?: return null
        val l = levels[level] ?: return null
        if (l.format == "none") return null
        if (l.format == "bullet") return "•"
        val c = counters.getOrPut(num) { IntArray(10) }
        c[level] = if (c[level] == 0) l.start else c[level] + 1
        for (i in level + 1 until c.size) c[i] = 0
        return Regex("%(\\d)").replace(l.text) { m ->
            val i = m.groupValues[1].toInt() - 1
            val of = levels[i] ?: l
            count(if (c[i] == 0) of.start else c[i], of.format)
        }.ifBlank { null }
    }

    private class Par(var style: String? = null, var num: String? = null, var level: Int? = null, val runs: MutableList<Run> = mutableListOf(),
        val after: MutableList<Block> = mutableListOf())
    private class Tab(val rows: MutableList<MutableList<String>> = mutableListOf(), var cell: MutableList<Block>? = null, var span: Int = 1)

    private fun body(part: String): List<Block> {
        val rels = zip.relations(part)
        val out = mutableListOf<Block>()
        zip.parse(part, object : Xml() {
            val pars = ArrayDeque<Par>()      // text boxes: a paragraph inside a paragraph
            val tables = ArrayDeque<Tab>()
            var bold = false; var italic = false; var hidden = false
            var inRunProps = false; var inText = false
            var skip = 0                      // alternative content for old Word versions, deleted text
            var separator = false

            fun emit(b: Block) {
                val t = tables.lastOrNull()?.cell
                if (t != null) t += b else out += b
            }
            fun add(s: String) {
                val p = pars.lastOrNull() ?: return
                if (hidden || skip > 0) return
                val last = p.runs.lastOrNull()
                if (last != null && last.bold == bold && last.italic == italic) p.runs[p.runs.lastIndex] = last.copy(text = last.text + s)
                else p.runs += Run(s, bold, italic)
            }

            override fun start(name: String, a: Attributes) {
                if (skip > 0) { if (name == "Fallback") skip++; return }
                when (name) {
                    "Fallback" -> skip++
                    "p" -> pars.addLast(Par())
                    "pStyle" -> pars.lastOrNull()?.style = a.local("val")
                    "numId" -> pars.lastOrNull()?.num = a.local("val")
                    "ilvl" -> pars.lastOrNull()?.level = a.local("val")?.toIntOrNull()
                    "r" -> { bold = false; italic = false; hidden = false }
                    "rPr" -> inRunProps = true
                    "b" -> if (inRunProps) bold = a.on()
                    "i" -> if (inRunProps) italic = a.on()
                    "vanish" -> if (inRunProps) hidden = a.on()
                    "t" -> inText = true
                    "tab" -> if (!inRunProps && a.length == 0) add("\t")
                    "br", "cr" -> add("\n")
                    "noBreakHyphen" -> add("-")
                    "footnote", "endnote" -> separator = a.local("type") in setOf("separator", "continuationSeparator")
                    "footnoteReference", "endnoteReference" -> add("[${a.local("id")}]")
                    "blip" -> a.getValue(OfficeReader.REL, "embed")?.let { rels[it] }?.let { r ->
                        // after the text it is anchored in
                        val pic = Block.Picture(r.target)
                        pars.lastOrNull()?.after?.add(pic) ?: emit(pic)
                    }
                    "tbl" -> tables.addLast(Tab())
                    "tr" -> tables.lastOrNull()?.rows?.add(mutableListOf())
                    "tc" -> tables.lastOrNull()?.let { it.cell = mutableListOf(); it.span = 1 }
                    "gridSpan" -> tables.lastOrNull()?.span = a.local("val")?.toIntOrNull()?.coerceIn(1, 60) ?: 1
                }
            }

            override fun end(name: String) {
                if (skip > 0) { if (name == "Fallback") skip--; return }
                when (name) {
                    "t" -> inText = false
                    "rPr" -> inRunProps = false
                    "p" -> pars.removeLastOrNull()?.let { p -> if (!separator) { finish(p)?.let(::emit); p.after.forEach(::emit) } }
                    "tc" -> tables.lastOrNull()?.let { t ->
                        t.rows.lastOrNull()?.apply { add(plain(t.cell.orEmpty())); repeat(t.span - 1) { add("") } }
                        // pictures don't fit into a cell's text
                        val pics = t.cell.orEmpty().filterIsInstance<Block.Picture>()
                        t.cell = null
                        pics.forEach { p -> pending += p }
                    }
                    "tbl" -> tables.removeLastOrNull()?.let { t ->
                        if (t.rows.any { r -> r.any { it.isNotBlank() } }) emit(Block.Table(t.rows))
                        if (tables.isEmpty()) { pending.forEach(::emit); pending.clear() }
                    }
                }
            }
            val pending = mutableListOf<Block>()

            override fun text(s: String) { if (inText) add(s) }
        })
        return out
    }

    private fun finish(p: Par): Block.Paragraph? {
        val heading = headingOf(p.style)
        val num = (p.num ?: inherited(p.style) { it.num })?.takeIf { it != "0" }
        val level = (p.level ?: inherited(p.style) { s -> s.level.takeIf { s.num != null } } ?: 0).coerceIn(0, 8)
        if (p.runs.all { it.text.isBlank() }) return null
        return Block.Paragraph(p.runs, heading, num?.let { marker(it, level) }, if (num != null) level else 0)
    }

    private fun plain(blocks: List<Block>): String = blocks.mapNotNull { b ->
        when (b) {
            is Block.Paragraph -> (b.marker?.let { "$it " } ?: "") + b.text.trim()
            is Block.Table -> b.rows.joinToString("\n") { r -> r.filter { it.isNotBlank() }.joinToString(" · ") }
            else -> null
        }
    }.filter { it.isNotBlank() }.joinToString("\n")

    companion object {
        internal fun count(n: Int, format: String): String = when (format) {
            "lowerLetter" -> letters(n).lowercase()
            "upperLetter" -> letters(n)
            "lowerRoman" -> roman(n).lowercase()
            "upperRoman" -> roman(n)
            "decimalZero" -> n.toString().padStart(2, '0')
            else -> n.toString()
        }
        private fun letters(n: Int): String = if (n < 1) "$n" else ('A' + (n - 1) % 26).toString().repeat(((n - 1) / 26 + 1).coerceAtMost(5))
        private fun roman(n: Int): String {
            if (n !in 1..3999) return "$n"
            var v = n
            return buildString {
                listOf(1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC", 50 to "L", 40 to "XL",
                    10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I").forEach { (k, s) -> while (v >= k) { append(s); v -= k } }
            }
        }
    }
}
