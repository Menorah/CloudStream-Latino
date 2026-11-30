package com.menorah.cloudyhub

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.app
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

enum class RatingSource(
    val id: String,
    val displayName: String,
    val valueColorHex: String,
    val sortOrder: Int,
) {
    IMDB("imdb", "IMDb", "#F5C518", 0),
    TMDB("tmdb", "TMDB", "#01B4E4", 1),
    TRAKT("trakt", "Trakt", "#ED1C24", 2),
    ROTTEN_TOMATOES("tomatoes", "Rotten Tomatoes", "#FA320A", 3),
    AUDIENCE("audience", "Popcorn", "#FA320A", 4),
    METACRITIC("metacritic", "Metacritic", "#FFCC33", 5),
    LETTERBOXD("letterboxd", "Letterboxd", "#00E054", 6),
    MAL("mal", "MyAnimeList", "#5B8DEF", 7),
}

enum class RtBadgeVariant {
    NONE,
    CERTIFIED_FRESH,
    FRESH,
    ROTTEN,
    VERIFIED_HOT,
    HOT,
    STALE,
}

data class CloudyHubRatingBadge(
    val source: RatingSource,
    val formattedValue: String,
    val numericValue: Double,
    val variant: RtBadgeVariant = RtBadgeVariant.NONE,
)

data class TmdbCatalogEntry(
    val id: Int,
    val mediaType: String, // "movie" or "tv"
    val title: String,
    val originalTitle: String?,
    val posterUrl: String?,
    val backdropUrl: String?,
    val year: Int?,
    val voteAverage: Double?,
    val isAnime: Boolean,
)

data class TmdbCatalogPage(
    val items: List<TmdbCatalogEntry>,
    val page: Int,
    val totalPages: Int,
) {
    val hasNext: Boolean get() = page < totalPages
}

data class TmdbActorInfo(
    val name: String,
    val character: String?,
    val imageUrl: String?,
)

data class TmdbEpisodeInfo(
    val season: Int,
    val episode: Int,
    val name: String,
    val overview: String?,
    val stillUrl: String?,
    val airDate: String?,
    val runtime: Int?,
)

data class TmdbSeasonSummary(
    val seasonNumber: Int,
    val name: String,
    val episodeCount: Int,
)

data class TmdbDetailInfo(
    val id: Int,
    val mediaType: String, // "movie" or "tv"
    val title: String,
    val originalTitle: String?,
    val alternativeTitles: List<String>,
    val overview: String?,
    val posterUrl: String?,
    val backdropUrl: String?,
    val logoUrl: String? = null,
    val year: Int?,
    val runtimeMinutes: Int?,
    val voteAverage: Double?,
    val imdbId: String?,
    val genres: List<String>,
    val isAnime: Boolean,
    val isOngoing: Boolean?,
    val contentRating: String?,
    val trailerUrls: List<String>,
    val actors: List<TmdbActorInfo>,
    val recommendations: List<TmdbCatalogEntry>,
    val seasons: List<TmdbSeasonSummary>,
)

data class MdblistRatingItem(
    val source: String,
    val value: Double?,
    val score: Int?,
    val votes: Int?,
)

