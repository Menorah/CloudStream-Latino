package com.menorah.pelishaxpro

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.URI
import java.util.concurrent.TimeUnit

class PelishaxProLiveTest {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    @Before
    fun checkEnabled() {
        val enabled = System.getProperty("pelishaxpro.live") == "true" || System.getenv("PELISHAXPRO_LIVE") == "true"
        assumeTrue("Set PELISHAXPRO_LIVE=true to run live PelishaxPro tests", enabled)
    }

    private fun fetchText(url: String, referer: String = "${PelishaxProMarkup.MAIN_URL}/"): Pair<String, String> {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", PelishaxProMarkup.DEFAULT_USER_AGENT)
            .header("Referer", referer)
            .header("Accept-Language", "es-419,es;q=0.9,en;q=0.8")
            .build()
        client.newCall(req).execute().use { res ->
            assertTrue("HTTP ${res.code} for $url", res.isSuccessful)
            return res.request.url.toString() to res.body.string()
        }
    }

    @Test
    fun `live catalogs home proximo tv genres networks pagination and search parse cleanly`() {
        for (path in listOf("/movies", "/series", "/animes", "/tv", "/proximo?type=series", "/proximo?type=animes", "/genres/28", "/network/213")) {
            val url = PelishaxProMarkup.buildPagedUrl(path, 1)
            val (finalUrl, html) = fetchText(url)
            val page = PelishaxProMarkup.parseCatalogPage(Jsoup.parse(html, finalUrl), 1)
            assertTrue("Section $path should return cards", page.items.isNotEmpty())
            assertTrue(
                "Posters in $path must not retain double TMDB prefix or placeholder",
                page.items.mapNotNull { it.posterUrl }.none {
                    it.contains("media_placeholder") || it.contains("placehoder_episodes") || it.count { c -> c == ':' } > 1
                },
            )
        }

        val (homeFinal, homeHtml) = fetchText("${PelishaxProMarkup.MAIN_URL}/")
        val homePopular = PelishaxProMarkup.parseHomePopular(Jsoup.parse(homeHtml, homeFinal))
        assertTrue("Home popular should return items", homePopular.isNotEmpty())

        val (p2Final, p2Html) = fetchText(PelishaxProMarkup.buildPagedUrl("/movies", 2))
        val p2 = PelishaxProMarkup.parseCatalogPage(Jsoup.parse(p2Html, p2Final), 2)
        assertTrue("Movies page 2 non-empty", p2.items.isNotEmpty())

        val (sUrl, sHtml) = fetchText(PelishaxProMarkup.buildSearchUrl("/movies", "matrix"))
        val sPage = PelishaxProMarkup.parseCatalogPage(Jsoup.parse(sHtml, sUrl))
        assertTrue("Matrix search finds Matrix", sPage.items.any { it.title.contains("Matrix", ignoreCase = true) })

        for (ep in listOf("/movies", "/series", "/animes")) {
            val (emptyUrl, emptyHtml) = fetchText(PelishaxProMarkup.buildSearchUrl(ep, "zzzzzzzznoresult9876"))
            val emptyPage = PelishaxProMarkup.parseCatalogPage(Jsoup.parse(emptyHtml, emptyUrl))
            assertTrue("Empty query on $ep returns 0 cards", emptyPage.items.isEmpty())
            assertFalse(emptyPage.hasNext)
        }
    }

