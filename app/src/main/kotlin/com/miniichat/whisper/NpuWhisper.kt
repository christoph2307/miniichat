package com.miniichat.whisper

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import com.miniichat.llm.Npu
import com.miniichat.util.abortOnCancel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.io.File

/** The NPU could not do it; the CPU has to. */
class NpuFailed(message: String) : Exception(message)

/**
 * Speech recognition on the phone's NPU (Qualcomm Hexagon), about six times as fast as on the CPU of a Galaxy S23.
 * It runs in [NpuWhisperService]'s process: the driver can crash or hang, which must neither end the app nor
 * block a recording. Used by [Transcriber] only, one call at a time.
 */
object NpuWhisper {
    private const val ENABLED = "enabled"
    private const val FAILURES = "failures"
    private const val MAX_FAILURES = 2
    private const val LOAD_SECONDS = 90
    /** Without any progress. A 30-s window takes about two seconds. */
    private const val SILENT_SECONDS = 90
    private const val ABORT_SECONDS = 10

    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences
    private var connection: ServiceConnection? = null
    @Volatile private var engine: INpuWhisper? = null
    private var pid = 0

    fun init(c: Context) {
        app = c.applicationContext
        prefs = app.getSharedPreferences("npu_speech", Context.MODE_PRIVATE)
        // 1.31.0-npu1 to npu3 could download a 2 GB test model that is not used any more
        File(app.filesDir, "npu").takeIf { it.exists() }?.let { old -> Thread { old.deleteRecursively() }.start() }
    }

    fun logFile(c: Context) = File(c.filesDir, "engine/engine-npu.log")
    fun log(): String = runCatching { logFile(app).readText().takeLast(30_000) }.getOrDefault("")

    /** The user's choice. Switching it on also forgets earlier failures. */
    var enabled: Boolean
        get() = prefs.getBoolean(ENABLED, true)
        set(v) { prefs.edit().putBoolean(ENABLED, v).putInt(FAILURES, 0).apply() }

    /** Given up on after failures. */
    val gaveUp: Boolean get() = prefs.getInt(FAILURES, 0) >= MAX_FAILURES

    /** May ask the driver: not on the main thread. */
    fun usableFor(model: File) = enabled && !gaveUp && supports(model) && Npu.usable(Npu.generation)

    /** Only q8_0 models: the NPU has no code for q5, so most of the work would stay on the CPU. */
    fun supports(model: File): Boolean = runCatching {
        DataInputStream(model.inputStream()).use { s ->
            val head = ByteArray(48).also(s::readFully)
            val ints = java.nio.ByteBuffer.wrap(head).order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer()
            ints[0] == 0x67676d6c && ints[11] % 1000 == 7   // magic; format without the version of its layout
        }
    }.getOrDefault(false)

    /** Text and language of a part of [wav]. Throws [NpuFailed] if the CPU has to do it instead. */
    suspend fun transcribe(
        model: File, wav: File, start: Long, count: Int, language: String, threads: Int, opts: TranscribeOptions,
        prompt: String?, listener: WhisperListener
    ): Pair<String, String> {
        val watchdog = Watchdog { runCatching { Process.killProcess(pid) } }
        try {
            val e = connect()
            watchdog.start(LOAD_SECONDS)
            withContext(Dispatchers.IO) { e.prepare(model.absolutePath) }
            currentCoroutineContext().ensureActive()
            watchdog.start(SILENT_SECONDS)
            val events = object : INpuWhisperListener.Stub() {
                override fun onProgress(percent: Int) { watchdog.alive(); listener.onProgress(percent) }
                override fun onSegment(text: String) { watchdog.alive(); listener.onSegment(text) }
            }
            val r = withContext(Dispatchers.IO) {
                abortOnCancel({ watchdog.start(ABORT_SECONDS); runCatching { e.abort() } }) {
                    e.transcribe(wav.absolutePath, start, count, language, threads, opts.translate, prompt, opts.beamSize, opts.vadModel, events)
                }
            }
            if (prefs.getInt(FAILURES, 0) != 0) prefs.edit().putInt(FAILURES, 0).apply()
            return r[0] to r[1]
        } catch (e: Exception) {
            if (e !is RemoteException && e !is IllegalStateException && e !is NpuFailed) throw e
            // also kotlinx's CancellationException is an IllegalStateException
            if (e is kotlinx.coroutines.CancellationException) { if (watchdog.fired) close(); throw e }
            watchdog.stop()
            val died = pid
            val dead = e is RemoteException
            close()
            currentCoroutineContext().ensureActive()
            val reason = if (dead && !watchdog.fired) exitReason(died) else null
            val what = when {
                watchdog.fired -> "no answer"
                reason == ApplicationExitInfo.REASON_LOW_MEMORY -> "not enough memory"
                dead -> "crashed (reason $reason)"
                else -> e.message.orEmpty()
            }
            prefs.edit().putInt(FAILURES, failuresAfter(prefs.getInt(FAILURES, 0), watchdog.fired, reason)).apply()
            throw NpuFailed(what)
        } finally { watchdog.stop() }
    }

    /** A hang costs minutes, so once is enough. Lack of memory says nothing about the NPU. */
    internal fun failuresAfter(before: Int, hung: Boolean, exitReason: Int?) = when {
        hung -> MAX_FAILURES
        exitReason == ApplicationExitInfo.REASON_LOW_MEMORY -> before
        else -> before + 1
    }

    private suspend fun connect(): INpuWhisper {
        engine?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        close()
        val ready = CompletableDeferred<INpuWhisper>()
        val c = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder) { ready.complete(INpuWhisper.Stub.asInterface(service)) }
            override fun onServiceDisconnected(name: ComponentName?) {}   // noticed by the call, or before the next one
        }
        connection = c
        if (!app.bindService(Intent(app, NpuWhisperService::class.java), c, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)) {
            throw NpuFailed("the NPU process could not be started")
        }
        val e = withTimeoutOrNull(20_000) { ready.await() } ?: throw NpuFailed("the NPU process did not start")
        pid = e.pid()
        engine = e
        return e
    }

    /** End the process: frees the model's memory and the NPU. */
    fun close() {
        connection?.let { runCatching { app.unbindService(it) } }
        connection = null
        engine = null
        if (pid != 0) runCatching { Process.killProcess(pid) }
        pid = 0
    }

    private suspend fun exitReason(pid: Int): Int? {
        if (Build.VERSION.SDK_INT < 30) return null
        repeat(10) {
            app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(app.packageName, pid, 1).firstOrNull()?.let { return it.reason }
            delay(500)   // a process with a lot of memory takes a while to disappear
        }
        return null
    }
}

/** Calls [onHang] once if nothing was heard for a number of ticks. Counts instead of looking at the clock: the phone may sleep. */
internal class Watchdog(private val tickMs: Long = 1000, private val onHang: () -> Unit) {
    private var left = 0
    private var thread: Thread? = null
    private var limit = 0
    @Volatile var fired = false
        private set

    @Synchronized fun start(ticks: Int) {
        limit = ticks; left = ticks
        if (thread == null) thread = Thread({ watch() }, "npu-watchdog").apply { isDaemon = true; start() }
    }
    @Synchronized fun alive() { left = limit }
    @Synchronized fun stop() { thread?.interrupt(); thread = null }
    @Synchronized private fun tick(): Boolean {
        if (thread !== Thread.currentThread()) return false
        if (--left > 0) return true
        fired = true
        onHang()
        return false
    }
    private fun watch() { try { do Thread.sleep(tickMs) while (tick()) } catch (_: InterruptedException) {} }
}
