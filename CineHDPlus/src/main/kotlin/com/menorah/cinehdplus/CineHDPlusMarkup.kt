package com.menorah.cinehdplus

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

internal enum class CineHDMediaKind {
    MOVIE,
    SERIES,
    EPISODE,
    COLLECTION,
    ANIME_MOVIE,
    ANIME,
}

internal data class CineHDCatalogCard(
    val title: String,
    val url: String,
    val posterUrl: String? = null,
    val year: Int? = null,
    val rating: Double? = null,
    val quality: String? = null,
    val kind: CineHDMediaKind = CineHDMediaKind.MOVIE,
) {
    val isSeriesLike: Boolean
        get() = kind == CineHDMediaKind.SERIES ||
            kind == CineHDMediaKind.ANIME ||
            kind == CineHDMediaKind.COLLECTION
}

internal data class CineHDCatalogPage(
    val items: List<CineHDCatalogCard>,
    val hasNext: Boolean,
    val nextUrl: String? = null,
)

internal data class CineHDEpisodeEntry(
    val season: Int,
    val episode: Int,
    val title: String,
    val url: String,
    val posterUrl: String? = null,
    val dateIso: String? = null,
)

internal data class CineHDSeasonEntry(
    val season: Int,
    val name: String,
    val posterUrl: String? = null,
)

internal data class CineHDServerTab(
    val url: String,
    val domain: String,
    val lang: String,
    val quality: String? = null,
)

internal data class CineHDDetailData(
    val kind: CineHDMediaKind,
    val title: String,
    val originalTitle: String? = null,
    val url: String,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val year: Int? = null,
    val durationMinutes: Int? = null,
    val rating: Double? = null,
    val plot: String? = null,
    val tags: List<String> = emptyList(),
    val actors: List<String> = emptyList(),
    val imdbUrl: String? = null,
    val tmdbId: String? = null,
    val trailerUrl: String? = null,
    val parentSeriesUrl: String? = null,
    val seasons: List<CineHDSeasonEntry> = emptyList(),
    val episodes: List<CineHDEpisodeEntry> = emptyList(),
    val collectionItems: List<CineHDEpisodeEntry> = emptyList(),
    val serverTabs: List<CineHDServerTab> = emptyList(),
    val recommendations: List<CineHDCatalogCard> = emptyList(),
) {
    val isSeriesLike: Boolean
        get() = kind == CineHDMediaKind.SERIES ||
            kind == CineHDMediaKind.ANIME ||
            kind == CineHDMediaKind.COLLECTION
}

