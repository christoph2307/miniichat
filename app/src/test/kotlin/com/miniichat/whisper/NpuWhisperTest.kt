package com.miniichat.whisper

import android.app.ApplicationExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

class NpuWhisperTest {
    private fun supports(format: Int, magic: Int = 0x67676d6c): Boolean {
        val f = File.createTempFile("model", ".bin")
        try {
            val b = ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN).putInt(magic)
            repeat(10) { b.putInt(80) }
            f.writeBytes(b.putInt(format).array())
            return NpuWhisper.supports(f)
        } finally { f.delete() }
    }

    @Test fun onlyModelsTheNpuCanRun() {
        assertTrue(supports(2007)); assertTrue(supports(7))
        assertFalse(supports(2008)); assertFalse(supports(1)); assertFalse(supports(2007, magic = 0))   // q5_0, f16
        assertFalse(NpuWhisper.supports(File("missing.bin")))
    }

    @Test fun lackOfMemoryIsNotTheNpusFault() {
        assertEquals(0, NpuWhisper.failuresAfter(0, false, ApplicationExitInfo.REASON_LOW_MEMORY))
        assertEquals(1, NpuWhisper.failuresAfter(0, false, ApplicationExitInfo.REASON_CRASH_NATIVE))
        assertEquals(2, NpuWhisper.failuresAfter(0, true, null))
    }

    @Test fun watchdogFiresOnlyWithoutSignsOfLife() {
        val hangs = AtomicInteger()
        val busy = Watchdog(20) { hangs.incrementAndGet() }
        busy.start(20); repeat(30) { Thread.sleep(20); busy.alive() }; busy.stop()
        assertEquals(0, hangs.get()); assertFalse(busy.fired)
        val stuck = Watchdog(5) { hangs.incrementAndGet() }
        stuck.start(1000); stuck.start(3); Thread.sleep(400)
        assertEquals(1, hangs.get()); assertTrue(stuck.fired)
        val finished = Watchdog(5) { hangs.incrementAndGet() }
        finished.start(20); finished.stop(); Thread.sleep(300)
        assertEquals(1, hangs.get())
    }
}
