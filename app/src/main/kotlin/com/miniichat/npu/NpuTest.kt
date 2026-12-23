package com.miniichat.npu

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.Process
import com.miniichat.llm.Npu
import com.miniichat.util.abortOnCancel
import com.miniichat.util.downloadResumable
import com.miniichat.whisper.Transcriber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.util.zip.ZipFile

/** Compares ways to run speech recognition and the on-device chat on the NPU with the CPU. */
object NpuTest {
    enum class Kind(val title: String) {
        WHISPER_CPU("Speech: CPU (as now)"),
        WHISPER_HEXAGON("Speech: NPU with whisper.cpp"),
        WHISPER_HEXAGON_HVX("Speech: NPU with whisper.cpp, without matrix unit"),
        WHISPER_QNN("Speech: NPU with Qualcomm's model"),
        LLM_CPU("Chat: CPU (as now)"),
        LLM_HEXAGON("Chat: NPU with llama.cpp"),
    }

    /** FLEURS (Google, CC BY 4.0), German, three sentences. */
    const val REFERENCE = "Ich weiß nicht, ob Sie das wussten, aber die meisten Waren aus Mittelamerika kamen zollfrei in unser Land. " +
        "Dies wurde üblich, doch das Eisen sorgte für mehr Verschleiß an den hölzernen Rädern der Wagen. " +
        "Safaris sind vielleicht die größte Touristenattraktion in Afrika und der Höhepunkt für viele Besucher."

    private const val QNN_NAME = "whisper_large_v3_turbo-precompiled_qnn_onnx-float-qualcomm_qcs8550_proxy"
    private const val QNN_URL = "https://qaihub-public-assets.s3.us-west-2.amazonaws.com/qai-hub-models/models/" +
        "whisper_large_v3_turbo/releases/v0.70.0/$QNN_NAME.zip"
    /** Each test takes well under a minute when it works. */
    private const val TIMEOUT_MS = 3 * 60_000L
    private val logs = StringBuffer()

    data class State(val running: String? = null, val progress: Float? = null, val report: String = "")

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    private fun dir(c: Context) = File(c.filesDir, "npu").apply { mkdirs() }
    private fun qnnDir(c: Context) = File(dir(c), QNN_NAME)
    fun qnnInstalled(c: Context) = File(qnnDir(c), "complete").exists()
    fun deleteQnn(c: Context) { dir(c).deleteRecursively() }

    /** Qualcomm's model is compiled for one chip: the Snapdragon 8 Gen 2 (SM8550). */
    val chip: String get() = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE
    val qnnFits: Boolean get() = chip.startsWith("SM8550")

    fun cancel() { job?.cancel() }

    fun downloadQnn(c: Context) = start("Downloading Qualcomm's model") {
        val zip = File(dir(c), "model.zip.part")
        check(dir(c).usableSpace > 4_500_000_000L - zip.length()) { "not enough free storage: 4.5 GB needed" }
        val http = OkHttpClient()
        abortOnCancel({ http.dispatcher.cancelAll() }) {
            downloadResumable(http, QNN_URL, zip, { job?.isActive != false }) { done, total ->
                _state.update { it.copy(progress = if (total > 0) done.toFloat() / total else null) }
            }
        }
        _state.update { it.copy(running = "Unpacking", progress = null) }
        val root = dir(c).canonicalPath + File.separator
        ZipFile(zip).use { z ->
            for (e in z.entries()) {
                val f = File(dir(c), e.name)
                require(f.canonicalPath.startsWith(root)) { "unexpected path in archive" }
                if (e.isDirectory) continue
                f.parentFile?.mkdirs()
                z.getInputStream(e).use { i -> f.outputStream().use { o ->
                    val buf = ByteArray(1 shl 20)
                    while (true) {
                        currentJobActive()
                        val n = i.read(buf); if (n < 0) break
                        o.write(buf, 0, n)
                    }
                } }
            }
        }
        zip.delete()
        File(qnnDir(c), "complete").createNewFile()
    }

    private fun currentJobActive() { if (job?.isActive == false) throw kotlinx.coroutines.CancellationException() }

    /** [whisper] and [llm] may be null: those tests are left out. */
    fun run(c: Context, whisper: File?, llm: File?) = start("Preparing") {
        val app = c.applicationContext
        val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName
        _state.update { it.copy(report = "NPU test, MiniiChat Lab $version\n${Build.MANUFACTURER} ${Build.MODEL}, chip $chip, Android ${Build.VERSION.RELEASE}\n${Transcriber.cpuLayout()}\n") }
        logs.setLength(0)
        val hexagon = Npu.usable(Npu.generation)
        _state.update { it.copy(report = it.report + "NPU: " + (Npu.generation?.let { g -> "Qualcomm Hexagon v$g" } ?: "none this app can use") + "\n") }
        suspend fun one(kind: Kind, model: File): Boolean {
            _state.update { it.copy(running = kind.title) }
            val before = _state.value.report + "\n■ ${kind.title}\n"
            save(app)
            val (ok, text, log) = runOne(app, kind, model) { sofar -> _state.update { it.copy(report = before + sofar + "\n") } }
            _state.update { it.copy(report = "$before$text\n") }
            if (kind != Kind.WHISPER_CPU && kind != Kind.LLM_CPU) logs.append("\n--- log: ${kind.title} ---\n").append(log)
            save(app)
            currentCoroutineContext().ensureActive()
            delay(1_000)
            return ok
        }
        if (whisper != null) {
            one(Kind.WHISPER_CPU, whisper)
            if (hexagon && !one(Kind.WHISPER_HEXAGON, whisper)) one(Kind.WHISPER_HEXAGON_HVX, whisper)
            if (qnnInstalled(app)) one(Kind.WHISPER_QNN, whisper)
        }
        if (llm != null) {
            one(Kind.LLM_CPU, llm)
            if (hexagon) one(Kind.LLM_HEXAGON, llm)
        }
    }