data class MdblistSummary(
    val overallScore: Int?,
    val ratings: List<MdblistRatingItem>,
    val keywords: Set<String> = emptySet(),
) {
    fun find(vararg sourceKeys: String): MdblistRatingItem? =
        ratings.firstOrNull { item -> sourceKeys.any { key -> item.source.equals(key, ignoreCase = true) } }

    fun find(sourceKey: String): MdblistRatingItem? =
        ratings.firstOrNull { it.source.equals(sourceKey, ignoreCase = true) }

    val isCertifiedFresh: Boolean
        get() = "certified-fresh" in keywords || "certified_fresh" in keywords

    val isVerifiedHot: Boolean
        get() = "certified-hot" in keywords || "certified_hot" in keywords || "verified-hot" in keywords

    fun toRatingTags(): List<String> {
        val out = mutableListOf<String>()
        find("imdb")?.value?.takeIf { it > 0.0 }?.let {
            out.add("IMDb ${formatOneDecimal(it)}")
        }
        find("tomatoes")?.value?.takeIf { it > 0.0 }?.let {
            out.add("RT ${it.roundToInt()}%")
        }
        find("popcorn", "audience", "tomatoesaudience")?.let { it.value ?: it.score?.toDouble() }
            ?.takeIf { it > 0.0 }?.let {
                out.add("Aud ${it.roundToInt()}%")
            }
        find("metacritic")?.let { it.value ?: it.score?.toDouble() }
            ?.takeIf { it > 0.0 }?.let {
                out.add("MC ${it.roundToInt()}")
            }
        resolveLetterboxd5()?.let {
            out.add("LB ${formatOneDecimal(it)}")
        }
        find("trakt")?.let { it.value ?: it.score?.toDouble() }
            ?.takeIf { it > 0.0 }?.let {
                out.add("Trakt ${it.roundToInt()}%")
            }
        find("myanimelist", "mal")?.value?.takeIf { it > 0.0 }?.let {
            out.add("MAL ${formatOneDecimal(it)}")
        }
        overallScore?.takeIf { it > 0 }?.let {
            out.add("MDB $it")
        }
        return out
    }

    fun toRatingBadges(tmdbVoteAverage: Double?): List<CloudyHubRatingBadge> {
        val badges = mutableListOf<CloudyHubRatingBadge>()

        // 1. IMDb (0..10, 1 decimal)
        find("imdb")?.value?.takeIf { it in 0.01..10.0 }?.let { v ->
            badges.add(
                CloudyHubRatingBadge(
                    source = RatingSource.IMDB,
                    formattedValue = formatOneDecimal(v),
                    numericValue = v,
                ),
            )
        }

        // 2. TMDB (0..100 integer, matching Nuvio's "TMDB 83")
        val mdbTmdb = find("tmdb")?.let { item ->
            val raw = item.value ?: item.score?.toDouble()
            when {
                raw == null || raw <= 0.0 -> null
                raw <= 10.0 -> raw * 10.0
                raw <= 100.0 -> raw
                else -> null
            }
        }
        val effectiveTmdb100 = mdbTmdb ?: tmdbVoteAverage?.takeIf { it in 0.01..10.0 }?.times(10.0)
        if (effectiveTmdb100 != null && effectiveTmdb100 > 0.0) {
            badges.add(
                CloudyHubRatingBadge(
                    source = RatingSource.TMDB,
                    formattedValue = effectiveTmdb100.roundToInt().toString(),
                    numericValue = effectiveTmdb100,
                ),
            )
        }

        // 3. Trakt (0..100 integer)
        find("trakt")?.let { item ->
            (item.value ?: item.score?.toDouble())?.takeIf { it in 0.01..100.0 }
        }?.let { v ->
            badges.add(
                CloudyHubRatingBadge(
                    source = RatingSource.TRAKT,
                    formattedValue = v.roundToInt().toString(),
                    numericValue = v,
                ),
            )
        }

        // 4. Rotten Tomatoes Critics
        find("tomatoes")?.let { item ->
            (item.value ?: item.score?.toDouble())?.takeIf { it in 0.01..100.0 }
        }?.let { v ->
            val variant = when {
                isCertifiedFresh && v >= 70.0 -> RtBadgeVariant.CERTIFIED_FRESH
                v >= 60.0 -> RtBadgeVariant.FRESH
                else -> RtBadgeVariant.ROTTEN
            }
            badges.add(
                CloudyHubRatingBadge(
                    source = RatingSource.ROTTEN_TOMATOES,
                    formattedValue = "${v.roundToInt()}%",
                    numericValue = v,
                    variant = variant,
                ),
            )
        }

        // 5. Rotten Tomatoes Audience (Popcorn)
        find("popcorn", "audience", "tomatoesaudience")?.let { item ->
            (item.value ?: item.score?.toDouble())?.takeIf { it in 0.01..100.0 }
        }?.let { v ->
            val variant = when {
                isVerifiedHot && v >= 80.0 -> RtBadgeVariant.VERIFIED_HOT
                v >= 60.0 -> RtBadgeVariant.HOT
                else -> RtBadgeVariant.STALE
            }
            badges.add(
                CloudyHubRatingBadge(
                    source = RatingSource.AUDIENCE,
                    formattedValue = "${v.roundToInt()}%",
                    numericValue = v,
                    variant = variant,
                ),
            )
        }

        // 6. Metacritic (0..100 integer)
        find("metacritic")?.let { item ->
            (item.value ?: item.score?.toDouble())?.takeIf { it in 0.01..100.0 }
        }?.let { v ->
            badges.add(
                CloudyHubRatingBadge(
                    source = RatingSource.METACRITIC,
                    formattedValue = v.roundToInt().toString(),
                    numericValue = v,
                ),
            )
        }

        // 7. Letterboxd (0..5, 1 decimal)
        resolveLetterboxd5()?.let { v ->
            badges.add(
                CloudyHubRatingBadge(
                    source = RatingSource.LETTERBOXD,
                    formattedValue = formatOneDecimal(v),
                    numericValue = v,
                ),
            )
        }

        // 8. MyAnimeList (0..10, 1 decimal)
        find("myanimelist", "mal")?.value?.takeIf { it in 0.01..10.0 }?.let { v ->
            badges.add(
                CloudyHubRatingBadge(
                    source = RatingSource.MAL,
                    formattedValue = formatOneDecimal(v),
                    numericValue = v,
                ),
            )
        }

        return badges
    }

    fun formatBannerLine(tmdbVoteAverage: Double?): String? {
        val badges = toRatingBadges(tmdbVoteAverage)
        if (badges.isEmpty()) return null
        return CloudyHubParsers.formatHtmlFallbackLine(badges)
    }

    private fun resolveLetterboxd5(): Double? =
        find("letterboxd")?.let { item ->
            val v = item.value
            val s = item.score
            when {
                v != null && v in 0.01..5.0 -> v
                s != null && s in 1..100 -> s / 20.0
                v != null && v in 5.01..10.0 -> v / 2.0
                else -> null
            }
        }

    fun resolveScoreOutOf10(
        primarySource: PrimaryScoreSource,
        tmdbVoteAverage: Double?,
    ): Double? {
        fun imdb10() = find("imdb")?.value?.takeIf { it > 0.0 }
        fun rtCritics10() = find("tomatoes")?.let { (it.value ?: it.score?.toDouble()) }?.takeIf { it > 0.0 }?.div(10.0)
        fun rtAudience10() = find("popcorn", "audience", "tomatoesaudience")
            ?.let { (it.value ?: it.score?.toDouble()) }?.takeIf { it > 0.0 }?.div(10.0)
        fun metacritic10() = find("metacritic")?.let { (it.value ?: it.score?.toDouble()) }?.takeIf { it > 0.0 }?.div(10.0)
        fun letterboxd10() = resolveLetterboxd5()?.times(2.0)
        fun trakt10() = find("trakt")?.let { (it.value ?: it.score?.toDouble()) }?.takeIf { it > 0.0 }?.div(10.0)
        fun mdblist10() = overallScore?.takeIf { it > 0 }?.div(10.0)
        fun tmdb10() = tmdbVoteAverage?.takeIf { it > 0.0 }
            ?: find("tmdb")?.value?.takeIf { it > 0.0 }?.let { if (it > 10.0) it / 10.0 else it }

        return when (primarySource) {
            PrimaryScoreSource.AUTO -> imdb10() ?: mdblist10() ?: tmdb10()
            PrimaryScoreSource.IMDB -> imdb10() ?: tmdb10()
            PrimaryScoreSource.RT_CRITICS -> rtCritics10() ?: imdb10() ?: tmdb10()
            PrimaryScoreSource.RT_AUDIENCE -> rtAudience10() ?: imdb10() ?: tmdb10()
            PrimaryScoreSource.METACRITIC -> metacritic10() ?: imdb10() ?: tmdb10()
            PrimaryScoreSource.LETTERBOXD -> letterboxd10() ?: imdb10() ?: tmdb10()
            PrimaryScoreSource.TRAKT -> trakt10() ?: imdb10() ?: tmdb10()
            PrimaryScoreSource.MDBLIST -> mdblist10() ?: imdb10() ?: tmdb10()
            PrimaryScoreSource.TMDB -> tmdb10() ?: imdb10()
        }
    }

    companion object {
        private fun formatOneDecimal(v: Double): String =
            String.format(Locale.US, "%.1f", v)
    }
}

object CloudyHubParsers {
    private const val TMDB_IMG_W500 = "https://image.tmdb.org/t/p/w500"
    private const val TMDB_IMG_ORIGINAL = "https://image.tmdb.org/t/p/original"

    fun tmdbImage(path: String?, original: Boolean = false): String? {
        val clean = path?.trim().orEmpty()
        if (clean.isEmpty() || clean == "null") return null
        if (clean.startsWith("http://") || clean.startsWith("https://")) return clean
        val normalized = if (clean.startsWith("/")) clean else "/$clean"
        return (if (original) TMDB_IMG_ORIGINAL else TMDB_IMG_W500) + normalized
    }

