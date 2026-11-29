package com.menorah.pelishaxpro

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

internal enum class PelishaxMediaKind {
    MOVIE,
    SERIES,
    ANIME,
    ANIME_MOVIE,
    EPISODE,
}

internal data class PelishaxCatalogCard(
    val title: String,
    val url: String,
    val posterUrl: String?,
    val kind: PelishaxMediaKind,
    val year: Int? = null,
    val rating: Double? = null,
)

internal data class PelishaxCatalogPage(
    val items: List<PelishaxCatalogCard>,
    val hasNext: Boolean,
)

internal data class PelishaxServerItem(
    val label: String,
    val url: String,
    val langTag: String,
)

internal data class PelishaxEpisodeEntry(
    val season: Int,
    val episode: Int,
    val url: String,
    val title: String? = null,
    val posterUrl: String? = null,
    val description: String? = null,
)

internal data class PelishaxDetail(
    val url: String,
    val title: String,
    val originalTitle: String?,
    val kind: PelishaxMediaKind,
    val posterUrl: String?,
    val backdropUrl: String?,
    val plot: String?,
    val year: Int?,
    val rating: Double?,
    val durationMinutes: Int?,
    val genres: List<String>,
    val tmdbId: String?,
    val comingSoon: Boolean,
    val servers: List<PelishaxServerItem>,
    val episodes: List<PelishaxEpisodeEntry>,
    val seasonNumbers: List<Int>,
    val parentSeriesUrl: String?,
    val recommendations: List<PelishaxCatalogCard>,
)

internal data class PelishaxLoadTarget(
    val pageUrl: String,
    val servers: List<PelishaxServerItem> = emptyList(),
)

internal data class PelishaxProximoEntry(
    @JsonProperty("id") val id: Int? = null,
    @JsonProperty("name") val name: String? = null,
    @JsonProperty("poster_path") val posterPath: String? = null,
    @JsonProperty("tmdb_id") val tmdbId: Long? = null,
)

internal object PelishaxProMarkup {
    const val MAIN_URL = "https://pelishaxpro.com"
    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    val jsonMapper = jacksonObjectMapper().apply {
        configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    }

