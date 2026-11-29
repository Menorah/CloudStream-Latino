package com.menorah.pelishaxpro

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addTMDbId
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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jsoup.Jsoup
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class PelishaxProProvider : MainAPI() {
    override var mainUrl = PelishaxProMarkup.MAIN_URL
    override var name = "PelishaxPro"
    override var lang = "es-419"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.Anime,
        TvType.AnimeMovie,
    )

    override val getMainPageTimeoutMs: Long? = 45_000L
    override val searchTimeoutMs: Long? = 30_000L
    override val quickSearchTimeoutMs: Long? = 15_000L
    override val loadTimeoutMs: Long? = 45_000L
    override val loadLinksTimeoutMs: Long? = 45_000L

    override val mainPage = mainPageOf(
        mainPage("/movies", "Últimas Películas"),
        mainPage("/series", "Últimas Series"),
        mainPage("/animes", "Últimos Animes"),
        mainPage("home:popular", "Popular en PelisHax"),
        mainPage("/tv", "Últimos Episodios", horizontalImages = true),
        mainPage("/proximo?type=series", "En Emisión (Series)"),
        mainPage("/proximo?type=animes", "En Emisión (Anime)"),
        mainPage("/genres/10769", "CAM"),
        mainPage("/genres/28", "Acción"),
        mainPage("/genres/16", "Animación"),
        mainPage("/genres/12", "Aventura"),
        mainPage("/genres/878", "Ciencia Ficción"),
        mainPage("/genres/35", "Comedia"),
        mainPage("/genres/80", "Crimen"),
        mainPage("/genres/99", "Documental"),
        mainPage("/genres/18", "Drama"),
        mainPage("/genres/10751", "Familia"),
        mainPage("/genres/14", "Fantasía"),
        mainPage("/genres/36", "Historia"),
        mainPage("/genres/10774", "K-Drama"),
        mainPage("/genres/9648", "Misterio"),
        mainPage("/genres/10749", "Romance"),
        mainPage("/genres/53", "Suspenso"),
        mainPage("/genres/27", "Terror"),
        mainPage("/network/213", "Netflix"),
        mainPage("/network/2744", "Prime Video"),
        mainPage("/network/2739", "Disney+"),
        mainPage("/network/2743", "HBO MAX"),
        mainPage("/network/2748", "Apple TV+"),
        mainPage("/network/2746", "Paramount+"),
        mainPage("/network/2741", "Crunchyroll"),
    )

    private companion object {
        const val CACHE_TTL_MS = 120_000L
    }

    private data class CachedHtml(val text: String, val storedAtMs: Long)

    private val htmlCache = ConcurrentHashMap<String, CachedHtml>()
    private val nextRequestAllowedAtMs = AtomicLong(0L)
    private val siteGate = Semaphore(4)

    private val siteHeaders = mapOf(
        "User-Agent" to PelishaxProMarkup.DEFAULT_USER_AGENT,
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
            htmlCache[url]?.let { cached ->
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
                    if (htmlCache.size > 96) htmlCache.clear()
                    htmlCache[url] = CachedHtml(text, System.currentTimeMillis())
                }
                return text
            }
            if (attempt < 2) {
                delay(if (retryWaitMs > 0) retryWaitMs else 600L * (attempt + 1))
            }
        }
        return null
    }

    private fun PelishaxCatalogCard.toSearchResponse(): SearchResponse {
        return when (kind) {
            PelishaxMediaKind.MOVIE, PelishaxMediaKind.ANIME_MOVIE ->
                newMovieSearchResponse(
                    title,
                    url,
                    if (kind == PelishaxMediaKind.ANIME_MOVIE) TvType.AnimeMovie else TvType.Movie,
                ) {
                    this.posterUrl = this@toSearchResponse.posterUrl
                    this.year = this@toSearchResponse.year
                    this@toSearchResponse.rating?.let { this.score = Score.from10(it) }
                }

            PelishaxMediaKind.ANIME ->
                newAnimeSearchResponse(title, url, TvType.Anime) {
                    this.posterUrl = this@toSearchResponse.posterUrl
                    this.year = this@toSearchResponse.year
                    this@toSearchResponse.rating?.let { this.score = Score.from10(it) }
                }

            PelishaxMediaKind.SERIES, PelishaxMediaKind.EPISODE ->
                newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                    this.posterUrl = this@toSearchResponse.posterUrl
                    this.year = this@toSearchResponse.year
                    this@toSearchResponse.rating?.let { this.score = Score.from10(it) }
                }
        }
    }

    private fun defaultKindForPath(data: String): PelishaxMediaKind = when {
        data.startsWith("/animes", ignoreCase = true) || "type=animes" in data.lowercase(Locale.ROOT) -> PelishaxMediaKind.ANIME
        data.startsWith("/series", ignoreCase = true) || "type=series" in data.lowercase(Locale.ROOT) -> PelishaxMediaKind.SERIES
        data.startsWith("/tv", ignoreCase = true) -> PelishaxMediaKind.EPISODE
        else -> PelishaxMediaKind.MOVIE
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (request.data == "home:popular") {
            if (page > 1) return newHomePageResponse(request, emptyList(), hasNext = false)
            val html = getText("$mainUrl/") ?: return newHomePageResponse(request, emptyList(), hasNext = false)
            val items = PelishaxProMarkup.parseHomePopular(Jsoup.parse(html, "$mainUrl/"), mainUrl)
            return newHomePageResponse(request, items.map { it.toSearchResponse() }, hasNext = false)
        }

        if (request.data.startsWith("/proximo", ignoreCase = true) && page > 1) {
            return newHomePageResponse(request, emptyList(), hasNext = false)
        }

        val targetUrl = PelishaxProMarkup.buildPagedUrl(request.data, page, mainUrl)
        val html = getText(targetUrl) ?: return newHomePageResponse(request, emptyList(), hasNext = false)
        val parsed = PelishaxProMarkup.parseCatalogPage(
            doc = Jsoup.parse(html, targetUrl),
            currentPage = page,
            base = mainUrl,
            defaultKind = defaultKindForPath(request.data),
        )
        return newHomePageResponse(
            request = request,
            list = parsed.items.map { it.toSearchResponse() },
            hasNext = parsed.hasNext,
        )
    }

    private suspend fun fetchTypedSearch(
        endpoint: String,
        defaultKind: PelishaxMediaKind,
        query: String,
        page: Int,
        timeoutSec: Long,
        useCache: Boolean,
    ): PelishaxCatalogPage {
        val url = PelishaxProMarkup.buildSearchUrl(endpoint, query, page, mainUrl)
        val html = getText(url, timeoutSec = timeoutSec, useCache = useCache)
            ?: return PelishaxCatalogPage(emptyList(), hasNext = false)
        return PelishaxProMarkup.parseCatalogPage(
            doc = Jsoup.parse(html, url),
            currentPage = page,
            base = mainUrl,
            defaultKind = defaultKind,
        )
    }

    private suspend fun runCombinedSearch(query: String, page: Int, timeoutSec: Long, useCache: Boolean): PelishaxCatalogPage =
        coroutineScope {
            val moviesDef = async { fetchTypedSearch("/movies", PelishaxMediaKind.MOVIE, query, page, timeoutSec, useCache) }
            val seriesDef = async { fetchTypedSearch("/series", PelishaxMediaKind.SERIES, query, page, timeoutSec, useCache) }
            val animesDef = async { fetchTypedSearch("/animes", PelishaxMediaKind.ANIME, query, page, timeoutSec, useCache) }

            val pages = listOf(moviesDef.await(), seriesDef.await(), animesDef.await())
            val combined = mutableListOf<PelishaxCatalogCard>()
            val seen = HashSet<String>()
            val maxSize = pages.maxOfOrNull { it.items.size } ?: 0
            for (i in 0 until maxSize) {
                for (p in pages) {
                    val card = p.items.getOrNull(i) ?: continue
                    val key = card.url.trimEnd('/').lowercase(Locale.ROOT)
                    if (seen.add(key)) combined += card
                }
            }
            PelishaxCatalogPage(items = combined, hasNext = pages.any { it.hasNext })
        }

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return newSearchResponseList(emptyList(), hasNext = false)
        val pageResult = runCombinedSearch(trimmed, page, timeoutSec = 14L, useCache = false)
        return newSearchResponseList(pageResult.items.map { it.toSearchResponse() }, hasNext = pageResult.hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse>? = search(query, 1)?.items

    override suspend fun quickSearch(query: String): List<SearchResponse>? {
        val trimmed = query.trim()
        if (trimmed.length < 2) return emptyList()
        return runCombinedSearch(trimmed, page = 1, timeoutSec = 10L, useCache = true)
            .items
            .map { it.toSearchResponse() }
    }

    override suspend fun load(url: String): LoadResponse? {
        val resolved = PelishaxProMarkup.resolveUrl(mainUrl, url) ?: return null
        val html = getText(resolved) ?: return null
        val detail = PelishaxProMarkup.parseDetail(Jsoup.parse(html, resolved), resolved, mainUrl) ?: return null

        // If opened from an episode card (/tv/{id}/{s}/{e}), promote to its parent series/anime detail
        if (detail.kind == PelishaxMediaKind.EPISODE && !detail.parentSeriesUrl.isNullOrBlank()) {
            val parentHtml = getText(detail.parentSeriesUrl)
            if (!parentHtml.isNullOrBlank()) {
                val parentDetail = PelishaxProMarkup.parseDetail(
                    Jsoup.parse(parentHtml, detail.parentSeriesUrl),
                    detail.parentSeriesUrl,
                    mainUrl,
                )
                if (parentDetail != null && (parentDetail.episodes.isNotEmpty() || parentDetail.kind != PelishaxMediaKind.MOVIE)) {
                    return buildLoadResponse(parentDetail)
                }
            }
        }

        return buildLoadResponse(detail)
    }

    private suspend fun buildLoadResponse(detail: PelishaxDetail): LoadResponse {
        val recResponses = detail.recommendations
            .filter { it.url.trimEnd('/') != detail.url.trimEnd('/') }
            .map { it.toSearchResponse() }

        return when (detail.kind) {
            PelishaxMediaKind.SERIES, PelishaxMediaKind.ANIME -> {
                val tvType = if (detail.kind == PelishaxMediaKind.ANIME) TvType.Anime else TvType.TvSeries
                val csEpisodes: List<Episode> = detail.episodes.map { ep ->
                    newEpisode(url = ep.url, fix = false, initializer = {
                        this.name = ep.title
                        this.season = ep.season
                        this.episode = ep.episode
                        this.posterUrl = ep.posterUrl ?: detail.posterUrl
                        this.description = ep.description
                    })
                }
                val seasonNamesList = detail.seasonNumbers.map { s -> SeasonData(s, "Temporada $s", s) }
                newTvSeriesLoadResponse(detail.title, detail.url, tvType, csEpisodes) {
                    this.comingSoon = csEpisodes.isEmpty()
                    this.posterUrl = detail.posterUrl
                    this.backgroundPosterUrl = detail.backdropUrl
                    this.plot = detail.plot
                    this.year = detail.year
                    detail.rating?.let { this.score = Score.from10(it) }
                    if (detail.genres.isNotEmpty()) this.tags = detail.genres
                    detail.tmdbId?.let { addTMDbId(it) }
                    if (recResponses.isNotEmpty()) this.recommendations = recResponses
                    if (seasonNamesList.isNotEmpty()) this.seasonNames = seasonNamesList
                }
            }

            PelishaxMediaKind.MOVIE, PelishaxMediaKind.ANIME_MOVIE, PelishaxMediaKind.EPISODE -> {
                val tvType = if (detail.kind == PelishaxMediaKind.ANIME_MOVIE) TvType.AnimeMovie else TvType.Movie
                val dataRef = if (detail.comingSoon || detail.servers.isEmpty()) {
                    ""
                } else {
                    PelishaxProMarkup.encodeLoadTarget(PelishaxLoadTarget(detail.url, detail.servers))
                }
                newMovieLoadResponse(detail.title, detail.url, tvType, dataRef) {
                    this.comingSoon = dataRef.isEmpty()
                    this.posterUrl = detail.posterUrl
                    this.backgroundPosterUrl = detail.backdropUrl
                    this.plot = detail.plot
                    this.year = detail.year
                    this.duration = detail.durationMinutes
                    detail.rating?.let { this.score = Score.from10(it) }
                    if (detail.genres.isNotEmpty()) this.tags = detail.genres
                    detail.tmdbId?.let { addTMDbId(it) }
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
        val target = PelishaxProMarkup.parseLoadTarget(data, mainUrl) ?: return false
        val pageReferer = target.pageUrl

        var servers = target.servers
        if (servers.isEmpty()) {
            val html = getText(pageReferer, useCache = false) ?: return false
            val doc = Jsoup.parse(html, pageReferer)
            servers = PelishaxProMarkup.parseServerItems(doc)
        }
        if (servers.isEmpty()) return false

        val emitted = AtomicBoolean(false)
        val seen = Collections.synchronizedSet(mutableSetOf<String>())
        val lock = Any()

        val safeSubCallback: (SubtitleFile) -> Unit = { sub ->
            if (seen.add("SUB|${sub.url}")) {
                synchronized(lock) { subtitleCallback(sub) }
            }
        }

        servers.amap { server ->
            PelishaxExtractorDispatcher.extractServer(
                server = server,
                pageReferer = pageReferer,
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
