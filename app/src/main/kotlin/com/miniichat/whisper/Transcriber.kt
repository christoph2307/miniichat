package com.miniichat.whisper

import com.miniichat.audio.WavIO
import com.miniichat.util.abortOnCancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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

/** Finished part of a recording: everything before [sample] is in [text]. */
data class Checkpoint(val sample: Long, val text: String, val language: String?)

/**
 * Keeps one whisper context loaded and transcribes 16 kHz WAV files in chunks
 * (so hour-long dictaphone recordings don't need GBs of RAM).
 */
class Transcriber {
    private val mutex = Mutex()
    private var ctxPtr = 0L
    private var loadedPath: String? = null

    private suspend fun ensureLoaded(modelFile: File) {
        if (ctxPtr != 0L && loadedPath == modelFile.absolutePath) return
        freeLocked()
        if (!WhisperLib.isAvailable) {
            throw IllegalStateException("Native whisper library failed to load: ${WhisperLib.loadError?.message}")
        }
        if (!modelFile.exists()) throw IllegalStateException("Model not found: ${modelFile.name}")
        val gpu = WhisperLib.gpuBuildLoaded
        // not cancellable: a model that has just been loaded would leak otherwise
        val ptr = withContext(NonCancellable + Dispatchers.IO) {
            // flash attention: always on CPU (fast, stable); on GPU only if the user opted in
            val fa = if (gpu) WhisperLib.gpuFlashAttention else true
            WhisperLib.guardGpu(gpu) { WhisperLib.initContext(modelFile.absolutePath, gpu, fa) }
        }
        if (ptr == 0L) throw IllegalStateException("Failed to load model ${modelFile.name} (corrupt file?)")
        ctxPtr = ptr
        loadedPath = modelFile.absolutePath
    }

    private fun freeLocked() {
        if (ctxPtr != 0L) WhisperLib.freeContext(ctxPtr)
        ctxPtr = 0L
        loadedPath = null
    }

    /** Give the model's memory back unless it is in use right now. */
    fun unloadIfIdle() {
        if (mutex.tryLock()) try { freeLocked() } finally { mutex.unlock() }
    }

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
     * Cancelling the caller stops the native run as well.
     * @param onProgress overall progress 0..1
     * @param onPartial accumulated text so far
     * @param resume continue after the part that was finished earlier
     * @param onCheckpoint called after every chunk with what is needed to [resume] from there
     */
    suspend fun transcribeWav(
        modelFile: File,
        wav: File,
        opts: TranscribeOptions,
        onProgress: (Float) -> Unit,
        onPartial: (String) -> Unit,
        resume: Checkpoint? = null,
        onCheckpoint: (Checkpoint) -> Unit = {}
    ): String = mutex.withLock {
        withContext(Dispatchers.Default) {
            if (WhisperLib.isAvailable) WhisperLib.resetAbort()
            ensureActive()
            ensureLoaded(modelFile)
            val info = WavIO.readInfo(wav) ?: throw IllegalArgumentException("Unsupported audio file")
            if (info.sampleRate != WavIO.SAMPLE_RATE || info.bits != 16) {
                throw IllegalArgumentException("Expected 16 kHz PCM16 WAV, got ${info.sampleRate} Hz / ${info.bits} bit")
            }
            val totalSamples = info.dataBytes / (2 * info.channels)
            val wantedThreads = if (opts.threads > 0) opts.threads else defaultThreads()
            val from = resume?.takeIf { it.sample in 1..totalSamples }
            val sb = StringBuilder(from?.text.orEmpty())
            var start = from?.sample ?: 0L
            if (from != null) WhisperLib.log("[app] continuing at ${start / WavIO.SAMPLE_RATE} s")
            // "auto": detect the language on the first chunk with speech and keep it for the rest,
            // so one recording doesn't switch languages between 5-minute chunks
            var language = opts.language.ifBlank { "auto" }
            if (language == "auto") from?.language?.takeIf { it.isNotBlank() }?.let { language = it }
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
                // in the background Android may allow only some of the cores: more threads than that don't help
                val threads = minOf(wantedThreads, allowedCpus() ?: wantedThreads)
                ensureActive()
                val text = abortOnCancel(WhisperLib::requestAbort) {
                    WhisperLib.guardGpu(WhisperLib.gpuBuildLoaded) {
                        WhisperLib.transcribe(ctxPtr, chunk, language, threads, opts.translate, prompt, listener,
                            opts.fastShortAudio, opts.beamSize, opts.vadModel)
                    }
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
                onCheckpoint(Checkpoint(start, sb.toString(), language.takeIf { it != "auto" }))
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

        /** Number of CPU cores this process may use right now, null if unknown. */
        fun allowedCpus(): Int? = runCatching {
            File("/proc/self/status").readLines().firstOrNull { it.startsWith("Cpus_allowed_list:") }
                ?.let { countCpuList(it.substringAfter(':')) }
        }.getOrNull()?.takeIf { it > 0 }

        /** "0-3,6" → 5 */
        internal fun countCpuList(list: String): Int = list.trim().split(',').filter { it.isNotBlank() }.sumOf { part ->
            val ends = part.trim().split('-').map { it.toInt() }
            ends.last() - ends.first() + 1
        }

        /** Short description of the CPU layout for logs / settings, e.g. "8 cores: 1×3360 2×2800 2×2800 3×2020 MHz". */
        fun cpuLayout(): String = runCatching {
            val cores = Runtime.getRuntime().availableProcessors()
            val freqs = (0 until cores).mapNotNull { i ->
                runCatching { java.io.File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() / 1000 }.getOrNull()
            }
            if (freqs.isEmpty()) return@runCatching "$cores cores"
            "$cores cores: " + freqs.groupingBy { it }.eachCount().toSortedMap(compareByDescending { it })
                .entries.joinToString(" ") { "${it.value}×${it.key}" } + " MHz"
        }.getOrDefault("?")
    }
}
