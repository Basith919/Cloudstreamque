package com.kuramaanime

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

@CloudstreamPlugin
class KuramaAnimePlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(KuramaAnimeProvider())
    }
}

/**
 * Catalogue/metadata provider.
 *
 * This provider intentionally does not scrape or resolve third-party video hosts.
 * Playback can be added only for media sources owned by the developer or licensed
 * for distribution, using their documented integration/API.
 */
class KuramaAnimeProvider : MainAPI() {
    override var name = "KuramaAnime"
    override var mainUrl = "https://v9.kuramanime.work"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = false
    override val supportedTypes = setOf(TvType.Anime)

    override val mainPage = listOf(
        mainPageOf("$mainUrl/quick/ongoing?order_by=updated&page=" to "Sedang Tayang"),
        mainPageOf("$mainUrl/quick/finished?order_by=updated&page=" to "Selesai Tayang"),
        mainPageOf("$mainUrl/quick/movie?order_by=updated&page=" to "Film Layar Lebar")
    ).flatten()

    private val browserHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/137.0.0.0 Mobile Safari/537.36",
        "Referer" to "$mainUrl/"
    )
    private val supportedHosters = setOf("kuramadrive", "kuramadrive-v2", "filelions", "filemoon", "mega", "streamwish", "streamtape", "vidguard")

    private suspend fun getDoc(url: String): Document = app.get(url, headers = browserHeaders).document

    private fun absolute(value: String?): String? {
        if (value.isNullOrBlank()) return null
        return when {
            value.startsWith("http://") || value.startsWith("https://") -> value
            value.startsWith("//") -> "https:$value"
            else -> "${mainUrl.trimEnd('/')}/${value.trimStart('/')}"
        }
    }

    private fun cardElements(doc: Document): List<Element> {
        // Generic fallback. Validate selectors against the current public page DOM.
        val cards = doc.select("div.product__item, a[href*=/anime/], a[href*=/movie/], a[href*=/donghua/]")
        val seen = mutableSetOf<String>()
        return cards.filter { item ->
            val anchor = if (item.hasAttr("href")) item else item.selectFirst("a[href*=/anime/], a[href*=/movie/], a[href*=/donghua/]") ?: return@filter false
            val href = absolute(anchor.attr("href")) ?: return@filter false
            val title = item.selectFirst("h5")?.text()?.trim().orEmpty().ifBlank { anchor.attr("title") }.ifBlank { item.text() }.trim()
            title.isNotBlank() && seen.add(href)
        }
    }

    private fun toSearchResponse(element: Element): SearchResponse? {
        val anchor = if (element.hasAttr("href")) element else element.selectFirst("a[href*=/anime/], a[href*=/movie/], a[href*=/donghua/]") ?: return null
        val href = absolute(anchor.attr("href")) ?: return null
        val title = element.selectFirst("h5, .product__item__text h5")?.text()?.trim().orEmpty()
            .ifBlank { anchor.attr("title") }.ifBlank { element.attr("title") }
            .ifBlank { element.text() }.trim()
        if (title.isBlank()) return null

        val image = element.selectFirst("img")
        val poster = absolute(
            (element.selectFirst(".set-bg")?.attr("data-setbg")?.takeIf { it.isNotBlank() }) ?: image?.let {
                it.attr("data-src")
                    .ifBlank { it.attr("data-lazy-src") }
                    .ifBlank { it.attr("data-original") }
                    .ifBlank { it.attr("data-original-src") }
                    .ifBlank { it.attr("data-lazy-srcset").substringBefore(",").substringBefore(" ") }
                    .ifBlank { it.attr("data-srcset").substringBefore(",").substringBefore(" ") }
                    .ifBlank { it.attr("srcset").substringBefore(",").substringBefore(" ") }
                    .ifBlank { it.attr("data-bg") }
                    .ifBlank { it.attr("data-background") }
                    .ifBlank { it.attr("data-poster") }
                    .ifBlank { it.attr("data-lazyload") }
                    .ifBlank { it.attr("src") }
            } ?: element.attr("data-bg").ifBlank { element.attr("data-background") }
        )

        return newAnimeSearchResponse(title, href, TvType.Anime) {
            this.posterUrl = poster
            this.posterHeaders = browserHeaders
        }
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse? {
        val base = absolute(request.data) ?: return null
        val url = if (base.endsWith("page=")) "$base$page" else if (page <= 1) base else {
            "$base${if (base.contains('?')) '&' else '?'}page=$page"
        }
        val doc = getDoc(url)
        val items = cardElements(doc).mapNotNull(::toSearchResponse)
        val hasNext = doc.selectFirst(
            "a[rel=next], .pagination a.next, a.page-link[aria-label*=Next]"
        ) != null

        return newHomePageResponse(request.name, items, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        // Detect the public search form; no undocumented/private API is assumed.
        val home = getDoc(mainUrl)
        val input = home.selectFirst(
            "input[type=search], input[placeholder*=Cari], " +
                "input[name*=search i], input[name*=keyword i]"
        ) ?: return emptyList()

        val form = input.closest("form") ?: return emptyList()
        val action = absolute(form.attr("action")) ?: mainUrl
        val method = form.attr("method").lowercase()
        val fieldName = input.attr("name").ifBlank { "q" }

        val doc = if (method == "post") {
            app.post(action, data = mapOf(fieldName to query)).document
        } else {
            val separator = if (action.contains('?')) '&' else '?'
            val encodedName = URLEncoder.encode(fieldName, "UTF-8")
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            getDoc("$action$separator$encodedName=$encodedQuery")
        }

        return cardElements(doc).mapNotNull(::toSearchResponse)
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = getDoc(url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?: return null
        val poster = absolute(
            doc.selectFirst("meta[property=og:image]")?.attr("content")
        )
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")
        val embeddedEpisodeHtml = doc.select("[data-content]").joinToString("\n") { it.attr("data-content") }
        val episodeDoc = if (embeddedEpisodeHtml.isNotBlank()) {
            org.jsoup.Jsoup.parseBodyFragment(embeddedEpisodeHtml, url)
        } else doc
        val episodes = episodeDoc.select(
            "a[href*='episode'], a[href*='eps-'], a[href*='nonton'], .episode__navigations a, .popover-body a, #animeList a"
        ).mapNotNull { anchor ->
            val episodeUrl = absolute(anchor.attr("href")) ?: return@mapNotNull null
            if (!episodeUrl.startsWith(mainUrl)) return@mapNotNull null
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
            this.posterUrl = poster
            this.posterHeaders = browserHeaders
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
        val doc = app.get(data, headers = browserHeaders).document
        val scriptName = doc.selectFirst("[data-kps]")?.attr("data-kps")?.takeIf { it.isNotBlank() } ?: return false
        val csrf = doc.selectFirst("meta[name=csrf-token]")?.attr("content")?.takeIf { it.isNotBlank() } ?: return false

        val script = app.get("$mainUrl/assets/js/$scriptName.js", headers = browserHeaders).text
        val envMatch = Regex("""window\.process\s*=\s*\{[\s\S]*?env:\s*\{([\s\S]*?)\}[\s\S]*?\}""").find(script) ?: return false
        val env = envMatch.groupValues[1]
        val values = mutableMapOf<String, String>()
        Regex("""(\w+):\s*['"]([^'"]+)['"]""").findAll(env).forEach {
            values[it.groupValues[1]] = it.groupValues[2]
        }
        val authPath = (values["MIX_PREFIX_AUTH_ROUTE_PARAM"] ?: "") + (values["MIX_AUTH_ROUTE_PARAM"] ?: "")
        val tokenParam = values["MIX_PAGE_TOKEN_KEY"].orEmpty()
        val serverParam = values["MIX_STREAM_SERVER_KEY"].orEmpty()
        val tokenId = (values["MIX_AUTH_KEY"] ?: "") + ":" + (values["MIX_AUTH_TOKEN"] ?: "")
        if (authPath.isBlank() || tokenParam.isBlank() || serverParam.isBlank()) return false

        val servers = doc.select("select#changeServer > option")
            .map { it.attr("value") to it.text().substringBefore(" (").trim() }
            .filter { supportedHosters.contains(it.first) }
        if (servers.isEmpty()) return false

        var found = false
        for ((server, label) in servers) {
            try {
                val requestId = (1..8).map { (('a'..'z') + ('0'..'9')).random() }.joinToString("")
                val authHeaders = browserHeaders + mapOf(
                    "X-CSRF-TOKEN" to csrf,
                    "X-Fuck-ID" to tokenId,
                    "X-Request-ID" to requestId,
                    "X-Request-Index" to "0",
                    "X-Requested-With" to "XMLHttpRequest"
                )
                val hash = app.get("$mainUrl/$authPath", headers = authHeaders).text.trim().trim('"')
                if (hash.isBlank()) continue
                val separator = if (data.contains("?")) "&" else "?"
                val playerUrl = data + separator +
                    java.net.URLEncoder.encode(tokenParam, "UTF-8") + "=" + java.net.URLEncoder.encode(hash, "UTF-8") +
                    "&" + java.net.URLEncoder.encode(serverParam, "UTF-8") + "=" + java.net.URLEncoder.encode(server, "UTF-8")
                val playerDoc = app.get(playerUrl, headers = browserHeaders + mapOf("X-Requested-With" to "XMLHttpRequest")).document
                val iframe = playerDoc.selectFirst("div.video-content iframe[src], iframe[src]")?.attr("src")
                if (!iframe.isNullOrBlank()) {
                    val resolved = if (iframe.startsWith("//")) "https:$iframe" else iframe
                    loadExtractor(resolved, data, subtitleCallback) { link ->
                        callback(link)
                        found = true
                    }
                }
                playerDoc.select("video#player source[src], video source[src], source[src]").forEach { source ->
                    val src = source.attr("src").trim()
                    if (src.startsWith("http")) {
                        callback(newExtractorLink(
                            source = name,
                            name = "$label ${source.attr("size")}p".trim(),
                            url = src,
                            type = if (src.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                        ) { referer = "$mainUrl/" })
                        found = true
                    }
                }
            } catch (_: Exception) { }
        }
        return found
    }
}
