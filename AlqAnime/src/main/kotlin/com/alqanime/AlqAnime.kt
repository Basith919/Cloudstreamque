package com.alqanime

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

@CloudstreamPlugin
class AlqAnimePlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(AlqAnimeProvider())
    }
}

class AlqAnimeProvider : MainAPI() {
    override var name = "AlqAnime"
    override var mainUrl = "https://alqanime.net"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Anime, TvType.Movie)

    override val mainPage = listOf(
        mainPageOf("/" to "Rilisan Terbaru"),
        mainPageOf("/category/tv/" to "Anime TV"),
        mainPageOf("/category/ova/" to "OVA"),
        mainPageOf("/page/2/" to "Rilisan Sebelumnya")
    ).flatten()

    private fun absolute(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        if (raw.startsWith("//")) return "https:$raw"
        return "${mainUrl.trimEnd('/')}/${raw.trimStart('/')}"
    }

    private suspend fun document(url: String): Document =
        app.get(url, headers = mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0 Safari/537.36")).document

    private fun image(element: Element): String? {
        val img = element.selectFirst("img") ?: return null
        val raw = img.attr("data-src").ifBlank { img.attr("data-lazy-src") }
            .ifBlank { img.attr("data-original") }
            .ifBlank { img.attr("data-original-src") }
            .ifBlank { img.attr("data-lazy-srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { img.attr("data-srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { img.attr("srcset").substringBefore(",").substringBefore(" ") }
            .ifBlank { img.attr("data-cfsrc") }
            .ifBlank { img.attr("src") }
        return absolute(raw)
    }

    private fun cardTitle(element: Element): String =
        element.attr("title").ifBlank { element.selectFirst("img")?.attr("alt").orEmpty() }
            .ifBlank { element.selectFirst(".tt, .title, .entry-title")?.text().orEmpty() }
            .ifBlank { element.text() }.trim()

    private fun cards(doc: Document): List<Element> {
        val seen = mutableSetOf<String>()
        return doc.select("article a[href], .bsx a[href], .listupd a[href], .post a[href], .animepost a[href], .item a[href], a[href]:has(img)")
            .filter { a ->
                val href = absolute(a.attr("href")) ?: return@filter false
                val title = cardTitle(a)
                title.isNotBlank() && href.startsWith(mainUrl) &&
                    href != mainUrl && !href.contains("/category/") &&
                    !href.contains("/genre/") && seen.add(href)
            }
    }

    private fun result(element: Element): SearchResponse? {
        val href = absolute(element.attr("href")) ?: return null
        val title = cardTitle(element).ifBlank { return null }
        return newAnimeSearchResponse(title, href, TvType.Anime) {
            posterUrl = image(element)
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val url = if (page <= 1) mainUrl else "${mainUrl.trimEnd('/')}/page/$page/"
        val doc = document(url)
        val results = cards(doc).mapNotNull(::result)
        val hasNext = doc.selectFirst("a.next, a[rel=next], .pagination a") != null
        return newHomePageResponse(request.name, results, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val doc = document("$mainUrl/?s=$encoded")
        return cards(doc).mapNotNull(::result)
    }

    private fun episodeNumber(text: String): Int? =
        Regex("""(?i)episode\s*\(?\s*(\d+)""").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()

    override suspend fun load(url: String): LoadResponse? {
        val doc = document(url)
        val title = doc.selectFirst("h1.entry-title, h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: return null
        val poster = absolute(
            doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?: doc.selectFirst(".thumb img, .poster img, article img")?.let(::image)
        )
        val plot = doc.selectFirst(".entry-content p, .synopsis, .description")?.text()
            ?: doc.selectFirst("meta[name=description]")?.attr("content")
        val episodes = mutableListOf<Episode>()
        val contentRoot = doc.selectFirst(".entry-content, .post-content, article") ?: doc
        val headings = contentRoot.select("h2, h3, h4, strong, b").filter { episodeNumber(it.text()) != null }
        for (heading in headings) {
            val number = episodeNumber(heading.text()) ?: continue
            val links = linkedSetOf<String>()
            var sibling = heading.parent()?.takeIf { it.tagName() in listOf("p", "div", "li", "section") }?.nextElementSibling()
                ?: heading.nextElementSibling()
            var guard = 0
            while (sibling != null && guard++ < 100) {
                if (sibling.selectFirst("h2, h3, h4, strong, b")?.text()?.let(::episodeNumber) != null) break
                sibling.select("a[href]").forEach { a ->
                    val href = absolute(a.attr("href")) ?: return@forEach
                    val host = href.substringAfter("://").substringBefore("/")
                    if (!href.startsWith("$mainUrl/") && host.contains(".") &&
                        !host.contains("youtube") && !host.contains("facebook") &&
                        !host.contains("twitter") && !host.contains("whatsapp")) {
                        links.add(href)
                    }
                }
                sibling = sibling.nextElementSibling()
            }
            if (links.isNotEmpty()) {
                episodes.add(newEpisode(links.joinToString("\n")) {
                    name = heading.text().trim()
                    episode = number
                })
            }
        }

        // AlqAnime commonly publishes one post per episode/batch, with download hosts
        // grouped under a heading. Keep the post itself as a selectable episode if
        // the page has no separate episode-heading groups.
        if (episodes.isEmpty()) {
            val number = episodeNumber(title)
            episodes.add(newEpisode(url) {
                name = title
                episode = number
            })
        }

        val genres = doc.select("a[rel=tag], .genre a, .genres a").map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        return newAnimeLoadResponse(title, url, TvType.Anime) {
            posterUrl = poster
            this.plot = plot
            this.tags = genres
            if (episodes.isNotEmpty()) addEpisodes(DubStatus.Subbed, episodes.sortedBy { it.episode ?: 0 })
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var found = false
        val links = linkedSetOf<String>()
        if (data.startsWith("http://") || data.startsWith("https://")) {
            try {
                val page = document(data)
                page.select("a[href], iframe[src], iframe[data-src], video source[src], [data-url], [data-src]").forEach { el ->
                    val raw = el.attr("href").ifBlank { el.attr("src") }
                        .ifBlank { el.attr("data-src") }.ifBlank { el.attr("data-url") }.trim()
                    val resolved = absolute(raw) ?: return@forEach
                    val host = resolved.substringAfter("://").substringBefore("/")
                    if (!resolved.startsWith(mainUrl) && host.contains(".") &&
                        !host.contains("youtube") && !host.contains("facebook") &&
                        !host.contains("twitter") && !host.contains("whatsapp") &&
                        !host.contains("instagram")) links.add(resolved)
                }
            } catch (_: Exception) { }
        } else {
            data.split("\n").map { it.trim() }.filter { it.startsWith("http") }.forEach(links::add)
        }
        for (link in links) {
            try {
                // AceFile pages do not expose a media URL directly. Resolve their
                // resource ID through the public resource_check endpoint, which
                // returns the backing Google Drive file ID.
                if (link.contains("acefile.co/", true)) {
                    val aceId = Regex("""acefile\\.co/(?:f|player)/(\\d+)""", RegexOption.IGNORE_CASE)
                        .find(link)?.groupValues?.getOrNull(1)
                    if (aceId != null) {
                        val apiUrl = "https://acefile.co/service/resource_check/$aceId/"
                        val response = app.get(
                            apiUrl,
                            headers = mapOf(
                                "Referer" to link,
                                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0 Safari/537.36",
                                "X-Requested-With" to "XMLHttpRequest"
                            )
                        )
                        val payload = response.text
                        val driveId = try {
                            response.parsedSafe<org.json.JSONObject>()?.optString("data")
                        } catch (_: Exception) {
                            Regex(""""data"\\s*:\\s*"([^"]+)"""").find(payload)?.groupValues?.getOrNull(1)
                        }.orEmpty()
                        val driveUrl = when {
                            driveId.startsWith("http://") || driveId.startsWith("https://") -> driveId
                            driveId.isNotBlank() -> "https://drive.google.com/file/d/$driveId/view"
                            else -> ""
                        }
                        if (driveUrl.isNotBlank()) {
                            loadExtractor(driveUrl, link, subtitleCallback) { extracted ->
                                callback(extracted)
                                found = true
                            }
                        }
                    }
                    continue
                }
                if (link.contains(".m3u8", true) || link.contains(".mp4", true) || link.contains(".mkv", true) || link.contains(".webm", true)) {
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
                // Skip mirrors that cannot be resolved and continue with the others.
            }
        }
        return found
    }
}
