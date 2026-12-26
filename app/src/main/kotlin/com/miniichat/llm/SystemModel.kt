package com.miniichat.llm

import com.miniichat.util.tr
import android.content.Context
import android.content.SharedPreferences
import com.google.mlkit.common.MlKit
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Candidate
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

/**
 * The language model that is part of Android on many newer phones (Gemini Nano). Android runs it on whatever AI
 * chip the phone has (Google Tensor, MediaTek, Exynos, Snapdragon), so it covers the phones for which llama.cpp
 * has no NPU backend. It appears as one more model of the on-device provider once it was set up.
 *
 * Google's library reports usage statistics; it is therefore not started before the user sets the model up.
 */
object SystemModel {
    const val ID = "system:gemini-nano"
    const val LABEL = "Gemini Nano"
    /** Room for the reply in the shared token limit. */
    private const val REPLY_TOKENS = 1024

    sealed interface State {
        data object Off : State
        data object Checking : State
        data class Downloading(val bytes: Long, val total: Long) : State
        data object Ready : State
        data object Unavailable : State
        data class Failed(val message: String) : State
    }

    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences
    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state.asStateFlow()

    private val model: GenerativeModel by lazy {
        startLibrary(app)
        Generation.getClient()
    }

    private var started = false

    /** Google's library, shared with the speech recognition (whisper/SystemSpeech). */
    @Synchronized fun startLibrary(c: Context) { if (!started) { MlKit.initialize(c); started = true } }

    fun init(c: Context) {
        app = c.applicationContext
        prefs = app.getSharedPreferences("npu", Context.MODE_PRIVATE)
        if (prefs.getBoolean("system_model", false)) _state.value = State.Ready
    }

    private fun setReady(ready: Boolean) { prefs.edit().putBoolean("system_model", ready).apply() }

    /** Ask Android for the model and let it download what is missing. */
    suspend fun setUp() {
        _state.value = State.Checking
        try {
            when (model.checkStatus()) {
                FeatureStatus.AVAILABLE -> _state.value = State.Ready
                FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> {
                    var total = 0L
                    _state.value = State.Downloading(0, 0)
                    model.download().collect { s ->
                        when (s) {
                            is DownloadStatus.DownloadStarted -> { total = s.bytesToDownload; _state.value = State.Downloading(0, total) }
                            is DownloadStatus.DownloadProgress -> _state.value = State.Downloading(s.totalBytesDownloaded, total)
                            is DownloadStatus.DownloadFailed -> throw s.e
                            else -> _state.value = State.Ready
                        }
                    }
                    if (_state.value != State.Ready) throw IllegalStateException(tr("The download did not finish", "Der Download wurde nicht fertig"))
                }
                else -> _state.value = State.Unavailable
            }
        } catch (e: CancellationException) {
            _state.value = State.Off
            throw e
        } catch (e: Exception) {
            _state.value = if ((e as? GenAiException)?.errorCode in UNSUPPORTED) State.Unavailable else State.Failed(explain(e))
        }
        setReady(_state.value == State.Ready)
    }

    fun turnOff() { setReady(false); _state.value = State.Off }

    fun chat(messages: List<Pair<String, String>>, temperature: Float): Flow<String> = flow {
        try {
            val limit = (model.getTokenLimit() - REPLY_TOKENS).coerceAtLeast(256)
            val prompt = fit(messages, limit) { model.countTokens(generateContentRequest(TextPart(it)) {}).totalTokens }
                ?: throw IllegalStateException(tr("Input too long for $LABEL (limit $limit tokens). Shorten it or use another model.", "Eingabe zu lang für $LABEL (Grenze $limit Token). Kürze sie oder nimm ein anderes Modell."))
            var finish: Int? = null
            model.generateContentStream(generateContentRequest(TextPart(prompt)) { this.temperature = temperature.coerceIn(0f, 1f) })
                .collect { chunk ->
                    val c = chunk.candidates.firstOrNull() ?: return@collect
                    c.finishReason?.let { finish = it }
                    if (c.text.isNotEmpty()) emit(c.text)
                }
            if (finish == Candidate.FinishReason.MAX_TOKENS) emit(tr("\n\n[stopped: $LABEL's length limit]", "\n\n[angehalten: Längengrenze von $LABEL]"))
        } catch (e: GenAiException) {
            throw IllegalStateException(explain(e), e)
        }
    }

    internal val UNSUPPORTED = setOf(
        GenAiException.ErrorCode.NOT_AVAILABLE, GenAiException.ErrorCode.NOT_SUPPORTED,
        GenAiException.ErrorCode.FEATURE_NOT_FOUND, GenAiException.ErrorCode.AICORE_INCOMPATIBLE
    )

    internal fun explain(e: Exception, name: String = LABEL): String = when ((e as? GenAiException)?.errorCode) {
        GenAiException.ErrorCode.BUSY -> tr("$name is busy. Try again in a moment.", "$name ist beschäftigt. Versuche es gleich noch einmal.")
        GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED -> tr("Android's daily limit for $name is reached. Use another model for now.", "Androids Tageslimit für $name ist erreicht. Nimm vorerst ein anderes Modell.")
        GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED -> tr("$name only works while the app is open.", "$name funktioniert nur, solange die App geöffnet ist.")
        GenAiException.ErrorCode.NOT_ENOUGH_DISK_SPACE -> tr("Not enough free storage for $name.", "Zu wenig freier Speicher für $name.")
        GenAiException.ErrorCode.NEEDS_SYSTEM_UPDATE -> tr("$name needs a system update.", "$name braucht ein Systemupdate.")
        else -> "$name: ${e.message ?: e.javaClass.simpleName}"
    }

    /** One prompt for the conversation; the oldest turns are left out until it fits. Null if even the last message doesn't. */
    internal suspend fun fit(messages: List<Pair<String, String>>, limit: Int, count: suspend (String) -> Int): String? {
        val system = messages.filter { it.first == "system" }
        var rest = messages.filter { it.first != "system" }
        while (true) {
            val prompt = prompt(system, rest)
            if (count(prompt) <= limit) return prompt
            if (rest.size <= 1) return null
            rest = rest.drop(if (rest.size >= 3) 2 else 1)
        }
    }

    private fun prompt(system: List<Pair<String, String>>, rest: List<Pair<String, String>>): String {
        val parts = system.map { it.second }.toMutableList()
        if (rest.size == 1) parts += rest[0].second
        else {
            rest.forEach { (role, text) -> parts += (if (role == "assistant") tr("Assistant: ", "Assistent: ") else tr("User: ", "Nutzer: ")) + text }
            parts += tr("Assistant:", "Assistent:")
        }
        return parts.joinToString("\n\n")
    }
}
