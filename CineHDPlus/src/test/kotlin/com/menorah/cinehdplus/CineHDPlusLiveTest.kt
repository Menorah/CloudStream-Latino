package com.menorah.cinehdplus

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class CineHDPlusLiveTest {

    private class MemoryCookieJar : CookieJar {
        private val store = ConcurrentHashMap<String, MutableList<Cookie>>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val list = store.computeIfAbsent(url.host) { mutableListOf() }
            synchronized(list) {
                for (c in cookies) {
                    list.removeAll { it.name == c.name && it.path == c.path }
                    list.add(c)
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            store[url.host]?.let { synchronized(it) { it.toList() } } ?: emptyList()
    }

    private val client = OkHttpClient.Builder()
        .cookieJar(MemoryCookieJar())
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    @Before
    fun checkEnabled() {
        val enabled = System.getProperty("cinehdplus.live") == "true" || System.getenv("CINEHDPLUS_LIVE") == "true"
        assumeTrue("Set CINEHDPLUS_LIVE=true to run live CineHDPlus tests", enabled)
    }

    private fun fetchText(url: String, referer: String = "${CineHDPlusMarkup.MAIN_URL}/"): Pair<String, String> {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", CineHDPlusMarkup.DEFAULT_USER_AGENT)
            .header("Referer", referer)
            .header("Accept-Language", "es-419,es;q=0.9,en;q=0.8")
            .build()
        client.newCall(req).execute().use { res ->
            assertTrue("HTTP ${res.code} for $url", res.isSuccessful)
            return res.request.url.toString() to res.body.string()
        }
    }

    private fun resolveIntermediaryLive(playerUrl: String, pageReferer: String): String? {
        var cur = if ("/ir/player.php" in playerUrl) playerUrl.replace("/ir/player.php", "/ir/goto.php") else playerUrl
        var ref = pageReferer
        repeat(8) {
            val getReq = Request.Builder()
                .url(cur)
                .header("User-Agent", CineHDPlusMarkup.DEFAULT_USER_AGENT)
                .header("Referer", ref)
                .build()
            val html = client.newCall(getReq).execute().use { res ->
                cur = res.request.url.toString()
                if (!CineHDPlusMarkup.siteHostAllowed(cur)) return cur
                res.body.string()
            }
            val inputs = CineHDIntermediaryResolver.parseHiddenInputs(html)
            inputs["vid"]?.let { v -> CineHDPlusCrypto.decodeVidPayload(v)?.let { return it } }

            val action = Regex("""<form[^>]+action=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)
            if (!action.isNullOrBlank()) {
                val target = CineHDPlusMarkup.resolveUrl(cur, action) ?: return null
                val body = FormBody.Builder().apply {
                    for ((k, v) in inputs) add(k, v)
                }.build()
                val postReq = Request.Builder()
                    .url(target)
                    .post(body)
                    .header("User-Agent", CineHDPlusMarkup.DEFAULT_USER_AGENT)
                    .header("Referer", cur)
                    .header("Origin", CineHDPlusMarkup.API_URL)
                    .build()
                val postHtml = client.newCall(postReq).execute().use { res ->
                    cur = res.request.url.toString()
                    if (!CineHDPlusMarkup.siteHostAllowed(cur)) return cur
                    res.body.string()
                }
                val postInputs = CineHDIntermediaryResolver.parseHiddenInputs(postHtml)
                postInputs["vid"]?.let { v -> CineHDPlusCrypto.decodeVidPayload(v)?.let { return it } }
                val nextAction = Regex("""<form[^>]+action=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
                    .find(postHtml)?.groupValues?.getOrNull(1)
                if (!nextAction.isNullOrBlank()) {
                    val nextTarget = CineHDPlusMarkup.resolveUrl(cur, nextAction) ?: return null
                    val nextBody = FormBody.Builder().apply {
                        for ((k, v) in postInputs) add(k, v)
                    }.build()
                    val finalReq = Request.Builder()
                        .url(nextTarget)
                        .post(nextBody)
                        .header("User-Agent", CineHDPlusMarkup.DEFAULT_USER_AGENT)
                        .header("Referer", cur)
                        .header("Origin", CineHDPlusMarkup.API_URL)
                        .build()
                    val finalHtml = client.newCall(finalReq).execute().use { res ->
                        res.body.string()
                    }
                    CineHDIntermediaryResolver.parseHiddenInputs(finalHtml)["vid"]
                        ?.let { v -> CineHDPlusCrypto.decodeVidPayload(v)?.let { return it } }
                }
                return null
            }
            return null
        }
        return null
    }

    @Test
    fun `live catalogs popular episodes collections genres and search parse cleanly`() {
        for (path in listOf("/peliculas/", "/series/", "/colecciones/", "/idioma/latino/", "/genero/accion/")) {
            val url = CineHDPlusMarkup.buildPagedUrl(path, 1)
            val (fin, html) = fetchText(url)
            val page = CineHDPlusMarkup.parseCatalogPage(Jsoup.parse(html, fin), 1)
            assertTrue("Section $path should return cards", page.items.isNotEmpty())
        }

        val (p2Fin, p2Html) = fetchText(CineHDPlusMarkup.buildPagedUrl("/genero/accion/", 2))
        val p2 = CineHDPlusMarkup.parseCatalogPage(Jsoup.parse(p2Html, p2Fin), 2)
        assertTrue("Genre page 2 non-empty", p2.items.isNotEmpty())

        val (homeFin, homeHtml) = fetchText("${CineHDPlusMarkup.MAIN_URL}/")
        val recentEps = CineHDPlusMarkup.parseHomeRecentEpisodes(Jsoup.parse(homeHtml, homeFin))
        assertTrue("Home recent episodes non-empty", recentEps.isNotEmpty())

        val (popFin, popHtml) = fetchText("${CineHDPlusMarkup.MAIN_URL}/populares/")
        val popDoc = Jsoup.parse(popHtml, popFin)
        assertTrue(CineHDPlusMarkup.parsePopularSection(popDoc, "Películas más populares").isNotEmpty())
        assertTrue(CineHDPlusMarkup.parsePopularSection(popDoc, "Series más populares").isNotEmpty())

        val (sFin, sHtml) = fetchText(CineHDPlusMarkup.buildSearchUrl("spider", 1))
        val sPage = CineHDPlusMarkup.parseSearchPage(Jsoup.parse(sHtml, sFin), 1)
        assertTrue("Search 'spider' non-empty", sPage.items.isNotEmpty())

        val (_, quickJson) = fetchText(CineHDPlusMarkup.buildQuickSearchApiUrl("spider"))
        val quick = CineHDPlusMarkup.parseQuickSearchJson(quickJson)
        assertTrue("Quicksearch JSON non-empty", quick.isNotEmpty())
    }

    @Test
    fun `live movie series collection and intermediary embed hosts resolve playable streams`() {
        val (catUrl, catHtml) = fetchText("${CineHDPlusMarkup.MAIN_URL}/peliculas/")
        val catalog = CineHDPlusMarkup.parseCatalogPage(Jsoup.parse(catHtml, catUrl), 1)
        val movieCard = catalog.items.firstOrNull { it.kind == CineHDMediaKind.MOVIE }
        assertNotNull("Catalog has at least one live movie", movieCard)

        val (mUrl, mHtml) = fetchText(movieCard!!.url)
        val movie = CineHDPlusMarkup.parseDetail(Jsoup.parse(mHtml, mUrl), mUrl)
        assertFalse(movie.isSeriesLike)
        assertTrue("Movie ${movie.url} has server tabs", movie.serverTabs.isNotEmpty())

        val resolvedHosts = movie.serverTabs.mapNotNull { tab ->
            resolveIntermediaryLive(tab.url, mUrl)
        }
        assertTrue("Intermediary decoded at least 1 live host URL: $resolvedHosts", resolvedHosts.isNotEmpty())

        var verifiedStream = false
        val voeUrl = resolvedHosts.firstOrNull { "voe." in it }
        if (voeUrl != null) {
            val (_, voePage1) = fetchText(voeUrl, mUrl)
            val hop = CineHDHostParsers.findVoeRedirectUrl(voePage1)
            val (_, voeFinal) = if (hop != null) fetchText(hop, voeUrl) else voeUrl to voePage1
            val voeJson = CineHDHostParsers.extractVoePayloadFromHtml(voeFinal)
            if (voeJson != null) {
                val hls = voeJson.path("source").asText("")
                if (hls.startsWith("http")) verifiedStream = true
            }
        }

        val mixUrl = resolvedHosts.firstOrNull { "mixdrop" in it || "mxdrop" in it }
        if (mixUrl != null) {
            val (_, mixHtml) = fetchText(mixUrl, mUrl)
            val wurl = CineHDHostParsers.extractMixDropStream(mixHtml)
            if (!wurl.isNullOrBlank() && wurl.startsWith("http")) verifiedStream = true
        }

        val stUrl = resolvedHosts.firstOrNull { "streamtape" in it }
        if (stUrl != null) {
            val (_, stHtml) = fetchText(stUrl, mUrl)
            val streamLink = CineHDHostParsers.extractStreamTapeUrl(stHtml)
            if (!streamLink.isNullOrBlank() && streamLink.contains("get_video")) verifiedStream = true
        }

        assertTrue("At least one live host (voe/mixdrop/streamtape) extracted a playable URL from $resolvedHosts", verifiedStream)

        val (sCatUrl, sCatHtml) = fetchText("${CineHDPlusMarkup.MAIN_URL}/series/")
        val seriesCard = CineHDPlusMarkup.parseCatalogPage(Jsoup.parse(sCatHtml, sCatUrl), 1)
            .items.firstOrNull { it.kind == CineHDMediaKind.SERIES }
        assertNotNull("Series catalog non-empty", seriesCard)
        val (sUrl, sHtml) = fetchText(seriesCard!!.url)
        val series = CineHDPlusMarkup.parseDetail(Jsoup.parse(sHtml, sUrl), sUrl)
        assertTrue("Series ${series.url} has episodes", series.episodes.isNotEmpty())

        val (cCatUrl, cCatHtml) = fetchText("${CineHDPlusMarkup.MAIN_URL}/colecciones/")
        val colCard = CineHDPlusMarkup.parseCatalogPage(Jsoup.parse(cCatHtml, cCatUrl), 1)
            .items.firstOrNull { it.kind == CineHDMediaKind.COLLECTION }
        assertNotNull("Collections catalog non-empty", colCard)
        val (cUrl, cHtml) = fetchText(colCard!!.url)
        val col = CineHDPlusMarkup.parseDetail(Jsoup.parse(cHtml, cUrl), cUrl)
        assertTrue("Collection ${col.url} has items", col.collectionItems.isNotEmpty())
    }
}
