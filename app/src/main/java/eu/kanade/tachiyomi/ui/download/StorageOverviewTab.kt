package eu.kanade.tachiyomi.ui.download

import android.content.Context
import android.os.Environment
import android.os.StatFs
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.core.navigation.AnimeRoute
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.LocalNavigator
import tachiyomi.domain.anime.interactor.GetLibraryAnime
import tachiyomi.domain.anime.repository.AnimeRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.presentation.core.components.material.Scaffold
import java.io.File

@Immutable
data class SeriesStorageItem(
    val animeId: Long? = null,
    val title: String,
    val sourceName: String,
    val sizeBytes: Long,
    val episodeCount: Int,
    val coverUrl: String? = null,
)

@Immutable
data class StorageUiState(
    val totalBytes: Long = 0L,
    val freeBytes: Long = 0L,
    val cacheBytes: Long = 0L,
    val downloadsTotalBytes: Long = 0L,
    val seriesItems: List<SeriesStorageItem> = emptyList(),
    val isLoading: Boolean = true,
) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0L)
    val usedFraction: Float get() = if (totalBytes > 0L) usedBytes.toFloat() / totalBytes else 0f
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class)
class StorageOverviewViewModel(
    private val context: Context,
    private val storageManager: StorageManager,
    private val getLibraryAnime: GetLibraryAnime,
    private val animeRepository: AnimeRepository,
    private val sourceManager: SourceManager,
    private val downloadManager: eu.kanade.tachiyomi.data.download.DownloadManager,
) : ViewModel() {

    private val _state = MutableStateFlow(StorageUiState())
    val state: StateFlow<StorageUiState> = _state.asStateFlow()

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

    fun refresh() {
        viewModelScope.launch {
            val info = withContext(Dispatchers.IO) {
                val stat = StatFs(Environment.getDataDirectory().path)
                val total = stat.totalBytes
                val free = stat.availableBytes
                val cache = dirSize(context.cacheDir)

                val allByTitle = mutableMapOf<String, tachiyomi.domain.anime.model.Anime>()
                try {
                    getLibraryAnime.await().forEach { allByTitle[it.anime.title.lowercase()] = it.anime }
                    for (src in sourceManager.getAll()) {
                        animeRepository.getAnimeBySource(src.id).forEach {
                            allByTitle.putIfAbsent(it.title.lowercase(), it)
                        }
                    }
                } catch (_: Exception) {
                }
                val dlRoot = storageManager.getDownloadsDirectory()
                val seriesList = mutableListOf<SeriesStorageItem>()
                var dlTotal = 0L
                if (dlRoot != null && dlRoot.exists() && dlRoot.isDirectory) {
                    for (sourceDir in dlRoot.listFiles().orEmpty().filter { it.isDirectory }) {
                        val sourceName = sourceDir.name ?: "Unknown"
                        for (animeDir in sourceDir.listFiles().orEmpty().filter { it.isDirectory }) {
                            val size = uniDirSize(animeDir)
                            if (size > 0L) {
                                val title = animeDir.name ?: "Unknown"
                                val epCount = animeDir.listFiles().orEmpty().count { it.isDirectory }
                                val libMatch = allByTitle[title.lowercase()]
                                val coverUri = listOf("cover.jpg", "cover.png", "cover.webp")
                                    .firstNotNullOfOrNull { animeDir.findFile(it)?.uri?.toString() }
                                    ?: libMatch?.thumbnailUrl
                                seriesList.add(
                                    SeriesStorageItem(
                                        animeId = libMatch?.id,
                                        title = title,
                                        sourceName = sourceName,
                                        sizeBytes = size,
                                        episodeCount = epCount,
                                        coverUrl = coverUri,
                                    ),
                                )
                                dlTotal += size
                            }
                        }
                    }
                }
                StorageUiState(
                    totalBytes = total,
                    freeBytes = free,
                    cacheBytes = cache,
                    downloadsTotalBytes = dlTotal,
                    seriesItems = seriesList.sortedByDescending { it.sizeBytes },
                    isLoading = false,
                )
            }
            _state.update { info }
        }
    }

    private fun uniDirSize(dir: com.hippo.unifile.UniFile): Long {
        if (!dir.exists()) return 0L
        var sum = 0L
        for (child in dir.listFiles().orEmpty()) {
            sum += if (child.isDirectory) uniDirSize(child) else child.length().coerceAtLeast(0L)
        }
        return sum
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun clearAppCache() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                context.cacheDir?.listFiles()?.forEach { it.deleteRecursively() }
                context.externalCacheDir?.listFiles()?.forEach { it.deleteRecursively() }
            }
            refresh()
        }
    }
}

