package com.menorah.cloudyhub

import java.text.Normalizer
import java.util.Locale

data class SourceSearchCandidate(
    val title: String,
    val url: String,
    val year: Int? = null,
    val isMovieLike: Boolean? = null,
    val isSeriesLike: Boolean? = null,
    val isAnimeLike: Boolean? = null,
)

data class SourceEpisodeCandidate(
    val season: Int? = null,
    val episode: Int? = null,
    val title: String? = null,
    val data: String,
    val index: Int = 0,
)

data class CloudyHubPlayPayload(
    val tmdbId: Int,
    val imdbId: String? = null,
    val mediaType: String, // "movie" or "tv"
    val isAnime: Boolean = false,
    val title: String,
    val originalTitle: String? = null,
    val alternativeTitles: List<String> = emptyList(),
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
) {
    fun candidateTitles(): List<String> {
        val out = LinkedHashSet<String>()
        if (title.isNotBlank()) out.add(title.trim())
        if (!originalTitle.isNullOrBlank()) out.add(originalTitle.trim())
        for (alt in alternativeTitles) {
            if (alt.isNotBlank()) out.add(alt.trim())
        }
        return out.toList()
    }

    fun isMovie(): Boolean = mediaType.equals("movie", ignoreCase = true)
}

data class CapturedStreamMeta(
    val providerName: String,
    val source: String,
    val name: String,
    val url: String,
    val referer: String = "",
    val quality: Int = 0,
    val hasExplicitAudioTracks: Boolean = false,
)

object CloudyHubAudio {
    private val SUB_PATTERNS = listOf(
        Regex("""\bsubtitulad[oa]s?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bsub[\s._-]*(esp|español|espanol|lat|latino|eng|ing|jap|jp)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(espsub|engsub|vose|vos|subbed)\b""", RegexOption.IGNORE_CASE),
        Regex("""[\[\(\|\s]sub[\]\)\|\s]?$""", RegexOption.IGNORE_CASE),
        Regex("""[\[\(]\s*sub\s*[\]\)]""", RegexOption.IGNORE_CASE),
    )

    private val LAT_PATTERNS = listOf(
        Regex("""\blatino\b""", RegexOption.IGNORE_CASE),
        Regex("""\bespañol\s+latino\b""", RegexOption.IGNORE_CASE),
        Regex("""\bespanol\s+latino\b""", RegexOption.IGNORE_CASE),
        Regex("""\bes-419\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(lat|mx)\b""", RegexOption.IGNORE_CASE),
        Regex("""[\[\(\|]\s*lat\s*[\]\)\|]""", RegexOption.IGNORE_CASE),
    )

    private val CAST_PATTERNS = listOf(
        Regex("""\bcastellano\b""", RegexOption.IGNORE_CASE),
        Regex("""\bes-es\b""", RegexOption.IGNORE_CASE),
        Regex("""\bespañol\s+españa\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(cast|esp|español|espanol)\b""", RegexOption.IGNORE_CASE),
    )

    private val ENG_PATTERNS = listOf(
        Regex("""\b(english|inglés|ingles|eng)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bv\.?o\.?\b""", RegexOption.IGNORE_CASE),
    )

    private val DUAL_PATTERN = Regex("""\bdual(\s+audio)?\b""", RegexOption.IGNORE_CASE)

    fun classify(
        source: String,
        name: String,
        url: String = "",
    ): AudioLanguage {
        val combined = "$source $name".trim()
        if (combined.isBlank() && url.isBlank()) return AudioLanguage.UNKNOWN

        // Check Dual explicitly first so dual-audio streams are never silently dropped
        if (DUAL_PATTERN.containsMatchIn(combined)) {
            if (LAT_PATTERNS.any { it.containsMatchIn(combined) }) return AudioLanguage.LATINO
            return AudioLanguage.UNKNOWN
        }

        // Check Subtitled BEFORE generic Spanish words ("Sub Español" must be SUBTITLED, not CASTELLANO)
        if (SUB_PATTERNS.any { it.containsMatchIn(combined) }) return AudioLanguage.SUBTITLED
        if (LAT_PATTERNS.any { it.containsMatchIn(combined) }) return AudioLanguage.LATINO
        if (CAST_PATTERNS.any { it.containsMatchIn(combined) }) return AudioLanguage.CASTELLANO
        if (ENG_PATTERNS.any { it.containsMatchIn(combined) }) return AudioLanguage.ENGLISH

        // Subtle URL hints only as secondary signal
        if (url.contains("latino", ignoreCase = true)) return AudioLanguage.LATINO
        if (url.contains("castellano", ignoreCase = true)) return AudioLanguage.CASTELLANO
        if (url.contains("subtitulado", ignoreCase = true)) return AudioLanguage.SUBTITLED

        return AudioLanguage.UNKNOWN
    }

