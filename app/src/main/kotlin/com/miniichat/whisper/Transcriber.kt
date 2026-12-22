package com.miniichat.whisper

import com.miniichat.util.tr
import com.miniichat.audio.WavIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class TranscribeOptions(
    val language: String = "auto",
    val threads: Int = 0,
    val translate: Boolean = false,
    val initialPrompt: String = "",
    /** Shorter encoder window for short audio (≈3–5× faster for clips under ~18 s). */
    val fastShortAudio: Boolean = true,
    /** 1 = greedy, > 1 = beam search */
    val beamSize: Int = 1,
    /** Silero VAD model file, or null */
    val vadModel: String? = null
)

/**
 * Keeps one whisper context loaded and transcribes 16 kHz WAV files in chunks
 * (so hour-long dictaphone recordings don't need GBs of RAM).
 */
class Transcriber {
    private val mutex = Mutex()
    private var ctxPtr = 0L
    private var loadedPath: String? = null
    /** Encoder window of the previous run (1500 = full 30 s). */
    private var lastAudioCtx = 1500

    private suspend fun ensureLoaded(modelFile: File) {
        if (ctxPtr != 0L && loadedPath == modelFile.absolutePath) return
        release()
        if (!WhisperLib.isAvailable) {
            throw IllegalStateException(tr("Native whisper library failed to load: ${WhisperLib.loadError?.message}", "Die Whisper-Bibliothek konnte nicht geladen werden: ${WhisperLib.loadError?.message}"))
        }
        if (!modelFile.exists()) throw IllegalStateException(tr("Model not found: ${modelFile.name}", "Modell nicht gefunden: ${modelFile.name}"))
        val gpu = WhisperLib.gpuBuildLoaded
        val ptr = withContext(Dispatchers.IO) {
            // flash attention: always on CPU (fast, stable); on GPU only if the user opted in
            val fa = if (gpu) WhisperLib.gpuFlashAttention else true
            WhisperLib.guardGpu(gpu) { WhisperLib.initContext(modelFile.absolutePath, gpu, fa) }
        }
        if (ptr == 0L) throw IllegalStateException(tr("Failed to load model ${modelFile.name} (corrupt file?)", "Modell ${modelFile.name} lässt sich nicht laden (Datei beschädigt?)"))
        ctxPtr = ptr
        loadedPath = modelFile.absolutePath
    }

    fun release() {
        if (ctxPtr != 0L) WhisperLib.freeContext(ctxPtr)
        ctxPtr = 0L
        loadedPath = null
        lastAudioCtx = 1500
    }

    fun abort() { if (WhisperLib.isAvailable) WhisperLib.requestAbort() }

    /**
     * Encoder benchmark for several thread counts (one 30-s window each). Calls [onResult]
     * with (threads, ms) after each measurement; returns all results.
     */
    suspend fun benchmark(modelFile: File, threadCounts: List<Int>, onResult: (Int, Double) -> Unit): List<Pair<Int, Double>> =
        mutex.withLock {
            withContext(Dispatchers.Default) {
                ensureLoaded(modelFile)
                WhisperLib.log("[bench] model=${modelFile.name} ${cpuLayout()} default threads=${defaultThreads()}")
                threadCounts.map { t ->
                    ensureActive()
                    val ms = WhisperLib.benchEncode(ctxPtr, t)
                    onResult(t, ms)
                    t to ms
                }
            }
        }