    fun tmdbImageLanguages(language: String, region: String): String {
        val langNorm = language.trim().replace('_', '-')
        val langBase = langNorm.substringBefore('-').lowercase(Locale.ROOT).ifBlank { "es" }
        val reg = region.trim().uppercase(Locale.ROOT)
        val regionalTag = if (reg.length == 2) "$langBase-$reg" else langNorm
        return listOf(langBase, regionalTag, langNorm, "es", "en", "null")
            .distinct()
            .joinToString(",")
    }

    fun parseBestLogoUrl(
        root: JsonNode,
        language: String = CloudyHubSettings.DEFAULT_TMDB_LANGUAGE,
        region: String = CloudyHubSettings.DEFAULT_TMDB_REGION,
        imdbId: String? = null,
        allowMetahubFallback: Boolean = true,
    ): String? {
        val logosNode = root.path("images").path("logos")
        val langBase = language.trim().substringBefore('-').lowercase(Locale.ROOT).ifBlank { "es" }
        val regUpper = region.trim().uppercase(Locale.ROOT)

        data class LogoCandidate(
            val path: String,
            val langTier: Int,
            val isRaster: Boolean,
            val hasGoodWidth: Boolean,
            val voteAvg: Double,
            val width: Int,
        )

        val candidates = mutableListOf<LogoCandidate>()
        if (logosNode.isArray) {
            for (node in logosNode) {
                val rawPath = node.path("file_path").asText("").trim()
                if (rawPath.isEmpty() || rawPath == "null") continue

                val iso639 = node.path("iso_639_1").takeIf { !it.isNull }
                    ?.asText("")?.trim()?.lowercase(Locale.ROOT)?.ifEmpty { null }
                val iso3166 = node.path("iso_3166_1").takeIf { !it.isNull }
                    ?.asText("")?.trim()?.uppercase(Locale.ROOT)?.ifEmpty { null }

                val langTier = when {
                    iso639 == langBase && iso3166 == regUpper -> 5
                    iso639 == langBase && iso3166 == null -> 4
                    iso639 == langBase -> 3
                    iso639 == "en" -> 2
                    iso639 == null -> 1
                    else -> 0
                }
                val isRaster = !rawPath.lowercase(Locale.ROOT).endsWith(".svg")
                val width = node.path("width").asInt(0)
                val voteAvg = node.path("vote_average").asDouble(0.0)
                candidates.add(
                    LogoCandidate(
                        path = rawPath,
                        langTier = langTier,
                        isRaster = isRaster,
                        hasGoodWidth = width <= 0 || width >= 200,
                        voteAvg = voteAvg,
                        width = width,
                    ),
                )
            }
        }

        val best = candidates.sortedWith(
            compareByDescending<LogoCandidate> { it.langTier }
                .thenByDescending { it.isRaster }
                .thenByDescending { it.hasGoodWidth }
                .thenByDescending { it.voteAvg }
                .thenByDescending { it.width },
        ).firstOrNull()

        if (best != null) {
            val rasterPath = if (best.path.lowercase(Locale.ROOT).endsWith(".svg")) {
                best.path.dropLast(4) + ".png"
            } else {
                best.path
            }
            return tmdbImage(rasterPath, original = false)
        }

        val cleanImdb = imdbId?.trim().orEmpty()
        if (allowMetahubFallback && cleanImdb.startsWith("tt")) {
            return "https://images.metahub.space/logo/medium/$cleanImdb/img"
        }
        return null
    }

    private fun extractYear(dateStr: String?): Int? {
        val s = dateStr?.trim().orEmpty()
        if (s.length < 4) return null
        return s.substring(0, 4).toIntOrNull()?.takeIf { it in 1900..2100 }
    }

    private fun isAnimeIndicators(
        genreIds: List<Int>,
        originalLanguage: String?,
        originCountries: List<String>,
    ): Boolean {
        val isAnimation = 16 in genreIds
        val lang = originalLanguage?.lowercase(Locale.ROOT)
        val isAsianOrigin = lang == "ja" || "JP" in originCountries
        return isAnimation && isAsianOrigin
    }

    fun parseTmdbCatalogPage(
        jsonText: String,
        fallbackMediaType: String? = null,
    ): TmdbCatalogPage {
        val root = runCatching { CloudyHubJson.mapper.readTree(jsonText) }.getOrNull()
            ?: return TmdbCatalogPage(emptyList(), 1, 1)
        val page = root.path("page").asInt(1)
        val totalPages = root.path("total_pages").asInt(1)
        val resultsNode = root.path("results")
        if (!resultsNode.isArray) return TmdbCatalogPage(emptyList(), page, totalPages)

        val entries = ArrayList<TmdbCatalogEntry>(resultsNode.size())
        for (node in resultsNode) {
            if (node.path("adult").asBoolean(false)) continue
            val rawMedia = node.path("media_type").asText("").trim().lowercase(Locale.ROOT)
            if (rawMedia == "person") continue
            val mediaType = when (rawMedia) {
                "movie", "tv" -> rawMedia
                else -> fallbackMediaType ?: if (node.hasNonNull("first_air_date") || node.hasNonNull("name")) "tv" else "movie"
            }

            val id = node.path("id").asInt(0)
            if (id <= 0) continue

            val title = node.path("title").asText("").ifBlank {
                node.path("name").asText("").ifBlank {
                    node.path("original_title").asText("").ifBlank {
                        node.path("original_name").asText("")
                    }
                }
            }.trim()
            if (title.isEmpty()) continue

            val originalTitle = node.path("original_title").asText("").ifBlank {
                node.path("original_name").asText("")
            }.trim().takeIf { it.isNotEmpty() && !it.equals(title, ignoreCase = true) }

            val dateStr = node.path("release_date").asText("").ifBlank {
                node.path("first_air_date").asText("")
            }
            val genreIds = node.path("genre_ids").takeIf { it.isArray }
                ?.mapNotNull { it.asInt(0).takeIf { g -> g > 0 } }
                .orEmpty()
            val origCountries = node.path("origin_country").takeIf { it.isArray }
                ?.mapNotNull { it.asText("").takeIf { c -> c.isNotBlank() } }
                .orEmpty()
            val origLang = node.path("original_language").asText("")

            val voteAvg = if (node.hasNonNull("vote_average")) {
                node.path("vote_average").asDouble(0.0).takeIf { it > 0.0 }
            } else {
                null
            }

            entries.add(
                TmdbCatalogEntry(
                    id = id,
                    mediaType = mediaType,
                    title = title,
                    originalTitle = originalTitle,
                    posterUrl = tmdbImage(node.path("poster_path").asText(null), original = false),
                    backdropUrl = tmdbImage(node.path("backdrop_path").asText(null), original = true),
                    year = extractYear(dateStr),
                    voteAverage = voteAvg,
                    isAnime = isAnimeIndicators(genreIds, origLang, origCountries),
                ),
            )
        }
        return TmdbCatalogPage(items = entries, page = page, totalPages = totalPages)
    }

