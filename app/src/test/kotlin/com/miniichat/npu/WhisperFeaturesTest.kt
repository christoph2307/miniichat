package com.miniichat.npu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class WhisperFeaturesTest {
    /** ggml head with two filters (around 1000 Hz = bin 25, and bin 100) and three words. */
    private fun model(): WhisperFeatures {
        val b = ByteBuffer.allocate(8000).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x67676d6c); repeat(11) { b.putInt(1) }
        b.putInt(2); b.putInt(201)
        for (center in listOf(25, 100)) for (k in 0 until 201) b.putFloat(if (k in center - 1..center + 1) 1f else 0f)
        b.putInt(3)
        listOf(" Gr", "ü", "ße").forEach { w -> w.toByteArray().let { b.putInt(it.size); b.put(it) } }
        return WhisperFeatures.read(ByteArrayInputStream(b.array()))
    }

    @Test fun melShowsWhereTheToneIs() {
        val mel = model().logMel(FloatArray(16_000) { (0.5 * sin(2 * PI * 1000 * it / 16_000)).toFloat() })
        assertEquals(2 * 3000, mel.size)
        assertEquals(mel.max(), mel[50], 0.01f)             // tone, at 0.5 s
        assertTrue(mel[50] - mel[3000 + 50] > 1.5f)         // nothing at 4000 Hz
        assertTrue(mel[50] - mel[200] > 1.9f)               // silence after 1 s: floor = max - 8, scaled by 4
    }

    @Test fun textFromTokens() = assertEquals("Grüße", model().text(listOf(0, 1, 2)))

    @Test fun wordErrorCount() {
        assertEquals(0, wordErrors("Das ist gut, oder?", "das ist gut oder"))
        assertEquals(2, wordErrors("eins zwei drei", "eins zwo drei vier"))
        assertEquals(3, wordErrors("eins zwei drei", ""))
    }

    @Test fun halfFloats() {
        fun h(f: Float) = QnnWhisper.toHalf(f).toInt() and 0xffff
        assertEquals(0x3c00, h(1f)); assertEquals(0xd640, h(-100f)); assertEquals(0x3555, h(1f / 3)); assertEquals(0, h(0f))
    }
}