internal object CineHDPlusMarkup {
    const val MAIN_URL = "https://cinehdplus.org"
    const val API_URL = "https://api.cinehdplus.org"
    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val mapper = ObjectMapper()
    private val YEAR_REGEX = Regex("""\b(19\d{2}|20\d{2})\b""")
    private val PAREN_YEAR_SUFFIX_REGEX = Regex("""\s*\((19\d{2}|20\d{2})\)\s*$""")
    private val RANK_PREFIX_REGEX = Regex("""^#\d+\s+""")
    private val TYPE_SUFFIX_REGEX = Regex("""\s*-\s*(Película|Serie de TV|Colección|Episodio)\s*$""", RegexOption.IGNORE_CASE)
    private val DURATION_ISO_REGEX = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?""", RegexOption.IGNORE_CASE)
    private val SLUG_SEASON_EP_REGEX = Regex("""-(\d+)x(\d+)/?$""", RegexOption.IGNORE_CASE)
    private val EPISODE_CODE_REGEX = Regex("""\bE0*(\d+)\b""", RegexOption.IGNORE_CASE)
    private val LIGHTBOX_TRAILER_REGEX = Regex(""""type"\s*:\s*"trailer"\s*,\s*"source"\s*:\s*"([A-Za-z0-9_-]{6,})"""")
    private val LIGHTBOX_IMAGE_REGEX = Regex(""""type"\s*:\s*"image"\s*,\s*"source"\s*:\s*"([^"]+)"""")
    private val TMDB_TV_ID_REGEX = Regex("""themoviedb\.org/tv/(\d+)""", RegexOption.IGNORE_CASE)
    private val TMDB_MOVIE_ID_REGEX = Regex("""themoviedb\.org/movie/(\d+)""", RegexOption.IGNORE_CASE)
    private val DATE_TEXT_REGEX = Regex("""([A-Za-záéíóúñÁÉÍÓÚÑ]+)\.?\s+(\d{1,2}),?\s+(\d{4})""")
    private val PAGE_NUM_REGEX = Regex("""/page/(\d+)/?""", RegexOption.IGNORE_CASE)

    private val MONTH_MAP = mapOf(
        "jan" to "01", "ene" to "01", "enero" to "01", "january" to "01",
        "feb" to "02", "febrero" to "02", "february" to "02",
        "mar" to "03", "marzo" to "03", "march" to "03",
        "apr" to "04", "abr" to "04", "abril" to "04", "april" to "04",
        "may" to "05", "mayo" to "05",
        "jun" to "06", "junio" to "06", "june" to "06",
        "jul" to "07", "julio" to "07", "july" to "07",
        "aug" to "08", "ago" to "08", "agosto" to "08", "august" to "08",
        "sep" to "09", "sept" to "09", "set" to "09", "septiembre" to "09", "september" to "09",
        "oct" to "10", "octubre" to "10", "october" to "10",
        "nov" to "11", "noviembre" to "11", "november" to "11",
        "dec" to "12", "dic" to "12", "diciembre" to "12", "december" to "12",
    )

    fun siteHostAllowed(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return host == "cinehdplus.org" || host.endsWith(".cinehdplus.org")
    }

    fun resolveUrl(baseUrl: String, raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("javascript:", ignoreCase = true) ||
            trimmed.startsWith("data:", ignoreCase = true)
        ) {
            return null
        }
        return when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> runCatching { URI(baseUrl).resolve(trimmed).toString() }.getOrNull()
        }
    }

    fun normalizeCanonicalUrl(rawUrl: String?, baseUrl: String = MAIN_URL): String? {
        val abs = resolveUrl(baseUrl, rawUrl) ?: return null
        val noHash = abs.substringBefore('#').trim()
        return if (noHash.endsWith("/")) noHash else if ('?' in noHash) noHash else "$noHash/"
    }

    fun buildPagedUrl(pathOrUrl: String, page: Int): String {
        val cleanPage = page.coerceAtLeast(1)
        val abs = resolveUrl(MAIN_URL, pathOrUrl) ?: MAIN_URL
        val qIdx = abs.indexOf('?')
        val basePart = (if (qIdx >= 0) abs.substring(0, qIdx) else abs)
            .replace(Regex("""/page/\d+/?$""", RegexOption.IGNORE_CASE), "")
            .trimEnd('/')
        val queryPart = if (qIdx >= 0) abs.substring(qIdx) else ""
        return if (cleanPage <= 1) {
            "$basePart/$queryPart"
        } else {
            "$basePart/page/$cleanPage/$queryPart"
        }
    }

    fun buildSearchUrl(query: String, page: Int): String {
        val encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name())
        return if (page <= 1) {
            "$MAIN_URL/?s=$encoded"
        } else {
            "$MAIN_URL/page/$page/?s=$encoded"
        }
    }

    fun buildQuickSearchApiUrl(query: String): String {
        val encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name())
        return "$MAIN_URL/wp-json/api_v1/buscar/?keyword=$encoded"
    }

    fun normalizePosterUrl(raw: String?, tmdbSize: String = "w500", baseUrl: String = MAIN_URL): String? {
        val trimmed = raw?.trim()?.replace("&#038;", "&")?.replace("&amp;", "&").orEmpty()
        if (trimmed.isEmpty() ||
            trimmed.startsWith("data:", ignoreCase = true) ||
            trimmed.contains("_files/") ||
            trimmed.contains("saved_resource")
        ) {
            return null
        }
        val abs = resolveUrl(baseUrl, trimmed) ?: return null

        if (abs.contains("/wp-json/rm/v1/img/", ignoreCase = true)) {
            val query = runCatching { URI(abs).rawQuery.orEmpty() }.getOrDefault("")
            val params = parseQueryParams(query)
            val origin = params["origin"]
            val src = params["src"]
            if (origin.equals("tmdb", ignoreCase = true) && !src.isNullOrBlank()) {
                val path = if (src.startsWith("/")) src else "/$src"
                return "https://image.tmdb.org/t/p/$tmdbSize$path"
            }
            return abs
        }

        if (abs.contains("image.tmdb.org/t/p/", ignoreCase = true)) {
            return abs.replace(Regex("""/t/p/(w\d+|original)/"""), "/t/p/$tmdbSize/")
        }

        return abs
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault(pair.substring(0, idx))
                val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault(pair.substring(idx + 1))
                out[k] = v
            }
        }
        return out
    }

    fun extractBestImgUrl(img: Element?, tmdbSize: String = "w500", baseUrl: String = MAIN_URL): String? {
        if (img == null) return null
        val srcset = img.attr("srcset").ifBlank { img.attr("data-srcset") }
        if (srcset.isNotBlank()) {
            val candidates = srcset.split(',').mapNotNull { entry ->
                val parts = entry.trim().split(Regex("""\s+"""))
                val candidateUrl = parts.firstOrNull()?.let { normalizePosterUrl(it, tmdbSize, baseUrl) }
                    ?: return@mapNotNull null
                val weight = parts.getOrNull(1)?.removeSuffix("w")?.removeSuffix("x")?.toIntOrNull() ?: 0
                weight to candidateUrl
            }
            if (candidates.isNotEmpty()) {
                return candidates.maxByOrNull { it.first }?.second
            }
        }
        for (attr in listOf("data-src", "data-lazy-src", "src")) {
            val candidate = normalizePosterUrl(img.attr(attr), tmdbSize, baseUrl)
            if (candidate != null) return candidate
        }
        return null
    }

    fun classifyUrl(url: String): CineHDMediaKind? {
        val lower = url.lowercase(Locale.ROOT)
        return when {
            "/pelicula-" in lower -> CineHDMediaKind.MOVIE
            "/series-tv-" in lower -> CineHDMediaKind.SERIES
            "/episodio-" in lower -> CineHDMediaKind.EPISODE
            "/coleccion-" in lower -> CineHDMediaKind.COLLECTION
            else -> null
        }
    }

    fun parseEpisodeDateToIso(raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        if (Regex("""^\d{4}-\d{2}-\d{2}$""").matches(clean)) return clean
        val m = DATE_TEXT_REGEX.find(clean) ?: return null
        val monthKey = m.groupValues[1].lowercase(Locale.ROOT)
            .replace("á", "a").replace("é", "e").replace("í", "i").replace("ó", "o").replace("ú", "u")
        val month = MONTH_MAP[monthKey] ?: return null
        val day = m.groupValues[2].padStart(2, '0')
        val year = m.groupValues[3]
        return "$year-$month-$day"
    }

    fun parseCatalogPage(doc: Document, currentPage: Int): CineHDCatalogPage {
        val main = doc.selectFirst("main") ?: doc.body()
        val anchors = main.select("a[href*=/pelicula-], a[href*=/series-tv-], a[href*=/coleccion-]")
        val cards = parseAnchorsToCards(anchors, doc.baseUri().ifBlank { MAIN_URL })
        val hasNext = detectHasNext(doc, currentPage)
        val nextUrl = if (hasNext) findNextUrl(doc, currentPage) else null
        return CineHDCatalogPage(cards, hasNext, nextUrl)
    }

    fun parseSearchPage(doc: Document, currentPage: Int): CineHDCatalogPage {
        val grid = doc.selectFirst("#rm-search-grid-container")
        val anchors = grid?.select("a[href*=/pelicula-], a[href*=/series-tv-], a[href*=/coleccion-]")
            ?: (doc.selectFirst("main") ?: doc.body())
                .select("a[href*=/pelicula-], a[href*=/series-tv-], a[href*=/coleccion-]")
        val cards = parseAnchorsToCards(anchors, doc.baseUri().ifBlank { MAIN_URL })
        val hasNext = detectHasNext(doc, currentPage)
        val nextUrl = if (hasNext) findNextUrl(doc, currentPage) else null
        return CineHDCatalogPage(cards, hasNext, nextUrl)
    }

    fun parseQuickSearchJson(jsonText: String): List<CineHDCatalogCard> {
        val root = runCatching { mapper.readTree(jsonText) }.getOrNull() ?: return emptyList()
        if (!root.isArray) return emptyList()
        val out = mutableListOf<CineHDCatalogCard>()
        val seen = HashSet<String>()
        for (node in root) {
            val title = node.path("title").asText("").trim()
            val url = normalizeCanonicalUrl(node.path("permalink").asText("").trim()) ?: continue
            if (title.isBlank() || !seen.add(url)) continue
            val typeStr = node.path("type").asText("").lowercase(Locale.ROOT)
            val kind = when {
                typeStr.contains("tv") || "/series-tv-" in url -> CineHDMediaKind.SERIES
                typeStr.contains("colec") || "/coleccion-" in url -> CineHDMediaKind.COLLECTION
                else -> classifyUrl(url) ?: CineHDMediaKind.MOVIE
            }
            val poster = normalizePosterUrl(node.path("thumbnail").asText(""), "w500")
            val meta = node.path("meta")
            val year = meta.path("date").asText("").let { YEAR_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }
            val rating = meta.path("imdb").asText("").toDoubleOrNull()
            out.add(CineHDCatalogCard(title = title, url = url, posterUrl = poster, year = year, rating = rating, kind = kind))
        }
        return out
    }

    fun stripFragment(url: String): String = url.substringBefore('#').trim()

    fun parsePopularSection(doc: Document, sectionTitle: String): List<CineHDCatalogCard> {
        val heading = doc.select("h2").firstOrNull { it.text().contains(sectionTitle, ignoreCase = true) } ?: return emptyList()
        var scope: Element? = heading.parent()
        while (scope != null && scope.select("a[href*=/pelicula-], a[href*=/series-tv-], a[href*=/coleccion-]").isEmpty()) {
            if (scope.tagName() == "main" || scope.tagName() == "body") return emptyList()
            scope = scope.parent()
        }
        val target = scope ?: return emptyList()
        val anchors = target.select("a[href*=/pelicula-], a[href*=/series-tv-], a[href*=/coleccion-]")
        return parseAnchorsToCards(anchors, doc.baseUri().ifBlank { MAIN_URL })
    }

    fun parseHomeRecentEpisodes(doc: Document): List<CineHDCatalogCard> {
        val heading = doc.select("h2").firstOrNull { it.text().contains("Episodios recién agregados", ignoreCase = true) }
            ?: return emptyList()
        var section = heading.parent()
        while (section != null && section.select("a[href*=/episodio-]").isEmpty()) {
            section = section.parent()
        }
        val scope = section ?: return emptyList()
        val out = mutableListOf<CineHDCatalogCard>()
        val seen = HashSet<String>()
        for (a in scope.select("a[href*=/episodio-]")) {
            val url = normalizeCanonicalUrl(a.attr("href")) ?: continue
            if (!seen.add(url)) continue
            val showTitle = a.selectFirst("h3")?.text()?.trim().orEmpty()
            val epSub = a.selectFirst("p")?.text()?.trim().orEmpty()
            val epMatch = SLUG_SEASON_EP_REGEX.find(url)
            val codeTag = if (epMatch != null) " (${epMatch.groupValues[1]}x${epMatch.groupValues[2]})" else ""
            val title = when {
                showTitle.isNotBlank() && epSub.isNotBlank() -> "$showTitle$codeTag · $epSub"
                showTitle.isNotBlank() -> "$showTitle$codeTag"
                else -> a.attr("aria-label").ifBlank { a.selectFirst("img")?.attr("alt").orEmpty() }
            }.trim()
            if (title.isBlank()) continue
            val poster = extractBestImgUrl(a.selectFirst("img"), "w780")
            out.add(CineHDCatalogCard(title = title, url = url, posterUrl = poster, kind = CineHDMediaKind.EPISODE))
        }
        return out
    }

    private fun parseAnchorsToCards(anchors: Iterable<Element>, baseUrl: String): List<CineHDCatalogCard> {
        val out = mutableListOf<CineHDCatalogCard>()
        val seen = HashSet<String>()
        for (a in anchors) {
            val url = normalizeCanonicalUrl(a.attr("href"), baseUrl) ?: continue
            val kind = classifyUrl(url) ?: continue
            if (kind == CineHDMediaKind.EPISODE) continue
            // Skip nav / breadcrumb text-only links; actual cards either have an <img> inside or wrap an aria-label sibling in list/search cards
            val cardRoot = if (a.selectFirst("img") != null) a else a.parent() ?: a
            val img = cardRoot.selectFirst("img")
            val isGridCard = img != null || a.hasAttr("aria-label")
            if (!isGridCard) continue
            if (!seen.add(url)) continue

            val title = extractCardTitle(a, cardRoot, img)
            if (title.isBlank()) continue
            val poster = extractBestImgUrl(img, "w500", baseUrl)
            val cardText = cardRoot.text()
            val year = cardRoot.selectFirst("p.text-text-secondary, span.year")
                ?.text()?.let { YEAR_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }
                ?: YEAR_REGEX.find(cardText)?.groupValues?.get(1)?.toIntOrNull()
            val rating = cardRoot.selectFirst("span.tabular-nums")?.text()?.trim()?.toDoubleOrNull()
            val quality = cardRoot.select("span").firstOrNull { sp ->
                val txt = sp.text().trim().uppercase(Locale.ROOT)
                txt in setOf("4K", "UHD", "1080P", "HD", "CAM", "TS", "SD", "BLURAY", "WEB-DL")
            }?.text()?.trim()

            out.add(
                CineHDCatalogCard(
                    title = title,
                    url = url,
                    posterUrl = poster,
                    year = year,
                    rating = rating,
                    quality = quality,
                    kind = kind,
                ),
            )
        }
        return out
    }

    private fun extractCardTitle(anchor: Element, cardRoot: Element, img: Element?): String {
        val candidates = listOfNotNull(
            anchor.attr("aria-label").takeIf { it.isNotBlank() },
            cardRoot.selectFirst("p.font-medium, h3, h4, .title")?.text()?.takeIf { it.isNotBlank() },
            img?.attr("alt")?.takeIf { it.isNotBlank() },
            anchor.text().takeIf { it.isNotBlank() },
        )
        for (raw in candidates) {
            val cleaned = raw.trim()
                .replace(RANK_PREFIX_REGEX, "")
                .replace(TYPE_SUFFIX_REGEX, "")
                .replace(PAREN_YEAR_SUFFIX_REGEX, "")
                .trim()
            if (cleaned.isNotBlank()) return cleaned
        }
        return ""
    }

    private fun detectHasNext(doc: Document, currentPage: Int): Boolean {
        if (doc.selectFirst("link[rel=next]") != null) return true
        if (doc.selectFirst("a.next[href], a[rel=next]") != null) return true
        for (a in doc.select("a[href*=/page/]")) {
            val m = PAGE_NUM_REGEX.find(a.attr("href")) ?: continue
            val num = m.groupValues[1].toIntOrNull() ?: continue
            if (num > currentPage) return true
        }
        return false
    }

    private fun findNextUrl(doc: Document, currentPage: Int): String? {
        doc.selectFirst("link[rel=next]")?.attr("href")?.let { return resolveUrl(MAIN_URL, it) }
        doc.selectFirst("a.next[href]")?.attr("href")?.let { return resolveUrl(MAIN_URL, it) }
        for (a in doc.select("a[href*=/page/]")) {
            val href = a.attr("href")
            val num = PAGE_NUM_REGEX.find(href)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (num == currentPage + 1) return resolveUrl(MAIN_URL, href)
        }
        return null
    }

    fun parseDetail(doc: Document, pageUrl: String): CineHDDetailData {
        val canonical = normalizeCanonicalUrl(
            doc.selectFirst("link[rel=canonical]")?.attr("href") ?: pageUrl,
        ) ?: pageUrl
        val urlKind = classifyUrl(canonical) ?: CineHDMediaKind.MOVIE

        // Parse JSON-LD schemas
        var primaryLd: JsonNode? = null
        for (script in doc.select("script[type=application/ld+json]")) {
            val raw = script.data().trim()
            if (raw.isEmpty()) continue
            val node = runCatching { mapper.readTree(raw) }.getOrNull() ?: continue
            val type = node.path("@type").asText("")
            if (type in setOf("Movie", "TVSeries", "TVEpisode", "CollectionPage")) {
                primaryLd = node
                break
            }
        }

        val hTitleRaw = doc.selectFirst("h1, h2.text-xl, h2.sm\\:text-2xl")?.text()?.trim().orEmpty()
        val ldName = primaryLd?.path("name")?.asText("")?.trim().orEmpty()
        val rawTitle = ldName.ifBlank { hTitleRaw }
            .replace(PAREN_YEAR_SUFFIX_REGEX, "")
            .trim()
            .ifBlank { "Sin título" }

        val originalTitle = doc.select("p")
            .firstOrNull { it.text().startsWith("Título original:", ignoreCase = true) }
            ?.text()?.substringAfter(":")?.trim()?.takeIf { it.isNotBlank() }

        val year = primaryLd?.path("datePublished")?.asText("")?.let { YEAR_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }
            ?: YEAR_REGEX.find(hTitleRaw)?.groupValues?.get(1)?.toIntOrNull()

        val durationMinutes = primaryLd?.path("duration")?.asText("")?.let { iso ->
            DURATION_ISO_REGEX.find(iso)?.let { m ->
                val h = m.groupValues[1].toIntOrNull() ?: 0
                val min = m.groupValues[2].toIntOrNull() ?: 0
                (h * 60 + min).takeIf { it > 0 }
            }
        }

        val rating = primaryLd?.path("aggregateRating")?.path("ratingValue")?.asText("")?.toDoubleOrNull()
            ?: doc.selectFirst("div.bg-warning\\/10, span.tabular-nums")?.text()
                ?.let { Regex("""\b(\d+(?:\.\d+)?)\b""").find(it)?.groupValues?.get(1)?.toDoubleOrNull() }

        val tags = mutableListOf<String>()
        primaryLd?.path("genre")?.takeIf { it.isArray }?.forEach { g ->
            g.asText("").trim().takeIf { it.isNotBlank() && it !in tags }?.let(tags::add)
        }
        if (tags.isEmpty()) {
            doc.select("a[href*=/genero/]").forEach { a ->
                val inHeaderOrFooter = a.parents().any { it.tagName() == "header" || it.tagName() == "footer" || it.tagName() == "nav" }
                if (!inHeaderOrFooter) {
                    a.text().trim().takeIf { it.isNotBlank() && it !in tags }?.let(tags::add)
                }
            }
        }

        val isAnime = tags.any { it.equals("Anime", ignoreCase = true) }
        val resolvedKind = when (urlKind) {
            CineHDMediaKind.MOVIE -> if (isAnime) CineHDMediaKind.ANIME_MOVIE else CineHDMediaKind.MOVIE
            CineHDMediaKind.SERIES -> if (isAnime) CineHDMediaKind.ANIME else CineHDMediaKind.SERIES
            else -> urlKind
        }

        val htmlPlot = doc.selectFirst(".prose-custom p, div.sm\\:block p.leading-relaxed")?.text()?.trim()
        val ldPlot = primaryLd?.path("description")?.asText("")?.trim()?.takeIf { it.isNotBlank() }
        val plot = when {
            !htmlPlot.isNullOrBlank() -> htmlPlot
            else -> ldPlot
        }

        val actors = mutableListOf<String>()
        primaryLd?.path("actor")?.takeIf { it.isArray }?.forEach { a ->
            a.path("name").asText("").trim().takeIf { it.isNotBlank() && it !in actors }?.let(actors::add)
        }

        // Poster & backdrop
        val ldPoster = normalizePosterUrl(primaryLd?.path("image")?.asText(""), "w500")
        val heroPosterImg = doc.selectFirst("div.order-1 div.aspect-2\\/3 img, div.w-48 img")
        val posterUrl = extractBestImgUrl(heroPosterImg, "w500") ?: ldPoster

        val heroBackdropImg = doc.selectFirst("div.order-1 > div.relative > div.absolute img")
        val lightboxJson = doc.select("script").joinToString("\n") { it.data() }
        val lightboxBackdrop = LIGHTBOX_IMAGE_REGEX.find(lightboxJson)?.groupValues?.get(1)
            ?.replace("\\/", "/")
            ?.let { normalizePosterUrl(it, "w1280") }
        val backdropUrl = extractBestImgUrl(heroBackdropImg, "w1280") ?: lightboxBackdrop ?: posterUrl

        val sameAs = primaryLd?.path("sameAs")?.asText("").orEmpty()
        val imdbUrl = doc.selectFirst("a[href*=imdb.com/title/]")?.attr("href")
            ?: sameAs.takeIf { "imdb.com/title/" in it }
        val tmdbLink = doc.selectFirst("a[href*=themoviedb.org/]")?.attr("href") ?: sameAs
        val tmdbId = TMDB_MOVIE_ID_REGEX.find(tmdbLink)?.groupValues?.get(1)
            ?: TMDB_TV_ID_REGEX.find(tmdbLink)?.groupValues?.get(1)

        val trailerBtnUrl = doc.selectFirst("button.player-tab[data-type=trailer]")?.attr("data-url")
        val trailerYtId = LIGHTBOX_TRAILER_REGEX.find(lightboxJson)?.groupValues?.get(1)
        val trailerUrl = when {
            !trailerBtnUrl.isNullOrBlank() -> resolveUrl(MAIN_URL, trailerBtnUrl)
            !trailerYtId.isNullOrBlank() -> "https://www.youtube.com/watch?v=$trailerYtId"
            else -> null
        }

        val parentSeriesUrl = primaryLd?.path("partOfSeries")?.path("url")?.asText("")
            ?.let { normalizeCanonicalUrl(it) }
            ?: doc.selectFirst("nav[aria-label=Breadcrumb] a[href*=/series-tv-]")?.attr("href")
                ?.let { normalizeCanonicalUrl(it) }

        val serverTabs = parseServerTabs(doc)
        val (seasons, episodes) = if (resolvedKind == CineHDMediaKind.SERIES || resolvedKind == CineHDMediaKind.ANIME) {
            parseSeasonsAndEpisodes(doc)
        } else {
            emptyList<CineHDSeasonEntry>() to emptyList()
        }

        val collectionItems = if (resolvedKind == CineHDMediaKind.COLLECTION) {
            parseCollectionItems(doc, primaryLd)
        } else {
            emptyList()
        }

        val recommendations = parseRecommendations(doc)

        return CineHDDetailData(
            kind = resolvedKind,
            title = rawTitle,
            originalTitle = originalTitle,
            url = canonical,
            posterUrl = posterUrl,
            backdropUrl = backdropUrl,
            year = year,
            durationMinutes = durationMinutes,
            rating = rating,
            plot = plot,
            tags = tags,
            actors = actors,
            imdbUrl = imdbUrl,
            tmdbId = tmdbId,
            trailerUrl = trailerUrl,
            parentSeriesUrl = parentSeriesUrl,
            seasons = seasons,
            episodes = episodes,
            collectionItems = collectionItems,
            serverTabs = serverTabs,
            recommendations = recommendations,
        )
    }

    fun parseServerTabs(doc: Document): List<CineHDServerTab> {
        val out = mutableListOf<CineHDServerTab>()
        val seen = HashSet<String>()
        for (btn in doc.select("button.player-tab[data-type=server]")) {
            val url = resolveUrl(MAIN_URL, btn.attr("data-url")) ?: continue
            if (!seen.add(url)) continue
            val domain = btn.attr("data-domain").trim().lowercase(Locale.ROOT)
            val lang = btn.attr("data-lang").trim()
            val quality = btn.attr("data-quality").trim().takeIf { it.isNotBlank() }
            out.add(CineHDServerTab(url = url, domain = domain, lang = lang, quality = quality))
        }
        return out
    }

    private fun parseSeasonsAndEpisodes(doc: Document): Pair<List<CineHDSeasonEntry>, List<CineHDEpisodeEntry>> {
        val seasons = mutableListOf<CineHDSeasonEntry>()
        for (btn in doc.select("#season-posters-nav button.season-btn[data-season]")) {
            val sNum = btn.attr("data-season").trim().toIntOrNull() ?: continue
            val poster = extractBestImgUrl(btn.selectFirst("img"), "w342")
            seasons.add(CineHDSeasonEntry(season = sNum, name = "Temporada $sNum", posterUrl = poster))
        }

        val episodes = mutableListOf<CineHDEpisodeEntry>()
        val seen = HashSet<String>()
        val panes = doc.select("div.season-pane[id^=season-content-]")
        if (panes.isNotEmpty()) {
            for (pane in panes) {
                val paneSeason = pane.id().removePrefix("season-content-").toIntOrNull()
                for (a in pane.select("a[href*=/episodio-]")) {
                    parseEpisodeAnchor(a, paneSeason)?.let { ep ->
                        if (seen.add(ep.url)) episodes.add(ep)
                    }
                }
            }
        } else {
            for (a in doc.select("a[href*=/episodio-]")) {
                parseEpisodeAnchor(a, null)?.let { ep ->
                    if (seen.add(ep.url)) episodes.add(ep)
                }
            }
        }

        episodes.sortWith(compareBy<CineHDEpisodeEntry> { it.season }.thenBy { it.episode })
        return seasons to episodes
    }

    private fun parseEpisodeAnchor(a: Element, fallbackSeason: Int?): CineHDEpisodeEntry? {
        val url = normalizeCanonicalUrl(a.attr("href")) ?: return null
        val slugMatch = SLUG_SEASON_EP_REGEX.find(url)
        val season = fallbackSeason ?: slugMatch?.groupValues?.get(1)?.toIntOrNull() ?: 1
        val badgeText = a.selectFirst("span")?.text()?.trim().orEmpty()
        val epNum = EPISODE_CODE_REGEX.find(badgeText)?.groupValues?.get(1)?.toIntOrNull()
            ?: slugMatch?.groupValues?.get(2)?.toIntOrNull()
            ?: return null

        val h3 = a.selectFirst("h3")
        val spanSub = h3?.selectFirst("span")?.text()?.trim()?.removePrefix("(")?.removeSuffix(")")?.trim()
        val title = when {
            !spanSub.isNullOrBlank() -> spanSub
            else -> h3?.text()?.trim()?.takeIf { it.isNotBlank() } ?: "Episodio $epNum"
        }

        val poster = extractBestImgUrl(a.selectFirst("img"), "w500")
        val dateText = a.select("span").lastOrNull { sp ->
            DATE_TEXT_REGEX.containsMatchIn(sp.text())
        }?.text()
        val dateIso = parseEpisodeDateToIso(dateText)

        return CineHDEpisodeEntry(
            season = season,
            episode = epNum,
            title = title,
            url = url,
            posterUrl = poster,
            dateIso = dateIso,
        )
    }

    private fun parseCollectionItems(doc: Document, primaryLd: JsonNode?): List<CineHDEpisodeEntry> {
        val out = mutableListOf<CineHDEpisodeEntry>()
        val seen = HashSet<String>()
        val cards = parseAnchorsToCards(
            (doc.selectFirst("main") ?: doc.body()).select("a[href*=/pelicula-], a[href*=/series-tv-]"),
            doc.baseUri().ifBlank { MAIN_URL },
        )
        cards.forEachIndexed { idx, c ->
            if (seen.add(c.url)) {
                out.add(
                    CineHDEpisodeEntry(
                        season = 1,
                        episode = idx + 1,
                        title = c.title,
                        url = c.url,
                        posterUrl = c.posterUrl,
                    ),
                )
            }
        }
        if (out.isEmpty()) {
            val listEl = primaryLd?.path("mainEntity")?.path("itemListElement")
            if (listEl != null && listEl.isArray) {
                listEl.forEachIndexed { idx, item ->
                    val u = normalizeCanonicalUrl(item.path("url").asText("")) ?: return@forEachIndexed
                    val n = item.path("name").asText("").trim().ifBlank { "Parte ${idx + 1}" }
                    if (seen.add(u)) {
                        out.add(CineHDEpisodeEntry(season = 1, episode = idx + 1, title = n, url = u))
                    }
                }
            }
        }
        return out
    }

    private fun parseRecommendations(doc: Document): List<CineHDCatalogCard> {
        val heading = doc.select("h2").firstOrNull { it.text().contains("También te puede interesar", ignoreCase = true) }
            ?: return emptyList()
        var container = heading.parent()
        while (container != null && container.select("a[href*=/pelicula-], a[href*=/series-tv-]").isEmpty()) {
            container = container.parent()
        }
        val scope = container ?: return emptyList()
        return parseAnchorsToCards(
            scope.select("a[href*=/pelicula-], a[href*=/series-tv-]"),
            doc.baseUri().ifBlank { MAIN_URL },
        )
    }
}