    @Test
    fun `live movie anime series episode details and embed extractors resolve playable streams`() {
        val (mUrl, mHtml) = fetchText("${PelishaxProMarkup.MAIN_URL}/movies/5084")
        val movie = PelishaxProMarkup.parseDetail(Jsoup.parse(mHtml, mUrl), mUrl)
        assertNotNull(movie)
        movie!!
        assertFalse(movie.comingSoon)
        assertTrue("Movie 5084 has servers", movie.servers.isNotEmpty())

        val (aUrl, aHtml) = fetchText("${PelishaxProMarkup.MAIN_URL}/animes/73223")
        val anime = PelishaxProMarkup.parseDetail(Jsoup.parse(aHtml, aUrl), aUrl)
        assertNotNull(anime)
        anime!!
        assertTrue("Black Clover has multiple seasons", anime.seasonNumbers.size >= 2)
        assertTrue("Black Clover has episodes", anime.episodes.size > 10)

        val (epUrl, epHtml) = fetchText("${PelishaxProMarkup.MAIN_URL}/tv/247718/2/3")
        val epDetail = PelishaxProMarkup.parseDetail(Jsoup.parse(epHtml, epUrl), epUrl)
        assertNotNull(epDetail)
        assertTrue("Episode links back to parent series", epDetail!!.parentSeriesUrl?.contains("/series/247718") == true)
        assertTrue("Episode has servers", epDetail.servers.isNotEmpty())

        var verifiedAnyStream = false

        // Vidara live check
        val vidaraSrv = movie.servers.firstOrNull { it.url.contains("vidara", ignoreCase = true) }
        if (vidaraSrv != null) {
            val code = PelishaxHttpDefaults.fileCodeFromPath(vidaraSrv.url)
            val origin = PelishaxProMarkup.hostBaseUrl(vidaraSrv.url)
            val body = PelishaxProMarkup.jsonMapper.writeValueAsString(mapOf("filecode" to code, "device" to "desktop"))
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("$origin/api/stream")
                .post(body)
                .header("User-Agent", PelishaxProMarkup.DEFAULT_USER_AGENT)
                .header("Origin", origin)
                .header("Referer", vidaraSrv.url)
                .build()
            client.newCall(req).execute().use { res ->
                if (res.isSuccessful) {
                    val streamUrl = PelishaxProMarkup.jsonMapper.readTree(res.body.string()).get("streaming_url")?.asText().orEmpty()
                    if (streamUrl.startsWith("http")) verifiedAnyStream = true
                }
            }
        }

        // VidHide / Callistanise live check
        val fhideSrv = epDetail.servers.firstOrNull { it.url.contains("vidhide", ignoreCase = true) }
        if (fhideSrv != null) {
            val (fhFinal, fhHtml) = fetchText(fhideSrv.url, epUrl)
            val parsed = PelishaxPackedParser.parse(fhHtml, fhFinal)
            if (parsed.streams.isNotEmpty()) verifiedAnyStream = true
        }

        // Vidmoly live check
        val vmSrv = movie.servers.firstOrNull { it.url.contains("vidmoly", ignoreCase = true) }
        if (vmSrv != null) {
            val (vmFinal, vmHtml) = fetchText(vmSrv.url, mUrl)
            val parsed = PelishaxPackedParser.parse(vmHtml, vmFinal)
            if (parsed.streams.isNotEmpty()) verifiedAnyStream = true
        }

        // StreamWish -> vsembed AES tracking live check
        val fwSrv = movie.servers.firstOrNull { it.url.contains("streamwish", ignoreCase = true) }
        if (fwSrv != null) {
            val code = PelishaxHttpDefaults.fileCodeFromPath(fwSrv.url)
            for (mirror in listOf("https://medixiru.com", "https://hglink.to", "https://flaswish.com")) {
                val (hopFinal, _) = runCatching { fetchText("$mirror/e/$code", fwSrv.url) }.getOrNull() ?: continue
                if ("vsembed" in hopFinal) {
                    val uri = URI(hopFinal)
                    val origin = "${uri.scheme}://${uri.authority}"
                    val shortCode = uri.rawPath.trimEnd('/').substringAfterLast('/')
                    val host = uri.host ?: "vsembed.com"
                    val enc = PelishaxVsembedCrypto.encryptHex(shortCode, host)
                    val trackReq = Request.Builder()
                        .url("$origin/api/stream/tracking?c=$enc&ld=1")
                        .header("User-Agent", PelishaxProMarkup.DEFAULT_USER_AGENT)
                        .header("Referer", hopFinal)
                        .build()
                    client.newCall(trackReq).execute().use { tr ->
                        val header = tr.header("x-tracking")
                        val dec = header?.let { PelishaxVsembedCrypto.decryptHex(it, host) }
                        if (!dec.isNullOrBlank() && "hls" in dec) verifiedAnyStream = true
                    }
                    break
                }
            }
        }

        assertTrue("At least one live PelishaxPro host extracted a playable stream", verifiedAnyStream)
    }
}
