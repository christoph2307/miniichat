package com.miniichat.documents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Files made with python-docx, openpyxl, python-pptx and LibreOffice. */
class DocumentReaderTest {
    private fun file(name: String) = File(javaClass.getResource("/documents/$name")!!.toURI())
    private fun read(name: String) = DocumentReader.read(file(name))
    private fun Document.paragraphs() = sections.flatMap { it.blocks }.filterIsInstance<Block.Paragraph>()

    private val before = Locale.getDefault()
    @Before fun german() = Locale.setDefault(Locale.GERMANY)
    @After fun restore() = Locale.setDefault(before)

    @Test fun word() {
        val d = read("sample.docx")
        val p = d.paragraphs()
        assertEquals(DocKind.WORD, d.kind)
        assertEquals(1, p.first { it.text == "Angebot Küche" }.heading)
        assertEquals(1, p.first { it.text == "Umfang" }.heading)
        assertEquals(listOf(Run("Der Preis ist "), Run("verbindlich", bold = true), Run(" bis Ende März.")), p.first { it.text.startsWith("Der Preis") }.runs)
        assertEquals(listOf("•", "•"), listOf("Schränke", "Arbeitsplatte").map { t -> p.first { it.text == t }.marker })
        assertEquals(listOf("1.", "2.", "3."), listOf("Aufmaß", "Lieferung", "Montage").map { t -> p.first { it.text == t }.marker })
        val table = d.sections[0].blocks.filterIsInstance<Block.Table>().single()
        assertEquals(listOf("Schrank", "4", "1.200 €"), table.rows[1])
        assertEquals("4.800 €", table.rows[2][2])
        assertEquals("word/media/image1.png", d.sections[0].blocks.filterIsInstance<Block.Picture>().single().entry)
        assertTrue(d.asText().contains("Tischlerei Beispiel GmbH"))
        assertTrue(d.asText().contains("| Schrank | 4 | 1.200 € |"))
    }

    @Test fun excel() {
        val d = read("sample.xlsx")
        assertEquals(listOf("Kosten", "Zweites"), d.sections.map { it.title })   // the hidden sheet stays hidden
        val rows = (d.sections[0].blocks.single() as Block.Sheet).rows.associate { it.number to it.cells }
        assertEquals(listOf("05.03.2026", "Farbe", "1.234,50 €", "25%", "✓"), rows[2])
        assertEquals(listOf("06.03.2026 14:30", "Lack", "-0,3", "1", "✗"), rows[3])
        assertEquals("=SUM(C2:C3)", rows[6]!![2])     // never calculated
        assertEquals("weit rechts", rows[7]!![27])
        assertEquals("Hallo", (d.sections[1].blocks.single() as Block.Sheet).rows.single().cells[1])
        assertEquals("AB", ExcelReader.columnName(27))
    }

    @Test fun calculatedFormulas() {
        val rows = (read("calculated.xlsx").sections[0].blocks.single() as Block.Sheet).rows
        assertEquals("1234,2", rows.first { it.number == 6 }.cells[2].replace(".", "").substringBefore("0 €"))
    }

    @Test fun numberFormats() {
        val f = CellFormat(Locale.US)
        assertEquals("1,234.50", f.number("1234.5", "#,##0.00"))
        assertEquals("(5)", f.number("-5", "#,##0;(#,##0)"))
        assertEquals("-", f.number("0", "0;-0;\"-\""))
        assertEquals("12.5%", f.number("0.125", "0.0%"))
        assertEquals("$3.00", f.number("3", "[$$-409]0.00"))
        assertEquals("25:30", f.number("1.0625", "[h]:mm"))
        assertEquals("14:30", f.number("0.6041666667", "h:mm"))
        assertEquals("0.3", f.number("0.30000000000000004", ""))
        assertEquals("1500000", f.number("1500000", "General"))
        assertEquals("kaputt", f.number("kaputt", "0"))
    }

