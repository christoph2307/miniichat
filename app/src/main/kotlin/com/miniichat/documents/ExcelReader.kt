package com.miniichat.documents

import org.xml.sax.Attributes
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** The cells as Excel last calculated them, with the common number and date formats. */
internal class ExcelReader(private val zip: OfficeReader, private val main: String, locale: Locale = Locale.getDefault()) {
    private val strings = ArrayList<String>()
    private val formats = ArrayList<String>()      // number format of each cell style
    private var date1904 = false
    private val format = CellFormat(locale)
    private var truncated = false

    fun read(): Document {
        val rels = zip.relations(main)
        class Entry(val name: String, val part: String)
        val sheets = mutableListOf<Entry>()
        zip.parse(main, object : Xml() {
            override fun start(name: String, a: Attributes) {
                when (name) {
                    "workbookPr" -> date1904 = a.local("date1904") in setOf("1", "true")
                    "sheet" -> {
                        val part = rels[a.getValue(OfficeReader.REL, "id")]?.target ?: return
                        if (a.local("state").orEmpty().contains("idden")) return
                        sheets += Entry(a.local("name").orEmpty(), part)
                    }
                }
            }
        })
        rels.values.firstOrNull { it.type.endsWith("/sharedStrings") }?.let { readStrings(it.target) }
        rels.values.firstOrNull { it.type.endsWith("/styles") }?.let { readStyles(it.target) }
        return Document(DocKind.EXCEL, sheets.filter { "/chartsheets/" !in it.part }.map { Section(it.name, listOf(sheet(it.part))) }, truncated)
    }

    private fun readStrings(part: String) = zip.parse(part, object : Xml() {
        val s = StringBuilder(); var inText = false; var phonetic = false
        override fun start(name: String, a: Attributes) {
            when (name) { "si" -> s.setLength(0); "t" -> inText = !phonetic; "rPh" -> phonetic = true }
        }
        override fun end(name: String) {
            when (name) { "si" -> strings += s.toString(); "t" -> inText = false; "rPh" -> phonetic = false }
        }
        override fun text(s: String) { if (inText) this.s.append(s) }
    })

    private fun readStyles(part: String) {
        val custom = HashMap<Int, String>()
        zip.parse(part, object : Xml() {
            var inCells = false
            override fun start(name: String, a: Attributes) {
                when (name) {
                    "numFmt" -> a.local("numFmtId")?.toIntOrNull()?.let { custom[it] = a.local("formatCode").orEmpty() }
                    "cellXfs" -> inCells = true
                    "xf" -> if (inCells) {
                        val id = a.local("numFmtId")?.toIntOrNull() ?: 0
                        formats += custom[id] ?: CellFormat.BUILT_IN[id] ?: ""
                    }
                }
            }
            override fun end(name: String) { if (name == "cellXfs") inCells = false }
        })
    }

    private fun sheet(part: String): Block.Sheet {
        val rows = ArrayList<Block.Sheet.Row>()
        var columns = 0
        zip.parse(part, object : Xml() {
            var number = 0; var col = -1; var type = ""; var style = 0
            var cells = ArrayList<String>()
            val value = StringBuilder(); val formula = StringBuilder()
            var target: StringBuilder? = null
            var phonetic = false

            override fun start(name: String, a: Attributes) {
                when (name) {
                    "row" -> { number = a.local("r")?.toIntOrNull() ?: (number + 1); cells = ArrayList(); col = -1 }
                    "c" -> {
                        col = a.local("r")?.let(::column) ?: (col + 1)
                        type = a.local("t").orEmpty(); style = a.local("s")?.toIntOrNull() ?: 0
                        value.setLength(0); formula.setLength(0)
                    }
                    "rPh" -> phonetic = true
                    "v", "t" -> target = if (phonetic) null else value
                    "f" -> target = formula
                }
            }
            override fun text(s: String) { target?.append(s) }
            override fun end(name: String) {
                when (name) {
                    "v", "t", "f" -> target = null
                    "rPh" -> phonetic = false
                    "c" -> {
                        val t = show(type, value.toString(), formula.toString(), formats.getOrElse(style) { "" })
                        if (t.isNotEmpty()) {
                            if (col >= MAX_COLUMNS) truncated = true
                            else { while (cells.size < col) cells += ""; cells += t }
                        }
                    }
                    "row" -> if (cells.isNotEmpty()) {
                        if (rows.size >= MAX_ROWS) { truncated = true; throw Stop }
                        columns = maxOf(columns, cells.size)
                        rows += Block.Sheet.Row(number, cells)
                    }
                }
            }
        })
        return Block.Sheet(rows, columns)
    }