    /** After every step, so that a report never shows an earlier run. */
    private fun save(c: Context) { File(c.filesDir, "npu-report.txt").writeText(_state.value.report + logs) }

    /** Report of the last run with the engines' logs, for sharing. */
    fun fullReport(c: Context): String =
        if (_state.value.report.isNotBlank()) _state.value.report + logs
        else runCatching { File(c.filesDir, "npu-report.txt").readText() }.getOrDefault("")

    private fun start(title: String, block: suspend () -> Unit) {
        if (job?.isActive == true) return
        _state.update { it.copy(running = title, progress = null) }
        job = scope.launch {
            try { block() } catch (e: Exception) {
                if (isActive) _state.update { it.copy(report = it.report + "\n${e.message}\n") }
            } finally { _state.update { it.copy(running = null, progress = null) } }
        }
    }

    private suspend fun runOne(app: Context, kind: Kind, model: File, progress: (String) -> Unit): Triple<Boolean, String, String> {
        val run = File(app.cacheDir, "npu-run").apply { deleteRecursively(); mkdirs() }
        val gone = kotlinx.coroutines.CompletableDeferred<Unit>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {}
            override fun onServiceDisconnected(name: ComponentName?) { gone.complete(Unit) }
        }
        val intent = Intent(app, NpuTestService::class.java)
            .putExtra(NpuTestService.EXTRA_RUN, run.absolutePath)
            .putExtra(NpuTestService.EXTRA_KIND, kind.name)
            .putExtra(NpuTestService.EXTRA_MODEL, model.absolutePath)
            .putExtra(NpuTestService.EXTRA_QNN, qnnDir(app).absolutePath)
        withContext(Dispatchers.Main) { app.bindService(intent, connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT) }
        var finished = false
        var cancelled = false
        try {
            finished = withTimeoutOrNull(TIMEOUT_MS) {
                while (withTimeoutOrNull(500) { gone.await() } == null) progress(runCatching { File(run, "result").readText().trim() }.getOrDefault(""))
            } != null
        } catch (e: kotlinx.coroutines.CancellationException) {
            cancelled = true    // still report how far it got
        } finally {
            runCatching { app.unbindService(connection) }
            // cancelled or hanging: end the test process
            if (!finished) runCatching { File(run, "pid").readText().toInt() }.getOrNull()?.let(Process::killProcess)
        }
        val done = File(run, "done").exists()
        var text = runCatching { File(run, "result").readText().trim() }.getOrDefault("")
        if (cancelled) text += "\nFAILED: cancelled while it was running"
        else if (!finished) text += "\nFAILED: no answer after ${TIMEOUT_MS / 60_000} minutes"
        else if (!done) text += "\nFAILED: the test process crashed. " + exitReason(app, run)
        val engineLog = runCatching { File(run, "log").readText().let { if (it.length > 14_000) it.take(7_000) + "\n[…]\n" + it.takeLast(7_000) else it } }.getOrDefault("")
        val log = engineLog + if (done && "FAILED" !in text) "" else "\n[system log]\n" + systemLog(run)
        return Triple(done && "FAILED" !in text, text.trim(), log)
    }

    /** What the ended test process wrote to Android's log (apps may read their own entries). */
    private fun systemLog(run: File): String = runCatching {
        val pid = File(run, "pid").readText().trim()
        ProcessBuilder("logcat", "-d", "-v", "brief", "--pid=$pid").redirectErrorStream(true).start()
            .inputStream.bufferedReader().use { it.readText() }.takeLast(12_000)
    }.getOrElse { "(${it.message})" }

    private suspend fun exitReason(app: Context, run: File): String {
        if (Build.VERSION.SDK_INT < 30) return ""
        val pid = runCatching { File(run, "pid").readText().toInt() }.getOrNull() ?: return ""
        // a process with a lot of memory takes a while to disappear
        repeat(20) {
            delay(500)
            app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(app.packageName, pid, 1).firstOrNull()?.let {
                return "reason=${it.reason} status=${it.status} memory=${it.rss / 1024} MB ${it.description.orEmpty()}"
            }
        }
        return "(no reason recorded)"
    }
}
