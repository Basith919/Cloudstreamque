package com.donghive

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

@CloudstreamPlugin
class DonghivePlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(DonghiveProvider())
    }
}

class DonghiveProvider : MainAPI() {
    override var name = "Donghive"
    override var mainUrl = "https://donghive.vip"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Anime, TvType.Movie)

    override val mainPage = listOf(
        mainPageOf("/" to "Episode Terbaru"),
        mainPageOf("/anime/?order=update&page=1&status=&type=" to "Daftar Donghua"),
        mainPageOf("/schedule/" to "Jadwal Rilis")
    ).flatten()

    private fun absolute(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        if (raw.startsWith("//")) return "https:$raw"
        return "${mainUrl.trimEnd('/')}/${raw.trimStart('/')}"
    }

    private val browserHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/137.0.0.0 Mobile Safari/537.36",
        "Referer" to "$mainUrl/"
    )
    private suspend fun getDoc(url: String): Document = app.get(url, headers = browserHeaders).document

    private fun poster(element: Element): String? {
        val img = element.selectFirst("img")
        val raw = img?.attr("data-src").orEmpty().ifBlank { img?.attr("data-lazy-src").orEmpty() }
            .ifBlank { img?.attr("data-original").orEmpty() }
            .ifBlank { img?.attr("data-original-src").orEmpty() }
            .ifBlank { img?.attr("data-lazy").orEmpty() }
            .ifBlank { img?.attr("data-echo").orEmpty() }
            .ifBlank { img?.attr("data-ks-lazyload").orEmpty() }
            .ifBlank { img?.attr("data-srcset")?.substringBefore(",")?.substringBefore(" ").orEmpty() }
            .ifBlank { img?.attr("data-lazy-srcset")?.substringBefore(",")?.substringBefore(" ").orEmpty() }
            .ifBlank { img?.attr("data-cfsrc").orEmpty() }
            .ifBlank { img?.attr("data-bg").orEmpty() }
            .ifBlank { img?.attr("data-background").orEmpty() }
            .ifBlank { img?.attr("data-poster").orEmpty() }
            .ifBlank { img?.attr("srcset")?.substringBefore(",")?.substringBefore(" ").orEmpty() }
            .ifBlank { img?.attr("src").orEmpty() }
            .ifBlank { element.attr("data-bg") }
            .ifBlank { element.attr("data-background") }
            .ifBlank { element.selectFirst("[data-bg]")?.attr("data-bg").orEmpty() }
            .ifBlank { element.selectFirst("[data-background]")?.attr("data-background").orEmpty() }
            .ifBlank { Regex("""url\(['"]?(.*?)['"]?\)""").find(element.attr("style"))?.groupValues?.getOrNull(1).orEmpty() }
            .ifBlank { Regex("""url\(['"]?(.*?)['"]?\)""").find(element.selectFirst("[style*=background]")?.attr("style").orEmpty())?.groupValues?.getOrNull(1).orEmpty() }
        return absolute(raw)
    }

    private fun cardTitle(element: Element): String =
        element.attr("title").ifBlank { element.selectFirst("img")?.attr("alt").orEmpty() }
            .ifBlank { element.selectFirst(".tt, .title, .entry-title, .name")?.text().orEmpty() }
            .ifBlank { element.text() }.trim()

    private fun cards(doc: Document): List<Element> {
        val seen = mutableSetOf<String>()
        return doc.select("article a[href], .bsx a[href], .listupd a[href], .latest-release a[href], .post a[href], a[href]:has(img), a[href*='/anime/']")
            .filter { a ->
                val href = absolute(a.attr("href")) ?: return@filter false
                val title = cardTitle(a)
                title.isNotBlank() && href.startsWith(mainUrl) && href != mainUrl &&
                    !href.contains("/category/") && !href.contains("/genre/") &&
                    !href.contains("/schedule/") && seen.add(href)
            }
    }

    private fun toSearchResult(element: Element): SearchResponse? {
        val href = absolute(element.attr("href")) ?: return null
        val title = cardTitle(element).ifBlank { return null }
        return newAnimeSearchResponse(title, href, TvType.Anime) {
            posterUrl = poster(element)
            posterHeaders = browserHeaders
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val base = absolute(request.data) ?: return null
        val url = when {
            page <= 1 -> base
            base.contains("page=") -> base.replace(Regex("page=\\d+"), "page=$page")
            base.endsWith("/") -> "${base}page/$page/"
            else -> "${base.trimEnd('/')}/page/$page/"
        }
        val doc = getDoc(url)
        val results = cards(doc).mapNotNull(::toSearchResult)
        val hasNext = doc.selectFirst("a.next, a[rel=next], .pagination a.next, .hpage a.r") != null
        return newHomePageResponse(request.name, results, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        return cards(getDoc("$mainUrl/?s=$encoded")).mapNotNull(::toSearchResult)
    }

    private fun episodeNumber(value: String): Int? =
        Regex("""(?i)(?:episode|ep)\s*[-:#]?\s*(\d+)""")
            .find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()

    private fun isEpisodeLink(element: Element): Boolean {
        val href = element.attr("href")
        val label = element.text()
        return episodeNumber(label) != null || Regex("""(?i)(?:-episode-|/episode/)""").containsMatchIn(href)
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = getDoc(url)
        val heading = doc.selectFirst("h1.entry-title, h1, .entry-title")
        val pageTitle = heading?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: return null
        val isEpisodePage = episodeNumber(pageTitle) != null ||
            Regex("""(?i)-episode-\d+""").containsMatchIn(url) ||
            Regex("""(?i)/episode/""").containsMatchIn(url)

        val allEpisodesAnchor = doc.select("a[href]").firstOrNull { a ->
            val label = a.text().trim()
            label.equals("All Episodes", true) ||
                label.equals("Semua Episode", true) ||
                a.hasClass("all-episodes") ||
                a.parents().any { it.hasClass("naveps") && it.hasClass("nvsc") }
        }
        val seriesAnchor = doc.select("a[href*='/anime/'], a[href*='/series/'], .series a[href], .infox a[href]").firstOrNull {
            absolute(it.attr("href")) != url && it.text().isNotBlank()
        }
        val seriesUrl = if (isEpisodePage) {
            absolute(allEpisodesAnchor?.attr("href"))
                ?: absolute(seriesAnchor?.attr("href"))
        } else url
        val seriesDoc = if (!seriesUrl.isNullOrBlank() && seriesUrl != url) {
            runCatching { getDoc(seriesUrl) }.getOrNull() ?: doc
        } else doc
        val seriesHeading = seriesDoc.selectFirst("h1.entry-title, h1, .entry-title")?.text()?.trim()
        val seriesTitle = if (isEpisodePage) {
            seriesHeading?.takeIf { episodeNumber(it) == null }
                ?: seriesAnchor?.text()?.trim()
                ?: pageTitle.replace(Regex("""(?i)\s*(?:episode|ep)\s*[-:#]?\s*\d+.*$"""), "").trim()
        } else pageTitle
        val imageElement = seriesDoc.selectFirst(".thumb img, .poster img, .animeposter img, .bigcover img, article img, img")
        val imageUrl = absolute(
            seriesDoc.selectFirst("meta[property=og:image]")?.attr("content")
                ?: imageElement?.let(::poster)
                ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
        )
        val description = seriesDoc.selectFirst(".entry-content p, .synopsis, .description, .desc, meta[name=description]")
            ?: doc.selectFirst(".entry-content p, .synopsis, .description, .desc, meta[name=description]")
        val plot = if (description?.tagName() == "meta") description.attr("content") else description?.text()

        val episodeAnchors = mutableListOf<Element>()
        episodeAnchors.addAll(seriesDoc.select(
            ".eplister ul li a[href], .eplister li a[href], .episodelist ul li a[href], " +
                ".episode-list a[href], .episodes a[href], #episode_related a[href], " +
                ".related-episodes a[href], .stylefiv .bsx a[href], a[href*='-episode-'], a[href*='/episode/']"
        ))
        if (seriesDoc === doc || episodeAnchors.isEmpty()) {
            episodeAnchors.addAll(doc.select(
                ".related-episodes a[href], .related a[href*='episode'], .stylefiv .bsx a[href], " +
                    "a[href*='-episode-'], a[href*='/episode/']"
            ))
        }
        val episodes = episodeAnchors.mapNotNull { a ->
            val href = absolute(a.attr("href")) ?: return@mapNotNull null
            if (!href.startsWith("\${mainUrl}/") || href == url || href.contains("/anime/")) return@mapNotNull null
            val item = a.closest("li") ?: a
            val label = item.selectFirst(".epl-title, .ep-title, .title")?.text()?.trim().orEmpty()
                .ifBlank { a.attr("title").trim() }
                .ifBlank { a.text().trim() }
            val number = episodeNumber(label) ?: episodeNumber(href) ?: return@mapNotNull null
            newEpisode(href) {
                name = label.ifBlank { "Episode $number" }
                episode = number
            }
        }.distinctBy { it.data }.sortedBy { it.episode ?: 0 }

        val finalEpisodes = if (episodes.isNotEmpty()) episodes else if (isEpisodePage) {
            listOf(newEpisode(url) {
                name = "Episode \${episodeNumber(pageTitle) ?: episodeNumber(url) ?: 1}"
                episode = episodeNumber(pageTitle) ?: episodeNumber(url) ?: 1
            })
        } else emptyList()

        val genres = seriesDoc.select(".genre a, .genres a, a[rel=tag]").map { it.text().trim() }
            .filter { it.isNotBlank() }.distinct()

        return newAnimeLoadResponse(seriesTitle.ifBlank { pageTitle }, seriesUrl ?: url, TvType.Anime) {
            posterUrl = imageUrl
            posterHeaders = browserHeaders
            this.plot = plot
            this.tags = genres
            if (finalEpisodes.isNotEmpty()) addEpisodes(DubStatus.Subbed, finalEpisodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pageUrls = linkedSetOf<String>()
        data.split("\n").map { it.trim() }.filter { it.startsWith("http") }.forEach(pageUrls::add)
        val candidates = linkedSetOf<Pair<String, String>>()
        for (pageUrl in pageUrls) {
            try {
                val doc = getDoc(pageUrl)
                doc.select(
                    "#pembed iframe, #lightsVideo iframe, #embed_holder iframe, .player-embed iframe, " +
                        ".responsive-embed iframe, .video-content iframe, iframe[src], iframe[data-src], iframe[data-lazy-src], " +
                        "video source[src], video[src], source[src]"
                ).forEachIndexed { index, el ->
                    val raw = el.attr("src").ifBlank { el.attr("data-src") }
                        .ifBlank { el.attr("data-lazy-src") }.trim()
                    if (raw.isNotBlank()) {
                        val resolved = absolute(raw) ?: raw
                        val label = el.parent()?.selectFirst(".name, span, strong")?.text()?.trim()
                            .orEmpty().ifBlank { "Server \${index + 1}" }
                        candidates.add(label to resolved)
                    }
                }
                doc.select("select.mirror option, .mobius select option, select[name*=mirror] option, select[name*=server] option").forEachIndexed { index, option ->
                    val encoded = option.attr("value").trim()
                    if (encoded.isBlank()) return@forEachIndexed
                    val decoded = runCatching {
                        String(android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)).trim()
                    }.getOrDefault(encoded)
                    val fragment = org.jsoup.Jsoup.parseBodyFragment(decoded, pageUrl)
                    val raw = fragment.selectFirst("iframe[src], iframe[data-src], video source[src], source[src]")?.let {
                        it.attr("src").ifBlank { it.attr("data-src") }
                    } ?: Regex("""https?://[^\s"'<>]+""").find(decoded)?.value
                    if (!raw.isNullOrBlank()) {
                        val label = option.text().trim().ifBlank { "Mirror \${index + 1}" }
                        candidates.add(label to (absolute(raw) ?: raw))
                    }
                }
                doc.select(
                    ".soraurlx a[href], #download a[href], .download a[href], " +
                        "a[href*='.mp4'], a[href*='.m3u8']"
                ).forEach { a ->
                    val href = absolute(a.attr("href")) ?: return@forEach
                    candidates.add(a.text().trim().ifBlank { "Download" } to href)
                }
                doc.select("[data-embed], [data-url], [data-video], [data-iframe]").forEachIndexed { index, el ->
                    val raw = el.attr("data-embed").ifBlank { el.attr("data-url") }
                        .ifBlank { el.attr("data-video") }.ifBlank { el.attr("data-iframe") }.trim()
                    if (raw.isNotBlank()) candidates.add("Server \${index + 1}" to (absolute(raw) ?: raw))
                }
            } catch (_: Exception) { }
        }

        var found = false
        for ((label, link) in candidates) {
            try {
                if (link.contains(".m3u8", true) || link.contains(".mp4", true) || link.contains(".webm", true)) {
                    val quality = Regex("""(?i)(\d{3,4})p""").find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()
                        ?: Qualities.Unknown.value
                    callback(newExtractorLink(
                        source = name,
                        name = label,
                        url = link,
                        type = if (link.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                    ) { referer = data; this.quality = quality })
                    found = true
                } else {
                    loadExtractor(link, data, subtitleCallback) { extracted ->
                        callback(extracted)
                        found = true
                    }
                }
            } catch (_: Exception) { }
        }
        return found
    }

}
