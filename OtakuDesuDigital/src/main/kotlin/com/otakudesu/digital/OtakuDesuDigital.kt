package com.otakudesu.digital

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

@CloudstreamPlugin
class OtakuDesuDigitalPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(OtakuDesuDigitalProvider())
    }
}

class OtakuDesuDigitalProvider : MainAPI() {
    override var name = "OtakuDesu Digital"
    override var mainUrl = "https://otakudesu.digital"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Anime, TvType.Movie)

    override val mainPage = listOf(
        mainPageOf("/updated" to "Update Terbaru"),
        mainPageOf("/trending" to "Trending"),
        mainPageOf("/latest" to "Rilis Terbaru"),
        mainPageOf("/ongoing" to "Ongoing"),
        mainPageOf("/completed" to "Completed"),
        mainPageOf("/movie" to "Movie"),
        mainPageOf("/all" to "Semua Anime")
    ).flatten()

    private val userAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"

    private fun absolute(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val value = raw.trim()
        if (value.startsWith("http://") || value.startsWith("https://")) return value
        if (value.startsWith("//")) return "https:$value"
        return "$mainUrl/${value.trimStart('/')}"
    }

    private suspend fun document(url: String): Document =
        app.get(url, headers = mapOf("User-Agent" to userAgent, "Referer" to "$mainUrl/")).document

    private fun bestSrcset(value: String): String =
        value.split(",").map { it.trim().substringBefore(" ").trim() }.lastOrNull().orEmpty()

    private fun imageOf(element: Element): String? {
        val image = if (element.tagName() == "img" || element.tagName() == "source") element
            else element.selectFirst("img, picture source, source")
        val raw = image?.attr("data-original")
            ?.takeIf { it.isNotBlank() }
            ?: image?.attr("data-src")
                ?.takeIf { it.isNotBlank() }
            ?: image?.attr("data-lazy-src")
                ?.takeIf { it.isNotBlank() }
            ?: image?.attr("data-image")
                ?.takeIf { it.isNotBlank() }
            ?: image?.attr("data-poster")
                ?.takeIf { it.isNotBlank() }
            ?: image?.attr("data-srcset")?.let { bestSrcset(it) }?.takeIf { it.isNotBlank() }
            ?: image?.attr("srcset")?.let { bestSrcset(it) }?.takeIf { it.isNotBlank() }
            ?: image?.attr("src")?.takeIf { it.isNotBlank() && !it.contains("placeholder", true) }
            ?: element.attr("data-poster").takeIf { it.isNotBlank() }
        if (raw != null) return absolute(raw)
        val style = element.selectFirst("[style*=background]")?.attr("style")
            ?: element.attr("style")
        val background = Regex("""url\(['"]?(.*?)['"]?\)""").find(style)?.groupValues?.getOrNull(1)
        return absolute(background)
    }

    private fun slugTitle(url: String): String =
        url.substringBefore("?").trimEnd('/').substringAfterLast("/")
            .replace(Regex("(?i)-sub-indo$"), "")
            .replace(Regex("(?i)^nonton-"), "")
            .replace("-", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .replace(Regex("\\b\\w")) { it.value.uppercase() }

    private fun cardFor(anchor: Element): Element {
        val selectors = "article, li, .anime-card, .anime-item, .card, .group, .item, .poster, .anime"
        return anchor.closest(selectors)
            ?: anchor.parent()?.parent()
            ?: anchor.parent()
            ?: anchor
    }

    private fun cardTitle(anchor: Element, card: Element, href: String): String {
        val image = card.selectFirst("img")
        val title = sequenceOf(
            anchor.attr("title"),
            anchor.attr("aria-label"),
            card.selectFirst("h1, h2, h3, h4, .title, .anime-title, .name, [class*=title]")?.text(),
            image?.attr("alt"),
            image?.attr("title"),
            anchor.text(),
            card.text()
        ).map { it.orEmpty().replace(Regex("\\s+"), " ").trim() }
            .firstOrNull { it.isNotBlank() && it.length < 180 }
        return title ?: slugTitle(href)
    }

    private fun isMovie(card: Element, anchor: Element, href: String): Boolean {
        val text = (card.text() + " " + anchor.attr("title") + " " + href).lowercase()
        return text.contains("movie") || text.contains("film") || href.contains("/movie/")
    }

    private fun parseCards(doc: Document): List<SearchResponse> {
        val seen = linkedSetOf<String>()
        return doc.select("a[href*='/anime/'], a[href*='/movie/']").mapNotNull { anchor ->
            val href = absolute(anchor.attr("href")) ?: return@mapNotNull null
            val path = href.substringAfter(mainUrl).substringBefore("?").trim('/')
            if (path.split("/").size != 2 || !seen.add(href)) return@mapNotNull null
            val card = cardFor(anchor)
            val title = cardTitle(anchor, card, href)
            if (title.isBlank()) return@mapNotNull null
            val poster = imageOf(card) ?: imageOf(anchor)
            if (isMovie(card, anchor, href)) {
                newMovieSearchResponse(title, href, TvType.Movie) { posterUrl = poster }
            } else {
                newAnimeSearchResponse(title, href, TvType.Anime) { posterUrl = poster }
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val route = request.data
        val url = if (page <= 1) absolute(route) ?: return null else {
            val separator = if (route.contains("?")) "&" else "?"
            "$mainUrl$route${separator}page=$page"
        }
        val doc = document(url)
        val results = parseCards(doc)
        val hasNext = doc.selectFirst("a[rel=next], a[aria-label*=Next], .pagination a.next, a.next") != null ||
            doc.select("a[href*=page]").any { it.attr("href").contains("page=${page + 1}") }
        return newHomePageResponse(request.name, results, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val candidates = listOf(
            "$mainUrl/search?q=$encoded",
            "$mainUrl/search?query=$encoded",
            "$mainUrl/?s=$encoded",
            "$mainUrl/anime-list?search=$encoded"
        )
        for (url in candidates) {
            val results = runCatching { parseCards(document(url)) }.getOrDefault(emptyList())
            if (results.isNotEmpty()) return results
        }
        return emptyList()
    }

    private fun episodeNumber(value: String): Int? {
        val match = Regex("""(?i)(?:episode|ep)[^0-9]{0,8}(\d{1,4})|(?:^|[^0-9])(\d{1,4})(?:[^0-9]|$)""")
            .find(value.substringBefore("?"))
        return (match?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
            ?: match?.groupValues?.getOrNull(2))?.toIntOrNull()
    }

    private fun posterFrom(doc: Document): String? {
        val raw = doc.selectFirst("meta[property=og:image], meta[name=twitter:image]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
        return absolute(raw) ?: doc.selectFirst("img[alt]")?.let { imageOf(it) }
    }

    private fun episodeUrl(element: Element, pageUrl: String): String? {
        val raw = sequenceOf(
            element.attr("href"),
            element.attr("data-url"),
            element.attr("data-href"),
            element.attr("data-link"),
            element.attr("data-episode-url"),
            element.attr("data-watch"),
            element.attr("data-target"),
            element.attr("data-player-url"),
            element.attr("data-embed-url"),
            element.attr("data-id"),
            element.attr("data-value"),
            element.attr("value")
        ).firstOrNull { it.isNotBlank() }
        if (!raw.isNullOrBlank() && raw != "#" && !raw.startsWith("javascript:")) return absolute(raw)
        val onclick = element.attr("onclick")
        val fromScript = Regex("""['"]((?:https?:)?//[^'"]+|/[^'"]+)['"]""")
            .find(onclick)?.groupValues?.getOrNull(1)
        if (!fromScript.isNullOrBlank()) return absolute(fromScript)
        val identifier = sequenceOf(
            element.attr("data-episode-id"), element.attr("data-id"),
            element.attr("data-value"), element.attr("value"), element.attr("id")
        ).firstOrNull { it.isNotBlank() && it != "#" }
        return identifier?.let { "$pageUrl?episode=${URLEncoder.encode(it, "UTF-8")}" }
    }

    private fun episodesFrom(doc: Document, pageUrl: String): List<Episode> {
        val selectors = listOf(
            "a[href*='/episode/']", "a[href*='/ep-']", "a[href*='/watch/']",
            "[data-episode-url]", "[data-episode] a", ".episode-list a",
            ".episodes a", ".episode-item a", ".episode a", ".episode-grid button",
            ".episode-grid a", "[class*=episode] button", "[class*=episode] a",
            "button[data-episode]", "a[data-episode]", "[data-episode-id]",
            "button[onclick*=episode]", "a[onclick*=episode]"
        ).joinToString(",")
        val found = linkedMapOf<String, Episode>()
        doc.select(selectors).forEach { element ->
            val label = sequenceOf(
                element.text(), element.attr("aria-label"), element.attr("title"),
                element.attr("data-episode"), element.attr("data-episode-number")
            ).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            val number = episodeNumber(label) ?: episodeNumber(element.attr("href"))
                ?: episodeNumber(element.attr("data-episode-id"))
            val target = episodeUrl(element, pageUrl)
            if (number != null && number > 0 && target != null && target.startsWith(mainUrl)) {
                val name = if (label.isBlank()) "Episode $number" else label
                found[target] = newEpisode(target) {
                    this.name = name
                    episode = number
                }
            }
        }

        // Some episode selectors are rendered as numbered buttons. Keep the full list
        // when the site exposes an explicit episode URL or an episode-specific query value.
        if (found.isEmpty()) {
            doc.select("button, [role=button], a").forEach { element ->
                val label = element.text().trim()
                val number = episodeNumber(label) ?: return@forEach
                if (number !in 1..2000 || label.length > 32) return@forEach
                val target = episodeUrl(element, pageUrl) ?: "$pageUrl?episode=$number"
                if (target.isNotBlank()) {
                    found[target] = newEpisode(target) {
                        name = "Episode $number"
                        episode = number
                    }
                }
            }
        }
        return found.values.sortedBy { it.episode ?: Int.MAX_VALUE }
    }

    private fun pageTitle(doc: Document): String? =
        doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }

    override suspend fun load(url: String): LoadResponse? {
        val doc = document(url)
        val titleText = pageTitle(doc) ?: slugTitle(url)
        val title = titleText
            .replace(Regex("""(?i)^nonton\s+"""), "")
            .replace(Regex("""(?i)\s*\(episode.*$"""), "")
            .replace(Regex("""(?i)\s*\|\s*otakudesu.*$"""), "")
            .trim()
        val poster = posterFrom(doc)
        val synopsis = doc.selectFirst("[class*=synopsis], [class*=sinopsis], .description, .entry-content, [class*=description]")?.text()?.trim()
        val tags = doc.select("a[href*='/genre/'], a[href*='/genres/']").map { it.text().trim() }
            .filter { it.isNotBlank() }.distinct()
        val episodeList = episodesFrom(doc, url)
        val isEpisodePage = url.contains("/ep-") || url.contains("/episode/") || url.contains("/watch/")
        // The current site renders a "Daftar episode" section for movies too.
        // Use the detail metadata's "Tipe Movie" label instead of that section's presence.
        val movieType = Regex("""(?is)\\bTipe\\s*Movie\\b""").containsMatchIn(doc.text()) ||
            doc.selectFirst("h1")?.parent()?.parent()?.text()?.contains("Movie", ignoreCase = true) == true

        if (isEpisodePage) {
            val episode = newEpisode(url) {
                name = pageTitle(doc) ?: title
                episode = episodeNumber(url)
            }
            val parentUrl = url.substringBeforeLast("/")
            return newAnimeLoadResponse(title, parentUrl, TvType.Anime) {
                posterUrl = poster
                plot = synopsis
                this.tags = tags
                addEpisodes(DubStatus.Subbed, listOf(episode))
            }
        }

        if (movieType) {
            val playData = episodeList.firstOrNull()?.data ?: url
            return newMovieLoadResponse(title, url, TvType.Movie, playData) {
                posterUrl = poster
                plot = synopsis
                this.tags = tags
            }
        }

        val episodes = if (episodeList.isNotEmpty()) episodeList else {
            // Keep the title accessible if the site renders its episode selector through JS.
            listOf(newEpisode(url) {
                name = "Episode 1 (halaman pemutar)"
                episode = 1
            })
        }
        return newAnimeLoadResponse(title, url, TvType.Anime) {
            posterUrl = poster
            plot = synopsis
            this.tags = tags
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    private fun collectPlayerUrls(doc: Document, baseUrl: String): List<String> {
        val links = linkedSetOf<String>()
        doc.select(
            "a[href], iframe[src], iframe[data-src], video source[src], video[src], " +
                "[data-src], [data-embed], [data-player], [data-url], source[src], " +
                "meta[property=og:video], meta[property=og:video:url]"
        ).forEach { element ->
            val raw = sequenceOf(
                element.attr("href"), element.attr("src"), element.attr("data-src"),
                element.attr("data-embed"), element.attr("data-player"), element.attr("data-url"),
                element.attr("content")
            ).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            val label = (element.text() + " " + element.attr("title") + " " + element.attr("aria-label")).lowercase()
            val looksLikePlayer = label.contains("buka player") || label.contains("server") ||
                label.contains("play") || element.tagName() in listOf("iframe", "source", "video") ||
                raw.contains("edgerelay", true) || raw.contains("/embed/") ||
                raw.contains(".m3u8") || raw.contains(".mp4") ||
                element.attr("data-server").isNotBlank() || element.attr("data-player-url").isNotBlank()
            val absoluteUrl = absolute(raw)
            if (looksLikePlayer && absoluteUrl != null &&
                !absoluteUrl.contains("otakudesu.digital/api/assets") &&
                !absoluteUrl.contains("download-anime.otakudesu.digital")) {
                links.add(absoluteUrl)
            }
        }

        // Some players store the embed URL inside inline scripts instead of an iframe.
        doc.select("script").forEach { script ->
            val body = script.data().ifBlank { script.html() }
            Regex("""(?i)(?:file|src|url|embed|player)\s*[:=]\s*["']((?:https?:)?//[^"']+|/[^"']+)["']""")
                .findAll(body).forEach { match ->
                    absolute(match.groupValues.getOrNull(1))?.let { links.add(it) }
                }
        }
        return links.toList()
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var found = false
        val visited = linkedSetOf<String>()

        suspend fun resolve(url: String, referer: String, depth: Int) {
            if (depth > 2 || !visited.add(url)) return
            runCatching {
                val response = app.get(
                    url,
                    headers = mapOf("User-Agent" to userAgent, "Referer" to referer),
                    allowRedirects = true
                )
                val contentType = response.headers["Content-Type"].orEmpty()
                if (contentType.contains("video", true) || url.contains(".m3u8") || url.contains(".mp4")) {
                    callback(
                        newExtractorLink(
                            source = name,
                            name = "OtakuDesu",
                            url = url,
                            type = if (url.contains(".mp4")) ExtractorLinkType.VIDEO else ExtractorLinkType.M3U8
                        ) {
                            this.referer = referer
                            this.quality = Qualities.Unknown.value
                        }
                    )
                    found = true
                } else {
                    val page = response.document
                    val playerUrls = collectPlayerUrls(page, url)
                    for (player in playerUrls) {
                        if (player == url) continue
                        runCatching {
                            loadExtractor(player, url, subtitleCallback) { extracted ->
                                callback(extracted)
                                found = true
                            }
                        }
                        if (!found) resolve(player, url, depth + 1)
                    }
                }
            }
        }

        val sourceDoc = runCatching { document(data) }.getOrNull() ?: return false
        val playerUrls = collectPlayerUrls(sourceDoc, data)
        for (link in playerUrls) {
            // Otakudesu's current player uses a signed EdgeRelay endpoint. It is not
            // a standard extractor host, so expose the returned media endpoint directly
            // while retaining the source page as Referer.
            if (link.contains("edgerelay.cc/otakudesu-media/", ignoreCase = true)) {
                callback(
                    newExtractorLink(
                        source = name,
                        name = "OtakuDesu EdgeRelay",
                        url = link,
                        type = ExtractorLinkType.M3U8
                    ) {
                        this.referer = data
                        this.quality = Qualities.Unknown.value
                    }
                )
                found = true
                continue
            }
            runCatching {
                loadExtractor(link, data, subtitleCallback) { extracted ->
                    callback(extracted)
                    found = true
                }
            }
            if (!found) resolve(link, data, 1)
        }
        return found
    }
}
