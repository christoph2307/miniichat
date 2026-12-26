package com.miniichat.npu

import org.junit.Assert.assertEquals
import org.junit.Test

class WordErrorsTest {
    @Test fun wordErrorCount() {
        assertEquals(0, wordErrors("Das ist gut, oder?", "das ist gut oder"))
        assertEquals(2, wordErrors("eins zwei drei", "eins zwo drei vier"))
        assertEquals(3, wordErrors("eins zwei drei", ""))
    }
}
