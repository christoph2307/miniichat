package com.miniichat.documents

import com.miniichat.util.tr
import android.content.Context
import android.net.Uri
import com.miniichat.data.Attachment
import com.miniichat.util.AppLog
import com.miniichat.util.AttachmentLoader
import com.miniichat.util.AttachmentTooLargeException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * Files attached to chats, kept in the app: access to another app's file ends with the app or
 * its download folder, and a chat must stay readable offline.
 */
class DocumentFiles(private val context: Context) {
    private val dir = File(context.filesDir, "attachments")
    private val unlockedDir = File(context.cacheDir, "unlocked")
    private val texts = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 12
    }

    init { PDFBoxResourceLoader.init(context) }

    /** Copies the content behind [uri] into the app. Throws [AttachmentTooLargeException]. */
    fun keep(uri: Uri): Attachment {
        val (name, _) = AttachmentLoader.queryNameSize(context.contentResolver, uri)
        val mime = context.contentResolver.getType(uri).orEmpty()
        return context.contentResolver.openInputStream(uri).use { keep(requireNotNull(it) { "cannot open $uri" }, name, mime) }
    }

    fun keep(input: InputStream, name: String, mimeType: String): Attachment {
        val kind = DocKind.of(name, mimeType)
        // the name ends in what it is, also when the sending app gave none
        val shown = name.substringAfterLast('/').ifBlank { "file" }.let { if (kind != null && DocKind.of(it) == null) "$it.${kind.extensions.first()}" else it }
        val folder = File(dir, UUID.randomUUID().toString()).apply { mkdirs() }
        val file = File(folder, shown.replace(Regex("[^\\p{L}\\p{N}._ ()-]"), "_").trim().trimStart('.').takeLast(100).ifBlank { "file" })
        try {
            file.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_BYTES) throw AttachmentTooLargeException(MAX_BYTES)
                    out.write(buf, 0, n)
                }
            }
        } catch (e: Throwable) { folder.deleteRecursively(); throw e }
        return Attachment(type = "file", uri = Uri.fromFile(file).toString(),
            mimeType = mimeType.ifBlank { kind?.mimeType ?: "application/octet-stream" }, name = shown, sizeBytes = file.length())
    }

    /** The attachment as a file; one from an older chat is copied first. null: no longer there. */
    fun fileOf(att: Attachment): File? {
        val uri = Uri.parse(att.uri)
        if (uri.scheme == "file" || uri.scheme == null) return File(uri.path ?: return null).takeIf { it.exists() }
        return runCatching { File(Uri.parse(keep(uri).uri).path!!) }.getOrNull()
    }

    /** Text for the AI; says so when there is none. */
    fun textOf(att: Attachment, max: Int): String {
        val text = synchronized(texts) { texts[att.uri] } ?: run {
            val file = fileOf(att) ?: return tr("(file no longer available)", "(Datei nicht mehr vorhanden)")
            try {
                (if (TextFile.matches(att.name, att.mimeType)) TextFile.read(file, att.name, att.mimeType).take(MAX_TEXT)
                else DocumentReader.read(file).let { d -> if (d.hasText) d.asText(MAX_TEXT) else "" })
                    .also { synchronized(texts) { texts[att.uri] = it } }
            } catch (e: UnreadableDocument) {
                AppLog.e("document not readable", e)
                return if (e.password) tr("(password-protected, content not readable)", "(passwortgeschützt, Inhalt nicht lesbar)") else tr("(content not readable)", "(Inhalt nicht lesbar)")
            } catch (e: Exception) {   // one bad file must not stop the search index
                AppLog.e("file not readable", e)
                return tr("(content not readable)", "(Inhalt nicht lesbar)")
            }
        }
        return if (text.isBlank()) tr("(no text inside, probably scanned pages)", "(kein Text enthalten, vermutlich eingescannte Seiten)") else if (text.length > max) text.take(max) + "\n[…]" else text
    }

    /** Only the text, null when there is none. */
    fun fullText(att: Attachment): String? = textOf(att, Int.MAX_VALUE).takeIf { synchronized(texts) { texts[att.uri] }?.isNotBlank() == true }

    /** Text of a mail attachment, null when it is no document or has none. */
    fun textOf(name: String, mimeType: String, bytes: ByteArray, max: Int): String? {
        val kind = DocKind.of(name, mimeType) ?: return null
        val tmp = File.createTempFile("mail", "." + kind.extensions.first(), context.cacheDir)
        return try {
            tmp.writeBytes(bytes)
            DocumentReader.read(tmp).takeIf { it.hasText }?.asText(max)
        } catch (e: Exception) { AppLog.e("mail attachment not readable", e); null
        } finally { tmp.delete() }
    }

    /** Whether Android can show the pages (not with a password). */
    fun canDraw(pdf: File): Boolean = runCatching {
        android.os.ParcelFileDescriptor.open(pdf, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { android.graphics.pdf.PdfRenderer(it).close() }
    }.isSuccess

    /** A PDF without its password, in the cache until the reader closes. null: wrong password. */
    fun unlock(file: File, password: String): File? = try {
        PDDocument.load(file, password).use { doc ->
            doc.isAllSecurityToBeRemoved = true
            unlockedDir.mkdirs()
            File(unlockedDir, UUID.randomUUID().toString() + ".pdf").also { doc.save(it) }
        }
    } catch (_: InvalidPasswordException) { null }

    fun forgetUnlocked() { unlockedDir.deleteRecursively() }

    /** Deletes files no chat or draft refers to. New ones stay: they may be on their way into a draft. */
    fun deleteUnused(used: Set<String>) {
        val old = System.currentTimeMillis() - 24 * 3_600_000L
        dir.listFiles()?.forEach { folder ->
            val files = folder.listFiles().orEmpty()
            if (folder.lastModified() < old && files.none { it.absolutePath in used }) folder.deleteRecursively()
        }
    }

    companion object {
        const val MAX_BYTES = 50L * 1024 * 1024
        private const val MAX_TEXT = 400_000
    }
}
