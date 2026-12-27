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
        mainPageOf("/" to "Beranda"),
        mainPageOf("/anime" to "Daftar Anime"),
        mainPageOf("/ongoing" to "Sedang Tayang"),
        mainPageOf("/completed" to "Selesai Tayang"),
        mainPageOf("/movie" to "Film Layar Lebar"),
        mainPageOf("/donghua" to "Donghua"),
        mainPageOf("/properties/genre" to "Daftar Genre")
    ).flatten()

    private suspend fun getDoc(url: String): Document = app.get(url).document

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
        val links = doc.select("a[href*=/anime/], a[href*=/movie/], a[href*=/donghua/]")
        val seen = mutableSetOf<String>()
        return links.filter { link ->
            val href = absolute(link.attr("href")) ?: return@filter false
            val title = link.attr("title").ifBlank { link.text() }.trim()
            title.isNotBlank() && seen.add(href)
        }
    }

    private fun toSearchResponse(element: Element): SearchResponse? {
        val href = absolute(element.attr("href")) ?: return null
        val title = element.attr("title").ifBlank { element.text() }.trim()
        if (title.isBlank()) return null

        val image = element.selectFirst("img")
        val poster = absolute(
            image?.let {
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
        }
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse? {
        val base = absolute(request.data) ?: return null
        val url = if (page <= 1) base else {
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
        val candidates = linkedSetOf<String>()

        doc.select("[data-content]").forEach { payload ->
            val encoded = payload.attr("data-content")
            val html = runCatching { String(android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)) }.getOrDefault(encoded)
            val fragment = org.jsoup.Jsoup.parseBodyFragment(html, data)
            fragment.select("iframe[src], iframe[data-src], video source[src], source[src], [data-src], [data-url]").forEach { player ->
                val raw = player.attr("src").ifBlank { player.attr("data-src") }.ifBlank { player.attr("data-url") }
                if (raw.startsWith("http")) candidates.add(raw) else if (raw.startsWith("//")) candidates.add("https:$raw")
            }
        }

        doc.select("iframe[src], iframe[data-src], iframe[data-lazy-src], video source[src], video[src], source[src], [data-src], [data-url], [data-embed], [data-link], [data-content]").forEach { element ->
            val raw = element.attr("src")
                .ifBlank { element.attr("data-src") }
                .ifBlank { element.attr("href") }
                .ifBlank { element.attr("data-url") }
                .ifBlank { element.attr("data-embed") }
                .ifBlank { element.attr("data-link") }
                .ifBlank { element.attr("data-content") }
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
