package eu.kanade.tachiyomi.data.download.downloader

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import okhttp3.Headers
import okhttp3.OkHttpClient
import okio.Throttler
import java.io.File

@Inject
@SingleIn(AppScope::class)
class DirectDownloader(
    private val context: Context,
    private val downloader: HttpDownloader,
) {
    private val chunkedStore by lazy {
        ChunkedDownloadStore(File(context.filesDir, "download_chunks"))
    }
    private val chunkedEngine by lazy {
        ChunkedDownloadEngine(chunkedStore)
    }

    suspend fun parsePlaylist(
        url: String,
        headers: Headers,
        name: String,
    ): PlaylistResult {
        return PlaylistResult.Url(url, emptyList(), emptyList())
    }

    suspend fun download(
        url: String,
        headers: Headers,
        client: OkHttpClient,
        progress: ItemProgress,
        throttler: Throttler?,
        threadCount: Int,
        destDir: UniFile,
        name: String,
        forceSingle: Boolean,
    ): String {
        val effectiveThreads = if (forceSingle) 1 else threadCount.coerceIn(1, 16)
        val localDir = destDir.filePath?.let(::File)
            ?: File(context.filesDir, "chunked_parts").apply { mkdirs() }
        val partFile = File(localDir, "$name.part")
        val targetFile = File(localDir, name)
        val taskId = "${destDir.uri}_$name"

        chunkedEngine.download(
            taskId = taskId,
            url = url,
            headers = headers,
            client = client,
            partFile = partFile,
            targetFile = targetFile,
            threadCount = effectiveThreads,
            onProgress = { downloaded, total ->
                if (total > 0L) {
                    progress.report((downloaded.toFloat() / total).coerceIn(0f, 1f))
                }
            },
        )

        val finalPath = if (destDir.filePath == null) {
            val destFile = destDir.findFile(name) ?: destDir.createFile(name)!!
            destFile.openOutputStream().use { out ->
                targetFile.inputStream().use { input ->
                    input.copyTo(out)
                }
            }
            targetFile.delete()
            destFile.filePath ?: targetFile.absolutePath
        } else {
            targetFile.absolutePath
        }

        progress.report(1f)
        return "-i \"$finalPath\""
    }
}
