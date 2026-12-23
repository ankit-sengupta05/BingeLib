package eu.kanade.tachiyomi.data.download.portable

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class PortableMetadataAndImporterTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `writes and reads portable series json with relative paths`() {
        val manager = PortableMetadataManager()
        val seriesDir = File(tempDir, "MyAnime").apply { mkdirs() }
        val cover = File(seriesDir, "cover.jpg").apply { writeText("img") }
        val epFile = File(seriesDir, "ep01.mp4").apply { writeText("video") }

        val metadata = PortableSeriesMetadata(
            title = "My Anime",
            description = "Test description",
            sourceName = "TestSource",
            cover = manager.toRelativePath(seriesDir, cover),
            seasonWallpapers = mapOf("Season 1" to "wallpapers/s1.jpg"),
            episodes = listOf(
                PortableEpisodeMetadata(
                    name = "Episode 1",
                    episodeNumber = 1f,
                    videoFile = manager.toRelativePath(seriesDir, epFile),
                ),
            ),
        )

        manager.writeSeriesMetadata(seriesDir, metadata)
        val loaded = manager.readSeriesMetadata(seriesDir)

        assertNotNull(loaded)
        assertEquals("My Anime", loaded!!.title)
        assertEquals("cover.jpg", loaded.cover)
        assertEquals("ep01.mp4", loaded.episodes.first().videoFile)
        assertTrue(manager.resolveRelativePath(seriesDir, loaded.episodes.first().videoFile).exists())
    }

    @Test
    fun `imports legacy Aniyomi download folder and detects tachibk`() {
        val root = File(tempDir, "AniyomiDownloads").apply { mkdirs() }
        File(root, "backup.tachibk").writeText("backup")

        val animeDir = File(root, "Gogoanime/Frieren").apply { mkdirs() }
        File(animeDir, "cover.jpg").writeText("cover")
        File(animeDir, "details.json").writeText("""{"title":"Frieren","description":"Journey"}""")
        val epDir = File(animeDir, "Episode 1").apply { mkdirs() }
        File(epDir, "Episode 1.mp4").writeText("mp4data")

        val importer = AniyomiBackupImporter()
        val result = importer.scanAndImport(root)

        assertEquals(1, result.importedSeriesCount)
        assertEquals(1, result.importedEpisodesCount)
        assertEquals(1, result.tachibkDetectedCount)

        val seriesJson = PortableMetadataManager().readSeriesMetadata(animeDir)
        assertNotNull(seriesJson)
        assertEquals("Frieren", seriesJson!!.title)
        assertEquals("cover.jpg", seriesJson.cover)
        assertEquals("Episode 1/Episode 1.mp4", seriesJson.episodes.first().videoFile)
    }
}
