package com.otakudesu

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

@CloudstreamPlugin
class OtakuDesuPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(OtakuDesuProvider())
    }
}

class OtakuDesuProvider : MainAPI() {
    override var name = "OtakuDesu"
    override var mainUrl = "https://otakudesu.host"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Anime)

    override val mainPage = listOf(
        mainPageOf("/ongoing-anime/" to "Anime On-Going"),
        mainPageOf("/complete-anime/" to "Anime Complete")
    ).flatten()

    private fun absolute(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        if (raw.startsWith("//")) return "https:$raw"
        return "${mainUrl.trimEnd('/')}/${raw.trimStart('/')}"
    }

    private suspend fun getDoc(url: String): Document =
        app.get(url, headers = mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0 Safari/537.36")).document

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
            .ifBlank { img.attr("srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { img.attr("src") }
        return absolute(raw)
    }

    private fun titleOf(element: Element): String =
        element.selectFirst("h2.jdlflm, .jdlflm, .title, .tt")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: element.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }
            ?: element.attr("title").ifBlank { element.text() }.trim()

    private fun animeCards(doc: Document): List<Element> {
        val candidates = doc.select(
            ".venz ul li, .chivsrc > li, .detpost, .listupd article, .listupd .bs"
        )
        val seen = mutableSetOf<String>()
        return candidates.filter { item ->
            val anchor = item.selectFirst("h2 a[href], .thumb a[href], a[href*='/anime/'], a[href]")
                ?: return@filter false
            val href = absolute(anchor.attr("href")) ?: return@filter false
            val title = titleOf(item)
            title.isNotBlank() && href.startsWith(mainUrl) &&
                (href.contains("/anime/") || href.contains("/")) && seen.add(href)
        }
    }

    private fun toSearchResult(item: Element): SearchResponse? {
        val anchor = item.selectFirst("h2 a[href], .thumb a[href], a[href*='/anime/'], a[href]") ?: return null
        val href = absolute(anchor.attr("href")) ?: return null
        val title = titleOf(item).ifBlank { return null }
        val poster = imageOf(item)
        return newAnimeSearchResponse(title, href, TvType.Anime) {
            posterUrl = poster
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val base = absolute(request.data) ?: return null
        val url = if (page <= 1) base else "${base.trimEnd('/')}/page/$page/"
        val doc = getDoc(url)
        val results = animeCards(doc).mapNotNull(::toSearchResult)
        val hasNext = doc.selectFirst(".pagination a.next, a.next, a[rel=next]") != null
        return newHomePageResponse(request.name, results, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val doc = getDoc("$mainUrl/?s=$encoded&post_type=anime")
        return animeCards(doc).mapNotNull(::toSearchResult)
    }

    private fun episodeNo(text: String): Int? =
        Regex("""(?i)episode\s*(\d+)""").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()

    override suspend fun load(url: String): LoadResponse? {
        val doc = getDoc(url)
        val isEpisode = url.contains("/episode/")
        val title = doc.selectFirst("h1.entry-title, h1, .entry-title")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: return null

        if (!isEpisode) {
            val poster = absolute(
                doc.selectFirst(".fotoanime img, .thumb img, .poster img, meta[property=og:image]")?.let {
                    if (it.tagName() == "meta") it.attr("content") else imageOf(it.parent() ?: it)
                }
            )
            val synopsis = doc.selectFirst(".sinopc, .entry-content, .synopsis, .desc")?.text()
            val genres = doc.select(".infozingle a, .genre a, a[rel=tag]").map { it.text().trim() }
                .filter { it.isNotBlank() }.distinct()
            val episodes = doc.select(".episodelist ul li, .episodelist li, .episode-list li, .eplister li, #episodeLists li, .episodes li").mapNotNull { item ->
                val a = item.selectFirst("a[href]") ?: return@mapNotNull null
                val href = absolute(a.attr("href")) ?: return@mapNotNull null
                val label = a.text().trim().ifBlank { item.text().trim() }
                if (!href.contains("/episode/")) return@mapNotNull null
                newEpisode(href) {
                    name = label
                    episode = episodeNo(label) ?: episodeNo(href)
                }
            }.distinctBy { it.data }.sortedBy { it.episode ?: 0 }

            return newAnimeLoadResponse(title, url, TvType.Anime) {
                posterUrl = poster
                this.plot = synopsis
                this.tags = genres
                if (episodes.isNotEmpty()) addEpisodes(DubStatus.Subbed, episodes)
            }
        }

        val parent = doc.selectFirst("a[href*='/anime/'], a[href*='/anime-detail/']")
        val animeTitle = parent?.text()?.trim()
            ?: title.replace(Regex("""(?i)\s*episode\s*\d+.*$"""), "").trim()
        val poster = absolute(doc.selectFirst("meta[property=og:image]")?.attr("content"))
        val ep = newEpisode(url) {
            name = title
            episode = episodeNo(title) ?: episodeNo(url)
        }
        return newAnimeLoadResponse(animeTitle.ifBlank { title }, url, TvType.Anime) {
            posterUrl = poster
            addEpisodes(DubStatus.Subbed, listOf(ep))
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = getDoc(data)
        val candidates = linkedSetOf<Pair<String, String>>()
        val actionValues = Regex("""action\s*:\s*["']([^"']+)["']""")
            .findAll(doc.select("script").joinToString("\n") { it.data() + it.html() })
            .map { it.groupValues[1] }.distinct().toList()
        val actions = (actionValues + listOf(
            "aa1208d27f29ca340c92c66d1926f13f",
            "2a3505c93b0035d3f455df82bf976b84",
            "player_ajax", "get_player", "load_player"
        )).distinct()

        var nonce = doc.selectFirst("input#nonce, input[name=nonce], #nonce")?.attr("value").orEmpty()
        if (nonce.isBlank()) {
            nonce = Regex("""(?i)nonce["'\s:=]+([a-f0-9]{8,})""").find(doc.html())?.groupValues?.getOrNull(1).orEmpty()
        }
        if (nonce.isBlank() && actions.isNotEmpty()) {
            try {
                val response = app.post(
                    "$mainUrl/wp-admin/admin-ajax.php",
                    data = mapOf("action" to actions.first()),
                    referer = data,
                    headers = mapOf("X-Requested-With" to "XMLHttpRequest")
                ).text
                nonce = Regex("""(?i)["']?nonce["']?\s*[:=]\s*["']?([a-zA-Z0-9_-]+)""")
                    .find(response)?.groupValues?.getOrNull(1).orEmpty()
                if (nonce.isBlank()) nonce = response.substringAfter(":").trim().trim('"')
            } catch (_: Exception) { }
        }

        fun extractEmbed(rawValue: String): String? {
            var value = rawValue.trim().removeSurrounding("\"")
            repeat(3) {
                if (value.isBlank()) return null
                val fragment = org.jsoup.Jsoup.parseBodyFragment(value, data)
                val iframe = fragment.selectFirst("iframe[src], iframe[data-src], video source[src], source[src]")
                    ?.let { it.attr("src").ifBlank { it.attr("data-src") } }
                if (!iframe.isNullOrBlank()) return absolute(iframe)
                val src = Regex("""(?i)(?:src|file|url)\s*[:=]\s*["'](https?:[^"']+)["']""")
                    .find(value)?.groupValues?.getOrNull(1)
                if (!src.isNullOrBlank()) return src
                val direct = Regex("""https?://[^\s"'<>]+""").find(value)?.value
                if (!direct.isNullOrBlank() && (direct.contains(".mp4", true) || direct.contains(".m3u8", true) ||
                        direct.contains("embed", true) || direct.contains("player", true))) return direct
                val decoded = runCatching {
                    if (value.matches(Regex("""[A-Za-z0-9+/=_-]{20,}"""))) {
                        String(android.util.Base64.decode(value, android.util.Base64.DEFAULT)).trim()
                    } else ""
                }.getOrDefault("")
                if (decoded.isBlank() || decoded == value) return null
                value = decoded
            }
            return null
        }

        // Public embeds and direct sources first.
        doc.select(
            "#pembed iframe, #lightsVideo iframe, #embed_holder iframe, .player-embed iframe, " +
                "iframe[src], iframe[data-src], video source[src], video[src], source[src], " +
                "a[href*='puterin'], a[href*='/e/'], a[href*='embed'], a[href*='stream'], " +
                "a[href*='player'], a[href*='.mp4'], a[href*='.m3u8'], select option[value]"
        ).forEachIndexed { index, el ->
            val raw = el.attr("src").ifBlank { el.attr("data-src") }.ifBlank { el.attr("href") }.ifBlank { el.attr("value") }.trim()
            if (raw.isNotBlank()) candidates.add(("Player " + (index + 1)) to (absolute(raw) ?: raw))
        }

        val mirrorElements = doc.select(
            ".mirrorstream li a, ul.mirrorstream li a, #server ul li, #server a, .server ul li, .server a, " +
                "ul.mirror li a, .mirror li a, .m-servers a, .server-list a, " +
                "[data-content], [data-id][data-nume], [data-src], [data-embed], " +
                "li[data-content] a, .call-ajax a, .download-eps a"
        )
        for ((index, element) in mirrorElements.withIndex()) {
            val content = element.attr("data-content").ifBlank { element.attr("data-src") }
                .ifBlank { element.attr("data-embed") }.ifBlank { element.attr("data-id") }
                .ifBlank { element.attr("href") }
                .ifBlank { element.closest("[data-content]")?.attr("data-content").orEmpty() }
                .ifBlank { element.closest("[data-src]")?.attr("data-src").orEmpty() }
                .ifBlank { element.closest("[data-id]")?.attr("data-id").orEmpty() }.trim()
            if (content.isBlank()) continue
            val label = element.text().trim().ifBlank { element.attr("title") }.ifBlank { "Server " + (index + 1) }
            val readyEmbed = extractEmbed(content)
            if (!readyEmbed.isNullOrBlank()) {
                candidates.add(label to readyEmbed)
                continue
            }
            val decoded = runCatching {
                String(android.util.Base64.decode(content, android.util.Base64.DEFAULT)).trim()
            }.getOrDefault(content)
            val id = Regex("""["']?id["']?\s*[:=]\s*["']?([^,"'}\s]+)""").find(decoded)?.groupValues?.getOrNull(1)
                ?: element.attr("data-post").ifBlank { content }
            val iValue = Regex("""["']?i["']?\s*[:=]\s*["']?([^,"'}\s]+)""").find(decoded)?.groupValues?.getOrNull(1)
                ?: element.attr("data-nume")
            val qValue = Regex("""["']?q["']?\s*[:=]\s*["']?([^,"'}\s]+)""").find(decoded)?.groupValues?.getOrNull(1)
                ?: element.attr("data-type")

            for (action in actions) {
                try {
                    val payloads = mutableListOf<Map<String, String>>()
                    payloads.add(mapOf("action" to action, "id" to id, "content" to content, "nonce" to nonce))
                    if (iValue.isNotBlank() && qValue.isNotBlank()) {
                        payloads.add(mapOf("action" to action, "id" to id, "i" to iValue, "q" to qValue, "nonce" to nonce))
                    }
                    for (payload in payloads) {
                        val response = app.post(
                            "$mainUrl/wp-admin/admin-ajax.php",
                            data = payload.filterValues { it.isNotBlank() },
                            referer = data,
                            headers = mapOf("X-Requested-With" to "XMLHttpRequest")
                        ).text
                        val embed = extractEmbed(response)
                        if (!embed.isNullOrBlank()) {
                            candidates.add(label to embed)
                            break
                        }
                    }
                    if (candidates.any { it.first == label }) break
                } catch (_: Exception) { }
            }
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
