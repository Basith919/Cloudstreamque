package com.oploverz
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

@CloudstreamPlugin
class OploverzPlugin : BasePlugin() { override fun load() { registerMainAPI(OploverzProvider()) } }

class OploverzProvider : MainAPI() {
    override var name = "Oploverz"
    override var mainUrl = "https://oploverz.xin"
    override var lang = "id"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Anime, TvType.Movie)
    private val apiUrl = "https://backapi.oploverz.ac"
    private val apiHeaders = mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36", "Accept" to "application/json")

    override val mainPage = listOf(
        mainPageOf("$apiUrl/api/episodes?page=1&pageSize=20&sort=latest" to "Episode Terbaru"),
        mainPageOf("$apiUrl/api/series?page=1&pageSize=20" to "Daftar Anime"),
        mainPageOf("$apiUrl/api/series?page=1&pageSize=20" to "Anime Populer")
    ).flatten()

    private suspend fun api(url: String): JSONObject = JSONObject(app.get(url, headers = apiHeaders).text)
    private fun dataArray(root: JSONObject): JSONArray = root.optJSONArray("data") ?: JSONArray()
    private fun poster(value: String?): String? {
        if (value.isNullOrBlank()) return null
        return when {
            value.startsWith("https://") || value.startsWith("http://") -> value
            value.startsWith("//") -> "https:$value"
            else -> "$mainUrl/${value.trimStart('/')}"
        }
    }
    private fun seriesResult(series: JSONObject): SearchResponse? {
        val slug = series.optString("slug").takeIf { it.isNotBlank() } ?: return null
        val title = series.optString("title").takeIf { it.isNotBlank() } ?: return null
        return newAnimeSearchResponse(title, "$apiUrl/api/series/$slug", TvType.Anime) {
            posterUrl = poster(series.optString("poster"))
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val base = request.data
        val url = if (base.contains("page=")) base.replace(Regex("page=\\d+"), "page=$page") else "$base&page=$page"
        val root = api(url)
        val rows = dataArray(root)
        val results = (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            seriesResult(row.optJSONObject("series") ?: row)
        }.distinctBy { it.url }
        val meta = root.optJSONObject("meta")
        val hasNext = meta?.let { it.optInt("currentPage", page) < it.optInt("lastPage", page) } ?: false
        return newHomePageResponse(request.name, results, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val rows = dataArray(api("$apiUrl/api/series?page=1&pageSize=30&q=$encoded"))
        return (0 until rows.length()).mapNotNull { i -> rows.optJSONObject(i)?.let(::seriesResult) }
    }

    override suspend fun load(url: String): LoadResponse? {
        val slug = when {
            url.contains("/api/series/") -> url.substringAfter("/api/series/").substringBefore("/")
            url.contains("/series/") -> url.substringAfter("/series/").substringBefore("/")
            else -> return null
        }.takeIf { it.isNotBlank() } ?: return null
        val series = api("$apiUrl/api/series/$slug").optJSONObject("data") ?: return null
        val title = series.optString("title").takeIf { it.isNotBlank() } ?: return null
        val posterImage = poster(series.optString("poster"))
        val plot = series.optString("description").takeIf { it.isNotBlank() }
        val rows = dataArray(api("$apiUrl/api/series/$slug/episodes?pageSize=2000"))
        val episodes = (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val number = row.optString("episodeNumber").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val streamData = JSONObject()
                .put("streamUrl", row.optJSONArray("streamUrl") ?: JSONArray())
                .toString()
            newEpisode(streamData) {
                name = row.optString("title").ifBlank { "Episode $number" }
                episode = number.toFloatOrNull()?.toInt()
            }
        }.distinctBy { it.data }.sortedBy { it.episode ?: 0 }
        val genres = mutableListOf<String>()
        val genreArray = series.optJSONArray("genres") ?: JSONArray()
        for (i in 0 until genreArray.length()) {
            genreArray.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }?.let(genres::add)
        }
        return newAnimeLoadResponse(title, "$apiUrl/api/series/$slug", TvType.Anime) {
            posterUrl = posterImage
            this.plot = plot
            this.tags = genres
            if (episodes.isNotEmpty()) addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val detail = try { JSONObject(data) } catch (_: Exception) { return false }
        val streams = detail.optJSONArray("streamUrl")
            ?: detail.optJSONArray("stream_url")
            ?: JSONArray()
        var found = false
        for (i in 0 until streams.length()) {
            val stream = streams.optJSONObject(i) ?: continue
            val label = stream.optString("source").ifBlank { "Server ${i + 1}" }
            val link = stream.optString("url").takeIf { it.startsWith("http") } ?: continue
            try {
                if (link.contains(".m3u8", true) || link.contains(".mp4", true) || link.contains(".webm", true)) {
                    callback(newExtractorLink(source = name, name = label, url = link, type = if (link.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO) { referer = mainUrl })
                    found = true
                } else {
                    loadExtractor(link, mainUrl, subtitleCallback) { extracted -> callback(extracted); found = true }
                }
            } catch (_: Exception) { }
        }
        return found
    }
}
