package com.miniichat.whisper

import android.content.Context
import java.io.File

/**
 * Silero voice activity detection model (≈0.9 MB) used by whisper.cpp to send only speech to the
 * recogniser. Downloaded once on demand into filesDir/vad.
 */
object VadModel {
    const val FILE = "ggml-silero-v6.2.0.bin"
    const val URL = "https://huggingface.co/ggml-org/whisper-vad/resolve/main/ggml-silero-v6.2.0.bin"

    lateinit var manager: WhisperModelManager
        private set

    @Synchronized
    fun init(context: Context) {
        if (!::manager.isInitialized) manager = WhisperModelManager(context.applicationContext, "vad", ".bin")
    }

    /** The model file if it is downloaded completely, else null. */
    fun file(): File? = manager.fileFor(FILE).takeIf { it.exists() && it.length() > 100_000 }

    /** Start the download unless the model is there or already downloading. */
    fun ensure() {
        if (file() != null) return
        manager.clearError(FILE)
        if (manager.downloads.value[FILE] == null) manager.download(FILE, URL)
    }
}
