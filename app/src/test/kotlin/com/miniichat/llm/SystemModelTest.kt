package com.miniichat.llm

import android.app.ApplicationExitInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemModelTest {
    private val chat = listOf("system" to "Be brief.", "user" to "one", "assistant" to "two", "user" to "three")
    private fun fit(m: List<Pair<String, String>>, limit: Int) = runBlocking { SystemModel.fit(m, limit) { it.length } }

    @Test fun wholeConversationWhenItFits() =
        assertEquals("Be brief.\n\nUser: one\n\nAssistant: two\n\nUser: three\n\nAssistant:", fit(chat, 1000))

    @Test fun oldestTurnsGoFirst() = assertEquals("Be brief.\n\nthree", fit(chat, 30))

    @Test fun tooLong() = assertNull(fit(chat, 5))

    @Test fun onlyCrashesSwitchTheNpuOff() {
        assertTrue(Npu.diedFromWork(ApplicationExitInfo.REASON_CRASH_NATIVE))
        assertTrue(Npu.diedFromWork(ApplicationExitInfo.REASON_LOW_MEMORY))
        assertFalse(Npu.diedFromWork(ApplicationExitInfo.REASON_USER_REQUESTED))
        assertFalse(Npu.diedFromWork(ApplicationExitInfo.REASON_OTHER))
    }

    @Test fun oldChipsAreNotUsed() {
        assertFalse(Npu.usable(null)); assertFalse(Npu.usable(69)); assertTrue(Npu.usable(73)); assertTrue(Npu.usable(85))
    }
}
