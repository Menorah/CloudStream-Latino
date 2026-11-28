package com.menorah.cinehdplus

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class CineHDPlusMarkupTest {

    @Test
    fun `paged and search url builders format paths queries and keywords cleanly`() {
        assertEquals("https://cinehdplus.org/peliculas/", CineHDPlusMarkup.buildPagedUrl("/peliculas/", 1))
        assertEquals("https://cinehdplus.org/peliculas/page/2/", CineHDPlusMarkup.buildPagedUrl("/peliculas/", 2))
        assertEquals(
            "https://cinehdplus.org/genero/accion/page/3/?sort=popular",
            CineHDPlusMarkup.buildPagedUrl("/genero/accion/?sort=popular", 3),
        )
        assertEquals("https://cinehdplus.org/?s=the+king", CineHDPlusMarkup.buildSearchUrl("the king", 1))
        assertEquals("https://cinehdplus.org/page/2/?s=the+king", CineHDPlusMarkup.buildSearchUrl("the king", 2))
        assertEquals(
            "https://cinehdplus.org/wp-json/api_v1/buscar/?keyword=spider+man",
            CineHDPlusMarkup.buildQuickSearchApiUrl("spider man"),
        )
    }

    @Test
    fun `poster normalization rewrites wp-json tmdb proxy and ignores local saved_resource`() {
        assertEquals(
            "https://image.tmdb.org/t/p/w500/abc123.jpg",
            CineHDPlusMarkup.normalizePosterUrl(
                "https://cinehdplus.org/wp-json/rm/v1/img/?src=%2Fabc123.jpg&w=342&origin=tmdb",
                "w500",
            ),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w500/xyz.jpg",
            CineHDPlusMarkup.normalizePosterUrl("https://image.tmdb.org/t/p/w92/xyz.jpg", "w500"),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w1280/bg.jpg",
            CineHDPlusMarkup.normalizePosterUrl("https://image.tmdb.org/t/p/w780/bg.jpg", "w1280"),
        )
        assertNull(CineHDPlusMarkup.normalizePosterUrl("./Peliculas_files/saved_resource"))
        assertNull(CineHDPlusMarkup.normalizePosterUrl("data:image/png;base64,AAA="))
    }

    @Test
    fun `catalog parser extracts movie series collection cards with srcset rating and pagination`() {
        val html = """
            <!doctype html>
            <html>
            <head><link rel="next" href="https://cinehdplus.org/peliculas/page/2/"/></head>
            <body>
            <main>
              <div class="grid">
                <a href="https://cinehdplus.org/pelicula-283601/way-of-the-warrior-kid/" aria-label="El camino del pequeño guerrero" class="group text-left cursor-pointer block">
                  <div class="relative">
                    <img src="./saved_resource"
                         srcset="https://cinehdplus.org/wp-json/rm/v1/img/?src=/p1.jpg&amp;w=342&amp;origin=tmdb 342w, https://cinehdplus.org/wp-json/rm/v1/img/?src=/p1.jpg&amp;w=500&amp;origin=tmdb 500w"/>
                    <span class="badge">4K</span>
                    <span class="tabular-nums">6.8</span>
                  </div>
                  <p class="font-medium">El camino del pequeño guerrero</p>
                  <p class="text-text-secondary">2026</p>
                </a>
                <a href="/series-tv-125537/obi-wan-kenobi/" class="group text-left cursor-pointer block">
                  <div>
                    <img data-src="https://cinehdplus.org/wp-json/rm/v1/img/?src=/obi.jpg&origin=tmdb"/>
                    <span class="tabular-nums">7.4</span>
                  </div>
                  <h3>Obi-Wan Kenobi (2022)</h3>
                </a>
                <a href="https://cinehdplus.org/coleccion-283608/spider-man-coleccion/" class="group block">
                  <div><img src="https://image.tmdb.org/t/p/w300/spidey.jpg"/></div>
                  <p class="font-medium">Spider-Man: Un nuevo universo (Colección)</p>
                </a>
              </div>
              <a href="https://cinehdplus.org/peliculas/page/2/">Siguiente</a>
            </main>
            </body>
            </html>
        """.trimIndent()

        val page = CineHDPlusMarkup.parseCatalogPage(Jsoup.parse(html, CineHDPlusMarkup.MAIN_URL), 1)
        assertTrue(page.hasNext)
        assertEquals("https://cinehdplus.org/peliculas/page/2/", page.nextUrl)
        assertEquals(3, page.items.size)

        val movie = page.items[0]
        assertEquals("El camino del pequeño guerrero", movie.title)
        assertEquals("https://cinehdplus.org/pelicula-283601/way-of-the-warrior-kid/", movie.url)
        assertEquals("https://image.tmdb.org/t/p/w500/p1.jpg", movie.posterUrl)
        assertEquals(2026, movie.year)
        assertEquals(6.8, movie.rating!!, 0.001)
        assertEquals("4K", movie.quality)
        assertEquals(CineHDMediaKind.MOVIE, movie.kind)

        val series = page.items[1]
        assertEquals("Obi-Wan Kenobi", series.title)
        assertEquals(2022, series.year)
        assertEquals("https://image.tmdb.org/t/p/w500/obi.jpg", series.posterUrl)
        assertEquals(CineHDMediaKind.SERIES, series.kind)

        val collection = page.items[2]
        assertEquals("Spider-Man: Un nuevo universo (Colección)", collection.title)
        assertEquals(CineHDMediaKind.COLLECTION, collection.kind)
    }

    @Test
    fun `search parser isolates grid container and quicksearch json scales thumbnails`() {
        val searchHtml = """
            <!doctype html>
            <html><body><main>
              <div id="rm-search-list-container" class="hidden">
                <a href="https://cinehdplus.org/pelicula-1/duplicado/" aria-label="Duplicado"><img src="https://image.tmdb.org/t/p/w185/d.jpg"/></a>
              </div>
              <div id="rm-search-grid-container">
                <a href="https://cinehdplus.org/pelicula-283598/street-fighter-imax/" aria-label="Street Fighter"><img src="https://image.tmdb.org/t/p/w185/sf.jpg"/><span>2026</span></a>
                <a href="https://cinehdplus.org/pelicula-283598/street-fighter-imax/" aria-label="Street Fighter"><img src="https://image.tmdb.org/t/p/w185/sf.jpg"/><span>2026</span></a>
              </div>
              <a href="https://cinehdplus.org/search/street/page/2/">2</a>
            </main></body></html>
        """.trimIndent()
        val res = CineHDPlusMarkup.parseSearchPage(Jsoup.parse(searchHtml, CineHDPlusMarkup.MAIN_URL), 1)
        assertTrue(res.hasNext)
        assertEquals(1, res.items.size)
        assertEquals("Street Fighter", res.items[0].title)

        val apiJson = """
            [
              {
                "id": 283608,
                "title": "Spider-Man: Un nuevo universo (Colección)",
                "permalink": "https://cinehdplus.org/coleccion-283608/spider-man-un-nuevo-universo-coleccion/",
                "type": "Colección",
                "thumbnail": "https://image.tmdb.org/t/p/w92/s1.jpg",
                "meta": {"date": "2018", "imdb": "8.4"}
              },
              {
                "id": 125537,
                "title": "Obi-Wan Kenobi",
                "permalink": "https://cinehdplus.org/series-tv-125537/obi-wan-kenobi/",
                "type": "Serie de TV",
                "thumbnail": "https://image.tmdb.org/t/p/w92/ow.jpg",
                "meta": {"date": "2022", "imdb": "7.1"}
              }
            ]
        """.trimIndent()
        val quick = CineHDPlusMarkup.parseQuickSearchJson(apiJson)
        assertEquals(2, quick.size)
        assertEquals(CineHDMediaKind.COLLECTION, quick[0].kind)
        assertEquals("https://image.tmdb.org/t/p/w500/s1.jpg", quick[0].posterUrl)
        assertEquals(CineHDMediaKind.SERIES, quick[1].kind)
        assertEquals(7.1, quick[1].rating!!, 0.001)
    }

    @Test
    fun `popular sections and home recent episodes isolate only their own containers`() {
        val popularHtml = """
            <!doctype html>
            <html><body><main>
              <section class="space-y-4">
                <h2>Películas más populares</h2>
                <a href="https://cinehdplus.org/pelicula-283598/street-fighter-imax/" aria-label="#1 Street Fighter"><img src="https://image.tmdb.org/t/p/w300/sf.jpg"/></a>
              </section>
              <section class="space-y-4">
                <h2>Series más populares</h2>
                <a href="https://cinehdplus.org/series-tv-283057/gordon/" aria-label="#1 Gordon"><img src="https://image.tmdb.org/t/p/w300/gd.jpg"/></a>
              </section>
              <div>
                <div><h2>Colecciones populares</h2></div>
                <div><a href="https://cinehdplus.org/coleccion-9/matrix/"><img src="https://image.tmdb.org/t/p/w300/mx.jpg"/><p class="font-medium">Matrix</p></a></div>
              </div>
            </main></body></html>
        """.trimIndent()
        val popDoc = Jsoup.parse(popularHtml, CineHDPlusMarkup.MAIN_URL)
        val movies = CineHDPlusMarkup.parsePopularSection(popDoc, "Películas más populares")
        val series = CineHDPlusMarkup.parsePopularSection(popDoc, "Series más populares")
        assertEquals(1, movies.size)
        assertEquals("Street Fighter", movies[0].title)
        assertEquals(1, series.size)
        assertEquals("Gordon", series[0].title)

        val homeHtml = """
            <!doctype html>
            <html><body><main>
              <div class="section">
                <div><h2>Episodios recién agregados</h2></div>
                <div>
                  <a href="https://cinehdplus.org/episodio-283594/gordon-1x6/">
                    <img srcset="https://cinehdplus.org/wp-json/rm/v1/img/?src=/ep6.jpg&w=780&origin=tmdb 780w"/>
                    <h3>Gordon</h3>
                    <p>Episodio 6</p>
                  </a>
                </div>
              </div>
            </main></body></html>
        """.trimIndent()
        val eps = CineHDPlusMarkup.parseHomeRecentEpisodes(Jsoup.parse(homeHtml, CineHDPlusMarkup.MAIN_URL))
        assertEquals(1, eps.size)
        assertEquals(CineHDMediaKind.EPISODE, eps[0].kind)
        assertEquals("Gordon (1x6) · Episodio 6", eps[0].title)
        assertEquals("https://image.tmdb.org/t/p/w780/ep6.jpg", eps[0].posterUrl)
    }

    @Test
    fun `detail parser extracts movie anime series episodes collections and episode dates`() {
        val movieHtml = """
            <!doctype html>
            <html>
            <head>
              <link rel="canonical" href="https://cinehdplus.org/pelicula-283601/way-of-the-warrior-kid/"/>
              <script type="application/ld+json">
              {
                "@context": "https://schema.org",
                "@type": "Movie",
                "name": "El camino del pequeño guerrero",
                "datePublished": "2026-04-01",
                "duration": "PT107M",
                "description": "Un joven encuentra coraje en su tío.",
                "image": "https://image.tmdb.org/t/p/w500/movie.jpg",
                "sameAs": "https://www.imdb.com/title/tt32063073/",
                "genre": ["Drama", "Familia"],
                "actor": [{"@type": "Person", "name": "Chris Pratt"}],
                "aggregateRating": {"@type": "AggregateRating", "ratingValue": "7.2"}
              }
              </script>
            </head>
            <body><main>
              <h1>El camino del pequeño guerrero (2026)</h1>
              <p>Título original: Way of the Warrior Kid</p>
              <button class="player-tab" data-type="trailer" data-url="https://www.youtube.com/watch?v=abc12345"></button>
              <button class="player-tab" data-type="server" data-url="//api.cinehdplus.org/ir/player.php?h=AAA111" data-domain="voe.sx" data-lang="Latino" data-quality="HD"></button>
              <button class="player-tab" data-type="server" data-url="https://api.cinehdplus.org/ir/player.php?h=BBB222" data-domain="mixdrop.top" data-lang="Subtitulado"></button>
              <div><h2>También te puede interesar</h2><div><a href="https://cinehdplus.org/pelicula-10/otra/"><img src="https://image.tmdb.org/t/p/w300/r.jpg"/><p class="font-medium">Otra Peli</p></a></div></div>
            </main></body></html>
        """.trimIndent()
        val movie = CineHDPlusMarkup.parseDetail(Jsoup.parse(movieHtml, CineHDPlusMarkup.MAIN_URL), CineHDPlusMarkup.MAIN_URL)
        assertEquals(CineHDMediaKind.MOVIE, movie.kind)
        assertEquals("El camino del pequeño guerrero", movie.title)
        assertEquals("Way of the Warrior Kid", movie.originalTitle)
        assertEquals(2026, movie.year)
        assertEquals(107, movie.durationMinutes)
        assertEquals(7.2, movie.rating!!, 0.001)
        assertEquals("https://www.imdb.com/title/tt32063073/", movie.imdbUrl)
        assertEquals("https://www.youtube.com/watch?v=abc12345", movie.trailerUrl)
        assertEquals(listOf("Chris Pratt"), movie.actors)
        assertEquals(2, movie.serverTabs.size)
        assertEquals("https://api.cinehdplus.org/ir/player.php?h=AAA111", movie.serverTabs[0].url)
        assertEquals(1, movie.recommendations.size)

        val seriesHtml = """
            <!doctype html>
            <html>
            <head>
              <link rel="canonical" href="https://cinehdplus.org/series-tv-125537/obi-wan-kenobi/"/>
              <script type="application/ld+json">
              {"@context":"https://schema.org","@type":"TVSeries","name":"Obi-Wan Kenobi","datePublished":"2022-05-26","sameAs":"https://www.themoviedb.org/tv/92830","genre":["Anime","Ciencia ficción"]}
              </script>
            </head>
            <body><main>
              <div id="season-posters-nav">
                <button class="season-btn" data-season="1"><img src="https://image.tmdb.org/t/p/w300/s1.jpg"/></button>
                <button class="season-btn" data-season="2"><img src="https://image.tmdb.org/t/p/w300/s2.jpg"/></button>
              </div>
              <div class="season-pane" id="season-content-2">
                <a href="https://cinehdplus.org/episodio-200/obi-wan-kenobi-2x1/"><span>E01</span><h3>Episodio 1 <span>(Regreso)</span></h3><span>Sep. 01, 2022</span></a>
              </div>
              <div class="season-pane" id="season-content-1">
                <a href="https://cinehdplus.org/episodio-100/obi-wan-kenobi-1x1/"><span>E01</span><h3>Episodio 1 <span>(Parte I)</span></h3><span>May. 26, 2022</span></a>
              </div>
            </main></body></html>
        """.trimIndent()
        val series = CineHDPlusMarkup.parseDetail(Jsoup.parse(seriesHtml, CineHDPlusMarkup.MAIN_URL), CineHDPlusMarkup.MAIN_URL)
        assertEquals(CineHDMediaKind.ANIME, series.kind)
        assertEquals("92830", series.tmdbId)
        assertEquals(2, series.seasons.size)
        assertEquals(2, series.episodes.size)
        assertEquals(1, series.episodes[0].season)
        assertEquals("Parte I", series.episodes[0].title)
        assertEquals("2022-05-26", series.episodes[0].dateIso)
        assertEquals(2, series.episodes[1].season)
        assertEquals("2022-09-01", series.episodes[1].dateIso)

        val epHtml = """
            <!doctype html>
            <html>
            <head>
              <link rel="canonical" href="https://cinehdplus.org/episodio-125544/obi-wan-kenobi-1x6/"/>
              <script type="application/ld+json">
              {"@context":"https://schema.org","@type":"TVEpisode","name":"Obi-Wan Kenobi - 1x6","partOfSeries":{"@type":"TVSeries","url":"https://cinehdplus.org/series-tv-125537/obi-wan-kenobi/"}}
              </script>
            </head>
            <body>
              <button class="player-tab" data-type="server" data-url="https://api.cinehdplus.org/ir/player.php?h=EP6" data-domain="streamtape.to" data-lang="Latino"></button>
            </body></html>
        """.trimIndent()
        val epDetail = CineHDPlusMarkup.parseDetail(Jsoup.parse(epHtml, CineHDPlusMarkup.MAIN_URL), CineHDPlusMarkup.MAIN_URL)
        assertEquals(CineHDMediaKind.EPISODE, epDetail.kind)
        assertEquals("https://cinehdplus.org/series-tv-125537/obi-wan-kenobi/", epDetail.parentSeriesUrl)
        assertEquals(1, epDetail.serverTabs.size)

        val collectionHtml = """
            <!doctype html>
            <html><head><link rel="canonical" href="https://cinehdplus.org/coleccion-283608/spider-man/"/></head>
            <body><main>
              <h1>Spider-Man (Colección)</h1>
              <a href="https://cinehdplus.org/pelicula-101/spider-man-1/" aria-label="Spider-Man 1"><img src="https://image.tmdb.org/t/p/w300/s1.jpg"/></a>
              <a href="https://cinehdplus.org/pelicula-102/spider-man-2/" aria-label="Spider-Man 2"><img src="https://image.tmdb.org/t/p/w300/s2.jpg"/></a>
            </main></body></html>
        """.trimIndent()
        val col = CineHDPlusMarkup.parseDetail(Jsoup.parse(collectionHtml, CineHDPlusMarkup.MAIN_URL), CineHDPlusMarkup.MAIN_URL)
        assertEquals(CineHDMediaKind.COLLECTION, col.kind)
        assertEquals(2, col.collectionItems.size)
        assertEquals("Spider-Man 1", col.collectionItems[0].title)
    }

    @Test
    fun `intermediary vid base64 rot13 decoder resolves real host urls`() {
        val urls = listOf(
            "https://voe.sx/e/9w8tbxggqbzr",
            "https://mixdrop.top/e/1nn8mqw0a0gpn4",
            "https://streamtape.to/e/dgrwWpvdx3hkrdp",
            "https://streamplay.to/abc123",
            "https://filemoon.sx/e/up366t44j23i",
        )
        for (original in urls) {
            val encoded = CineHDPlusCrypto.encodeBase64(
                CineHDPlusCrypto.rot13(original).toByteArray(StandardCharsets.UTF_8),
            )
            assertEquals(original, CineHDPlusCrypto.decodeVidPayload(encoded))
        }
        assertNull(CineHDPlusCrypto.decodeVidPayload("not-a-url"))
    }

    @Test
    fun `streamtape mixdrop and voe parsers extract real playable urls cleanly`() {
        val streamTapeHtml = """
            <span id="botlink" style="display:none;">/streamtape.to/get_video?id=dgrwWpvdx3hkrdp&expires=1795960235&ip=F0qQKRSRFS9XKxR&token=Bhmx8Ew3xyza</span>
            <script>
            document.getElementById('botlink').innerHTML = '//streamtape.to/get_video?id=d'+ ('xyzagrwWpvdx3hkrdp&expires=1795960235&ip=F0qQKRSRFS9XKxR&token=Bhmx8Ew3JQFv').substring(4);
            </script>
        """.trimIndent()
        assertEquals(
            "https://streamtape.to/get_video?id=dgrwWpvdx3hkrdp&expires=1795960235&ip=F0qQKRSRFS9XKxR&token=Bhmx8Ew3JQFv&stream=1",
            CineHDHostParsers.extractStreamTapeUrl(streamTapeHtml),
        )

        val streamTapeChainedHtml = """
            <script>
            document.getElementById('robotlink').innerHTML = '//streamtape.com/get_video?id=d'+ ('xcdgrwWpvdx3hkrdp&token=OK123').substring(2).substring(1);
            </script>
        """.trimIndent()
        assertEquals(
            "https://streamtape.com/get_video?id=dgrwWpvdx3hkrdp&token=OK123&stream=1",
            CineHDHostParsers.extractStreamTapeUrl(streamTapeChainedHtml),
        )

        val packedMixDrop = """
            eval(function(p,a,c,k,e,d){while(c--)if(k[c])p=p.replace(new RegExp('\\b'+c.toString(a)+'\\b','g'),k[c]);return p}('0.1="//2.3.4/5/6.7?8=9";',10,10,'MDCore|wurl|s|mxdrop|click|v|video123|mp4|s|tok123'.split('|')))
        """.trimIndent()
        assertEquals(
            "https://s.mxdrop.click/v/video123.mp4?s=tok123",
            CineHDHostParsers.extractMixDropStream(packedMixDrop),
        )

        val voeJson = """{"source":"https://cdn.example.com/master.m3u8","direct_access_url":"https://cdn.example.com/v.mp4","captions":[{"file":"https://cdn.example.com/es.vtt","label":"Español"}]}"""
        val b1 = CineHDPlusCrypto.encodeBase64(voeJson.toByteArray(StandardCharsets.UTF_8)).reversed()
        val shifted = buildString { for (c in b1) append((c.code + 3).toChar()) }
        val b2 = CineHDPlusCrypto.encodeBase64(shifted.toByteArray(StandardCharsets.UTF_8))
        val f7Encoded = CineHDPlusCrypto.rot13("${b2.take(5)}@\$${b2.drop(5).take(5)}^^${b2.drop(10)}")
        val voeHtml = """<script type="application/json">["$f7Encoded"]</script>"""
        val node = CineHDHostParsers.extractVoePayloadFromHtml(voeHtml)
        assertNotNull(node)
        assertEquals("https://cdn.example.com/master.m3u8", node!!.path("source").asText())
        assertEquals("https://cdn.example.com/v.mp4", node.path("direct_access_url").asText())
        assertEquals("https://cdn.example.com/es.vtt", node.path("captions")[0].path("file").asText())

        val redirectHtml = """<script>window.location.href = 'https://caseyseemavoid.com/e/9w8tbxggqbzr';</script>"""
        assertEquals("https://caseyseemavoid.com/e/9w8tbxggqbzr", CineHDHostParsers.findVoeRedirectUrl(redirectHtml))

        val formHtml = """
            <form action="redir_ddh.php" method="POST">
              <input type="hidden" name="h" value="abc123">
              <input type="hidden" name="dl" value="0">
            </form>
        """.trimIndent()
        val inputs = CineHDIntermediaryResolver.parseHiddenInputs(formHtml)
        assertEquals("abc123", inputs["h"])
        assertEquals("0", inputs["dl"])
    }
}
