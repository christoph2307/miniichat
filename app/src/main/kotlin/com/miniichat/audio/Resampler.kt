package com.miniichat.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Streaming sample rate converter (polyphase windowed-sinc FIR) for mono audio.
 * It removes everything above half the lower rate first; without that, hiss and consonants above
 * 8 kHz fold back into the speech range and cost recognition accuracy.
 *
 * Feed blocks with [process], then call [flush] once; after each call the result is in
 * [out] (valid up to the returned count, overwritten by the next call).
 */
class Resampler(val srcRate: Int, val dstRate: Int) {
    var out = FloatArray(0)
        private set

    private val up: Int
    private val down: Int
    private val half: Int                 // filter length = 2 * half input samples
    private val coeffs: FloatArray        // [phase * 2*half + tap]
    private var buf = FloatArray(0)       // pending input, starting with `half` samples of history
    private var bufLen = 0
    private var pos: Int                  // buffer index at or just before the next output sample
    private var phase = 0
    private var totalIn = 0L
    private var totalOut = 0L

    init {
        require(srcRate > 0 && dstRate > 0) { "Bad sample rate $srcRate" }
        val g = gcd(srcRate, dstRate)
        up = dstRate / g
        down = srcRate / g
        val low = minOf(srcRate, dstRate).toDouble()
        val cutoff = 0.469 * low           // 7.5 kHz for 16 kHz output
        val transition = 0.08 * low        // Hz, full width
        half = ceil((ATTENUATION_DB - 8) / (2.285 * 2 * PI * transition / srcRate) / 2).toInt() + 1
        val taps = 2 * half
        coeffs = FloatArray(up * taps)
        val beta = 0.1102 * (ATTENUATION_DB - 8.7)
        val norm = bessel0(beta)
        val row = DoubleArray(taps)
        for (p in 0 until up) {
            var sum = 0.0
            for (t in 0 until taps) {
                // distance (input samples) of tap t from the output position
                val x = (t - (half - 1)) - p.toDouble() / up
                val r = x / half
                val w = if (abs(r) >= 1) 0.0 else bessel0(beta * sqrt(1 - r * r)) / norm
                val a = 2 * PI * cutoff / srcRate * x
                row[t] = w * if (abs(a) < 1e-9) 1.0 else sin(a) / a
                sum += row[t]
            }
            for (t in 0 until taps) coeffs[p * taps + t] = (row[t] / sum).toFloat()
        }
        buf = FloatArray(half)
        bufLen = half
        pos = half
    }

    fun process(input: FloatArray, n: Int = input.size): Int {
        totalIn += n
        if (srcRate == dstRate) {
            ensureOut(n)
            input.copyInto(out, 0, 0, n)
            totalOut += n
            return n
        }
        append(input, n)
        return convert(Long.MAX_VALUE)
    }

    /** The last few milliseconds that were still waiting for more input. */
    fun flush(): Int {
        if (srcRate == dstRate) return 0
        append(FloatArray(half + 1), half + 1)
        return convert(totalIn * up / down)
    }

    private fun append(input: FloatArray, n: Int) {
        if (bufLen + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, bufLen + n))
        input.copyInto(buf, bufLen, 0, n)
        bufLen += n
    }

    private fun convert(maxTotal: Long): Int {
        val taps = 2 * half
        ensureOut(((bufLen - pos).coerceAtLeast(0).toLong() * up / down).toInt() + 2)
        var count = 0
        while (pos + half < bufLen && totalOut < maxTotal) {
            var acc = 0f
            var c = phase * taps
            for (i in pos - half + 1..pos + half) acc += buf[i] * coeffs[c++]
            out[count++] = acc
            totalOut++
            phase += down
            pos += phase / up
            phase %= up
        }
        // keep only the history the next output sample needs
        val drop = minOf(pos - half, bufLen)
        if (drop > 0) {
            buf.copyInto(buf, 0, drop, bufLen)
            bufLen -= drop
            pos -= drop
        }
        return count
    }

    private fun ensureOut(n: Int) { if (out.size < n) out = FloatArray(n) }

    private companion object {
        const val ATTENUATION_DB = 60.0

        fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

        /** Modified Bessel function of the first kind, order 0 (for the Kaiser window). */
        fun bessel0(x: Double): Double {
            var sum = 1.0
            var term = 1.0
            var k = 1
            while (term > 1e-12 * sum) {
                term *= (x / (2 * k)) * (x / (2 * k))
                sum += term
                k++
            }
            return sum
        }
    }
}