    fun formatDisplayName(
        providerName: String,
        originalName: String,
        detectedAudio: AudioLanguage,
    ): String {
        val cleanName = originalName.trim().ifEmpty { providerName }
        val hasProviderTag = cleanName.contains("[$providerName]", ignoreCase = true)
        val hasAudioBadge = detectedAudio.badge.isNotEmpty() &&
            Regex("""\[${Regex.escape(detectedAudio.badge)}\]""", RegexOption.IGNORE_CASE)
                .containsMatchIn(cleanName)

        val parts = mutableListOf<String>()
        if (detectedAudio.badge.isNotEmpty() && !hasAudioBadge) {
            parts.add("[${detectedAudio.badge}]")
        }
        if (!hasProviderTag) {
            parts.add("[$providerName]")
        }
        parts.add(cleanName)
        return parts.joinToString(" ")
    }

    fun formatSourceName(providerName: String, originalSource: String): String {
        val cleanSource = originalSource.trim()
        return when {
            cleanSource.isEmpty() -> providerName
            cleanSource.equals(providerName, ignoreCase = true) -> providerName
            cleanSource.contains(providerName, ignoreCase = true) -> cleanSource
            else -> "$providerName · $cleanSource"
        }
    }

    fun <T> filterSortAndDeduplicate(
        items: List<T>,
        settings: CloudyHubSettings,
        providerOrder: List<String>,
        metaOf: (T) -> CapturedStreamMeta,
    ): List<T> {
        val orderRank = HashMap<String, Int>()
        providerOrder.forEachIndexed { idx, p -> orderRank[p] = idx }

        val targetPreferred = settings.preferredAudioEnum().targetLanguage()

        data class RankedItem<X>(
            val item: X,
            val meta: CapturedStreamMeta,
            val audio: AudioLanguage,
            val audioRank: Int,
            val providerRank: Int,
        )

        val filtered = ArrayList<RankedItem<T>>(items.size)
        for (item in items) {
            val meta = metaOf(item)
            val audio = classify(meta.source, meta.name, meta.url)
            val allowed = settings.isAudioAllowed(audio) ||
                (meta.hasExplicitAudioTracks && settings.allowUntagged)
            if (!allowed) continue

            val audioRank = when {
                targetPreferred != null && audio == targetPreferred -> 0
                audio == AudioLanguage.LATINO -> 1
                audio == AudioLanguage.CASTELLANO -> 2
                audio == AudioLanguage.SUBTITLED -> 3
                audio == AudioLanguage.ENGLISH -> 4
                else -> 5
            }
            val pRank = orderRank[meta.providerName] ?: Int.MAX_VALUE
            filtered.add(RankedItem(item, meta, audio, audioRank, pRank))
        }

        val sorted = filtered.sortedWith(
            compareBy<RankedItem<T>>(
                { it.audioRank },
                { -it.meta.quality },
                { it.providerRank },
                { it.meta.providerName.lowercase(Locale.ROOT) },
            ),
        )

        val seenUrls = HashSet<String>()
        val deduped = ArrayList<T>(sorted.size)
        for (entry in sorted) {
            val key = "${entry.meta.url.trim()}|${entry.meta.referer.trim()}"
            if (seenUrls.add(key)) {
                deduped.add(entry.item)
            }
        }
        return deduped
    }
}

