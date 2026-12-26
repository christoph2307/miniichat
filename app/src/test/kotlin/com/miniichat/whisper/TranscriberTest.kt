package com.miniichat.whisper

import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriberTest {
    @Test fun cpuList() {
        assertEquals(8, Transcriber.countCpuList("\t0-7\n"))
        assertEquals(5, Transcriber.countCpuList("0-3,6"))
        assertEquals(1, Transcriber.countCpuList("2"))
    }
}
