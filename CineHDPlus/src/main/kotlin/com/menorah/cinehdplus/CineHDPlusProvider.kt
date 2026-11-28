package com.menorah.cinehdplus

import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbUrl
import com.lagradost.cloudstream3.LoadResponse.Companion.addTMDbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SeasonData
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.addDate
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPage
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jsoup.Jsoup
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class CineHDPlusProvider : MainAPI() {
    override var mainUrl = CineHDPlusMarkup.MAIN_URL
    override var name = "CineHDPlus"
    override var lang = "es-419"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.AnimeMovie,
        TvType.Anime,
    )

    override val getMainPageTimeoutMs: Long? = 45_000L
    override val searchTimeoutMs: Long? = 30_000L
    override val quickSearchTimeoutMs: Long? = 15_000L
    override val loadTimeoutMs: Long? = 45_000L
    override val loadLinksTimeoutMs: Long? = 45_000L

    override val mainPage = mainPageOf(
        mainPage("${CineHDPlusMarkup.MAIN_URL}/peliculas/", "Películas"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/series/", "Series"),
        mainPage("home:episodes", "Episodios Recientes", horizontalImages = true),
        mainPage("popular:movies", "Películas Populares"),
        mainPage("popular:tvshows", "Series Populares"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/colecciones/", "Colecciones"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/idioma/latino/", "Español Latino"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/idioma/castellano/", "Castellano"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/idioma/ingles/", "Subtitulado"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/genero/accion/", "Acción"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/genero/animacion/", "Animación"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/genero/anime/", "Anime"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/genero/aventura/", "Aventura"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/genero/ciencia-ficcion/", "Ciencia Ficción"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/genero/comedia/", "Comedia"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/genero/crimen/", "Crimen"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/genero/drama/", "Drama"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/genero/fantasia/", "Fantasía"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/genero/misterio/", "Misterio"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/genero/romance/", "Romance"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/genero/suspense/", "Suspenso"),
        mainPage("${CineHDPlusMarkup.MAIN_URL}/genero/terror/", "Terror"),
    )

    private companion object {
        const val CACHE_TTL_MS = 120_000L
    }

    private data class CachedText(val text: String, val storedAtMs: Long)

    private val textCache = ConcurrentHashMap<String, CachedText>()
    private val nextRequestAllowedAtMs = AtomicLong(0L)
    private val siteGate = Semaphore(4)

    private val siteHeaders = mapOf(
        "User-Agent" to CineHDPlusMarkup.DEFAULT_USER_AGENT,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "es-419,es;q=0.9,en;q=0.8",
        "Referer" to "$mainUrl/",
    )

    private suspend fun getText(
        url: String,
        referer: String = "$mainUrl/",
        timeoutSec: Long = 16L,
        useCache: Boolean = true,
    ): String? {
        val now = System.currentTimeMillis()
        if (useCache) {
            textCache[url]?.let { cached ->
                if (now - cached.storedAtMs < CACHE_TTL_MS) return cached.text
            }
        }

        for (attempt in 0..2) {
            val waitMs = nextRequestAllowedAtMs.get() - System.currentTimeMillis()
            if (waitMs > 0) delay(waitMs)

            var retryWaitMs = 0L
            val text = try {
                siteGate.withPermit {
                    val cooldown = nextRequestAllowedAtMs.get() - System.currentTimeMillis()
                    if (cooldown > 0) delay(cooldown)
                    nextRequestAllowedAtMs.updateAndGet { prev -> maxOf(prev, System.currentTimeMillis() + 60L) }
                    val res = app.get(url, referer = referer, headers = siteHeaders, timeout = timeoutSec)
                    when {
                        res.isSuccessful -> res.text
                        res.code == 429 || res.code in 500..599 -> {
                            val retrySec = res.headers["Retry-After"]?.trim()?.toLongOrNull()
                            retryWaitMs = ((retrySec?.times(1000L)) ?: (1000L * (attempt + 1))).coerceIn(700L, 4500L)
                            nextRequestAllowedAtMs.updateAndGet { prev ->
                                maxOf(prev, System.currentTimeMillis() + retryWaitMs)
                            }
                            null
                        }
                        else -> null
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                retryWaitMs = 500L * (attempt + 1)
                null
            }

            if (text != null) {
                if (useCache) {
                    if (textCache.size > 96) textCache.clear()
                    textCache[url] = CachedText(text, System.currentTimeMillis())
                }
                return text
            }
            if (attempt < 2) {
                delay(if (retryWaitMs > 0) retryWaitMs else 600L * (attempt + 1))
            }
        }
        return null
    }

    private fun CineHDCatalogCard.toSearchResponse(forceAnime: Boolean = false): SearchResponse {
        val effectiveKind = when {
            forceAnime && kind == CineHDMediaKind.MOVIE -> CineHDMediaKind.ANIME_MOVIE
            forceAnime && kind == CineHDMediaKind.SERIES -> CineHDMediaKind.ANIME
            else -> kind
        }
        return when (effectiveKind) {
            CineHDMediaKind.SERIES, CineHDMediaKind.COLLECTION, CineHDMediaKind.EPISODE ->
                newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                    this.posterUrl = this@toSearchResponse.posterUrl
                    this.year = this@toSearchResponse.year
                    this@toSearchResponse.rating?.let { this.score = Score.from10(it) }
                }

            CineHDMediaKind.ANIME ->
                newAnimeSearchResponse(title, url, TvType.Anime) {
                    this.posterUrl = this@toSearchResponse.posterUrl
                    this.year = this@toSearchResponse.year
                    this@toSearchResponse.rating?.let { this.score = Score.from10(it) }
                }

            CineHDMediaKind.ANIME_MOVIE ->
                newMovieSearchResponse(title, url, TvType.AnimeMovie) {
                    this.posterUrl = this@toSearchResponse.posterUrl
                    this.year = this@toSearchResponse.year
                    this@toSearchResponse.rating?.let { this.score = Score.from10(it) }
                }

            CineHDMediaKind.MOVIE ->
                newMovieSearchResponse(title, url, TvType.Movie) {
                    this.posterUrl = this@toSearchResponse.posterUrl
                    this.year = this@toSearchResponse.year
                    this@toSearchResponse.rating?.let { this.score = Score.from10(it) }
                }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        when (request.data) {
            "home:episodes" -> {
                if (page > 1) return newHomePageResponse(request, emptyList(), hasNext = false)
                val html = getText("$mainUrl/") ?: return newHomePageResponse(request, emptyList(), hasNext = false)
                val cards = CineHDPlusMarkup.parseHomeRecentEpisodes(Jsoup.parse(html, "$mainUrl/"))
                return newHomePageResponse(request, cards.map { it.toSearchResponse() }, hasNext = false)
            }
            "popular:movies" -> {
                if (page > 1) return newHomePageResponse(request, emptyList(), hasNext = false)
                val target = "$mainUrl/populares/"
                val html = getText(target) ?: return newHomePageResponse(request, emptyList(), hasNext = false)
                val cards = CineHDPlusMarkup.parsePopularSection(Jsoup.parse(html, target), "Películas más populares")
                return newHomePageResponse(request, cards.map { it.toSearchResponse() }, hasNext = false)
            }
            "popular:tvshows" -> {
                if (page > 1) return newHomePageResponse(request, emptyList(), hasNext = false)
                val target = "$mainUrl/populares/"
                val html = getText(target) ?: return newHomePageResponse(request, emptyList(), hasNext = false)
                val cards = CineHDPlusMarkup.parsePopularSection(Jsoup.parse(html, target), "Series más populares")
                return newHomePageResponse(request, cards.map { it.toSearchResponse() }, hasNext = false)
            }
        }

        val targetUrl = CineHDPlusMarkup.buildPagedUrl(request.data, page)
        val html = getText(targetUrl) ?: return newHomePageResponse(request, emptyList(), hasNext = false)
        val parsed = CineHDPlusMarkup.parseCatalogPage(Jsoup.parse(html, targetUrl), page)
        val isAnimeTab = request.data.contains("/genero/anime", ignoreCase = true)
        return newHomePageResponse(
            request,
            parsed.items.map { it.toSearchResponse(forceAnime = isAnimeTab) },
            hasNext = parsed.hasNext,
        )
    }

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return newSearchResponseList(emptyList(), hasNext = false)
        val searchUrl = CineHDPlusMarkup.buildSearchUrl(trimmed, page)
        val html = getText(searchUrl, useCache = false)
        if (!html.isNullOrBlank()) {
            val parsed = CineHDPlusMarkup.parseSearchPage(Jsoup.parse(html, searchUrl), page)
            if (parsed.items.isNotEmpty() || page > 1) {
                return newSearchResponseList(parsed.items.map { it.toSearchResponse() }, hasNext = parsed.hasNext)
            }
        }
        if (page == 1) {
            val apiUrl = CineHDPlusMarkup.buildQuickSearchApiUrl(trimmed)
            val json = getText(apiUrl, timeoutSec = 10L, useCache = false)
            if (!json.isNullOrBlank()) {
                val cards = CineHDPlusMarkup.parseQuickSearchJson(json)
                return newSearchResponseList(cards.map { it.toSearchResponse() }, hasNext = false)
            }
        }
        return newSearchResponseList(emptyList(), hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse>? = search(query, 1)?.items

    override suspend fun quickSearch(query: String): List<SearchResponse>? {
        val trimmed = query.trim()
        if (trimmed.length < 2) return emptyList()
        val apiUrl = CineHDPlusMarkup.buildQuickSearchApiUrl(trimmed)
        val json = getText(apiUrl, timeoutSec = 10L, useCache = true)
        if (!json.isNullOrBlank()) {
            val apiCards = CineHDPlusMarkup.parseQuickSearchJson(json)
            if (apiCards.isNotEmpty()) return apiCards.map { it.toSearchResponse() }
        }
        val searchUrl = CineHDPlusMarkup.buildSearchUrl(trimmed, 1)
        val html = getText(searchUrl, timeoutSec = 10L, useCache = true) ?: return emptyList()
        return CineHDPlusMarkup.parseSearchPage(Jsoup.parse(html, searchUrl), 1).items.map { it.toSearchResponse() }
    }

    override suspend fun load(url: String): LoadResponse? {
        val resolved = CineHDPlusMarkup.resolveUrl(mainUrl, url) ?: return null
        val html = getText(resolved) ?: return null
        val detail = CineHDPlusMarkup.parseDetail(Jsoup.parse(html, resolved), resolved)

        // If user clicked a standalone episode card (from Home -> Episodios Recientes), promote to parent TV series
        if (detail.kind == CineHDMediaKind.EPISODE && !detail.parentSeriesUrl.isNullOrBlank()) {
            val seriesHtml = getText(detail.parentSeriesUrl)
            if (!seriesHtml.isNullOrBlank()) {
                val seriesDetail = CineHDPlusMarkup.parseDetail(
                    Jsoup.parse(seriesHtml, detail.parentSeriesUrl),
                    detail.parentSeriesUrl,
                )
                return buildLoadResponse(seriesDetail)
            }
        }

        return buildLoadResponse(detail)
    }

    private suspend fun buildLoadResponse(detail: CineHDDetailData): LoadResponse {
        val actorData = detail.actors.map { ActorData(Actor(it)) }
        val recResponses = detail.recommendations
            .filter { it.url.trimEnd('/') != detail.url.trimEnd('/') }
            .map { it.toSearchResponse() }

        when (detail.kind) {
            CineHDMediaKind.MOVIE, CineHDMediaKind.ANIME_MOVIE, CineHDMediaKind.EPISODE -> {
                val tvType = if (detail.kind == CineHDMediaKind.ANIME_MOVIE) TvType.AnimeMovie else TvType.Movie
                val hasEmbeds = detail.serverTabs.isNotEmpty()
                return newMovieLoadResponse(detail.title, detail.url, tvType, if (hasEmbeds) detail.url else "") {
                    this.comingSoon = !hasEmbeds
                    this.posterUrl = detail.posterUrl
                    this.backgroundPosterUrl = detail.backdropUrl
                    this.plot = detail.plot
                    this.year = detail.year
                    this.duration = detail.durationMinutes
                    detail.rating?.let { this.score = Score.from10(it) }
                    if (detail.tags.isNotEmpty()) this.tags = detail.tags
                    if (actorData.isNotEmpty()) this.actors = actorData
                    detail.imdbUrl?.let { addImdbUrl(it) }
                    detail.tmdbId?.let { addTMDbId(it) }
                    detail.trailerUrl?.let { addTrailer(it) }
                    if (recResponses.isNotEmpty()) this.recommendations = recResponses
                }
            }

            CineHDMediaKind.SERIES, CineHDMediaKind.ANIME -> {
                val tvType = if (detail.kind == CineHDMediaKind.ANIME) TvType.Anime else TvType.TvSeries
                val csEpisodes: List<Episode> = detail.episodes.map { ep ->
                    newEpisode(url = ep.url, fix = false, initializer = {
                        this.name = ep.title
                        this.season = ep.season
                        this.episode = ep.episode
                        this.posterUrl = ep.posterUrl ?: detail.posterUrl
                        ep.dateIso?.let { this.addDate(it) }
                    })
                }
                val seasonNamesList = detail.seasons.map { s -> SeasonData(s.season, s.name, s.season) }
                return newTvSeriesLoadResponse(detail.title, detail.url, tvType, csEpisodes) {
                    this.comingSoon = csEpisodes.isEmpty()
                    this.posterUrl = detail.posterUrl
                    this.backgroundPosterUrl = detail.backdropUrl
                    this.plot = detail.plot
                    this.year = detail.year
                    detail.rating?.let { this.score = Score.from10(it) }
                    if (detail.tags.isNotEmpty()) this.tags = detail.tags
                    if (actorData.isNotEmpty()) this.actors = actorData
                    detail.imdbUrl?.let { addImdbUrl(it) }
                    detail.tmdbId?.let { addTMDbId(it) }
                    detail.trailerUrl?.let { addTrailer(it) }
                    if (recResponses.isNotEmpty()) this.recommendations = recResponses
                    if (seasonNamesList.isNotEmpty()) this.seasonNames = seasonNamesList
                }
            }

            CineHDMediaKind.COLLECTION -> {
                val csItems: List<Episode> = detail.collectionItems.map { item ->
                    newEpisode(url = item.url, fix = false, initializer = {
                        this.name = item.title
                        this.season = 1
                        this.episode = item.episode
                        this.posterUrl = item.posterUrl ?: detail.posterUrl
                    })
                }
                return newTvSeriesLoadResponse(detail.title, detail.url, TvType.TvSeries, csItems) {
                    this.comingSoon = csItems.isEmpty()
                    this.posterUrl = detail.posterUrl
                    this.backgroundPosterUrl = detail.backdropUrl
                    this.plot = detail.plot
                    this.year = detail.year
                    if (recResponses.isNotEmpty()) this.recommendations = recResponses
                }
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val targetUrl = CineHDPlusMarkup.resolveUrl(mainUrl, data) ?: return false
        val html = getText(targetUrl, useCache = false) ?: return false
        val doc = Jsoup.parse(html, targetUrl)
        var tabs = CineHDPlusMarkup.parseServerTabs(doc)

        // If a collection item points to a series page without direct server tabs, pick first episode tabs
        if (tabs.isEmpty() && targetUrl.contains("/series-tv-", ignoreCase = true)) {
            val detail = CineHDPlusMarkup.parseDetail(doc, targetUrl)
            val firstEpUrl = detail.episodes.firstOrNull()?.url
            if (!firstEpUrl.isNullOrBlank()) {
                val epHtml = getText(firstEpUrl, useCache = false)
                if (!epHtml.isNullOrBlank()) {
                    tabs = CineHDPlusMarkup.parseServerTabs(Jsoup.parse(epHtml, firstEpUrl))
                }
            }
        }
        if (tabs.isEmpty()) return false

        val emitted = AtomicBoolean(false)
        val seen = Collections.synchronizedSet(mutableSetOf<String>())
        val lock = Any()

        val safeSubCallback: (SubtitleFile) -> Unit = { sub ->
            if (seen.add("SUB|${sub.url}")) {
                synchronized(lock) { subtitleCallback(sub) }
            }
        }

        tabs.amap { tab ->
            CineHDExtractorDispatcher.resolveAndExtract(
                tab = tab,
                pageReferer = targetUrl,
                subtitleCallback = safeSubCallback,
            ) { link ->
                if (seen.add("${link.url}|${link.name}")) {
                    synchronized(lock) {
                        emitted.set(true)
                        callback(link)
                    }
                }
            }
        }

        return emitted.get()
    }
}
