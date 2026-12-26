package com.miniichat.search

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Something that can be found: a note, a mail, a document, a chat. */
data class Source(
    /** "note:<id>", "file:<uri>", "chat:<id>", "item:<project>/<id>", "project:<id>" */
    val id: String,
    val title: String,
    val projectId: String?,
    /** Changes when the text does. */
    val version: String
)

data class Passage(val id: Long, val source: Source, val position: Int, val text: String, val score: Double = 0.0)

/**
 * Passages with their vectors and a full-text index in one SQLite file. All vectors are also kept in
 * memory (400 bytes each) and compared one by one: for some ten thousand passages that takes milliseconds.
 */
class VectorDb(context: Context, name: String? = "search.db") : SQLiteOpenHelper(context, name, null, 1) {
    private class Matrix(val ids: LongArray, val docs: Array<String>, val data: ByteArray, val dim: Int)
    @Volatile private var matrix: Matrix? = null

    override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE docs(id TEXT PRIMARY KEY, title TEXT NOT NULL, project TEXT, version TEXT NOT NULL)")
        db.execSQL("CREATE TABLE passages(id INTEGER PRIMARY KEY AUTOINCREMENT, doc TEXT NOT NULL, pos INTEGER NOT NULL, text TEXT NOT NULL, vec BLOB)")
        db.execSQL("CREATE INDEX passages_doc ON passages(doc)")
        db.execSQL("CREATE VIRTUAL TABLE words USING fts4(text, tokenize=unicode61)")
        db.execSQL("CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT)")
    }

    /** Only an index of what is stored elsewhere: a new version starts over. */
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        listOf("docs", "passages", "words", "meta").forEach { db.execSQL("DROP TABLE IF EXISTS $it") }
        onCreate(db)
    }
    override fun onDowngrade(db: SQLiteDatabase, old: Int, new: Int) = onUpgrade(db, old, new)

    private inline fun <T> tx(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try { return block(db).also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }

    fun sources(): Map<String, Source> = readableDatabase.rawQuery("SELECT id, title, project, version FROM docs", null).use { c ->
        buildMap { while (c.moveToNext()) put(c.getString(0), Source(c.getString(0), c.getString(1), c.getString(2), c.getString(3))) }
    }

    /** Sources without any text, e.g. scanned documents or files that could not be read. */
    fun emptySources(): Set<String> = readableDatabase.rawQuery("SELECT id FROM docs WHERE id NOT IN (SELECT doc FROM passages)", null).use { c ->
        buildSet { while (c.moveToNext()) add(c.getString(0)) }
    }

    /** Stores the passages of a source. A passage whose text was there before keeps its vector. */
    fun put(source: Source, passages: List<String>) = tx { db ->
        val known = HashMap<String, ByteArray>()
        db.rawQuery("SELECT text, vec FROM passages WHERE doc = ? AND vec IS NOT NULL", arrayOf(source.id)).use { c ->
            while (c.moveToNext()) known[c.getString(0)] = c.getBlob(1)
        }
        remove(db, source.id)
        db.insertWithOnConflict("docs", null, row(source), SQLiteDatabase.CONFLICT_REPLACE)
        passages.forEachIndexed { i, text ->
            val id = db.insertOrThrow("passages", null, ContentValues().apply {
                put("doc", source.id); put("pos", i); put("text", text); put("vec", known[text])
            })
            db.insertOrThrow("words", null, ContentValues().apply { put("docid", id); put("text", text) })
        }
        matrix = null
    }

    /** New title or project, same text. */
    fun rename(source: Source) { writableDatabase.insertWithOnConflict("docs", null, row(source), SQLiteDatabase.CONFLICT_REPLACE) }

    private fun row(s: Source) = ContentValues().apply { put("id", s.id); put("title", s.title); put("project", s.projectId); put("version", s.version) }

    private fun remove(db: SQLiteDatabase, id: String) {
        db.execSQL("DELETE FROM words WHERE docid IN (SELECT id FROM passages WHERE doc = ?)", arrayOf(id))
        db.delete("passages", "doc = ?", arrayOf(id))
        db.delete("docs", "id = ?", arrayOf(id))
    }

    fun delete(ids: Collection<String>) { if (ids.isNotEmpty()) tx { db -> ids.forEach { remove(db, it) }; matrix = null } }

    /** Vectors of another model can't be compared: forget them. */
    fun useModel(name: String) = tx { db ->
        val cur = db.rawQuery("SELECT v FROM meta WHERE k = 'model'", null).use { if (it.moveToFirst()) it.getString(0) else null }
        if (cur != name) {
            db.execSQL("UPDATE passages SET vec = NULL")
            db.execSQL("INSERT OR REPLACE INTO meta VALUES('model', ?)", arrayOf(name))
            matrix = null
        }
    }

    /** Passages without a vector: id, title of the source, text. */
    fun withoutVector(limit: Int, doc: String? = null): List<Triple<Long, String, String>> = readableDatabase.rawQuery(
        "SELECT p.id, d.title, p.text FROM passages p JOIN docs d ON d.id = p.doc WHERE p.vec IS NULL" +
            (if (doc != null) " AND p.doc = ?" else "") + " ORDER BY p.id DESC LIMIT $limit", doc?.let { arrayOf(it) }).use { c ->
        buildList { while (c.moveToNext()) add(Triple(c.getLong(0), c.getString(1), c.getString(2))) }
    }

    fun setVectors(vectors: List<Pair<Long, ByteArray>>) = tx { db ->
        vectors.forEach { (id, v) -> db.update("passages", ContentValues().apply { put("vec", v) }, "id = ?", arrayOf("$id")) }
        matrix = null
    }

    class Stats(val sources: Int, val passages: Int, val vectors: Int)
    fun stats(): Stats = readableDatabase.rawQuery("SELECT (SELECT COUNT(*) FROM docs), COUNT(*), COUNT(vec) FROM passages", null)
        .use { it.moveToFirst(); Stats(it.getInt(0), it.getInt(1), it.getInt(2)) }

    private fun matrix(): Matrix = matrix ?: readableDatabase.let { db ->
        val n = db.rawQuery("SELECT COUNT(vec) FROM passages", null).use { it.moveToFirst(); it.getInt(0) }
        db.rawQuery("SELECT id, doc, vec FROM passages WHERE vec IS NOT NULL LIMIT $n", null).use { c ->
            var dim = 0
            var data = ByteArray(0)
            val ids = LongArray(n); val docs = Array(n) { "" }
            var i = 0
            while (c.moveToNext()) {
                val v = c.getBlob(2)
                if (i == 0) { dim = v.size; data = ByteArray(n * dim) }
                if (v.size != dim) continue
                ids[i] = c.getLong(0); docs[i] = c.getString(1); v.copyInto(data, i * dim); i++
            }
            Matrix(ids.copyOf(i), docs.copyOf(i).requireNoNulls(), data, dim)
        }
    }.also { matrix = it }

    /** The [k] passages closest in meaning, best first. */
    fun nearest(query: FloatArray, k: Int, accept: (String) -> Boolean): List<Pair<Long, Float>> {
        val m = matrix()
        if (m.dim != query.size) return emptyList()
        val top = java.util.PriorityQueue<Pair<Long, Float>>(k + 1, compareBy { it.second })
        for (i in m.ids.indices) {
            val s = Vectors.similarity(m.data, i * m.dim, query)
            if (top.size >= k && s <= top.peek()!!.second) continue
            if (!accept(m.docs[i])) continue
            top += m.ids[i] to s
            if (top.size > k) top.poll()
        }
        return top.sortedByDescending { it.second }
    }

    /** The [k] passages with the best matching words, best first. */
    fun byWords(terms: List<String>, k: Int, accept: (String) -> Boolean): List<Pair<Long, Double>> {
        if (terms.isEmpty()) return emptyList()
        return readableDatabase.rawQuery("SELECT words.docid, p.doc, matchinfo(words, 'pcnalx') FROM words JOIN passages p ON p.id = words.docid " +
            "WHERE words MATCH ? LIMIT 5000", arrayOf(Ranking.match(terms))).use { c ->
            buildList {
                while (c.moveToNext()) if (accept(c.getString(1))) {
                    val b = ByteBuffer.wrap(c.getBlob(2)).order(ByteOrder.nativeOrder()).asIntBuffer()
                    add(c.getLong(0) to Ranking.bm25(IntArray(b.remaining()).also { b.get(it) }))
                }
            }.sortedByDescending { it.second }.take(k)
        }
    }

    fun passages(ids: List<Long>): List<Passage> {
        if (ids.isEmpty()) return emptyList()
        val found = readableDatabase.rawQuery("SELECT p.id, p.pos, p.text, d.id, d.title, d.project, d.version FROM passages p JOIN docs d ON d.id = p.doc " +
            "WHERE p.id IN (${ids.joinToString(",")})", null).use { c ->
            buildMap { while (c.moveToNext()) put(c.getLong(0), Passage(c.getLong(0),
                Source(c.getString(3), c.getString(4), c.getString(5), c.getString(6)), c.getInt(1), c.getString(2))) }
        }
        return ids.mapNotNull { found[it] }
    }

    fun clear() = tx { db -> listOf("words", "passages", "docs").forEach { db.delete(it, null, null) }; matrix = null }
}
