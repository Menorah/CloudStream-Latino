package com.menorah.allcalidad

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SeasonData
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AllCalidadProvider : MainAPI() {
    override var mainUrl = AllCalidadApi.BASE
    override var name = "AllCalidad"
    override var lang = "mx"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.Anime,
        TvType.AnimeMovie,
    )

    override val getMainPageTimeoutMs: Long? = 75_000L
    override val searchTimeoutMs: Long? = 45_000L
    override val quickSearchTimeoutMs: Long? = 25_000L
    override val loadTimeoutMs: Long? = 60_000L
    override val loadLinksTimeoutMs: Long? = 60_000L

    override val mainPage = mainPageOf(
        "slider:movies" to "Estrenos",
        "latest" to "Novedades",
        "listing:movies" to "Películas",
        "listing:tvshows" to "Series",
        "listing:animes" to "Animes",
        "tops:all" to "Tendencias",
        "tops:movies" to "Top películas",
        "tops:tvshows" to "Top series",
        "tops:animes" to "Top animes",
        "genre:26" to "Acción",
        "genre:51" to "Animación",
        "genre:25" to "Aventura",
        "genre:27" to "Ciencia ficción",
        "genre:216" to "Comedia",
        "genre:135" to "Crimen",
        "genre:156" to "Drama",
        "genre:52" to "Familia",
        "genre:109" to "Fantasía",
        "genre:273" to "Misterio",
        "genre:239" to "Romance",
        "genre:295" to "Suspense",
        "genre:447" to "Terror",
        "genre:182" to "Western",
        "year:78389" to "Estrenos 2026",
        "year:62146" to "Estrenos 2025",
        "year:1241" to "Estrenos 2024",
    )

    private val vimeosExtractor = AllCalidadVimeosExtractor()
    private val videoappExtractor = AllCalidadVideoappExtractor()
    private val genericExtractor = AllCalidadGenericExtractor()

    @Volatile
    private var genreCatalog: Map<Int, AllCalidadTax> = AllCalidadApi.DEFAULT_GENRES.associateBy { it.id }

    @Volatile
    private var taxonomyLoaded = false

    private val apiHeaders = mapOf(
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "es-MX,es;q=0.9,en;q=0.8",
        "Referer" to "${AllCalidadApi.BASE}/",
        "user-agent" to ALLCALIDAD_UA,
    )

    private suspend fun getJson(url: String, referer: String = "${AllCalidadApi.BASE}/"): String {
        require(AllCalidadApi.siteUrl(url)) { "Dirección fuera de AllCalidad" }
        val headers = apiHeaders + mapOf("Referer" to referer)
        var lastError: Throwable? = null
        for (attempt in 0 until 3) {
            try {
                val response = app.get(url, headers = headers, timeout = 25L)
                if (response.isSuccessful) return response.text
                lastError = IllegalStateException("AllCalidad respondió HTTP ${response.code}.")
                if (response.code !in 429..599) break
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastError = error
            }
            if (attempt < 2) delay(400L * (attempt + 1))
        }
        throw IllegalStateException(lastError?.message ?: "AllCalidad no devolvió datos.")
    }

    private suspend fun ensureTaxonomy() {
        if (taxonomyLoaded) return
        taxonomyLoaded = true
        runCatching {
            val response = app.get(
                "${AllCalidadApi.BASE}/home/",
                headers = mapOf(
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language" to "es-MX,es;q=0.9,en;q=0.8",
                    "user-agent" to ALLCALIDAD_UA,
                ),
                timeout = 20L,
            )
            if (!response.isSuccessful) return@runCatching
            val (genres, _) = AllCalidadApi.parseSiteConfigTaxonomies(response.text)
            if (genres.isNotEmpty()) genreCatalog = genres.associateBy { it.id }
        }
    }

    private fun genreNames(ids: List<Int>): List<String> {
        if (ids.isEmpty()) return emptyList()
        val catalog = genreCatalog
        return ids.mapNotNull { catalog[it]?.name }.distinct()
    }

    private fun AllCalidadCard.toSearchResponse(): SearchResponse {
        val poster = poster
        val year = year
        val rating = rating
        return when (postType) {
            AllCalidadApi.MOVIES -> newMovieSearchResponse(title, url, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
                rating?.let { this.score = Score.from10(it) }
            }

            AllCalidadApi.ANIMES -> newTvSeriesSearchResponse(title, url, TvType.Anime) {
                this.posterUrl = poster
                this.year = year
                rating?.let { this.score = Score.from10(it) }
            }

            else -> newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = year
                rating?.let { this.score = Score.from10(it) }
            }
        }
    }

    private fun AllCalidadEpisode.toEpisode(posterFallback: String?): Episode = newEpisode(
        url = dataUrl,
        initializer = {
            name = "Episodio ${this@toEpisode.number}"
            season = this@toEpisode.season
            episode = this@toEpisode.number
            posterUrl = this@toEpisode.poster ?: posterFallback
            description = this@toEpisode.overview
            runTime = this@toEpisode.durationMinutes
            score = this@toEpisode.rating?.let { Score.from10(it) }
        },
        fix = false,
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val data = request.data.trim()
        val pageNumber = page.coerceAtLeast(1)
        return when {
            data.startsWith("slider:") -> {
                if (pageNumber > 1) return newHomePageResponse(request, emptyList(), hasNext = false)
                val type = data.substringAfter("slider:").trim().ifBlank { AllCalidadApi.MOVIES }
                val cards = AllCalidadApi.parsePostList(getJson(AllCalidadApi.buildSlidersUrl(type)))
                newHomePageResponse(request, cards.map { it.toSearchResponse() }, hasNext = false)
            }

            data.startsWith("tops:") -> {
                if (pageNumber > 1) return newHomePageResponse(request, emptyList(), hasNext = false)
                val type = data.substringAfter("tops:").trim().ifBlank { AllCalidadApi.ALL_TYPES }
                val postTypes = if (type == "all") AllCalidadApi.ALL_TYPES else type
                val cards = AllCalidadApi.parsePostList(getJson(AllCalidadApi.buildTopsUrl(postTypes)))
                newHomePageResponse(request, cards.map { it.toSearchResponse() }, hasNext = false)
            }

            data.startsWith("genre:") -> {
                val genreId = data.substringAfter("genre:").trim().toIntOrNull()
                val parsed = if (genreId == null) {
                    AllCalidadPage.empty()
                } else {
                    AllCalidadApi.parseListing(
                        getJson(AllCalidadApi.buildListingUrl(AllCalidadApi.ALL_TYPES, pageNumber, genreIds = listOf(genreId))),
                    )
                }
                newHomePageResponse(request, parsed.items.map { it.toSearchResponse() }, hasNext = parsed.hasNext)
            }

            data.startsWith("year:") -> {
                val yearId = data.substringAfter("year:").trim().toIntOrNull()
                val parsed = if (yearId == null) {
                    AllCalidadPage.empty()
                } else {
                    AllCalidadApi.parseListing(
                        getJson(AllCalidadApi.buildListingUrl(AllCalidadApi.ALL_TYPES, pageNumber, yearIds = listOf(yearId))),
                    )
                }
                newHomePageResponse(request, parsed.items.map { it.toSearchResponse() }, hasNext = parsed.hasNext)
            }

            data.startsWith("listing:") -> {
                val type = data.substringAfter("listing:").trim().ifBlank { AllCalidadApi.ALL_TYPES }
                val parsed = AllCalidadApi.parseListing(getJson(AllCalidadApi.buildListingUrl(type, pageNumber)))
                newHomePageResponse(request, parsed.items.map { it.toSearchResponse() }, hasNext = parsed.hasNext)
            }

            else -> {
                val parsed = AllCalidadApi.parseListing(
                    getJson(AllCalidadApi.buildListingUrl(AllCalidadApi.ALL_TYPES, pageNumber)),
                )
                newHomePageResponse(request, parsed.items.map { it.toSearchResponse() }, hasNext = parsed.hasNext)
            }
        }
    }

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return newSearchResponseList(emptyList(), hasNext = false)
        val parsed = AllCalidadApi.parseListing(getJson(AllCalidadApi.buildSearchUrl(trimmed, page.coerceAtLeast(1))))
        return newSearchResponseList(parsed.items.map { it.toSearchResponse() }, hasNext = parsed.hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse>? = search(query, 1)?.items

    override suspend fun quickSearch(query: String): List<SearchResponse>? {
        val trimmed = query.trim()
        if (trimmed.length < 2) return emptyList()
        val url = AllCalidadApi.buildSearchUrl(trimmed, 1, pageSize = 12)
        val parsed = runCatching { AllCalidadApi.parseListing(getJson(url)) }.getOrNull()
            ?: return emptyList()
        return parsed.items.map { it.toSearchResponse() }
    }

    override suspend fun load(url: String): LoadResponse? {
        val (postType, slug) = AllCalidadApi.parseContentUrl(url) ?: return null
        runCatching { ensureTaxonomy() }
        val detail = AllCalidadApi.parseSingle(
            getJson(AllCalidadApi.buildSingleUrl(postType, slug)),
            postType,
        ) ?: return null

        val tags = genreNames(detail.genreIds)

        if (AllCalidadApi.isMovieType(detail.postType)) {
            return newMovieLoadResponse(
                detail.title,
                detail.url,
                TvType.Movie,
                AllCalidadApi.playerDataUrl(detail.id),
            ) {
                posterUrl = detail.poster
                backgroundPosterUrl = detail.backdrop
                logoUrl = detail.logo
                plot = detail.overview
                year = detail.year
                duration = detail.durationMinutes
                if (tags.isNotEmpty()) this.tags = tags
                score = Score.from10(detail.rating)
                addTrailer(detail.trailerUrl)
            }
        }

        val episodes = runCatching { loadEpisodes(detail.id) }.getOrDefault(emptyList())
        if (episodes.isEmpty()) {
            val hasDirectEmbeds = runCatching {
                AllCalidadApi.parsePlayer(getJson(AllCalidadApi.buildPlayerUrl(detail.id))).isNotEmpty()
            }.getOrDefault(false)
            if (!hasDirectEmbeds) return null
            val singleType = if (AllCalidadApi.isAnimeType(detail.postType)) TvType.AnimeMovie else TvType.Movie
            return newMovieLoadResponse(
                detail.title,
                detail.url,
                singleType,
                AllCalidadApi.playerDataUrl(detail.id),
            ) {
                posterUrl = detail.poster
                backgroundPosterUrl = detail.backdrop
                logoUrl = detail.logo
                plot = detail.overview
                year = detail.year
                duration = detail.durationMinutes
                if (tags.isNotEmpty()) this.tags = tags
                score = Score.from10(detail.rating)
                addTrailer(detail.trailerUrl)
            }
        }

        val tvType = if (AllCalidadApi.isAnimeType(detail.postType)) TvType.Anime else TvType.TvSeries
        val episodeItems = episodes.map { it.toEpisode(detail.poster) }
        val seasonNames = episodes.asSequence()
            .map { it.season }
            .filter { it > 0 }
            .distinct()
            .sorted()
            .map { season -> SeasonData(season, "Temporada $season", season) }
            .toList()

        return newTvSeriesLoadResponse(detail.title, detail.url, tvType, episodeItems) {
            posterUrl = detail.poster
            backgroundPosterUrl = detail.backdrop
            logoUrl = detail.logo
            plot = detail.overview
            year = detail.year
            duration = detail.durationMinutes
            if (tags.isNotEmpty()) this.tags = tags
            score = Score.from10(detail.rating)
            if (seasonNames.isNotEmpty()) this.seasonNames = seasonNames
            addTrailer(detail.trailerUrl)
        }
    }

    private suspend fun loadEpisodes(showId: Long): List<AllCalidadEpisode> {
        if (showId <= 0L) return emptyList()
        return AllCalidadApi.parseEpisodes(getJson(AllCalidadApi.buildEpisodesUrl(showId)))
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val postId = AllCalidadApi.parsePlayerPostId(data) ?: resolvePostIdFromSiteUrl(data)
        val embeds = when {
            postId != null -> runCatching { loadEmbeds(postId) }.getOrDefault(emptyList())
            else -> emptyList()
        }.ifEmpty {
            // Respaldo: las fichas y los enlaces profundos (/episodio/..., /temporada/...)
            // escriben los reproductores directamente en el HTML.
            if (AllCalidadApi.siteUrl(data)) {
                runCatching { embedsFromSitePage(data) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
        }
        if (embeds.isEmpty()) return false

        val pageReferer = "${AllCalidadApi.BASE}/"
        val emitted = AtomicBoolean(false)
        val emittedCount = AtomicInteger(0)
        val seen = Collections.synchronizedSet(mutableSetOf<String>())
        val lock = Any()

        val safeSubtitle: (SubtitleFile) -> Unit = { subtitle ->
            synchronized(lock) { subtitleCallback(subtitle) }
        }
        val safeLink: (ExtractorLink) -> Unit = { link ->
            val key = "${link.url}|${link.name}|${link.quality}"
            if (seen.add(key)) {
                synchronized(lock) {
                    emitted.set(true)
                    emittedCount.incrementAndGet()
                    callback(link)
                }
            }
        }

        embeds.amap { embed ->
            val host = embed.server.lowercase()
            try {
                when {
                    host.contains("vimeos") -> vimeosExtractor.extract(
                        url = embed.url,
                        referer = pageReferer,
                        displayName = AllCalidadApi.formatSourceLabel(embed, "Vimeos"),
                        qualityLabel = embed.qualityTag,
                        subtitleCallback = safeSubtitle,
                        callback = safeLink,
                    )

                    host.contains("videoapp") -> videoappExtractor.extract(
                        url = embed.url,
                        referer = pageReferer,
                        displayName = AllCalidadApi.formatSourceLabel(embed, "Videoapp"),
                        qualityLabel = embed.qualityTag,
                        subtitleCallback = safeSubtitle,
                        callback = safeLink,
                    )

                    else -> {
                        val before = emittedCount.get()
                        runCatching {
                            genericExtractor.extract(
                                url = embed.url,
                                referer = pageReferer,
                                displayName = AllCalidadApi.formatSourceLabel(embed, hostName(embed)),
                                qualityLabel = embed.qualityTag,
                                subtitleCallback = safeSubtitle,
                                callback = safeLink,
                            )
                        }
                        if (emittedCount.get() == before) {
                            loadExtractor(embed.url, pageReferer, safeSubtitle, safeLink)
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                // Un servidor caído no debe impedir que se emitan los demás.
            }
        }

        return emitted.get()
    }

    private suspend fun loadEmbeds(postId: Long): List<AllCalidadEmbed> {
        val direct = AllCalidadApi.parsePlayer(getJson(AllCalidadApi.buildPlayerUrl(postId)))
        if (direct.isNotEmpty()) return direct
        // Un id de serie/anime no expone embeds: se usa el primer episodio disponible.
        val firstEpisode = runCatching { loadEpisodes(postId) }.getOrDefault(emptyList()).firstOrNull()
            ?: return emptyList()
        return AllCalidadApi.parsePlayer(getJson(AllCalidadApi.buildPlayerUrl(firstEpisode.id)))
    }

    private fun hostName(embed: AllCalidadEmbed): String =
        embed.server.ifBlank { "Recomendado" }
            .removeSuffix(".one").removeSuffix(".zip").removeSuffix(".net")
            .replaceFirstChar { it.uppercase() }

    private suspend fun embedsFromSitePage(url: String): List<AllCalidadEmbed> {
        require(AllCalidadApi.siteUrl(url)) { "Dirección fuera de AllCalidad" }
        val response = app.get(
            url,
            headers = mapOf(
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                "Accept-Language" to "es-MX,es;q=0.9,en;q=0.8",
                "user-agent" to ALLCALIDAD_UA,
            ),
            timeout = 25L,
        )
        if (!response.isSuccessful) return emptyList()
        return AllCalidadApi.parseEmbedUrlsFromHtml(response.text).map { embedUrl ->
            AllCalidadEmbed(
                url = embedUrl,
                languageTag = "Idioma no indicado",
                qualityTag = null,
                server = runCatching { java.net.URI(embedUrl).host.orEmpty().removePrefix("www.") }.getOrDefault(""),
            )
        }
    }

    private suspend fun resolvePostIdFromSiteUrl(data: String): Long? {
        val (postType, slug) = AllCalidadApi.parseContentUrl(data) ?: return null
        val detail = runCatching {
            AllCalidadApi.parseSingle(getJson(AllCalidadApi.buildSingleUrl(postType, slug)), postType)
        }.getOrNull() ?: return null
        return detail.id
    }
}