    private fun parseAlternativeTitles(root: JsonNode, preferredTitle: String, originalTitle: String?): List<String> {
        val altRoot = root.path("alternative_titles")
        val arr = when {
            altRoot.path("titles").isArray -> altRoot.path("titles")
            altRoot.path("results").isArray -> altRoot.path("results")
            else -> null
        } ?: return emptyList()

        val priorityCountries = setOf("MX", "US", "ES", "AR", "CO", "GB", "JP")
        val collected = LinkedHashSet<String>()
        for (item in arr) {
            val iso = item.path("iso_3166_1").asText("").uppercase(Locale.ROOT)
            val t = item.path("title").asText("").trim()
            if (t.isNotEmpty() &&
                iso in priorityCountries &&
                !t.equals(preferredTitle, ignoreCase = true) &&
                !t.equals(originalTitle, ignoreCase = true)
            ) {
                collected.add(t)
                if (collected.size >= 8) break
            }
        }
        return collected.toList()
    }

    private fun parseTrailers(root: JsonNode): List<String> {
        val results = root.path("videos").path("results")
        if (!results.isArray) return emptyList()
        val trailers = mutableListOf<String>()
        val others = mutableListOf<String>()
        for (v in results) {
            val site = v.path("site").asText("")
            if (!site.equals("YouTube", ignoreCase = true)) continue
            val key = v.path("key").asText("").trim()
            if (key.isEmpty()) continue
            val url = "https://www.youtube.com/watch?v=$key"
            val type = v.path("type").asText("")
            if (type.equals("Trailer", ignoreCase = true)) {
                trailers.add(url)
            } else {
                others.add(url)
            }
        }
        return (trailers + others).distinct().take(4)
    }

    private fun parseActors(root: JsonNode): List<TmdbActorInfo> {
        val cast = root.path("credits").path("cast")
        if (!cast.isArray) return emptyList()
        val out = mutableListOf<TmdbActorInfo>()
        for (c in cast) {
            val name = c.path("name").asText("").trim()
            if (name.isEmpty()) continue
            val character = c.path("character").asText("").trim().ifEmpty { null }
            val img = tmdbImage(c.path("profile_path").asText(null), original = false)
            out.add(TmdbActorInfo(name = name, character = character, imageUrl = img))
            if (out.size >= 25) break
        }
        return out
    }

    private fun parseContentRating(root: JsonNode, isMovie: Boolean): String? {
        val preferredOrder = listOf("MX", "US", "ES", "AR")
        if (isMovie) {
            val countries = root.path("release_dates").path("results")
            if (!countries.isArray) return null
            for (target in preferredOrder) {
                val match = countries.firstOrNull { it.path("iso_3166_1").asText("").equals(target, true) } ?: continue
                val cert = match.path("release_dates")
                    .firstOrNull { it.path("certification").asText("").isNotBlank() }
                    ?.path("certification")?.asText("")?.trim()
                if (!cert.isNullOrBlank()) return cert
            }
        } else {
            val ratings = root.path("content_ratings").path("results")
            if (!ratings.isArray) return null
            for (target in preferredOrder) {
                val cert = ratings.firstOrNull { it.path("iso_3166_1").asText("").equals(target, true) }
                    ?.path("rating")?.asText("")?.trim()
                if (!cert.isNullOrBlank()) return cert
            }
        }
        return null
    }

    fun parseTmdbDetail(
        jsonText: String,
        mediaType: String,
        language: String = CloudyHubSettings.DEFAULT_TMDB_LANGUAGE,
        region: String = CloudyHubSettings.DEFAULT_TMDB_REGION,
        includeTitleLogo: Boolean = true,
    ): TmdbDetailInfo? {
        val root = runCatching { CloudyHubJson.mapper.readTree(jsonText) }.getOrNull() ?: return null
        val isMovie = mediaType.equals("movie", ignoreCase = true)
        val id = root.path("id").asInt(0)
        if (id <= 0) return null

        val title = root.path("title").asText("").ifBlank {
            root.path("name").asText("").ifBlank {
                root.path("original_title").asText("").ifBlank {
                    root.path("original_name").asText("")
                }
            }
        }.trim()
        if (title.isEmpty()) return null

        val originalTitle = root.path("original_title").asText("").ifBlank {
            root.path("original_name").asText("")
        }.trim().takeIf { it.isNotEmpty() }

        val dateStr = root.path("release_date").asText("").ifBlank {
            root.path("first_air_date").asText("")
        }
        val genresNode = root.path("genres")
        val genreIds = mutableListOf<Int>()
        val genreNames = mutableListOf<String>()
        if (genresNode.isArray) {
            for (g in genresNode) {
                val gid = g.path("id").asInt(0)
                if (gid > 0) genreIds.add(gid)
                val gname = g.path("name").asText("").trim()
                if (gname.isNotEmpty()) genreNames.add(gname)
            }
        }

        val originCountries = root.path("origin_country").takeIf { it.isArray }
            ?.mapNotNull { it.asText("").takeIf { c -> c.isNotBlank() } }
            .orEmpty()
        val origLang = root.path("original_language").asText("")
        val isAnime = isAnimeIndicators(genreIds, origLang, originCountries)

        val runtime = if (isMovie) {
            root.path("runtime").asInt(0).takeIf { it > 0 }
        } else {
            root.path("episode_run_time").takeIf { it.isArray }
                ?.mapNotNull { it.asInt(0).takeIf { r -> r > 0 } }
                ?.average()
                ?.toInt()
                ?.takeIf { it > 0 }
        }

        val imdbId = root.path("imdb_id").asText("").trim().ifBlank {
            root.path("external_ids").path("imdb_id").asText("").trim()
        }.ifEmpty { null }

        val voteAvg = if (root.hasNonNull("vote_average")) {
            root.path("vote_average").asDouble(0.0).takeIf { it > 0.0 }
        } else {
            null
        }

        val recSource = when {
            root.path("recommendations").path("results").isArray &&
                root.path("recommendations").path("results").size() > 0 ->
                root.path("recommendations").path("results")
            root.path("similar").path("results").isArray ->
                root.path("similar").path("results")
            else -> null
        }
        val recs = if (recSource != null) {
            parseTmdbCatalogPage("{\"results\":$recSource}", mediaType).items
        } else {
            emptyList()
        }

        val seasonsList = mutableListOf<TmdbSeasonSummary>()
        if (!isMovie && root.path("seasons").isArray) {
            for (s in root.path("seasons")) {
                val sNum = s.path("season_number").asInt(-1)
                val epCount = s.path("episode_count").asInt(0)
                if (sNum > 0 && epCount > 0) {
                    val sName = s.path("name").asText("").trim().ifEmpty { "Temporada $sNum" }
                    seasonsList.add(TmdbSeasonSummary(sNum, sName, epCount))
                }
            }
        }

        val status = root.path("status").asText("")
        val isOngoing = if (isMovie) {
            null
        } else {
            status.equals("Returning Series", ignoreCase = true) ||
                status.equals("In Production", ignoreCase = true)
        }

        return TmdbDetailInfo(
            id = id,
            mediaType = if (isMovie) "movie" else "tv",
            title = title,
            originalTitle = originalTitle,
            alternativeTitles = parseAlternativeTitles(root, title, originalTitle),
            overview = root.path("overview").asText("").trim().ifEmpty { null },
            posterUrl = tmdbImage(root.path("poster_path").asText(null), original = true),
            backdropUrl = tmdbImage(root.path("backdrop_path").asText(null), original = true),
            logoUrl = if (includeTitleLogo) {
                parseBestLogoUrl(root, language = language, region = region, imdbId = imdbId)
            } else {
                null
            },
            year = extractYear(dateStr),
            runtimeMinutes = runtime,
            voteAverage = voteAvg,
            imdbId = imdbId,
            genres = genreNames,
            isAnime = isAnime,
            isOngoing = isOngoing,
            contentRating = parseContentRating(root, isMovie),
            trailerUrls = parseTrailers(root),
            actors = parseActors(root),
            recommendations = recs,
            seasons = seasonsList,
        )
    }

