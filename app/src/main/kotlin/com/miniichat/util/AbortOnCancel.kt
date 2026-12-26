package com.miniichat.util

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Run the blocking (native) [block]; when the calling coroutine is cancelled meanwhile, call [abort]
 * so that it returns early. [abort] is never called after [block] has returned, so it cannot hit the
 * next job. Reset the native abort flag before calling this. An error of [block] that was caused by the
 * abort comes out as the cancellation it is.
 */
suspend fun <T> abortOnCancel(abort: () -> Unit, block: () -> T): T = coroutineScope {
    val done = AtomicBoolean(false)
    val watcher = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { if (!done.get()) abort() }
    }
    try { block() } catch (e: Throwable) { ensureActive(); throw e } finally { done.set(true); watcher.cancel() }
}
