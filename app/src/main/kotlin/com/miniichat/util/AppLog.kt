package com.miniichat.util

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * error.log in the app's files: messages shown to the user, errors with their stack traces and
 * crashes. Readable (and shareable) under Settings → About → Error log, for fixing bugs later.
 * Kept small: when it grows past [MAX_BYTES] the older half is dropped.
 */
object AppLog {
    private const val MAX_BYTES = 512 * 1024
    private var file: File? = null
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)

    /** Call once at start: sets the file and records crashes before the app dies. */
    fun init(dir: File, appVersion: String) {
        if (file != null) return
        file = File(dir, "error.log")
        write("START", "app $appVersion · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}", null)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { write("CRASH", "uncaught in thread ${t.name}", e) }
            previous?.uncaughtException(t, e)
        }
    }

    fun e(message: String, error: Throwable? = null) = write("ERROR", message, error)
    fun w(message: String, error: Throwable? = null) = write("WARN", message, error)
    fun i(message: String) = write("INFO", message, null)

    val path: File? get() = file

    fun read(): String = synchronized(this) { file?.takeIf { it.exists() }?.readText().orEmpty() }

    fun clear() = synchronized(this) { file?.writeText("") }

    private fun write(level: String, message: String, error: Throwable?) {
        val f = file ?: return
        val time = synchronized(this) { fmt.format(Date()) } // SimpleDateFormat is not thread-safe
        val line = buildString {
            append(time).append(' ').append(level).append("  ").append(message.trim()).append('\n')
            if (error != null) {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                sw.toString().trimEnd().lines().forEach { append("    ").append(it).append('\n') }
            }
        }
        synchronized(this) {
            runCatching {
                if (f.length() > MAX_BYTES) {
                    val keep = f.readText().let { it.substring(it.length / 2) }
                    f.writeText("… (older entries removed)\n" + keep.substringAfter('\n'))
                }
                f.appendText(line)
            }
        }
    }
}
