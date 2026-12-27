package com.animeku.im

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

@CloudstreamPlugin
class AnimeKuPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(AnimeKuProvider())
    }
}

class AnimeKuProvider : MainAPI() {
    override var name = "AnimeKU"
    override var mainUrl = "https://animeku.im"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Anime, TvType.Movie)

    override val mainPage = listOf(
        mainPageOf("" to "Beranda"),
        mainPageOf("/anime-list" to "Daftar Anime"),
        mainPageOf("/movie" to "Movie"),
        mainPageOf("/jadwal" to "Jadwal"),
        mainPageOf("/genre" to "Genre"),
        mainPageOf("/donghua-list" to "Donghua")
    ).flatten()

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36",
        "Referer" to "$mainUrl/"
    )

    private fun absolute(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val value = raw.trim()
        if (value.startsWith("http://") || value.startsWith("https://")) return value
        if (value.startsWith("//")) return "https:$value"
        return "$mainUrl/${value.trimStart('/')}"
    }

    private suspend fun page(url: String): Document = app.get(url, headers = headers).document

    private fun image(element: Element): String? {
        val img = if (element.tagName() == "img") element else element.selectFirst("img, picture source")
        val raw = img?.let {
            it.attr("data-src").ifBlank { it.attr("data-lazy-src") }
                .ifBlank { it.attr("data-original") }
                .ifBlank { it.attr("data-image") }
                .ifBlank { it.attr("data-srcset").substringBefore(",").substringBefore(" ") }
                .ifBlank { it.attr("srcset").substringBefore(",").substringBefore(" ") }
                .ifBlank { it.attr("src") }
        }.orEmpty()
        if (raw.isNotBlank()) return absolute(raw)
        val style = element.attr("style") + " " + element.selectFirst("[style*=background]")?.attr("style").orEmpty()
        val bg = Regex("""url\(['"]?(.*?)['"]?\)""").find(style)?.groupValues?.getOrNull(1)
        return absolute(bg)
    }

    private fun card(anchor: Element): Element =
        anchor.closest("article, li, .anime-card, .anime-item, .item, .card, [class*=poster], [class*=item]") ?: anchor.parent() ?: anchor

    private fun title(anchor: Element, box: Element): String =
        anchor.attr("title").ifBlank { anchor.text().trim() }
            .ifBlank { box.selectFirst("h2, h3, h4, .title, [class*=title]")?.text().orEmpty() }
            .ifBlank { box.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }.orEmpty() }
            .replace(Regex("\\s+"), " ").trim()

    private fun isMovie(text: String) = text.contains("movie", true) || text.contains("film", true)

    private fun parseCatalog(doc: Document, forceMovie: Boolean = false): List<SearchResponse> {
        val seen = linkedSetOf<String>()
        val anchors = doc.select("a[href]").filter { a ->
            val href = a.attr("href").lowercase()
            href.contains("/anime/") || href.contains("/series/") || href.contains("/title/")
        }
        return anchors.mapNotNull { a ->
            val href = absolute(a.attr("href")) ?: return@mapNotNull null
            if (!href.startsWith(mainUrl) || href.contains("#") || href.contains("javascript:")) return@mapNotNull null
            val box = card(a)
            val name = title(a, box)
            if (name.isBlank() || !seen.add(href)) return@mapNotNull null
            val poster = image(box)
            val metadata = box.text() + " " + a.attr("title")
            if (forceMovie || isMovie(metadata)) {
                newMovieSearchResponse(name, href, TvType.Movie) { posterUrl = poster }
            } else {
                newAnimeSearchResponse(name, href, TvType.Anime) { posterUrl = poster }
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val route = request.data
        val url = if (page <= 1) absolute(route) ?: return null else {
            val separator = if (route.contains("?")) "&" else "?"
            "$mainUrl$route${separator}page=$page"
        }
        val doc = page(url)
        val results = parseCatalog(doc, forceMovie = route.trimEnd('/') == "/movie")
        val hasNext = doc.selectFirst("a[rel=next], .pagination a.next, a.next, a[aria-label*=Next]") != null ||
            doc.select("a[href*=page]").any { it.attr("href").contains("page=${page + 1}") }
        return newHomePageResponse(request.name, results, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val urls = listOf(
            "$mainUrl/search/?q=$q",
            "$mainUrl/search?q=$q",
            "$mainUrl/?s=$q",
            "$mainUrl/anime/?q=$q"
        )
        for (url in urls) {
            val result = runCatching { parseCatalog(page(url)) }.getOrDefault(emptyList())
            if (result.isNotEmpty()) return result
        }
        return emptyList()
    }

    private fun number(value: String): Int? =
        Regex("""(?i)(?:episode|ep|eps?)[\s._-]*(\d{1,4})|(?:^|\D)(\d{1,4})(?:\D|$)""")
            .find(value)?.let { (it.groupValues[1].ifBlank { it.groupValues[2] }).toIntOrNull() }

    private fun poster(doc: Document): String? {
        val raw = doc.selectFirst("meta[property=og:image], meta[name=twitter:image]")?.attr("content")
        return absolute(raw).takeIf { !it.isNullOrBlank() } ?: doc.selectFirst("img[alt]")?.let { image(it) }
    }

    private fun episodeLinks(doc: Document): List<Episode> {
        val links = doc.select("a[href]").filter { a ->
            val h = a.attr("href").lowercase()
            h.contains("/episode/") || h.contains("/episodes/") || h.contains("/watch/") ||
                Regex("""(?:episode|ep)[-_/]?\d+""").containsMatchIn(h)
        }
        return links.mapNotNull { a ->
            val href = absolute(a.attr("href")) ?: return@mapNotNull null
            val label = a.text().trim().ifBlank { a.attr("title").trim() }.ifBlank { "Episode ${number(href) ?: ""}" }
            newEpisode(href) {
                name = label
                episode = number(label) ?: number(href)
            }
        }.distinctBy { it.data }.sortedBy { it.episode ?: Int.MAX_VALUE }
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = page(url)
        val rawTitle = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: return null
        val title = rawTitle.replace(Regex("""\s*[-|]\s*AnimeKU.*$""", RegexOption.IGNORE_CASE), "").trim()
        val description = doc.selectFirst("meta[name=description], meta[property=og:description]")?.attr("content")
            ?: doc.selectFirst("[class*=synopsis], [class*=description], .entry-content")?.text()
        val tags = doc.select("a[href*=genre], a[href*=genres], a[href*=tag]")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        val posterUrl = poster(doc)
        val episodes = episodeLinks(doc)
        val episodePage = url.contains("/episode/") || url.contains("/episodes/") || url.contains("/watch/")
        val movie = isMovie(doc.text().take(2500))

        if (episodePage) {
            val ep = newEpisode(url) {
                name = rawTitle
                episode = number(url) ?: number(rawTitle)
            }
            val parent = url.substringBeforeLast("/")
            return newAnimeLoadResponse(title, parent, TvType.Anime) {
                this.posterUrl = posterUrl
                plot = description
                this.tags = tags
                addEpisodes(DubStatus.Subbed, listOf(ep))
            }
        }

        if (movie) {
            val playData = episodes.firstOrNull()?.data ?: url
            return newMovieLoadResponse(title, url, TvType.Movie, playData) {
                this.posterUrl = posterUrl
                plot = description
                this.tags = tags
            }
        }

        return newAnimeLoadResponse(title, url, TvType.Anime) {
            this.posterUrl = posterUrl
            plot = description
            this.tags = tags
            if (episodes.isNotEmpty()) addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = page(data)
        val candidates = linkedSetOf<String>()
        doc.select("iframe[src], iframe[data-src], video[src], video source[src], source[src], a[href], [data-embed], [data-src], [data-player]")
            .forEach { el ->
                val raw = el.attr("href").ifBlank { el.attr("src") }
                    .ifBlank { el.attr("data-src") }
                    .ifBlank { el.attr("data-embed") }
                    .ifBlank { el.attr("data-player") }.trim()
                if (raw.isBlank()) return@forEach
                val label = (el.text() + " " + el.attr("title") + " " + el.attr("aria-label")).lowercase()
                val tag = el.tagName()
                val playerLike = tag in listOf("iframe", "video", "source") ||
                    label.contains("server") || label.contains("play") || label.contains("watch") ||
                    label.contains("stream") || raw.contains("/embed/", true)
                val link = absolute(raw)
                if (playerLike && link != null && !link.startsWith("$mainUrl/_next/")) candidates.add(link)
            }

        var found = false
        for (link in candidates) {
            runCatching {
                loadExtractor(link, data, subtitleCallback) {
                    callback(it)
                    found = true
                }
            }
        }
        return found
    }
}
