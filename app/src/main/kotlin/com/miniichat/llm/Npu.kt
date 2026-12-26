package com.miniichat.llm

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Process
import android.system.Os
import com.miniichat.util.AppLog

/**
 * The phone's NPU as far as llama.cpp can use it: Qualcomm Hexagon, on any phone whose chip reports a
 * generation the engine was built for. Other makers' chips are covered by [SystemModel]. The driver can take the whole app down, so work on it is marked:
 * if the app died during it, that model runs on the CPU from then on (until the setting is switched on again).
 */
object Npu {
    private lateinit var prefs: SharedPreferences
    private const val PENDING = "pending"
    private const val PENDING_PID = "pending_pid"
    private const val OFF = "off"
    private const val PROBE = "chip detection"

    /** Worth asking the driver? Apps can only reach it since Android 12. */
    val mayExist: Boolean by lazy {
        Build.VERSION.SDK_INT >= 31 && LlamaLib.cpuSupported && Build.SOC_MANUFACTURER.lowercase() in setOf("qti", "qualcomm")
    }

    /** Hexagon generation reported by the chip (73 = Snapdragon 8 Gen 2), null without one. Loads the engine: not on the main thread. */
    val generation: Int? by lazy {
        if (!mayExist || PROBE in switchedOff || !LlamaLib.isAvailable || !LlamaLib.npuBuildLoaded) null
        else guarded(PROBE, true) { LlamaLib.nativeNpuGeneration() }.takeIf { it > 0 }
    }

    /** The engine would run code for generation 73 on older chips, too, and crash there. */
    internal fun usable(generation: Int?) = generation != null && generation >= 73

    /** Models that crashed on the NPU. */
    val switchedOff: Set<String> get() = prefs.getStringSet(OFF, null).orEmpty()

    fun init(c: Context) {
        prefs = c.getSharedPreferences("npu", Context.MODE_PRIVATE)
        if (mayExist) setLibraryPath(c)
        val model = prefs.getString(PENDING, null) ?: return
        val pid = prefs.getInt(PENDING_PID, 0)
        if (pid == Process.myPid()) return
        prefs.edit().remove(PENDING).apply()
        val reason = if (Build.VERSION.SDK_INT < 30) null else runCatching {
            c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(c.packageName, pid, 1).firstOrNull()?.reason
        }.getOrNull()
        if (reason != null && diedFromWork(reason)) {
            AppLog.e("The app died (reason $reason) while $model ran on the NPU: using the CPU from now on")
            switchOff(model)
        }
    }

    /** Where the NPU looks for its half of the engine; must be set before the library is loaded. */
    fun setLibraryPath(c: Context) = Os.setenv(
        "ADSP_LIBRARY_PATH",
        "${c.applicationInfo.nativeLibraryDir};/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp;/dsp", true
    )

    fun usableFor(model: String) = model !in switchedOff && PROBE !in switchedOff && usable(generation)

    fun switchOff(model: String) { prefs.edit().putStringSet(OFF, switchedOff + model).apply() }
    fun reset() { prefs.edit().remove(OFF).apply() }

    fun <T> guarded(model: String, npu: Boolean, block: () -> T): T {
        if (!npu) return block()
        prefs.edit().putString(PENDING, model).putInt(PENDING_PID, Process.myPid()).commit()
        try { return block() } finally { prefs.edit().remove(PENDING).commit() }
    }

    /** Crashed or killed for lack of memory, as opposed to closed by the user or updated. */
    internal fun diedFromWork(reason: Int) = reason in setOf(
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
        ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_LOW_MEMORY
    )
}
