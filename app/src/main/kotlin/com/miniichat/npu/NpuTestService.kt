package com.miniichat.npu

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.system.Os
import com.miniichat.audio.WavIO
import com.miniichat.llm.LlamaLib
import com.miniichat.llm.TokenListener
import com.miniichat.whisper.Transcriber
import com.miniichat.whisper.WhisperLib
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Runs one test in a process of its own (":npu"), because a broken driver or engine may crash or hang it.
 * The process ends after the test, so every test starts with a clean NPU session.
 */
class NpuTestService : Service() {
    override fun onBind(intent: Intent): IBinder {
        val run = File(intent.getStringExtra(EXTRA_RUN)!!)
        // after a crash the system may start the service again: don't repeat the test
        if (File(run, "pid").createNewFile()) {
            File(run, "pid").writeText("${Process.myPid()}")
            Thread {
                val result = File(run, "result")
                try {
                    test(intent, run) { result.appendText(it + "\n") }
                } catch (e: Throwable) {
                    result.appendText("FAILED: ${e.javaClass.simpleName}: ${e.message}\n")
                }
                File(run, "done").createNewFile()
                Process.killProcess(Process.myPid())
            }.start()
        }
        return Binder()
    }

    private fun test(intent: Intent, run: File, say: (String) -> Unit) {
        com.miniichat.llm.Npu.setLibraryPath(this)
        val log = File(run, "log").absolutePath
        val model = File(intent.getStringExtra(EXTRA_MODEL)!!)
        when (val kind = NpuTest.Kind.valueOf(intent.getStringExtra(EXTRA_KIND)!!)) {
            NpuTest.Kind.WHISPER_CPU, NpuTest.Kind.WHISPER_HEXAGON, NpuTest.Kind.WHISPER_HEXAGON_HVX -> {
                WhisperLib.useNpu = kind != NpuTest.Kind.WHISPER_CPU
                if (kind == NpuTest.Kind.WHISPER_HEXAGON_HVX) Os.setenv("GGML_HEXAGON_NHMX", "0", true)
                whisper(model, log, say)
            }
            NpuTest.Kind.WHISPER_QNN -> qnn(File(intent.getStringExtra(EXTRA_QNN)!!), model, say)
            NpuTest.Kind.LLM_CPU, NpuTest.Kind.LLM_HEXAGON -> {
                LlamaLib.useNpu = kind == NpuTest.Kind.LLM_HEXAGON
                Os.setenv("LLAMA_JNI_LOG", log, true)
                llm(model, say)
            }
        }
    }

    private inline fun <T> timed(block: () -> T): Pair<T, Long> {
        val t = System.nanoTime()
        val v = block()
        return v to (System.nanoTime() - t) / 1_000_000
    }

    private fun clip(): FloatArray {
        val f = File(cacheDir, "npu-test.wav")
        assets.open("npu-test.wav").use { i -> f.outputStream().use { i.copyTo(it) } }
        val info = WavIO.readInfo(f) ?: error("test recording unreadable")
        return WavIO.readFloats(f, info, 0, WhisperFeatures.SAMPLES)
    }

    private fun report(text: String, ms: Long, say: (String) -> Unit) {
        val errors = wordErrors(NpuTest.REFERENCE, text)
        say("30 s of speech in %.1f s = %.1fx realtime".format(ms / 1000.0, 30_000.0 / ms))
        say("Word errors: $errors of ${NpuTest.REFERENCE.split(' ').size}")
        say("Text: $text")
    }

