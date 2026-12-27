package com.samehadaku

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

/**
 * Samehadaku.casa public catalogue provider.
 * Parses public catalogue and episode metadata only.
 */
@CloudstreamPlugin
class SamehadakuPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(SamehadakuProvider())
    }
}

class SamehadakuProvider : MainAPI() {
    override var name = "Samehadaku"
    override var mainUrl = "https://samehadaku.casa"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = false
    override val supportedTypes = setOf(TvType.Anime)

    override val mainPage = listOf(
        mainPageOf("/" to "Episode Terbaru"),
        mainPageOf("/anime-terbaru/" to "Anime Terbaru")
    ).flatten()

    private fun absolute(value: String?): String? {
        if (value.isNullOrBlank()) return null
        if (value.startsWith("https://") || value.startsWith("http://")) return value
        if (value.startsWith("//")) return "https:$value"
        return "$mainUrl/${value.trimStart('/')}"
    }

    private suspend fun document(url: String): Document = app.get(url).document

    private fun imageUrl(element: Element): String? {
        val image = element.selectFirst("img") ?: return null
        val raw = image.attr("data-src")
            .ifBlank { image.attr("data-lazy-src") }
            .ifBlank { image.attr("data-original") }
            .ifBlank { image.attr("data-original") }
            .ifBlank { image.attr("data-original-src") }
            .ifBlank { image.attr("data-lazy-srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { image.attr("data-srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { image.attr("srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { image.attr("src") }
        return absolute(raw)
    }

    private fun isSamehadakuUrl(url: String): Boolean =
        url.startsWith(mainUrl, ignoreCase = true) || url.startsWith("https://samehadaku.fit", ignoreCase = true)

    private fun isEpisodeUrl(url: String): Boolean =
        url.contains("episode", ignoreCase = true) ||
            url.contains("-eps-", ignoreCase = true)

    private fun catalogueCards(doc: Document): List<Element> {
        val candidates = doc.select(
            "a[href]:has(img), .animepost a, .animposx a, .listupd a, " +
                ".latest-release a, .postbody a, article a, .item a, .bsx a, .bs a"
        )

        val seen = mutableSetOf<String>()
        return candidates.filter { anchor ->
            val href = absolute(anchor.attr("href")) ?: return@filter false
            val title = anchor.attr("title")
                .ifBlank { anchor.selectFirst("img")?.attr("alt").orEmpty() }
                .ifBlank { anchor.text() }
                .trim()
            title.isNotBlank() && isSamehadakuUrl(href) &&
                !isEpisodeUrl(href) && seen.add(href)
        }
    }

    private fun toSearchResult(element: Element): SearchResponse? {
        val href = absolute(element.attr("href")) ?: return null
        val title = element.attr("title")
            .ifBlank { element.selectFirst("img")?.attr("alt").orEmpty() }
            .ifBlank { element.text() }
            .trim()
        if (title.isBlank()) return null

        return newAnimeSearchResponse(title, href, TvType.Anime) {
            posterUrl = imageUrl(element)
        }
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse? {
        val base = absolute(request.data) ?: return null
        val url = if (page <= 1) base else "${base.trimEnd('/')}/page/$page/"
        val doc = document(url)
        val results = catalogueCards(doc).mapNotNull(::toSearchResult)
        val hasNext = doc.selectFirst(
            "a.next, a[rel=next], .pagination a.next, .nav-links a.next"
        ) != null
        return newHomePageResponse(request.name, results, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val doc = document("$mainUrl/?s=$encoded")
        return catalogueCards(doc).mapNotNull(::toSearchResult)
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = document(url)
        val title = doc.selectFirst(
            "h1.entry-title, h1.post-title, .entry-title, h1"
        )?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?: return null

        val poster = absolute(
            doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?: doc.selectFirst(".thumb img, .animepost img, .infox img")?.let(::imageUrl)
        )
        val plot = doc.selectFirst(
            ".entry-content p, .desc, .synopsis, .entry-content, meta[name=description]"
        )?.let { if (it.tagName() == "meta") it.attr("content") else it.text() }

        val episodes = doc.select(
            ".episodelist a, .eplister a, .episode-list a, " +
                ".list-episode a, a[href*='episode']"
        ).mapNotNull { anchor ->
            val episodeUrl = absolute(anchor.attr("href")) ?: return@mapNotNull null
            if (!isSamehadakuUrl(episodeUrl)) return@mapNotNull null
            val episodeTitle = anchor.text().trim()
                .ifBlank { anchor.attr("title").trim() }
            if (episodeTitle.isBlank()) return@mapNotNull null

            val number = Regex(
                """(?i)(?:episode|eps?)[ ._:#-]*(\d+(?:\.\d+)?)"""
            ).find(episodeTitle)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.toInt()

            newEpisode(episodeUrl) {
                name = episodeTitle
                episode = number
            }
        }.distinctBy { it.data }

        return newAnimeLoadResponse(title, url, TvType.Anime) {
            posterUrl = poster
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
        val doc = app.get(data, referer = mainUrl).document
        val candidates = linkedSetOf<Pair<String, String>>()
        val origin = data.substringBefore("://") + "://" + data.substringAfter("://").substringBefore("/")

        // Samehadaku's player tabs are AJAX descriptors, not iframe URLs.
        val playerItems = doc.select("#server > ul > li > div, #server li div[data-post], .server-list li div[data-post]")
        for (item in playerItems) {
            try {
                val response = app.post(
                    "$origin/wp-admin/admin-ajax.php",
                    data = mapOf(
                        "action" to "player_ajax",
                        "post" to item.attr("data-post"),
                        "nume" to item.attr("data-nume"),
                        "type" to item.attr("data-type")
                    ),
                    referer = data,
                    headers = mapOf("X-Requested-With" to "XMLHttpRequest")
                ).text
                val embed = Regex("""(?i)src\s*=\s*["']([^"']+)["']""")
                    .find(response)?.groupValues?.getOrNull(1)
                if (!embed.isNullOrBlank()) {
                    val label = item.selectFirst("span")?.text()?.trim().orEmpty().ifBlank { "Server" }
                    val resolved = when {
                        embed.startsWith("//") -> "https:$embed"
                        embed.startsWith("/") -> "$origin$embed"
                        else -> embed
                    }
                    candidates.add(label to resolved)
                }
            } catch (_: Exception) { }
        }

        // Fallback for older pages that still expose direct iframe/player links.
        doc.select("iframe[src], iframe[data-src], video source[src], a[href]").forEach { el ->
            val raw = el.attr("src").ifBlank { el.attr("data-src") }.ifBlank { el.attr("href") }.trim()
            if (raw.isBlank()) return@forEach
            val resolved = when {
                raw.startsWith("//") -> "https:$raw"
                raw.startsWith("/") -> "$origin$raw"
                raw.startsWith("http://") || raw.startsWith("https://") -> raw
                else -> return@forEach
            }
            if (!resolved.startsWith(origin)) candidates.add("Player" to resolved)
        }

        var found = false
        for ((label, link) in candidates) {
            try {
                if (link.contains(".m3u8", true) || link.contains(".mp4", true) || link.contains(".webm", true)) {
                    callback(newExtractorLink(
                        source = name,
                        name = label,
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
            } catch (_: Exception) { }
        }
        return found
    }
}
