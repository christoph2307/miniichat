package com.miniichat.whisper

import com.miniichat.util.tr
import android.content.Context
import android.content.SharedPreferences
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizer
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions.Mode
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import com.miniichat.audio.WavIO
import com.miniichat.llm.SystemModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** Android's speech recognition could not do it. [notNow]: only because the app is in the background or it is busy. */
class SystemSpeechFailed(message: String, val notNow: Boolean = false) : Exception(message)

/**
 * The speech recognition that is part of Android. In its better mode it is Gemini Nano on the phone's AI chip (Google
 * Tensor, MediaTek, Exynos, Snapdragon), which covers phones for which whisper.cpp has no NPU backend; the simple mode
 * works on every phone with Android 12. The Whisper model stays the fallback, also because Android does not let the
 * better mode work in the background.
 *
 * Google's library reports usage statistics; it is therefore not started before the user sets this up (see [SystemModel]).
 */
object SystemSpeech {
    sealed interface State {
        data object Off : State
        data object Checking : State
        data class Downloading(val bytes: Long, val total: Long) : State
        /** [advanced]: Gemini Nano on the AI chip */
        data class Ready(val advanced: Boolean) : State
        data object Unavailable : State
        data class Failed(val message: String) : State
    }

    private const val PREF = "system_speech_mode"
    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences
    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state.asStateFlow()
    private val using = Mutex()
    private var client: Pair<String, SpeechRecognizer>? = null

    val ready: Boolean get() = _state.value is State.Ready

    fun init(c: Context) {
        app = c.applicationContext
        prefs = app.getSharedPreferences("system_speech", Context.MODE_PRIVATE)
        val mode = prefs.getInt(PREF, -1)
        if (mode >= 0) _state.value = State.Ready(mode == Mode.MODE_ADVANCED)
    }

    fun turnOff() { prefs.edit().remove(PREF).apply(); _state.value = State.Off }

    /** Find the best mode the phone offers for the language and let Android download what is missing. */
    suspend fun setUp(language: String) {
        _state.value = State.Checking
        var problem: State = State.Unavailable
        for (mode in listOf(Mode.MODE_ADVANCED, Mode.MODE_BASIC)) {
            try {
                val recognizer = create(localeFor(language), mode)
                try {
                    if (!makeAvailable(recognizer)) continue
                } finally { recognizer.close() }
                prefs.edit().putInt(PREF, mode).apply()
                _state.value = State.Ready(mode == Mode.MODE_ADVANCED)
                return
            } catch (e: CancellationException) {
                _state.value = State.Off
                throw e
            } catch (e: Exception) {
                if ((e as? GenAiException)?.errorCode !in SystemModel.UNSUPPORTED) problem = State.Failed(SystemModel.explain(e, LABEL))
            }
        }
        _state.value = problem
    }

    private suspend fun makeAvailable(r: SpeechRecognizer): Boolean {
        val status = r.checkStatus()
        if (status == FeatureStatus.AVAILABLE) return true
        if (status != FeatureStatus.DOWNLOADABLE && status != FeatureStatus.DOWNLOADING) return false
        var total = 0L
        var done = false
        _state.value = State.Downloading(0, 0)
        r.download().collect { s ->
            when (s) {
                is DownloadStatus.DownloadStarted -> { total = s.bytesToDownload; _state.value = State.Downloading(0, total) }
                is DownloadStatus.DownloadProgress -> _state.value = State.Downloading(s.totalBytesDownloaded, total)
                is DownloadStatus.DownloadFailed -> throw s.e
                else -> done = true
            }
        }
        check(done) { tr("The download did not finish", "Der Download wurde nicht fertig") }
        return true
    }

    private fun create(locale: Locale, mode: Int): SpeechRecognizer {
        SystemModel.startLibrary(app)
        return SpeechRecognition.getClient(speechRecognizerOptions { this.locale = locale; preferredMode = mode })
    }

