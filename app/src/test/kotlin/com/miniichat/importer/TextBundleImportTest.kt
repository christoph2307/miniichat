package com.miniichat.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TextBundleImportTest {
    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return bos.toByteArray()
    }
    private fun t(s: String) = s.toByteArray()
    private val info = t("""{"version":2,"type":"net.daringfireball.markdown","creatorIdentifier":"com.getoutline.outline","sourceURL":"https://wiki.firma.de/doc/pumpe-abc123"}""")

    @Test fun collectionExport() {
        val png = byteArrayOf(1, 2, 3)
        val data = zip(
            "Technik/Pumpe.textbundle/text.markdown" to t("# Pumpe\n\nSiehe [Datenblatt](./../Pumpe/Daten%20Blatt.textbundle) und\n\n\\\n![Bild](assets/foto%201.png)\n[Angebot.pdf](assets/Angebot.pdf)\n"),
            "Technik/Pumpe.textbundle/info.json" to info,
            "Technik/Pumpe.textbundle/assets/foto 1.png" to png,
            "Technik/Pumpe.textbundle/assets/Angebot.pdf" to t("%PDF"),
            "Technik/Pumpe/Daten Blatt.textbundle/text.markdown" to t("# Daten Blatt\n\nZurück zu [Pumpe](./../../Pumpe.textbundle)"),
            "../evil.textbundle/text.markdown" to t("x"),
            "__MACOSX/._x" to t("x")
        )
        val docs = TextBundleImport.documents(TextBundleImport.entries(ByteArrayInputStream(data)))
        assertEquals(listOf("Pumpe", "Daten Blatt"), docs.map { it.title })
        assertEquals(listOf("Technik", "Technik/Pumpe"), docs.map { it.folder })
        assertEquals("https://wiki.firma.de/doc/pumpe-abc123", docs[0].sourceUrl)
        assertTrue(png.contentEquals(docs[0].assets["assets/foto 1.png"]))

        val titles = docs.associate { it.bundlePath to it.title + " (Outline)" }
        val md = TextBundleImport.convert(docs[0], mapOf("assets/foto 1.png" to "foto_1.png", "assets/Angebot.pdf" to "Angebot.pdf")) { titles[it] }
        assertEquals("Siehe [[Daten Blatt (Outline)|Datenblatt]] und\n\n![[foto_1.png]]\n![[Angebot.pdf]]", md)
        val md2 = TextBundleImport.convert(docs[1], emptyMap()) { titles[it] }
        assertEquals("Zurück zu [[Pumpe (Outline)|Pumpe]]", md2)
    }

    @Test fun textpacks() {
        // a single document exported as .textpack (flat), and one wrapped inside a zip
        val flat = zip("text.markdown" to t("# Notiz\n\nInhalt"), "info.json" to info)
        val docs = TextBundleImport.documents(TextBundleImport.entries(ByteArrayInputStream(flat)), fallbackTitle = "Notiz")
        assertEquals(listOf("Notiz"), docs.map { it.title })
        assertEquals("Inhalt", TextBundleImport.convert(docs[0], emptyMap()) { null })

        val wrapped = zip("Plan.textbundle/text.markdown" to t("Text"), "Plan.textbundle/assets/a.png" to byteArrayOf(9))
        val outer = zip("Coll/Plan.textpack" to wrapped, "Coll/Flach.textpack" to flat)
        val d2 = TextBundleImport.documents(TextBundleImport.entries(ByteArrayInputStream(outer)))
        assertEquals(setOf("Coll/Plan.textbundle", "Coll/Flach.textbundle"), d2.map { it.bundlePath }.toSet())
        assertEquals(setOf("Coll"), d2.map { it.folder }.toSet())
        assertEquals(1, d2.first { it.title == "Plan" }.assets.size)
    }
}
