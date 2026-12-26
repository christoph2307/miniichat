package com.miniichat.whisper

import com.miniichat.util.tr
import android.content.Context
import android.net.Uri
import com.miniichat.util.downloadResumable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class DownloadProgress(val bytes: Long, val total: Long, val error: String? = null) {
    val fraction: Float get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/**
 * Downloads / imports / deletes model files in filesDir/<dirName>: ggml Whisper models (*.bin,
 * default) or GGUF language models (dirName "llm", extension ".gguf").
 */
class WhisperModelManager(
    context: Context,
    private val dirName: String = "whisper",
    private val extension: String = ".bin"
) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    val dir: File get() = File(app.filesDir, dirName).apply { mkdirs() }

    private val _installed = MutableStateFlow(scanInstalled())
    /** File names (ggml-*.bin) present on disk. */
    val installed: StateFlow<Set<String>> = _installed.asStateFlow()

    private val _downloads = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadProgress>> = _downloads.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()

    fun fileFor(fileName: String): File = File(dir, fileName)

    private fun scanInstalled(): Set<String> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(extension) }?.map { it.name }?.toSet() ?: emptySet()

    fun refresh() { _installed.value = scanInstalled() }

    fun download(fileName: String, url: String) {
        if (jobs[fileName]?.isActive == true) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val target = fileFor(fileName)
            val part = File(dir, "$fileName.part")
            try {
                downloadResumable(http, url, part, isActive = { isActive }) { done, total ->
                    if (isActive) _downloads.update { it + (fileName to DownloadProgress(done, total)) }
                }
                ensureActive()
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) throw RuntimeException(tr("Could not move model file", "Modelldatei lässt sich nicht verschieben"))
                _downloads.update { it - fileName }
                refresh()
            } catch (e: Exception) {
                if (isActive) {
                    _downloads.update { it + (fileName to DownloadProgress(0, 0, e.message ?: tr("Download failed", "Download fehlgeschlagen"))) }
                }
            } finally {
                jobs.remove(fileName, coroutineContext.job)
            }
        }
        jobs[fileName] = job
        job.start()
    }

    fun cancel(fileName: String) {
        jobs.remove(fileName)?.cancel()
        File(dir, "$fileName.part").delete()
        _downloads.update { it - fileName }
    }

    fun clearError(fileName: String) {
        if (_downloads.value[fileName]?.error != null) _downloads.update { it - fileName }
    }

    fun delete(fileName: String) {
        fileFor(fileName).delete()
        refresh()
    }

    /** Copy a user-supplied ggml .bin (e.g. a fine-tuned model) into the model dir. */
    suspend fun import(uri: Uri, displayName: String): String = withContext(Dispatchers.IO) {
        var name = displayName.substringAfterLast('/').ifBlank { "custom$extension" }
        if (!name.endsWith(extension)) name += extension
        if (extension == ".bin" && !name.startsWith("ggml-")) name = "ggml-$name"
        val target = fileFor(name)
        // copy under another name first: a copy that breaks off must not look like (or replace) a model
        val tmp = File(dir, "$name.import")
        try {
            app.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { tr("Cannot open file", "Datei lässt sich nicht öffnen") }
                FileOutputStream(tmp).use { input.copyTo(it, 256 * 1024) }
            }
            if (!tmp.renameTo(target)) throw java.io.IOException(tr("Could not store the model file", "Die Modelldatei konnte nicht gespeichert werden"))
        } finally {
            tmp.delete()
        }
        refresh()
        name
    }
}