    private fun show(type: String, v: String, formula: String, code: String): String = when {
        type == "inlineStr" || type == "str" || type == "e" -> v
        // never calculated: files made by programs
        v.isEmpty() -> if (formula.isNotEmpty()) "=$formula" else ""
        type == "s" -> v.trim().toIntOrNull()?.let(strings::getOrNull).orEmpty()
        type == "b" -> if (v.trim() == "1") "✓" else "✗"
        type == "d" -> v
        else -> format.number(v.trim(), code, date1904)
    }

    companion object {
        const val MAX_ROWS = 20_000
        const val MAX_COLUMNS = 256
        /** "AB12" → 27 */
        internal fun column(ref: String): Int = ref.takeWhile { it.isLetter() }.fold(0) { n, c -> n * 26 + (c.uppercaseChar() - 'A' + 1) } - 1
        /** 27 → "AB" */
        fun columnName(i: Int): String { var n = i + 1; val s = StringBuilder(); while (n > 0) { s.insert(0, 'A' + (n - 1) % 26); n = (n - 1) / 26 }; return s.toString() }
    }
}

/** Number formats: decimals, thousands, percent, currency, dates and times. Everything else is shown as a plain number. */
internal class CellFormat(private val locale: Locale) {
    private val symbols = DecimalFormatSymbols.getInstance(locale)

    fun number(raw: String, code: String, date1904: Boolean = false): String {
        val n = raw.toBigDecimalOrNull() ?: return raw
        // sections: positive;negative;zero
        val sections = split(code)
        val negative = n.signum() < 0 && sections.size > 1
        val section = if (negative) sections[1] else if (n.signum() == 0 && sections.size > 2) sections[2] else sections[0]
        val plain = section.replace(Regex("\"[^\"]*\"|\\\\.|_.|\\*.|\\[[^]]*]"), "")
        if (code.isBlank() || section.contains("General", ignoreCase = true) || section.trim() == "@") return general(n)
        if (plain.any { it in "yYdD" } || (plain.any { it in "hHsS" }) || Regex("(?i)\\[(h+|m+|s+)]").containsMatchIn(section)) {
            return date(n, section, plain, date1904)
        }
        if (plain.none { it == '0' || it == '#' || it == '?' } || 'E' in plain || '/' in plain) {
            // only fixed text, for example "-" for zero
            return if (plain.none { it in "0#?" } && section.isNotBlank()) literal(section).ifBlank { general(n) } else general(n)
        }
        val decimals = plain.substringAfter('.', "").takeWhile { it in "0#?" }
        val v = (if (negative) n.abs() else n).let { if ('%' in plain) it.movePointRight(2) else it }
        val pattern = (if (Regex("[#0?],[#0?]").containsMatchIn(plain)) "#,##0" else "0") +
            (if (decimals.isEmpty()) "" else "." + decimals.replace('?', '#'))
        val digits = DecimalFormat(pattern, symbols).apply { roundingMode = RoundingMode.HALF_UP }.format(v)
        val first = section.indexOfFirst { it in "0#?" }
        val last = section.indexOfLast { it in "0#?" }
        return (literal(section.substring(0, first)) + digits + literal(section.substring(last + 1))).trim()
    }

