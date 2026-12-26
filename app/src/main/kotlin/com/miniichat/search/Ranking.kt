package com.miniichat.search

import kotlin.math.ln
import kotlin.math.roundToInt

/** Vectors as one byte per number: a quarter of the memory, practically the same order of results. */
object Vectors {
    /** The first [n] numbers, scaled to unit length again. */
    fun shorten(v: FloatArray, n: Int): FloatArray {
        val cut = if (v.size > n) v.copyOf(n) else v
        val length = kotlin.math.sqrt(cut.sumOf { (it * it).toDouble() }).toFloat()
        return if (length > 0f) FloatArray(cut.size) { cut[it] / length } else cut
    }

    fun pack(v: FloatArray): ByteArray = ByteArray(v.size) { (v[it] * SCALE).roundToInt().coerceIn(-127, 127).toByte() }

    /** Cosine similarity of the vector at [offset] in [matrix] with [query] (unit length). */
    fun similarity(matrix: ByteArray, offset: Int, query: FloatArray): Float {
        var s = 0f
        for (i in query.indices) s += matrix[offset + i] * query[i]
        return s / SCALE
    }
    // the numbers of a unit vector with 384 dimensions are small; larger ones are cut off
    private const val SCALE = 400f
}

object Ranking {
    private val WORD = Regex("[\\p{L}\\p{N}]+")
    private val STOP = ("der die das den dem des ein eine einen einem einer und oder aber ist sind war waren wird werden wurde hat haben " +
        "ich du er sie es wir ihr mir mich dir dich uns euch mein meine dein deine sein seine im in am an auf aus bei mit nach von vom zu zum zur für über unter " +
        "was wer wie wo wann warum welche welcher welches wieviel viel nicht kein keine auch noch nur schon mal bitte kannst kann soll muss dass wenn als so da dann " +
        "the a an of to in on at for from with by and or but is are was were be been has have had do does did i you he she it we they me my your our their this that " +
        "what who how where when why which can could should would please not no any all").split(' ').toSet()

    /** The words worth searching for, lower case. */
    fun terms(query: String): List<String> = WORD.findAll(query.lowercase()).map { it.value }
        .filter { (it.length > 1 || it[0].isDigit() || it[0] > '\u2E7F') && it !in STOP }.distinct().take(24).toList()

    /** FTS query: any of the words, also as the beginning of longer ones ("Rechnung" finds "Rechnungsnummer"). */
    fun match(terms: List<String>): String = terms.joinToString(" OR ") { if (it.length >= 4) "$it*" else it }

    /**
     * BM25 from SQLite's matchinfo(…, 'pcnalx'), one column.
     * p terms, c columns, n rows, a average length, l length, then per term: hits here, hits everywhere, rows with hits.
     */
    fun bm25(info: IntArray): Double {
        val terms = info[0]
        val rows = info[2]; val avg = info[3].coerceAtLeast(1); val len = info[4]
        var score = 0.0
        for (t in 0 until terms) {
            val here = info[5 + 3 * t]; val docs = info[5 + 3 * t + 2]
            if (here == 0) continue
            val idf = ln(1 + (rows - docs + 0.5) / (docs + 0.5))
            score += idf * here * 2.2 / (here + 1.2 * (0.25 + 0.75 * len / avg))
        }
        return score
    }

    /** Reciprocal rank fusion: what several lists put on top comes first. */
    fun <T> fuse(vararg lists: List<T>): List<Pair<T, Double>> {
        val score = LinkedHashMap<T, Double>()
        lists.forEach { l -> l.forEachIndexed { i, t -> score[t] = (score[t] ?: 0.0) + 1.0 / (30 + i) } }
        return score.entries.sortedByDescending { it.value }.map { it.key to it.value }
    }
}
