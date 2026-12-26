package com.miniichat.audio

import com.miniichat.util.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

/**
 * Records a short 16 kHz mono WAV clip while the screen is open (vocabulary pronunciations).
 * Unlike [DictaphoneRecorder] it has no foreground service and stops by itself after [maxMs].
 */
class ClipRecorder(private val maxMs: Long = 10_000) {
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level.asStateFlow()
    @Volatile private var stop = false

    fun requestStop() { stop = true }

    /** Blocks (on IO) until [requestStop] or [maxMs]; returns the duration in ms, 0 if nothing was recorded. */
    suspend fun record(target: File): Long = withContext(Dispatchers.IO) {
        stop = false
        val mic = PcmCapture.open()
        var dataBytes = 0L
        val maxBytes = maxMs * WavIO.SAMPLE_RATE * 2 / 1000
        try {
            RandomAccessFile(target, "rw").use { raf ->
                raf.setLength(0)
                WavIO.writeHeader(raf, 0)
                raf.seek(WavIO.HEADER_SIZE.toLong())
                mic.start()
                while (isActive && !stop && dataBytes < maxBytes) {
                    val n = mic.read()
                    if (n == 0) continue
                    dataBytes += mic.write(raf, n)
                    _level.value = mic.level
                }
                WavIO.writeHeader(raf, dataBytes)
            }
        } finally {
            mic.release()
            _level.value = 0f
        }
        if (dataBytes == 0L) { target.delete(); 0L } else dataBytes * 1000 / (WavIO.SAMPLE_RATE * 2)
    }
}