object CloudyHubMatcher {
    private val NOISE_PARENS_REGEX = Regex(
        """[\[\(]\s*(?:latino|castellano|español|espanol|subtitulad[oa]|sub\s*esp|hd|full\s*hd|4k|1080p|720p|cam|dual|doblada|online|pelicula|serie)\s*[\]\)]""",
        RegexOption.IGNORE_CASE,
    )
    private val TRAILING_SEASON_REGEX = Regex(
        """\b(?:temporada|season|parte|part)\s*\d+\b""",
        RegexOption.IGNORE_CASE,
    )
    private val TRAILING_YEAR_REGEX = Regex("""\(\s*((?:19|20)\d{2})\s*\)\s*$""")
    private val DIACRITICS_REGEX = Regex("""\p{Mn}+""")
    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9\s]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val STOP_WORDS = setOf("the", "el", "la", "los", "las", "a", "an", "un", "una", "de", "del", "of")

    fun extractYearFromTitle(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        return TRAILING_YEAR_REGEX.find(raw.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun normalizeTitle(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var s = raw.trim()
        s = NOISE_PARENS_REGEX.replace(s, " ")
        s = TRAILING_YEAR_REGEX.replace(s, " ")
        s = TRAILING_SEASON_REGEX.replace(s, " ")
        s = Normalizer.normalize(s, Normalizer.Form.NFD)
        s = DIACRITICS_REGEX.replace(s, "")
        s = s.lowercase(Locale.ROOT)
        s = NON_ALNUM_REGEX.replace(s, " ")
        s = MULTI_SPACE_REGEX.replace(s, " ").trim()
        return s
    }

    private fun significantTokens(normalized: String): Set<String> {
        val rawTokens = normalized.split(' ').filter { it.isNotEmpty() }
        val filtered = rawTokens.filter { it !in STOP_WORDS }.toSet()
        return filtered.ifEmpty { rawTokens.toSet() }
    }

    fun scoreCandidate(
        payload: CloudyHubPlayPayload,
        candidate: SourceSearchCandidate,
    ): Int {
        val candNorm = normalizeTitle(candidate.title)
        if (candNorm.isEmpty()) return Int.MIN_VALUE

        val targetNorms = payload.candidateTitles()
            .map { normalizeTitle(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (targetNorms.isEmpty()) return Int.MIN_VALUE

        val candTokens = significantTokens(candNorm)
        var bestTitleScore = Int.MIN_VALUE

        for (target in targetNorms) {
            val targetTokens = significantTokens(target)
            val intersection = candTokens.intersect(targetTokens).size
            val union = candTokens.union(targetTokens).size
            val jaccard = if (union > 0) (intersection * 65) / union else 0

            val titleScore = when {
                candNorm == target -> 120
                candTokens.isNotEmpty() && candTokens == targetTokens -> 105
                candNorm.startsWith("$target ") || target.startsWith("$candNorm ") -> {
                    // Penalize long spin-offs / sequels slightly vs exact hits
                    val lenRatio = minOf(candNorm.length, target.length).toDouble() /
                        maxOf(candNorm.length, target.length).coerceAtLeast(1)
                    if (lenRatio >= 0.65) 75 else 35
                }
                else -> jaccard
            }
            if (titleScore > bestTitleScore) bestTitleScore = titleScore
        }

        if (bestTitleScore < 45) return bestTitleScore - 100

        var total = bestTitleScore

        // Media type matching
        val wantMovie = payload.isMovie()
        if (candidate.isMovieLike != null || candidate.isSeriesLike != null || candidate.isAnimeLike != null) {
            val candIsMovie = candidate.isMovieLike == true && candidate.isSeriesLike != true
            val candIsSeries = candidate.isSeriesLike == true || candidate.isAnimeLike == true
            if (wantMovie) {
                total += when {
                    candIsMovie -> 30
                    candidate.isSeriesLike == true && candidate.isMovieLike != true -> -55
                    else -> 0
                }
            } else {
                total += when {
                    candIsSeries -> 30
                    candIsMovie -> -55
                    else -> 0
                }
            }
        }

        // Year matching
        if (payload.year != null && candidate.year != null) {
            val diff = kotlin.math.abs(payload.year - candidate.year)
            total += when {
                diff == 0 -> 35
                diff == 1 -> 15
                diff <= 2 -> if (wantMovie) -25 else 0
                else -> if (wantMovie) -120 else -35
            }
        }

        return total
    }

    fun pickBestCandidate(
        payload: CloudyHubPlayPayload,
        candidates: List<SourceSearchCandidate>,
        minScore: Int = 65,
    ): SourceSearchCandidate? {
        var best: SourceSearchCandidate? = null
        var bestScore = minScore - 1
        for (cand in candidates) {
            val score = scoreCandidate(payload, cand)
            if (score > bestScore) {
                bestScore = score
                best = cand
            }
        }
        return best
    }

    fun findMatchingEpisode(
        episodes: List<SourceEpisodeCandidate>,
        targetSeason: Int?,
        targetEpisode: Int?,
    ): SourceEpisodeCandidate? {
        if (episodes.isEmpty()) return null
        if (targetEpisode == null) return episodes.firstOrNull()

        val wantSeason = targetSeason ?: 1

        // 1. Exact season + episode match
        episodes.firstOrNull { ep ->
            ep.season == wantSeason && ep.episode == targetEpisode
        }?.let { return it }

        // 2. Season-less providers (common for anime or single-season listings)
        if (wantSeason == 1) {
            episodes.firstOrNull { ep ->
                (ep.season == null || ep.season <= 1) && ep.episode == targetEpisode
            }?.let { return it }
        }

        // 3. Parse "1x05", "S02E03", or trailing episode number from episode title
        val seRegex = Regex("""(?:S0*(\d+)\s*E0*(\d+)|(\d+)\s*[xX]\s*0*(\d+))""", RegexOption.IGNORE_CASE)
        for (ep in episodes) {
            val m = ep.title?.let { seRegex.find(it) } ?: continue
            val s = (m.groupValues[1].ifEmpty { m.groupValues[3] }).toIntOrNull()
            val e = (m.groupValues[2].ifEmpty { m.groupValues[4] }).toIntOrNull()
            if (s == wantSeason && e == targetEpisode) return ep
        }

        // 4. Anime single-season fallback when all episodes have season == null / 0 and episode matches directly
        val distinctSeasons = episodes.mapNotNull { it.season }.distinct()
        if (distinctSeasons.size <= 1) {
            episodes.firstOrNull { it.episode == targetEpisode }?.let { return it }
        }

        return null
    }
}
