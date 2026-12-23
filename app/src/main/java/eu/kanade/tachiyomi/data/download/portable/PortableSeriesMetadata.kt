package eu.kanade.tachiyomi.data.download.portable

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@Serializable
data class PortableEpisodeMetadata(
    val name: String,
    val episodeNumber: Float = -1f,
    val description: String = "",
    val thumbnail: String? = null, // Relative path from seriesDir
    val videoFile: String, // Relative path from seriesDir
    val dateUpload: Long = 0L,
    val seen: Boolean = false,
)

@Serializable
data class PortableSeasonMetadata(
    val seasonNumber: Int,
    val name: String = "Season $seasonNumber",
    val wallpaper: String? = null, // Relative path from seriesDir
    val episodes: List<PortableEpisodeMetadata> = emptyList(),
)

@Serializable
data class PortableSeriesMetadata(
    val version: Int = 1,
    val title: String,
    val description: String = "",
    val sourceName: String = "",
    val cover: String? = null, // Relative path from seriesDir
    val seasonWallpapers: Map<String, String> = emptyMap(), // Season -> Relative path
    val seasons: List<PortableSeasonMetadata> = emptyList(),
    val episodes: List<PortableEpisodeMetadata> = emptyList(),
)

class PortableMetadataManager(
    private val json: Json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    },
) {
    companion object {
        const val SERIES_JSON_NAME = "series.json"
    }

    fun writeSeriesMetadata(seriesDir: File, metadata: PortableSeriesMetadata): File {
        if (!seriesDir.exists()) {
            seriesDir.mkdirs()
        }
        val target = File(seriesDir, SERIES_JSON_NAME)
        val tmp = File(seriesDir, "$SERIES_JSON_NAME.tmp")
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
        return target
    }

    fun readSeriesMetadata(seriesDir: File): PortableSeriesMetadata? {
        val file = File(seriesDir, SERIES_JSON_NAME)
        if (!file.exists()) return null
        return try {
            json.decodeFromString<PortableSeriesMetadata>(file.readText())
        } catch (_: Exception) {
            null
        }
    }

    fun toRelativePath(seriesDir: File, targetFile: File): String {
        return seriesDir.toPath().relativize(targetFile.toPath()).toString().replace('\\', '/')
    }

    fun resolveRelativePath(seriesDir: File, relativePath: String): File {
        return File(seriesDir, relativePath)
    }
}
