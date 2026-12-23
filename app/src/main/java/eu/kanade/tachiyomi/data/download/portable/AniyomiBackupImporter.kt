package eu.kanade.tachiyomi.data.download.portable

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
internal data class LegacyDetailsJson(
    val title: String? = null,
    val description: String? = null,
    val author: String? = null,
    val artist: String? = null,
    val genre: List<String> = emptyList(),
)

data class ImportResult(
    val importedSeriesCount: Int,
    val importedEpisodesCount: Int,
    val tachibkDetectedCount: Int,
)

/**
 * Scans existing Aniyomi or Animiru download folders (<root>/<source>/<anime>/<episode>)
 * + details.json + cover.jpg and .tachibk backups, importing them into portable series.json.
 */
class AniyomiBackupImporter(
    private val metadataManager: PortableMetadataManager = PortableMetadataManager(),
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    companion object {
        private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "avi", "mov", "m4v", "ts")
    }

    fun scanAndImport(rootDir: File): ImportResult {
        if (!rootDir.exists() || !rootDir.isDirectory) {
            return ImportResult(0, 0, 0)
        }

        var seriesCount = 0
        var episodeCount = 0
        var tachibkCount = 0

        val children = rootDir.listFiles().orEmpty()
        tachibkCount += children.count { it.isFile && it.extension.equals("tachibk", ignoreCase = true) }

        // <root>/<source>/<anime>/<episode>
        for (sourceDir in children.filter { it.isDirectory }) {
            val sourceName = sourceDir.name
            for (animeDir in sourceDir.listFiles().orEmpty().filter { it.isDirectory }) {
                val imported = importSeriesFolder(animeDir, sourceName)
                if (imported != null) {
                    seriesCount++
                    episodeCount += imported.episodes.size
                }
            }
        }

        return ImportResult(
            importedSeriesCount = seriesCount,
            importedEpisodesCount = episodeCount,
            tachibkDetectedCount = tachibkCount,
        )
    }

    fun importSeriesFolder(animeDir: File, sourceName: String): PortableSeriesMetadata? {
        val detailsFile = File(animeDir, "details.json")
        val details = if (detailsFile.exists()) {
            try {
                json.decodeFromString<LegacyDetailsJson>(detailsFile.readText())
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

        val coverFile = listOf("cover.jpg", "cover.png", "cover.webp")
            .map { File(animeDir, it) }
            .firstOrNull { it.exists() && it.isFile }

        val episodes = mutableListOf<PortableEpisodeMetadata>()
        for (entry in animeDir.listFiles().orEmpty().sortedBy { it.name }) {
            if (entry.isDirectory) {
                val video = entry.listFiles().orEmpty()
                    .firstOrNull { it.isFile && it.extension.lowercase() in VIDEO_EXTENSIONS }
                if (video != null) {
                    val thumb = entry.listFiles().orEmpty()
                        .firstOrNull { it.isFile && it.nameWithoutExtension.equals("thumb", ignoreCase = true) }
                    episodes.add(
                        PortableEpisodeMetadata(
                            name = entry.name,
                            videoFile = metadataManager.toRelativePath(animeDir, video),
                            thumbnail = thumb?.let { metadataManager.toRelativePath(animeDir, it) },
                        ),
                    )
                }
            } else if (entry.isFile && entry.extension.lowercase() in VIDEO_EXTENSIONS) {
                episodes.add(
                    PortableEpisodeMetadata(
                        name = entry.nameWithoutExtension,
                        videoFile = metadataManager.toRelativePath(animeDir, entry),
                    ),
                )
            }
        }

        if (episodes.isEmpty() && details == null && coverFile == null) {
            return null
        }

        val metadata = PortableSeriesMetadata(
            title = details?.title?.takeIf { it.isNotBlank() } ?: animeDir.name,
            description = details?.description.orEmpty(),
            sourceName = sourceName,
            cover = coverFile?.let { metadataManager.toRelativePath(animeDir, it) },
            episodes = episodes,
        )
        metadataManager.writeSeriesMetadata(animeDir, metadata)
        return metadata
    }
}