@Composable
fun StorageOverviewTab() {
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<StorageOverviewViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.refresh()
    }

    Scaffold { contentPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Text(
                    text = "Storage Overview",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "All downloaded series & movies (library + non-library)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            item {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Text(
                            text = "Device Storage",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { state.usedFraction.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp),
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Used: ${formatGb(state.usedBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = "Free: ${formatGb(state.freeBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }

            if (state.isLoading && state.seriesItems.isEmpty()) {
                items(4) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(72.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                    )
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text("Downloads", style = MaterialTheme.typography.labelMedium)
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = formatSize(state.downloadsTotalBytes),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("App Cache", style = MaterialTheme.typography.labelMedium)
                                Text(
                                    text = "Clear",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { viewModel.clearAppCache() }
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = formatSize(state.cacheBytes),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }

            if (state.seriesItems.isNotEmpty()) {
                item {
                    val palette = listOf(
                        Color(0xFFFF4D6D),
                        Color(0xFF4CAF50),
                        Color(0xFF2196F3),
                        Color(0xFFFF9800),
                        Color(0xFF9C27B0),
                    )
                    val topSlices = state.seriesItems.take(5)
                    val totalDl = state.downloadsTotalBytes.coerceAtLeast(1L)
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(18.dp)) {
                            Text(
                                text = "Storage Distribution",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(18.dp),
                            ) {
                                Canvas(modifier = Modifier.size(110.dp)) {
                                    var startAngle = -90f
                                    topSlices.forEachIndexed { idx, s ->
                                        val sweep = (s.sizeBytes.toFloat() / totalDl.toFloat()) * 360f
                                        if (sweep > 0f) {
                                            drawArc(
                                                color = palette[idx % palette.size],
                                                startAngle = startAngle,
                                                sweepAngle = sweep,
                                                useCenter = false,
                                                style = Stroke(width = 20.dp.toPx(), cap = StrokeCap.Butt),
                                            )
                                            startAngle += sweep
                                        }
                                    }
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    topSlices.forEachIndexed { idx, s ->
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            AsyncImage(
                                                model = s.coverUrl,
                                                contentDescription = s.title,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(width = 24.dp, height = 34.dp)
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(palette[idx % palette.size]),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = "${s.title} (${formatSize(s.sizeBytes)})",
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    Text(
                        text = "Downloaded Series (${state.seriesItems.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
                items(state.seriesItems, key = { "${it.sourceName}_${it.title}" }) { item ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                val id = item.animeId
                                if (id != null && id > 0L) {
                                    navigator.push(AnimeRoute(id))
                                } else {
                                    navigator.push(GlobalSearchRoute(item.title))
                                }
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AsyncImage(
                                model = item.coverUrl,
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(width = 46.dp, height = 66.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${item.sourceName} • ${item.episodeCount} items",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = formatSize(item.sizeBytes),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatGb(bytes: Long): String = String.format("%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
private fun formatSize(bytes: Long): String {
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    return if (gb >= 1.0) String.format("%.2f GB", gb) else String.format("%.1f MB", bytes / (1024.0 * 1024.0))
}
