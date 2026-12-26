package com.miniichat.llm

import com.miniichat.util.tr

/** Called from native code for every generated piece (UTF-8 bytes); return false to stop. */
interface TokenListener {
    fun onToken(bytes: ByteArray): Boolean
}

/** JNI bindings of llm-local/src/main/cpp/llama_jni.cpp. */
object LlamaLib {
    /** arm64 with dot product + FP16 (Snapdragon 855 / 2019 and newer): what libllama_jni.so is built for. */
    val cpuSupported: Boolean by lazy {
        android.os.Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a") && com.miniichat.whisper.WhisperLib.cpuSupportsV82()
    }

    /** Load the build with the NPU backend (it can use the CPU, too); set before the library is first used. */
    @Volatile var useNpu = false

    val loadError: Throwable? by lazy {
        if (!cpuSupported) UnsupportedOperationException(tr("This CPU is not supported for on-device models (needs 64-bit ARMv8.2 with dot product)", "Dieser Prozessor unterstützt keine Modelle auf dem Gerät (nötig: 64-Bit-ARMv8.2 mit Dot Product)"))
        else if (useNpu && runCatching { System.loadLibrary("llama_jni_npu") }.isSuccess) { npuBuildLoaded = true; null }
        else runCatching { System.loadLibrary("llama_jni") }.exceptionOrNull()
    }
    @Volatile var npuBuildLoaded = false
        private set
    val isAvailable: Boolean get() = loadError == null

    /** [npu] is ignored by the build without NPU backend. */
    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, npu: Boolean): Long
    /** Only in the NPU build: generation of the Hexagon NPU (e.g. 73), 0 if there is none. */
    external fun nativeNpuGeneration(): Int
    external fun nativeFree(handle: Long)
    external fun nativeContextSize(handle: Long): Int
    /** UTF-8 prompt formatted with the model's chat template, or null if it has none. */
    external fun nativeApplyTemplate(handle: Long, roles: Array<ByteArray>, contents: Array<ByteArray>): ByteArray?
    external fun nativeCountTokens(handle: Long, text: ByteArray): Int
    external fun nativeAbort()
    /** Clear an earlier [nativeAbort]; call it when a request starts, before checking for cancellation. */
    external fun nativeResetAbort()
    /** 0 = done, 1 = context full, 2 = aborted, < 0 = error */
    external fun nativeGenerate(handle: Long, prompt: ByteArray, maxTokens: Int, temperature: Float, topP: Float,
                                seed: Int, listener: TokenListener): Int
    external fun nativeSystemInfo(): String
}