    /** Free the recogniser. */
    fun close() { client?.second?.let { runCatching { it.close() } }; client = null }

    /** Text of a part of [wav]. Throws [SystemSpeechFailed] if it can't be done. */
    suspend fun transcribe(wav: File, info: WavIO.Info, start: Long, count: Int, language: String, listener: WhisperListener): String = using.withLock {
        val mode = prefs.getInt(PREF, -1)
        if (mode < 0) throw SystemSpeechFailed("not set up")
        val locale = localeFor(language)
        val clip = File.createTempFile("system-speech", ".wav", app.cacheDir)
        val text = StringBuilder()
        try {
            val key = "${locale.toLanguageTag()} $mode"
            val recognizer = client?.takeIf { it.first == key }?.second ?: run {
                close()
                create(locale, mode).also { client = key to it }
            }
            if (recognizer.checkStatus() != FeatureStatus.AVAILABLE) {
                throw SystemSpeechFailed("not ready for ${locale.toLanguageTag()}; set it up again for this language")
            }
            withContext(kotlinx.coroutines.Dispatchers.IO) { writeClip(clip, WavIO.readFloats(wav, info, start, count)) }
            val source = AudioSource.fromFile(clip)
            try {
                // it is faster than real time; slower means that something hangs
                withTimeoutOrNull(60_000L + count / (WavIO.SAMPLE_RATE / 1000)) {
                    recognizer.startRecognition(speechRecognizerRequest { audioSource = source }).collect { r ->
                        when (r) {
                            is SpeechRecognizerResponse.FinalTextResponse -> if (r.text.isNotBlank()) {
                                val piece = (if (text.isEmpty()) "" else " ") + r.text.trim()
                                text.append(piece)
                                listener.onSegment(piece)
                            }
                            is SpeechRecognizerResponse.ErrorResponse -> throw r.e
                            else -> {}
                        }
                    }
                } ?: throw SystemSpeechFailed("no answer")
            } finally {
                withContext(NonCancellable) {
                    withTimeoutOrNull(2_000) { runCatching { recognizer.stopRecognition() } }
                    runCatching { source.close() }
                }
            }
            text.toString()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SystemSpeechFailed) {
            close(); throw e
        } catch (e: Exception) {
            close()
            val code = (e as? GenAiException)?.errorCode
            throw SystemSpeechFailed(SystemModel.explain(e, LABEL), notNow =
                code == GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED || code == GenAiException.ErrorCode.BUSY)
        } finally { clip.delete() }
    }

    val LABEL: String get() = tr("Android's speech recognition", "Die Spracherkennung von Android")

    /** With a country: Android's list has entries like de-DE. "auto" is not possible, it means the phone's language. */
    internal fun localeFor(language: String, phone: Locale = com.miniichat.util.AppLocale.phone): Locale {
        val l = language.ifBlank { "auto" }
        return if (l == "auto") regular(phone.language) ?: phone else regular(l) ?: Locale(l)
    }

    /** The variants of Google's list for the better mode. */
    private fun regular(language: String): Locale? = LOCALES.firstOrNull { it.substringBefore('-') == language }?.let(Locale::forLanguageTag)

    private val LOCALES = listOf("de-DE", "en-US", "es-ES", "fr-FR", "it-IT", "ja-JP", "ko-KR", "nl-NL", "pl-PL", "pt-PT",
        "ru-RU", "sv-SE", "tr-TR", "vi-VN", "th-TH", "id-ID", "hi-IN", "da-DK", "ar-SA", "zh-Hans-CN")

    internal fun writeClip(file: File, samples: FloatArray) {
        val data = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { data.putShort((it * 32768f).toInt().coerceIn(-32768, 32767).toShort()) }
        RandomAccessFile(file, "rw").use { f ->
            f.setLength(0)
            WavIO.writeHeader(f, data.capacity().toLong())
            f.write(data.array())
        }
    }
}
