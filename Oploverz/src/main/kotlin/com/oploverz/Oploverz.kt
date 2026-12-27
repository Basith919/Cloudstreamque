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

    private val browserHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Referer" to "$mainUrl/"
    )

    override val mainPage = listOf(
        mainPageOf("/" to "Update Terbaru"),
        mainPageOf("/series/" to "Daftar Anime")
    ).flatten()

    private fun absolute(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        if (raw.startsWith("//")) return "https:$raw"
        return mainUrl.trimEnd('/') + "/" + raw.trimStart('/')
    }

    private suspend fun document(url: String): Document = app.get(url, headers = browserHeaders).document

    private fun properAnimeLink(raw: String): String {
        val href = absolute(raw) ?: return raw
        if (href.contains("/series/") || href.contains("/episode/")) return href
        if (href.contains("/anime/")) return href
        var slug = href.substringAfter("$mainUrl/").substringBefore("?").trim('/')
        slug = when {
            slug.contains("-episode", true) -> slug.substringBefore("-episode")
            slug.contains("-movie", true) -> slug.substringBefore("-movie")
            else -> slug
        }
        return "$mainUrl/series/$slug"
    }

    private fun cardTitle(element: Element): String =
        element.selectFirst("div.title h2, div.title, h2, .title")?.text()?.trim().orEmpty()
            .ifBlank { element.attr("title") }
            .ifBlank { element.selectFirst("img")?.attr("alt").orEmpty() }
            .ifBlank { element.text() }.trim()

    private fun cards(doc: Document): List<Element> {
        val seen = mutableSetOf<String>()
        return doc.select(
            "a[href*='/series/'], div.relat > article, .site-main.relat > article, article, .listupd article.bs"
        ).filter { card ->
            val anchor = if (card.hasAttr("href")) card else card.selectFirst("a[href*='/series/'], a[href]") ?: return@filter false
            val href = absolute(anchor.attr("href")) ?: return@filter false
            val title = cardTitle(card).ifBlank { cardTitle(anchor) }
            title.isNotBlank() && href.startsWith(mainUrl) &&
                href.contains("/series/") && !href.contains("/episode/") &&
                seen.add(properAnimeLink(href))
        }
    }

    private fun toSearchResult(card: Element): SearchResponse? {
        val anchor = if (card.hasAttr("href")) card else card.selectFirst("a[href*='/series/'], a[href]") ?: return null
        val href = absolute(anchor.attr("href")) ?: return null
        val title = cardTitle(card).ifBlank { cardTitle(anchor) }.ifBlank { return null }
        val poster = card.selectFirst("img[itemprop=image], img")?.let { img ->
            img.attr("data-src").ifBlank { img.attr("data-lazy-src") }
                .ifBlank { img.attr("data-original") }
                .ifBlank { img.attr("data-original-src") }
                .ifBlank { img.attr("data-srcset").substringBefore(",").substringBefore(" ") }
                .ifBlank { img.attr("data-lazy-srcset").substringBefore(",").substringBefore(" ") }
                .ifBlank { img.attr("srcset").substringBefore(",").substringBefore(" ") }
                .ifBlank { img.attr("data-cfsrc") }
                .ifBlank { img.attr("data-poster") }
                .ifBlank { img.attr("data-bg") }
                .ifBlank { img.attr("src") }
        }
        return newAnimeSearchResponse(title, properAnimeLink(href), TvType.Anime) {
            posterUrl = absolute(poster?.takeIf { it.isNotBlank() }
                ?: Regex("""url\(['"]?(.*?)['"]?\)""").find(card.attr("style"))?.groupValues?.getOrNull(1)
                ?: card.selectFirst("[style*=background]")?.attr("style")?.let { Regex("""url\(['"]?(.*?)['"]?\)""").find(it)?.groupValues?.getOrNull(1) }
                ?: anchor.attr("data-bg").ifBlank { anchor.attr("data-background") })
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val base = absolute(request.data) ?: return null
        val url = if (page <= 1) base else base.replace(Regex("/page/\\d+/"), "/page/$page/")
        val doc = document(url)
        val results = cards(doc).mapNotNull(::toSearchResult)
        val hasNext = doc.selectFirst("a.next, a[rel=next], .pagination a, .nav-links a") != null
        return newHomePageResponse(request.name, results, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val doc = document("$mainUrl/page/1/?s=$encoded")
        return cards(doc).mapNotNull(::toSearchResult)
    }

    private fun episodeNumber(value: String): Int? =
        Regex("""(?i)(?:episode|ep)[ /._:#-]*(\d+)""").find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("""^\s*(\d+)\s*$""").find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()

    override suspend fun load(url: String): LoadResponse? {
        val seriesUrl = properAnimeLink(url)
        val doc = document(seriesUrl)
        val title = doc.selectFirst("h1.entry-title, h1")?.text()?.replace("Subtitle Indonesia", "")?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: return null
        val poster = absolute(
            doc.selectFirst("div.thumb img, .thumb img, .infox img, meta[property=og:image]")?.let {
                if (it.tagName() == "meta") it.attr("content") else it.attr("data-src").ifBlank { it.attr("src") }
            }
        )
        val plot = doc.selectFirst(".entry-content p, .entry-content, .synopsis, .description")?.text()
        val episodeAnchors = doc.select(
            "div.lstepsiode.listeps ul li a[href], .lstepsiode ul li a[href], .listeps ul li a[href], " +
                ".eplister ul li a[href], .episodelist a[href], .episode-list a[href], " +
                "a[href*='/series/'][href*='/episode/'], a[href*='/episode/'], a[href*='-episode-']"
        )
        val episodes = episodeAnchors.mapNotNull { a ->
            val href = absolute(a.attr("href")) ?: return@mapNotNull null
            if (!href.contains("/episode/") && !href.contains("-episode-")) return@mapNotNull null
            val item = a.closest("li") ?: a
            val label = item.selectFirst(".epl-title, .epl-num, .episode, .title")?.text()?.trim().orEmpty()
                .ifBlank { a.text().trim() }
                .ifBlank { a.attr("title").trim() }
            val number = episodeNumber(label) ?: episodeNumber(href) ?: return@mapNotNull null
            newEpisode(href) {
                name = if (label.isBlank() || label == number.toString()) "Episode $number" else label
                episode = number
            }
        }.distinctBy { it.data }.sortedBy { it.episode ?: 0 }

        val genres = doc.select(".genre-info a, .genre a, .genres a, a[rel=tag]").map { it.text().trim() }
            .filter { it.isNotBlank() }.distinct()
        return newAnimeLoadResponse(title, seriesUrl, TvType.Anime) {
            posterUrl = poster
            this.plot = plot
            this.tags = genres
            if (episodes.isNotEmpty()) addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = document(data)
        val embeds = linkedSetOf<Pair<String, String>>()
        val playerElements = doc.select(
            "div#server ul li div, #server li div[data-post], .server-list li div[data-post], " +
                ".mirrorstream li div[data-post], [data-embed], [data-src], [data-id][data-nume], [data-post][data-nume]"
        )
        for ((index, item) in playerElements.withIndex()) {
            val label = item.selectFirst("span, strong")?.text()?.trim().orEmpty().ifBlank { "Server " + (index + 1) }
            val dataEmbed = item.attr("data-embed")
            val fromData = Regex("""(?i)src\s*=\s*["']([^"']+)["']""").find(dataEmbed)?.groupValues?.getOrNull(1)
            if (!fromData.isNullOrBlank()) {
                embeds.add(label to (absolute(fromData) ?: fromData))
                continue
            }
            val post = item.attr("data-post")
            val nume = item.attr("data-nume")
            val type = item.attr("data-type")
            if (post.isBlank() || nume.isBlank()) continue
            try {
                val response = app.post(
                    "$mainUrl/wp-admin/admin-ajax.php",
                    data = mapOf("action" to "player_ajax", "post" to post, "nume" to nume, "type" to type),
                    referer = data,
                    headers = mapOf("X-Requested-With" to "XMLHttpRequest", "User-Agent" to browserHeaders["User-Agent"].orEmpty())
                ).text
                val iframe = Regex("""(?i)src\s*=\s*["']([^"']+)["']""").find(response)?.groupValues?.getOrNull(1)
                if (!iframe.isNullOrBlank()) embeds.add(label to (absolute(iframe) ?: iframe))
            } catch (_: Exception) { }
        }

        doc.select("iframe[src], iframe[data-src], video source[src], video[src], source[src], " +
            "a[href*='puterin'], a[href*='/e/'], a[href*='embed'], a[href*='stream'], a[href*='.mp4'], a[href*='.m3u8'], " +
            "select option[value], .mirror a[href], .server a[href], .player a[href]").forEachIndexed { index, el ->
            val raw = el.attr("src").ifBlank { el.attr("data-src") }.ifBlank { el.attr("data-embed") }.ifBlank { el.attr("data-video") }.ifBlank { el.attr("value") }.ifBlank { el.attr("href") }.trim()
            if (raw.isNotBlank()) {
                val label = el.text().trim().ifBlank { el.attr("title").ifBlank { "Player " + (index + 1) } }
                embeds.add(label to (absolute(raw) ?: raw))
            }
        }
        doc.select("#download tr, .download tr, .download-list tr").forEach { row ->
            val quality = row.selectFirst("strong, th, .quality")?.text()?.trim().orEmpty()
            row.select("a[href]").forEach { a ->
                val href = absolute(a.attr("href")) ?: return@forEach
                embeds.add((quality.ifBlank { a.text().trim() }.ifBlank { "Download" }) to href)
            }
        }

        var found = false
        for ((label, link) in embeds) {
            try {
                if (link.contains(".m3u8", true) || link.contains(".mp4", true) || link.contains(".webm", true)) {
                    val quality = when {
                        label.contains("FULLHD", true) -> Qualities.P1080.value
                        label.contains("MP4HD", true) -> Qualities.P720.value
                        else -> Regex("""(?i)(\d{3,4})p""").find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()
                            ?: Qualities.Unknown.value
                    }
                    callback(newExtractorLink(
                        source = name,
                        name = label,
                        url = link,
                        type = if (link.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                    ) { referer = data; this.quality = quality })
                    found = true
                } else {
                    loadExtractor(link, "$mainUrl/", subtitleCallback) { extracted ->
                        callback(extracted)
                        found = true
                    }
                }
            } catch (_: Exception) { }
        }
        return found
    }
}
