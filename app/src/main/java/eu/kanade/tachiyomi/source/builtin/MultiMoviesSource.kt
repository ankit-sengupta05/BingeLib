package eu.kanade.tachiyomi.source.builtin

import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.util.asJsoup
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class MultiMoviesSource : ParsedAnimeHttpSource() {

    override val id: Long = ID

    override val name: String = "MultiMovies"

    override val baseUrl: String = "https://m1.multimovies.bar"

    override val lang: String = "en"

    override val supportsLatest: Boolean = true

    override fun popularAnimeRequest(page: Int): Request =
        GET("$baseUrl/trending/page/$page/", headers)

    override fun popularAnimeSelector(): String =
        "article.item, div.mm-card, div.poster, a[href*=/movies/], a[href*=/tvshows/]"

    override fun popularAnimeFromElement(element: Element): SAnime = SAnime.create().apply {
        val link = if (element.tagName() == "a") element else element.selectFirst("a[href]")
        setUrlWithoutDomain(link?.attr("abs:href") ?: element.attr("abs:href"))
        title = element.selectFirst("h3, h2, .title, .mm-card-title")?.text()?.trim()
            ?: link?.attr("title")?.trim()
            ?: element.text().trim()
        thumbnail_url = element.selectFirst("img")?.let {
            it.attr("abs:data-src").ifBlank { it.attr("abs:src") }
        }
    }

    override fun popularAnimeNextPageSelector(): String = "a.next, a[rel=next], .pagination a.next"

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/movies/page/$page/", headers)

    override fun latestUpdatesSelector(): String = popularAnimeSelector()

    override fun latestUpdatesFromElement(element: Element): SAnime = popularAnimeFromElement(element)

    override fun latestUpdatesNextPageSelector(): String = popularAnimeNextPageSelector()

    override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request =
        GET("$baseUrl/?s=$query&paged=$page", headers)

    override fun searchAnimeSelector(): String = popularAnimeSelector()

    override fun searchAnimeFromElement(element: Element): SAnime = popularAnimeFromElement(element)

    override fun searchAnimeNextPageSelector(): String = popularAnimeNextPageSelector()

    override fun animeDetailsParse(document: Document): SAnime = SAnime.create().apply {
        title = document.selectFirst("h1")?.text()?.trim().orEmpty()
        thumbnail_url = document.selectFirst("meta[property=og:image]")?.attr("content")
            ?: document.selectFirst(".poster img, img.poster")?.attr("abs:src")
        description = document.selectFirst("meta[name=description]")?.attr("content")
            ?: document.selectFirst(".wp-content p, .synopsis, .description")?.text()?.trim()
        genre = document.select(".sgeneros a, .genres a, a[href*=/genre/]").joinToString { it.text().trim() }
        status = SAnime.UNKNOWN
    }

    override fun seasonListSelector(): String = "div.se-c, .seasons-list a"

    override fun seasonFromElement(element: Element): SAnime = SAnime.create().apply {
        setUrlWithoutDomain(element.attr("abs:href").ifBlank { baseUrl })
        title = element.text().trim().ifBlank { "Season 1" }
    }

    override fun episodeListSelector(): String =
        "ul.episodios li a, .episodes-list a, a[href*=/episodes/]"

    override fun episodeFromElement(element: Element): SEpisode = SEpisode.create().apply {
        setUrlWithoutDomain(element.attr("abs:href"))
        name = element.text().trim().ifBlank { "Watch" }
        episode_number = Regex("""(\d+(?:\.\d+)?)""").find(name)?.groupValues?.get(1)?.toFloatOrNull() ?: 1f
    }

    override fun episodeListParse(response: Response): List<SEpisode> {
        val doc = response.asJsoup()
        val episodes = doc.select(episodeListSelector()).map { episodeFromElement(it) }
        if (episodes.isNotEmpty()) return episodes.reversed()
        return listOf(
            SEpisode.create().apply {
                setUrlWithoutDomain(response.request.url.toString())
                name = "Movie"
                episode_number = 1f
            },
        )
    }

    override fun hosterListSelector(): String = "iframe[src], source[src], video[src]"

    override fun hosterFromElement(element: Element): Hoster {
        val url = element.attr("abs:src").ifBlank { element.attr("abs:data-src") }
        return Hoster(baseUrl, "MultiMovies", listOf(Video(url, "Default", url)))
    }

    override fun videoListSelector(): String = "iframe[src], source[src], video[src]"

    override fun videoFromElement(element: Element): Video {
        val url = element.attr("abs:src").ifBlank { element.attr("abs:data-src") }
        return Video(url, "Default", url)
    }

    override fun videoUrlParse(document: Document): String =
        document.selectFirst("iframe[src], source[src], video[src]")?.attr("abs:src").orEmpty()

    override fun hosterListParse(response: Response): List<Hoster> {
        val doc = response.asJsoup()
        val videos = doc.select("iframe[src], source[src], video[src]").mapNotNull { el ->
            val url = el.attr("abs:src").ifBlank { el.attr("abs:data-src") }
            if (url.isBlank()) null else Video(url, "Default", url)
        }
        return if (videos.isEmpty()) emptyList() else listOf(Hoster(baseUrl, "MultiMovies", videos))
    }

    companion object {
        const val ID = 987654321098765432L
    }
}
