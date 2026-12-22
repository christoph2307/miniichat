package com.miniichat.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class ResamplerTest {
    private fun tone(hz: Double, rate: Int, seconds: Double = 1.0) =
        FloatArray((rate * seconds).toInt()) { (0.5 * sin(2 * PI * hz * it / rate)).toFloat() }

    private fun convert(input: FloatArray, from: Int, to: Int, block: Int): FloatArray {
        val r = Resampler(from, to)
        val out = ArrayList<Float>()
        fun take(n: Int) { for (i in 0 until n) out.add(r.out[i]) }
        for (s in input.indices step block) {
            val part = input.copyOfRange(s, minOf(s + block, input.size))
            take(r.process(part))
        }
        take(r.flush())
        return out.toFloatArray()
    }

    /** Level compared with the 0.5 amplitude input tone, without the edges. */
    private fun gainDb(out: FloatArray): Double {
        val mid = out.copyOfRange(out.size / 10, out.size * 9 / 10)
        return 20 * log10(sqrt(mid.sumOf { (it * it).toDouble() } / mid.size) / (0.5 / sqrt(2.0)) + 1e-9)
    }

    @Test fun speechPassesUnchanged() {
        for (rate in listOf(8000, 11025, 22050, 32000, 44100, 48000, 96000)) {
            val out = convert(tone(1000.0, rate), rate, 16000, 1024)
            assertEquals("length at $rate", 16000.0, out.size.toDouble(), 1.0)
            assertEquals("gain at $rate", 0.0, gainDb(out), 0.05)
            // in time with the input: compare with the ideal tone
            for (i in 2000 until 14000) assertEquals("$rate sample $i", 0.5 * sin(2 * PI * 1000 * i / 16000), out[i].toDouble(), 0.002)
        }
    }

    @Test fun upperSpeechBandStays() = assertEquals(0.0, gainDb(convert(tone(6500.0, 48000), 48000, 16000, 4096)), 0.1)

    @Test fun nothingFoldsBack() {
        for (rate in listOf(44100, 48000)) for (hz in listOf(8500.0, 10000.0, 15000.0, 20000.0)) {
            val db = gainDb(convert(tone(hz, rate), rate, 16000, 1152))
            assertTrue("$hz Hz at $rate: $db dB", db < -55)
        }
    }

    @Test fun blockSizeDoesNotMatter() {
        val x = tone(440.0, 44100, 0.3)
        val a = convert(x, 44100, 16000, x.size)
        for (block in listOf(1, 7, 1000)) {
            val b = convert(x, 44100, 16000, block)
            assertEquals(a.size, b.size)
            assertTrue(a.indices.all { abs(a[it] - b[it]) < 1e-6 })
        }
    }

    @Test fun sameRateIsACopy() {
        val x = tone(440.0, 16000, 0.1)
        assertTrue(x.contentEquals(convert(x, 16000, 16000, 100)))
    }
}
