package com.miniichat.importer

import com.miniichat.util.tr
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.zip.ZipInputStream

/** One document of an Outline export (TextBundle format). */
data class BundleDoc(
    /** Folder path inside the export: "Collection/Parent" ("" at the top). */
    val folder: String,
    /** Path of the bundle in the export, e.g. "Collection/Parent/Child.textbundle". */
    val bundlePath: String,
    val title: String,
    val markdown: String,
    /** "assets/x.png" → bytes */
    val assets: Map<String, ByteArray>,
    val sourceUrl: String?
)

/**
 * Reads Outline exports in the TextBundle format: a zip of `<Title>.textbundle/` folders
 * (`text.markdown`, `info.json`, `assets/…`), child documents in a folder named like the parent;
 * also `.textpack` files (a zipped bundle), on their own or inside the zip.
 */
object TextBundleImport {
    const val MAX_TOTAL = 300L * 1024 * 1024
    private val TEXT_NAMES = listOf("text.markdown", "text.md", "text.txt")
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "bmp", "heic")

    class TooLarge : Exception(tr("The export is too large", "Der Export ist zu groß"))

    /** All entries of a zip (nested .textpack files unpacked in place). Unsafe paths are skipped. */
    fun entries(input: InputStream, prefix: String = "", budget: LongArray = longArrayOf(MAX_TOTAL)): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                val name = e.name.replace('\\', '/').trimStart('/')
                if (name.split('/').any { it == ".." } || name.startsWith("__MACOSX/") || name.substringAfterLast('/').startsWith("._")) continue
                val bytes = zip.readBytes()
                budget[0] -= bytes.size
                if (budget[0] < 0) throw TooLarge()
                val path = prefix + name
                if (path.endsWith(".textpack", ignoreCase = true)) {
                    // a zipped bundle: its content becomes "<Title>.textbundle/…" (or is one already)
                    val inner = entries(ByteArrayInputStream(bytes), "", budget)
                    val bundle = path.dropLast(".textpack".length) + ".textbundle/"
                    inner.forEach { (k, v) -> out[if (k.contains(".textbundle/")) prefix + parentOf(name) + k else bundle + k] = v }
                } else out[path] = bytes
            }
        }
        return out
    }

    private fun parentOf(path: String) = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }

    /** Group the entries into documents. [fallbackTitle] names a bundle that sits at the top of a .textpack. */
    fun documents(entries: Map<String, ByteArray>, fallbackTitle: String = "Outline"): List<BundleDoc> {
        val roots = LinkedHashSet<String>()
        for (k in entries.keys) {
            val i = k.indexOf(".textbundle/")
            if (i >= 0) roots += k.substring(0, i + ".textbundle".length)
            else if (k.substringAfterLast('/') in TEXT_NAMES && !k.contains('/')) roots += ""   // bare textpack content
        }
        return roots.mapNotNull { root ->
            val base = if (root.isEmpty()) "" else "$root/"
            val textKey = TEXT_NAMES.map { base + it }.firstOrNull { it in entries } ?: return@mapNotNull null
            val info = entries[base + "info.json"]?.toString(Charsets.UTF_8)
            val source = info?.let { Regex("\"sourceURL\"\\s*:\\s*\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
            val name = root.substringAfterLast('/').removeSuffix(".textbundle").ifBlank { fallbackTitle }
            val folder = root.substringBeforeLast('/', "").let { if (root.contains('/')) it else "" }
            val assets = entries.filterKeys { it.startsWith(base + "assets/") }.mapKeys { it.key.removePrefix(base) }
            BundleDoc(folder, root, name, entries[textKey]!!.toString(Charsets.UTF_8), assets, source)
        }.sortedBy { it.bundlePath.count { c -> c == '/' } }
    }

    fun isImage(name: String) = name.substringAfterLast('.', "").lowercase() in IMAGE_EXT

    /** Resolve a relative link of [from] (a bundle path) to a bundle path ("…/X.textbundle"), or null. */
    fun resolveBundleLink(from: String, url: String): String? {
        val decoded = runCatching { URLDecoder.decode(url.replace("+", "%2B"), "UTF-8") }.getOrDefault(url)
        if (!decoded.contains(".textbundle")) return null
        val target = decoded.substringBefore(".textbundle") + ".textbundle"
        // links are written relative to "<bundle>/text.markdown" (Outline drops the first "." of "../")
        val parts = (from + "/text.markdown").split('/').dropLast(1).toMutableList()
        val rel = target.removePrefix("./").let { if (it.startsWith("/..")) it.drop(1) else it }
        for (seg in rel.split('/')) when (seg) {
            "", "." -> {}
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
            else -> parts += seg
        }
        return parts.joinToString("/")
    }

    /**
     * Markdown for the wiki: asset references become `![[stored name]]`, links to other documents
     * of the export become `[[Title|text]]`; the leading "# Title" and Outline's empty-line
     * markers ("\" lines) are removed.
     */
    fun convert(doc: BundleDoc, assetNames: Map<String, String>, titleOf: (String) -> String?): String {
        var text = doc.markdown.replace("\r\n", "\n")
        val lines = text.lines().toMutableList()
        val first = lines.indexOfFirst { it.isNotBlank() }
        if (first >= 0 && lines[first].trim().removePrefix("#").trim().equals(doc.title.trim(), ignoreCase = true) && lines[first].startsWith("# "))
            lines.removeAt(first)
        text = lines.filterNot { it.trim() == "\\" }.joinToString("\n")
        val link = Regex("(!?)\\[([^\\]]*)]\\(<?([^)\\s>]+)>?(?:\\s+\"[^\"]*\")?\\)")
        text = link.replace(text) { m ->
            val (bang, label, url) = m.destructured
            val decoded = runCatching { URLDecoder.decode(url.replace("+", "%2B"), "UTF-8") }.getOrDefault(url).removePrefix("./")
            when {
                decoded.startsWith("assets/") -> assetNames[decoded]?.let { "![[$it]]" } ?: m.value
                else -> resolveBundleLink(doc.bundlePath, url)?.let(titleOf)?.let { t ->
                    if (label.isBlank() || label == t) "[[$t]]" else "[[$t|$label]]"
                } ?: (if (bang.isEmpty()) m.value else m.value)
            }
        }
        return text.replace(Regex("\n{3,}"), "\n\n").trim()
    }
}
