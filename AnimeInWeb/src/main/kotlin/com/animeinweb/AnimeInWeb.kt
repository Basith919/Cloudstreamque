package com.animeinweb

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

@CloudstreamPlugin
class AnimeInWebPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(AnimeInWebProvider())
    }
}

class AnimeInWebProvider : MainAPI() {
    override var name = "AnimeInWeb"
    override var mainUrl = "https://animeinweb.com"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = false
    override val supportedTypes = setOf(TvType.Anime)

    override val mainPage = listOf(
        mainPageOf("/" to "Beranda"),
        mainPageOf("/anime" to "Daftar Anime"),
        mainPageOf("/anime?sort=popular" to "Anime Populer")
    ).flatten()

    private fun absolute(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (raw.startsWith("https://") || raw.startsWith("http://")) return raw
        if (raw.startsWith("//")) return "https:$raw"
        return "${mainUrl.trimEnd('/')}/${raw.trimStart('/')}"
    }

    private suspend fun getDoc(url: String): Document =
        app.get(url, headers = mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0 Safari/537.36")).document

    private fun poster(element: Element): String? {
        val img = element.selectFirst("img") ?: return null
        val raw = img.attr("data-src").ifBlank { img.attr("data-lazy-src") }
            .ifBlank { img.attr("data-original") }
            .ifBlank { img.attr("data-original-src") }
            .ifBlank { img.attr("data-lazy") }
            .ifBlank { img.attr("data-echo") }
            .ifBlank { img.attr("data-srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { img.attr("data-lazy-srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { img.attr("data-cfsrc") }
            .ifBlank { img.attr("srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { img.attr("src") }
        return absolute(raw)
    }

    private fun animeCards(doc: Document): List<Element> {
        val candidates = doc.select(
            "a[href*='/anime/'], .flw-item a, .film-poster a, .anime-item a, .movie-item a, " +
            ".item a, .anime-card a, .poster a, .film_list-wrap a, .film_list a, article a"
        )
        val seen = mutableSetOf<String>()
        return candidates.filter { a ->
            val href = absolute(a.attr("href")) ?: return@filter false
            val title = a.attr("title").ifBlank { a.selectFirst("img")?.attr("alt").orEmpty() }
                .ifBlank { a.text() }.trim()
            title.isNotBlank() && Regex("""/anime/\d+""").containsMatchIn(href) && seen.add(href)
        }
    }

    private fun toResult(a: Element): SearchResponse? {
        val href = absolute(a.attr("href")) ?: return null
        val title = a.attr("title").ifBlank { a.selectFirst("img")?.attr("alt").orEmpty() }
            .ifBlank { a.text() }.trim()
        if (title.isBlank()) return null
        return newAnimeSearchResponse(title, href, TvType.Anime) {
            posterUrl = poster(a)
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val base = absolute(request.data) ?: return null
        val url = if (page <= 1) base else if (base.contains("?")) "$base&page=$page"
            else "${base.trimEnd('/')}/page/$page"
        val doc = getDoc(url)
        var results = animeCards(doc).mapNotNull(::toResult)
        if (results.isEmpty() && page <= 1) {
            val fallbackPaths = listOf("/anime/", "/anime?sort=popular")
            for (path in fallbackPaths) {
                try {
                    val fallbackDoc = getDoc(absolute(path) ?: continue)
                    results = animeCards(fallbackDoc).mapNotNull(::toResult)
                    if (results.isNotEmpty()) break
                } catch (_: Exception) { }
            }
        }
        val next = doc.selectFirst("a[rel=next], .pagination a.next, a.next-page") != null
        return newHomePageResponse(request.name, results, hasNext = next)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val doc = getDoc("$mainUrl/?s=$encoded")
        return animeCards(doc).mapNotNull(::toResult)
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = getDoc(url)
        val title = doc.selectFirst("h1, .anime-title, .movie-title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: return null
        val posterImageUrl = absolute(
            doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?: doc.selectFirst(".poster img, .anime-poster img, .cover img")?.let(::poster)
        )
        val plot = doc.selectFirst(".description, .synopsis, .anime-description, .content p, meta[name=description]")
            ?.let { if (it.tagName() == "meta") it.attr("content") else it.text() }

        val episodes = doc.select(
            "a[href*='/watch/'], a[href*='episode'], .episode-list a, .episodes a, .ep-list a"
        ).mapNotNull { a ->
            val epUrl = absolute(a.attr("href")) ?: return@mapNotNull null
            if (!epUrl.startsWith(mainUrl)) return@mapNotNull null
            val epTitle = a.text().trim().ifBlank { a.attr("title").trim() }
                .ifBlank { a.selectFirst("img")?.attr("alt").orEmpty().trim() }
            if (epTitle.isBlank()) return@mapNotNull null
            val number = Regex("""(?i)(?:episode|ep|eps)[ ._:#-]*(\d+(?:\.\d+)?)""")
                .find(epTitle)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.toInt()
            newEpisode(epUrl) {
                name = epTitle
                episode = number
            }
        }.distinctBy { it.data }

        return newAnimeLoadResponse(title, url, TvType.Anime) {
            posterUrl = posterImageUrl
            this.plot = plot
            if (episodes.isNotEmpty()) addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = getDoc(data)
        val candidates = linkedSetOf<String>()
        doc.select("iframe[src], iframe[data-src], video source[src], video[src], a[href*='.mp4'], a[href*='.m3u8']").forEach { el ->
            val raw = el.attr("src").ifBlank { el.attr("data-src") }.ifBlank { el.attr("href") }.trim()
            val resolved = absolute(raw) ?: return@forEach
            if (resolved != data && resolved != mainUrl && !resolved.startsWith("$mainUrl/")) {
                candidates.add(resolved)
            }
        }
        var found = false
        for (link in candidates) {
            try {
                if (link.contains(".mp4") || link.contains(".m3u8")) {
                    callback(
                        newExtractorLink(
                            source = name,
                            name = name,
                            url = link,
                            type = if (link.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                        ) { referer = data }
                    )
                    found = true
                } else {
                    loadExtractor(link, data, subtitleCallback) { extracted ->
                    callback(extracted)
                    found = true
                }
                }
            } catch (_: Exception) {
                // Try other public embed players.
            }
        }
        return found
    }
}
