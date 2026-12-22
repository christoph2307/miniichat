package com.miniichat.util

import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress

class ResumableDownloadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val data = ByteArray(700_000) { (it * 31).toByte() }
    private val ranges = mutableListOf<String?>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/m") { ex ->
            val range = ex.requestHeaders.getFirst("Range"); ranges += range
            val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            if (range != null && from >= data.size) {
                ex.responseHeaders.add("Content-Range", "bytes */${data.size}")
                ex.sendResponseHeaders(416, -1)
            } else {
                ex.sendResponseHeaders(if (range != null) 206 else 200, (data.size - from).toLong())
                ex.responseBody.write(data, from, data.size - from)
            }
            ex.close()
        }
        start()
    }
    @After fun stop() = server.stop(0)

    private fun load(part: File, active: Boolean = true) = downloadResumable(
        OkHttpClient(), "http://127.0.0.1:${server.address.port}/m", part, { active }) { _, _ -> }

    @Test fun continuesAnInterruptedDownload() {
        val part = tmp.newFile().apply { writeBytes(data.copyOf(300_000)) }
        load(part)
        assertArrayEquals(data, part.readBytes())
        assertEquals(listOf<String?>("bytes=300000-"), ranges)
    }

    @Test fun completePartIsAccepted() {
        val part = tmp.newFile().apply { writeBytes(data) }
        load(part)
        assertArrayEquals(data, part.readBytes())
        assertEquals(1, ranges.size)
    }

    @Test fun oversizedPartStartsAgain() {
        val part = tmp.newFile().apply { writeBytes(data + 1) }
        load(part)
        assertArrayEquals(data, part.readBytes())
        assertEquals(listOf("bytes=700001-", null), ranges)
    }

    @Test fun stopsWhenCancelled() {
        assertThrows(IOException::class.java) { load(File(tmp.root, "new"), active = false) }
    }
}
