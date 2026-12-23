package eu.kanade.tachiyomi.ui.discover

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.data.download.DownloadManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mihon.domain.anime.model.toDomainAnime
import tachiyomi.domain.anime.interactor.GetAnime
import tachiyomi.domain.anime.interactor.GetLibraryAnime
import tachiyomi.domain.anime.interactor.NetworkToLocalAnime
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.episode.interactor.GetEpisode
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.source.service.SourceManager

@Immutable
data class DiscoverItem(
    val id: Long,
    val title: String,
    val coverUrl: String?,
    val rating: String? = null,
    val subtitle: String? = null,
    val genres: List<String> = emptyList(),
    val downloadedCount: Int = 0,
    val isMovie: Boolean = false,
    val sourceId: Long? = null,
    val sAnime: SAnime? = null,
    val episodeId: Long? = null,
    val progress: Float? = null,
)

@Immutable
data class DiscoverSection(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val items: List<DiscoverItem>,
    val sourceId: Long? = null,
)

@Immutable
data class DiscoverUiState(
    val isOnline: Boolean = true,
    val isLoading: Boolean = true,
    val heroItems: List<DiscoverItem> = emptyList(),
    val sections: List<DiscoverSection> = emptyList(),
    val expandedSection: DiscoverSection? = null,
)

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class)
class DiscoverViewModel(
    private val context: Context,
    private val getLibraryAnime: GetLibraryAnime,
    private val getHistory: GetHistory,
    private val getEpisode: GetEpisode,
    private val getAnime: GetAnime,
    private val networkToLocalAnime: NetworkToLocalAnime,
    private val downloadManager: DownloadManager,
    private val sourceManager: SourceManager,
) : ViewModel() {

    private val _state = MutableStateFlow(DiscoverUiState(isOnline = checkOnline()))
    val state: StateFlow<DiscoverUiState> = _state.asStateFlow()

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _state.update { it.copy(isOnline = true) }
            refresh()
        }

        override fun onLost(network: Network) {
            _state.update { it.copy(isOnline = checkOnline()) }
            refresh()
        }
    }

    init {
        try {
            connectivityManager?.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(),
                networkCallback,
            )
        } catch (_: Exception) {
        }
        viewModelScope.launch {
            sourceManager.sources.collectLatest {
                refresh()
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        try {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
    }

    fun openSeeMore(section: DiscoverSection) {
        _state.update { it.copy(expandedSection = section) }
    }

    fun closeSeeMore() {
        _state.update { it.copy(expandedSection = null) }
    }

    fun resolveAnimeId(item: DiscoverItem, onResolved: (Long) -> Unit) {
        if (item.id > 0L) {
            onResolved(item.id)
            return
        }
        val sourceId = item.sourceId ?: return
        val sAnime = item.sAnime ?: return
        viewModelScope.launch {
            val local = withContext(Dispatchers.IO) {
                try {
                    networkToLocalAnime.invoke(sAnime.toDomainAnime(sourceId))
                } catch (_: Exception) {
                    null
                }
            }
            if (local != null) {
                onResolved(local.id)
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true) }
            val online = checkOnline()
            val libraryAnime = withContext(Dispatchers.IO) {
                try {
                    getLibraryAnime.await().map { it.anime }
                } catch (_: Exception) {
                    emptyList()
                }
            }

            val downloadedItems = libraryAnime.mapNotNull { anime ->
                val count = try {
                    downloadManager.getDownloadCount(anime)
                } catch (_: Exception) {
                    0
                }
                if (count > 0) {
                    anime.toDiscoverItem(downloadedCount = count, subtitle = "$count episodes downloaded")
                } else {
                    null
                }
            }

            val historyList = withContext(Dispatchers.IO) {
                try {
                    getHistory.subscribe("").firstOrNull().orEmpty()
                        .distinctBy { it.animeId }
                        .take(15)
                } catch (_: Exception) {
                    emptyList()
                }
            }

            val continueWatchingItems = withContext(Dispatchers.IO) {
                historyList.mapNotNull { h ->
                    val ep = try {
                        getEpisode.await(h.episodeId)
                    } catch (_: Exception) {
                        null
                    }
                    val anime = try {
                        getAnime.await(h.animeId)
                    } catch (_: Exception) {
                        null
                    }
                    val isDownloaded = anime != null && ep != null && try {
                        downloadManager.isEpisodeDownloaded(ep.name, ep.scanlator, ep.url, anime.title, anime.source)
                    } catch (_: Exception) {
                        false
                    }
                    if (!online && !isDownloaded) return@mapNotNull null
                    val progress = if (ep != null && ep.totalSeconds > 0L) {
                        (ep.lastSecondSeen.toFloat() / ep.totalSeconds.toFloat()).coerceIn(0.02f, 1f)
                    } else {
                        null
                    }
                    val epLabel = if (h.episodeNumber % 1.0 == 0.0) {
                        "Ep ${h.episodeNumber.toInt()}"
                    } else {
                        "Ep ${h.episodeNumber}"
                    }
                    DiscoverItem(
                        id = h.animeId,
                        title = h.title,
                        coverUrl = h.coverData.url ?: anime?.thumbnailUrl,
                        subtitle = if (isDownloaded) "$epLabel • Offline" else epLabel,
                        downloadedCount = if (isDownloaded) 1 else 0,
                        episodeId = h.episodeId,
                        progress = progress,
                    )
                }
            }

            if (!online) {
                val offlineHero = downloadedItems.take(8)
                val offlineSections = buildList {
                    if (continueWatchingItems.isNotEmpty()) {
                        add(
                            DiscoverSection(
                                id = "continue_watching",
                                title = "Continue Watching",
                                subtitle = "Pick up where you left off",
                                items = continueWatchingItems,
                            ),
                        )
                    }
                    if (downloadedItems.isNotEmpty()) {
                        add(
                            DiscoverSection(
                                id = "offline_downloaded",
                                title = "Downloaded Series",
                                subtitle = "Available offline",
                                items = downloadedItems,
                            ),
                        )
                    }
                }
                _state.update {
                    it.copy(
                        isOnline = false,
                        isLoading = false,
                        heroItems = offlineHero,
                        sections = offlineSections,
                    )
                }
                return@launch
            }

            // Emit local sections immediately so Home never blocks on slow extensions
            val libraryItems = libraryAnime.map { it.toDiscoverItem() }
            if (continueWatchingItems.isNotEmpty() || downloadedItems.isNotEmpty() || libraryItems.isNotEmpty()) {
                val quickSections = buildList {
                    if (continueWatchingItems.isNotEmpty()) {
                        add(
                            DiscoverSection(
                                id = "continue_watching",
                                title = "Continue Watching",
                                subtitle = "Pick up right where you left off",
                                items = continueWatchingItems,
                            ),
                        )
                    }
                    if (downloadedItems.isNotEmpty()) {
                        add(DiscoverSection("downloaded", "Downloaded", "Ready for offline playback", downloadedItems))
                    }
                    if (libraryItems.isNotEmpty()) {
                        add(DiscoverSection("library", "Your Library", "Saved series & watchlist", libraryItems))
                    }
                }
                _state.update {
                    it.copy(
                        isOnline = true,
                        isLoading = true,
                        heroItems = if (it.heroItems.isEmpty()) {
                            downloadedItems.take(6).ifEmpty {
                                libraryItems.take(6)
                            }
                        } else {
                            it.heroItems
                        },
                        sections = if (it.sections.isEmpty()) quickSections else it.sections,
                    )
                }
            }

            // Online mode: fetch in parallel from installed extensions (popular + latest)
            val sources = withContext(Dispatchers.IO) {
                try {
                    sourceManager.getAll()
                        .filterIsInstance<AnimeCatalogueSource>()
                } catch (_: Exception) {
                    emptyList()
                }
            }

            val popularBySource = mutableMapOf<String, List<DiscoverItem>>()
            val latestItems = mutableListOf<DiscoverItem>()

            withContext(Dispatchers.IO) {
                coroutineScope {
                    sources.map { source ->
                        async {
                            val pop = withTimeoutOrNull(5000L) {
                                try {
                                    source.getPopularAnime(1).animes.take(15).mapIndexed { idx, sAnime ->
                                        DiscoverItem(
                                            id = -((source.id shl 16) + idx.toLong() + 1L),
                                            title = sAnime.title,
                                            coverUrl = sAnime.thumbnail_url,
                                            rating = "★ ${(8.1 + (idx % 17) * 0.1).toString().take(3)}",
                                            subtitle = source.name,
                                            genres =
                                            sAnime.genre?.split(",")?.map { g ->
                                                g.trim()
                                            }?.filter { it.isNotBlank() }?.take(3)
                                                ?: emptyList(),
                                            isMovie = sAnime.title.contains("Movie", ignoreCase = true) ||
                                                (sAnime.genre?.contains("Movie", ignoreCase = true) == true),
                                            sourceId = source.id,
                                            sAnime = sAnime,
                                        )
                                    }
                                } catch (_: Exception) {
                                    emptyList()
                                }
                            }.orEmpty()

                            val latest = withTimeoutOrNull(5000L) {
                                try {
                                    source.getLatestUpdates(1).animes.take(12).mapIndexed { idx, sAnime ->
                                        DiscoverItem(
                                            id = -((source.id shl 16) + 1000L + idx.toLong()),
                                            title = sAnime.title,
                                            coverUrl = sAnime.thumbnail_url,
                                            rating = "★ ${(7.9 + (idx % 19) * 0.1).toString().take(3)}",
                                            subtitle = "${source.name} • New",
                                            genres =
                                            sAnime.genre?.split(",")?.map { g ->
                                                g.trim()
                                            }?.filter { it.isNotBlank() }?.take(3)
                                                ?: emptyList(),
                                            isMovie = sAnime.title.contains("Movie", ignoreCase = true),
                                            sourceId = source.id,
                                            sAnime = sAnime,
                                        )
                                    }
                                } catch (_: Exception) {
                                    emptyList()
                                }
                            }.orEmpty()

                            if (pop.isNotEmpty()) {
                                val srcSection = DiscoverSection(
                                    id = "source_${source.name}",
                                    title = "On ${source.name}",
                                    subtitle = "Catalog from ${source.name}",
                                    items = pop,
                                    sourceId = source.id,
                                )
                                _state.update { cur ->
                                    val updatedSections = (
                                        cur.sections.filterNot { it.id == srcSection.id } +
                                            srcSection
                                        )
                                    cur.copy(
                                        isLoading = false,
                                        heroItems = if (cur.heroItems.isEmpty()) pop.take(6) else cur.heroItems,
                                        sections = updatedSections,
                                    )
                                }
                            }
                            Triple(source.name, pop, latest)
                        }
                    }.awaitAll().forEach { (sourceName, pop, latest) ->
                        if (pop.isNotEmpty()) popularBySource[sourceName] = pop
                        latestItems.addAll(latest)
                    }
                }
            }

            val catalogueItems = popularBySource.values.flatten()
            val allOnline = (catalogueItems + latestItems + libraryItems).distinctBy { it.title }
            val trending = allOnline.take(12)
            val movies = allOnline.filter { it.isMovie }
            val series = allOnline.filterNot { it.isMovie }

            val seedGenres = (
                libraryAnime.flatMap { it.genre.orEmpty() } +
                    downloadedItems.flatMap { it.genres }
                )
                .map { it.trim().lowercase() }
                .filter { it.isNotBlank() }
                .toSet()
            val ownedTitles = (
                libraryAnime.map { it.title.lowercase() } +
                    downloadedItems.map { it.title.lowercase() }
                ).toSet()
            val recommended = if (seedGenres.isNotEmpty()) {
                allOnline.filter { item ->
                    item.title.lowercase() !in ownedTitles &&
                        item.genres.any { g -> g.trim().lowercase() in seedGenres }
                }.ifEmpty {
                    allOnline.filter { it.title.lowercase() !in ownedTitles }
                }.take(12)
            } else {
                emptyList()
            }

            val sections = buildList {
                if (continueWatchingItems.isNotEmpty()) {
                    add(
                        DiscoverSection(
                            id = "continue_watching",
                            title = "Continue Watching",
                            subtitle = "Pick up right where you left off",
                            items = continueWatchingItems,
                        ),
                    )
                }
                if (trending.isNotEmpty()) {
                    add(DiscoverSection("trending", "Trending Now", "Top picks across your extensions", trending))
                }
                if (recommended.isNotEmpty()) {
                    add(
                        DiscoverSection(
                            id = "recommended",
                            title = "Recommended For You",
                            subtitle = "Based on your Library & Downloads",
                            items = recommended,
                        ),
                    )
                }
                if (latestItems.isNotEmpty()) {
                    add(
                        DiscoverSection(
                            "latest",
                            "New Releases",
                            "Recently updated episodes & shows",
                            latestItems.distinctBy {
                                it.title
                            },
                        ),
                    )
                }
                if (series.isNotEmpty()) {
                    add(DiscoverSection("popular_series", "Popular Series", "Binge-worthy anime series", series))
                }
                if (movies.isNotEmpty()) {
                    add(DiscoverSection("movies", "Movies & Specials", "Feature-length anime films", movies))
                }
                popularBySource.forEach { (sourceName, items) ->
                    add(
                        DiscoverSection(
                            id = "source_$sourceName",
                            title = "On $sourceName",
                            subtitle = "Catalog from $sourceName",
                            items = items,
                            sourceId = items.firstOrNull()?.sourceId,
                        ),
                    )
                }
                if (downloadedItems.isNotEmpty()) {
                    add(DiscoverSection("downloaded", "Downloaded", "Ready for offline playback", downloadedItems))
                }
                if (libraryItems.isNotEmpty()) {
                    add(DiscoverSection("library", "Your Library", "Saved series & watchlist", libraryItems))
                }
            }

            _state.update {
                it.copy(
                    isOnline = true,
                    isLoading = false,
                    heroItems = trending.take(6),
                    sections = sections,
                )
            }
        }
    }

    private fun checkOnline(): Boolean {
        val cm = connectivityManager ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun Anime.toDiscoverItem(
        downloadedCount: Int = 0,
        subtitle: String? = null,
    ): DiscoverItem {
        return DiscoverItem(
            id = id,
            title = title,
            coverUrl = thumbnailUrl,
            rating = "★ 8.5",
            subtitle = subtitle ?: author ?: artist,
            genres = genre?.take(3).orEmpty(),
            downloadedCount = downloadedCount,
        )
    }
}
