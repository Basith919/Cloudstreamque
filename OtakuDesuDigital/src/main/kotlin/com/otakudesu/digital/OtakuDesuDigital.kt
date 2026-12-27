package com.otakudesu.digital

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

@CloudstreamPlugin
class OtakuDesuDigitalPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(OtakuDesuDigitalProvider())
    }
}

class OtakuDesuDigitalProvider : MainAPI() {
    override var name = "OtakuDesu Digital"
    override var mainUrl = "https://otakudesu.digital"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Anime, TvType.Movie)

    override val mainPage = listOf(
        mainPageOf("/updated" to "Update Terbaru"),
        mainPageOf("/trending" to "Trending"),
        mainPageOf("/status/ongoing" to "Ongoing"),
        mainPageOf("/status/completed" to "Completed"),
        mainPageOf("/type/movie" to "Movie"),
        mainPageOf("/all" to "Semua Anime")
    ).flatten()

    private val userAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"

    private fun absolute(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val value = raw.trim()
        if (value.startsWith("http://") || value.startsWith("https://")) return value
        if (value.startsWith("//")) return "https:$value"
        return "$mainUrl/${value.trimStart('/')}"
    }

    private suspend fun document(url: String): Document =
        app.get(url, headers = mapOf("User-Agent" to userAgent, "Referer" to "$mainUrl/")).document

    private fun imageOf(element: Element): String? {
        val image = element.selectFirst("img, source") ?: return null
        val raw = image.attr("data-src")
            .ifBlank { image.attr("data-lazy-src") }
            .ifBlank { image.attr("data-original") }
            .ifBlank { image.attr("data-image") }
            .ifBlank { image.attr("data-poster") }
            .ifBlank { image.attr("data-srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { image.attr("srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { image.attr("src") }
        if (raw.isNotBlank()) return absolute(raw)

        val style = element.selectFirst("[style*=background]")?.attr("style").orEmpty()
        val background = Regex("""url\(['"]?(.*?)['"]?\)""").find(style)?.groupValues?.getOrNull(1)
        return absolute(background)
    }

    private fun cardFor(anchor: Element): Element =
        anchor.closest("article, li, .anime-card, .anime-item, .card, .group, .item") ?: anchor.parent() ?: anchor

    private fun cardTitle(anchor: Element, card: Element): String {
        val title = anchor.attr("title").ifBlank { anchor.text().trim() }
            .ifBlank { card.selectFirst("h2, h3, .title, .anime-title")?.text().orEmpty() }
            .ifBlank { card.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }.orEmpty() }
        return title.replace(Regex("""\s+"""), " ").trim()
    }

    private fun isMovie(card: Element, anchor: Element): Boolean {
        val text = (card.text() + " " + anchor.attr("title")).lowercase()
        return text.contains("movie") || text.contains("film")
    }

    private fun parseCards(doc: Document): List<SearchResponse> {
        val seen = linkedSetOf<String>()
        return doc.select("a[href*='/anime/']").mapNotNull { anchor ->
            val href = absolute(anchor.attr("href")) ?: return@mapNotNull null
            if (!href.startsWith(mainUrl) || href.substringAfter(mainUrl).trim('/').split('/').size > 1) {
                // Episode routes are not catalogue cards.
                if (href.contains("/ep-")) return@mapNotNull null
            }
            val card = cardFor(anchor)
            val title = cardTitle(anchor, card)
            if (title.isBlank() || !seen.add(href)) return@mapNotNull null
            val poster = imageOf(card)
            if (isMovie(card, anchor)) {
                newMovieSearchResponse(title, href, TvType.Movie) { posterUrl = poster }
            } else {
                newAnimeSearchResponse(title, href, TvType.Anime) { posterUrl = poster }
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val route = request.data
        val url = if (page <= 1) absolute(route) ?: return null else {
            val separator = if (route.contains("?")) "&" else "?"
            "$mainUrl$route${separator}page=$page"
        }
        val doc = document(url)
        val results = parseCards(doc)
        val hasNext = doc.selectFirst("a[rel=next], a[aria-label*=Next], .pagination a.next, a.next") != null ||
            doc.select("a[href*=page]").any { it.attr("href").contains("page=${page + 1}") }
        return newHomePageResponse(request.name, results, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val candidates = listOf("$mainUrl/search?q=$encoded", "$mainUrl/all?q=$encoded", "$mainUrl/?q=$encoded")
        for (url in candidates) {
            val results = runCatching { parseCards(document(url)) }.getOrDefault(emptyList())
            if (results.isNotEmpty()) return results
        }
        return emptyList()
    }

    private fun episodeNumber(value: String): Int? =
        Regex("""(?i)(?:ep(?:isode)?[-\s.]*)?(\d{1,4})(?:\D|$)""")
            .find(value.substringAfterLast("/").substringBefore("?"))
            ?.groupValues?.getOrNull(1)?.toIntOrNull()

    private fun posterFrom(doc: Document): String? {
        val raw = doc.selectFirst("meta[property=og:image], meta[name=twitter:image]")?.attr("content")
            ?: doc.selectFirst("img[alt]")?.let { imageOf(it.parent() ?: it) }
        return absolute(raw)
    }

    private fun episodesFrom(doc: Document): List<Episode> {
        val links = doc.select("a[href*='/ep-'], a[href*='/episode/']")
        return links.mapNotNull { anchor ->
            val href = absolute(anchor.attr("href")) ?: return@mapNotNull null
            val label = anchor.text().trim().ifBlank { anchor.attr("title").trim() }
                .ifBlank { "Episode ${episodeNumber(href) ?: ""}" }
            newEpisode(href) {
                name = label
                episode = episodeNumber(label) ?: episodeNumber(href)
            }
        }.distinctBy { it.data }.sortedBy { it.episode ?: Int.MAX_VALUE }
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = document(url)
        val titleText = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: return null
        val title = titleText
            .replace(Regex("""(?i)^nonton\s+"""), "")
            .replace(Regex("""(?i)\s*episode\s*\d+.*$"""), "")
            .replace(Regex("""\s*\|\s*otakudesu.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        val poster = posterFrom(doc)
        val synopsis = doc.selectFirst("[class*=synopsis], [class*=sinopsis], .description, .entry-content")?.text()?.trim()
        val tags = doc.select("a[href*='/genre/'], a[href*='/genres/']").map { it.text().trim() }
            .filter { it.isNotBlank() }.distinct()
        val episodeList = episodesFrom(doc)
        val isEpisodePage = url.contains("/ep-") || url.contains("/episode/")
        val movieType = doc.text().contains("Movie", ignoreCase = true) &&
            !doc.text().contains("Episode 1-", ignoreCase = true)

        if (isEpisodePage) {
            val episode = newEpisode(url) {
                name = doc.selectFirst("h1")?.text()?.trim() ?: titleText
                episode = episodeNumber(url)
            }
            val parentUrl = url.substringBeforeLast("/")
            return newAnimeLoadResponse(title, parentUrl, TvType.Anime) {
                posterUrl = poster
                plot = synopsis
                this.tags = tags
                addEpisodes(DubStatus.Subbed, listOf(episode))
            }
        }

        if (movieType) {
            val playData = episodeList.firstOrNull()?.data ?: url
            return newMovieLoadResponse(title, url, TvType.Movie, playData) {
                posterUrl = poster
                plot = synopsis
                this.tags = tags
            }
        }

        return newAnimeLoadResponse(title, url, TvType.Anime) {
            posterUrl = poster
            plot = synopsis
            this.tags = tags
            if (episodeList.isNotEmpty()) addEpisodes(DubStatus.Subbed, episodeList)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = document(data)
        val links = linkedSetOf<String>()

        doc.select(
            "a[href], iframe[src], iframe[data-src], video source[src], video[src], " +
                "[data-src], [data-embed], [data-player], select option[value]"
        ).forEach { element ->
            val raw = element.attr("href")
                .ifBlank { element.attr("src") }
                .ifBlank { element.attr("data-src") }
                .ifBlank { element.attr("data-embed") }
                .ifBlank { element.attr("data-player") }
                .ifBlank { element.attr("value") }
                .trim()
            val label = (element.text() + " " + element.attr("title")).lowercase()
            val looksLikePlayer = label.contains("buka player") || label.contains("server") ||
                label.contains("play") || element.tagName() in listOf("iframe", "source", "video") ||
                raw.contains("edgerelay") || raw.contains("/embed/")
            if (looksLikePlayer && raw.startsWith("http") && !raw.contains("otakudesu.digital/api/assets")) {
                links.add(raw)
            }
        }

        var found = false
        for (link in links) {
            runCatching {
                loadExtractor(link, data, subtitleCallback) { extracted ->
                    callback(extracted)
                    found = true
                }
            }
        }
        return found
    }
}