    @Test fun powerPoint() {
        val d = read("sample.pptx")
        assertEquals(2, d.sections.size)
        val p = d.sections[0].blocks.filterIsInstance<Block.Paragraph>()
        assertEquals(listOf("Projektstart", "Ziele", "Kosten senken", "✎ Kurz halten"), p.map { it.text })
        assertEquals(1, p[0].heading)
        assertEquals(1, p[2].indent)
        assertEquals(listOf(listOf("Jahr", "Umsatz"), listOf("2026", "10")), d.sections[1].blocks.filterIsInstance<Block.Table>().single().rows)
        assertEquals(1, d.sections[1].blocks.filterIsInstance<Block.Picture>().size)
    }

    @Test fun pdf() {
        val d = read("sample.pdf")
        assertEquals(DocKind.PDF, d.kind)
        val text = d.asText()
        listOf("Angebot Küche", "verbindlich", "• Schränke", "Aufmaß", "1.200 €").forEach { assertTrue("$it in $text", text.contains(it)) }
    }

    @Test fun lockedPdf() {
        try { read("locked.pdf"); fail() } catch (e: UnreadableDocument) { assertTrue(e.password) }
    }

    @Test fun textIsLimited() {
        val t = read("sample.docx").asText(50)
        assertTrue(t.length < 60 && t.endsWith("[…]"))
    }

    private fun zip(vararg parts: Pair<String, String>): File = File.createTempFile("doc", ".docx").apply {
        deleteOnExit()
        ZipOutputStream(outputStream()).use { z -> parts.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
    }
    private val rels = "_rels/.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="a" Type="x/officeDocument" Target="word/document.xml"/></Relationships>"""

    @Test fun entitiesAreRefused() {
        val f = zip(rels, "word/document.xml" to """<!DOCTYPE d [<!ENTITY a SYSTEM "file:///etc/passwd">]><w:document xmlns:w="w"><w:body><w:p><w:r><w:t>&a;</w:t></w:r></w:p></w:body></w:document>""")
        try { DocumentReader.read(f); fail() } catch (e: UnreadableDocument) { assertEquals("DTD", e.message) }
    }

    @Test fun hugeSheetIsCut() {
        val ns = "xmlns:r=\"${OfficeReader.REL}\""
        val f = zip("_rels/.rels" to rels.second.replace("word/document.xml", "xl/workbook.xml"),
            "xl/workbook.xml" to "<workbook $ns><sheets><sheet name=\"A\" r:id=\"r1\"/></sheets></workbook>",
            "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="r1" Type="x/worksheet" Target="/xl/s.xml"/></Relationships>""",
            "xl/s.xml" to "<worksheet><sheetData>" + "<row><c><v>7</v></c></row>".repeat(30_000) + "</sheetData></worksheet>")
        val d = DocumentReader.read(f)
        assertTrue(d.truncated)
        assertEquals(ExcelReader.MAX_ROWS, (d.sections[0].blocks[0] as Block.Sheet).rows.size)
    }

    @Test fun damagedFiles() {
        val cut = File.createTempFile("cut", ".docx").apply { deleteOnExit(); writeBytes(file("sample.docx").readBytes().copyOf(9000)) }
        val none = File.createTempFile("none", ".pdf").apply { deleteOnExit(); writeText("this is no document") }
        val other = zip("a.txt" to "hello")
        for (f in listOf(cut, none, other, File("missing.pdf"))) {
            try { DocumentReader.read(f); fail(f.name) } catch (e: UnreadableDocument) { assertFalse(e.password) }
        }
    }

    @Test fun kinds() {
        assertEquals(DocKind.WORD, DocKind.of("Brief.DOCX", "application/octet-stream"))
        assertEquals(DocKind.PDF, DocKind.of("rechnung", "application/pdf; name=x"))
        assertEquals(null, DocKind.of("alt.doc", "application/msword"))
    }
}
