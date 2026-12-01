package com.menorah.allcalidad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AllCalidadApiTest {

    private fun fixture(name: String): String =
        checkNotNull(AllCalidadApiTest::class.java.getResourceAsStream("/$name")) {
            "No se encontró el recurso de prueba $name"
        }.use { it.readBytes().decodeToString() }

    @Test
    fun urlValidationAndRouting() {
        assertTrue(AllCalidadApi.siteUrl("https://allcalidad.re/home/"))
        assertTrue(AllCalidadApi.siteUrl("https://www.allcalidad.re/peliculas/la-odisea-2026/"))
        assertFalse(AllCalidadApi.siteUrl("http://allcalidad.re/peliculas/la-odisea-2026/"))
        assertFalse(AllCalidadApi.siteUrl("https://allcalidad.re.evil.test/peliculas/la-odisea-2026/"))
        assertFalse(AllCalidadApi.siteUrl("https://user@allcalidad.re/peliculas/la-odisea-2026/"))

        assertEquals("https://allcalidad.re/peliculas/la-odisea-2026/", AllCalidadApi.postUrl("movies", "la-odisea-2026"))
        assertEquals("https://allcalidad.re/series/palacio-2026/", AllCalidadApi.postUrl("tvshows", "palacio-2026"))
        assertEquals("https://allcalidad.re/animes/arcane-2021/", AllCalidadApi.postUrl("animes", "arcane-2021"))
        assertNull(AllCalidadApi.postUrl("movies", "slug/invalido"))
        assertNull(AllCalidadApi.postUrl("episodes", "x"))

        assertEquals("movies" to "la-odisea-2026", AllCalidadApi.parseContentUrl("https://allcalidad.re/peliculas/la-odisea-2026/"))
        assertEquals("animes" to "arcane-2021", AllCalidadApi.parseContentUrl("https://allcalidad.re/animes/arcane-2021"))
        assertNull(AllCalidadApi.parseContentUrl("https://evil.test/peliculas/la-odisea-2026/"))
        assertNull(AllCalidadApi.parseContentUrl("https://allcalidad.re/genero/accion/"))
    }

    @Test
    fun buildsApiUrlsWithFilters() {
        assertEquals(
            "https://allcalidad.re/api/rest/listing?page=2&post_type=movies&posts_per_page=24&genres=447",
            AllCalidadApi.buildListingUrl("movies", page = 2, genreIds = listOf(447)),
        )
        assertEquals(
            "https://allcalidad.re/api/rest/listing?page=1&post_type=movies,tvshows,animes&posts_per_page=24&years=78389",
            AllCalidadApi.buildListingUrl(AllCalidadApi.ALL_TYPES, page = 1, yearIds = listOf(78389)),
        )
        assertEquals(
            "https://allcalidad.re/api/rest/search?query=la+odisea&post_type=movies,tvshows,animes&page=1&posts_per_page=24",
            AllCalidadApi.buildSearchUrl("la odisea"),
        )
        assertEquals(
            "https://allcalidad.re/api/rest/single?post_name=palacio-2026&post_type=tvshows",
            AllCalidadApi.buildSingleUrl("tvshows", "palacio-2026"),
        )
        assertEquals("https://allcalidad.re/api/rest/episodes?post_id=77612", AllCalidadApi.buildEpisodesUrl(77612))
        assertEquals(
            "https://allcalidad.re/api/rest/player?post_id=58978&_any=1",
            AllCalidadApi.playerDataUrl(58978),
        )
        assertEquals(
            "https://allcalidad.re/api/rest/sliders?type=movies&posts_per_page=24",
            AllCalidadApi.buildSlidersUrl("movies"),
        )
        assertEquals(
            "https://allcalidad.re/api/rest/tops?range=all&limit=24&post_type=movies,tvshows,animes",
            AllCalidadApi.buildTopsUrl(),
        )
    }

    @Test
    fun parsesPlayerIdentifiersAndRowIds() {
        assertEquals(58978L, AllCalidadApi.parsePlayerPostId("https://allcalidad.re/api/rest/player?post_id=58978&_any=1"))
        assertEquals(77614L, AllCalidadApi.parsePlayerPostId("https://allcalidad.re/episodio/palacio-temporada-1-episodio-1/?id=77614"))
        assertNull(AllCalidadApi.parsePlayerPostId("https://allcalidad.re/peliculas/la-odisea-2026/"))
        assertEquals(447, AllCalidadApi.parseGenreIdFromRow("genre:447"))
        assertEquals(78389, AllCalidadApi.parseYearIdFromRow("year:78389"))
        assertNull(AllCalidadApi.parseGenreIdFromRow("year:78389"))
    }

    @Test
    fun parsesListingOfMovies() {
        val page = AllCalidadApi.parseListing(fixture("listing_movies.json"))
        assertEquals(3, page.items.size)
        assertTrue(page.hasNext)

        val first = page.items.first()
        assertEquals(78575L, first.id)
        assertEquals("Recetas del alma", first.title)
        assertEquals("movies", first.postType)
        assertEquals("https://allcalidad.re/peliculas/recetas-del-alma-2008/", first.url)
        assertEquals(
            "https://allcalidad.re/wp-content/uploads/thumbs/3a0a92a3572e8c0b7088ea134dd6af3f_hd.webp",
            first.poster,
        )
        assertEquals(
            "https://allcalidad.re/wp-content/uploads/backdrops/3a0a92a3572e8c0b7088ea134dd6af3f.webp",
            first.backdrop,
        )
        assertEquals(2008, first.year)
        assertEquals(6.6, first.rating!!, 0.0001)
    }

    @Test
    fun parsesListingWithGenreFilterAndSeries() {
        val genrePage = AllCalidadApi.parseListing(fixture("listing_genre.json"))
        assertEquals(2, genrePage.items.size)
        assertEquals("el-juego-del-miedo-2004", genrePage.items.first().slug)

        val seriesPage = AllCalidadApi.parseListing(fixture("listing_tvshows.json"))
        assertEquals(2, seriesPage.items.size)
        assertTrue(seriesPage.items.all { it.postType == "tvshows" })
        assertEquals(2010, seriesPage.items.first().year)
        assertTrue(seriesPage.items.first().url.startsWith("https://allcalidad.re/series/"))
    }

    @Test
    fun parsesSearchResults() {
        val page = AllCalidadApi.parseListing(fixture("search.json"))
        assertEquals(4, page.items.size)
        assertFalse(page.hasNext)
        assertEquals(
            setOf("La Odisea: El Regreso", "La Odisea", "2001: Odisea del Espacio", "La odisea de los giles"),
            page.items.map { it.title }.toSet(),
        )
    }

    @Test
    fun parsesSingleMovie() {
        val parsedDetail = AllCalidadApi.parseSingle(fixture("single_movie.json"), "movies")
        assertNotNull(parsedDetail)
        val detail = parsedDetail!!
        assertEquals(58978L, detail.id)
        assertEquals("La Odisea", detail.title)
        assertEquals("movies", detail.postType)
        assertEquals("https://allcalidad.re/peliculas/la-odisea-2026/", detail.url)
        assertEquals(2026, detail.year)
        assertEquals(172, detail.durationMinutes)
        assertEquals(7.9, detail.rating!!, 0.0001)
        assertEquals(listOf(25, 26, 109), detail.genreIds)
        assertEquals("https://www.youtube.com/watch?v=AyIZ9tiiN8I", detail.trailerUrl)
        assertTrue(detail.overview!!.startsWith("Odiseo, el legendario rey"))
        assertEquals("Desafía a los dioses.", detail.tagline)
    }

    @Test
    fun parsesSingleSeriesAndAnime() {
        val parsedSeries = AllCalidadApi.parseSingle(fixture("single_series.json"), "tvshows")
        assertNotNull(parsedSeries)
        val series = parsedSeries!!
        assertEquals(77612L, series.id)
        assertEquals("tvshows", series.postType)
        assertEquals("https://allcalidad.re/series/palacio-2026/", series.url)
        assertEquals(2026, series.year)

        val parsedAnime = AllCalidadApi.parseSingle(fixture("single_anime.json"), "animes")
        assertNotNull(parsedAnime)
        val anime = parsedAnime!!
        assertEquals(6789L, anime.id)
        assertEquals("animes", anime.postType)
        assertEquals("https://allcalidad.re/animes/arcane-2021/", anime.url)
    }

    @Test
    fun parsesEpisodesOfEverySeason() {
        val episodes = AllCalidadApi.parseEpisodes(fixture("episodes.json"))
        assertEquals(8, episodes.size)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8), episodes.map { it.number })
        assertTrue(episodes.all { it.season == 1 })
        val first = episodes.first()
        assertEquals(77614L, first.id)
        assertEquals("palacio-temporada-1-episodio-1", first.slug)
        assertEquals(51, first.durationMinutes)
        assertEquals("https://allcalidad.re/api/rest/player?post_id=77614&_any=1", first.dataUrl)
        assertNull(first.poster) // el tema publica still_path vacío en esta serie
        assertEquals(9.0, first.rating!!, 0.0001)
    }

    @Test
    fun parsesPlayerEmbeds() {
        val movie = AllCalidadApi.parsePlayer(fixture("player_movie.json"))
        assertEquals(2, movie.size)
        val vimeos = movie.first { it.server.contains("vimeos") }
        assertTrue(vimeos.url.startsWith("https://vimeos.net/embed-"))
        assertEquals("Latino + Inglés + Portugués", vimeos.languageTag)
        assertEquals("Dual 1080p", vimeos.qualityTag)
        assertTrue(movie.any { it.server.contains("videoapp.zip") })

        val episode = AllCalidadApi.parsePlayer(fixture("player_episode.json"))
        assertEquals(2, episode.size)
        assertTrue(episode.any { it.url.contains("/e/tv/297491/1/1") })
        assertEquals("Latino + Inglés", episode.first().languageTag)
    }

    @Test
    fun parsesSlidersAndTops() {
        val sliders = AllCalidadApi.parsePostList(fixture("sliders.json"))
        assertEquals(3, sliders.size)
        assertEquals("La Odisea", sliders.first().title)

        val tops = AllCalidadApi.parsePostList(fixture("tops.json"))
        assertEquals(3, tops.size)
        assertTrue(tops.all { it.rating != null })
    }

    @Test
    fun readsTaxonomiesFromSiteConfig() {
        val html = fixture("site_config.html")
        val (genres, years) = AllCalidadApi.parseSiteConfigTaxonomies(html)
        assertEquals(25, genres.size)
        val terror = genres.first { it.id == 447 }
        assertEquals("Terror", terror.name)
        assertEquals("terror", terror.slug)
        assertEquals("Action & Adventure", genres.first { it.id == 677 }.name)
        assertTrue(years.any { it.id == 78389 && it.name == "2026" })
        assertTrue(years.any { it.id == 1241 && it.name == "2024" })
        assertEquals(AllCalidadApi.DEFAULT_GENRES.size, AllCalidadApi.parseSiteConfigTaxonomies("").first.size)
    }

    @Test
    fun formatsSourceLabels() {
        val embed = AllCalidadEmbed(
            url = "https://vimeos.net/embed-oal7xdj7st0c.html",
            languageTag = "Latino + Inglés",
            qualityTag = "Dual 1080p",
            server = "vimeos.net",
        )
        assertEquals("[Latino + Inglés · Dual 1080p] Vimeos", AllCalidadApi.formatSourceLabel(embed, "Vimeos"))
        assertEquals("[Latino + Inglés] Vimeos", AllCalidadApi.formatSourceLabel(embed.copy(qualityTag = null), "Vimeos"))
        assertEquals("Latino + Inglés", AllCalidadApi.formatLanguageTag("latino - ingles"))
        assertEquals("Castellano", AllCalidadApi.formatLanguageTag("Español Castellano"))
        assertEquals("Subtitulado", AllCalidadApi.formatLanguageTag("subtitulado"))
        assertEquals("Idioma no indicado", AllCalidadApi.formatLanguageTag(""))
    }

    @Test
    fun normalizesTitlesYearsAndTrailers() {
        assertEquals("La Odisea", AllCalidadApi.cleanTitle("La Odisea (2026)"))
        assertEquals("Asterix & Obelix: The Big Fight", AllCalidadApi.cleanTitle("Asterix &amp; Obelix: The Big Fight (2025)"))
        assertEquals(2026, AllCalidadApi.titleYear("La Odisea (2026)"))
        assertNull(AllCalidadApi.titleYear("La Odisea"))
        assertEquals("https://www.youtube.com/watch?v=AyIZ9tiiN8I", AllCalidadApi.parseTrailer("AyIZ9tiiN8I"))
        assertEquals(
            "https://www.youtube.com/watch?v=AyIZ9tiiN8I",
            AllCalidadApi.parseTrailer("https://www.youtube.com/watch?v=AyIZ9tiiN8I"),
        )
        assertNull(AllCalidadApi.parseTrailer(""))
    }
}
