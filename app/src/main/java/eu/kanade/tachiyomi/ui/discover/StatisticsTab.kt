package eu.kanade.tachiyomi.ui.discover

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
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
import tachiyomi.domain.anime.interactor.GetLibraryAnime
import tachiyomi.presentation.core.components.material.Scaffold

@Immutable
data class StatsUiState(
    val totalLibrary: Int = 0,
    val completedCount: Int = 0,
    val watchingCount: Int = 0,
    val planToWatchCount: Int = 0,
    val totalEpisodesSeen: Long = 0L,
    val totalEpisodesDownloaded: Int = 0,
)

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class)
class StatisticsTabViewModel(
    private val getLibraryAnime: GetLibraryAnime,
    private val downloadManager: DownloadManager,
) : ViewModel() {

    private val _state = MutableStateFlow(StatsUiState())
    val state: StateFlow<StatsUiState> = _state.asStateFlow()

    init {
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
                val dlSum = library.sumOf {
                    try {
                        downloadManager.getDownloadCount(it.anime)
                    } catch (_: Exception) {
                        0
                    }
                }
                StatsUiState(
                    totalLibrary = total,
                    completedCount = completed,
                    watchingCount = watching,
                    planToWatchCount = plan,
                    totalEpisodesSeen = seenSum,
                    totalEpisodesDownloaded = dlSum,
                )
            }
            _state.update { stats }
        }
    }
}

@Composable
fun StatisticsTab() {
    val viewModel = metroViewModel<StatisticsTabViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()

    Scaffold { contentPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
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
