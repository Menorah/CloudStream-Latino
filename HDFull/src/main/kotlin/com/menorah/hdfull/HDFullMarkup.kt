package com.menorah.hdfull

import com.fasterxml.jackson.databind.JsonNode
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.util.Locale

internal enum class HDFullMediaKind {
    MOVIE,
    SERIES,
    ANIME,
    EPISODE,
    LIST,
}

internal data class HDFullCatalogCard(
    val title: String,
    val url: String,
    val posterUrl: String?,
    val kind: HDFullMediaKind,
    val rating10: Double? = null,
    val languages: List<String> = emptyList(),
)

internal data class HDFullPagedResult(
    val items: List<HDFullCatalogCard>,
    val hasNext: Boolean,
    val nextPageUrl: String? = null,
)

internal data class HDFullEpisodeRecord(
    val id: String,
    val season: Int,
    val episode: Int,
    val showTitle: String,
    val episodeTitle: String,
    val showPermalink: String,
    val episodeUrl: String,
    val showUrl: String,
    val thumbUrl: String?,
    val showPosterUrl: String?,
    val languages: List<String>,
)

internal data class HDFullSeasonRef(
    val seasonNumber: Int,
    val name: String,
    val url: String,
)

internal data class HDFullPlayableMirror(
    val id: String,
    val providerId: String,
    val serverName: String,
    val embedUrl: String,
    val langCode: String,
    val quality: String,
)

internal data class HDFullDetailData(
    val kind: HDFullMediaKind,
    val title: String,
    val url: String,
    val showId: String? = null,
    val showPermalink: String? = null,
    val posterUrl: String?,
    val backdropUrl: String?,
    val plot: String?,
    val year: Int?,
    val rating10: Double?,
    val imdbUrl: String?,
    val genres: List<String>,
    val actors: List<String>,
    val director: String?,
    val isOngoing: Boolean?,
    val parentSeriesUrl: String? = null,
    val seasons: List<HDFullSeasonRef> = emptyList(),
    val fallbackEpisodes: List<HDFullEpisodeRecord> = emptyList(),
    val listItems: List<HDFullCatalogCard> = emptyList(),
    val playableMirrors: List<HDFullPlayableMirror> = emptyList(),
)

internal object HDFullMarkup {
    val MAIN_PAGE_ENTRIES: List<Pair<String, String>> = listOf(
        "home:movies-new" to "Películas Estreno",
        "home:movies-updated" to "Películas Actualizadas",
        "catalog:/peliculas/date" to "Películas",
        "catalog:/peliculas/imdb_rating" to "Películas Mejor Valoradas",
        "catalog:/series/date" to "Series",
        "catalog:/series/imdb_rating" to "Series Mejor Valoradas",
        "home:recommended" to "Recomendadas HDFull",
        "home:popular-movies" to "Películas Más Vistas",
        "home:popular-shows" to "Series Más Vistas",
        "catalog:/tags-tv/anime" to "Anime (Series)",
        "catalog:/tags-tv/dorama" to "Doramas",
        "catalog:/tags-peliculas/action" to "Acción",
        "catalog:/tags-peliculas/animation" to "Animación",
        "catalog:/tags-peliculas/adventure" to "Aventura",
        "catalog:/tags-peliculas/science-fiction" to "Ciencia Ficción",
        "catalog:/tags-peliculas/comedy" to "Comedia",
        "catalog:/tags-peliculas/crime" to "Crimen",
        "catalog:/tags-peliculas/documentary" to "Documental",
        "catalog:/tags-peliculas/drama" to "Drama",
        "catalog:/tags-peliculas/fantasy" to "Fantasía",
        "catalog:/tags-peliculas/mystery" to "Misterio",
        "catalog:/tags-peliculas/romance" to "Romance",
        "catalog:/tags-peliculas/thriller" to "Suspenso",
        "catalog:/tags-peliculas/horror" to "Terror",
    )