    private fun split(code: String): List<String> {
        val out = mutableListOf(StringBuilder()); var quoted = false
        for (c in code) { if (c == '"') quoted = !quoted; if (c == ';' && !quoted) out += StringBuilder() else out.last().append(c) }
        return out.map { it.toString() }
    }

    /** Fixed text of a format: quoted, escaped, currency symbols, signs. */
    private fun literal(s: String): String {
        val out = StringBuilder(); var i = 0
        while (i < s.length) {
            when (val c = s[i]) {
                '"' -> { val e = s.indexOf('"', i + 1).let { if (it < 0) s.length else it }; out.append(s, i + 1, e); i = e }
                '\\' -> { if (i + 1 < s.length) out.append(s[i + 1]); i++ }
                '_', '*' -> { if (c == '_') out.append(' '); i++ }
                '[' -> { val e = s.indexOf(']', i).let { if (it < 0) s.length else it }
                    val inner = s.substring(i + 1, e); if (inner.startsWith("$")) out.append(inner.drop(1).substringBefore('-')); i = e }
                '0', '#', '?', ',', '.' -> {}
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    /** 0.30000000000000004 → 0.3 */
    private fun general(n: BigDecimal): String {
        val r = n.round(MathContext(11)).stripTrailingZeros()
        if (r.signum() != 0 && (r.precision() - r.scale() > 15 || r.precision() - r.scale() < -8)) return r.toString().replace('.', symbols.decimalSeparator)
        return (if (r.scale() < 0) r.setScale(0) else r).toPlainString().replace('.', symbols.decimalSeparator)
    }

    private fun date(n: BigDecimal, section: String, plain: String, date1904: Boolean): String {
        val seconds = n.multiply(BigDecimal(86_400)).setScale(0, RoundingMode.HALF_UP).toLong()
        val showSeconds = plain.any { it in "sS" }
        if (Regex("(?i)\\[h+]").containsMatchIn(section)) {   // durations over 24 h
            val a = kotlin.math.abs(seconds)
            return (if (seconds < 0) "-" else "") + "%d:%02d".format(a / 3600, a % 3600 / 60) + if (showSeconds) ":%02d".format(a % 60) else ""
        }
        val days = Math.floorDiv(seconds, 86_400L)
        if (days < 0 || days > 2_958_465) return general(n)
        // Excel believes that 29 February 1900 existed
        val start = if (date1904) LocalDateTime.of(1904, 1, 1, 0, 0) else LocalDateTime.of(1899, 12, if (days in 1..59) 31 else 30, 0, 0)
        val t = start.plusSeconds(seconds)
        val hasTime = plain.any { it in "hHsS" }
        val hasDay = plain.any { it in "dD" }
        val hasYear = plain.any { it in "yY" }
        val time = DateTimeFormatter.ofPattern(if (showSeconds) "HH:mm:ss" else "HH:mm", locale)
        val day = when {
            hasDay && hasYear || !hasTime && !hasDay && !hasYear -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
            hasDay -> DateTimeFormatter.ofPattern("d MMM", locale)
            else -> DateTimeFormatter.ofPattern("MMM yyyy", locale)
        }
        return when {
            !hasTime -> t.format(day)
            !hasDay && !hasYear -> t.format(time)
            else -> t.format(day) + " " + t.format(time)
        }
    }

    companion object {
        val BUILT_IN = mapOf(1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00", 9 to "0%", 10 to "0.00%", 11 to "0.00E+00",
            14 to "dd.mm.yyyy", 15 to "d-mmm-yy", 16 to "d-mmm", 17 to "mmm-yy", 18 to "h:mm", 19 to "h:mm:ss", 20 to "h:mm", 21 to "h:mm:ss",
            22 to "d.m.yy h:mm", 37 to "#,##0", 38 to "#,##0", 39 to "#,##0.00", 40 to "#,##0.00", 41 to "#,##0", 42 to "#,##0", 43 to "#,##0.00",
            44 to "#,##0.00", 45 to "mm:ss", 46 to "[h]:mm:ss", 47 to "mm:ss")
    }
}