    fun parseTmdbSeasonEpisodes(jsonText: String, fallbackSeason: Int): List<TmdbEpisodeInfo> {
        val root = runCatching { CloudyHubJson.mapper.readTree(jsonText) }.getOrNull() ?: return emptyList()
        val epsNode = root.path("episodes")
        if (!epsNode.isArray) return emptyList()

        val out = ArrayList<TmdbEpisodeInfo>(epsNode.size())
        for (ep in epsNode) {
            val s = ep.path("season_number").asInt(fallbackSeason)
            val e = ep.path("episode_number").asInt(0)
            if (e <= 0) continue
            val name = ep.path("name").asText("").trim().ifEmpty { "Episodio $e" }
            val overview = ep.path("overview").asText("").trim().ifEmpty { null }
            val still = tmdbImage(ep.path("still_path").asText(null), original = false)
            val airDate = ep.path("air_date").asText("").trim().ifEmpty { null }
            val runtime = ep.path("runtime").asInt(0).takeIf { it > 0 }
            out.add(
                TmdbEpisodeInfo(
                    season = s,
                    episode = e,
                    name = name,
                    overview = overview,
                    stillUrl = still,
                    airDate = airDate,
                    runtime = runtime,
                ),
            )
        }
        return out
    }

    fun parseMdblistResponse(jsonText: String): MdblistSummary? {
        val root = runCatching { CloudyHubJson.mapper.readTree(jsonText) }.getOrNull() ?: return null
        if (root.has("error") && !root.has("ratings")) return null
        val overall = if (root.hasNonNull("score")) root.path("score").asInt(0).takeIf { it > 0 } else null
        val ratingsNode = root.path("ratings")
        val items = mutableListOf<MdblistRatingItem>()
        if (ratingsNode.isArray) {
            for (r in ratingsNode) {
                val src = r.path("source").asText("").trim().lowercase(Locale.ROOT)
                if (src.isEmpty()) continue
                val valNum = if (r.hasNonNull("value") && r.path("value").isNumber) {
                    r.path("value").asDouble()
                } else {
                    null
                }
                val scoreNum = if (r.hasNonNull("score") && r.path("score").isNumber) {
                    r.path("score").asInt()
                } else {
                    null
                }
                val votesNum = if (r.hasNonNull("votes") && r.path("votes").isNumber) {
                    r.path("votes").asInt()
                } else {
                    null
                }
                items.add(MdblistRatingItem(source = src, value = valNum, score = scoreNum, votes = votesNum))
            }
        }
        val keywordSet = LinkedHashSet<String>()
        val keywordsNode = root.path("keywords")
        if (keywordsNode.isArray) {
            for (kw in keywordsNode) {
                val raw = when {
                    kw.isObject -> kw.path("name").asText("")
                    kw.isTextual -> kw.asText("")
                    else -> ""
                }.trim().lowercase(Locale.ROOT)
                if (raw.isNotEmpty()) {
                    keywordSet.add(raw.substringAfterLast('.'))
                }
            }
        }
        if (overall == null && items.isEmpty()) return null
        return MdblistSummary(overallScore = overall, ratings = items, keywords = keywordSet)
    }

    fun buildStandaloneRatingBadges(tmdbVoteAverage: Double?): List<CloudyHubRatingBadge> {
        val avg = tmdbVoteAverage?.takeIf { it in 0.01..10.0 } ?: return emptyList()
        val score100 = (avg * 10.0).roundToInt()
        return listOf(
            CloudyHubRatingBadge(
                source = RatingSource.TMDB,
                formattedValue = score100.toString(),
                numericValue = score100.toDouble(),
            ),
        )
    }

    fun formatHtmlFallbackLine(badges: List<CloudyHubRatingBadge>): String {
        if (badges.isEmpty()) return ""
        return badges.joinToString("&nbsp;&nbsp;&nbsp;") { badge ->
            val shortLabel = when (badge.source) {
                RatingSource.IMDB -> "IMDb"
                RatingSource.TMDB -> "TMDB"
                RatingSource.TRAKT -> "Trakt"
                RatingSource.ROTTEN_TOMATOES -> when (badge.variant) {
                    RtBadgeVariant.CERTIFIED_FRESH, RtBadgeVariant.FRESH -> "RT"
                    RtBadgeVariant.ROTTEN -> "RT"
                    else -> "RT"
                }
                RatingSource.AUDIENCE -> "Popcorn"
                RatingSource.METACRITIC -> "MC"
                RatingSource.LETTERBOXD -> "LB"
                RatingSource.MAL -> "MAL"
            }
            "<font color='${badge.source.valueColorHex}'><b>$shortLabel ${badge.formattedValue}</b></font>"
        }
    }

    fun escapeHtml(raw: String): String =
        raw.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\n", "<br>")

    fun buildTmdbUrl(
        path: String,
        params: Map<String, String>,
        apiKey: String,
    ): String {
        val cleanPath = path.trimStart('/')
        val sb = StringBuilder("https://api.themoviedb.org/3/").append(cleanPath).append("?api_key=")
            .append(URLEncoder.encode(apiKey, "UTF-8"))
        for ((k, v) in params) {
            if (v.isNotBlank()) {
                sb.append('&')
                    .append(URLEncoder.encode(k, "UTF-8"))
                    .append('=')
                    .append(URLEncoder.encode(v, "UTF-8"))
            }
        }
        return sb.toString()
    }
}

