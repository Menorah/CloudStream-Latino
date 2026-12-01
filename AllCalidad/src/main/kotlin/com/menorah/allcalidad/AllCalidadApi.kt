package com.menorah.allcalidad

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.jsoup.parser.Parser
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.math.roundToInt

internal data class AllCalidadTax(
    val id: Int,
    val name: String,
    val slug: String,
)

internal data class AllCalidadCard(
    val id: Long,
    val title: String,
    val slug: String,
    val postType: String,
    val url: String,
    val poster: String?,
    val backdrop: String?,
    val year: Int?,
    val rating: Double?,
)

internal data class AllCalidadPage(
    val items: List<AllCalidadCard>,
    val hasNext: Boolean,
) {
    companion object {
        fun empty() = AllCalidadPage(emptyList(), hasNext = false)
    }
}

internal data class AllCalidadDetail(
    val id: Long,
    val title: String,
    val slug: String,
    val postType: String,
    val url: String,
    val overview: String?,
    val poster: String?,
    val backdrop: String?,
    val logo: String?,
    val year: Int?,
    val durationMinutes: Int?,
    val rating: Double?,
    val trailerUrl: String?,
    val genreIds: List<Int>,
    val tagline: String?,
)

internal data class AllCalidadEpisode(
    val id: Long,
    val title: String,
    val slug: String,
    val season: Int,
    val number: Int,
    val poster: String?,
    val overview: String?,
    val durationMinutes: Int?,
    val rating: Double?,
    val dataUrl: String,
)

internal data class AllCalidadEmbed(
    val url: String,
    val languageTag: String,
    val qualityTag: String?,
    val server: String,
)

/**
 * Cliente de la API pública de allcalidad.re (`/api/rest`).
 *
 * El sitio es una SPA: el HTML servido no contiene las fichas ni los listados, así que
 * todo el catálogo se resuelve con este JSON. Los endpoints verificados en vivo son:
 *
 *  - `GET /listing?page=<n>&post_type=<movies|tvshows|animes>&posts_per_page=<n>[&genres=<ids>][&years=<ids>]`
 *  - `GET /search?query=<q>&post_type=<...>&page=<n>&posts_per_page=<n>`
 *  - `GET /single?post_name=<slug>&post_type=<...>`
 *  - `GET /episodes?post_id=<id de la serie>`
 *  - `GET /player?post_id=<id del post o del episodio>&_any=1`
 *  - `GET /sliders?type=<movies|tvshows|animes>&posts_per_page=<n>`
 *  - `GET /tops?range=<all|week|month>&limit=<n>&post_type=<...>`
 */
internal object AllCalidadApi {
    const val BASE = "https://allcalidad.re"
    const val API_BASE = "$BASE/api/rest"
    const val UPLOADS_BASE = "$BASE/wp-content/uploads"
    const val TMDB_IMAGE_BASE = "https://image.tmdb.org/t/p"
    const val PAGE_SIZE = 24
    const val TOP_LIMIT = 24

    const val MOVIES = "movies"
    const val TVSHOWS = "tvshows"
    const val ANIMES = "animes"
    const val ALL_TYPES = "movies,tvshows,animes"

    private val mapper = jacksonObjectMapper()

    private val postTypeToSegment = mapOf(
        MOVIES to "peliculas",
        TVSHOWS to "series",
        ANIMES to "animes",
    )

    private val segmentToPostType = postTypeToSegment.entries.associate { (type, segment) -> segment to type }

    private val TITLE_YEAR_REGEX = Regex("""\s*\(([0-9]{4})\)\s*$""")
    private val YOUTUBE_KEY_REGEX = Regex("""^[A-Za-z0-9_-]{6,32}$""")
    private val POST_ID_IN_PLAYER_REGEX = Regex("""[?&]post_id=([0-9]+)""")
    private val POST_ID_IN_QUERY_REGEX = Regex("""[?&](?:id|post_id)=([0-9]+)""")
    private val GENRE_ID_IN_DATA_REGEX = Regex("""genres?:([0-9]+)""")
    private val YEAR_ID_IN_DATA_REGEX = Regex("""years?:([0-9]+)""")

