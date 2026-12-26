package com.miniichat.util

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Download into [part], continuing where an earlier attempt stopped. Returns when [part] is complete.
 * Blocking; when [isActive] turns false, copying stops with an [IOException].
 */
internal fun downloadResumable(
    http: OkHttpClient, url: String, part: File,
    isActive: () -> Boolean,
    onProgress: (done: Long, total: Long) -> Unit
) {
    for (attempt in 1..2) {
        val existing = part.length() // 0 if missing
        val req = Request.Builder().url(url).apply { if (existing > 0) header("Range", "bytes=$existing-") }.build()
        val finished = http.newCall(req).execute().use { resp ->
            if (resp.code == 416 && existing > 0) {
                // nothing left to send: complete already (stopped just before the rename), or not our file
                val size = resp.header("Content-Range")?.substringAfter("*/", "")?.toLongOrNull()
                if (size == existing) return
                part.delete()
                return@use false
            }
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            save(resp, part, if (resp.code == 206) existing else 0L, isActive, onProgress)
            true
        }
        if (finished) return
    }
    throw IOException(tr("Download failed: the server refuses to send the file", "Download fehlgeschlagen: Der Server gibt die Datei nicht heraus"))
}

private fun save(resp: Response, part: File, start: Long, isActive: () -> Boolean, onProgress: (Long, Long) -> Unit) {
    val body = resp.body ?: throw IOException(tr("Empty body", "Leere Antwort"))
    val total = body.contentLength().let { if (it >= 0) it + start else -1L }
    var done = start
    onProgress(done, total)
    FileOutputStream(part, start > 0).use { out ->
        body.byteStream().use { input ->
            val buf = ByteArray(256 * 1024)
            var lastEmit = 0L
            while (true) {
                if (!isActive()) throw IOException(tr("Cancelled", "Abgebrochen"))
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                done += n
                val now = System.currentTimeMillis()
                if (now - lastEmit > 250) { onProgress(done, total); lastEmit = now }
            }
        }
    }
    if (total >= 0 && done < total) throw IOException(tr("Download incomplete", "Download unvollständig"))
}
