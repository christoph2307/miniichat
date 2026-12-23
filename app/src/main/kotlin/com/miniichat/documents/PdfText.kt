package com.miniichat.documents

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File

/** Text of a PDF, page by page. Scanned pages have none. */
object PdfText {
    private const val MAX_PAGES = 500

    fun read(file: File): Document = try {
        PDDocument.load(file, MemoryUsageSetting.setupMixed(32L * 1024 * 1024)).use { doc ->
            val stripper = PDFTextStripper().apply { sortByPosition = true }
            val pages = (1..minOf(doc.numberOfPages, MAX_PAGES)).map { p ->
                if (Thread.interrupted()) throw InterruptedException()
                stripper.startPage = p
                stripper.endPage = p
                val text = stripper.getText(doc)
                    // bullets from symbol fonts have no real character
                    .replace(Regex("[\\uE000-\\uF8FF]"), "•")
                    .lines().joinToString("\n") { it.trimEnd() }.trim()
                Section("Page $p", if (text.isEmpty()) emptyList() else listOf(Block.Paragraph(listOf(Run(text)))))
            }
            Document(DocKind.PDF, pages, truncated = doc.numberOfPages > MAX_PAGES)
        }
    } catch (e: InvalidPasswordException) { throw UnreadableDocument("password", password = true, cause = e) }
}
