package com.miniichat.audio

import com.miniichat.util.tr
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class RecorderStatus { Idle, Recording, Paused }

data class RecorderState(
    val status: RecorderStatus = RecorderStatus.Idle,
    val elapsedMs: Long = 0,
    /** 0..1 RMS level of the latest buffer, for the level meter. */
    val level: Float = 0f,
    val file: File? = null,
    val error: String? = null
)

data class FinishedRecording(val file: File, val durationMs: Long, val sizeBytes: Long)

/** A recording that ended without anybody pressing "Done": microphone error, or the app was killed. */
data class InterruptedRecording(val recording: FinishedRecording?, val error: String?)

/**
 * Process-wide dictaphone. Records 16 kHz mono PCM16 straight into a WAV file
 * (the exact format whisper.cpp consumes, so no re-encoding is needed later).
 * A foreground [RecordingService] keeps the process alive while recording.
 */
object DictaphoneRecorder {
    private const val PREFS = "dictaphone"
    private const val KEY_ACTIVE = "active_file"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(RecorderState())
    val state: StateFlow<RecorderState> = _state.asStateFlow()

    private val _interrupted = MutableStateFlow<InterruptedRecording?>(null)
    /** Set until [claimInterrupted]: the recording still has to be attached to a chat. */
    val interrupted: StateFlow<InterruptedRecording?> = _interrupted.asStateFlow()

    /** One recording; its fields are guarded by [lock] unless volatile. */
    private class Session {
        @Volatile var paused = false
        @Volatile var stopRequested = false
        var discard = false
        var onFinished: ((FinishedRecording?) -> Unit)? = null
    }

    private val lock = Any()
    private var session: Session? = null

    fun recordingsDir(ctx: Context): File =
        File(ctx.filesDir, "recordings").apply { mkdirs() }

    /** The caller checks RECORD_AUDIO. On false, the reason is in [RecorderState.error]. */
    fun start(ctx: Context): Boolean {
        val app = ctx.applicationContext
        val s = Session()
        val file: File
        val mic: PcmCapture
        synchronized(lock) {
            if (session != null) return false
            mic = try { PcmCapture.open() } catch (e: Exception) {
                _state.value = RecorderState(error = e.message)
                return false
            }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            file = generateSequence(0) { it + 1 }
                .map { File(recordingsDir(app), if (it == 0) "rec_$stamp.wav" else "rec_${stamp}_$it.wav") }
                .first { !it.exists() }
            session = s
            _state.value = RecorderState(status = RecorderStatus.Recording, file = file)
        }
        prefs(app).edit().putString(KEY_ACTIVE, file.absolutePath).apply()
        startService(app)
        scope.launch { record(app, s, mic, file) }
        return true
    }

    private fun record(app: Context, s: Session, mic: PcmCapture, file: File) {
        var dataBytes = 0L
        var error: String? = null
        try {
            RandomAccessFile(file, "rw").use { raf ->
                raf.setLength(0)
                WavIO.writeHeader(raf, 0)
                raf.seek(WavIO.HEADER_SIZE.toLong())
                try {
                    mic.start()
                    var lastHeaderPatch = System.currentTimeMillis()
                    while (!s.stopRequested) {
                        val n = mic.read()
                        if (n == 0 || s.paused) continue
                        dataBytes += mic.write(raf, n)
                        _state.update { it.copy(elapsedMs = durationMs(dataBytes), level = if (s.paused) 0f else mic.level) }
                        // keep header valid every few seconds so a crash still leaves a playable file
                        val now = System.currentTimeMillis()
                        if (now - lastHeaderPatch > 5000) {
                            val pos = raf.filePointer
                            WavIO.writeHeader(raf, dataBytes)
                            raf.seek(pos)
                            lastHeaderPatch = now
                        }
                    }
                } finally {
                    WavIO.writeHeader(raf, dataBytes)
                }
            }
        } catch (e: Exception) {
            error = e.message ?: tr("Recording failed", "Aufnahme fehlgeschlagen")
        }
        mic.release()
        val callback: ((FinishedRecording?) -> Unit)?
        val result: FinishedRecording?
        synchronized(lock) {
            result = if (s.discard || dataBytes == 0L) { file.delete(); null }
                else FinishedRecording(file, durationMs(dataBytes), file.length())
            callback = s.onFinished
            // nobody asked for the end: keep it for the app to attach (see [interrupted])
            if (callback == null && !s.discard) _interrupted.value = InterruptedRecording(result, error)
            else prefs(app).edit().remove(KEY_ACTIVE).apply()
            session = null
            _state.value = RecorderState(error = error)   // the service stops itself when it sees Idle
        }
        callback?.invoke(result)
    }

    fun pause(): Unit = synchronized(lock) {
        val s = session ?: return
        s.paused = true
        _state.update { it.copy(status = RecorderStatus.Paused, level = 0f) }
    }

    fun resume(): Unit = synchronized(lock) {
        val s = session ?: return
        s.paused = false
        _state.update { it.copy(status = RecorderStatus.Recording) }
    }

    /** Stop and keep the file. [callback] runs on a background thread. */
    fun stop(callback: (FinishedRecording?) -> Unit) {
        synchronized(lock) {
            session?.let { it.onFinished = callback; it.stopRequested = true; return }
        }
        callback(null) // already ended; if that was not on request, it is in [interrupted]
    }

    /** Stop and delete the file. */
    fun cancel(): Unit = synchronized(lock) {
        val s = session ?: return
        s.discard = true
        s.onFinished = null
        s.stopRequested = true
    }

    fun clearError() { _state.update { it.copy(error = null) } }

    /** Find a recording that was running when the app was killed (call once at app start). */
    fun recover(ctx: Context): Unit = synchronized(lock) {
        if (session != null || _interrupted.value != null) return
        val file = prefs(ctx).getString(KEY_ACTIVE, null)?.let { File(it) } ?: return
        val dataBytes = (file.length() - WavIO.HEADER_SIZE) / 2 * 2
        if (dataBytes <= 0) {
            file.delete()
            prefs(ctx).edit().remove(KEY_ACTIVE).apply()
            return
        }
        // the header is only updated every few seconds: include the last ones
        runCatching { RandomAccessFile(file, "rw").use { WavIO.writeHeader(it, dataBytes) } }
        _interrupted.value = InterruptedRecording(FinishedRecording(file, durationMs(dataBytes), file.length()), null)
    }

    /** Take over the interrupted recording; null if there is none. */
    fun claimInterrupted(ctx: Context): InterruptedRecording? = synchronized(lock) {
        val r = _interrupted.value ?: return null
        _interrupted.value = null
        if (session == null) {
            prefs(ctx).edit().remove(KEY_ACTIVE).apply()
            clearError()
        }
        r
    }

    private fun durationMs(dataBytes: Long) = dataBytes * 1000 / (WavIO.SAMPLE_RATE * 2)

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun startService(ctx: Context) {
        val i = Intent(ctx, RecordingService::class.java)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
            else ctx.startService(i)
        }.onFailure { com.miniichat.util.AppLog.e("Recording service not started", it) }
    }
}
