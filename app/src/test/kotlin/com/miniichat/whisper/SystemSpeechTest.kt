package com.miniichat.whisper

import com.miniichat.audio.WavIO
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.Locale

class SystemSpeechTest {
    @Test fun languageWithCountry() {
        fun tag(l: String, phone: String) = SystemSpeech.localeFor(l, Locale.forLanguageTag(phone)).toLanguageTag()
        assertEquals("de-DE", tag("de", "en-US"))
        assertEquals("de-DE", tag("auto", "de-AT"))
        assertEquals("en-US", tag("en", "en-GB"))
        assertEquals("cs-CZ", tag("auto", "cs-CZ"))
        assertEquals("cs", tag("cs", "de-DE"))
        assertEquals("zh-Hans-CN", tag("zh", "de-DE"))
    }

    @Test fun clipIsAReadableRecording() {
        val f = File.createTempFile("clip", ".wav")
        try {
            f.writeBytes(ByteArray(500))   // an older, longer file
            val samples = floatArrayOf(0f, 0.5f, -0.5f, -1f)
            SystemSpeech.writeClip(f, samples)
            val info = WavIO.readInfo(f)!!
            assertEquals(8L, info.dataBytes)
            assertArrayEquals(samples, WavIO.readFloats(f, info, 0, 100), 0.001f)
        } finally { f.delete() }
    }
}
