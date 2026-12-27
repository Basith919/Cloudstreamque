package com.kuramaanime

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

/**
 * Samehadaku catalogue provider.
 *
 * Parses public anime catalogue, metadata and episode listings only.
 * Video-host resolution is intentionally not implemented.
 */
class SamehadakuProvider : MainAPI() {
    override var name = "Samehadaku"
    override var mainUrl = "https://samehadaku.casa"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = false
    override val supportedTypes = setOf(TvType.Anime)

    override val mainPage = listOf(
        mainPageOf("/" to "Episode Terbaru"),
        mainPageOf("/anime/" to "Daftar Anime")
    ).flatten()

    private fun absolute(value: String?): String? {
        if (value.isNullOrBlank()) return null
        return if (value.startsWith("http")) value
        else "${mainUrl}/${value.trimStart('/')}"
    }

    private fun document(url: String): Document = app.get(url).document

    private fun imageOf(element: Element): String? {
        val img = element.selectFirst("img") ?: return null
        return absolute(
            img.attr("data-src")
                .ifBlank { img.attr("data-lazy-src") }
                .ifBlank { img.attr("src") }
                .ifBlank { img.attr("data-original") }
        )
    }

    private fun animeCards(doc: Document): List<Element> {
        val seen = mutableSetOf<String>()
        return doc.select("a[href*=/anime/]").filter { a ->
            val href = absolute(a.attr("href")) ?: return@filter false
            val title = a.attr("title").ifBlank { a.text() }.trim()
            title.isNotBlank() &&
                !href.contains("-episode-") &&
                !href.contains("/episode/") &&
                seen.add(href)
        }
    }

    private fun searchResult(element: Element): SearchResponse? {
        val href = absolute(element.attr("href")) ?: return null
        val title = element.attr("title").ifBlank { element.text() }.trim()
        if (title.isBlank()) return null

        return newAnimeSearchResponse(title, href, TvType.Anime) {
            posterUrl = imageOf(element)
        }
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse? {
        val base = absolute(request.data) ?: return null
        val url = when {
            page <= 1 -> base
            base.endsWith("/anime/") -> "${base}page/$page/"
            else -> "${base}?${if (base.contains("?")) "&" else ""}paged=$page"
        }
        val doc = document(url)
        val items = animeCards(doc).mapNotNull(::searchResult)
        val hasNext = doc.selectFirst(
            "a.next, a[rel=next], .pagination a.next, .nav-links a.next"
        ) != null
        return newHomePageResponse(request.name, items, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val doc = document("$mainUrl/?s=$encoded")
        return animeCards(doc).mapNotNull(::searchResult)
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = document(url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?: return null

        val poster = absolute(
            doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?: doc.selectFirst(".entry-content img, .thumb img, .poster img")?.let(::imageOf)
        )
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")
            ?: doc.selectFirst(".entry-content p, .synopsis, .desc")?.text()

        val episodes = doc.select(
            "a[href*=-episode-], a[href*=/episode/], " +
                ".episode-list a, .list-episode a, .eps a"
        ).mapNotNull { a ->
            val episodeUrl = absolute(a.attr("href")) ?: return@mapNotNull null
            val episodeTitle = a.text().trim().ifBlank {
                a.attr("title").trim()
            }
            if (episodeTitle.isBlank()) return@mapNotNull null
            val number = Regex("""(?i)(?:episode|eps?)[ ._-]*(\d+(?:\.\d+)?)""")
                .find(episodeTitle)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            newEpisode(episodeUrl) {
                name = episodeTitle
                episode = number
            }
        }.distinctBy { it.data }

        return newAnimeLoadResponse(title, url, TvType.Anime) {
            posterUrl = poster
            this.plot = plot
            if (episodes.isNotEmpty()) addEpisodes(DubStatus.Sub, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // Catalogue-only integration. No third-party stream extraction or protected
        // player/token handling is performed by this provider.
        return false
    }
}
