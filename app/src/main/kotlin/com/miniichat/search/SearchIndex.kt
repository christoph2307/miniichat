package com.miniichat.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the index knows, for the settings screen. */
data class IndexState(val sources: Int = 0, val passages: Int = 0, val vectors: Int = 0, val working: Boolean = false,
    /** Sources being read: [read] of [toRead] are done; 0 when nothing is being read. */
    val read: Int = 0, val toRead: Int = 0)

/** What has to be done to bring the index up to date. */
class IndexPlan(val delete: Set<String>, val rename: List<Source>, val read: List<Source>) {
    companion object {
        /** @param again ids to read once more although their version is the same */
        fun of(known: Map<String, Source>, wanted: List<Source>, again: Set<String>, keep: (String) -> Boolean): IndexPlan {
            val (same, read) = wanted.partition { known[it.id]?.version == it.version && it.id !in again }
            val ids = wanted.mapTo(HashSet()) { it.id }
            return IndexPlan(known.keys.filterTo(HashSet()) { it !in ids && !keep(it) }, same.filter { known[it.id] != it }, read)
        }
    }
}

/**
 * Finds passages in the user's own notes, mails, documents and chats by meaning (vectors) and by
 * words. Works offline; without the embedding model only by words.
 */
class SearchIndex(private val db: VectorDb, private val embedder: TextEmbedder) {
    class Entry(val source: Source, /** null: not readable now, keep what is stored */ val text: suspend () -> String?)

    private val _state = MutableStateFlow(IndexState())
    val state: StateFlow<IndexState> = _state.asStateFlow()
    private val writing = Mutex()

    private fun publish(working: Boolean) { val s = db.stats(); _state.value = IndexState(s.sources, s.passages, s.vectors, working) }

    /**
     * Reads [entries] into the index: new and changed ones, with [retryEmpty] also those that had no text
     * the last time. What is not among them any more is removed, unless [keep] says it may still exist.
     * Vectors follow with [computeVectors]. Can be cancelled and continued at any time.
     * @return files among [entries] without any text in the index
     */
    suspend fun read(entries: List<Entry>, retryEmpty: Boolean = false, keep: (String) -> Boolean = { false }): Int = withContext(Dispatchers.IO) {
        writing.withLock {
            try {
                db.useModel(Embedder.FILE)
                val known = db.sources()
                val byId = entries.associateBy { it.source.id }
                val plan = IndexPlan.of(known, byId.values.map { it.source }, if (retryEmpty) db.emptySources() else emptySet(), keep)
                db.delete(plan.delete)
                plan.rename.forEach { db.rename(it) }
                plan.read.forEachIndexed { i, s ->
                    currentCoroutineContext().ensureActive()
                    _state.value = _state.value.copy(working = true, read = i, toRead = plan.read.size)
                    store(byId.getValue(s.id))
                }
                val empty = db.emptySources()
                byId.keys.count { it.startsWith("file:") && it in empty }
            } finally { publish(working = false) }
        }
    }

    /** Computes missing vectors, pausing while [busy]. Can be cancelled and continued at any time. */
    suspend fun computeVectors(busy: () -> Boolean) = withContext(Dispatchers.IO) {
        try {
            while (embedder.ready) {
                currentCoroutineContext().ensureActive()
                if (busy()) { delay(2000); continue }
                val batch = db.withoutVector(16)
                if (batch.isEmpty() || !embed(batch)) break
                publish(working = true)
            }
        } finally { publish(working = false) }
    }

    private suspend fun store(e: Entry) { e.text()?.let { db.put(e.source, Passages.split(it)) } }

    /** false: the model gives no vectors. */
    private suspend fun embed(batch: List<Triple<Long, String, String>>): Boolean {
        val vectors = batch.mapNotNull { (id, title, text) ->
            currentCoroutineContext().ensureActive()
            embedder.passage(title, text)?.let { id to Vectors.pack(it) }
        }
        db.setVectors(vectors)
        return vectors.size == batch.size
    }

    /** Makes one source findable right now, with vectors as far as [millis] allow. */
    suspend fun ensure(e: Entry, millis: Long) = withContext(Dispatchers.IO) {
        writing.withLock { if (db.sources()[e.source.id]?.version != e.source.version) store(e) }
        val end = System.currentTimeMillis() + millis
        while (embedder.ready && System.currentTimeMillis() < end) {
            val batch = db.withoutVector(8, e.source.id)
            if (batch.isEmpty() || !embed(batch)) break
        }
    }

    /**
     * The best passages for [query], best first, at most [maxChars] of text.
     * @param relevantOnly leave out what only resembles the question by chance
     */
    suspend fun find(query: String, maxChars: Int, relevantOnly: Boolean = true, accept: (String) -> Boolean): List<Passage> = withContext(Dispatchers.IO) {
        val terms = Ranking.terms(query)
        if (terms.isEmpty()) return@withContext emptyList()
        val words = db.byWords(terms, 40, accept)
        val vector = if (embedder.ready) embedder.query(query) else null
        var near = if (vector != null) db.nearest(vector, 40, accept) else emptyList()
        if (relevantOnly) near = Relevance.near(near)
        val byWord = if (relevantOnly) Relevance.words(words, terms.size, strict = vector != null) else words
        val ranked = Ranking.fuse(near.map { it.first }, byWord.map { it.first })
        val score = ranked.toMap()
        var left = maxChars
        val seen = HashSet<String>()
        val perSource = HashMap<String, Int>()
        db.passages(ranked.map { it.first }).filter { p ->
            // the same text is often in a mail, its note and a chat
            if (!seen.add(p.text.filter { it.isLetterOrDigit() }.take(200))) return@filter false
            if (relevantOnly && (perSource[p.source.id] ?: 0) >= 4) return@filter false
            if (p.text.length > left) return@filter false
            left -= p.text.length
            perSource.merge(p.source.id, 1, Int::plus)
            true
        }.map { it.copy(score = score[it.id] ?: 0.0) }
    }

    suspend fun sources(): Map<String, Source> = withContext(Dispatchers.IO) { db.sources() }

    suspend fun rebuild() = withContext(Dispatchers.IO) { writing.withLock { db.clear(); publish(false) } }

    suspend fun free() = embedder.free()
}

/**
 * What counts as an answer to the question. Measured with the embedding model on German and English texts:
 * right passages 0.30–0.60, "write a poem" or "thanks" at most 0.31, mostly below 0.2.
 */
object Relevance {
    const val MIN_SIMILARITY = 0.32f
    private const val MAX_DISTANCE = 0.14f

    fun near(hits: List<Pair<Long, Float>>): List<Pair<Long, Float>> {
        val best = hits.firstOrNull()?.second ?: return emptyList()
        return hits.filter { it.second >= maxOf(MIN_SIMILARITY, best - MAX_DISTANCE) }
    }

    /** A single common word is no hit; [strict] when the meaning was compared as well. */
    fun words(hits: List<Pair<Long, Double>>, terms: Int, strict: Boolean): List<Pair<Long, Double>> {
        val best = hits.firstOrNull()?.second ?: return emptyList()
        val min = (if (strict) 4.0 else 2.5).let { if (terms == 1) it * 0.6 else it }
        return hits.filter { it.second >= maxOf(min, best * 0.5) }
    }
}
