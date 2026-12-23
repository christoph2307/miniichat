package com.miniichat.whisper

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Process
import com.miniichat.audio.WavIO
import com.miniichat.llm.Npu
import java.io.File

/** Process ":speech": holds the speech model on the NPU for [NpuWhisper]. Its end also ends the NPU session. */
class NpuWhisperService : Service() {
    private var ctx = 0L
    private var loaded: String? = null

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() = Process.killProcess(Process.myPid())

    private val binder = object : INpuWhisper.Stub() {
        override fun pid() = Process.myPid()

        @Synchronized override fun prepare(model: String) {
            if (loaded == null) {
                Npu.setLibraryPath(this@NpuWhisperService)
                WhisperLib.useNpu = true
                WhisperLib.loadError?.let { throw IllegalStateException("NPU engine: ${it.message}") }
                NpuWhisper.logFile(this@NpuWhisperService).let { it.parentFile?.mkdirs(); it.delete(); WhisperLib.setLogFile(it.absolutePath) }
                check(WhisperLib.listDevices().lines().any { it.startsWith("GPU") }) { "NPU not available" }
            }
            WhisperLib.resetAbort()
            if (ctx != 0L && loaded == model) return
            if (ctx != 0L) { WhisperLib.freeContext(ctx); ctx = 0L }
            loaded = model
            ctx = WhisperLib.initContext(model, true, true)
            check(ctx != 0L) { "model could not be loaded on the NPU" }
        }

        @Synchronized override fun transcribe(
            wav: String, start: Long, count: Int, language: String, threads: Int, translate: Boolean,
            prompt: String?, beamSize: Int, vadModel: String?, listener: INpuWhisperListener
        ): Array<String> {
            check(ctx != 0L) { "no model loaded" }
            val file = File(wav)
            val info = checkNotNull(WavIO.readInfo(file)) { "recording unreadable" }
            val events = object : WhisperListener {
                override fun onProgress(percent: Int) { runCatching { listener.onProgress(percent) } }
                override fun onSegment(text: String) { runCatching { listener.onSegment(text) } }
            }
            // always the full 30-s window: under a second on the NPU, and shapes stay the same
            val text = WhisperLib.transcribe(ctx, WavIO.readFloats(file, info, start, count), language, threads, translate,
                prompt, events, false, beamSize, vadModel)
            return arrayOf(text, WhisperLib.detectedLanguage(ctx))
        }

        override fun abort() = WhisperLib.requestAbort()
    }
}
