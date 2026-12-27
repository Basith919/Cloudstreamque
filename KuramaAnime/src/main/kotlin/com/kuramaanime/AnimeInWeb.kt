package com.kuramaanime

import com.lagradost.cloudstream3.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

/**
 * Optional public-catalogue integration for AnimeInWeb.
 *
 * The site was not reliably reachable for DOM verification when this provider
 * was added. Selectors are conservative fallbacks and need live-site testing.
 * Playback is deliberately disabled; no private proxy endpoint, embedded secret,
 * third-party stream extraction, or protected media token is used.
 */
class AnimeInWebProvider : MainAPI() {
    override var name = "AnimeInWeb"
    override var mainUrl = "https://animeinweb.com"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = false
    override val supportedTypes = setOf(TvType.Anime)

    override val mainPage = listOf(
        mainPageOf("/" to "Beranda / Terbaru")
    ).flatten()

    private fun absolute(value: String?): String? {
        if (value.isNullOrBlank()) return null
        if (value.startsWith("http")) return value
        if (value.startsWith("//")) return "https:$value"
        return "${mainUrl}/${value.trimStart('/')}"
    }

    private fun document(url: String): Document = app.get(url).document

    private fun animeCards(doc: Document): List<Element> {
        val seen = mutableSetOf<String>()
        return doc.select("a[href*=/anime/]").filter { element ->
            val href = absolute(element.attr("href")) ?: return@filter false
            val title = element.attr("title").ifBlank { element.text() }.trim()
            title.isNotBlank() && seen.add(href)
        }
    }

    private fun searchResult(element: Element): SearchResponse? {
        val href = absolute(element.attr("href")) ?: return null
        val title = element.attr("title").ifBlank { element.text() }.trim()
        if (title.isBlank()) return null

        val image = element.selectFirst("img")
        val poster = absolute(image?.let {
            it.attr("data-src")
                .ifBlank { it.attr("data-lazy-src") }
                .ifBlank { it.attr("src") }
        })

        return newAnimeSearchResponse(title, href, TvType.Anime) {
            posterUrl = poster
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
        val doc = document(url)
        val items = animeCards(doc).mapNotNull(::searchResult)
        val hasNext = doc.selectFirst(
            "a[rel=next], .pagination a.next, a.page-link[aria-label*=Next]"
        ) != null
        return newHomePageResponse(request.name, items, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val home = document(mainUrl)
        val input = home.selectFirst(
            "input[type=search], input[name*=search i], " +
                "input[name*=keyword i], input[placeholder*=Cari]"
        ) ?: return emptyList()
        val form = input.closest("form") ?: return emptyList()
        val action = absolute(form.attr("action")) ?: mainUrl
        val fieldName = input.attr("name").ifBlank { "q" }

        val resultDoc = if (form.attr("method").equals("post", true)) {
            app.post(action, data = mapOf(fieldName to query)).document
        } else {
            val separator = if (action.contains('?')) '&' else '?'
            val key = URLEncoder.encode(fieldName, "UTF-8")
            val value = URLEncoder.encode(query, "UTF-8")
            document("$action$separator$key=$value")
        }
        return animeCards(resultDoc).mapNotNull(::searchResult)
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = document(url)
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?: return null
        val poster = absolute(
            doc.selectFirst("meta[property=og:image]")?.attr("content")
        )
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")

        return newAnimeLoadResponse(title, url, TvType.Anime) {
            posterUrl = poster
            this.plot = plot
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // No media-host scraping or undocumented/private API integration.
        return false
    }
}