    /**
     * @param onProgress overall progress 0..1
     * @param onPartial accumulated text so far
     */
    suspend fun transcribeWav(
        modelFile: File,
        wav: File,
        opts: TranscribeOptions,
        onProgress: (Float) -> Unit,
        onPartial: (String) -> Unit
    ): String = mutex.withLock {
        withContext(Dispatchers.Default) {
            ensureLoaded(modelFile)
            val info = WavIO.readInfo(wav) ?: throw IllegalArgumentException(tr("Unsupported audio file", "Nicht unterstützte Audiodatei"))
            if (info.sampleRate != WavIO.SAMPLE_RATE || info.bits != 16) {
                throw IllegalArgumentException(tr("Expected 16 kHz PCM16 WAV, got ${info.sampleRate} Hz / ${info.bits} bit", "Erwartet: WAV mit 16 kHz PCM16, erhalten: ${info.sampleRate} Hz / ${info.bits} Bit"))
            }
            val totalSamples = info.dataBytes / (2 * info.channels)
            val threads = if (opts.threads > 0) opts.threads else defaultThreads()
            val sb = StringBuilder()
            var start = 0L
            // "auto": detect the language on the first chunk with speech and keep it for the rest,
            // so one recording doesn't switch languages between 5-minute chunks
            var language = opts.language.ifBlank { "auto" }
            while (start < totalSamples) {
                ensureActive()
                var chunk = WavIO.readFloats(wav, info, start, CHUNK_SAMPLES)
                if (chunk.isEmpty()) break
                // Cut at the quietest 20 ms window in the last 3 s so we don't split words.
                if (start + chunk.size < totalSamples && chunk.size > SEARCH_SAMPLES * 2) {
                    val cut = quietestCut(chunk)
                    chunk = chunk.copyOf(cut)
                }
                val chunkStart = start
                val chunkLen = chunk.size
                val prefix = sb.toString()
                val listener = object : WhisperListener {
                    val local = StringBuilder()
                    override fun onProgress(percent: Int) {
                        val done = chunkStart + chunkLen * (percent / 100f)
                        onProgress((done / totalSamples).coerceIn(0f, 1f))
                    }
                    override fun onSegment(text: String) {
                        local.append(text)
                        onPartial((prefix + local).trim())
                    }
                }
                // Feed previous text as context for consistent spelling across chunks.
                val prompt = buildString {
                    if (opts.initialPrompt.isNotBlank()) append(opts.initialPrompt.trim()).append(' ')
                    append(prefix.takeLast(200))
                }.trim().ifBlank { null }
                val audioCtx = if (opts.fastShortAudio) audioCtxFor(chunk.size) else 0
                val effective = if (audioCtx > 0) audioCtx else 1500
                // whisper.cpp v1.9.5 reuses the encoder state of the previous run: going from a larger to
                // a smaller window on the same context produces garbage (reproduced: full → 448 gave ","),
                // smaller → larger and equal sizes are fine. Reload the model in that case (~1 s).
                if (effective < lastAudioCtx) {
                    WhisperLib.log("[app] encoder window $lastAudioCtx → $effective: reloading model")
                    release()
                    ensureLoaded(modelFile)
                }
                lastAudioCtx = effective
                val text = WhisperLib.guardGpu(WhisperLib.gpuBuildLoaded) {
                    WhisperLib.transcribe(ctxPtr, chunk, language, threads, opts.translate, prompt, listener, audioCtx,
                        opts.beamSize, opts.vadModel)
                }
                if (language == "auto" && text.isNotBlank() && totalSamples > start + chunkLen) {
                    WhisperLib.detectedLanguage(ctxPtr).takeIf { it.isNotBlank() }?.let {
                        WhisperLib.log("[app] language detected: $it (kept for the rest of the recording)")
                        language = it
                    }
                }
                ensureActive()
                if (text.isNotBlank()) {
                    if (sb.isNotEmpty()) sb.append(' ')
                    sb.append(text.trim())
                }
                onPartial(sb.toString())
                start += chunkLen
                onProgress((start.toFloat() / totalSamples).coerceIn(0f, 1f))
            }
            sb.toString().trim()
        }
    }

    private fun quietestCut(chunk: FloatArray): Int {
        val win = 320 // 20 ms
        var bestIdx = chunk.size
        var best = Float.MAX_VALUE
        var i = chunk.size - SEARCH_SAMPLES
        while (i + win <= chunk.size) {
            var e = 0f
            for (j in i until i + win) e += chunk[j] * chunk[j]
            if (e < best) { best = e; bestIdx = i + win / 2 }
            i += win
        }
        return bestIdx
    }

    companion object {
        /** 5-minute chunks keep native memory small while giving whisper plenty of context. */
        const val CHUNK_SAMPLES = WavIO.SAMPLE_RATE * 60 * 5
        const val SEARCH_SAMPLES = WavIO.SAMPLE_RATE * 3

        /**
         * Threads = number of cores outside the slowest cluster. whisper.cpp synchronises all
         * threads per layer, so one slow efficiency core holds back the fast ones
         * (Galaxy S23: 1×X3 + 2×A715 + 2×A710 + 3×A510 → 5 threads).
         */
        /**
         * Encoder window for a single short chunk: 50 frames per second of audio + ~2.5 s margin,
         * rounded up to 64. Only used when it saves a lot (≤ 1024 of 1500 frames, i.e. ≲ 18 s);
         * measured on German dictation: identical text for a 6-s clip, encoder 3.8× faster.
         * 0 = full 30-s window.
         */
        fun audioCtxFor(samples: Int): Int {
            val seconds = samples / WavIO.SAMPLE_RATE.toDouble()
            if (seconds > 30.0) return 0
            val ctx = (Math.ceil((seconds * 50 + 128) / 64.0) * 64).toInt()
            return if (ctx <= 1024) ctx else 0
        }

        fun defaultThreads(): Int {
            val cores = Runtime.getRuntime().availableProcessors()
            val freqs = (0 until cores).mapNotNull { i ->
                runCatching { java.io.File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
            }
            if (freqs.size == cores && freqs.distinct().size > 1) {
                val slowest = freqs.min()
                return freqs.count { it > slowest }.coerceIn(2, 8)
            }
            return when {
                cores >= 8 -> 6
                cores >= 4 -> 4
                else -> cores.coerceAtLeast(1)
            }
        }

        /** Short description of the CPU layout for logs / settings, e.g. "8 cores: 1×3360 2×2800 2×2800 3×2020 MHz". */
        fun cpuLayout(): String = runCatching {
            val cores = Runtime.getRuntime().availableProcessors()
            val freqs = (0 until cores).mapNotNull { i ->
                runCatching { java.io.File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() / 1000 }.getOrNull()
            }
            if (freqs.isEmpty()) return@runCatching tr("$cores cores", "$cores Kerne")
            tr("$cores cores: ", "$cores Kerne: ") + freqs.groupingBy { it }.eachCount().toSortedMap(compareByDescending { it })
                .entries.joinToString(" ") { "${it.value}×${it.key}" } + " MHz"
        }.getOrDefault("?")
    }
}