    private val DOUBLE_TMDB_REGEX =
        Regex("""^https?://image\.tmdb\.org/t/p/[^/]+/(https?://.+)$""", RegexOption.IGNORE_CASE)
    private val YEAR_REGEX = Regex("""\b((?:19|20)\d{2})\b""")
    private val RATING_REGEX = Regex("""(\d+(?:[.,]\d+)?)""")
    private val INT_REGEX = Regex("""(\d+)""")
    private val SEASON_NUM_REGEX = Regex("""(?:Temporada|Temp\.?)\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val EPISODE_SE_REGEX = Regex("""Temporada\s*(\d+)\s*(?:,?\s*Episodio)?\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val TV_PATH_REGEX = Regex("""/tv/(\d+)/(\d+)/(\d+)""")
    private val MEDIA_ID_PATH_REGEX = Regex("""/(?:movies|series|animes)/(\d+)""")
    private val TMDB_LINK_REGEX = Regex("""themoviedb\.org/(?:movie|tv)/(\d+)""", RegexOption.IGNORE_CASE)
    private val BG_URL_REGEX = Regex("""url\(\s*['"]?([^'")\s]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)
    private val PAGE_PARAM_REGEX = Regex("""(?:[?&])page=(\d+)""")
    private val PROXIMO_TYPE_REGEX = Regex("""const\s+CURRENT_TYPE\s*=\s*["']([^"']+)["']""")
    private val PROXIMO_SHOWS_REGEX = Regex("""(?s)const\s+shows\s*=\s*(\[.*?\])\s*;""")
    private val OKRU_VIDEO_PATH_REGEX = Regex("""ok\.ru/video/(\d+)""", RegexOption.IGNORE_CASE)
    private val TARGET_PREFIX = "pelishax_target:"

    fun normalizeOkRuEmbedUrl(url: String): String {
        val match = OKRU_VIDEO_PATH_REGEX.find(url) ?: return url
        return "https://ok.ru/videoembed/${match.groupValues[1]}"
    }

    fun hostBaseUrl(url: String, fallback: String = MAIN_URL): String {
        val uri = runCatching { URI(url) }.getOrNull() ?: return fallback
        val scheme = uri.scheme?.takeIf { it.isNotBlank() } ?: return fallback
        val authority = uri.authority?.takeIf { it.isNotBlank() } ?: return fallback
        return "$scheme://$authority"
    }

    fun resolveUrl(base: String = MAIN_URL, raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty() || clean == "#" || clean.startsWith("javascript:", ignoreCase = true)) return null
        if (clean.startsWith("data:", ignoreCase = true)) return null
        val fixed = if (clean.startsWith("//")) "https:$clean" else clean
        val resolved = runCatching { URI(base.trimEnd('/') + "/").resolve(fixed).toString() }.getOrNull() ?: return null
        if (!resolved.startsWith("http://", ignoreCase = true) && !resolved.startsWith("https://", ignoreCase = true)) {
            return null
        }
        return normalizeSiteScheme(resolved, base)
    }

    private fun normalizeSiteScheme(url: String, base: String): String {
        val siteHost = runCatching { URI(base).host?.lowercase(Locale.ROOT) }.getOrNull() ?: return url
        val targetUri = runCatching { URI(url) }.getOrNull() ?: return url
        return if (targetUri.scheme.equals("http", ignoreCase = true) &&
            targetUri.host?.equals(siteHost, ignoreCase = true) == true
        ) {
            "https://${targetUri.rawAuthority}${targetUri.rawPath.orEmpty()}" +
                (targetUri.rawQuery?.let { "?$it" }.orEmpty())
        } else {
            url
        }
    }

    fun validExternalUrl(raw: String?): String? {
        val clean = raw?.trim()?.replace("\\/", "/").orEmpty()
        if (clean.isEmpty() || clean == "#" || clean.startsWith("javascript:", ignoreCase = true)) return null
        val candidate = when {
            clean.startsWith("//") -> "https:$clean"
            clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true) -> clean
            else -> return null
        }
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        if (uri.host.isNullOrBlank()) return null
        return candidate
    }

    fun normalizePosterUrl(base: String = MAIN_URL, raw: String?): String? {
        var clean = raw?.trim()?.replace("\\/", "/").orEmpty()
        if (clean.isEmpty() || clean.startsWith("data:", ignoreCase = true)) return null
        val lower = clean.lowercase(Locale.ROOT)
        if ("media_placeholder" in lower || "placehoder_episodes" in lower || "placeholder_episodes" in lower) {
            return null
        }

        // Site emits double TMDB prefixes like http://image.tmdb.org/t/p/w500/https://image.tmdb.org/t/p/...
        repeat(2) {
            val match = DOUBLE_TMDB_REGEX.matchEntire(clean) ?: return@repeat
            clean = match.groupValues[1].trim()
        }

        val resolved = resolveUrl(base, clean) ?: return null
        val resLower = resolved.lowercase(Locale.ROOT)
        if ("media_placeholder" in resLower || "placehoder_episodes" in resLower) return null
        return if (resLower.startsWith("http://image.tmdb.org/")) {
            "https://" + resolved.removePrefix("http://")
        } else {
            resolved
        }
    }

    fun extractImageAttr(img: Element?, base: String = MAIN_URL): String? {
        if (img == null) return null
        for (attr in listOf("data-src", "data-lazy-src", "data-original", "src")) {
            val value = img.attr(attr)
            val normalized = normalizePosterUrl(base, value)
            if (normalized != null) return normalized
        }
        return null
    }

    fun extractBackdropUrl(doc: Document, base: String = MAIN_URL): String? {
        val style = doc.selectFirst(".backdrop[style]")?.attr("style").orEmpty()
        val bgMatch = BG_URL_REGEX.find(style)?.groupValues?.getOrNull(1)
        normalizePosterUrl(base, bgMatch)?.let { return it }

        val og = doc.selectFirst("meta[property=og:image]")?.attr("content")
        normalizePosterUrl(base, og)?.let { return it }

        val tw = doc.selectFirst("meta[name=twitter:image]")?.attr("content")
        return normalizePosterUrl(base, tw)
    }

    fun extractYear(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        return YEAR_REGEX.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun parseRating(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val txt = RATING_REGEX.find(raw)?.groupValues?.getOrNull(1)?.replace(',', '.') ?: return null
        return txt.toDoubleOrNull()?.takeIf { it in 0.0..10.0 }
    }

    fun parseDurationMinutes(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        return INT_REGEX.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..1500 }
    }

    fun buildPagedUrl(pathOrUrl: String, page: Int, base: String = MAIN_URL): String {
        val cleanBase = resolveUrl(base, pathOrUrl) ?: "${base.trimEnd('/')}/"
        if (page <= 1) return cleanBase

        val uri = runCatching { URI(cleanBase) }.getOrNull() ?: return cleanBase
        val path = uri.rawPath.orEmpty()
        val query = uri.rawQuery

        if (query.isNullOrBlank()) {
            return if (path.equals("/movies", ignoreCase = true) ||
                path.equals("/series", ignoreCase = true) ||
                path.equals("/animes", ignoreCase = true)
            ) {
                "$cleanBase?search=&page=$page"
            } else {
                "$cleanBase?page=$page"
            }
        }

        val updatedQuery = if (PAGE_PARAM_REGEX.containsMatchIn("?$query")) {
            query.replace(Regex("""(^|&)page=\d+"""), "${'$'}1page=$page")
        } else {
            "$query&page=$page"
        }
        return "${uri.scheme}://${uri.rawAuthority}$path?$updatedQuery"
    }

    fun buildSearchUrl(endpoint: String, query: String, page: Int = 1, base: String = MAIN_URL): String {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val path = endpoint.trim().let { if (it.startsWith("/")) it else "/$it" }.trimEnd('/')
        val root = "${base.trimEnd('/')}$path?search=$encoded"
        return if (page > 1) "$root&page=$page" else root
    }

    fun inferKind(
        url: String?,
        badgeText: String? = null,
        genres: List<String> = emptyList(),
        fallback: PelishaxMediaKind = PelishaxMediaKind.MOVIE,
    ): PelishaxMediaKind {
        val lowerUrl = url.orEmpty().lowercase(Locale.ROOT)
        val lowerBadge = badgeText.orEmpty().trim().lowercase(Locale.ROOT)
        val hasAnimeGenre = genres.any { it.equals("Anime", ignoreCase = true) }

        return when {
            "/animes/" in lowerUrl -> if ("película" in lowerBadge || "movie" in lowerBadge) PelishaxMediaKind.ANIME_MOVIE else PelishaxMediaKind.ANIME
            "/series/" in lowerUrl -> if (hasAnimeGenre || lowerBadge == "anime") PelishaxMediaKind.ANIME else PelishaxMediaKind.SERIES
            "/tv/" in lowerUrl -> if (lowerBadge == "anime" || hasAnimeGenre) PelishaxMediaKind.ANIME else PelishaxMediaKind.EPISODE
            "/movies/" in lowerUrl -> if (hasAnimeGenre) PelishaxMediaKind.ANIME_MOVIE else PelishaxMediaKind.MOVIE
            lowerBadge == "anime" -> PelishaxMediaKind.ANIME
            lowerBadge.startsWith("serie") -> PelishaxMediaKind.SERIES
            lowerBadge.startsWith("movie") || lowerBadge.startsWith("película") -> PelishaxMediaKind.MOVIE
            else -> fallback
        }
    }

    private fun isValidCardTitle(title: String?): Boolean {
        val t = title?.trim().orEmpty()
        return t.isNotEmpty() && !t.equals("Cargando...", ignoreCase = true)
    }

    fun parseCatalogPage(
        doc: Document,
        currentPage: Int = 1,
        base: String = MAIN_URL,
        defaultKind: PelishaxMediaKind = PelishaxMediaKind.MOVIE,
    ): PelishaxCatalogPage {
        val items = mutableListOf<PelishaxCatalogCard>()
        val seenUrls = HashSet<String>()

        fun addCard(card: PelishaxCatalogCard) {
            val key = card.url.trimEnd('/').lowercase(Locale.ROOT)
            if (seenUrls.add(key)) items += card
        }

        // Layout 1: /movies, /series, /animes, /search (.card.movie-card-link)
        val linkCards = doc.select(".movie-grid .card.movie-card-link")
        for (card in linkCards) {
            val mainAnchor = card.selectFirst("a.movie-card[href]")
            val titleAnchor = card.selectFirst("h3.card__title a[href]")
            val href = mainAnchor?.attr("href")?.takeIf { it.isNotBlank() }
                ?: titleAnchor?.attr("href")?.takeIf { it.isNotBlank() }
                ?: continue
            val resolvedUrl = resolveUrl(base, href) ?: continue

            val img = card.selectFirst("img")
            val rawTitle = titleAnchor?.text()?.trim()?.takeIf { isValidCardTitle(it) }
                ?: img?.attr("alt")?.trim()?.takeIf { isValidCardTitle(it) }
                ?: continue
            val poster = extractImageAttr(img, base)
            val year = extractYear(card.selectFirst("span.movie-date-home, span.movie-date")?.text())
            val badge = card.selectFirst("span.movie-type")?.text()?.trim()
            val kind = inferKind(resolvedUrl, badge, fallback = defaultKind)
            addCard(PelishaxCatalogCard(rawTitle, resolvedUrl, poster, kind, year))
        }

        // Layout 2: /genres/{id}, /network/{id} (.movie-grid .movie-card not inside .card.movie-card-link)
        if (items.isEmpty()) {
            val genreCards = doc.select(".movie-grid .movie-card")
            for (card in genreCards) {
                if (card.parents().any { it.hasClass("movie-card-link") }) continue
                val anchor = if (card.tagName() == "a" && card.hasAttr("href")) card else card.selectFirst("a[href]") ?: continue
                val resolvedUrl = resolveUrl(base, anchor.attr("href")) ?: continue
                val img = card.selectFirst("img")
                val rawTitle = img?.attr("alt")?.trim()?.takeIf { isValidCardTitle(it) }
                    ?: card.selectFirst("h3, h2, .title")?.text()?.trim()?.takeIf { isValidCardTitle(it) }
                    ?: continue
                val poster = extractImageAttr(img, base)
                val badge = card.selectFirst(".type")?.text()?.trim()
                val kind = inferKind(resolvedUrl, badge, fallback = defaultKind)
                addCard(PelishaxCatalogCard(rawTitle, resolvedUrl, poster, kind))
            }
        }

        // Layout 3: /tv (Últimos Episodios -> .movie-grid-ep a.episode-link)
        if (items.isEmpty()) {
            val epLinks = doc.select(".movie-grid-ep a.episode-link[href]")
            for (epLink in epLinks) {
                val resolvedUrl = resolveUrl(base, epLink.attr("href")) ?: continue
                val baseTitle = epLink.selectFirst("h3, p")?.text()?.trim()?.takeIf { isValidCardTitle(it) } ?: continue
                val epBadge = epLink.selectFirst("span.episode-info")?.text()?.trim().orEmpty()
                val typeBadge = epLink.selectFirst("span.name-info")?.text()?.trim()
                val epLabel = formatCompactEpisodeTag(epBadge)
                val fullTitle = if (epLabel.isNotEmpty()) "$baseTitle · $epLabel" else baseTitle
                val poster = extractImageAttr(epLink.selectFirst("img"), base)
                val kind = inferKind(resolvedUrl, typeBadge, fallback = PelishaxMediaKind.EPISODE)
                addCard(PelishaxCatalogCard(fullTitle, resolvedUrl, poster, kind))
            }
        }

        // Layout 4: /proximo (hydrated #showsGrid .show-card OR inline `const shows = [...]` script)
        if (items.isEmpty()) {
            val showCards = doc.select("#showsGrid .show-card")
            for (card in showCards) {
                val anchor = card.selectFirst("a[href]") ?: continue
                val resolvedUrl = resolveUrl(base, anchor.attr("href")) ?: continue
                val rawTitle = card.selectFirst(".show-title")?.text()?.trim()?.takeIf { isValidCardTitle(it) }
                    ?: card.selectFirst("img")?.attr("alt")?.trim()?.takeIf { isValidCardTitle(it) }
                    ?: continue
                val poster = extractImageAttr(card.selectFirst("img"), base)
                val kind = inferKind(resolvedUrl, fallback = PelishaxMediaKind.SERIES)
                addCard(PelishaxCatalogCard(rawTitle, resolvedUrl, poster, kind))
            }
            if (items.isEmpty()) {
                parseProximoScriptItems(doc, base).forEach(::addCard)
            }
        }

        val hasNext = hasNextPage(doc, currentPage)
        return PelishaxCatalogPage(items = items, hasNext = hasNext)
    }

    private fun formatCompactEpisodeTag(raw: String): String {
        if (raw.isBlank()) return ""
        val match = Regex("""Temp\.?\s*(\d+)\s*[-–]\s*Ep\.?\s*(\d+)""", RegexOption.IGNORE_CASE).find(raw)
        if (match != null) {
            return "T${match.groupValues[1]} E${match.groupValues[2]}"
        }
        return raw.trim()
    }

    fun parseProximoScriptItems(doc: Document, base: String = MAIN_URL): List<PelishaxCatalogCard> {
        val scriptData = doc.select("script")
            .firstOrNull { "const shows" in it.data() && "CURRENT_TYPE" in it.data() }
            ?.data()
            ?: return emptyList()
        val rawType = PROXIMO_TYPE_REGEX.find(scriptData)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val segment = if (rawType.equals("animes", ignoreCase = true)) "animes" else "series"
        val jsonArr = PROXIMO_SHOWS_REGEX.find(scriptData)?.groupValues?.getOrNull(1) ?: return emptyList()
        val entries = runCatching {
            jsonMapper.readValue(jsonArr, object : TypeReference<List<PelishaxProximoEntry>>() {})
        }.getOrNull().orEmpty()

        val result = mutableListOf<PelishaxCatalogCard>()
        val seen = HashSet<String>()
        for (entry in entries) {
            val title = entry.name?.trim()?.takeIf { isValidCardTitle(it) } ?: continue
            val tmdbId = entry.tmdbId ?: entry.id?.toLong() ?: continue
            val url = "${base.trimEnd('/')}/$segment/$tmdbId"
            if (!seen.add(url)) continue
            val poster = normalizePosterUrl(base, entry.posterPath)
            val kind = if (segment == "animes") PelishaxMediaKind.ANIME else PelishaxMediaKind.SERIES
            result += PelishaxCatalogCard(title, url, poster, kind)
        }
        return result
    }

    fun parseHomePopular(doc: Document, base: String = MAIN_URL): List<PelishaxCatalogCard> {
        val items = mutableListOf<PelishaxCatalogCard>()
        val seen = HashSet<String>()

        fun addCard(card: PelishaxCatalogCard) {
            val key = card.url.trimEnd('/').lowercase(Locale.ROOT)
            if (seen.add(key)) items += card
        }

        // First collect "POPULAR EN PELISHAX" horizontal slider cards
        val headers = doc.select(".home-cont")
        for (hdr in headers) {
            val heading = hdr.selectFirst("h2")?.text()?.trim().orEmpty()
            if (!heading.contains("POPULAR", ignoreCase = true)) continue
            val slider = hdr.nextElementSibling() ?: continue
            for (anchor in slider.select("a.movie-card-slide[href]")) {
                val resolvedUrl = resolveUrl(base, anchor.attr("href")) ?: continue
                val img = anchor.selectFirst("img")
                val rawTitle = img?.attr("alt")?.trim()?.takeIf { isValidCardTitle(it) } ?: continue
                val poster = extractImageAttr(img, base)
                val year = extractYear(anchor.selectFirst("span.movie-date-home")?.text())
                val kind = inferKind(resolvedUrl)
                addCard(PelishaxCatalogCard(rawTitle, resolvedUrl, poster, kind, year))
            }
        }

        // Also enrich with carousel featured highlights at the top of home
        for (slideAnchor in doc.select(".carousel-slide .slide-content a[href]")) {
            val resolvedUrl = resolveUrl(base, slideAnchor.attr("href")) ?: continue
            val slide = slideAnchor.closest(".slide-content") ?: slideAnchor
            val title = slideAnchor.selectFirst("h1.movie-title-slide")?.text()?.trim()?.takeIf { isValidCardTitle(it) }
                ?: continue
            val slideWrapper = slide.parent()
            val poster = extractImageAttr(slideWrapper?.selectFirst("img.slide-image"), base)
            val metas = slideAnchor.select(".movie-meta .meta-item").map { it.text().trim() }
            val badge = metas.firstOrNull {
                it.equals("Serie", true) || it.equals("Movie", true) || it.equals("Anime", true)
            }
            val rating = metas.firstNotNullOfOrNull { txt ->
                if ("★" in txt || Regex("""^\d+[.,]\d+$""").matches(txt)) parseRating(txt) else null
            }
            val year = metas.firstNotNullOfOrNull(::extractYear)
            val kind = inferKind(resolvedUrl, badge)
            addCard(PelishaxCatalogCard(title, resolvedUrl, poster, kind, year, rating))
        }

        return items
    }

    fun hasNextPage(doc: Document, currentPage: Int): Boolean {
        val links = doc.select(".pagination a.page-link")
        if (links.isEmpty()) return false
        for (a in links) {
            val text = a.text().trim()
            if (text.contains("Siguiente", ignoreCase = true) || "»" in text) return true
            val href = a.attr("href")
            val pageNum = PAGE_PARAM_REGEX.find(href)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (pageNum != null && pageNum > currentPage) return true
        }
        return false
    }

    fun normalizeLanguageTag(rawLang: String?, itemText: String? = null, imgAlt: String? = null): String {
        val lang = rawLang?.trim().orEmpty()
        val lower = lang.lowercase(Locale.ROOT)
        val txtLower = itemText.orEmpty().lowercase(Locale.ROOT)
        val altLower = imgAlt.orEmpty().lowercase(Locale.ROOT)

        return when {
            "castellano" in lower || "españa" in lower || "spain" in lower -> "Castellano"
            "latino" in lower || "es-mx" in lower || "méxico" in lower || "mexico" in lower -> "Latino"
            "sub" in lower -> "Subtitulado"
            "japon" in lower -> "Japonés"
            "english" in lower || "ingl" in lower -> "Inglés"
            lang.isNotEmpty() -> lang.replace(Regex("""[^\p{L}\p{N}\s\-+]"""), "").trim().ifEmpty { "Latino" }
            "mex" in altLower || "- esp" in txtLower -> "Latino"
            "usa" in altLower || "- eng" in txtLower -> "Inglés"
            "jap" in altLower || "- jap" in txtLower -> "Japonés"
            else -> "Latino"
        }
    }

    fun parseServerItems(doc: Document): List<PelishaxServerItem> {
        val result = mutableListOf<PelishaxServerItem>()
        val seen = HashSet<Pair<String, String>>()
        for (li in doc.select("#server-list li.server-item[data-link]")) {
            val linkUrl = validExternalUrl(li.attr("data-link")) ?: continue
            val rawLang = li.attr("data-lang")
            val imgAlt = li.selectFirst("img")?.attr("alt")
            val labelText = li.text().replace(Regex("""\s+"""), " ").trim()
            val langTag = normalizeLanguageTag(rawLang, labelText, imgAlt)
            val key = linkUrl to langTag
            if (seen.add(key)) {
                result += PelishaxServerItem(label = labelText.ifEmpty { "Servidor" }, url = linkUrl, langTag = langTag)
            }
        }
        return result
    }

    private fun parseRecommendations(doc: Document, base: String): List<PelishaxCatalogCard> {
        val recs = mutableListOf<PelishaxCatalogCard>()
        val seen = HashSet<String>()
        for (anchor in doc.select(".related-movies-grid .related-movie-card a[href]")) {
            val resolvedUrl = resolveUrl(base, anchor.attr("href")) ?: continue
            if (!seen.add(resolvedUrl.trimEnd('/').lowercase(Locale.ROOT))) continue
            val img = anchor.selectFirst("img")
            val title = img?.attr("alt")?.trim()?.takeIf { isValidCardTitle(it) } ?: continue
            val poster = extractImageAttr(img, base)
            recs += PelishaxCatalogCard(title, resolvedUrl, poster, inferKind(resolvedUrl))
        }
        return recs
    }

    private fun extractDetailTitle(doc: Document, selector: String): String? {
        val raw = doc.selectFirst(selector)?.text()?.trim()?.takeIf { it.isNotBlank() }
        if (raw != null) return raw
        val docTitle = doc.title().trim()
        if (docTitle.isBlank()) return null
        return docTitle.replace(Regex("""\s*-\s*PELISHAX\s*$""", RegexOption.IGNORE_CASE), "").trim()
            .takeIf { it.isNotBlank() }
    }

    private fun extractTmdbId(doc: Document, pageUrl: String): String? {
        for (a in doc.select("a[href*=\"themoviedb.org/\"]")) {
            TMDB_LINK_REGEX.find(a.attr("href"))?.groupValues?.getOrNull(1)?.let { return it }
        }
        TV_PATH_REGEX.find(pageUrl)?.groupValues?.getOrNull(1)?.let { return it }
        MEDIA_ID_PATH_REGEX.find(pageUrl)?.groupValues?.getOrNull(1)?.let { return it }
        return null
    }

    fun parseDetail(doc: Document, pageUrl: String, base: String = MAIN_URL): PelishaxDetail? {
        val lowerPath = runCatching { URI(pageUrl).rawPath.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        val tvMatch = TV_PATH_REGEX.find(lowerPath)
        val isEpisodePage = tvMatch != null ||
            (doc.selectFirst(".movie-descriptionc .details") != null && doc.selectFirst("#server-list") != null)

        if (isEpisodePage) {
            val details = doc.selectFirst(".movie-descriptionc .details")
            val title = extractDetailTitle(doc, ".movie-descriptionc .info h1, .details h1, h1") ?: return null
            val originalTitle = details?.selectFirst(".info p")?.text()?.trim()?.takeIf { it.isNotBlank() }
            val poster = extractImageAttr(doc.selectFirst(".movie-descriptionc .poster img, .imagen-poster img"), base)
            val backdrop = extractBackdropUrl(doc, base)
            val plot = doc.selectFirst(".text-content p")?.text()?.trim()?.takeIf { it.isNotBlank() }
            val rating = parseRating(doc.selectFirst("span.rating")?.text())
            val year = extractYear(doc.selectFirst("span.release-date")?.text())
            val badgeType = doc.selectFirst("span.name-s-a")?.text()?.trim()
            val tmdbId = extractTmdbId(doc, pageUrl)

            var parentSeriesUrl: String? = resolveUrl(
                base,
                doc.selectFirst(".navigation-buttons a.center-button[href]")?.attr("href"),
            )
            if (parentSeriesUrl == null && tvMatch != null) {
                val id = tvMatch.groupValues[1]
                val parentSeg = if (badgeType.equals("Anime", ignoreCase = true)) "animes" else "series"
                parentSeriesUrl = "${base.trimEnd('/')}/$parentSeg/$id"
            }

            val servers = parseServerItems(doc)
            val sNum = tvMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 1
            val eNum = tvMatch?.groupValues?.getOrNull(3)?.toIntOrNull() ?: 1
            val singleEp = if (servers.isNotEmpty()) {
                listOf(
                    PelishaxEpisodeEntry(
                        season = sNum,
                        episode = eNum,
                        url = pageUrl,
                        title = "Episodio $eNum",
                        posterUrl = poster,
                        description = plot,
                    ),
                )
            } else {
                emptyList()
            }

            return PelishaxDetail(
                url = pageUrl,
                title = title,
                originalTitle = originalTitle,
                kind = PelishaxMediaKind.EPISODE,
                posterUrl = poster,
                backdropUrl = backdrop,
                plot = plot,
                year = year,
                rating = rating,
                durationMinutes = null,
                genres = emptyList(),
                tmdbId = tmdbId,
                comingSoon = servers.isEmpty(),
                servers = servers,
                episodes = singleEp,
                seasonNumbers = if (singleEp.isNotEmpty()) listOf(sNum) else emptyList(),
                parentSeriesUrl = parentSeriesUrl,
                recommendations = emptyList(),
            )
        }

        val isSeriesLike = "/series/" in lowerPath ||
            "/animes/" in lowerPath ||
            doc.selectFirst(".episode-list, h1#serieTitle, strong.total-seasons") != null

        val title = extractDetailTitle(doc, "h1#serieTitle, .details h1, h1") ?: return null
        val details = doc.selectFirst(".details")
        val originalTitle = details?.selectFirst("> p:not(.movie-genres):not(:has(span.rating)):not(:has(strong))")
            ?.text()?.trim()?.takeIf { it.isNotBlank() && !it.equals(title, ignoreCase = true) }
        val poster = extractImageAttr(doc.selectFirst(".imagen-poster img"), base)
        val backdrop = extractBackdropUrl(doc, base)
        val plot = doc.selectFirst(".text-content p")?.text()?.trim()?.takeIf { it.isNotBlank() }
        val rating = parseRating(doc.selectFirst("span.rating")?.text())
        val year = extractYear(doc.selectFirst("span.release-date")?.text())
        val duration = parseDurationMinutes(doc.selectFirst("span.runtime")?.text())
        val genres = doc.select("p.movie-genres a").mapNotNull { it.text().trim().takeIf(String::isNotEmpty) }
        val tmdbId = extractTmdbId(doc, pageUrl)
        val recommendations = parseRecommendations(doc, base)

        if (isSeriesLike) {
            val seasonIdToNumber = linkedMapOf<String, Int>()
            for (opt in doc.select("select.form-control option[value]")) {
                val idKey = opt.attr("value").trim()
                val sNum = SEASON_NUM_REGEX.find(opt.text())?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: INT_REGEX.find(opt.text())?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (idKey.isNotEmpty() && sNum != null) {
                    seasonIdToNumber[idKey] = sNum
                }
            }

            val episodes = mutableListOf<PelishaxEpisodeEntry>()
            val seenEpKeys = HashSet<Pair<Int, Int>>()
            val seasonContainers = doc.select("div.episode-list")

            for ((cIdx, container) in seasonContainers.withIndex()) {
                val containerId = container.id().removePrefix("season-").trim()
                val fallbackSeason = seasonIdToNumber[containerId] ?: (cIdx + 1)

                for ((epIdx, anchor) in container.select("a[href]").withIndex()) {
                    val epUrl = resolveUrl(base, anchor.attr("href")) ?: continue
                    val pathMatch = TV_PATH_REGEX.find(epUrl)
                    val strongText = anchor.selectFirst(".episode-info-detalle strong, strong")?.text().orEmpty()
                    val textMatch = EPISODE_SE_REGEX.find(strongText)

                    val sNum = pathMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
                        ?: textMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
                        ?: fallbackSeason
                    val eNum = pathMatch?.groupValues?.getOrNull(3)?.toIntOrNull()
                        ?: textMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
                        ?: (epIdx + 1)

                    if (!seenEpKeys.add(sNum to eNum)) continue
                    val epImg = anchor.selectFirst("img")
                    val epPoster = extractImageAttr(epImg, base)
                    val epAltTitle = epImg?.attr("alt")?.trim()?.let { alt ->
                        if (alt.startsWith("Poster de ", ignoreCase = true)) {
                            alt.substringAfter("Poster de ", "").trim().takeIf { it.isNotEmpty() }
                        } else {
                            null
                        }
                    }
                    val epDesc = anchor.selectFirst("p.two-lines, p")?.text()?.trim()?.takeIf { it.isNotBlank() }
                    episodes += PelishaxEpisodeEntry(
                        season = sNum,
                        episode = eNum,
                        url = epUrl,
                        title = epAltTitle,
                        posterUrl = epPoster,
                        description = epDesc,
                    )
                }
            }

            episodes.sortWith(compareBy({ it.season }, { it.episode }))
            val seasonNums = episodes.map { it.season }.distinct().sorted()
            val kind = inferKind(pageUrl, genres = genres, fallback = PelishaxMediaKind.SERIES)

            return PelishaxDetail(
                url = pageUrl,
                title = title,
                originalTitle = originalTitle,
                kind = kind,
                posterUrl = poster,
                backdropUrl = backdrop,
                plot = plot,
                year = year,
                rating = rating,
                durationMinutes = duration,
                genres = genres,
                tmdbId = tmdbId,
                comingSoon = episodes.isEmpty(),
                servers = emptyList(),
                episodes = episodes,
                seasonNumbers = seasonNums,
                parentSeriesUrl = null,
                recommendations = recommendations,
            )
        }

        val servers = parseServerItems(doc)
        val kind = inferKind(pageUrl, genres = genres, fallback = PelishaxMediaKind.MOVIE)
        return PelishaxDetail(
            url = pageUrl,
            title = title,
            originalTitle = originalTitle,
            kind = kind,
            posterUrl = poster,
            backdropUrl = backdrop,
            plot = plot,
            year = year,
            rating = rating,
            durationMinutes = duration,
            genres = genres,
            tmdbId = tmdbId,
            comingSoon = servers.isEmpty(),
            servers = servers,
            episodes = emptyList(),
            seasonNumbers = emptyList(),
            parentSeriesUrl = null,
            recommendations = recommendations,
        )
    }

    fun encodeLoadTarget(target: PelishaxLoadTarget): String {
        return TARGET_PREFIX + jsonMapper.writeValueAsString(target)
    }

    fun parseLoadTarget(data: String, base: String = MAIN_URL): PelishaxLoadTarget? {
        val trimmed = data.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith(TARGET_PREFIX)) {
            val rawJson = trimmed.removePrefix(TARGET_PREFIX)
            val parsed = runCatching { jsonMapper.readValue(rawJson, PelishaxLoadTarget::class.java) }.getOrNull()
            if (parsed != null) {
                val resolvedPage = resolveUrl(base, parsed.pageUrl) ?: base
                val validServers = parsed.servers.mapNotNull { srv ->
                    validExternalUrl(srv.url)?.let { srv.copy(url = it) }
                }
                return PelishaxLoadTarget(resolvedPage, validServers)
            }
        }
        val resolved = resolveUrl(base, trimmed) ?: return null
        return PelishaxLoadTarget(pageUrl = resolved)
    }
}
