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
        val isSeries = url.contains("/anime/")
        val heading = doc.selectFirst("h1.entry-title, h1, .entry-title")
        val pageTitle = heading?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: return null

        val seriesAnchor = doc.select("a[href*='/anime/']").firstOrNull {
            absolute(it.attr("href")) != url && it.text().isNotBlank()
        }
        val seriesTitle = if (isSeries) pageTitle else {
            seriesAnchor?.text()?.trim()
                ?: pageTitle.replace(Regex("""(?i)\s*(?:episode|ep)\s*[-:#]?\s*\d+.*$"""), "").trim()
        }.ifBlank { pageTitle }

        val imageElement = doc.selectFirst(".thumb img, .poster img, .animeposter img, .bigcover img, article img, img")
        val imageUrl = absolute(
            doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?: imageElement?.let(::poster)
        )
        val description = doc.selectFirst(".entry-content p, .synopsis, .description, .desc, meta[name=description]")
        val plot = if (description?.tagName() == "meta") description.attr("content") else description?.text()

        val episodeElements = if (isSeries) {
            doc.select(".eplister a[href], .episodelist a[href], .episode-list a[href], .episodes a[href], a[href*='-episode-'], a[href*='/episode/']")
        } else emptyList()

        val episodes = episodeElements.mapNotNull { a ->
            val href = absolute(a.attr("href")) ?: return@mapNotNull null
            if (!href.startsWith("$mainUrl/") || href == url || href.contains("/anime/")) return@mapNotNull null
            val label = a.text().trim().ifBlank { a.attr("title") }.ifBlank { a.attr("href").substringAfterLast("/") }
            val number = episodeNumber(label) ?: episodeNumber(href) ?: return@mapNotNull null
            newEpisode(href) {
                name = label
                episode = number
            }
        }.distinctBy { it.data }.sortedBy { it.episode ?: 0 }

        val genres = doc.select(".genre a, .genres a, a[rel=tag]").map { it.text().trim() }
            .filter { it.isNotBlank() }.distinct()

        return newAnimeLoadResponse(seriesTitle, url, TvType.Anime) {
            posterUrl = imageUrl
            posterHeaders = browserHeaders
            this.plot = plot
            this.tags = genres
            if (episodes.isNotEmpty()) {
                addEpisodes(DubStatus.Subbed, episodes)
            } else if (!isSeries) {
                addEpisodes(DubStatus.Subbed, listOf(newEpisode(url) {
                    name = pageTitle
                    episode = episodeNumber(pageTitle) ?: episodeNumber(url)
                }))
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val links = linkedSetOf<String>()
        data.split("\n").map { it.trim() }.filter { it.startsWith("http") }.forEach(links::add)
        for (pageUrl in links.toList()) {
            try {
                val doc = getDoc(pageUrl)
                doc.select("iframe[src], iframe[data-src], video source[src], video[src], source[src], a[href*='.mp4'], a[href*='.m3u8']").forEach { el ->
                    val raw = el.attr("src").ifBlank { el.attr("data-src") }.ifBlank { el.attr("href") }
                    absolute(raw)?.let { if (it != pageUrl) links.add(it) }
                }
            } catch (_: Exception) {
                // Continue with other candidate servers.
            }
        }

        var found = false
        for (link in links) {
            try {
                if (link.contains(".m3u8", true) || link.contains(".mp4", true)) {
                    callback(newExtractorLink(
                        source = name,
                        name = name,
                        url = link,
                        type = if (link.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                    ) { referer = mainUrl })
                    found = true
                } else {
                    loadExtractor(link, mainUrl, subtitleCallback) { extracted ->
                    callback(extracted)
                    found = true
                }
                }
            } catch (_: Exception) {
                // A mirror may be unavailable; try the remaining mirrors.
            }
        }
        return found
    }
}
