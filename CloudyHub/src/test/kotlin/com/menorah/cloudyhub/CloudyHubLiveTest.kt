package com.menorah.cloudyhub

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class CloudyHubLiveTest {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    @Before
    fun checkEnabled() {
        val enabled = System.getProperty("cloudyhub.live") == "true" || System.getenv("CLOUDYHUB_LIVE") == "true"
        assumeTrue("Set CLOUDYHUB_LIVE=true to run live TMDB/MDBList tests", enabled)
    }

    private fun fetchJson(url: String): String {
        val req = Request.Builder().url(url).get().build()
        client.newCall(req).execute().use { res ->
            assertTrue("HTTP ${res.code} on $url", res.isSuccessful)
            val body = res.body?.string().orEmpty()
            assertTrue("Empty body for $url", body.isNotBlank())
            return body
        }
    }

    @Test
    fun `live tmdb general categories and streaming service watch providers return items`() {
        val settings = CloudyHubSettings(tmdbLanguage = "es-MX", tmdbRegion = "MX")
        val apiKey = settings.effectiveTmdbApiKey()

        val feedsToVerify = listOf(
            CloudyHubCatalogBuilder.feedSpecsForCategory(HomeCategory.TRENDING_DAY, settings),
            CloudyHubCatalogBuilder.feedSpecsForCategory(HomeCategory.NOW_PLAYING, settings),
            CloudyHubCatalogBuilder.feedSpecsForService(StreamingService.NETFLIX, settings).first { it.id.endsWith(":movies") },
            CloudyHubCatalogBuilder.feedSpecsForService(StreamingService.DISNEY_PLUS, settings).first { it.id.endsWith(":movies") },
            CloudyHubCatalogBuilder.feedSpecsForService(StreamingService.MAX, settings).first { it.id.endsWith(":movies") },
            CloudyHubCatalogBuilder.feedSpecsForService(StreamingService.PRIME_VIDEO, settings).first { it.id.endsWith(":movies") },
            CloudyHubCatalogBuilder.feedSpecsForService(StreamingService.CRUNCHYROLL, settings).first { it.id.endsWith(":anime_series") },
        )

        for (spec in feedsToVerify) {
            val url = CloudyHubParsers.buildTmdbUrl(
                spec.primaryPath,
                spec.primaryParams + ("page" to "1"),
                apiKey,
            )
            val page = CloudyHubParsers.parseTmdbCatalogPage(fetchJson(url), spec.primaryFallbackMediaType)
            assertFalse("Feed ${spec.title} returned 0 items", page.items.isEmpty())
        }
    }

    @Test
    fun `live tmdb detail and episodes parse cleanly`() {
        val apiKey = CloudyHubSettings.DEFAULT_TMDB_API_KEY
        val movieJson = fetchJson(
            CloudyHubParsers.buildTmdbUrl(
                "movie/155",
                mapOf(
                    "language" to "es-MX",
                    "append_to_response" to "external_ids,alternative_titles,credits,videos,recommendations,similar,release_dates",
                ),
                apiKey,
            ),
        )
        val movie = CloudyHubParsers.parseTmdbDetail(movieJson, "movie")
        assertNotNull(movie)
        assertEqualsSafeImdb(movie!!.imdbId)

        val tvJson = fetchJson(
            CloudyHubParsers.buildTmdbUrl(
                "tv/1396",
                mapOf(
                    "language" to "es-MX",
                    "append_to_response" to "external_ids,alternative_titles,credits,videos,recommendations,similar,content_ratings",
                ),
                apiKey,
            ),
        )
        val tv = CloudyHubParsers.parseTmdbDetail(tvJson, "tv")
        assertNotNull(tv)
        assertTrue(tv!!.seasons.isNotEmpty())

        val s1Json = fetchJson(
            CloudyHubParsers.buildTmdbUrl(
                "tv/1396/season/1",
                mapOf("language" to "es-MX"),
                apiKey,
            ),
        )
        val eps = CloudyHubParsers.parseTmdbSeasonEpisodes(s1Json, 1)
        assertFalse(eps.isEmpty())
    }

    private fun assertEqualsSafeImdb(imdbId: String?) {
        assertTrue("Expected tt... imdbId, got $imdbId", imdbId?.startsWith("tt") == true)
    }
}
