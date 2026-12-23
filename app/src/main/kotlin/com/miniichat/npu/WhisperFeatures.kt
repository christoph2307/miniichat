package com.miniichat.npu

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.stream.IntStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin

/**
 * What a Whisper model needs around the network itself: mel filters and vocabulary. Both are read from
 * the head of a ggml model file, so the NPU engine needs no extra downloads.
 */
class WhisperFeatures private constructor(val nMels: Int, private val filters: FloatArray, private val vocab: List<ByteArray>) {

    /** Log-mel spectrogram [nMels] x 3000 of the first 30 s (shorter audio is padded with silence). */
    fun logMel(audio: FloatArray): FloatArray {
        val padded = FloatArray(SAMPLES + N_FFT)
        audio.copyInto(padded, N_FFT / 2, 0, minOf(audio.size, SAMPLES))
        // reflect padding at both ends, as in the original
        for (i in 1..N_FFT / 2) {
            padded[N_FFT / 2 - i] = padded[N_FFT / 2 + i]
            padded[N_FFT / 2 + SAMPLES - 1 + i] = padded[N_FFT / 2 + SAMPLES - 1 - i]
        }
        val out = FloatArray(nMels * FRAMES)
        IntStream.range(0, FRAMES).parallel().forEach { t ->
            val power = FloatArray(BINS)
            for (k in 0 until BINS) {
                var re = 0f; var im = 0f
                var p = 0
                for (i in 0 until N_FFT) {
                    val v = padded[t * HOP + i] * WINDOW[i]
                    re += v * COS[p]; im += v * SIN[p]
                    p += k; if (p >= N_FFT) p -= N_FFT
                }
                power[k] = re * re + im * im
            }
            for (m in 0 until nMels) {
                var s = 0f
                for (k in 0 until BINS) s += filters[m * BINS + k] * power[k]
                out[m * FRAMES + t] = log10(max(s, 1e-10f))
            }
        }
        val floor = out.max() - 8f
        for (i in out.indices) out[i] = (max(out[i], floor) + 4f) / 4f
        return out
    }

    fun text(tokens: List<Int>): String {
        val out = java.io.ByteArrayOutputStream()
        tokens.forEach { t -> vocab.getOrNull(t)?.let(out::write) }
        return out.toString("UTF-8").trim()
    }

    companion object {
        const val SAMPLES = 480_000
        const val FRAMES = 3000
        private const val N_FFT = 400
        private const val HOP = 160
        private const val BINS = N_FFT / 2 + 1
        private val WINDOW = FloatArray(N_FFT) { (0.5 - 0.5 * cos(2 * PI * it / N_FFT)).toFloat() }
        private val COS = FloatArray(N_FFT) { cos(2 * PI * it / N_FFT).toFloat() }
        private val SIN = FloatArray(N_FFT) { sin(2 * PI * it / N_FFT).toFloat() }

        fun read(ggmlModel: File): WhisperFeatures = ggmlModel.inputStream().buffered(1 shl 16).use(::read)

        fun read(input: InputStream): WhisperFeatures {
            val d = DataInputStream(input)
            fun bytes(n: Int) = ByteArray(n).also(d::readFully)
            fun int() = ByteBuffer.wrap(bytes(4)).order(ByteOrder.LITTLE_ENDIAN).int
            require(int() == 0x67676d6c) { "not a ggml whisper model" }
            repeat(11) { int() }
            val mels = int(); val bins = int()
            require(bins == BINS && mels in 1..256) { "unexpected mel filters: $mels x $bins" }
            val f = FloatArray(mels * bins)
            ByteBuffer.wrap(bytes(f.size * 4)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(f)
            val words = int()
            require(words in 1..100_000) { "unexpected vocabulary size $words" }
            return WhisperFeatures(mels, f, List(words) { bytes(int().also { n -> require(n in 0..4096) }) })
        }
    }
}

/** Word errors (substitutions, insertions, deletions) of [text] against [reference], ignoring case and punctuation. */
internal fun wordErrors(reference: String, text: String): Int {
    fun words(s: String) = s.lowercase().replace('-', ' ').replace("ß", "ss").replace(Regex("[^\\p{L}\\p{N} ]"), "").split(' ').filter { it.isNotBlank() }
    val a = words(reference); val b = words(text)
    var row = IntArray(b.size + 1) { it }
    a.forEachIndexed { i, w ->
        val next = IntArray(b.size + 1).also { it[0] = i + 1 }
        for (j in b.indices) next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (w == b[j]) 0 else 1)
        row = next
    }
    return row.last()
}
