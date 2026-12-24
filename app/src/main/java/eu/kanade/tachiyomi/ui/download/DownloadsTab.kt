package eu.kanade.tachiyomi.ui.download

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.domain.episode.interactor.SetSeenStatus
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.core.navigation.AnimeRoute
import mihon.core.navigation.DownloadQueueRoute
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.LocalNavigator
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.Refresh
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import tachiyomi.domain.anime.interactor.GetLibraryAnime
import tachiyomi.domain.anime.repository.AnimeRepository
import tachiyomi.domain.episode.interactor.GetEpisodesByAnimeId
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.presentation.core.components.material.Scaffold

@Immutable
data class DownloadedSeasonUi(
    val seasonNumber: Int,
    val name: String,
    val wallpaperUrl: String?,
    val episodes: List<DownloadedEpisodeUi>,
)

@Immutable
data class DownloadedEpisodeUi(
    val id: Long,
    val name: String,
    val episodeNumber: Float,
    val description: String,
    val thumbnailUrl: String?,
)

@Immutable
data class DownloadedSeriesUi(
    val animeId: Long,
    val title: String,
    val coverUrl: String?,
    val downloadedCount: Int,
    val seasons: List<DownloadedSeasonUi>,
)

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class)
class DownloadsTabViewModel(
    private val context: Context,
    private val getLibraryAnime: GetLibraryAnime,
    private val getEpisodesByAnimeId: GetEpisodesByAnimeId,
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val storageManager: StorageManager,
    private val animeRepository: AnimeRepository,
    private val sourceManager: SourceManager,
    private val setSeenStatus: SetSeenStatus,
) : ViewModel() {

    private val _series = MutableStateFlow<List<DownloadedSeriesUi>>(emptyList())
    val series: StateFlow<List<DownloadedSeriesUi>> = _series.asStateFlow()

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    init {
        refresh()
        viewModelScope.launch {
            var lastCount = downloadManager.queueState.value.size
            downloadManager.queueState.collect { queue ->
                if (queue.size != lastCount) {
                    lastCount = queue.size
                    refresh()
                }
            }
        }
    }

    private fun extractFrameThumbnail(epDir: com.hippo.unifile.UniFile): String? {
        val videoExts = setOf("mp4", "mkv", "webm", "avi", "mov", "m4v", "ts")
        val videoFile = epDir.listFiles().orEmpty()
            .firstOrNull { it.isFile && it.name?.substringAfterLast('.', "")?.lowercase() in videoExts }
            ?: return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, videoFile.uri)
            val durMs =
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 60_000L
            val randomUs = ((durMs * (15..45).random()) / 100L) * 1000L
            val bmp = retriever.getFrameAtTime(randomUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            val thumbFile = epDir.createFile("thumb.jpg") ?: return null
            thumbFile.openOutputStream()?.use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
            bmp.recycle()
            thumbFile.uri.toString()
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun normTitle(s: String): String = s.lowercase().replace(Regex("[^a-z0-9]"), "")

    suspend fun resolveValidAnimeId(series: DownloadedSeriesUi): Long? {
        return withContext(Dispatchers.IO) {
            val aid = series.animeId
            if (aid > 0L) {
                try {
                    return@withContext animeRepository.getAnimeById(aid).id
                } catch (_: Exception) {
                }
            }
            val targetNorm = normTitle(series.title)
            val targetSource = series.seasons.firstOrNull()?.episodes?.firstOrNull()?.description.orEmpty()
            try {
                val allMatches = mutableListOf<tachiyomi.domain.anime.model.Anime>()
                for (src in sourceManager.getAll()) {
                    val matches = animeRepository.getAnimeBySource(src.id)
                        .filter { normTitle(it.title) == targetNorm }
                    for (m in matches) {
                        if (targetSource.isNotBlank() &&
                            (
                                src.toString().equals(targetSource, ignoreCase = true) ||
                                    src.name.equals(targetSource, ignoreCase = true)
                                )
                        ) {
                            return@withContext m.id
                        }
                        allMatches.add(m)
                    }
                }
                if (allMatches.isNotEmpty()) return@withContext allMatches.first().id
            } catch (_: Exception) {
            }
            null
        }
    }

    private fun isVideoFileValid(epDir: com.hippo.unifile.UniFile): Boolean {
        val videoExts = setOf("mp4", "mkv", "webm", "avi", "mov", "m4v", "ts")
        val videoFile = epDir.listFiles().orEmpty()
            .firstOrNull { it.isFile && it.name?.substringAfterLast('.', "")?.lowercase() in videoExts }
            ?: return false
        if (videoFile.length() < 1_000_000L) return false
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, videoFile.uri)
            val durMs = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION,
            )?.toLongOrNull() ?: 0L
            durMs > 10_000L
        } catch (_: Exception) {
            false
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    fun verifyAndRepairSeries(series: DownloadedSeriesUi) {
        viewModelScope.launch {
            val (total, repaired) = withContext(Dispatchers.IO) {
                val aid = resolveValidAnimeId(series)
                val anime = aid?.let {
                    try {
                        animeRepository.getAnimeById(it)
                    } catch (_: Exception) {
                        null
                    }
                }
                val src = anime?.let { sourceManager.get(it.source) }
                val dbEps = if (anime != null) getEpisodesByAnimeId.await(anime.id) else emptyList()
                val allUiEps = series.seasons.flatMap { it.episodes }
                var badCount = 0
                val toRedownload = mutableListOf<tachiyomi.domain.episode.model.Episode>()
                for (uiEp in allUiEps) {
                    val dbEp = dbEps.firstOrNull { it.name.equals(uiEp.name, ignoreCase = true) || it.id == uiEp.id }
                    val epDir = if (anime != null && src != null && dbEp != null) {
                        downloadProvider.findEpisodeDir(dbEp.name, dbEp.scanlator, dbEp.url, anime.ogTitle, src)
                    } else {
                        null
                    }
                    if (epDir != null && !isVideoFileValid(epDir)) {
                        badCount++
                        epDir.delete()
                        if (dbEp != null) toRedownload.add(dbEp)
                    }
                }
                if (anime != null && toRedownload.isNotEmpty()) {
                    downloadManager.downloadEpisodes(anime, toRedownload)
                }
                allUiEps.size to badCount
            }
            val msg = if (repaired == 0) {
                "Verified $total episodes: all OK"
            } else {
                "Found $repaired corrupted/incomplete — re-downloading"
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            if (repaired > 0) refresh()
        }
    }

    fun verifyAndRepairEpisode(series: DownloadedSeriesUi, episode: DownloadedEpisodeUi) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val aid = resolveValidAnimeId(series) ?: return@withContext true
                val anime = try {
                    animeRepository.getAnimeById(aid)
                } catch (_: Exception) {
                    return@withContext true
                }
                val src = sourceManager.get(anime.source) ?: return@withContext true
                val dbEp = getEpisodesByAnimeId.await(anime.id)
                    .firstOrNull { it.name.equals(episode.name, ignoreCase = true) || it.id == episode.id }
                    ?: return@withContext true
                val epDir = downloadProvider.findEpisodeDir(
                    dbEp.name,
                    dbEp.scanlator,
                    dbEp.url,
                    anime.ogTitle,
                    src,
                ) ?: return@withContext false
                val valid = isVideoFileValid(epDir)
                if (!valid) {
                    epDir.delete()
                    downloadManager.downloadEpisodes(anime, listOf(dbEp))
                }
                valid
            }
            val msg = if (ok) "${episode.name}: verified OK" else "${episode.name}: corrupted — re-downloading"
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            if (!ok) refresh()
        }
    }

    fun markSeriesWatched(series: DownloadedSeriesUi) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val aid = resolveValidAnimeId(series) ?: return@withContext
                val eps = getEpisodesByAnimeId.await(aid)
                if (eps.isNotEmpty()) {
                    setSeenStatus.await(seen = true, episodes = eps.toTypedArray())
                }
            }
        }
    }

    fun markEpisodeWatched(series: DownloadedSeriesUi, episode: DownloadedEpisodeUi) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val aid = resolveValidAnimeId(series) ?: return@withContext
                val eps = getEpisodesByAnimeId.await(aid)
                    .filter { it.name.equals(episode.name, ignoreCase = true) || it.id == episode.id }
                if (eps.isNotEmpty()) {
                    setSeenStatus.await(seen = true, episodes = eps.toTypedArray())
                }
            }
        }
    }

    fun deleteSeries(series: DownloadedSeriesUi) {
        _series.value = _series.value.filterNot { it.title.equals(series.title, ignoreCase = true) }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val dlRoot = storageManager.getDownloadsDirectory()
                if (dlRoot != null) {
                    for (sourceDir in dlRoot.listFiles().orEmpty().filter { it.isDirectory }) {
                        val target = sourceDir.listFiles().orEmpty()
                            .firstOrNull { it.isDirectory && it.name.equals(series.title, ignoreCase = true) }
                        target?.delete()
                    }
                }
                val aid = resolveValidAnimeId(series) ?: series.animeId
                if (aid > 0L) {
                    try {
                        val anime = animeRepository.getAnimeById(aid)
                        val src = sourceManager.get(anime.source)
                        if (src != null) {
                            downloadManager.deleteAnime(anime, src)
                        }
                    } catch (_: Exception) {
                    }
                }
            }
            refresh()
        }
    }

    fun deleteEpisode(series: DownloadedSeriesUi, episode: DownloadedEpisodeUi) {
        _series.update { current ->
            current.mapNotNull { s ->
                if (!s.title.equals(series.title, ignoreCase = true)) {
                    s
                } else {
                    val newSeasons = s.seasons.mapNotNull { season ->
                        val eps = season.episodes.filterNot { it.name.equals(episode.name, ignoreCase = true) }
                        if (eps.isEmpty()) null else season.copy(episodes = eps)
                    }
                    val total = newSeasons.sumOf { it.episodes.size }
                    if (total == 0) null else s.copy(seasons = newSeasons, downloadedCount = total)
                }
            }
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val dlRoot = storageManager.getDownloadsDirectory()
                if (dlRoot != null) {
                    for (sourceDir in dlRoot.listFiles().orEmpty().filter { it.isDirectory }) {
                        val animeDir = sourceDir.listFiles().orEmpty()
                            .firstOrNull { it.isDirectory && it.name.equals(series.title, ignoreCase = true) }
                        val epDir = animeDir?.listFiles().orEmpty()
                            .firstOrNull { it.name.equals(episode.name, ignoreCase = true) }
                        if (epDir != null) {
                            epDir.delete()
                        }
                        // Also remove from DownloadManager cache if present in DB
                        val aid = resolveValidAnimeId(series) ?: series.animeId
                        if (aid > 0L) {
                            try {
                                val anime = animeRepository.getAnimeById(aid)
                                val src = sourceManager.get(anime.source)
                                val eps = getEpisodesByAnimeId.await(anime.id)
                                    .filter { it.name.equals(episode.name, ignoreCase = true) }
                                if (src != null && eps.isNotEmpty()) {
                                    downloadManager.deleteEpisodes(eps, anime, src)
                                }
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            }
            refresh()
        }
    }

    fun refresh() {
        viewModelScope.launch {
            if (_series.value.isEmpty()) {
                _isLoading.value = true
            }
            val pendingThumbDirs = mutableListOf<Triple<String, Int, com.hippo.unifile.UniFile>>()
            val list = withContext<List<DownloadedSeriesUi>>(Dispatchers.IO) {
                val library = try {
                    getLibraryAnime.await().map { it.anime }
                } catch (_: Exception) {
                    emptyList()
                }
                val result = library.mapNotNull { anime ->
                    val count = try {
                        downloadManager.getDownloadCount(anime)
                    } catch (_: Exception) {
                        0
                    }
                    if (count <= 0) return@mapNotNull null

                    val episodes = try {
                        getEpisodesByAnimeId.await(anime.id)
                            .filter {
                                downloadManager.isEpisodeDownloaded(
                                    it.name,
                                    it.scanlator,
                                    anime.ogTitle,
                                    anime.title,
                                    anime.source,
                                )
                            }
                    } catch (_: Exception) {
                        emptyList()
                    }

                    // Group episodes into seasons (e.g., "Season 1", "Season 2"...)
                    val grouped = episodes.groupBy { ep ->
                        val match = Regex("(?i)(?:season|s)\\s*(\\d+)").find(ep.name)
                        match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
                    }.toSortedMap()

                    val src = sourceManager.get(anime.source)
                    val seasons = grouped.map { (seasonNum, eps) ->
                        DownloadedSeasonUi(
                            seasonNumber = seasonNum,
                            name = "Season $seasonNum",
                            wallpaperUrl = anime.thumbnailUrl,
                            episodes = eps.mapIndexed { idx, ep ->
                                val epDir = if (src != null) {
                                    downloadProvider.findEpisodeDir(
                                        ep.name,
                                        ep.scanlator,
                                        ep.url,
                                        anime.ogTitle,
                                        src,
                                    )
                                } else {
                                    null
                                }
                                val existingThumb = epDir?.findFile("thumb.jpg")?.uri?.toString()
                                if (existingThumb == null && epDir != null) {
                                    pendingThumbDirs.add(Triple(anime.title, idx, epDir))
                                }
                                DownloadedEpisodeUi(
                                    id = ep.id,
                                    name = ep.name,
                                    episodeNumber = ep.episodeNumber.toFloat(),
                                    description = ep.scanlator ?: anime.description.orEmpty(),
                                    thumbnailUrl = existingThumb ?: anime.thumbnailUrl,
                                )
                            },
                        )
                    }

                    DownloadedSeriesUi(
                        animeId = anime.id,
                        title = anime.title,
                        coverUrl = anime.thumbnailUrl,
                        downloadedCount = count,
                        seasons = seasons,
                    )
                }.toMutableList()

                // Also scan SAF UniFile downloads directory for non-library downloaded series/movies
                val existingTitles = result.map { it.title.lowercase() }.toMutableSet()
                val dbBySourceAndTitle = mutableMapOf<Pair<String, String>, tachiyomi.domain.anime.model.Anime>()
                val dbByTitle = mutableMapOf<String, tachiyomi.domain.anime.model.Anime>()
                try {
                    for (src in sourceManager.getAll()) {
                        val srcName = src.toString().lowercase()
                        animeRepository.getAnimeBySource(src.id).forEach {
                            val nt = normTitle(it.title)
                            dbBySourceAndTitle.putIfAbsent(srcName to nt, it)
                            dbByTitle.putIfAbsent(nt, it)
                        }
                    }
                } catch (_: Exception) {
                }
                val dlRoot = storageManager.getDownloadsDirectory()
                if (dlRoot != null && dlRoot.exists() && dlRoot.isDirectory) {
                    var syntheticId = -1000L
                    for (sourceDir in dlRoot.listFiles().orEmpty().filter { it.isDirectory }) {
                        for (animeDir in sourceDir.listFiles().orEmpty().filter { it.isDirectory }) {
                            val title = animeDir.name ?: continue
                            if (normTitle(title) in existingTitles.map(::normTitle)) continue
                            val epDirs = animeDir.listFiles().orEmpty().filter { it.isDirectory }
                            if (epDirs.isEmpty()) continue
                            existingTitles.add(title.lowercase())
                            val srcDirName = sourceDir.name.orEmpty().lowercase()
                            val dbMatch = dbBySourceAndTitle[srcDirName to normTitle(title)]
                                ?: dbByTitle[normTitle(title)]
                            val coverUri = listOf("cover.jpg", "cover.png", "cover.webp")
                                .firstNotNullOfOrNull { animeDir.findFile(it)?.uri?.toString() }
                                ?: dbMatch?.thumbnailUrl
                            val eps = epDirs.mapIndexed { idx, epDir ->
                                val existingThumb = epDir.findFile("thumb.jpg")?.uri?.toString()
                                if (existingThumb == null) {
                                    pendingThumbDirs.add(Triple(title, idx, epDir))
                                }
                                DownloadedEpisodeUi(
                                    id = syntheticId * 1000L - idx,
                                    name = epDir.name ?: "Episode ${idx + 1}",
                                    episodeNumber = (idx + 1).toFloat(),
                                    description = sourceDir.name.orEmpty(),
                                    thumbnailUrl = existingThumb ?: coverUri,
                                )
                            }
                            result.add(
                                DownloadedSeriesUi(
                                    animeId = dbMatch?.id ?: syntheticId--,
                                    title = title,
                                    coverUrl = coverUri,
                                    downloadedCount = eps.size,
                                    seasons = listOf(
                                        DownloadedSeasonUi(
                                            seasonNumber = 1,
                                            name = "Season 1",
                                            wallpaperUrl = coverUri,
                                            episodes = eps,
                                        ),
                                    ),
                                ),
                            )
                        }
                    }
                }
                result
            }
            _series.update { list }
            _isLoading.value = false
            if (pendingThumbDirs.isNotEmpty()) {
                viewModelScope.launch(Dispatchers.IO) {
                    val updated = mutableMapOf<Pair<String, Int>, String>()
                    for ((seriesTitle, epIdx, epDir) in pendingThumbDirs) {
                        val thumb = extractFrameThumbnail(epDir)
                        if (thumb != null) {
                            updated[seriesTitle to epIdx] = thumb
                        }
                    }
                    if (updated.isNotEmpty()) {
                        _series.update { current ->
                            current.map { s ->
                                val newSeasons = s.seasons.map { season ->
                                    season.copy(
                                        episodes = season.episodes.mapIndexed { idx, ep ->
                                            val extracted = updated[s.title to idx]
                                            if (extracted != null) ep.copy(thumbnailUrl = extracted) else ep
                                        },
                                    )
                                }
                                s.copy(seasons = newSeasons)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsTab() {
    val navigator = LocalNavigator.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val viewModel = metroViewModel<DownloadsTabViewModel>()
    val seriesList by viewModel.series.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    var selectedSeriesTitle by remember { mutableStateOf<String?>(null) }
    val selectedSeries = seriesList.firstOrNull { it.title == selectedSeriesTitle }
    var selectedSeasonIndex by remember { mutableStateOf(0) }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        viewModel.refresh()
    }

    Scaffold { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "Downloads",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${seriesList.size} offline series",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row {
                    TextButton(onClick = { navigator.push(DownloadQueueRoute) }) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Queue")
                    }
                    IconButton(onClick = viewModel::refresh) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Refresh,
                            contentDescription = "Refresh",
                        )
                    }
                }
            }

            if (isLoading && seriesList.isEmpty()) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 112.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 88.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(12) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(0.68f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.75f)
                                    .height(12.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
                            )
                        }
                    }
                }
            } else if (seriesList.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No downloaded series yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 112.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 88.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(seriesList, key = { it.animeId }) { series ->
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    selectedSeriesTitle = series.title
                                    selectedSeasonIndex = 0
                                },
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(0.7f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                            ) {
                                AsyncImage(
                                    model = series.coverUrl,
                                    contentDescription = series.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                Surface(
                                    color = Color.Black.copy(alpha = 0.72f),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(6.dp),
                                ) {
                                    Text(
                                        text = "${series.downloadedCount} eps",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = series.title,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        val activeSeries = selectedSeries
        if (activeSeries != null) {
            ModalBottomSheet(
                onDismissRequest = { selectedSeriesTitle = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    val totalHours = (activeSeries.downloadedCount * 24) / 60.0
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeSeries.title,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "${activeSeries.downloadedCount} episodes • ~${String.format(
                                    "%.1f",
                                    totalHours,
                                )} hrs",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = { viewModel.verifyAndRepairSeries(activeSeries) },
                        ) {
                            Text("Verify")
                        }
                        TextButton(
                            onClick = { viewModel.markSeriesWatched(activeSeries) },
                        ) {
                            Text("Watched")
                        }
                        TextButton(
                            onClick = {
                                val targetSeries = activeSeries
                                selectedSeriesTitle = null
                                scope.launch {
                                    val aid = viewModel.resolveValidAnimeId(targetSeries)
                                    if (aid != null && aid > 0L) {
                                        navigator.push(AnimeRoute(aid))
                                    } else {
                                        navigator.push(GlobalSearchRoute(targetSeries.title))
                                    }
                                }
                            },
                        ) {
                            Text("Full Page")
                        }
                        IconButton(
                            onClick = {
                                viewModel.deleteSeries(activeSeries)
                                selectedSeriesTitle = null
                            },
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.Delete,
                                contentDescription = "Delete Series",
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    // Netflix-style Season cards with individual wallpapers
                    if (activeSeries.seasons.isNotEmpty()) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(activeSeries.seasons.indices.toList()) { idx ->
                                val season = activeSeries.seasons[idx]
                                val isSelected = idx == selectedSeasonIndex
                                Box(
                                    modifier = Modifier
                                        .width(140.dp)
                                        .height(82.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { selectedSeasonIndex = idx },
                                ) {
                                    AsyncImage(
                                        model = season.wallpaperUrl,
                                        contentDescription = season.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(
                                                Brush.verticalGradient(
                                                    listOf(
                                                        Color.Black.copy(alpha = 0.2f),
                                                        Color.Black.copy(alpha = if (isSelected) 0.85f else 0.65f),
                                                    ),
                                                ),
                                            ),
                                    )
                                    Column(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .padding(8.dp),
                                    ) {
                                        Text(
                                            text = season.name,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.White,
                                        )
                                        val seasonHrs = (season.episodes.size * 24) / 60.0
                                        Text(
                                            text = "${season.episodes.size} eps • ~${String.format(
                                                "%.1f",
                                                seasonHrs,
                                            )}h",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.White.copy(alpha = 0.8f),
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                    }

                    val activeSeason = activeSeries.seasons.getOrNull(selectedSeasonIndex)
                    val episodes = activeSeason?.episodes.orEmpty()
                    LazyColumn(
                        modifier = Modifier.height(420.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 28.dp),
                    ) {
                        items(episodes, key = { it.id }) { ep ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        val targetSeries = activeSeries
                                        selectedSeriesTitle = null
                                        scope.launch {
                                            val aid = viewModel.resolveValidAnimeId(targetSeries)
                                            if (aid != null && aid > 0L) {
                                                navigator.push(AnimeRoute(aid))
                                            } else {
                                                navigator.push(GlobalSearchRoute(targetSeries.title))
                                            }
                                        }
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(120.dp)
                                        .height(68.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                ) {
                                    AsyncImage(
                                        model = ep.thumbnailUrl,
                                        contentDescription = ep.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    Icon(
                                        imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                                        contentDescription = "Play",
                                        tint = Color.White,
                                        modifier = Modifier
                                            .align(Alignment.Center)
                                            .size(28.dp),
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = ep.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (ep.description.isNotBlank()) {
                                        Text(
                                            text = ep.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        viewModel.deleteEpisode(activeSeries, ep)
                                    },
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Rounded.Delete,
                                        contentDescription = "Delete Episode",
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