    private val BG_URL_REGEX = Regex("""url\(\s*['"]?([^)'"\s]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)
    private val SID_REGEX = Regex("""\bvar\s+sid\s*=\s*['"]?(\d+)['"]?\s*;?""")
    private val SSID_REGEX = Regex("""\bvar\s+ssid\s*=\s*['"]?([A-Za-z0-9_-]+)['"]?\s*;?""")
    private val SEASON_NUM_URL_REGEX = Regex("""/(?:temporada|season)-(\d+)(?:[/?#]|$)""", RegexOption.IGNORE_CASE)
    private val SHOW_SLUG_REGEX = Regex("""/(?:serie|show)/([^/?#]+)""", RegexOption.IGNORE_CASE)
    private val SEASON_EP_REGEX = Regex("""(\d+)\s*[xX]\s*(\d+)""")
    private val EPISODE_URL_REGEX = Regex("""/(?:temporada|season)-(\d+)/(?:episodio|episode)-(\d+)""", RegexOption.IGNORE_CASE)
    private val YEAR_URL_REGEX = Regex("""/buscar/year/(\d{4})""", RegexOption.IGNORE_CASE)
    private val TRAILER_REGEX = Regex("""(?:youtube\.com/embed/|youtu\.be/)([A-Za-z0-9_-]{11})""")

    fun resolveUrl(baseUrl: String, raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty() || clean.startsWith("javascript:", ignoreCase = true) || clean.startsWith("#")) {
            return null
        }
        val normalizedBase = HDFullAuthHelper.normalizeBaseUrl(baseUrl)
        return when {
            clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true) -> clean
            clean.startsWith("//") -> "https:$clean"
            clean.startsWith("./") -> null // Saved local HTML assets only
            clean.startsWith("/") -> "$normalizedBase$clean"
            else -> "$normalizedBase/$clean"
        }
    }

    fun resolveCdnOrSiteUrl(baseUrl: String, raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        if (clean.startsWith("./")) {
            val fileName = clean.substringAfterLast('/')
            if (fileName.isEmpty()) return null
            val prefix = when {
                fileName.startsWith("ethumb_") -> "tthumb/220x124"
                fileName.startsWith("movie_") || fileName.startsWith("show_") -> "tthumb/130x190"
                else -> "thumbs"
            }
            return "${HDFullAuthHelper.CDN_URL}/$prefix/$fileName"
        }
        return resolveUrl(baseUrl, clean)
    }

    fun cdnThumbUrl(size: String, imageName: String?): String? {
        val clean = imageName?.trim().orEmpty()
        if (clean.isEmpty()) return null
        if (clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)) {
            return clean
        }
        return "${HDFullAuthHelper.CDN_URL}/tthumb/$size/${clean.trimStart('/')}"
    }

    fun isSiteUrl(url: String?, baseUrl: String = HDFullAuthHelper.DEFAULT_MAIN_URL): Boolean {
        if (url.isNullOrBlank()) return false
        val host = runCatching { URI(url).host?.lowercase(Locale.ROOT) }.getOrNull() ?: return false
        val baseHost = runCatching { URI(HDFullAuthHelper.normalizeBaseUrl(baseUrl)).host?.lowercase(Locale.ROOT) }
            .getOrNull()
        return host == baseHost ||
            host == "hdfull.org" || host.endsWith(".hdfull.org") ||
            host == "hdfull.sbs" || host.endsWith(".hdfull.sbs") ||
            host == "hdfull.tv" || host.endsWith(".hdfull.tv")
    }

    fun detectKindFromUrl(url: String): HDFullMediaKind {
        val lower = url.lowercase(Locale.ROOT)
        return when {
            EPISODE_URL_REGEX.containsMatchIn(lower) -> HDFullMediaKind.EPISODE
            "/pelicula/" in lower || "/movie/" in lower -> HDFullMediaKind.MOVIE
            "/lista/" in lower || "/list/" in lower -> HDFullMediaKind.LIST
            "/serie/" in lower || "/show/" in lower -> HDFullMediaKind.SERIES
            else -> HDFullMediaKind.MOVIE
        }
    }

    fun extractShowUrlFromEpisodeUrl(episodeUrl: String, baseUrl: String): String? {
        val resolved = resolveUrl(baseUrl, episodeUrl) ?: return null
        val stripped = resolved.replace(EPISODE_URL_REGEX, "")
        return if (stripped != resolved) stripped.trimEnd('/') else null
    }

    fun buildShowUrl(baseUrl: String, permalink: String, uiLanguage: String = "es"): String {
        val base = HDFullAuthHelper.normalizeBaseUrl(baseUrl)
        val prefix = if (uiLanguage.equals("en", ignoreCase = true)) "show" else "serie"
        return "$base/$prefix/${permalink.trim('/')}"
    }

    fun buildEpisodeUrl(
        baseUrl: String,
        permalink: String,
        season: Int,
        episode: Int,
        uiLanguage: String = "es",
    ): String {
        val base = HDFullAuthHelper.normalizeBaseUrl(baseUrl)
        return if (uiLanguage.equals("en", ignoreCase = true)) {
            "$base/show/${permalink.trim('/')}/season-$season/episode-$episode"
        } else {
            "$base/serie/${permalink.trim('/')}/temporada-$season/episodio-$episode"
        }
    }

    fun normalizeLangCode(raw: String?): String {
        val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
        return when {
            clean == "LAT" || "LAT" in clean -> "LAT"
            clean == "ESPSUB" || clean == "SUB" || "SUBTÍTULO ESPAÑOL" in clean || "SUBTITULO ESP" in clean || "SPANISH SUB" in clean -> "ESPSUB"
            clean == "ESP" || clean == "SPA" || "ESPAÑOL" in clean || "CASTELLANO" in clean || "SPANISH DUB" in clean -> "ESP"
            clean == "ENGSUB" || "SUBTÍTULO INGL" in clean || "ENGLISH SUB" in clean -> "ENGSUB"
            clean == "ENG" || "ORIGINAL" in clean || "INGL" in clean || "ENGLISH" in clean -> "ENG"
            else -> clean.ifEmpty { "LAT" }
        }
    }

    fun displayLangBadge(langCode: String): String = when (normalizeLangCode(langCode)) {
        "LAT" -> "LAT"
        "ESP" -> "ESP"
        "ESPSUB" -> "SUB"
        "ENG" -> "ENG"
        "ENGSUB" -> "EN-SUB"
        else -> langCode
    }

    fun formatQualityLabel(raw: String?): String {
        val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when (clean) {
            "hd1080", "1080p" -> "HD1080"
            "hd720", "720p" -> "HD720"
            "hdtv" -> "HDTV"
            "rhdtv" -> "HDRip"
            "dvdrip" -> "DVDRip"
            "dvdscr" -> "DVDScr"
            "ts" -> "TS"
            "cam" -> "Cam"
            "" -> ""
            else -> clean.uppercase(Locale.ROOT)
        }
    }

    fun qualityRank(raw: String?): Int = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "hd1080", "1080p" -> 0
        "hd720", "720p" -> 1
        "hdtv" -> 2
        "rhdtv" -> 3
        "dvdrip" -> 4
        "dvdscr" -> 5
        "ts" -> 6
        "cam" -> 7
        else -> 4
    }

    private fun parseCardRatingTo10(card: Element): Double? {
        val ratingEl = card.selectFirst(".rating-pod .right .rating") ?: return null
        val text = ratingEl.text().trim()
        // Format is e.g. "47" (from `4<b class="dec">7</b>`) or "4.7" or "2x01" (for episodes!)
        if (text.contains("x", ignoreCase = true)) return null
        val normalized: Double = (if ('.' in text) {
            text.toDoubleOrNull()
        } else if (text.length == 2 && text.all { it.isDigit() }) {
            "${text[0]}.${text[1]}".toDoubleOrNull()
        } else {
            text.toDoubleOrNull()
        }) ?: return null
        return if (normalized in 0.0..5.0) (normalized * 2.0) else normalized.coerceIn(0.0, 10.0)
    }

    private fun extractLanguagesFromCard(card: Element): List<String> {
        val langs = linkedSetOf<String>()
        for (el in card.select(".item-flag")) {
            val cls = el.classNames().firstOrNull { it.startsWith("item-flag-") } ?: continue
            langs.add(normalizeLangCode(cls.removePrefix("item-flag-")))
        }
        for (img in card.select(".rating-pod .left img[src]")) {
            val src = img.attr("src").lowercase(Locale.ROOT)
            when {
                "lat.png" in src -> langs.add("LAT")
                "spa.png" in src || "esp.png" in src -> langs.add("ESP")
                "engsub.png" in src -> langs.add("ENGSUB")
                "sub.png" in src -> langs.add("ESPSUB")
                "eng.png" in src -> langs.add("ENG")
            }
        }
        return langs.toList()
    }

    fun parseCatalogPage(
        doc: Document,
        baseUrl: String = HDFullAuthHelper.DEFAULT_MAIN_URL,
        currentPage: Int = 1,
    ): HDFullPagedResult {
        val cards = doc.select("div.span-6.tt.view, div.span-6.inner-6.tt.view")
        val items = ArrayList<HDFullCatalogCard>(cards.size)
        val seenUrls = HashSet<String>(cards.size)

        for (card in cards) {
            val anchor = card.selectFirst(".item a[href], h5 a.link[href]") ?: continue
            val rawHref = anchor.attr("href")
            val resolvedHref = resolveUrl(baseUrl, rawHref) ?: continue
            if (!isSiteUrl(resolvedHref, baseUrl)) continue
            if (!seenUrls.add(resolvedHref)) continue

            val img = card.selectFirst("img.img-preview, .item img")
            val titleLink = card.selectFirst("h5 a.link")
            val epRatingText = card.selectFirst(".rating-pod .right .rating")?.text()
                ?.takeIf { SEASON_EP_REGEX.containsMatchIn(it) }?.trim()

            val rawTitle = titleLink?.text()?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: titleLink?.attr("title")?.trim()?.takeIf { it.isNotEmpty() }
                ?: img?.attr("alt")?.trim()?.takeIf { it.isNotEmpty() }
                ?: img?.attr("title")?.trim()?.takeIf { it.isNotEmpty() }
                ?: anchor.attr("title").trim()
            if (rawTitle.isEmpty()) continue

            val kind = detectKindFromUrl(resolvedHref)
            val fullEpAlt = img?.attr("alt")?.trim().orEmpty()
            val title = if (kind == HDFullMediaKind.EPISODE && fullEpAlt.isNotEmpty()) {
                fullEpAlt
            } else if (kind == HDFullMediaKind.EPISODE && epRatingText != null && !rawTitle.contains(epRatingText)) {
                "$rawTitle $epRatingText"
            } else {
                rawTitle
            }

            val poster = resolveCdnOrSiteUrl(baseUrl, img?.attr("src"))
            items.add(
                HDFullCatalogCard(
                    title = title,
                    url = resolvedHref,
                    posterUrl = poster,
                    kind = kind,
                    rating10 = parseCardRatingTo10(card),
                    languages = extractLanguagesFromCard(card),
                ),
            )
        }

        // Detect pagination in #row-pages-wrapper or .pagination
        var nextUrl: String? = null
        var hasNext = false
        val pagLinks = doc.select("#row-pages-wrapper a[href], .pagination a[href]")
        for (a in pagLinks) {
            val text = a.text().trim()
            val href = resolveUrl(baseUrl, a.attr("href")) ?: continue
            if (!isSiteUrl(href, baseUrl)) continue
            val pageNum = text.toIntOrNull()
            if (text == "»" || text == "›" || text.equals("Next", ignoreCase = true)) {
                nextUrl = href
                hasNext = true
                break
            } else if (pageNum != null && pageNum == currentPage + 1) {
                nextUrl = href
                hasNext = true
            } else if (pageNum != null && pageNum > currentPage) {
                hasNext = true
            }
        }

        return HDFullPagedResult(
            items = items,
            hasNext = hasNext,
            nextPageUrl = nextUrl,
        )
    }

    fun parseHomeSection(
        doc: Document,
        sectionKey: String,
        baseUrl: String = HDFullAuthHelper.DEFAULT_MAIN_URL,
    ): List<HDFullCatalogCard> {
        for (h3 in doc.select("h3.section-title")) {
            val href = h3.select("a[href]").firstOrNull()?.attr("href").orEmpty().lowercase(Locale.ROOT)
            val text = h3.text().trim().lowercase(Locale.ROOT)

            val matched = when (sectionKey) {
                "home:my-shows" -> "/my-shows" in href || "continuar viendo" in text || "continue watching" in text
                "home:recommended" -> "recomendadas" in text || "recommended" in text
                "home:popular-movies" -> "películas mas vistas" in text || "películas más vistas" in text || "most viewed movies" in text
                "home:popular-shows" -> "series mas vistas" in text || "series más vistas" in text || "most viewed shows" in text
                "home:movies-new" -> "/peliculas-estreno" in href || "/new-movies" in href || "nuevos lanzamientos" in text
                "home:movies-updated" -> "/peliculas-actualizadas" in href || "/updated-movies" in href || "películas actualizadas" in text
                "home:episodes-premiere" -> "#premiere" in href
                "home:episodes-updated" -> "#updated" in href
                "home:soap-episodes" -> "#soap" in href
                "home:anime-episodes" -> "#anime" in href
                else -> false
            }
            if (!matched) continue

            // HDFull places siblings of <h3 class="section-title"> inside the same .span-24 container,
            // and sometimes multiple sections (e.g. "Películas mas vistas" & "Series mas vistas") share one .span-24!
            val siblingItems = mutableListOf<Element>()
            var cur = h3.nextElementSibling()
            while (cur != null) {
                if (cur.tagName().equals("h3", ignoreCase = true) || cur.hasClass("section-title")) {
                    break
                }
                if (cur.hasClass("home-thumb-item")) {
                    siblingItems.add(cur)
                } else {
                    siblingItems.addAll(cur.select("div.home-thumb-item"))
                }
                cur = cur.nextElementSibling()
            }

            val out = ArrayList<HDFullCatalogCard>(siblingItems.size)
            val seen = HashSet<String>()
            for (item in siblingItems) {
                val a = item.selectFirst("a[href]") ?: continue
                val resolved = resolveUrl(baseUrl, a.attr("href")) ?: continue
                if (!isSiteUrl(resolved, baseUrl)) continue
                if (!seen.add(resolved)) continue

                val img = a.selectFirst("img") ?: item.selectFirst("img")
                val metaName = item.selectFirst("meta[itemprop=name]")?.attr("content")?.trim()
                val title = metaName?.takeIf { it.isNotEmpty() }
                    ?: img?.attr("original-title")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: img?.attr("alt")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: img?.attr("title")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: continue

                val poster = resolveCdnOrSiteUrl(baseUrl, img?.attr("src"))
                val langs = a.attr("data-langs").split(',', ' ')
                    .mapNotNull { it.trim().takeIf { s -> s.isNotEmpty() }?.let(::normalizeLangCode) }
                out.add(
                    HDFullCatalogCard(
                        title = title.replace(Regex("""\s{2,}"""), " "),
                        url = resolved,
                        posterUrl = poster,
                        kind = detectKindFromUrl(resolved),
                        languages = langs,
                    ),
                )
            }
            return out
        }
        return emptyList()
    }

    fun parseSearchResults(
        doc: Document,
        baseUrl: String = HDFullAuthHelper.DEFAULT_MAIN_URL,
    ): List<HDFullCatalogCard> = parseCatalogPage(doc, baseUrl, currentPage = 1).items

    private fun extractLocalizedTitle(node: JsonNode, uiLanguage: String): String {
        if (node.isTextual) return node.asText("").trim()
        if (node.isObject) {
            val langKey = if (uiLanguage.equals("en", ignoreCase = true)) "en" else "es"
            val altKey = if (langKey == "es") "en" else "es"
            val preferred = node.path(langKey).asText("").trim()
            if (preferred.isNotEmpty()) return preferred
            val alt = node.path(altKey).asText("").trim()
            if (alt.isNotEmpty()) return alt
            val fields = node.fields()
            while (fields.hasNext()) {
                val value = fields.next().value.asText("").trim()
                if (value.isNotEmpty()) return value
            }
        }
        return ""
    }

    fun extractShowId(html: String): String? =
        SID_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

    fun extractShowPermalink(url: String): String? =
        SHOW_SLUG_REGEX.find(url)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

    fun parseEpisodesJson(
        jsonText: String,
        baseUrl: String = HDFullAuthHelper.DEFAULT_MAIN_URL,
        uiLanguage: String = "es",
        fallbackPermalink: String = "",
        fallbackShowTitle: String = "",
        fallbackSeason: Int? = null,
    ): List<HDFullEpisodeRecord> {
        val trimmed = jsonText.trim()
        if (!trimmed.startsWith("[")) return emptyList()
        val root = runCatching { HDFullCrypto.JSON.readTree(trimmed) }.getOrNull() ?: return emptyList()
        if (!root.isArray) return emptyList()

        val out = ArrayList<HDFullEpisodeRecord>(root.size())
        for ((idx, node) in root.withIndex()) {
            val rawSeason = node.path("season").asText("").trim()
            val season = rawSeason.toIntOrNull()
                ?: node.path("season").asInt(-1).takeIf { it >= 0 }
                ?: Regex("""\d+""").find(rawSeason)?.value?.toIntOrNull()
                ?: fallbackSeason
                ?: continue
            val rawEpisode = node.path("episode").asText("").trim()
            val episode = rawEpisode.toIntOrNull()
                ?: node.path("episode").asInt(-1).takeIf { it >= 0 }
                ?: Regex("""\d+""").find(rawEpisode)?.value?.toIntOrNull()
                ?: (idx + 1)
            val showNode = node.path("show")
            val permalink = node.path("permalink").asText("").trim()
                .ifEmpty { showNode.path("permalink").asText("").trim() }
                .ifEmpty { fallbackPermalink.trim() }
            if (permalink.isEmpty()) continue

            val showTitle = extractLocalizedTitle(showNode.path("title"), uiLanguage)
                .ifEmpty { extractLocalizedTitle(node.path("show_title"), uiLanguage) }
                .ifEmpty { fallbackShowTitle.trim() }
                .ifEmpty { permalink.replace('-', ' ') }
            val epTitle = extractLocalizedTitle(node.path("title"), uiLanguage)
                .ifEmpty { "Episodio $episode" }

            val thumbName = node.path("thumbnail").asText("").trim()
            val showThumbName = showNode.path("thumbnail").asText("").trim()
            val langs = mutableListOf<String>()
            val langArr = node.path("languages")
            if (langArr.isArray) {
                for (l in langArr) {
                    val v = l.asText("").trim()
                    if (v.isNotEmpty()) langs.add(normalizeLangCode(v))
                }
            }

            out.add(
                HDFullEpisodeRecord(
                    id = node.path("id").asText("").trim(),
                    season = season,
                    episode = episode,
                    showTitle = showTitle,
                    episodeTitle = epTitle,
                    showPermalink = permalink,
                    episodeUrl = buildEpisodeUrl(baseUrl, permalink, season, episode, uiLanguage),
                    showUrl = buildShowUrl(baseUrl, permalink, uiLanguage),
                    thumbUrl = cdnThumbUrl("220x124", thumbName.ifEmpty { showThumbName }),
                    showPosterUrl = cdnThumbUrl("130x190", showThumbName.ifEmpty { thumbName }),
                    languages = langs,
                ),
            )
        }
        return out
    }

    fun parseSeasonContext(html: String): Pair<String, String>? {
        val sid = extractShowId(html) ?: return null
        val ssid = SSID_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim() ?: return null
        return sid to ssid
    }

    fun parsePlayableMirrors(
        html: String,
        doc: Document,
        preferredAudio: String = "ALL",
    ): List<HDFullPlayableMirror> {
        val hayFutbol = HDFullCrypto.extractHayFutbol(html)
        val rawLinks = HDFullCrypto.extractAdVar(html)?.let(HDFullCrypto::decryptAdLinks).orEmpty()

        val mirrors = mutableListOf<HDFullPlayableMirror>()
        val seenUrls = HashSet<String>()

        for (raw in rawLinks) {
            if (!HDFullProviders.isStreamProvider(raw.providerId)) continue
            val embedUrl = HDFullProviders.buildEmbedUrl(raw.providerId, raw.code, hayFutbol) ?: continue
            if (!seenUrls.add(embedUrl)) continue
            val serverName = HDFullProviders.specFor(raw.providerId)?.name ?: "Servidor ${raw.providerId}"
            mirrors.add(
                HDFullPlayableMirror(
                    id = raw.id,
                    providerId = raw.providerId,
                    serverName = serverName,
                    embedUrl = embedUrl,
                    langCode = normalizeLangCode(raw.lang),
                    quality = formatQualityLabel(raw.quality),
                ),
            )
        }

        // Fallback: parse #embed-list rendered iframe(s) if `var ad` wasn't present
        if (mirrors.isEmpty()) {
            for (sel in doc.select("#embed-list .embed-selector")) {
                val dataId = sel.attr("data-id").trim()
                val iframeSrc = doc.selectFirst("#embed-container-$dataId iframe[src]")?.attr("src")?.trim()
                if (iframeSrc.isNullOrBlank() || !iframeSrc.startsWith("http")) continue
                if (!seenUrls.add(iframeSrc)) continue
                val spans = sel.select("h5 span")
                val langText = spans.getOrNull(0)?.text().orEmpty()
                val srvText = sel.selectFirst(".provider")?.text()?.trim().orEmpty().ifEmpty { "Servidor" }
                val qltyText = spans.getOrNull(2)?.text()?.substringAfter(":")?.trim().orEmpty()
                mirrors.add(
                    HDFullPlayableMirror(
                        id = dataId,
                        providerId = "",
                        serverName = srvText,
                        embedUrl = iframeSrc,
                        langCode = normalizeLangCode(langText),
                        quality = formatQualityLabel(qltyText),
                    ),
                )
            }
        }

        val normPref = preferredAudio.trim().uppercase(Locale.ROOT)
        fun langRank(code: String): Int {
            if (normPref != "ALL" && code == normPref) return -1
            return when (code) {
                "LAT" -> 0
                "ESPSUB" -> 1
                "ESP" -> 2
                "ENG" -> 3
                "ENGSUB" -> 4
                else -> 5
            }
        }

        return mirrors.sortedWith(
            compareBy<HDFullPlayableMirror>(
                { langRank(it.langCode) },
                { qualityRank(it.quality) },
                { HDFullProviders.providerPriority(it.providerId) },
            ),
        )
    }

    private fun extractCleanPlot(doc: Document): String? {
        val overview = doc.selectFirst(".show-overview-text") ?: return null
        val clone = overview.clone()
        val cutoffNode = clone.children().firstOrNull { child ->
            val tag = child.tagName().lowercase(Locale.ROOT)
            val txt = child.text().trim().lowercase(Locale.ROOT)
            (tag == "span" && (txt.startsWith("elenco") || txt.startsWith("stars") || txt.startsWith("cast") || txt.startsWith("reparto"))) ||
                child.attr("itemprop").equals("actor", ignoreCase = true) ||
                "/buscar/actor/" in child.attr("href").lowercase(Locale.ROOT)
        }
        if (cutoffNode != null) {
            var cur: org.jsoup.nodes.Node? = cutoffNode
            while (cur != null) {
                val next = cur.nextSibling()
                cur.remove()
                cur = next
            }
        } else {
            clone.select("span, a[itemprop=actor], a[href*='/buscar/actor/']").remove()
        }
        clone.select("br").remove()
        return clone.text()
            .replace(Regex("""\s{2,}"""), " ")
            .trimEnd { it == ',' || it.isWhitespace() }
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    fun parseDetail(
        doc: Document,
        url: String,
        baseUrl: String = HDFullAuthHelper.DEFAULT_MAIN_URL,
    ): HDFullDetailData {
        val html = doc.outerHtml()
        val rawKind = detectKindFromUrl(url)

        if (rawKind == HDFullMediaKind.LIST) {
            val listTitle = doc.selectFirst("#summary-title, h3.section-title")?.text()?.trim()
                .orEmpty().ifEmpty { "Lista HDFull" }
            val listCards = parseCatalogPage(doc, baseUrl, currentPage = 1).items
            return HDFullDetailData(
                kind = HDFullMediaKind.LIST,
                title = listTitle,
                url = url,
                posterUrl = listCards.firstOrNull()?.posterUrl,
                backdropUrl = null,
                plot = null,
                year = null,
                rating10 = null,
                imdbUrl = null,
                genres = emptyList(),
                actors = emptyList(),
                director = null,
                isOngoing = null,
                listItems = listCards,
            )
        }

        val summaryWrapper = doc.selectFirst(".summary-overlay-wrapper")
        val itemType = summaryWrapper?.attr("itemtype").orEmpty().lowercase(Locale.ROOT)
        val kind = when {
            rawKind == HDFullMediaKind.EPISODE || "tvepisode" in itemType -> HDFullMediaKind.EPISODE
            rawKind == HDFullMediaKind.SERIES || "tvseries" in itemType -> HDFullMediaKind.SERIES
            else -> HDFullMediaKind.MOVIE
        }

        val title = doc.selectFirst("#summary-title")?.text()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: doc.title().substringBefore(" Online").substringBefore(" |").trim()

        val posterUrl = resolveCdnOrSiteUrl(
            baseUrl,
            doc.selectFirst(".show-poster img.video-page-thumbnail, .show-poster img")?.attr("src"),
        )
        val backdropStyle = doc.selectFirst("#summary-fanart-wrapper")?.attr("style").orEmpty()
        val backdropRaw = BG_URL_REGEX.find(backdropStyle)?.groupValues?.getOrNull(1)
        val backdropUrl = resolveCdnOrSiteUrl(baseUrl, backdropRaw)
            ?: resolveCdnOrSiteUrl(baseUrl, doc.selectFirst(".tv-wrapper img.tv-screen")?.attr("src"))

        val plot = extractCleanPlot(doc)

        val year = doc.selectFirst(".show-details a[href*='/buscar/year/']")?.text()?.trim()?.toIntOrNull()
            ?: YEAR_URL_REGEX.find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()

        val rating10 = doc.selectFirst("meta[itemprop=ratingValue]")?.attr("content")?.trim()?.toDoubleOrNull()
            ?: doc.selectFirst(".show-details a[href*='imdb.com/title/']")?.text()?.trim()?.toDoubleOrNull()

        val imdbUrl = doc.selectFirst(".show-details a[href*='imdb.com/title/tt']")?.attr("href")?.trim()
            ?.takeIf { it.startsWith("http") }

        val genres = doc.select(".show-details a[itemprop=genre], .show-details a[href*='/tags-']")
            .mapNotNull { it.text().trim().takeIf { g -> g.isNotEmpty() } }
            .distinct()

        val actors = doc.select(".show-overview-text span[itemprop=actor] span[itemprop=name], .show-overview-text a[href*='/buscar/actor/']")
            .mapNotNull { it.text().trim().takeIf { a -> a.isNotEmpty() } }
            .distinct()

        val director = doc.selectFirst(".show-details a[itemprop=director], .show-details a[itemprop=creator], .show-details a[href*='/buscar/director/']")
            ?.text()?.trim()?.takeIf { it.isNotEmpty() }

        val statusText = doc.select(".show-details p")
            .firstOrNull { p ->
                val t = p.text().lowercase(Locale.ROOT)
                t.startsWith("estado:") || t.startsWith("status:")
            }?.text()?.lowercase(Locale.ROOT).orEmpty()
        val isOngoing = when {
            "emitiendo" in statusText || "returning" in statusText || "continuing" in statusText -> true
            "finalizada" in statusText || "ended" in statusText -> false
            else -> null
        }

        val effectiveKind = if (kind == HDFullMediaKind.SERIES && genres.any { it.equals("Anime", ignoreCase = true) }) {
            HDFullMediaKind.ANIME
        } else {
            kind
        }

        val parentSeriesUrl = if (effectiveKind == HDFullMediaKind.EPISODE) {
            val metaShowHref = doc.selectFirst(".summary-title-wrapper meta[itemprop=url], .summary-overlay-wrapper > meta[itemprop=url]")
                ?.attr("content")
            resolveUrl(baseUrl, metaShowHref) ?: extractShowUrlFromEpisodeUrl(url, baseUrl)
        } else {
            null
        }

        val normalizedShowUrl = url.substringBefore('#').substringBefore('?').trimEnd('/')
        val seasons = if (effectiveKind == HDFullMediaKind.SERIES || effectiveKind == HDFullMediaKind.ANIME) {
            doc.select("#season-list li a[href]").mapNotNull { a ->
                val href = resolveUrl(baseUrl, a.attr("href")) ?: return@mapNotNull null
                val cleanHref = href.substringBefore('#').substringBefore('?').trimEnd('/')
                if (cleanHref.equals(normalizedShowUrl, ignoreCase = true)) return@mapNotNull null

                val lower = href.lowercase(Locale.ROOT)
                val txt = a.text().trim()
                val match = SEASON_NUM_URL_REGEX.find(lower)
                val seasonNum = match?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: txt.toIntOrNull()
                    ?: if ("especial" in lower || "special" in lower || "especial" in txt.lowercase(Locale.ROOT)) 0 else null
                    ?: return@mapNotNull null
                val name = if (txt.all { it.isDigit() } && txt.isNotEmpty()) {
                    "Temporada $txt"
                } else {
                    txt.ifEmpty { "Temporada $seasonNum" }
                }
                HDFullSeasonRef(seasonNum, name, href)
            }.distinctBy { it.seasonNumber }.sortedBy { it.seasonNumber }
        } else {
            emptyList()
        }

        val fallbackEps = if (effectiveKind == HDFullMediaKind.SERIES || effectiveKind == HDFullMediaKind.ANIME) {
            parseLatestEpisodesFallback(doc, baseUrl, title, posterUrl)
        } else {
            emptyList()
        }

        val mirrors = if (effectiveKind == HDFullMediaKind.MOVIE || effectiveKind == HDFullMediaKind.EPISODE) {
            parsePlayableMirrors(html, doc)
        } else {
            emptyList()
        }

        return HDFullDetailData(
            kind = effectiveKind,
            title = title,
            url = url,
            showId = extractShowId(html),
            showPermalink = extractShowPermalink(url),
            posterUrl = posterUrl,
            backdropUrl = backdropUrl,
            plot = plot,
            year = year,
            rating10 = rating10,
            imdbUrl = imdbUrl,
            genres = genres,
            actors = actors,
            director = director,
            isOngoing = isOngoing,
            parentSeriesUrl = parentSeriesUrl,
            seasons = seasons,
            fallbackEpisodes = fallbackEps,
            playableMirrors = mirrors,
        )
    }

    private fun parseLatestEpisodesFallback(
        doc: Document,
        baseUrl: String,
        showTitle: String,
        showPosterUrl: String?,
    ): List<HDFullEpisodeRecord> {
        val out = mutableListOf<HDFullEpisodeRecord>()
        val cards = doc.select("#latest-episodes .show-view, #season-episodes .show-view")
        for (card in cards) {
            val anchor = card.selectFirst("a[href]") ?: continue
            val epUrl = resolveUrl(baseUrl, anchor.attr("href")) ?: continue
            val m = EPISODE_URL_REGEX.find(epUrl) ?: continue
            val season = m.groupValues[1].toIntOrNull() ?: continue
            val ep = m.groupValues[2].toIntOrNull() ?: continue
            val img = card.selectFirst("img")
            val epTitle = card.selectFirst("h5 a.link")?.text()?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "Episodio $ep"
            val thumb = resolveCdnOrSiteUrl(baseUrl, img?.attr("src")) ?: showPosterUrl
            out.add(
                HDFullEpisodeRecord(
                    id = "",
                    season = season,
                    episode = ep,
                    showTitle = showTitle,
                    episodeTitle = epTitle,
                    showPermalink = "",
                    episodeUrl = epUrl,
                    showUrl = "",
                    thumbUrl = thumb,
                    showPosterUrl = showPosterUrl,
                    languages = extractLanguagesFromCard(card),
                ),
            )
        }
        return out.sortedWith(compareBy({ it.season }, { it.episode }))
    }

    fun extractYouTubeTrailerUrl(html: String): String? {
        val id = TRAILER_REGEX.find(html)?.groupValues?.getOrNull(1) ?: return null
        return "https://www.youtube.com/watch?v=$id"
    }
}
