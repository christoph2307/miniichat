package com.miniichat.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AbortOnCancelTest {
    @Test fun cancelStopsTheNativeCall() = runBlocking {
        val aborted = CountDownLatch(1)
        val started = CountDownLatch(1)
        var stoppedByAbort = false
        val job = launch(Dispatchers.Default) {
            abortOnCancel({ aborted.countDown() }) {
                started.countDown()
                stoppedByAbort = aborted.await(10, TimeUnit.SECONDS)
            }
        }
        started.await()
        job.cancelAndJoin()
        assertTrue(stoppedByAbort)
    }

    @Test fun noAbortAfterTheEnd() = runBlocking {
        var aborted = false
        assertEquals(42, abortOnCancel({ aborted = true }) { 42 })
        assertFalse(aborted)
    }
}