data class CloudyHubFeedSpec(
    val id: String,
    val title: String,
    val primaryPath: String,
    val primaryParams: Map<String, String>,
    val primaryFallbackMediaType: String,
    val secondaryPath: String? = null,
    val secondaryParams: Map<String, String> = emptyMap(),
    val secondaryFallbackMediaType: String? = null,
)

object CloudyHubCatalogBuilder {
    private const val FILTER_NOISE_KEYWORDS = "190370|13059|226161|195669"

    fun feedSpecsForCategory(
        category: HomeCategory,
        settings: CloudyHubSettings,
    ): CloudyHubFeedSpec {
        val lang = settings.normalizedLanguage()
        val region = settings.normalizedRegion()
        return when (category) {
            HomeCategory.TRENDING_DAY -> CloudyHubFeedSpec(
                id = "cat:${category.id}",
                title = category.label,
                primaryPath = "trending/all/day",
                primaryParams = mapOf("language" to lang, "include_adult" to "false"),
                primaryFallbackMediaType = "movie",
            )
            HomeCategory.POPULAR_MOVIES -> CloudyHubFeedSpec(
                id = "cat:${category.id}",
                title = category.label,
                primaryPath = "movie/popular",
                primaryParams = mapOf("language" to lang, "region" to region, "include_adult" to "false"),
                primaryFallbackMediaType = "movie",
            )
            HomeCategory.NOW_PLAYING -> CloudyHubFeedSpec(
                id = "cat:${category.id}",
                title = category.label,
                primaryPath = "movie/now_playing",
                primaryParams = mapOf("language" to lang, "region" to region, "include_adult" to "false"),
                primaryFallbackMediaType = "movie",
            )
            HomeCategory.UPCOMING_MOVIES -> CloudyHubFeedSpec(
                id = "cat:${category.id}",
                title = category.label,
                primaryPath = "movie/upcoming",
                primaryParams = mapOf("language" to lang, "region" to region, "include_adult" to "false"),
                primaryFallbackMediaType = "movie",
            )
            HomeCategory.TOP_RATED_MOVIES -> CloudyHubFeedSpec(
                id = "cat:${category.id}",
                title = category.label,
                primaryPath = "movie/top_rated",
                primaryParams = mapOf("language" to lang, "region" to region, "include_adult" to "false"),
                primaryFallbackMediaType = "movie",
            )
            HomeCategory.POPULAR_SERIES -> CloudyHubFeedSpec(
                id = "cat:${category.id}",
                title = category.label,
                primaryPath = "tv/popular",
                primaryParams = mapOf("language" to lang, "include_adult" to "false"),
                primaryFallbackMediaType = "tv",
            )
            HomeCategory.ON_THE_AIR -> CloudyHubFeedSpec(
                id = "cat:${category.id}",
                title = category.label,
                primaryPath = "tv/on_the_air",
                primaryParams = mapOf("language" to lang, "include_adult" to "false"),
                primaryFallbackMediaType = "tv",
            )
            HomeCategory.TOP_RATED_SERIES -> CloudyHubFeedSpec(
                id = "cat:${category.id}",
                title = category.label,
                primaryPath = "tv/top_rated",
                primaryParams = mapOf("language" to lang, "include_adult" to "false"),
                primaryFallbackMediaType = "tv",
            )
            HomeCategory.ANIME_TRENDING -> CloudyHubFeedSpec(
                id = "cat:${category.id}",
                title = category.label,
                primaryPath = "discover/tv",
                primaryParams = mapOf(
                    "language" to lang,
                    "with_genres" to "16",
                    "with_original_language" to "ja",
                    "sort_by" to "popularity.desc",
                    "without_keywords" to FILTER_NOISE_KEYWORDS,
                    "include_adult" to "false",
                ),
                primaryFallbackMediaType = "tv",
            )
            HomeCategory.ACTION -> dualGenreSpec(category, lang, region, movieGenre = "28", tvGenre = "10759")
            HomeCategory.HORROR -> movieGenreSpec(category, lang, region, movieGenre = "27")
            HomeCategory.ROMANCE -> movieGenreSpec(category, lang, region, movieGenre = "10749")
            HomeCategory.COMEDY -> dualGenreSpec(category, lang, region, movieGenre = "35", tvGenre = "35")
            HomeCategory.SCIFI -> dualGenreSpec(category, lang, region, movieGenre = "878", tvGenre = "10765")
            HomeCategory.ANIMATION -> dualGenreSpec(category, lang, region, movieGenre = "16", tvGenre = "16")
            HomeCategory.THRILLER -> movieGenreSpec(category, lang, region, movieGenre = "53,9648")
            HomeCategory.DRAMA -> dualGenreSpec(category, lang, region, movieGenre = "18", tvGenre = "18")
            HomeCategory.FAMILY -> dualGenreSpec(category, lang, region, movieGenre = "10751", tvGenre = "10751")
            HomeCategory.DOCUMENTARY -> dualGenreSpec(category, lang, region, movieGenre = "99", tvGenre = "99")
        }
    }

    private fun movieGenreSpec(
        category: HomeCategory,
        lang: String,
        region: String,
        movieGenre: String,
    ) = CloudyHubFeedSpec(
        id = "cat:${category.id}",
        title = category.label,
        primaryPath = "discover/movie",
        primaryParams = mapOf(
            "language" to lang,
            "region" to region,
            "with_genres" to movieGenre,
            "sort_by" to "popularity.desc",
            "vote_count.gte" to "50",
            "without_keywords" to FILTER_NOISE_KEYWORDS,
            "include_adult" to "false",
        ),
        primaryFallbackMediaType = "movie",
    )

    private fun dualGenreSpec(
        category: HomeCategory,
        lang: String,
        region: String,
        movieGenre: String,
        tvGenre: String,
    ) = CloudyHubFeedSpec(
        id = "cat:${category.id}",
        title = category.label,
        primaryPath = "discover/movie",
        primaryParams = mapOf(
            "language" to lang,
            "region" to region,
            "with_genres" to movieGenre,
            "sort_by" to "popularity.desc",
            "vote_count.gte" to "50",
            "without_keywords" to FILTER_NOISE_KEYWORDS,
            "include_adult" to "false",
        ),
        primaryFallbackMediaType = "movie",
        secondaryPath = "discover/tv",
        secondaryParams = mapOf(
            "language" to lang,
            "with_genres" to tvGenre,
            "sort_by" to "popularity.desc",
            "vote_count.gte" to "30",
            "without_keywords" to FILTER_NOISE_KEYWORDS,
            "include_adult" to "false",
        ),
        secondaryFallbackMediaType = "tv",
    )

