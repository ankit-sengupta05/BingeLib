package eu.kanade.tachiyomi.data.download.downloader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicLongArray

class HtmlErrorPageException(message: String) : IOException(message)
class DownloadIntegrityException(message: String) : IOException(message)

data class ProbeResult(
    val totalBytes: Long,
    val supportsRanges: Boolean,
)

class ChunkedDownloadEngine(
    private val store: ChunkedDownloadStore,
) {
    companion object {
        private const val BUFFER_SIZE = 256 * 1024
        private const val PERSIST_INTERVAL_BYTES = 256 * 1024L
        private const val MAX_REPAIR_ATTEMPTS = 3

        private val HTML_SIGNATURES = listOf(
            "<!doctype html",
            "<html",
            "<head>",
            "<title>",
        )
    }

    fun probe(
        url: String,
        headers: Headers,
        client: OkHttpClient,
    ): ProbeResult {
        val probeHeaders = headers.newBuilder()
            .set("Range", "bytes=0-0")
            .build()
        val request = Request.Builder()
            .url(url)
            .headers(probeHeaders)
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val contentType = response.header("Content-Type")?.lowercase().orEmpty()
            if (contentType.contains("text/html") || contentType.contains("application/xhtml+xml")) {
                throw HtmlErrorPageException("Server returned HTML error page ($contentType)")
            }
            if (!response.isSuccessful && response.code != 206) {
                throw IOException("Probe failed with HTTP ${response.code}")
            }

            val supportsRanges = response.code == 206 ||
                response.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
            val contentRange = response.header("Content-Range")
            val totalBytes = if (contentRange != null && contentRange.contains("/")) {
                contentRange.substringAfterLast("/").toLongOrNull() ?: -1L
            } else {
                response.header("Content-Length")?.toLongOrNull() ?: -1L
            }
            return ProbeResult(totalBytes = totalBytes, supportsRanges = supportsRanges)
        }
    }

    suspend fun download(
        taskId: String,
        url: String,
        headers: Headers,
        client: OkHttpClient,
        partFile: File,
        targetFile: File,
        threadCount: Int,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        val fastClient = client.newBuilder()
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 128
                    maxRequestsPerHost = 32
                },
            )
            .build()
        val clampedThreads = threadCount.coerceIn(1, 16)
        val probeResult = probe(url, headers, client)
        val totalBytes = probeResult.totalBytes
        val supportsRanges = probeResult.supportsRanges

        if (!supportsRanges || totalBytes <= 0L || clampedThreads == 1) {
            return@withContext downloadSingleStream(
                taskId = taskId,
                url = url,
                headers = headers,
                client = client,
                partFile = partFile,
                targetFile = targetFile,
                totalBytes = totalBytes,
                supportsRanges = supportsRanges,
                onProgress = onProgress,
            )
        }

        val existing = store.load(taskId)
        var metadata = if (
            existing != null &&
            existing.url == url &&
            existing.totalBytes == totalBytes &&
            existing.supportsRanges &&
            existing.chunks.isNotEmpty() &&
            partFile.exists()
        ) {
            existing
        } else {
            val chunks = buildChunks(totalBytes, clampedThreads)
            ChunkedDownloadMetadata(
                url = url,
                totalBytes = totalBytes,
                supportsRanges = true,
                chunks = chunks,
            ).also {
                if (partFile.exists()) partFile.delete()
                RandomAccessFile(partFile, "rw").use { raf ->
                    raf.setLength(totalBytes)
                }
                store.saveAtomic(taskId, it)
            }
        }

        var attempt = 0
        while (true) {
            downloadIncompleteChunks(
                taskId = taskId,
                metadata = metadata,
                headers = headers,
                client = client,
                partFile = partFile,
                onProgress = onProgress,
            )

            val loaded = store.load(taskId) ?: metadata
            val invalidChunks = findInvalidChunks(loaded, partFile)
            if (invalidChunks.isEmpty()) {
                verifyNoHtmlPayload(partFile)
                finalizePartFile(partFile, targetFile)
                store.delete(taskId)
                break
            }

            attempt++
            if (attempt >= MAX_REPAIR_ATTEMPTS) {
                partFile.delete()
                store.delete(taskId)
                throw DownloadIntegrityException(
                    "Integrity verification failed after $MAX_REPAIR_ATTEMPTS repair attempts",
                )
            }

            // Auto-repair only incomplete/corrupted chunks
            val repairedChunks = loaded.chunks.map { chunk ->
                if (chunk.index in invalidChunks) {
                    chunk.copy(downloadedBytes = 0L, completed = false)
                } else {
                    chunk
                }
            }
            metadata = loaded.copy(chunks = repairedChunks)
            store.saveAtomic(taskId, metadata)
        }
        return@withContext targetFile
    }

    private suspend fun downloadIncompleteChunks(
        taskId: String,
        metadata: ChunkedDownloadMetadata,
        headers: Headers,
        client: OkHttpClient,
        partFile: File,
        onProgress: (Long, Long) -> Unit,
    ) = coroutineScope {
        val chunkProgress = AtomicLongArray(metadata.chunks.size)
        metadata.chunks.forEach { chunk ->
            chunkProgress.set(chunk.index, chunk.downloadedBytes)
        }

        fun reportTotal() {
            var sum = 0L
            for (i in 0 until chunkProgress.length()) {
                sum += chunkProgress.get(i)
            }
            onProgress(sum, metadata.totalBytes)
        }
        reportTotal()

        val stateLock = Any()
        val mutableChunks = metadata.chunks.toMutableList()

        FileChannel.open(
            partFile.toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            StandardOpenOption.READ,
        ).use { channel ->
            val jobs = metadata.chunks
                .filter { !it.isFullyDownloaded }
                .map { chunk ->
                    async(Dispatchers.IO) {
                        val resumeOffset = chunk.downloadedBytes.coerceIn(0L, chunk.expectedSize)
                        if (resumeOffset >= chunk.expectedSize) {
                            synchronized(stateLock) {
                                mutableChunks[chunk.index] = chunk.copy(
                                    downloadedBytes = chunk.expectedSize,
                                    completed = true,
                                )
                                store.saveAtomic(taskId, metadata.copy(chunks = mutableChunks.toList()))
                            }
                            return@async
                        }

                        val rangeStart = chunk.startByte + resumeOffset
                        val rangeHeaders = headers.newBuilder()
                            .set("Range", "bytes=$rangeStart-${chunk.endByte}")
                            .build()
                        val request = Request.Builder()
                            .url(metadata.url)
                            .headers(rangeHeaders)
                            .get()
                            .build()

                        var writtenForChunk = resumeOffset
                        var lastPersisted = resumeOffset

                        try {
                            client.newCall(request).execute().use { response ->
                                val contentType = response.header("Content-Type")?.lowercase().orEmpty()
                                if (contentType.contains("text/html") ||
                                    contentType.contains("application/xhtml+xml")
                                ) {
                                    throw HtmlErrorPageException("Chunk ${chunk.index} received HTML error page")
                                }
                                if (response.code != 206 && response.code != 200) {
                                    throw IOException("Chunk ${chunk.index} HTTP ${response.code}")
                                }
                                val body = response.body
                                val buffer = ByteArray(BUFFER_SIZE)
                                body.byteStream().use { input ->
                                    while (true) {
                                        ensureActive()
                                        val read = input.read(buffer)
                                        if (read == -1) break
                                        val writePos = chunk.startByte + writtenForChunk
                                        val byteBuf = ByteBuffer.wrap(buffer, 0, read)
                                        while (byteBuf.hasRemaining()) {
                                            channel.write(byteBuf, writePos + (read - byteBuf.remaining()))
                                        }
                                        writtenForChunk += read
                                        chunkProgress.set(chunk.index, writtenForChunk)
                                        reportTotal()

                                        if (writtenForChunk - lastPersisted >= PERSIST_INTERVAL_BYTES) {
                                            lastPersisted = writtenForChunk
                                            synchronized(stateLock) {
                                                mutableChunks[chunk.index] = chunk.copy(
                                                    downloadedBytes = writtenForChunk,
                                                    completed = false,
                                                )
                                                store.saveAtomic(taskId, metadata.copy(chunks = mutableChunks.toList()))
                                            }
                                        }
                                    }
                                }
                            }
                            synchronized(stateLock) {
                                val done = writtenForChunk == chunk.expectedSize
                                mutableChunks[chunk.index] = chunk.copy(
                                    downloadedBytes = writtenForChunk,
                                    completed = done,
                                )
                                store.saveAtomic(taskId, metadata.copy(chunks = mutableChunks.toList()))
                            }
                        } catch (e: CancellationException) {
                            synchronized(stateLock) {
                                mutableChunks[chunk.index] = chunk.copy(
                                    downloadedBytes = writtenForChunk,
                                    completed = writtenForChunk == chunk.expectedSize,
                                )
                                store.saveAtomic(taskId, metadata.copy(chunks = mutableChunks.toList()))
                            }
                            throw e
                        }
                    }
                }
            jobs.awaitAll()
        }
    }

    private suspend fun downloadSingleStream(
        taskId: String,
        url: String,
        headers: Headers,
        client: OkHttpClient,
        partFile: File,
        targetFile: File,
        totalBytes: Long,
        supportsRanges: Boolean,
        onProgress: (Long, Long) -> Unit,
    ): File = coroutineScope {
        val existingBytes = if (supportsRanges && partFile.exists()) partFile.length() else 0L
        val reqHeadersBuilder = headers.newBuilder()
        if (supportsRanges && existingBytes > 0L) {
            reqHeadersBuilder.set("Range", "bytes=$existingBytes-")
        }
        val request = Request.Builder()
            .url(url)
            .headers(reqHeadersBuilder.build())
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val contentType = response.header("Content-Type")?.lowercase().orEmpty()
            if (contentType.contains("text/html") || contentType.contains("application/xhtml+xml")) {
                throw HtmlErrorPageException("Server returned HTML error page ($contentType)")
            }
            if (!response.isSuccessful && response.code != 206) {
                throw IOException("Single-stream download failed with HTTP ${response.code}")
            }

            val append = response.code == 206 && existingBytes > 0L
            val startOffset = if (append) existingBytes else 0L
            val expectedTotal = if (totalBytes > 0L) {
                totalBytes
            } else {
                val contentLength = response.header("Content-Length")?.toLongOrNull() ?: -1L
                if (contentLength > 0L) startOffset + contentLength else -1L
            }

            var written = startOffset
            RandomAccessFile(partFile, "rw").use { raf ->
                if (!append) raf.setLength(0L)
                raf.seek(startOffset)
                val buffer = ByteArray(BUFFER_SIZE)
                response.body.byteStream().use { input ->
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        raf.write(buffer, 0, read)
                        written += read
                        onProgress(written, expectedTotal)
                    }
                }
            }

            if (expectedTotal > 0L && partFile.length() != expectedTotal) {
                throw DownloadIntegrityException(
                    "Incomplete single-stream file: expected $expectedTotal, got ${partFile.length()}",
                )
            }
            verifyNoHtmlPayload(partFile)
            finalizePartFile(partFile, targetFile)
            store.delete(taskId)
            targetFile
        }
    }

    internal fun buildChunks(totalBytes: Long, threadCount: Int): List<ChunkState> {
        val count = threadCount.coerceIn(1, 16)
        val partSize = totalBytes / count
        return (0 until count).map { i ->
            val start = i * partSize
            val end = if (i == count - 1) totalBytes - 1 else (i + 1) * partSize - 1
            ChunkState(index = i, startByte = start, endByte = end)
        }
    }

    internal fun findInvalidChunks(metadata: ChunkedDownloadMetadata, partFile: File): Set<Int> {
        if (!partFile.exists() || partFile.length() != metadata.totalBytes) {
            return metadata.chunks.map { it.index }.toSet()
        }
        return metadata.chunks
            .filter { !it.isFullyDownloaded }
            .map { it.index }
            .toSet()
    }

    internal fun verifyNoHtmlPayload(file: File) {
        if (!file.exists() || file.length() == 0L) {
            throw DownloadIntegrityException("Downloaded file is empty or missing")
        }
        val sampleSize = minOf(512L, file.length()).toInt()
        val bytes = ByteArray(sampleSize)
        RandomAccessFile(file, "r").use { it.readFully(bytes) }
        val head = String(bytes, Charsets.UTF_8).trimStart().lowercase()
        if (HTML_SIGNATURES.any { head.startsWith(it) }) {
            file.delete()
            throw HtmlErrorPageException("Downloaded file is an HTML error page disguised as media")
        }
    }

    private fun finalizePartFile(partFile: File, targetFile: File) {
        targetFile.parentFile?.mkdirs()
        try {
            Files.move(
                partFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(
                partFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }
}
