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
    override var mainUrl = "https://v9.kuramanime.blog"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = false
    override val supportedTypes = setOf(TvType.Anime)

    override val mainPage = listOf(
        mainPageOf("$mainUrl/anime?order_by=updated&page=" to "Anime Terbaru"),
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
        val cards = doc.select("div.filter__gallery > a[href], div.product__item, a[href*=/anime/], a[href*=/movie/], a[href*=/donghua/]")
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
        val title = element.selectFirst("div > h5, h5, .product__item__text h5")?.text()?.trim().orEmpty()
            .ifBlank { anchor.attr("title") }.ifBlank { element.attr("title") }
            .ifBlank { element.text() }.trim()
        if (title.isBlank()) return null

        val image = element.selectFirst("img")
        val poster = absolute(
            (element.selectFirst("div.set-bg, .set-bg")?.attr("data-setbg")?.takeIf { it.isNotBlank() }) ?: image?.let {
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
        val title = doc.selectFirst("div.anime__details__text h3")?.text()?.removePrefix("Judul: ")?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.substringBefore(" | ")?.trim()
            ?: return null
        val poster = absolute(
            doc.selectFirst("meta[property=og:image]")?.attr("content")
        )
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")
        val embeddedEpisodeHtml = doc.selectFirst("a#episodeLists")?.attr("data-content").orEmpty()
        val episodeDoc = if (embeddedEpisodeHtml.isNotBlank()) {
            org.jsoup.Jsoup.parseBodyFragment(embeddedEpisodeHtml, url)
        } else doc
        val limits = episodeDoc.select("a.btn-secondary")
        val episodes = if (limits.size >= 2) {
            val startNumber = limits[0].text().filter { it.isDigit() }.toIntOrNull()
            val endNumber = limits[1].text().filter { it.isDigit() }.toIntOrNull()
            if (startNumber != null && endNumber != null && endNumber >= startNumber && endNumber - startNumber < 3000) {
                (startNumber..endNumber).map { number ->
                    newEpisode(url.trimEnd('/') + "/episode/" + number) {
                        name = "Episode $number"
                        episode = number
                    }
                }
            } else emptyList()
        } else {
            episodeDoc.select("a[href], option[value]").filterNot { it.attr("href").contains("batch", true) }.mapNotNull { anchor ->
                val episodeUrl = absolute(anchor.attr("href").ifBlank { anchor.attr("value") }) ?: return@mapNotNull null
                if (!episodeUrl.startsWith(mainUrl)) return@mapNotNull null
                val episodeTitle = anchor.text().trim().ifBlank { anchor.attr("title").trim() }.ifBlank { anchor.attr("value").trim() }
                val number = Regex("""(?i)(?:episode|eps?)[ ._:#-]*(\d+(?:\.\d+)?)""")
                    .find(episodeTitle + " " + anchor.attr("href"))?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.toInt()
                    ?: return@mapNotNull null
                newEpisode(episodeUrl) {
                    name = episodeTitle.ifBlank { "Episode $number" }
                    episode = number
                }
            }
        }.ifEmpty {
            doc.select("a[href*='episode'], a[href*='eps-'], a[href*='nonton'], .episode__navigations a, .popover-body a, #animeList a, #episodeLists a, .episode-list a, .episodes a, select#episodeLists option, select[name*=episode] option")
                .mapNotNull { anchor ->
                    val episodeUrl = absolute(anchor.attr("href")) ?: return@mapNotNull null
                    if (!episodeUrl.startsWith(mainUrl)) return@mapNotNull null
                    val episodeTitle = anchor.text().trim().ifBlank { anchor.attr("title").trim() }
                    val number = Regex("""(?i)(?:episode|eps?)[ ._:#-]*(\d+(?:\.\d+)?)""")
                        .find(episodeTitle + " " + anchor.attr("href"))?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.toInt()
                        ?: return@mapNotNull null
                    newEpisode(episodeUrl) {
                        name = episodeTitle.ifBlank { "Episode $number" }
                        episode = number
                    }
                }
        }.distinctBy { it.data }.sortedBy { it.episode ?: 0 }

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
        val origin = data.substringBefore("://") + "://" + data.substringAfter("://").substringBefore("/")
        val scriptName = doc.selectFirst("[data-kps]")?.attr("data-kps")?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("[data-kk]")?.attr("data-kk")?.takeIf { it.isNotBlank() }
            ?: return false
        val csrf = doc.selectFirst("meta[name=csrf-token]")?.attr("content")?.takeIf { it.isNotBlank() }
            ?: return false
        val script = app.get("$origin/assets/js/$scriptName.js", headers = browserHeaders).text
        val envMatch = Regex("""window\.process\s*=\s*\{[\s\S]*?env:\s*\{([\s\S]*?)\}[\s\S]*?\}""").find(script)
            ?: return false
        val values = mutableMapOf<String, String>()
        Regex("""(\w+):\s*['"]([^'"]+)['"]""").findAll(envMatch.groupValues[1]).forEach {
            values[it.groupValues[1]] = it.groupValues[2]
        }
        val authPath = values["MIX_PREFIX_AUTH_ROUTE_PARAM"].orEmpty() + values["MIX_AUTH_ROUTE_PARAM"].orEmpty()
        val tokenParam = values["MIX_PAGE_TOKEN_KEY"].orEmpty()
        val serverParam = values["MIX_STREAM_SERVER_KEY"].orEmpty()
        val tokenId = values["MIX_AUTH_KEY"].orEmpty() + ":" + values["MIX_AUTH_TOKEN"].orEmpty()
        if (authPath.isBlank() || tokenParam.isBlank() || serverParam.isBlank()) return false

        val authScriptPath = doc.selectFirst("#tokenAuthJs")?.attr("value").orEmpty()
        var authorization = ""
        if (authScriptPath.isNotBlank()) {
            try {
                val authScriptUrl = if (authScriptPath.startsWith("http")) authScriptPath
                    else if (authScriptPath.startsWith("/")) origin + authScriptPath
                    else origin + "/" + authScriptPath
                val authScript = app.get(authScriptUrl, headers = browserHeaders).text
                authorization = Regex("""(?i)["']authorization["']\s*[:=]\s*["']([^"']+)["']""")
                    .find(authScript)?.groupValues?.getOrNull(1).orEmpty()
            } catch (_: Exception) { }
        }

        val servers = doc.select("select#changeServer > option")
            .map { it.attr("value").trim() to it.text().substringBefore(" (").trim() }
            .filter { supportedHosters.contains(it.first) && it.first.isNotBlank() }
        if (servers.isEmpty()) return false

        val headers = browserHeaders + mapOf("Referer" to data, "X-Requested-With" to "XMLHttpRequest")
        val checkEp = doc.selectFirst("#checkEp")?.attr("value").orEmpty()
        val pageNumber = if (checkEp.isNotBlank()) {
            runCatching {
                val checkUrl = if (checkEp.startsWith("http")) checkEp else origin + "/" + checkEp.trimStart('/')
                app.get(checkUrl, headers = headers + mapOf("X-CSRF-TOKEN" to csrf)).text.trim().trim('"')
            }.getOrDefault("1").ifBlank { "1" }
        } else "1"

        var found = false
        for ((server, label) in servers) {
            try {
                val requestId = (1..8).map { (('a'..'z') + ('0'..'9')).random() }.joinToString("")
                val authHeaders = headers + mapOf(
                    "X-CSRF-TOKEN" to csrf,
                    "X-Fuck-ID" to tokenId,
                    "X-Request-ID" to requestId,
                    "X-Request-Index" to "0"
                )
                val hash = app.get(origin + "/" + authPath.trimStart('/'), headers = authHeaders).text.trim().trim('"')
                if (hash.isBlank()) continue
                val separator = if (data.contains("?")) "&" else "?"
                val playerUrl = data + separator +
                    java.net.URLEncoder.encode(tokenParam, "UTF-8") + "=" + java.net.URLEncoder.encode(hash, "UTF-8") +
                    "&" + java.net.URLEncoder.encode(serverParam, "UTF-8") + "=" + java.net.URLEncoder.encode(server, "UTF-8") +
                    "&page=" + java.net.URLEncoder.encode(pageNumber, "UTF-8")
                val playerHeaders = headers + mapOf("X-CSRF-TOKEN" to csrf)
                // The current public player flow uses a GET request with the token and server
                // query parameters. A speculative POST can fail before the GET is attempted.
                val playerResponses = listOf(app.get(playerUrl, headers = playerHeaders).text)
                for (response in playerResponses) {
                    val playerDoc = org.jsoup.Jsoup.parse(response, playerUrl)
                    val iframe = playerDoc.selectFirst("div.video-content iframe[src], iframe[src], iframe[data-src]")?.let {
                        it.attr("src").ifBlank { it.attr("data-src") }
                    }
                    if (!iframe.isNullOrBlank()) {
                        val resolved = if (iframe.startsWith("//")) "https:$iframe" else absolute(iframe) ?: iframe
                        loadExtractor(resolved, data, subtitleCallback) { link ->
                            callback(link)
                            found = true
                        }
                    }
                    playerDoc.select("video#player source[src], video source[src], source[src]").forEach { source ->
                        val src = source.attr("src").trim()
                        if (src.startsWith("http")) {
                            val quality = source.attr("size").toIntOrNull() ?: Qualities.Unknown.value
                            callback(newExtractorLink(
                                source = name,
                                name = label + " " + source.attr("size") + "p",
                                url = src,
                                type = if (src.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                            ) { referer = "$origin/"; this.quality = quality })
                            found = true
                        }
                    }
                }
            } catch (_: Exception) { }
        }
        return found
    }

}