    fun feedSpecsForService(
        service: StreamingService,
        settings: CloudyHubSettings,
    ): List<CloudyHubFeedSpec> {
        val lang = settings.normalizedLanguage()
        val region = if (service == StreamingService.HULU) "US" else settings.normalizedRegion()
        val wp = service.watchProviderIds
        val nets = service.networkIds

        if (service.animeFocused) {
            return listOf(
                CloudyHubFeedSpec(
                    id = "svc:${service.id}:anime_series",
                    title = "Series Anime en ${service.displayName}",
                    primaryPath = "discover/tv",
                    primaryParams = mapOf(
                        "language" to lang,
                        "with_watch_providers" to wp,
                        "watch_region" to region,
                        "with_genres" to "16",
                        "sort_by" to "popularity.desc",
                        "without_keywords" to FILTER_NOISE_KEYWORDS,
                    ),
                    primaryFallbackMediaType = "tv",
                ),
                CloudyHubFeedSpec(
                    id = "svc:${service.id}:anime_movies",
                    title = "Películas Anime en ${service.displayName}",
                    primaryPath = "discover/movie",
                    primaryParams = mapOf(
                        "language" to lang,
                        "with_watch_providers" to wp,
                        "watch_region" to region,
                        "with_genres" to "16",
                        "sort_by" to "popularity.desc",
                        "without_keywords" to FILTER_NOISE_KEYWORDS,
                    ),
                    primaryFallbackMediaType = "movie",
                ),
                CloudyHubFeedSpec(
                    id = "svc:${service.id}:anime_top",
                    title = "Anime mejor valorado en ${service.displayName}",
                    primaryPath = "discover/tv",
                    primaryParams = mapOf(
                        "language" to lang,
                        "with_watch_providers" to wp,
                        "watch_region" to region,
                        "with_genres" to "16",
                        "sort_by" to "vote_average.desc",
                        "vote_count.gte" to "40",
                        "without_keywords" to FILTER_NOISE_KEYWORDS,
                    ),
                    primaryFallbackMediaType = "tv",
                ),
                CloudyHubFeedSpec(
                    id = "svc:${service.id}:originals",
                    title = "Originales de ${service.displayName}",
                    primaryPath = "discover/tv",
                    primaryParams = mapOf(
                        "language" to lang,
                        "with_networks" to nets,
                        "sort_by" to "popularity.desc",
                        "without_keywords" to FILTER_NOISE_KEYWORDS,
                    ),
                    primaryFallbackMediaType = "tv",
                ),
            )
        }

        return listOf(
            CloudyHubFeedSpec(
                id = "svc:${service.id}:originals",
                title = "Originales de ${service.displayName}",
                primaryPath = "discover/tv",
                primaryParams = mapOf(
                    "language" to lang,
                    "with_networks" to nets,
                    "sort_by" to "popularity.desc",
                    "without_keywords" to FILTER_NOISE_KEYWORDS,
                ),
                primaryFallbackMediaType = "tv",
            ),
            CloudyHubFeedSpec(
                id = "svc:${service.id}:movies",
                title = "Películas en ${service.displayName}",
                primaryPath = "discover/movie",
                primaryParams = mapOf(
                    "language" to lang,
                    "with_watch_providers" to wp,
                    "watch_region" to region,
                    "sort_by" to "popularity.desc",
                    "without_keywords" to FILTER_NOISE_KEYWORDS,
                ),
                primaryFallbackMediaType = "movie",
            ),
            CloudyHubFeedSpec(
                id = "svc:${service.id}:series",
                title = "Series en ${service.displayName}",
                primaryPath = "discover/tv",
                primaryParams = mapOf(
                    "language" to lang,
                    "with_watch_providers" to wp,
                    "watch_region" to region,
                    "sort_by" to "popularity.desc",
                    "without_keywords" to FILTER_NOISE_KEYWORDS,
                ),
                primaryFallbackMediaType = "tv",
            ),
            CloudyHubFeedSpec(
                id = "svc:${service.id}:new_movies",
                title = "Estrenos en ${service.displayName}",
                primaryPath = "discover/movie",
                primaryParams = mapOf(
                    "language" to lang,
                    "with_watch_providers" to wp,
                    "watch_region" to region,
                    "sort_by" to "primary_release_date.desc",
                    "vote_count.gte" to "15",
                    "without_keywords" to FILTER_NOISE_KEYWORDS,
                ),
                primaryFallbackMediaType = "movie",
            ),
            CloudyHubFeedSpec(
                id = "svc:${service.id}:anime",
                title = "Anime en ${service.displayName}",
                primaryPath = "discover/tv",
                primaryParams = mapOf(
                    "language" to lang,
                    "with_watch_providers" to wp,
                    "watch_region" to region,
                    "with_genres" to "16",
                    "with_original_language" to "ja",
                    "sort_by" to "popularity.desc",
                    "without_keywords" to FILTER_NOISE_KEYWORDS,
                ),
                primaryFallbackMediaType = "tv",
            ),
            CloudyHubFeedSpec(
                id = "svc:${service.id}:top_movies",
                title = "Películas mejor valoradas en ${service.displayName}",
                primaryPath = "discover/movie",
                primaryParams = mapOf(
                    "language" to lang,
                    "with_watch_providers" to wp,
                    "watch_region" to region,
                    "sort_by" to "vote_average.desc",
                    "vote_count.gte" to "150",
                    "without_keywords" to FILTER_NOISE_KEYWORDS,
                ),
                primaryFallbackMediaType = "movie",
            ),
            CloudyHubFeedSpec(
                id = "svc:${service.id}:top_series",
                title = "Series mejor valoradas en ${service.displayName}",
                primaryPath = "discover/tv",
                primaryParams = mapOf(
                    "language" to lang,
                    "with_watch_providers" to wp,
                    "watch_region" to region,
                    "sort_by" to "vote_average.desc",
                    "vote_count.gte" to "100",
                    "without_keywords" to FILTER_NOISE_KEYWORDS,
                ),
                primaryFallbackMediaType = "tv",
            ),
        )
    }
}

class CloudyHubNetworkClient {
    private data class CachedMdblist(
        val summary: MdblistSummary?,
        val storedAtMs: Long,
    )

    private val mdblistCache = ConcurrentHashMap<String, CachedMdblist>()

    fun clearCaches() {
        mdblistCache.clear()
    }

