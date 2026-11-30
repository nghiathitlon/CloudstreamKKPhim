package com.kkphim

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.fasterxml.jackson.annotation.JsonProperty

class KKPhimProvider : MainAPI() {
    override var mainUrl = "https://phimapi.com"
    override var name = "KKPhim"
    override val hasMainPage = true
    override var lang = "vi"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.Anime,
        TvType.AsianDrama
    )

    companion object {
        private const val IMG_CDN = "https://phimimg.com"
    }

    // --- Data classes ---

    data class ApiListResponse(
        @JsonProperty("status") val status: Any?,
        @JsonProperty("data") val data: ApiListData?
    )

    data class ApiListData(
        @JsonProperty("items") val items: List<ApiMovieItem>?,
        @JsonProperty("params") val params: ApiParams?,
        @JsonProperty("titlePage") val titlePage: String?,
        @JsonProperty("APP_DOMAIN_CDN_IMAGE") val cdnImage: String?
    )

    data class ApiParams(
        @JsonProperty("pagination") val pagination: ApiPagination?
    )

    data class ApiPagination(
        @JsonProperty("totalItems") val totalItems: Int?,
        @JsonProperty("totalItemsPerPage") val totalItemsPerPage: Int?,
        @JsonProperty("currentPage") val currentPage: Int?,
        @JsonProperty("totalPages") val totalPages: Int?
    )

    data class ApiMovieItem(
        @JsonProperty("_id") val id: String?,
        @JsonProperty("name") val name: String?,
        @JsonProperty("slug") val slug: String?,
        @JsonProperty("origin_name") val originName: String?,
        @JsonProperty("type") val type: String?,
        @JsonProperty("thumb_url") val thumbUrl: String?,
        @JsonProperty("poster_url") val posterUrl: String?,
        @JsonProperty("year") val year: Int?,
        @JsonProperty("quality") val quality: String?,
        @JsonProperty("lang") val lang: String?,
        @JsonProperty("episode_current") val episodeCurrent: String?,
        @JsonProperty("category") val category: List<ApiCategory>?,
        @JsonProperty("country") val country: List<ApiCategory>?
    )

    data class ApiCategory(
        @JsonProperty("id") val id: String?,
        @JsonProperty("name") val name: String?,
        @JsonProperty("slug") val slug: String?
    )

    data class ApiDetailResponse(
        @JsonProperty("status") val status: Any?,
        @JsonProperty("movie") val movie: ApiMovieDetail?,
        @JsonProperty("episodes") val episodes: List<ApiServerGroup>?
    )

    data class ApiMovieDetail(
        @JsonProperty("_id") val id: String?,
        @JsonProperty("name") val name: String?,
        @JsonProperty("slug") val slug: String?,
        @JsonProperty("origin_name") val originName: String?,
        @JsonProperty("content") val content: String?,
        @JsonProperty("type") val type: String?,
        @JsonProperty("status") val status: String?,
        @JsonProperty("thumb_url") val thumbUrl: String?,
        @JsonProperty("poster_url") val posterUrl: String?,
        @JsonProperty("year") val year: Int?,
        @JsonProperty("quality") val quality: String?,
        @JsonProperty("lang") val lang: String?,
        @JsonProperty("episode_current") val episodeCurrent: String?,
        @JsonProperty("episode_total") val episodeTotal: Int?,
        @JsonProperty("time") val time: String?,
        @JsonProperty("actor") val actor: List<String>?,
        @JsonProperty("director") val director: List<String>?,
        @JsonProperty("category") val category: List<ApiCategory>?,
        @JsonProperty("country") val country: List<ApiCategory>?,
        @JsonProperty("trailer_url") val trailerUrl: String?
    )

    data class ApiServerGroup(
        @JsonProperty("server_name") val serverName: String?,
        @JsonProperty("server_data") val serverData: List<ApiEpisodeData>?
    )

    data class ApiEpisodeData(
        @JsonProperty("name") val name: String?,
        @JsonProperty("slug") val slug: String?,
        @JsonProperty("filename") val filename: String?,
        @JsonProperty("link_embed") val linkEmbed: String?,
        @JsonProperty("link_m3u8") val linkM3u8: String?
    )

    // --- Main Page ---

    override val mainPage = mainPageOf(
        "$mainUrl/v1/api/danh-sach/phim-moi-cap-nhat" to "Phim Mới Cập Nhật",
        "$mainUrl/v1/api/danh-sach/phim-bo" to "Phim Bộ",
        "$mainUrl/v1/api/danh-sach/phim-le" to "Phim Lẻ",
        "$mainUrl/v1/api/danh-sach/hoat-hinh" to "Hoạt Hình",
        "$mainUrl/v1/api/danh-sach/tv-shows" to "TV Shows"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = "${request.data}?page=$page"
        val response = app.get(url).text
        val parsed = AppUtils.parseJson<ApiListResponse>(response)
        val items = parsed.data?.items?.mapNotNull { it.toSearchResponse() } ?: emptyList()
        return newHomePageResponse(
            request.name,
            items,
            hasNext = (parsed.data?.params?.pagination?.currentPage ?: 1) <
                    (parsed.data?.params?.pagination?.totalPages ?: 1)
        )
    }

    // --- Search ---

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/v1/api/tim-kiem?keyword=${query}&limit=24"
        val response = app.get(url).text
        val parsed = AppUtils.parseJson<ApiListResponse>(response)
        return parsed.data?.items?.mapNotNull { it.toSearchResponse() } ?: emptyList()
    }

    // --- Load (Detail) ---

    override suspend fun load(url: String): LoadResponse {
        val slug = url.substringAfterLast("/")
        val response = app.get("$mainUrl/phim/$slug").text
        val parsed = AppUtils.parseJson<ApiDetailResponse>(response)
        val movie = parsed.movie ?: throw ErrorLoadingException("Không tìm thấy phim")

        val title = movie.name ?: "Unknown"
        val posterUrl = movie.posterUrl?.toFullImageUrl()
            ?: movie.thumbUrl?.toFullImageUrl()
        val description = movie.content?.replace(Regex("<[^>]*>"), "")?.trim()
        val genres = movie.category?.mapNotNull { it.name }
        val actors = movie.actor?.map { ActorData(Actor(it)) }
        val year = movie.year

        val tvType = when (movie.type) {
            "single" -> TvType.Movie
            "hoathinh" -> TvType.Anime
            else -> TvType.TvSeries
        }

        val episodes = mutableListOf<Episode>()
        parsed.episodes?.forEach { server ->
            server.serverData?.forEachIndexed { index, ep ->
                val epData = "${ep.linkM3u8 ?: ""}|||${ep.linkEmbed ?: ""}|||${server.serverName ?: name}"
                episodes.add(
                    newEpisode(epData) {
                        this.name = ep.name ?: "Tập ${index + 1}"
                        this.episode = index + 1
                    }
                )
            }
        }

        if (tvType == TvType.Movie) {
            val epData = if (episodes.isNotEmpty()) episodes.first().data else ""
            return newMovieLoadResponse(title, url, TvType.Movie, epData) {
                this.posterUrl = posterUrl
                this.plot = description
                this.tags = genres
                this.year = year
                this.actors = actors
            }
        }

        return newTvSeriesLoadResponse(title, url, tvType, episodes) {
            this.posterUrl = posterUrl
            this.plot = description
            this.tags = genres
            this.year = year
            this.actors = actors
        }
    }

    // --- Load Links ---

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val parts = data.split("|||")
        val m3u8Url = parts.getOrNull(0)?.trim() ?: ""
        val embedUrl = parts.getOrNull(1)?.trim() ?: ""
        val serverName = parts.getOrNull(2)?.trim() ?: name

        if (m3u8Url.isNotBlank()) {
            callback(
                ExtractorLink(
                    source = name,
                    name = "$name - $serverName",
                    url = m3u8Url,
                    referer = "",
                    quality = Qualities.P1080.value,
                    isM3u8 = true
                )
            )
        }

        if (embedUrl.isNotBlank() && embedUrl != m3u8Url) {
            val m3u8FromEmbed = extractM3u8FromEmbed(embedUrl)
            if (m3u8FromEmbed != null && m3u8FromEmbed != m3u8Url) {
                callback(
                    ExtractorLink(
                        source = name,
                        name = "$name - $serverName (Embed)",
                        url = m3u8FromEmbed,
                        referer = embedUrl,
                        quality = Qualities.P1080.value,
                        isM3u8 = true
                    )
                )
            }
        }

        return m3u8Url.isNotBlank() || embedUrl.isNotBlank()
    }

    // --- Helpers ---

    private fun ApiMovieItem.toSearchResponse(): SearchResponse? {
        val title = this.name ?: return null
        val slugUrl = this.slug ?: return null
        val poster = this.thumbUrl?.toFullImageUrl() ?: this.posterUrl?.toFullImageUrl()

        val tvType = when (this.type) {
            "single" -> TvType.Movie
            "hoathinh" -> TvType.Anime
            else -> TvType.TvSeries
        }

        return newMovieSearchResponse(title, slugUrl, tvType) {
            this.posterUrl = poster
            this.year = this@toSearchResponse.year
            this.quality = getSearchQuality(this@toSearchResponse.quality)
        }
    }

    private fun getSearchQuality(quality: String?): SearchQuality? {
        return when (quality?.uppercase()) {
            "FHD", "FULL HD", "1080P" -> SearchQuality.HD
            "HD", "720P" -> SearchQuality.HD
            "SD", "480P" -> SearchQuality.SD
            "CAM" -> SearchQuality.Cam
            else -> null
        }
    }

    private fun String.toFullImageUrl(): String {
        if (this.startsWith("http")) return this
        return "$IMG_CDN/$this"
    }

    private suspend fun extractM3u8FromEmbed(embedUrl: String): String? {
        return try {
            val urlParam = embedUrl.substringAfter("url=", "")
            if (urlParam.isNotBlank() && urlParam.contains(".m3u8")) {
                java.net.URLDecoder.decode(urlParam, "UTF-8")
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }
}