    /** Géneros publicados por el tema en `window.siteConfig.datas.genres` (25 en total). */
    val DEFAULT_GENRES: List<AllCalidadTax> = listOf(
        AllCalidadTax(26, "Acción", "accion"),
        AllCalidadTax(677, "Action & Adventure", "action-adventure"),
        AllCalidadTax(51, "Animación", "animacion"),
        AllCalidadTax(25, "Aventura", "aventura"),
        AllCalidadTax(157, "Bélica", "belica"),
        AllCalidadTax(27, "Ciencia ficción", "ciencia-ficcion"),
        AllCalidadTax(216, "Comedia", "comedia"),
        AllCalidadTax(135, "Crimen", "crimen"),
        AllCalidadTax(4657, "Documental", "documental"),
        AllCalidadTax(156, "Drama", "drama"),
        AllCalidadTax(52, "Familia", "familia"),
        AllCalidadTax(109, "Fantasía", "fantasia"),
        AllCalidadTax(429, "Historia", "historia"),
        AllCalidadTax(695, "Kids", "kids"),
        AllCalidadTax(273, "Misterio", "misterio"),
        AllCalidadTax(332, "Música", "musica"),
        AllCalidadTax(6357, "Película de TV", "pelicula-de-tv"),
        AllCalidadTax(11125, "Reality", "reality"),
        AllCalidadTax(239, "Romance", "romance"),
        AllCalidadTax(658, "Sci-Fi & Fantasy", "sci-fi-fantasy"),
        AllCalidadTax(17921, "Soap", "soap"),
        AllCalidadTax(295, "Suspense", "suspense"),
        AllCalidadTax(447, "Terror", "terror"),
        AllCalidadTax(755, "War & Politics", "war-politics"),
        AllCalidadTax(182, "Western", "western"),
    )

    /** IDs de `years` para los estrenos recientes; el resto se lee de `window.siteConfig`. */
    val DEFAULT_YEARS: List<AllCalidadTax> = listOf(
        AllCalidadTax(78389, "2026", "2026"),
        AllCalidadTax(62146, "2025", "2025"),
        AllCalidadTax(1241, "2024", "2024"),
        AllCalidadTax(1574, "2023", "2023"),
        AllCalidadTax(1332, "2022", "2022"),
        AllCalidadTax(1442, "2021", "2021"),
        AllCalidadTax(2260, "2020", "2020"),
        AllCalidadTax(1424, "2019", "2019"),
        AllCalidadTax(1509, "2018", "2018"),
        AllCalidadTax(1183, "2017", "2017"),
        AllCalidadTax(1386, "2016", "2016"),
        AllCalidadTax(10413, "2015", "2015"),
    )

    fun siteUrl(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme.equals("https", true) &&
            (uri.host.equals("allcalidad.re", true) || uri.host.equals("www.allcalidad.re", true)) &&
            uri.port in listOf(-1, 443) &&
            uri.userInfo == null
    }.getOrDefault(false)

    fun safeHost(url: String, host: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme.equals("https", true) && uri.host.equals(host, true) && uri.port in listOf(-1, 443) && uri.userInfo == null
    }.getOrDefault(false)

