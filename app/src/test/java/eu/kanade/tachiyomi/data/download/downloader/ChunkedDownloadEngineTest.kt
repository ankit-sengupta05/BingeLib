package eu.kanade.tachiyomi.data.download.downloader

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files

class ChunkedDownloadEngineTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var server: HttpServer
    private lateinit var client: OkHttpClient
    private lateinit var store: ChunkedDownloadStore
    private lateinit var engine: ChunkedDownloadEngine

    private val payload = ByteArray(256 * 1024) { (it % 251).toByte() }
    private var supportRanges = true
    private var serveHtmlError = false

    @BeforeEach
    fun setUp() {
        client = OkHttpClient()
        store = ChunkedDownloadStore(File(tempDir, "state"))
        engine = ChunkedDownloadEngine(store)
        supportRanges = true
        serveHtmlError = false

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.mp4") { exchange ->
            if (serveHtmlError) {
                val html = "<!DOCTYPE html><html><body>502 Bad Gateway</body></html>".toByteArray()
                exchange.responseHeaders.add("Content-Type", "text/html")
                exchange.sendResponseHeaders(200, html.size.toLong())
                exchange.responseBody.use { it.write(html) }
                return@createContext
            }

            val rangeHeader = exchange.requestHeaders.getFirst("Range")
            if (supportRanges && rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                val spec = rangeHeader.removePrefix("bytes=")
                val parts = spec.split("-")
                val start = parts[0].toLong()
                val end = parts.getOrNull(1)?.takeIf { it.isNotBlank() }?.toLong() ?: (payload.size - 1L)
                val clampedEnd = minOf(end, payload.size - 1L)
                val length = (clampedEnd - start + 1).toInt()
                exchange.responseHeaders.add("Accept-Ranges", "bytes")
                exchange.responseHeaders.add("Content-Range", "bytes $start-$clampedEnd/${payload.size}")
                exchange.responseHeaders.add("Content-Type", "video/mp4")
                exchange.sendResponseHeaders(206, length.toLong())
                exchange.responseBody.use { it.write(payload, start.toInt(), length) }
            } else {
                exchange.responseHeaders.add("Content-Type", "video/mp4")
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
        }
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.stop(0)
    }

    private fun url(): String = "http://127.0.0.1:${server.address.port}/video.mp4"

    @Test
    fun `multi-thread range download writes exact bytes and cleans state`() = runBlocking {
        val partFile = File(tempDir, "ep1.mp4.part")
        val targetFile = File(tempDir, "ep1.mp4")

        val result = engine.download(
            taskId = "task-multi",
            url = url(),
            headers = Headers.headersOf(),
            client = client,
            partFile = partFile,
            targetFile = targetFile,
            threadCount = 4,
        )

        assertTrue(result.exists())
        assertFalse(partFile.exists())
        assertArrayEquals(payload, targetFile.readBytes())
        assertEquals(null, store.load("task-multi"))
    }

    @Test
    fun `falls back to single-stream when server does not support Range`() = runBlocking {
        supportRanges = false
        val partFile = File(tempDir, "ep2.mp4.part")
        val targetFile = File(tempDir, "ep2.mp4")

        engine.download(
            taskId = "task-single",
            url = url(),
            headers = Headers.headersOf(),
            client = client,
            partFile = partFile,
            targetFile = targetFile,
            threadCount = 4,
        )

        assertTrue(targetFile.exists())
        assertArrayEquals(payload, targetFile.readBytes())
    }

    @Test
    fun `resumes from persisted chunk state and auto-repairs incomplete chunk`() = runBlocking {
        val partFile = File(tempDir, "ep3.mp4.part")
        val targetFile = File(tempDir, "ep3.mp4")

        // Pre-populate .part with zeros and mark 3 of 4 chunks completed, 1 incomplete
        Files.write(partFile.toPath(), ByteArray(payload.size))
        val chunks = engine.buildChunks(payload.size.toLong(), 4).mapIndexed { idx, chunk ->
            if (idx < 3) {
                System.arraycopy(payload, chunk.startByte.toInt(), ByteArray(chunk.expectedSize.toInt()), 0, 0)
                // Write valid bytes for first 3 chunks
                java.io.RandomAccessFile(partFile, "rw").use { raf ->
                    raf.seek(chunk.startByte)
                    raf.write(payload, chunk.startByte.toInt(), chunk.expectedSize.toInt())
                }
                chunk.copy(downloadedBytes = chunk.expectedSize, completed = true)
            } else {
                chunk.copy(downloadedBytes = 0L, completed = false)
            }
        }
        store.saveAtomic(
            "task-resume",
            ChunkedDownloadMetadata(
                url = url(),
                totalBytes = payload.size.toLong(),
                supportsRanges = true,
                chunks = chunks,
            ),
        )

        engine.download(
            taskId = "task-resume",
            url = url(),
            headers = Headers.headersOf(),
            client = client,
            partFile = partFile,
            targetFile = targetFile,
            threadCount = 4,
        )

        assertTrue(targetFile.exists())
        assertArrayEquals(payload, targetFile.readBytes())
    }

    @Test
    fun `rejects HTML error page disguised as media`() {
        serveHtmlError = true
        val partFile = File(tempDir, "ep4.mp4.part")
        val targetFile = File(tempDir, "ep4.mp4")

        assertThrows(HtmlErrorPageException::class.java) {
            runBlocking {
                engine.download(
                    taskId = "task-html",
                    url = url(),
                    headers = Headers.headersOf(),
                    client = client,
                    partFile = partFile,
                    targetFile = targetFile,
                    threadCount = 4,
                )
            }
        }
        assertFalse(targetFile.exists())
    }
}
