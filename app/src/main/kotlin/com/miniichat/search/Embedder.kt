package com.miniichat.search

import com.miniichat.llm.LlamaLib
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** JNI bindings of llm-local/src/main/cpp/embed_jni.cpp. */
internal object EmbedLib {
    val isAvailable: Boolean by lazy {
        LlamaLib.cpuSupported && runCatching { System.loadLibrary("llama_embed") }
            .onFailure { com.miniichat.util.AppLog.e("embedding engine", it) }.isSuccess
    }
    external fun nativeLoad(path: String, nThreads: Int): Long
    external fun nativeFree(handle: Long)
    external fun nativeEmbed(handle: Long, text: ByteArray): FloatArray?
}

interface TextEmbedder {
    val ready: Boolean
    /** Unit vectors; null if the model can't be used. */
    suspend fun query(text: String): FloatArray?
    suspend fun passage(title: String, text: String): FloatArray?
    suspend fun free() {}
}

/** Turns text into vectors with a small model on the phone. Freed after a minute without work. */
class Embedder(private val file: () -> File) : TextEmbedder {
    private val mutex = Mutex()
    private var handle = 0L
    private var failed = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var idle: Job? = null

    override val ready: Boolean get() = !failed && file().exists() && EmbedLib.isAvailable

    /** The model was trained with these prefixes. */
    override suspend fun query(text: String): FloatArray? = embed("task: search result | query: " + text.take(1500))
    override suspend fun passage(title: String, text: String): FloatArray? = embed("title: ${title.take(120).ifBlank { "none" }} | text: $text")

    private suspend fun embed(text: String): FloatArray? = withContext(Dispatchers.Default) {
        mutex.withLock {
            idle?.cancel()
            try {
                if (!ready) return@withLock null
                if (handle == 0L) {
                    // leave cores for the rest of the phone: the index is built in the background
                    handle = EmbedLib.nativeLoad(file().absolutePath, com.miniichat.whisper.Transcriber.defaultThreads().coerceIn(1, 4))
                    if (handle == 0L) {
                        failed = true
                        com.miniichat.util.AppLog.e("The search model could not be loaded")
                        return@withLock null
                    }
                }
                EmbedLib.nativeEmbed(handle, text.toByteArray())?.let { Vectors.shorten(it, DIMENSIONS) }
            } finally { idle = scope.launch { delay(60_000); free() } }
        }
    }

    /** Also gives a newly downloaded model another chance. */
    override suspend fun free() = mutex.withLock {
        if (handle != 0L) EmbedLib.nativeFree(handle)
        handle = 0L
        failed = false
    }

    companion object {
        const val FILE = "embeddinggemma-300M-Q8_0.gguf"
        const val SIZE_MB = 334
        const val URL = "https://huggingface.co/ggml-org/embeddinggemma-300M-GGUF/resolve/main/embeddinggemma-300M-Q8_0.gguf"
        /** The model puts the important numbers first: half of its 768 find the same passages. */
        const val DIMENSIONS = 384
    }
}
