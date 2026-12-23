package com.miniichat.documents

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.ext.DefaultHandler2
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.StringReader
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

/** docx, xlsx and pptx (ZIP archives with XML) without an office library. */
class OfficeReader(file: File) : Closeable {
    private val zip = ZipFile(file)
    override fun close() = zip.close()

    fun read(): Document {
        val root = relations("").values.firstOrNull { it.type.endsWith("/officeDocument") }?.target
        return when {
            root == null -> throw UnreadableDocument("not an Office file")
            root.startsWith("word/") -> WordReader(this, root).read()
            root.startsWith("xl/") -> ExcelReader(this, root).read()
            root.startsWith("ppt/") -> SlidesReader(this, root).read()
            else -> throw UnreadableDocument("unknown Office file: $root")
        }
    }

    class Relation(val type: String, val target: String)

    fun has(name: String) = zip.getEntry(name) != null

    fun open(name: String): InputStream? = zip.getEntry(name)?.let { Limited(zip.getInputStream(it), MAX_ENTRY_BYTES) }

    /** Relations of a part ("" = of the whole file), with full paths; links to the web are left out. */
    fun relations(part: String): Map<String, Relation> {
        val dir = part.substringBeforeLast('/', "")
        val out = LinkedHashMap<String, Relation>()
        parse((if (dir.isEmpty()) "" else "$dir/") + "_rels/" + part.substringAfterLast('/') + ".rels", object : Xml() {
            override fun start(name: String, a: Attributes) {
                if (name != "Relationship" || a.getValue("TargetMode") == "External") return
                out[a.getValue("Id") ?: return] = Relation(a.getValue("Type").orEmpty(), resolve(dir, a.getValue("Target").orEmpty()))
            }
        })
        return out
    }

    /** Runs [handler] over a part. A missing part is fine: most of them are optional. */
    fun parse(name: String, handler: Xml) {
        val stream = open(name) ?: return
        try {
            stream.use {
                val reader = FACTORY.newSAXParser().xmlReader
                reader.contentHandler = handler
                reader.entityResolver = handler
                reader.errorHandler = handler
                reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
                reader.parse(InputSource(it))
            }
        } catch (_: Xml.Stop) {}
    }

    /** Counts what is unpacked: a small file must not fill the memory. */
    private class Limited(s: InputStream, private var left: Long) : FilterInputStream(s) {
        private fun count(n: Int): Int { if (n > 0) { left -= n; if (left < 0) throw UnreadableDocument("too large") }; return n }
        override fun read(): Int = super.read().also { if (it >= 0) count(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = count(super.read(b, off, len))
    }

    companion object {
        private const val MAX_ENTRY_BYTES = 200L * 1024 * 1024
        private val FACTORY: SAXParserFactory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

        internal fun resolve(dir: String, target: String): String {
            if (target.startsWith("/")) return target.drop(1)
            val parts = dir.split('/').filter { it.isNotEmpty() }.toMutableList()
            for (p in target.split('/')) when (p) { ".." -> parts.removeLastOrNull(); ".", "" -> {}; else -> parts += p }
            return parts.joinToString("/")
        }
    }
}

/** SAX with local names only. */
abstract class Xml : DefaultHandler2() {
    /** Ends the parsing early. */
    object Stop : RuntimeException() { private fun readResolve(): Any = Stop }
    private var depth = 0

    open fun start(name: String, a: Attributes) {}
    open fun end(name: String) {}
    open fun text(s: String) {}

    final override fun startElement(uri: String?, localName: String, qName: String?, a: Attributes) {
        if (++depth > 2000) throw UnreadableDocument("nested too deeply")
        start(localName, a)
    }
    final override fun endElement(uri: String?, localName: String, qName: String?) { depth--; end(localName) }
    final override fun characters(ch: CharArray, start: Int, length: Int) = text(String(ch, start, length))

    // Office files have no DTD; one is only there to do harm (endless entities, loading other files)
    override fun startDTD(name: String?, publicId: String?, systemId: String?) { throw UnreadableDocument("DTD") }
    override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
}

/** Attribute by local name, whatever its prefix. */
internal fun Attributes.local(name: String): String? { for (i in 0 until length) if (getLocalName(i) == name) return getValue(i); return null }
/** `<w:b/>` and `<w:b w:val="1"/>` are on, `<w:b w:val="0"/>` is off. */
internal fun Attributes.on(): Boolean = local("val").let { it == null || it !in setOf("0", "false", "off", "none") }