    fun normalizeHttpsUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isBlank() || trimmed.startsWith("data:", true)) return null
        val normalized = when {
            trimmed.startsWith("https://", true) -> trimmed
            trimmed.startsWith("http://", true) -> "https://" + trimmed.substring(7)
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> return null
        }
        return runCatching {
            val uri = URI(normalized)
            if (uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null) normalized else null
        }.getOrNull()
    }

    fun tmdbImage(path: String?, size: String = "w342"): String? {
        val clean = path?.trim().orEmpty()
        if (clean.isBlank() || clean.startsWith("http", true) || clean.startsWith("data:", true)) return null
        if (!clean.startsWith("/")) return null
        return "$TMDB_IMAGE_BASE/$size$clean"
    }

    fun resolveImage(raw: String?, tmdbSize: String = "w342"): String? {
        val value = raw?.trim().orEmpty()
        if (value.isBlank() || value.startsWith("data:", true)) return null
        normalizeHttpsUrl(value)?.let { return it }
        if (!value.startsWith("/")) return null
        return when {
            value.startsWith("/wp-content/") -> BASE + value
            value.startsWith("/thumbs/") ||
                value.startsWith("/backdrops/") ||
                value.startsWith("/logos/") -> UPLOADS_BASE + value
            else -> tmdbImage(value, tmdbSize)
        }
    }

    private val EMBED_HOST_REGEX = Regex(
        """https?://(?:[a-z0-9-]+\.)*(?:vimeos\.(?:net|zip)|videoapp\.(?:zip|la)|goodstream\.(?:one|to)|otp\.(?:one|stream))(/[^\s"'<>]*)?""",
    )
    private val EMBED_FILE_REGEX = Regex("""embed-[A-Za-z0-9]+\.html""")
    private val EMBED_PATH_REGEX = Regex("""/e/(?:movie|tv)/[A-Za-z0-9/_-]+""")
    private val IFRAME_SRC_REGEX = Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    /**
     * Reproductores que el tema escribe en el HTML de fichas y episodios
     * (`vimeos.net/embed-<id>.html`, `videoapp.zip/e/movie/<tmdb>`, `goodstream.one/...`).
     * Acepta URLs absolutas, protocolo relativo («//vimeos.net/...») y el `src` del
     * `<iframe>` aunque venga como ruta relativa, porque el player se monta en cliente.
     */
    fun parseEmbedUrlsFromHtml(html: String): List<String> {
        if (html.isBlank()) return emptyList()
        val found = linkedSetOf<String>()
        EMBED_HOST_REGEX.findAll(html).forEach { match ->
            normalizeHttpsUrl(match.value)?.let { found += it }
        }
        IFRAME_SRC_REGEX.findAll(html).forEach { match ->
            normalizeEmbedCandidate(match.groupValues[1])?.let { found += it }
        }
        return found.filter { url ->
            url.startsWith("https://") &&
                !url.contains(".m3u8", true) &&
                !url.contains(".mp4", true) &&
                !url.contains(".vtt", true)
        }.toList()
    }

    private fun normalizeEmbedCandidate(raw: String): String? {
        val value = raw.trim()
        if (value.isBlank() || value.startsWith("data:", true)) return null
        normalizeHttpsUrl(value)?.let { url -> if (EMBED_HOST_REGEX.containsMatchIn(url)) return url }
        EMBED_FILE_REGEX.find(value)?.value?.let { return "https://vimeos.net/$it" }
        EMBED_PATH_REGEX.find(value)?.value?.let { return "https://videoapp.zip$it" }
        return null
    }

    /** Etiquetas de subtítulos del reproductor (`English`, `Spanish`, `pt`...) en español. */
    fun formatSubtitleLabel(raw: String): String {
        val low = raw.lowercase().trim()
        return when {
            low.isBlank() -> "Subtítulos"
            "spanish" in low || "español" in low || "espanol" in low || "latino" in low || low == "es" -> "Español"
            "english" in low || "inglés" in low || "ingles" in low || low == "en" -> "Inglés"
            "portugu" in low || low == "pt" || low == "pt-br" -> "Portugués"
            else -> raw.trim().replaceFirstChar { it.uppercase() }
        }
    }

    fun cleanTitle(raw: String): String {
        val title = decodeText(raw)
        return title.replace(TITLE_YEAR_REGEX, "").trim().ifBlank { title }
    }

    fun titleYear(title: String): Int? =
        TITLE_YEAR_REGEX.find(title.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1888..2100 }

    fun isMovieType(postType: String): Boolean = postType.equals(MOVIES, true)

    fun isAnimeType(postType: String): Boolean = postType.equals(ANIMES, true)

    fun isSeriesType(postType: String): Boolean = postType.equals(TVSHOWS, true) || postType.equals(ANIMES, true)

    fun postUrl(postType: String, slug: String): String? {
        val cleanSlug = slug.trim().trim('/')
        if (cleanSlug.isEmpty() || '/' in cleanSlug || '?' in cleanSlug || '#' in cleanSlug) return null
        val segment = postTypeToSegment[postType.trim().lowercase()] ?: return null
        return "$BASE/$segment/$cleanSlug/"
    }

    fun parseContentUrl(url: String): Pair<String, String>? {
        if (!siteUrl(url)) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val parts = uri.path.orEmpty().trim('/').split('/').filter { it.isNotEmpty() }
        if (parts.size != 2) return null
        val postType = segmentToPostType[parts[0].lowercase()] ?: return null
        val slug = parts[1].trim()
        if (slug.isEmpty() || '?' in slug) return null
        return postType to slug
    }

    fun buildListingUrl(
        postType: String,
        page: Int = 1,
        genreIds: List<Int> = emptyList(),
        yearIds: List<Int> = emptyList(),
        pageSize: Int = PAGE_SIZE,
    ): String {
        val type = postType.trim().ifBlank { ALL_TYPES }
        val builder = StringBuilder("$API_BASE/listing?page=${page.coerceAtLeast(1)}")
        builder.append("&post_type=").append(type)
        builder.append("&posts_per_page=").append(pageSize.coerceIn(1, 100))
        if (genreIds.isNotEmpty()) builder.append("&genres=").append(genreIds.joinToString(","))
        if (yearIds.isNotEmpty()) builder.append("&years=").append(yearIds.joinToString(","))
        return builder.toString()
    }

    fun buildSearchUrl(query: String, page: Int = 1, pageSize: Int = PAGE_SIZE, postType: String = ALL_TYPES): String {
        val encoded = encode(query.trim())
        return "$API_BASE/search?query=$encoded&post_type=$postType&page=${page.coerceAtLeast(1)}" +
            "&posts_per_page=${pageSize.coerceIn(1, 100)}"
    }

    fun buildSingleUrl(postType: String, slug: String): String {
        val encoded = encode(slug.trim())
        return "$API_BASE/single?post_name=$encoded&post_type=${postType.trim()}"
    }

    fun buildEpisodesUrl(showId: Long): String = "$API_BASE/episodes?post_id=$showId"

    fun buildPlayerUrl(postId: Long): String = "$API_BASE/player?post_id=$postId&_any=1"

    fun buildSlidersUrl(type: String, count: Int = PAGE_SIZE): String =
        "$API_BASE/sliders?type=${type.trim()}&posts_per_page=${count.coerceIn(1, 100)}"

    fun buildTopsUrl(postTypes: String = ALL_TYPES, limit: Int = TOP_LIMIT, range: String = "all"): String =
        "$API_BASE/tops?range=$range&limit=${limit.coerceIn(1, 100)}&post_type=$postTypes"

    /** Identificador de reproducción que viaja dentro de `Episode.data` / `LoadResponse.data`. */
    fun playerDataUrl(postId: Long): String = buildPlayerUrl(postId)

    fun parsePlayerPostId(data: String): Long? {
        val direct = POST_ID_IN_PLAYER_REGEX.find(data) ?: POST_ID_IN_QUERY_REGEX.find(data)
        return direct?.groupValues?.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L }
    }

    fun parseGenreIdFromRow(data: String): Int? =
        GENRE_ID_IN_DATA_REGEX.find(data)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }

    fun parseYearIdFromRow(data: String): Int? =
        YEAR_ID_IN_DATA_REGEX.find(data)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }

    fun parseListing(json: String): AllCalidadPage {
        val root = runCatching { mapper.readTree(json) }.getOrNull() ?: return AllCalidadPage(emptyList(), false)
        val data = root.path("data")
        val postsNode = when {
            data.path("posts").isArray -> data.path("posts")
            data.isArray -> data
            else -> return AllCalidadPage(emptyList(), false)
        }
        val items = postsNode.mapNotNull { parseCard(it) }.distinctBy { it.url }
        val pagination = data.path("pagination")
        val hasNext = when {
            !pagination.isObject -> items.size >= PAGE_SIZE
            else -> {
                val current = pagination.path("current_page").asInt(0)
                val last = pagination.path("last_page").asInt(0)
                val nextUrl = pagination.path("next_page_url").takeIf { !it.isNull }?.asText("").orEmpty()
                (current in 1 until last) || nextUrl.isNotBlank()
            }
        }
        return AllCalidadPage(items, hasNext)
    }

    fun parsePostList(json: String): List<AllCalidadCard> {
        val root = runCatching { mapper.readTree(json) }.getOrNull() ?: return emptyList()
        val data = root.path("data")
        val node = when {
            data.isArray -> data
            data.path("posts").isArray -> data.path("posts")
            else -> return emptyList()
        }
        return node.mapNotNull { parseCard(it) }.distinctBy { it.url }
    }

    fun parseCard(node: JsonNode): AllCalidadCard? {
        val id = node.path("_id").asLong(0L)
        val rawTitle = node.path("title").asText("")
        val postType = node.path("type").asText("").trim().lowercase()
        val slug = node.path("slug").asText("").trim()
        val url = postUrl(postType, slug) ?: return null
        if (id <= 0L || rawTitle.isBlank()) return null
        val images = node.path("images")
        return AllCalidadCard(
            id = id,
            title = cleanTitle(rawTitle),
            slug = slug,
            postType = postType,
            url = url,
            poster = resolveImage(images.path("poster").asTextOrNull(), "w342"),
            backdrop = resolveImage(images.path("backdrop").asTextOrNull(), "w780"),
            year = parseYear(node.path("release_date").asTextOrNull(), rawTitle),
            rating = parseRating(node.path("rating")),
        )
    }

    fun parseSingle(json: String, expectedType: String? = null): AllCalidadDetail? {
        val root = runCatching { mapper.readTree(json) }.getOrNull() ?: return null
        val data = root.path("data")
        if (data.isMissingNode || data.isNull || !data.isObject) return null
        val node = when {
            data.path("_id").asLong(0L) > 0L -> data
            data.path("post").path("_id").asLong(0L) > 0L -> data.path("post")
            else -> return null
        }
        val id = node.path("_id").asLong(0L)
        val rawTitle = node.path("title").asText("")
        val slug = node.path("slug").asText("").trim()
        val postType = node.path("type").asText(expectedType.orEmpty()).trim().lowercase()
        val url = postUrl(postType, slug) ?: return null
        if (id <= 0L || rawTitle.isBlank()) return null
        val images = node.path("images")
        return AllCalidadDetail(
            id = id,
            title = cleanTitle(rawTitle),
            slug = slug,
            postType = postType,
            url = url,
            overview = decodeText(node.path("overview").asText("")).takeIf { it.isNotBlank() },
            poster = resolveImage(images.path("poster").asTextOrNull(), "w342"),
            backdrop = resolveImage(images.path("backdrop").asTextOrNull(), "w780"),
            logo = resolveImage(images.path("logo").asTextOrNull(), "w500"),
            year = parseYear(node.path("release_date").asTextOrNull(), rawTitle),
            durationMinutes = parseMinutes(node.path("runtime")),
            rating = parseRating(node.path("rating")),
            trailerUrl = parseTrailer(node.path("trailer").asTextOrNull()),
            genreIds = parseIdArray(node.path("genres")),
            tagline = decodeText(node.path("tagline").asText("")).takeIf { it.isNotBlank() },
        )
    }

    fun parseEpisodes(json: String): List<AllCalidadEpisode> {
        val root = runCatching { mapper.readTree(json) }.getOrNull() ?: return emptyList()
        val data = root.path("data")
        if (!data.isArray) return emptyList()
        val episodes = mutableListOf<AllCalidadEpisode>()
        for (node in data) {
            val id = node.path("_id").asLong(0L)
            val season = node.path("season_number").asInt(-1)
            val number = node.path("episode_number").asInt(0)
            if (id <= 0L || season < 0 || number <= 0) continue
            val rawTitle = decodeText(node.path("title").asText(""))
            episodes += AllCalidadEpisode(
                id = id,
                title = rawTitle.ifBlank { "Episodio $number" },
                slug = node.path("slug").asText("").trim(),
                season = season,
                number = number,
                poster = tmdbImage(node.path("still_path").asTextOrNull(), "w300"),
                overview = decodeText(node.path("overview").asText("")).takeIf { it.isNotBlank() },
                durationMinutes = parseMinutes(node.path("runtime")),
                rating = parseRating(node.path("vote_average")),
                dataUrl = playerDataUrl(id),
            )
        }
        return episodes
            .distinctBy { it.season to it.number }
            .sortedWith(compareBy({ it.season }, { it.number }))
    }

    fun parsePlayer(json: String): List<AllCalidadEmbed> {
        val root = runCatching { mapper.readTree(json) }.getOrNull() ?: return emptyList()
        val dataNode = root.path("data")
        // La API responde de dos formas: `data:{downloads,embeds}` o `data:[{lang,quality,url},…]`.
        val embedsNode = when {
            dataNode.isArray -> dataNode
            dataNode.path("embeds").isArray -> dataNode.path("embeds")
            root.path("embeds").isArray -> root.path("embeds")
            else -> return emptyList()
        }
        val result = mutableListOf<AllCalidadEmbed>()
        for (item in embedsNode) {
            val url = normalizeHttpsUrl(item.path("url").asTextOrNull()) ?: continue
            val rawLang = decodeText(item.path("lang").asText(""))
            result += AllCalidadEmbed(
                url = url,
                languageTag = formatLanguageTag(rawLang),
                qualityTag = decodeText(item.path("quality").asText("")).takeIf { it.isNotBlank() },
                server = runCatching { URI(url).host.orEmpty().removePrefix("www.") }.getOrDefault(""),
            )
        }
        return result.distinctBy { it.url }
    }

    /**
     * Lee los mapas de taxonomías publicados por el tema en `window.siteConfig.datas`:
     * `genres:{"26":{"name":"Acción","slug":"accion","tax":"genres"}, ...}` y `years:{...}`.
     */
    fun parseSiteConfigTaxonomies(html: String): Pair<List<AllCalidadTax>, List<AllCalidadTax>> {
        if (html.isBlank()) return DEFAULT_GENRES to DEFAULT_YEARS
        val genres = parseTaxMap(html, "genres").ifEmpty { DEFAULT_GENRES }
        val years = parseTaxMap(html, "years").ifEmpty { DEFAULT_YEARS }
        val mergedGenres = (DEFAULT_GENRES + genres).associateBy { it.id }.values.toList()
        val mergedYears = (DEFAULT_YEARS + years).associateBy { it.id }.values.toList()
        return mergedGenres to mergedYears
    }

    private fun parseTaxMap(html: String, key: String): List<AllCalidadTax> {
        val block = extractBalancedObject(html, key) ?: return emptyList()
        val node = runCatching { mapper.readTree(block) }.getOrNull() ?: return emptyList()
        if (!node.isObject) return emptyList()
        val result = mutableListOf<AllCalidadTax>()
        val fields = node.fields()
        while (fields.hasNext()) {
            val (idKey, value) = fields.next()
            val id = idKey.toIntOrNull() ?: continue
            val name = decodeText(value.path("name").asText(""))
            val slug = value.path("slug").asText("").trim().lowercase()
            if (name.isNotBlank() && slug.isNotBlank()) result += AllCalidadTax(id, name, slug)
        }
        return result
    }

    private fun extractBalancedObject(source: String, key: String): String? {
        val match = Regex("""["']?$key["']?\s*:\s*\{""").find(source) ?: return null
        val start = match.range.last
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until source.length) {
            val char = source[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
            } else {
                when (char) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return source.substring(start, index + 1)
                    }
                }
            }
        }
        return null
    }

    fun formatLanguageTag(rawLang: String): String {
        val low = rawLang.lowercase().trim()
        val parts = mutableListOf<String>()
        if ("latino" in low) parts += "Latino"
        if ("castellano" in low || "español" in low || "espanol" in low) parts += "Castellano"
        if ("subtitul" in low || "sub" == low) parts += "Subtitulado"
        if ("ingles" in low || "inglés" in low || "english" in low) parts += "Inglés"
        if ("portugues" in low || "português" in low) parts += "Portugués"
        return when {
            parts.isNotEmpty() -> parts.distinct().joinToString(" + ")
            rawLang.isNotBlank() -> rawLang.replaceFirstChar { it.uppercase() }
            else -> "Idioma no indicado"
        }
    }

    fun formatSourceLabel(embed: AllCalidadEmbed, extractorName: String): String {
        val tag = if (!embed.qualityTag.isNullOrBlank()) {
            "${embed.languageTag} · ${embed.qualityTag}"
        } else {
            embed.languageTag
        }
        return "[$tag] $extractorName"
    }

    fun parseTrailer(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isBlank()) return null
        normalizeHttpsUrl(trimmed)?.let { return it }
        if (YOUTUBE_KEY_REGEX.matches(trimmed)) return "https://www.youtube.com/watch?v=$trimmed"
        return null
    }

    fun parseYear(releaseDate: String?, title: String): Int? {
        val fromDate = releaseDate?.trim()?.let {
            Regex("""^([0-9]{4})""").find(it)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }
        if (fromDate != null && fromDate in 1888..2100) return fromDate
        return titleYear(title)
    }

    fun parseMinutes(node: JsonNode): Int? {
        if (node.isMissingNode || node.isNull) return null
        val value = when {
            node.isNumber -> node.asDouble()
            else -> node.asText("").trim().toDoubleOrNull() ?: return null
        }
        return value.roundToInt().takeIf { it > 0 }
    }

    fun parseRating(node: JsonNode): Double? {
        if (node.isMissingNode || node.isNull) return null
        val value = when {
            node.isNumber -> node.asDouble()
            else -> node.asText("").trim().toDoubleOrNull() ?: return null
        }
        return value.takeIf { it in 0.1..10.0 }
    }

    private fun parseIdArray(node: JsonNode): List<Int> =
        node.takeIf { it.isArray }?.mapNotNull { it.asInt(0).takeIf { id -> id > 0 } }.orEmpty()

    private fun decodeText(raw: String): String = Parser.unescapeEntities(raw, false).trim()

    private fun JsonNode.asTextOrNull(): String? =
        if (isMissingNode || isNull) null else asText("").trim().takeIf { it.isNotBlank() }

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name())
}
