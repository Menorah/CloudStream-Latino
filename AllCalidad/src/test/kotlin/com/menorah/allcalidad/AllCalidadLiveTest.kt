package com.menorah.allcalidad

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Pruebas en vivo contra allcalidad.re. Solo se ejecutan con `ALLCALIDAD_LIVE=true`
 * (o `-Dallcalidad.live=true`), igual que el resto de complementos del repositorio.
 */
class AllCalidadLiveTest {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    @Before
    fun checkEnabled() {
        val enabled = System.getProperty("allcalidad.live") == "true" ||
            System.getenv("ALLCALIDAD_LIVE") == "true"
        assumeTrue("Define ALLCALIDAD_LIVE=true para ejecutar las pruebas en vivo de AllCalidad", enabled)
    }

    private fun fetch(url: String, referer: String = "${AllCalidadApi.BASE}/"): Pair<String, String> {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", ALLCALIDAD_UA)
            .header("Referer", referer)
            .header("Accept-Language", "es-MX,es;q=0.9,en;q=0.8")
            .header("Accept", "application/json, text/html, */*")
            .build()
        client.newCall(request).execute().use { response ->
            assertTrue("HTTP ${response.code} para $url", response.isSuccessful)
            return response.request.url.toString() to (response.body?.string().orEmpty())
        }
    }

    @Test
    fun `live catalog and search return cards`() {
        val (listingUrl, listingJson) = fetch(AllCalidadApi.buildListingUrl(AllCalidadApi.MOVIES, 1))
        assertTrue("Listado de películas vacío ($listingUrl)", listingJson.isNotBlank())
        val page = AllCalidadApi.parseListing(listingJson)
        assertTrue("El listado debe traer tarjetas", page.items.size >= 10)
        assertTrue("El listado debe tener página siguiente", page.hasNext)
        val first = page.items.first()
        assertTrue("Póster absoluto: ${first.poster}", first.poster?.startsWith("https://") == true)
        assertEquals("movies", first.postType)

        val seriesPage = AllCalidadApi.parseListing(
            fetch(AllCalidadApi.buildListingUrl(AllCalidadApi.TVSHOWS, 1)).second,
        )
        assertTrue("Listado de series vacío", seriesPage.items.isNotEmpty())
        assertTrue(seriesPage.items.all { it.url.contains("/series/") })

        val animePage = AllCalidadApi.parseListing(
            fetch(AllCalidadApi.buildListingUrl(AllCalidadApi.ANIMES, 1)).second,
        )
        assertTrue("Listado de animes vacío", animePage.items.isNotEmpty())

        val genrePage = AllCalidadApi.parseListing(
            fetch(AllCalidadApi.buildListingUrl(AllCalidadApi.ALL_TYPES, 1, genreIds = listOf(447))).second,
        )
        assertTrue("El filtro por género debe devolver tarjetas", genrePage.items.isNotEmpty())

        val searchPage = AllCalidadApi.parseListing(
            fetch(AllCalidadApi.buildSearchUrl("odisea", 1)).second,
        )
        assertTrue("La búsqueda debe devolver resultados", searchPage.items.isNotEmpty())
        assertTrue(searchPage.items.any { it.slug.contains("odisea") })
    }

    @Test
    fun `live detail episodes and taxonomy parse cleanly`() {
        val movieJson = fetch(AllCalidadApi.buildSingleUrl(AllCalidadApi.MOVIES, "la-odisea-2026")).second
        val movie = AllCalidadApi.parseSingle(movieJson, AllCalidadApi.MOVIES)
        assertNotNull("Ficha de película", movie)
        movie!!
        assertEquals("La Odisea", movie.title)
        assertTrue("Duración plausible: ${movie.durationMinutes}", (movie.durationMinutes ?: 0) > 60)
        assertTrue("Géneros presentes", movie.genreIds.isNotEmpty())
        assertNotNull("Póster", movie.poster)

        val seriesSearch = AllCalidadApi.parseListing(
            fetch(AllCalidadApi.buildSearchUrl("palacio", 1, postType = AllCalidadApi.TVSHOWS)).second,
        )
        val seriesCard = seriesSearch.items.firstOrNull { it.postType == "tvshows" }
        assertNotNull("Serie de prueba", seriesCard)
        seriesCard!!
        val seriesJson = fetch(AllCalidadApi.buildSingleUrl(seriesCard.postType, seriesCard.slug)).second
        val series = AllCalidadApi.parseSingle(seriesJson, seriesCard.postType)
        assertNotNull("Ficha de serie", series)
        series!!
        val episodes = AllCalidadApi.parseEpisodes(fetch(AllCalidadApi.buildEpisodesUrl(series.id)).second)
        assertTrue("La serie debe exponer episodios", episodes.isNotEmpty())
        assertTrue("Episodios con temporada válida", episodes.all { it.season >= 1 })
        assertTrue(
            "Los episodios traen identificador de reproducción",
            episodes.all { AllCalidadApi.parsePlayerPostId(it.dataUrl) != null },
        )

        val (genres, years) = AllCalidadApi.parseSiteConfigTaxonomies(fetch("${AllCalidadApi.BASE}/home/").second)
        assertTrue("Taxonomía de géneros (${genres.size})", genres.size >= 20)
        assertTrue("Taxonomía de años (${years.size})", years.size >= 5)
    }

    @Test
    fun `live players expose vimeos hls streams`() {
        val playerJson = fetch(AllCalidadApi.buildPlayerUrl(58978)).second
        val embeds = AllCalidadApi.parsePlayer(playerJson)
        assertTrue("La película debe tener servidores", embeds.isNotEmpty())
        val vimeos = embeds.firstOrNull { it.server.contains("vimeos") }
        assertNotNull("Servidor Vimeos presente en $embeds", vimeos)
        vimeos!!

        val (_, vimeosHtml) = fetch(vimeos.url, referer = "${AllCalidadApi.BASE}/")
        val parsed = AllCalidadVimeosParser.parse(vimeosHtml, vimeos.url)
        assertTrue("Vimeos debe entregar un master m3u8", parsed.streams.isNotEmpty())
        val (playlistUrl, playlistBody) = fetch(parsed.streams.first(), referer = "https://vimeos.net/")
        assertTrue("El playlist $playlistUrl debe ser HLS", playlistBody.trimStart().startsWith("#EXTM3U"))
        assertTrue("Subtítulos opcionales en Vimeos", parsed.subtitles.size >= 0)

        val videoapp = embeds.firstOrNull { it.server.contains("videoapp") }
        if (videoapp != null) {
            val (_, videoappHtml) = fetch(videoapp.url, referer = "${AllCalidadApi.BASE}/")
            val target = AllCalidadVideoappParser.findTarget(videoappHtml)
            assertNotNull("iframe de videoapp.zip", target)
            val cleaned = AllCalidadVimeosParser.stripCfParam(target!!)
            val (_, innerHtml) = fetch(cleaned, referer = videoapp.url)
            val innerParsed = AllCalidadVimeosParser.parse(innerHtml, cleaned)
            assertTrue("videoapp.zip debe resolver un m3u8 de Vimeos", innerParsed.streams.isNotEmpty())
        }
    }
}
