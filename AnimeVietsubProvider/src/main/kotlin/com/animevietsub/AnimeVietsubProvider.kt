package com.animevietsub

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import org.jsoup.nodes.Element
import com.fasterxml.jackson.annotation.JsonProperty

class AnimeVietsubProvider : MainAPI() {
    override var mainUrl = "https://animevietsub.dev"
    override var name = "AnimeVietsub"
    override val hasMainPage = true
    override var lang = "vi"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA)

    companion object {
        private const val API_BASE = "https://animevietsub.dev"
    }

    // --- Data classes for JSON parsing ---

    data class EpisodeJson(
        @JsonProperty("episodeId") val episodeId: String,
        @JsonProperty("number") val number: Int,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("longTitle") val longTitle: String? = null,
        @JsonProperty("cover") val cover: String? = null
    )

    data class PlayResponse(
        @JsonProperty("videoUrl") val videoUrl: String? = null,
        @JsonProperty("audioUrl") val audioUrl: String? = null,
        @JsonProperty("proxyVideoUrl") val proxyVideoUrl: String? = null,
        @JsonProperty("proxyAudioUrl") val proxyAudioUrl: String? = null,
        @JsonProperty("error") val error: String? = null,
        @JsonProperty("isGeoRestricted") val isGeoRestricted: Boolean = false,
        @JsonProperty("playData") val playData: PlayData? = null,
        @JsonProperty("cues") val cues: List<SubtitleCue>? = null
    )

    data class PlayData(
        @JsonProperty("videoUrl") val videoUrl: String? = null,
        @JsonProperty("audioUrl") val audioUrl: String? = null,
        @JsonProperty("proxyVideoUrl") val proxyVideoUrl: String? = null,
        @JsonProperty("proxyAudioUrl") val proxyAudioUrl: String? = null,
        @JsonProperty("episodeId") val episodeId: String? = null
    )

    data class SubtitleCue(
        @JsonProperty("from") val from: Double,
        @JsonProperty("to") val to: Double,
        @JsonProperty("content") val content: String
    )

    // --- Main Page ---

    override val mainPage = mainPageOf(
        "$mainUrl" to "Mới Cập Nhật",
        "$mainUrl/quoc-gia/nhat-ban" to "Anime Nhật Bản",
        "$mainUrl/quoc-gia/trung-quoc" to "Anime Trung Quốc",
        "$mainUrl/the-loai/hanh-dong" to "Hành Động",
        "$mainUrl/the-loai/phieu-luu" to "Phiêu Lưu",
        "$mainUrl/the-loai/tinh-yeu" to "Tình Yêu"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page > 1) "${request.data}?page=$page" else request.data
        val doc = app.get(url).document
        val items = doc.select("a[href^='/phim/']").mapNotNull { el ->
            toSearchResult(el)
        }.distinctBy { it.url }
        return newHomePageResponse(request.name, items)
    }

    // --- Search ---

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.get("$mainUrl/tim-kiem?q=${query.encodeUri()}").document
        return doc.select("a[href^='/phim/']").mapNotNull { el ->
            toSearchResult(el)
        }.distinctBy { it.url }
    }

    private fun toSearchResult(el: Element): AnimeSearchResponse? {
        val href = el.attr("href")
        if (href.isBlank() || !href.startsWith("/phim/")) return null
        val title = el.selectFirst("h3, h2, span.line-clamp-1, span.line-clamp-2")?.text()
            ?: el.attr("title")
            ?: el.text().take(100)
        if (title.isBlank()) return null
        val poster = el.selectFirst("img")?.let { img ->
            img.attr("src").ifBlank { img.attr("data-src") }
        }
        val url = fixUrl(href)
        return newAnimeSearchResponse(title, url, TvType.Anime) {
            this.posterUrl = poster
        }
    }

    // --- Load (Detail Page) ---

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url).document

        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?: doc.selectFirst("h1")?.text()
            ?: "Unknown"

        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")

        val description = doc.selectFirst("meta[property=og:description]")?.attr("content")
            ?: doc.selectFirst("meta[name=description]")?.attr("content")

        val genres = doc.select("a[href^='/the-loai/']").map { it.text() }
        val country = doc.selectFirst("a[href^='/quoc-gia/']")?.text()

        // Extract episodes from inline JSON in Next.js RSC payload
        val episodes = mutableListOf<Episode>()
        val slug = url.substringAfterLast("/phim/").substringBefore("?")

        // Parse episodes from the HTML script data
        val htmlContent = doc.html()
        val episodePattern = Regex(
            """\{"episodeId":"(\d+)","number":(\d+),"title":"([^"]*?)","longTitle":"([^"]*?)","cover":"([^"]*?)"\}"""
        )
        val matches = episodePattern.findAll(htmlContent)
        for (match in matches) {
            val episodeId = match.groupValues[1]
            val number = match.groupValues[2].toIntOrNull() ?: continue
            val epTitle = match.groupValues[4].ifBlank { match.groupValues[3] }
            val cover = match.groupValues[5]

            episodes.add(
                newEpisode("$episodeId") {
                    this.name = "Tập $number - $epTitle"
                    this.episode = number
                    this.posterUrl = cover
                }
            )
        }

        // Deduplicate by episode number
        val uniqueEpisodes = episodes.distinctBy { it.episode }

        // Try to get alternate name from JSON-LD
        val alternateName = Regex(""""alternateName"\s*:\s*"([^"]+)"""")
            .find(htmlContent)?.groupValues?.get(1)

        val showTitle = if (!alternateName.isNullOrBlank() && alternateName != title) {
            "$title ($alternateName)"
        } else {
            title
        }

        return newAnimeLoadResponse(showTitle, url, TvType.Anime) {
            this.posterUrl = poster
            this.plot = description
            this.tags = genres
            addEpisodes(DubStatus.Subbed, uniqueEpisodes)
        }
    }

    // --- Load Links (Video Sources) ---

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val episodeId = data

        val response = app.get(
            "$API_BASE/v1/episodes/${episodeId}/play",
            headers = mapOf(
                "Referer" to "$mainUrl/",
                "Accept" to "application/json"
            )
        )

        val playResp = try {
            AppUtils.parseJson<PlayResponse>(response.text)
        } catch (e: Exception) {
            null
        }

        if (playResp == null) return false

        // The API might return data at top level or nested in playData
        val videoUrl = playResp.videoUrl
            ?: playResp.playData?.videoUrl
        val audioUrl = playResp.audioUrl
            ?: playResp.playData?.audioUrl
        val proxyVideoUrl = playResp.proxyVideoUrl
            ?: playResp.playData?.proxyVideoUrl
        val proxyAudioUrl = playResp.proxyAudioUrl
            ?: playResp.playData?.proxyAudioUrl

        if (playResp.error != null && videoUrl == null && proxyVideoUrl == null) {
            return false
        }

        // Add direct stream (Akamai CDN - higher quality, may be geo-restricted)
        if (!videoUrl.isNullOrBlank()) {
            callback(
                ExtractorLink(
                    source = name,
                    name = "$name Direct",
                    url = videoUrl,
                    referer = "$mainUrl/",
                    quality = Qualities.P1080.value,
                    isM3u8 = videoUrl.contains(".m3u8"),
                    headers = mapOf("Referer" to "$mainUrl/")
                )
            )
        }

        // Add proxy stream (fallback, always works)
        if (!proxyVideoUrl.isNullOrBlank() && proxyVideoUrl != videoUrl) {
            callback(
                ExtractorLink(
                    source = name,
                    name = "$name Proxy",
                    url = proxyVideoUrl,
                    referer = "$mainUrl/",
                    quality = Qualities.P1080.value,
                    isM3u8 = proxyVideoUrl.contains(".m3u8"),
                    headers = mapOf("Referer" to "$mainUrl/")
                )
            )
        }

        // Handle subtitles from cues - convert to WebVTT
        val cues = playResp.cues
        if (!cues.isNullOrEmpty()) {
            val vtt = buildString {
                appendLine("WEBVTT")
                appendLine()
                for (cue in cues) {
                    appendLine("${formatVttTime(cue.from)} --> ${formatVttTime(cue.to)}")
                    appendLine(cue.content)
                    appendLine()
                }
            }
            // CloudStream supports data URI subtitles
            subtitleCallback(
                SubtitleFile(
                    lang = "Vietnamese",
                    url = "data:text/vtt;base64,${base64Encode(vtt.toByteArray())}"
                )
            )
        }

        return true
    }

    // --- Helpers ---

    private fun String.encodeUri(): String {
        return java.net.URLEncoder.encode(this, "UTF-8")
    }

    private fun formatVttTime(seconds: Double): String {
        val totalMs = (seconds * 1000).toLong()
        val hrs = totalMs / 3600000
        val mins = (totalMs % 3600000) / 60000
        val secs = (totalMs % 60000) / 1000
        val ms = totalMs % 1000
        return "%02d:%02d:%02d.%03d".format(hrs, mins, secs, ms)
    }

    private fun base64Encode(bytes: ByteArray): String {
        return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }
}