    private fun whisper(model: File, log: String, say: (String) -> Unit) {
        WhisperLib.loadError?.let { throw it }
        WhisperLib.setLogFile(log)
        val npu = WhisperLib.useNpu
        if (npu) {
            val devices = WhisperLib.listDevices().trim()
            say("Devices: " + devices.replace('\t', ' ').replace('\n', ';'))
            check(devices.lines().any { it.startsWith("GPU") }) { "NPU not available" }
        }
        say("Loading the model")
        val (ctx, loadMs) = timed { WhisperLib.initContext(model.absolutePath, npu, true) }
        check(ctx != 0L) { "model could not be loaded" }
        say("Model: ${model.name}, loaded in $loadMs ms")
        val threads = Transcriber.defaultThreads()
        say("Encoding")
        repeat(2) {
            val ms = WhisperLib.benchEncode(ctx, threads)
            check(ms >= 0) { "encoder failed" }
            say("Encoder: %.0f ms per 30 s".format(ms))
        }
        val audio = clip()
        say("Transcribing")
        val (text, ms) = timed { WhisperLib.transcribe(ctx, audio, "de", threads, false, null, null, false, 1, null) }
        report(text, ms, say)
        val (_, beamMs) = timed { WhisperLib.transcribe(ctx, audio, "de", threads, false, null, null, false, 5, null) }
        say("With beam search: %.1f s".format(beamMs / 1000.0))
    }

    private fun qnn(dir: File, ggml: File, say: (String) -> Unit) {
        val features = WhisperFeatures.read(ggml)
        // the model is large: free memory at each step tells whether Android ended the test for lack of it
        fun memory() = File("/proc/meminfo").readLines().first { it.startsWith("MemAvailable") }.filter(Char::isDigit).toLong() / 1024
        val watcher = Thread {
            var least = Long.MAX_VALUE
            try { while (true) { memory().let { if (it < least - 100) { least = it; say("  free memory: $it MB") } }; Thread.sleep(100) } } catch (_: InterruptedException) {}
        }.apply { isDaemon = true; start() }
        val (engine, loadMs) = timed { QnnWhisper(dir, features) { say(it) } }
        watcher.interrupt(); watcher.join()
        say("Loaded in $loadMs ms")
        val audio = clip()
        engine.transcribe(audio) // the first run includes set-up work
        val (r, ms) = timed { engine.transcribe(audio) }
        say("Spectrogram: ${r.melMs} ms, encoder: ${r.encoderMs} ms, decoder: ${r.decoderMs} ms for ${r.tokens} tokens")
        report(r.text, ms, say)
    }

    private fun llm(model: File, say: (String) -> Unit) {
        LlamaLib.loadError?.let { throw it }
        check(LlamaLib.npuBuildLoaded == LlamaLib.useNpu) { "NPU engine not available" }
        val (h, loadMs) = timed { LlamaLib.nativeLoad(model.absolutePath, 2048, Transcriber.defaultThreads(), LlamaLib.useNpu) }
        check(h != 0L) { "model could not be loaded" }
        say("Model: ${model.name}, loaded in $loadMs ms")
        val message = "Fasse den folgenden Text in drei Stichpunkten zusammen.\n\n" + List(6) { NpuTest.REFERENCE }.joinToString("\n")
        val prompt = LlamaLib.nativeApplyTemplate(h, arrayOf("user".toByteArray()), arrayOf(message.toByteArray())) ?: message.toByteArray()
        val promptTokens = LlamaLib.nativeCountTokens(h, prompt)
        val out = ByteArrayOutputStream()
        var count = 0; var first = 0L; var last = 0L
        LlamaLib.nativeResetAbort()
        val start = System.nanoTime()
        val rc = LlamaLib.nativeGenerate(h, prompt, 128, 0f, 1f, 1, object : TokenListener {
            override fun onToken(bytes: ByteArray): Boolean {
                last = System.nanoTime()
                if (count++ == 0) first = last
                out.write(bytes)
                return true
            }
        })
        check(rc >= 0 && count > 1) { "generation failed (code $rc, $count tokens)" }
        val readSecs = (first - start) / 1e9
        say("Reading: %.0f tokens/s (%d tokens in %.1f s)".format(promptTokens / readSecs, promptTokens, readSecs))
        say("Writing: %.1f tokens/s".format((count - 1) / ((last - first) / 1e9)))
        say("Text: " + out.toString("UTF-8").trim())
    }

    companion object {
        const val EXTRA_RUN = "run"
        const val EXTRA_KIND = "kind"
        const val EXTRA_MODEL = "model"
        const val EXTRA_QNN = "qnn"
    }
}