    suspend fun fetchCatalog(
        spec: CloudyHubFeedSpec,
        page: Int,
        settings: CloudyHubSettings,
    ): TmdbCatalogPage {
        val apiKey = settings.effectiveTmdbApiKey()

        suspend fun loadSingle(
            path: String,
            params: Map<String, String>,
            fallbackType: String,
        ): TmdbCatalogPage {
            val fullParams = LinkedHashMap(params)
            fullParams["page"] = page.toString()
            val url = CloudyHubParsers.buildTmdbUrl(path, fullParams, apiKey)
            val res = runCatching { app.get(url, timeout = 12L) }.getOrNull()
            if (res == null || !res.isSuccessful) return TmdbCatalogPage(emptyList(), page, page)
            var parsed = CloudyHubParsers.parseTmdbCatalogPage(res.text, fallbackType)

            // Fallback to US watch_region if strict regional watch_providers returned 0 results on page 1
            if (parsed.items.isEmpty() && page == 1 && fullParams["watch_region"] != null && fullParams["watch_region"] != "US") {
                val usParams = LinkedHashMap(fullParams)
                usParams["watch_region"] = "US"
                val usUrl = CloudyHubParsers.buildTmdbUrl(path, usParams, apiKey)
                val usRes = runCatching { app.get(usUrl, timeout = 12L) }.getOrNull()
                if (usRes != null && usRes.isSuccessful) {
                    parsed = CloudyHubParsers.parseTmdbCatalogPage(usRes.text, fallbackType)
                }
            }
            return parsed
        }

        val first = loadSingle(spec.primaryPath, spec.primaryParams, spec.primaryFallbackMediaType)
        val secPath = spec.secondaryPath
        if (secPath == null || spec.secondaryFallbackMediaType == null) {
            return first
        }
        val second = loadSingle(secPath, spec.secondaryParams, spec.secondaryFallbackMediaType)

        // Interleave Movie + TV entries so genre feeds show balanced movies and series
        val merged = mutableListOf<TmdbCatalogEntry>()
        val seen = HashSet<String>()
        val maxLen = maxOf(first.items.size, second.items.size)
        for (i in 0 until maxLen) {
            first.items.getOrNull(i)?.let { e ->
                if (seen.add("${e.mediaType}:${e.id}")) merged.add(e)
            }
            second.items.getOrNull(i)?.let { e ->
                if (seen.add("${e.mediaType}:${e.id}")) merged.add(e)
            }
        }
        return TmdbCatalogPage(
            items = merged,
            page = page,
            totalPages = maxOf(first.totalPages, second.totalPages),
        )
    }

    suspend fun searchMulti(
        query: String,
        page: Int,
        settings: CloudyHubSettings,
    ): TmdbCatalogPage {
        val url = CloudyHubParsers.buildTmdbUrl(
            "search/multi",
            mapOf(
                "language" to settings.normalizedLanguage(),
                "include_adult" to "false",
                "query" to query,
                "page" to page.toString(),
            ),
            settings.effectiveTmdbApiKey(),
        )
        val res = runCatching { app.get(url, timeout = 12L) }.getOrNull()
            ?: return TmdbCatalogPage(emptyList(), page, page)
        if (!res.isSuccessful) return TmdbCatalogPage(emptyList(), page, page)
        return CloudyHubParsers.parseTmdbCatalogPage(res.text)
    }

    suspend fun fetchDetail(
        tmdbId: Int,
        mediaType: String,
        settings: CloudyHubSettings,
    ): TmdbDetailInfo? {
        val isMovie = mediaType.equals("movie", ignoreCase = true)
        val path = if (isMovie) "movie/$tmdbId" else "tv/$tmdbId"
        val appendParts = mutableListOf(
            "external_ids",
            "alternative_titles",
            "credits",
            "recommendations",
            "similar",
            if (isMovie) "release_dates" else "content_ratings",
        )
        if (settings.showTrailers) appendParts.add("videos")
        if (settings.showTitleLogos) appendParts.add("images")

        val lang = settings.normalizedLanguage()
        val region = settings.normalizedRegion()
        val params = LinkedHashMap<String, String>().apply {
            put("language", lang)
            put("append_to_response", appendParts.joinToString(","))
            if (settings.showTrailers) {
                put("include_video_language", "es,en,null")
            }
            if (settings.showTitleLogos) {
                put("include_image_language", CloudyHubParsers.tmdbImageLanguages(lang, region))
            }
        }
        val url = CloudyHubParsers.buildTmdbUrl(path, params, settings.effectiveTmdbApiKey())
        val res = runCatching { app.get(url, timeout = 15L) }.getOrNull() ?: return null
        if (!res.isSuccessful) return null
        return CloudyHubParsers.parseTmdbDetail(
            jsonText = res.text,
            mediaType = if (isMovie) "movie" else "tv",
            language = lang,
            region = region,
            includeTitleLogo = settings.showTitleLogos,
        )
    }

    suspend fun fetchSeasonEpisodes(
        tmdbId: Int,
        seasonNumber: Int,
        settings: CloudyHubSettings,
    ): List<TmdbEpisodeInfo> {
        val url = CloudyHubParsers.buildTmdbUrl(
            "tv/$tmdbId/season/$seasonNumber",
            mapOf("language" to settings.normalizedLanguage()),
            settings.effectiveTmdbApiKey(),
        )
        val res = runCatching { app.get(url, timeout = 12L) }.getOrNull() ?: return emptyList()
        if (!res.isSuccessful) return emptyList()
        return CloudyHubParsers.parseTmdbSeasonEpisodes(res.text, seasonNumber)
    }

    suspend fun fetchMdblist(
        tmdbId: Int,
        mediaType: String,
        settings: CloudyHubSettings,
    ): MdblistSummary? {
        val apiKey = settings.mdblistApiKey.trim()
        if (apiKey.isEmpty()) return null

        val mdbMediaType = if (mediaType.equals("movie", ignoreCase = true)) "movie" else "show"
        val cacheKey = "$mdbMediaType:$tmdbId:$apiKey"
        val now = System.currentTimeMillis()
        mdblistCache[cacheKey]?.let { cached ->
            if (now - cached.storedAtMs < MDBLIST_CACHE_TTL_MS) {
                return cached.summary
            }
        }

        val url = "https://api.mdblist.com/tmdb/$mdbMediaType/$tmdbId?apikey=" +
            URLEncoder.encode(apiKey, "UTF-8") +
            "&append_to_response=keyword"
        val res = runCatching { app.get(url, timeout = 10L) }.getOrNull()
        val parsed = if (res != null && res.isSuccessful) {
            CloudyHubParsers.parseMdblistResponse(res.text)
        } else {
            null
        }
        mdblistCache[cacheKey] = CachedMdblist(parsed, now)
        return parsed
    }

    companion object {
        private const val MDBLIST_CACHE_TTL_MS = 6 * 60 * 60 * 1000L // 6 hours to preserve free 1k/day quota
    }
}
