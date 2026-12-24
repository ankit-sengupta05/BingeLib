package eu.kanade.tachiyomi.ui.discover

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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import eu.kanade.tachiyomi.data.download.DownloadManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.core.navigation.AnimeRoute
import mihon.core.navigation.LocalNavigator
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Refresh
import tachiyomi.domain.anime.interactor.GetLibraryAnime
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.presentation.core.components.material.Scaffold

@Immutable
data class SeriesStatItem(
    val animeId: Long,
    val title: String,
    val coverUrl: String?,
    val seenCount: Long,
    val totalCount: Long,
    val downloadedCount: Int,
)

@Immutable
data class DownloadedStatItem(
    val title: String,
    val episodeCount: Int,
    val coverUrl: String? = null,
)

@Immutable
data class RewatchStatItem(
    val animeId: Long,
    val title: String,
    val coverUrl: String?,
    val watchMinutes: Long,
    val isRewatch: Boolean,
)

@Immutable
data class StatsUiState(
    val totalLibrary: Int = 0,
    val completedCount: Int = 0,
    val watchingCount: Int = 0,
    val planToWatchCount: Int = 0,
    val totalEpisodesSeen: Long = 0L,
    val totalWatchMinutes: Long = 0L,
    val totalRewatchMinutes: Long = 0L,
    val totalEpisodesDownloaded: Int = 0,
    val downloadedSeries: List<DownloadedStatItem> = emptyList(),
    val watchTimeSeries: List<RewatchStatItem> = emptyList(),
    val seriesItems: List<SeriesStatItem> = emptyList(),
)

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class)
class StatisticsTabViewModel(
    private val getLibraryAnime: GetLibraryAnime,
    private val getHistory: GetHistory,
    private val downloadManager: DownloadManager,
    private val storageManager: StorageManager,
) : ViewModel() {

    private val _state = MutableStateFlow(StatsUiState())
    val state: StateFlow<StatsUiState> = _state.asStateFlow()

    init {
        refresh()
        viewModelScope.launch {
            getLibraryAnime.subscribe().collect {
                refresh()
            }
        }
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
            val stats = withContext(Dispatchers.IO) {
                val library = try {
                    getLibraryAnime.await()
                } catch (_: Exception) {
                    emptyList()
                }
                val total = library.size
                val completed = library.count { it.totalCount > 0 && it.seenCount >= it.totalCount }
                val watching = library.count { it.seenCount > 0 && it.seenCount < it.totalCount }
                val plan = (total - completed - watching).coerceAtLeast(0)
                val seenSum = library.sumOf { it.seenCount }
                val watchTimeList = library.mapNotNull { lib ->
                    val histEntries = try {
                        getHistory.await(lib.anime.id)
                    } catch (_: Exception) {
                        emptyList()
                    }
                    val baseMins = lib.seenCount * 24L
                    val histMins = histEntries.size * 24L
                    val totalMins = maxOf(baseMins, histMins)
                    if (totalMins <= 0L) return@mapNotNull null
                    val isRewatch = histEntries.size > lib.seenCount
                    RewatchStatItem(
                        animeId = lib.anime.id,
                        title = lib.anime.title,
                        coverUrl = lib.anime.thumbnailUrl,
                        watchMinutes = totalMins,
                        isRewatch = isRewatch,
                    )
                }.sortedByDescending { it.watchMinutes }
                val watchMinutes = watchTimeList.sumOf { it.watchMinutes }.coerceAtLeast(seenSum * 24L)
                val rewatchMinutes = watchTimeList.filter { it.isRewatch }.sumOf { it.watchMinutes }
                val dlSeriesMap = mutableMapOf<String, Pair<Int, String?>>()
                val items = library.map { lib ->
                    val dlCount = try {
                        downloadManager.getDownloadCount(lib.anime)
                    } catch (_: Exception) {
                        0
                    }
                    if (dlCount > 0) {
                        dlSeriesMap[lib.anime.title] = dlCount to lib.anime.thumbnailUrl
                    }
                    SeriesStatItem(
                        animeId = lib.anime.id,
                        title = lib.anime.title,
                        coverUrl = lib.anime.thumbnailUrl,
                        seenCount = lib.seenCount,
                        totalCount = lib.totalCount,
                        downloadedCount = dlCount,
                    )
                }.sortedByDescending { it.seenCount }

                val dlRoot = storageManager.getDownloadsDirectory()
                if (dlRoot != null && dlRoot.exists() && dlRoot.isDirectory) {
                    for (sourceDir in dlRoot.listFiles().orEmpty().filter { it.isDirectory }) {
                        for (animeDir in sourceDir.listFiles().orEmpty().filter { it.isDirectory }) {
                            val title = animeDir.name ?: continue
                            val epCount = animeDir.listFiles().orEmpty().count { it.isDirectory }
                            if (epCount > 0) {
                                val coverUri = listOf("cover.jpg", "cover.png", "cover.webp")
                                    .firstNotNullOfOrNull { animeDir.findFile(it)?.uri?.toString() }
                                val prev = dlSeriesMap[title]
                                dlSeriesMap[title] = maxOf(prev?.first ?: 0, epCount) to (prev?.second ?: coverUri)
                            }
                        }
                    }
                }
                val downloadedList = dlSeriesMap.entries
                    .map { DownloadedStatItem(it.key, it.value.first, it.value.second) }
                    .sortedByDescending { it.episodeCount }
                val dlSum = downloadedList.sumOf { it.episodeCount }
                StatsUiState(
                    totalLibrary = total,
                    completedCount = completed,
                    watchingCount = watching,
                    planToWatchCount = plan,
                    totalEpisodesSeen = seenSum,
                    totalWatchMinutes = watchMinutes,
                    totalRewatchMinutes = rewatchMinutes,
                    totalEpisodesDownloaded = dlSum,
                    downloadedSeries = downloadedList,
                    watchTimeSeries = watchTimeList,
                    seriesItems = items,
                )
            }
            _state.update { stats }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatisticsTab() {
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<StatisticsTabViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    var expandedChart by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        viewModel.refresh()
    }

    Scaffold { contentPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "Statistics",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Your watch progress & library analytics",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = viewModel::refresh) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Refresh,
                            contentDescription = "Refresh",
                        )
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    GlassStatCard(
                        label = "Library",
                        value = state.totalLibrary.toString(),
                        modifier = Modifier.weight(1f),
                    )
                    GlassStatCard(
                        label = "Watched Eps",
                        value = state.totalEpisodesSeen.toString(),
                        modifier = Modifier.weight(1f),
                    )
                    GlassStatCard(
                        label = "Watch Time",
                        value = "${state.totalWatchMinutes / 60}h ${state.totalWatchMinutes % 60}m",
                        modifier = Modifier.weight(1f),
                    )
                    GlassStatCard(
                        label = "Downloaded",
                        value = state.totalEpisodesDownloaded.toString(),
                        modifier = Modifier.weight(1f),
                    )
                }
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
                            text = "Watch Status Breakdown",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        val slices = listOf(
                            Triple("Watching", state.watchingCount, Color(0xFF4CAF50)),
                            Triple("Completed", state.completedCount, Color(0xFF2196F3)),
                            Triple("Plan to Watch", state.planToWatchCount, Color(0xFFFF9800)),
                        )
                        val total = slices.sumOf { it.second }.coerceAtLeast(1)

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            Canvas(modifier = Modifier.size(130.dp)) {
                                var startAngle = -90f
                                slices.forEach { (_, count, color) ->
                                    val sweep = (count.toFloat() / total.toFloat()) * 360f
                                    if (sweep > 0f) {
                                        drawArc(
                                            color = color,
                                            startAngle = startAngle,
                                            sweepAngle = sweep,
                                            useCenter = false,
                                            style = Stroke(width = 24.dp.toPx(), cap = StrokeCap.Butt),
                                        )
                                        startAngle += sweep
                                    }
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                slices.forEach { (label, count, color) ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(color),
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "$label: $count",
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (state.watchTimeSeries.isNotEmpty()) {
                item {
                    val timePalette = listOf(
                        Color(0xFF34C759),
                        Color(0xFF2289D4),
                        Color(0xFFFF9F0A),
                        Color(0xFFAF52DE),
                        Color(0xFFE5322D),
                    )
                    val timeTotal = state.watchTimeSeries.sumOf { it.watchMinutes }.coerceAtLeast(1L)
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(18.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Watch Hours & Rewatches",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                TextButton(onClick = { expandedChart = "watchtime" }) {
                                    Text("Expand")
                                }
                            }
                            if (state.totalRewatchMinutes > 0L) {
                                Text(
                                    text = "Rewatched: ${state.totalRewatchMinutes / 60}h " +
                                        "${state.totalRewatchMinutes % 60}m",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Canvas(modifier = Modifier.size(110.dp)) {
                                    var startAngle = -90f
                                    state.watchTimeSeries.take(5).forEachIndexed { idx, item ->
                                        val sweep = (item.watchMinutes.toFloat() / timeTotal) * 360f
                                        drawArc(
                                            color = timePalette[idx % timePalette.size],
                                            startAngle = startAngle,
                                            sweepAngle = sweep,
                                            useCenter = false,
                                            style = Stroke(width = 24f, cap = StrokeCap.Butt),
                                        )
                                        startAngle += sweep
                                    }
                                }
                                Spacer(modifier = Modifier.width(16.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    state.watchTimeSeries.take(5).forEachIndexed { idx, item ->
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.clickable {
                                                navigator.push(AnimeRoute(item.animeId))
                                            },
                                        ) {
                                            AsyncImage(
                                                model = item.coverUrl,
                                                contentDescription = item.title,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(width = 24.dp, height = 34.dp)
                                                    .clip(RoundedCornerShape(4.dp)),
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(timePalette[idx % timePalette.size]),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            val tag = if (item.isRewatch) " (Rewatch)" else ""
                                            Text(
                                                text = "${item.title}$tag: " +
                                                    "${item.watchMinutes / 60}h ${item.watchMinutes % 60}m",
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
            }

            if (state.downloadedSeries.isNotEmpty()) {
                item {
                    val dlPalette = listOf(
                        Color(0xFFE5322D),
                        Color(0xFF2289D4),
                        Color(0xFF34C759),
                        Color(0xFFFF9F0A),
                        Color(0xFFAF52DE),
                    )
                    val dlTotal = state.downloadedSeries.sumOf { it.episodeCount }.coerceAtLeast(1)
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(18.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Downloaded Series & Movies",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                TextButton(onClick = { expandedChart = "downloaded" }) {
                                    Text("Expand")
                                }
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Canvas(modifier = Modifier.size(110.dp)) {
                                    var startAngle = -90f
                                    state.downloadedSeries.take(5).forEachIndexed { idx, item ->
                                        val sweep = (item.episodeCount.toFloat() / dlTotal) * 360f
                                        drawArc(
                                            color = dlPalette[idx % dlPalette.size],
                                            startAngle = startAngle,
                                            sweepAngle = sweep,
                                            useCenter = false,
                                            style = Stroke(width = 24f, cap = StrokeCap.Butt),
                                        )
                                        startAngle += sweep
                                    }
                                }
                                Spacer(modifier = Modifier.width(20.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    state.downloadedSeries.take(5).forEachIndexed { idx, item ->
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            AsyncImage(
                                                model = item.coverUrl,
                                                contentDescription = item.title,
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
                                                    .background(dlPalette[idx % dlPalette.size]),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = "${item.title}: ${item.episodeCount} eps",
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
            }

            if (state.seriesItems.isNotEmpty()) {
                item {
                    Text(
                        text = "Series Breakdown",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                items(state.seriesItems, key = { it.animeId }) { item ->
                    val progress = if (item.totalCount > 0L) {
                        (item.seenCount.toFloat() / item.totalCount.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { navigator.push(AnimeRoute(item.animeId)) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AsyncImage(
                                model = item.coverUrl,
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(width = 48.dp, height = 68.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "${item.seenCount}/${item.totalCount} watched • " +
                                        "${item.downloadedCount} offline",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp)),
                                    strokeCap = StrokeCap.Round,
                                )
                            }
                        }
                    }
                }
            }
        }
        val activeChart = expandedChart
        if (activeChart != null) {
            ModalBottomSheet(
                onDismissRequest = { expandedChart = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                val palette = listOf(
                    Color(0xFF34C759),
                    Color(0xFF2289D4),
                    Color(0xFFFF9F0A),
                    Color(0xFFAF52DE),
                    Color(0xFFE5322D),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    val titleText = when (activeChart) {
                        "watchtime" -> "Watch Hours & Rewatches (All)"
                        else -> "Downloaded Series & Movies (All)"
                    }
                    Text(
                        text = titleText,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    LazyColumn(
                        modifier = Modifier.height(460.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 28.dp),
                    ) {
                        if (activeChart == "watchtime") {
                            val totalMins = state.watchTimeSeries.sumOf { it.watchMinutes }.coerceAtLeast(1L)
                            items(state.watchTimeSeries, key = { "wt_${it.animeId}" }) { item ->
                                val idx = state.watchTimeSeries.indexOf(item)
                                val pct = (item.watchMinutes * 100f) / totalMins
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            expandedChart = null
                                            navigator.push(AnimeRoute(item.animeId))
                                        }
                                        .padding(vertical = 4.dp),
                                ) {
                                    AsyncImage(
                                        model = item.coverUrl,
                                        contentDescription = item.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(width = 36.dp, height = 50.dp)
                                            .clip(RoundedCornerShape(6.dp)),
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(palette[idx % palette.size]),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        val tag = if (item.isRewatch) " • Rewatch" else ""
                                        Text(
                                            item.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            "${item.watchMinutes / 60}h ${item.watchMinutes % 60}m " +
                                                "(${String.format("%.1f", pct)}%)$tag",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        } else {
                            val totalEps = state.downloadedSeries.sumOf { it.episodeCount }.coerceAtLeast(1)
                            items(state.downloadedSeries, key = { "dl_${it.title}" }) { item ->
                                val idx = state.downloadedSeries.indexOf(item)
                                val pct = (item.episodeCount * 100f) / totalEps
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                ) {
                                    AsyncImage(
                                        model = item.coverUrl,
                                        contentDescription = item.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(width = 36.dp, height = 50.dp)
                                            .clip(RoundedCornerShape(6.dp)),
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(palette[idx % palette.size]),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            item.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            "${item.episodeCount} eps (${String.format("%.1f", pct)}%)",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
}

@Composable
private fun GlassStatCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
