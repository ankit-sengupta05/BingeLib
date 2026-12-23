package eu.kanade.tachiyomi.data.download.downloader

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@Serializable
data class ChunkState(
    val index: Int,
    val startByte: Long,
    val endByte: Long,
    val downloadedBytes: Long = 0L,
    val completed: Boolean = false,
) {
    val expectedSize: Long
        get() = (endByte - startByte + 1).coerceAtLeast(0L)

    val isFullyDownloaded: Boolean
        get() = completed && downloadedBytes == expectedSize
}

@Serializable
data class ChunkedDownloadMetadata(
    val url: String,
    val totalBytes: Long,
    val supportsRanges: Boolean,
    val chunks: List<ChunkState>,
)

class ChunkedDownloadStore(
    private val stateDir: File,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    },
) {
    init {
        if (!stateDir.exists()) {
            stateDir.mkdirs()
        }
    }

    private fun stateFile(taskId: String): File {
        val safeId = taskId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(stateDir, "$safeId.chunks.json")
    }

    @Synchronized
    fun load(taskId: String): ChunkedDownloadMetadata? {
        val file = stateFile(taskId)
        if (!file.exists()) return null
        return try {
            json.decodeFromString<ChunkedDownloadMetadata>(file.readText())
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun saveAtomic(taskId: String, metadata: ChunkedDownloadMetadata) {
        if (!stateDir.exists()) {
            stateDir.mkdirs()
        }
        val target = stateFile(taskId)
        val tmp = File(stateDir, "${target.name}.tmp")
        tmp.writeText(json.encodeToString(metadata))
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    @Synchronized
    fun delete(taskId: String) {
        val target = stateFile(taskId)
        if (target.exists()) target.delete()
        val tmp = File(stateDir, "${target.name}.tmp")
        if (tmp.exists()) tmp.delete()
    }
}
