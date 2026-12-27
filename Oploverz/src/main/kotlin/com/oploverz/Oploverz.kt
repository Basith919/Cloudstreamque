package com.oploverz

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

@CloudstreamPlugin
class OploverzPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(OploverzProvider())
    }
}

class OploverzProvider : MainAPI() {
    override var name = "Oploverz"
    override var mainUrl = "https://oploverz.xin"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Anime, TvType.Movie)

    override val mainPage = listOf(
        mainPageOf("/" to "Episode Terbaru"),
        mainPageOf("/ongoing-anime/" to "Anime On-Going"),
        mainPageOf("/complete-anime/" to "Anime Complete"),
        mainPageOf("/anime-movie/" to "Anime Movie")
    ).flatten()

    private val browserHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0 Safari/537.36"
    )

    private fun absolute(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        if (raw.startsWith("//")) return "https:$raw"
        return "${mainUrl.trimEnd('/')}/${raw.trimStart('/')}"
    }

    private suspend fun getDoc(url: String): Document =
        app.get(url, headers = browserHeaders).document

    private fun imageOf(element: Element): String? {
        val img = if (element.tagName() == "img") element else element.selectFirst("img") ?: return null
        val raw = img.attr("data-src")
            .ifBlank { img.attr("data-lazy-src") }
            .ifBlank { img.attr("data-original") }
            .ifBlank { img.attr("data-original-src") }
            .ifBlank { img.attr("data-lazy-srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { img.attr("data-srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { img.attr("srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { img.attr("data-cfsrc") }
            .ifBlank { img.attr("src") }
        return absolute(raw)
    }

    private fun titleOf(element: Element): String {
        val inner = element.selectFirst(".tt, .title, .entry-title, .anime-title, h2, h3")?.text()?.trim()
        if (!inner.isNullOrBlank()) return inner
        val img = element.selectFirst("img")
        return img?.attr("alt")?.ifBlank { img.attr("title") }
            ?.ifBlank { element.attr("title") }
            ?.ifBlank { element.text() }?.trim()
            ?: element.attr("title").ifBlank { element.text() }.trim()
    }

    private fun cards(doc: Document): List<Element> {
        val selectors = listOf(
            ".listupd .bs", ".listupd article", ".venz ul li", ".animepost", ".film_list-wrap .flw-item", ".flw-item", ".film-poster",
            ".postbody .bixbox .bs", ".series-card", ".anime-card", "article"
        )
        val found = linkedMapOf<String, Element>()
        selectors.forEach { selector ->
            doc.select(selector).forEach { item ->
                val a = item.selectFirst("a[href]:has(img), a[href]")
                val href = absolute(a?.attr("href")) ?: return@forEach
                val title = titleOf(item)
                if (title.isNotBlank() && href.startsWith(mainUrl) &&
                    !href.contains("/category/") && !href.contains("/genre/") &&
                    !href.contains("/tag/")) found.putIfAbsent(href, item)
            }
        }
        doc.select("a[href*='/series/']").forEach { a ->
            val href = absolute(a.attr("href")) ?: return@forEach
            val title = titleOf(a)
            if (title.isNotBlank() && !href.contains("/episode/")) {
                found.putIfAbsent(href, a)
            }
        }
        if (found.isEmpty()) {
            doc.select("a[href]:has(img)").forEach { a ->
                val href = absolute(a.attr("href")) ?: return@forEach
                val title = titleOf(a)
                if (title.isNotBlank() && href.startsWith(mainUrl) && href != mainUrl &&
                    !href.contains("/category/") && !href.contains("/genre/")) {
                    found.putIfAbsent(href, a)
                }
            }
        }
        return found.values.toList()
    }

    private fun result(item: Element): SearchResponse? {
        val anchor = if (item.tagName() == "a") item else item.selectFirst("a[href]:has(img), a[href]") ?: return null
        val href = absolute(anchor.attr("href")) ?: return null
        val title = titleOf(item).ifBlank { return null }
        val poster = imageOf(item)
        return newAnimeSearchResponse(title, href, TvType.Anime) {
            posterUrl = poster
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val base = absolute(request.data) ?: return null
        val url = if (page <= 1) base else if (base.endsWith("/")) "${base}page/$page/" else "${base.trimEnd('/')}/page/$page/"
        val doc = getDoc(url)
        val results = cards(doc).mapNotNull(::result)
        val hasNext = doc.selectFirst("a.next, a[rel=next], .pagination a.next, .hpage a.r") != null
        return newHomePageResponse(request.name, results, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        return cards(getDoc("$mainUrl/?s=$encoded")).mapNotNull(::result)
    }

    private fun episodeNumber(text: String): Int? =
        Regex("""(?i)(?:episode|ep)\s*[-:#]?\s*(\d+)""")
            .find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()

    override suspend fun load(url: String): LoadResponse? {
        val doc = getDoc(url)
        val title = doc.selectFirst("h1.entry-title, h1, .entry-title")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: return null

        val isEpisode = url.contains("/episode/") || episodeNumber(title) != null
        val poster = absolute(
            doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?: doc.selectFirst(".thumb img, .poster img, .bigcover img, .animeinfo img, article img")?.let(::imageOf)
        )
        val plot = doc.selectFirst(".entry-content, .synopsis, .desc, .sinopsis, .infox .desc")
            ?.text()?.trim()
            ?: doc.selectFirst("meta[name=description]")?.attr("content")
        val genres = doc.select(".genre a, .genres a, a[rel=tag], .infox a[href*='genre']")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()

        if (!isEpisode) {
            val episodeElements = doc.select(
                ".episodelist a[href], .episode-list a[href], .eplister a[href], " +
                    ".bixbox ul li a[href], .episodes a[href], a[href*='/episode/']"
            )
            val episodes = episodeElements.mapNotNull { a ->
                val href = absolute(a.attr("href")) ?: return@mapNotNull null
                if (!href.startsWith("$mainUrl/") || href == url) return@mapNotNull null
                val label = a.text().trim().ifBlank { a.attr("title") }.ifBlank { href.substringAfterLast("/") }
                if (!href.contains("episode") && episodeNumber(label) == null) return@mapNotNull null
                newEpisode(href) {
                    name = label
                    episode = episodeNumber(label) ?: episodeNumber(href)
                }
            }.distinctBy { it.data }.sortedBy { it.episode ?: 0 }

            return newAnimeLoadResponse(title, url, TvType.Anime) {
                posterUrl = poster
                this.plot = plot
                this.tags = genres
                if (episodes.isNotEmpty()) addEpisodes(DubStatus.Subbed, episodes)
            }
        }

        val seriesAnchor = doc.selectFirst("a[href*='/anime/'], a[href*='/series/']")
        val seriesTitle = seriesAnchor?.text()?.trim()
            ?: title.replace(Regex("""(?i)\s*(?:episode|ep)\s*[-:#]?\s*\d+.*$"""), "").trim()
        return newAnimeLoadResponse(seriesTitle.ifBlank { title }, url, TvType.Anime) {
            posterUrl = poster
            this.plot = plot
            addEpisodes(DubStatus.Subbed, listOf(newEpisode(url) {
                name = title
                episode = episodeNumber(title) ?: episodeNumber(url)
            }))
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
        doc.select(
            ".player-embed iframe[src], .responsive-embed iframe[src], .pframe iframe[src], " +
                ".player iframe[src], iframe[src], iframe[data-src], video source[src], video[src], " +
                "source[src], a[href*='.mp4'], a[href*='.m3u8']"
        ).forEach { el ->
            val raw = el.attr("src").ifBlank { el.attr("data-src") }.ifBlank { el.attr("href") }
            absolute(raw)?.let { if (it != data && it != mainUrl) candidates.add(it) }
        }

        // Oploverz episode pages expose external download mirrors (e.g. OneDrive/FileDon)
        // as quality-labelled links rather than always using an iframe player.
        doc.select("a[href]").forEach { a ->
            val label = a.text().trim()
            val href = absolute(a.attr("href")) ?: return@forEach
            val qualityOrHost = Regex("(?i)(480p|720p|1080p|2160p|one\\s*drive|filedon|gdakira|download|mirror)")
                .containsMatchIn(label)
            if (qualityOrHost && !href.startsWith(mainUrl)) candidates.add(href)
        }

        // Player tabs may store the actual URL in data attributes or option values.
        doc.select("[data-src], [data-url], [data-embed], [data-link], .mobius option, .player-option option").forEach { el ->
            listOf("data-src", "data-url", "data-embed", "data-link", "value").forEach { attr ->
                val raw = el.attr(attr).trim()
                if (raw.startsWith("http")) candidates.add(raw)
                else if (raw.startsWith("//")) absolute(raw)?.let(candidates::add)
            }
        }

        var found = false
        for (link in candidates) {
            try {
                if (link.contains(".m3u8", true) || link.contains(".mp4", true)) {
                    callback(newExtractorLink(
                        source = name,
                        name = name,
                        url = link,
                        type = if (link.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                    ) { referer = data })
                    found = true
                } else {
                    loadExtractor(link, data, subtitleCallback) { extracted ->
                    callback(extracted)
                    found = true
                }
                }
            } catch (_: Exception) {
                // Skip unavailable mirror and continue resolving other player sources.
            }
        }
        return found
    }
}
