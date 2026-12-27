package com.anichin

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

/**
 * Anichin public catalogue provider.
 * Parses public donghua catalogue and episode metadata only.
 * Video-host extraction is intentionally not implemented.
 */
@CloudstreamPlugin
class AnichinPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(AnichinProvider())
    }
}

class AnichinProvider : MainAPI() {
    override var name = "Anichin"
    override var mainUrl = "https://anichin.moe"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = false
    override val supportedTypes = setOf(TvType.Anime)

    override val mainPage = listOf(
        mainPageOf("/" to "Beranda / Episode Terbaru"),
        mainPageOf("/anime/?order=update" to "Donghua Terbaru"),
        mainPageOf("/anime/" to "Daftar Donghua"),
        mainPageOf("/anime/list-mode/" to "Daftar Donghua (List)"),
        mainPageOf("/?order=update&status=&type=Movie" to "Film Donghua"),
        mainPageOf("/page/2/" to "Episode Sebelumnya")
    ).flatten()

    private fun absolute(value: String?): String? {
        if (value.isNullOrBlank()) return null
        if (value.startsWith("http://") || value.startsWith("https://")) return value
        if (value.startsWith("//")) return "https:$value"
        return "$mainUrl/${value.trimStart('/')}"
    }

    private val browserHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Chrome/137.0.0.0 Mobile Safari/537.36",
        "Referer" to "$mainUrl/"
    )
    private suspend fun document(url: String): Document = app.get(url, headers = browserHeaders).document

    private fun posterOf(element: Element): String? {
        val image = element.selectFirst("img")
        val raw = image?.attr("data-src").orEmpty()
            .ifBlank { image?.attr("data-lazy-src").orEmpty() }
            .ifBlank { image?.attr("data-original").orEmpty() }
            .ifBlank { image?.attr("data-original-src").orEmpty() }
            .ifBlank { image?.attr("data-srcset")?.substringBefore(",")?.substringBefore(" ").orEmpty() }
            .ifBlank { image?.attr("data-lazy-srcset")?.substringBefore(",")?.substringBefore(" ").orEmpty() }
            .ifBlank { image?.attr("srcset")?.substringBefore(",")?.substringBefore(" ").orEmpty() }
            .ifBlank { image?.attr("data-cfsrc").orEmpty() }
            .ifBlank { image?.attr("data-bg").orEmpty() }
            .ifBlank { image?.attr("data-background").orEmpty() }
            .ifBlank { image?.attr("data-poster").orEmpty() }
            .ifBlank { image?.attr("data-lazyload").orEmpty() }
            .ifBlank { image?.attr("src").orEmpty() }
            .ifBlank { element.attr("data-bg") }
            .ifBlank { element.attr("data-background") }
            .ifBlank { Regex("""url\(['"]?(.*?)['"]?\)""").find(element.attr("style"))?.groupValues?.getOrNull(1).orEmpty() }
        return absolute(raw)
    }

    private fun catalogueCards(doc: Document): List<Element> {
        val candidates = doc.select(
            ".releases.latesthome + .listupd article.bs, .listupd.normal article.bs, .listupd article.bs, " +
                "article.bs, a[href]:has(img), .listupd .bsx a, .listupd .bs a, .list-mode a, .bsx a, .bs a, article a, .anime-card a"
        )

        val seen = mutableSetOf<String>()
        return candidates.filter { item ->
            val anchor = if (item.hasAttr("href")) item else item.selectFirst(".bsx > a[href], a[href]") ?: return@filter false
            val href = absolute(anchor.attr("href")) ?: return@filter false
            val title = item.selectFirst(".tt h2, .tt")?.text()?.trim().orEmpty()
                .ifBlank { anchor.attr("title") }
                .ifBlank { item.attr("title") }
                .ifBlank { item.selectFirst("img")?.attr("alt").orEmpty() }
                .ifBlank { item.text() }
                .trim()
            val sameHost = href.startsWith(mainUrl)
            val looksLikeEpisode = href.contains("episode", ignoreCase = true)
            title.isNotBlank() && sameHost && !looksLikeEpisode && seen.add(href)
        }
    }

    private fun toSearchResult(element: Element): SearchResponse? {
        val anchor = if (element.hasAttr("href")) element else element.selectFirst(".bsx > a[href], a[href]") ?: return null
        val href = absolute(anchor.attr("href")) ?: return null
        val title = element.selectFirst(".tt h2, .tt")?.text()?.trim().orEmpty()
            .ifBlank { anchor.attr("title") }
            .ifBlank { element.attr("title") }
            .ifBlank { element.selectFirst("img")?.attr("alt").orEmpty() }
            .ifBlank { element.text() }
            .trim()
        if (title.isBlank()) return null

        return newAnimeSearchResponse(title, href, TvType.Anime) {
            posterUrl = posterOf(element) ?: posterOf(anchor)
            posterHeaders = browserHeaders
        }
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse? {
        val base = absolute(request.data) ?: return null
        val url = if (page <= 1) base else {
            if (base.contains("?")) {
                val separator = if (base.endsWith("?") || base.endsWith("&")) "" else "&"
                "$base${separator}paged=$page"
            } else {
                "${base.trimEnd('/')}/page/$page/"
            }
        }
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
        val title = doc.selectFirst("h1.entry-title, h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?: return null

        val poster = absolute(
            doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?: doc.selectFirst(".thumb img, .bigcover img, .infox img")?.let(::posterOf)
        )
        val plot = doc.selectFirst(
            ".entry-content p, .desc, .synp, .synopsis, meta[name=description]"
        )?.let {
            if (it.tagName() == "meta") it.attr("content") else it.text()
        }

        val episodeLinks = doc.select(
            ".eplister ul li a[href], .eplister li a[href], .episodelist ul li a[href], " +
                ".episodelist li a[href], .episode-list a[href], .eplist a[href], " +
                "#episode_related a[href], .episodes a[href], a[href*='-episode-'], a[href*='/episode/']"
        ).mapNotNull { anchor ->
            val episodeUrl = absolute(anchor.attr("href")) ?: return@mapNotNull null
            if (!episodeUrl.startsWith(mainUrl) || episodeUrl == url) return@mapNotNull null
            val item = anchor.closest("li") ?: anchor
            val episodeTitle = item.selectFirst(".epl-title, .ep-title, .title")?.text()?.trim().orEmpty()
                .ifBlank { anchor.attr("title").trim() }
                .ifBlank { anchor.text().trim() }
            val numberText = item.selectFirst(".epl-num, .ep-num, .num")?.text().orEmpty()
                .ifBlank { episodeTitle }
            val number = Regex(
                """(?i)(?:episode|eps?|ep)[ ._:#-]*(\d+(?:\.\d+)?)"""
            ).find("$numberText $episodeUrl")?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.toInt()
                ?: return@mapNotNull null
            val displayName = episodeTitle.ifBlank { "Episode $number" }
            newEpisode(episodeUrl) {
                name = displayName
                episode = number
            }
        }.distinctBy { it.data }.sortedBy { it.episode ?: 0 }

        return newAnimeLoadResponse(title, url, TvType.Anime) {
            posterUrl = poster
            this.plot = plot
            this.posterHeaders = browserHeaders
            if (episodeLinks.isNotEmpty()) {
                addEpisodes(DubStatus.Subbed, episodeLinks)
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = app.get(data, referer = mainUrl).document
        val candidates = linkedSetOf<String>()

        fun collectPlayerMarkup(markup: String) {
            val fragment = org.jsoup.Jsoup.parse(markup, data)
            fragment.select("iframe[src], iframe[data-src], video source[src], video[src], source[src], " +
                "[data-src], [data-url], [data-embed], [data-link], a[href*='puterin'], a[href*='/e/'], " +
                "a[href*='embed'], a[href*='stream'], a[href*='player'], a[href*='.mp4'], a[href*='.m3u8']").forEach { player ->
                val raw = player.attr("src")
                    .ifBlank { player.attr("data-src") }
                    .ifBlank { player.attr("data-url") }
                    .ifBlank { player.attr("data-embed") }
                    .ifBlank { player.attr("data-link") }.ifBlank { player.attr("href") }.ifBlank { player.attr("value") }.trim()
                when {
                    raw.startsWith("//") -> candidates.add("https:$raw")
                    raw.startsWith("http://") || raw.startsWith("https://") -> candidates.add(raw)
                }
            }
            Regex("""https?://[^\\s"'<>\\\\]+""").findAll(markup).forEach { match ->
                val value = match.value.trimEnd(')', ',', ';')
                if (value.contains("embed", true) || value.contains("video", true) ||
                    value.contains("dailymotion", true) || value.contains("ok.ru", true) ||
                    value.contains("rumble", true) || value.contains("stream", true)) {
                    candidates.add(value)
                }
            }
        }

        collectPlayerMarkup(doc.html())
        doc.select("#embed_holder iframe[src], .player-embed iframe[src], #pembed iframe[src], " +
            "#playeroptions iframe[src], .video-content iframe[src]").forEach { iframe ->
            val src = iframe.attr("src").trim()
            if (src.startsWith("http")) candidates.add(src) else if (src.startsWith("//")) candidates.add("https:$src")
        }

        // Doodstream-style WordPress player tabs are loaded dynamically through
        // admin-ajax.php; parse each tab's data-nume and request its embed markup.
        val postId = Regex("""postid-(\d+)""").find(doc.body().className())?.groupValues?.getOrNull(1)
            ?: doc.selectFirst("input[name=post_id], input[name=post]")?.let {
                it.attr("value").ifBlank { it.attr("data-id") }
            }
            ?: doc.selectFirst("#playeroptionsul li[data-post]")?.attr("data-post")
        val playerTabs = doc.select("#playeroptionsul li[data-nume], #playeroptionsul li[data-id], " +
            ".player-options li[data-nume], .video-options li[data-nume], li[data-nume][data-type]")
        if (postId != null && playerTabs.isNotEmpty()) {
            for (tab in playerTabs) {
                val nume = tab.attr("data-nume").ifBlank { tab.attr("data-id") }
                val type = tab.attr("data-type").ifBlank { "movie" }
                if (nume.isBlank()) continue
                try {
                    val ajax = app.post(
                        "$mainUrl/wp-admin/admin-ajax.php",
                        data = mapOf(
                            "action" to "doo_player_ajax",
                            "post" to postId,
                            "nume" to nume,
                            "type" to type
                        ),
                        headers = browserHeaders + mapOf(
                            "X-Requested-With" to "XMLHttpRequest",
                            "Origin" to mainUrl
                        )
                    )
                    collectPlayerMarkup(ajax.text)
                } catch (_: Exception) {
                    // One unavailable mirror must not block the remaining servers.
                }
            }
        }
        doc.select("select.mirror option, .mobius select option, select[name*=mirror] option, select[name*=server] option").forEach { option ->
            val encoded = option.attr("value").trim()
            if (encoded.isBlank()) return@forEach
            try {
                val decoded = String(android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)).trim()
                val fragment = org.jsoup.Jsoup.parseBodyFragment(decoded, data)
                val iframe = fragment.selectFirst("iframe[src]")?.attr("src")
                val url = iframe ?: Regex("""https?://[^\s"'<>]+""").find(decoded)?.value
                if (!url.isNullOrBlank()) candidates.add(if (url.startsWith("//")) "https:$url" else url)
            } catch (_: Exception) { }
        }

        doc.select(".soraurlx a[href], #download a[href], .download a[href], a[href*='.mp4'], a[href*='.m3u8']").forEach { anchor ->
            val raw = anchor.attr("href").trim()
            if (raw.isNotBlank()) candidates.add(absolute(raw) ?: raw)
        }

        doc.select("[data-content]").forEach { payload ->
            val encoded = payload.attr("data-content")
            val html = runCatching { String(android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)) }.getOrDefault(encoded)
            val fragment = org.jsoup.Jsoup.parseBodyFragment(html, data)
            fragment.select("iframe[src], iframe[data-src], video source[src], source[src], [data-src], [data-url]").forEach { player ->
                val raw = player.attr("src").ifBlank { player.attr("data-src") }.ifBlank { player.attr("data-url") }
                if (raw.startsWith("http")) candidates.add(raw) else if (raw.startsWith("//")) candidates.add("https:$raw")
            }
        }

        doc.select("iframe[src], iframe[data-src], video source[src], video[src], " +
            "[data-src], [data-url], [data-embed], [data-link], [data-content], " +
            "a[href*='puterin'], a[href*='/e/'], a[href*='embed'], a[href*='stream'], a[href*='player'], " +
            "a[href*='.mp4'], a[href*='.m3u8'], select option[value]").forEach { element ->
            val raw = element.attr("src")
                .ifBlank { element.attr("data-src") }
                .ifBlank { element.attr("href") }
                .ifBlank { element.attr("data-url") }
                .ifBlank { element.attr("data-embed") }
                .ifBlank { element.attr("data-link") }
                .ifBlank { element.attr("value") }
                .trim()
            if (raw.isBlank()) return@forEach
            val resolved = when {
                raw.startsWith("//") -> "https:$raw"
                raw.startsWith("/") -> mainUrl.trimEnd('/') + raw
                raw.startsWith("http://") || raw.startsWith("https://") -> raw
                else -> return@forEach
            }
            if (resolved != data && !resolved.startsWith(mainUrl)) candidates.add(resolved)
        }

        doc.select("a[href]").forEach { anchor ->
            val label = anchor.text().trim()
            val href = absolute(anchor.attr("href")) ?: return@forEach
            if (Regex("""(?i)(server|player|stream|mirror|play|video|720p|1080p|360p|480p)""").containsMatchIn(label) &&
                !href.startsWith(mainUrl)) candidates.add(href)
        }

        var found = false
        for (url in candidates) {
            try {
                loadExtractor(url, data, subtitleCallback) { extracted ->
                    callback(extracted)
                    found = true
                }
            } catch (_: Exception) {
                // Continue with other publicly embedded players if one host is unavailable.
            }
        }
        return found;
    }
}
