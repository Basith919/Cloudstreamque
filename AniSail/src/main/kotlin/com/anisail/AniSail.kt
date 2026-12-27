package com.anisail

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

@CloudstreamPlugin
class AniSailPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(AniSailProvider())
    }
}

class AniSailProvider : MainAPI() {
    override var name = "AnimeSail"
    override var mainUrl = "https://154.26.137.28"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = false
    override val supportedTypes = setOf(TvType.Anime)

    override val mainPage = listOf(
        mainPageOf("/" to "Episode Terbaru"),
        mainPageOf("/anime/" to "Daftar Anime"),
        mainPageOf("/anime/?view=all" to "Semua Anime"),
        mainPageOf("/page/2/" to "Episode Sebelumnya")
    ).flatten()

    private fun absolute(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (raw.startsWith("https://") || raw.startsWith("http://")) return raw
        if (raw.startsWith("//")) return "https:$raw"
        return "${mainUrl.trimEnd('/')}/${raw.trimStart('/')}"
    }

    private val browserHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Referer" to "$mainUrl/"
    )
    private suspend fun doc(url: String): Document = app.get(url, headers = browserHeaders + mapOf("Referer" to url.substringBeforeLast("/") + "/")).document

    private fun imageOf(element: Element): String? {
        val img = element.selectFirst("img") ?: return null
        val raw = img.attr("data-src").ifBlank { img.attr("data-lazy-src") }
            .ifBlank { img.attr("data-original") }
            .ifBlank { img.attr("data-original-src") }
            .ifBlank { img.attr("data-lazy") }
            .ifBlank { img.attr("data-echo") }
            .ifBlank { img.attr("data-srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { img.attr("data-lazy-srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { img.attr("data-cfsrc") }
            .ifBlank { img.attr("data-bg") }
            .ifBlank { img.attr("data-background") }
            .ifBlank { img.attr("data-poster") }
            .ifBlank { img.attr("srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { img.attr("src") }
        return absolute(raw)
    }

    private fun titleOf(element: Element): String =
        element.attr("title").ifBlank { element.selectFirst("img")?.attr("alt").orEmpty() }
            .ifBlank { element.text() }.trim()

    private fun episodeCards(document: Document): List<Element> {
        val candidates = document.select(
            "a[href]:has(img), .listupd a, .latest a, .episode-list a, article a, .post a, .detpost a, .venz a, .rseries a, a[href*='episode']"
        )
        val seen = mutableSetOf<String>()
        return candidates.filter { a ->
            val href = absolute(a.attr("href")) ?: return@filter false
            val title = titleOf(a)
            title.isNotBlank() && href.startsWith(mainUrl) &&
                !href.contains("/anime/") && seen.add(href)
        }
    }

    private fun animeCards(document: Document): List<Element> {
        val candidates = document.select("a[href*='/anime/'], a[href*='/movie/'], .listupd a[href], .anime-list a[href], .az-list a[href]")
        val seen = mutableSetOf<String>()
        return candidates.filter { a ->
            val href = absolute(a.attr("href")) ?: return@filter false
            titleOf(a).isNotBlank() && seen.add(href)
        }
    }

    private fun toResult(a: Element): SearchResponse? {
        val href = absolute(a.attr("href")) ?: return null
        val title = titleOf(a)
        if (title.isBlank()) return null
        return newAnimeSearchResponse(title, href, TvType.Anime) {
            posterUrl = imageOf(a)
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val base = absolute(request.data) ?: return null
        val url = if (page <= 1) base else if (base.contains("?")) "$base&page=$page"
            else "${base.trimEnd('/')}/page/$page/"
        val document = doc(url)
        val cards = if (request.data.contains("/anime")) animeCards(document)
            else episodeCards(document)
        val results = cards.mapNotNull(::toResult)
        val hasNext = document.selectFirst("a[rel=next], .pagination a.next, a.next") != null
        return newHomePageResponse(request.name, results, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val document = doc("$mainUrl/?s=$encoded")
        val cards = animeCards(document).ifEmpty { episodeCards(document) }
        return cards.mapNotNull(::toResult)
    }

    override suspend fun load(url: String): LoadResponse? {
        val page = doc(url)
        val isAnimePage = url.contains("/anime/") || url.contains("/movie/")
        val episodeAnchors = if (isAnimePage) {
            page.select("a[href*='/episode/'], a[href*='episode'], .episodelist a[href], .episode-list a[href], .eplister a[href]")
        } else {
            emptyList()
        }

        val seriesTitle = if (isAnimePage) {
            page.selectFirst("h1, .entry-title")?.text()?.trim()
        } else {
            page.selectFirst("a[href*='/anime/']")?.text()?.trim()
                ?: page.selectFirst("h1, .entry-title")?.text()?.replace(
                    Regex("""(?i)episode\s*\d+.*$"""), ""
                )?.trim()
        } ?: return null

        val poster = absolute(
            page.selectFirst("meta[property=og:image]")?.attr("content")
                ?: page.selectFirst("img")?.let(::imageOf)
        )
        val plot = page.selectFirst("meta[name=description]")?.attr("content")
            ?: page.selectFirst(".description, .synopsis, .entry-content p")?.text()

        val episodes = episodeAnchors.mapNotNull { a ->
            val href = absolute(a.attr("href")) ?: return@mapNotNull null
            if (!href.startsWith(mainUrl) || href == url) return@mapNotNull null
            val label = titleOf(a)
            if (label.isBlank() || (!label.contains("episode", true) && !href.contains("episode", true))) return@mapNotNull null
            val number = Regex("""(?i)episode\s*(\d+(?:\.\d+)?)""")
                .find(label)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.toInt()
            newEpisode(href) {
                name = label
                episode = number
            }
        }.distinctBy { it.data }.sortedBy { it.episode ?: 0 }

        return newAnimeLoadResponse(seriesTitle, url, TvType.Anime) {
            posterUrl = poster
            this.plot = plot
            if (episodes.isNotEmpty()) addEpisodes(DubStatus.Subbed, episodes)
            else if (!isAnimePage) {
                addEpisodes(DubStatus.Subbed, listOf(newEpisode(url) {
                    name = page.selectFirst("h1")?.text()?.trim() ?: seriesTitle
                    episode = Regex("""(?i)episode\s*(\d+)""").find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()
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
        val page = doc(data)
        val candidates = linkedSetOf<String>()
        page.select(
            "iframe[src], iframe[data-src], iframe[data-lazy-src], video source[src], video[src], source[src], " +
                "[data-src], [data-url], [data-embed], [data-video], [data-iframe], " +
                "a[href*='.mp4'], a[href*='.m3u8'], a[href*='player'], a[href*='stream'], a[href*='embed'], " +
                "select option[value], .mirror a, .server a, .download a"
        ).forEach { el ->
            val raw = el.attr("src").ifBlank { el.attr("data-src") }
                .ifBlank { el.attr("data-lazy-src") }.ifBlank { el.attr("data-url") }
                .ifBlank { el.attr("data-embed") }.ifBlank { el.attr("data-video") }
                .ifBlank { el.attr("data-iframe") }.ifBlank { el.attr("value") }
                .ifBlank { el.attr("href") }.trim()
            val link = absolute(raw) ?: return@forEach
            if (link != data && link != mainUrl && !link.startsWith("$mainUrl/") &&
                (link.startsWith("http") || link.startsWith("//"))) candidates.add(link)
        }

        // Some AnimeSail episodes keep the selected player URL in inline JavaScript.
        val scripts = page.select("script").joinToString("\\n") { it.data() + "\\n" + it.html() }
        Regex("""(?i)(?:src|file|url|embed|player|video)\s*[:=]\s*["'](https?://[^"'\s<>]+)["']""")
            .findAll(scripts).forEach { match ->
                val link = match.groupValues.getOrNull(1)?.trim().orEmpty()
                if (link.isNotBlank() && link != data && !link.startsWith("$mainUrl/")) candidates.add(link)
            }
        Regex("""https?://[^"'\s<>]+(?:\.m3u8|\.mp4|/embed/|/player/)[^"'\s<>]*""", RegexOption.IGNORE_CASE)
            .findAll(page.html() + "\\n" + scripts).forEach { match ->
                val link = match.value.trim()
                if (link != data && !link.startsWith("$mainUrl/")) candidates.add(link)
            }

        var found = false
        for (link in candidates) {
            try {
                if (link.contains(".mp4", true) || link.contains(".m3u8", true)) {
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
                // Continue to the next public embed.
            }
        }
        return found
    }
}
