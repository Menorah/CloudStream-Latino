package com.menorah.allcalidad

import android.content.Context
import android.graphics.SurfaceTexture
import android.util.Log
import android.view.Surface
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import android.os.SystemClock

// Added to a temporary build only; never part of the published plugin.
object PlaybackProbe {
    fun start(context: Context) {
        kotlinx.coroutines.CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            try {
                delay(4000)
                withTimeout(900_000) {
                    val provider = AllCalidadProvider()

                    val started = SystemClock.elapsedRealtime()
                    val sections = withContext(Dispatchers.IO) {
                        coroutineScope {
                            provider.mainPage.map { section ->
                                async {
                                    runCatching {
                                        val page = provider.getMainPage(
                                            1,
                                            MainPageRequest(section.name, section.data, section.horizontalImages),
                                        )
                                        section.name to page.items.flatMap { it.list }.size
                                    }.getOrElse { section.name to 0 }
                                }
                            }.awaitAll()
                        }
                    }
                    val elapsed = SystemClock.elapsedRealtime() - started
                    val emptySections = sections.filter { it.second == 0 }.map { it.first }
                    Log.i("CSPlaybackProbe", "home sections=${sections.size} empty=$emptySections elapsedMs=$elapsed")
                    check(emptySections.isEmpty()) { "empty home sections: $emptySections" }
                    check(elapsed < 90_000) { "home too slow: $elapsed ms" }

                    val quick = provider.quickSearch("odisea")
                    check(!quick.isNullOrEmpty()) { "quick search returned nothing" }
                    val search = provider.search("odisea", 1)
                    check(search != null && search.items.isNotEmpty()) { "paged search returned nothing" }

                    val movieUrl = "https://allcalidad.re/peliculas/la-odisea-2026/"
                    val movieLoad = provider.load(movieUrl) as? MovieLoadResponse ?: error("movie load failed")
                    check(!movieLoad.posterUrl.isNullOrBlank()) { "missing movie poster" }
                    check(movieLoad.plot?.isNotBlank() == true) { "missing movie overview" }
                    check(movieLoad.year != null) { "missing movie year" }

                    val seriesUrl = "https://allcalidad.re/series/palacio-2026/"
                    val seriesLoad = provider.load(seriesUrl) as? TvSeriesLoadResponse ?: error("series load failed")
                    check(seriesLoad.episodes.isNotEmpty()) { "series episodes empty" }
                    check(!seriesLoad.seasonNames.isNullOrEmpty()) { "series seasons empty" }

                    val animeUrl = "https://allcalidad.re/animes/arcane-2021/"
                    val animeLoad = provider.load(animeUrl) as? TvSeriesLoadResponse ?: error("anime load failed")
                    check(animeLoad.episodes.isNotEmpty()) { "anime episodes empty" }

                    val genreSection = sections.first { it.first == "Terror" }
                    check(genreSection.second > 0) { "genre section empty" }
                    val yearSection = sections.first { it.first == "Estrenos 2026" }
                    check(yearSection.second > 0) { "year section empty" }


                    val apiHeaders = mapOf(
                        "Accept" to "application/json, text/plain, */*",
                        "Referer" to "https://allcalidad.re/",
                        "user-agent" to ALLCALIDAD_UA,
                    )
                    val playerJson = app.get(
                        "https://allcalidad.re/api/rest/player?post_id=58978&_any=1",
                        headers = apiHeaders,
                        timeout = 30L,
                    ).text
                    val embeds = AllCalidadApi.parsePlayer(playerJson)
                    Log.i("CSPlaybackProbe", "diag embeds=${embeds.size} urls=${embeds.map { it.url }}")
                    val vimeosUrl = embeds.firstOrNull { it.server.contains("vimeos") }?.url
                    if (vimeosUrl != null) {
                        val embedResponse = runCatching {
                            app.get(
                                vimeosUrl,
                                headers = mapOf(
                                    "user-agent" to ALLCALIDAD_UA,
                                    "Referer" to "https://allcalidad.re/",
                                ),
                                timeout = 30L,
                            )
                        }
                        val embedText = embedResponse.getOrNull()?.text.orEmpty()
                        val unpacked = try {
                            AllCalidadPacker.unpackAll(embedText)
                        } catch (t: Throwable) {
                            logThrowable("packer", t)
                            emptyList()
                        }
                        val parsedStreams = try {
                            AllCalidadVimeosParser.parse(embedText, vimeosUrl)
                        } catch (t: Throwable) {
                            logThrowable("parser", t)
                            AllCalidadVimeosParser.Parsed(emptyList(), emptyList())
                        }
                        Log.i(
                            "CSPlaybackProbe",
                            "diag vimeos status=${embedResponse.getOrNull()?.code} bytes=${embedText.length} " +
                                "hasEval=${embedText.contains("eval(function(p,a,c,k,e")} " +
                                "unpacked=${unpacked.map { it.length }} streams=${parsedStreams.streams} " +
                                "subs=${parsedStreams.subtitles.map { it.first }} " +
                                "err=${embedResponse.exceptionOrNull()?.javaClass?.simpleName}",
                        )
                    }
                    val beastUrl = "https://allcalidad.re/peliculas/el-corazon-de-la-bestia-2026/"
                    val beastLoad = provider.load(beastUrl) as? MovieLoadResponse ?: error("beast load failed")
                    val beastLinks = collectLinks(provider, beastLoad.dataUrl)
                    Log.i(
                        "CSPlaybackProbe",
                        "beast links=" + beastLinks.map { it.name } + " count=" + beastLinks.size,
                    )
                    val beastPostId = AllCalidadApi.parsePlayerPostId(beastLoad.dataUrl)
                    val beastJson = if (beastPostId != null) {
                        runCatching {
                            app.get(AllCalidadApi.buildPlayerUrl(beastPostId), headers = apiHeaders, timeout = 30L).text
                        }.getOrDefault("")
                    } else ""
                    val beastEmbeds = runCatching { AllCalidadApi.parsePlayer(beastJson) }.getOrDefault(emptyList())
                    val diagParts = mutableListOf<String>()
                    for (e in beastEmbeds) {
                        val got = mutableListOf<ExtractorLink>()
                        val failure = runCatching {
                            loadExtractor(e.url, "https://allcalidad.re/", {}, { got.add(it) })
                        }.exceptionOrNull()
                        diagParts += "${e.url} -> ${got.map { it.name }} err=${failure?.let { it::class.simpleName + ": " + it.message }}"
                    }
                    val extractDiag = diagParts.joinToString(" ;; ")
                    Log.i("CSPlaybackProbe", "beast postId=$beastPostId embeds=${beastEmbeds.map { it.url }}")
                    Log.i("CSPlaybackProbe", "beast extract diag=$extractDiag")
                    val voeUrl = beastEmbeds.firstOrNull { it.url.contains("voe.") }?.url
                    var voeDiag = "no voe embed"
                    if (voeUrl != null) {
                        val res = runCatching {
                            app.get(
                                voeUrl,
                                headers = mapOf(
                                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                                    "Accept-Language" to "es-MX,es;q=0.9,en;q=0.8",
                                    "Referer" to "https://allcalidad.re/",
                                    "user-agent" to ALLCALIDAD_UA,
                                ),
                                timeout = 30L,
                                allowRedirects = true,
                            )
                        }
                        val body = res.getOrNull()?.text ?: ""
                        val code = res.getOrNull()?.code
                        val errName = res.exceptionOrNull()?.let { it::class.simpleName + ": " + it.message }
                        val m3u8s = Regex("""https?://[^"'\s]{4,300}?\.m3u8[^"'\s]{0,200}""")
                            .findAll(body).map { it.value }.distinct().take(3).toList()
                        val idx = body.indexOf("m3u8")
                        val ctx = if (idx >= 0) body.substring((idx - 220).coerceAtLeast(0), (idx + 120).coerceAtMost(body.length)) else ""
                        voeDiag = "code=$code final=${res.getOrNull()?.url} bytes=${body.length} " +
                            "eval=${body.contains("eval(function(p,a,c,k,e,")} next=${body.contains("__NEXT_DATA__")} " +
                            "m3u8=$m3u8s ctx=${ctx.replace("\n", " ")} err=$errName"
                        Log.i("CSPlaybackProbe", "beast voe diag=$voeDiag")
                    }
                    if (beastLinks.size < 3) {
                        val role = "VOE=$voeDiag || embedsParsed=${beastEmbeds.map { it.url }} || extract=$extractDiag"
                        throw IllegalStateException(
                            "expected Vimeos+Videoapp+Voe, got ${beastLinks.map { it.name }} | " + role.take(2400),
                        )
                    }
                    val movieLinks = collectLinks(provider, movieLoad.dataUrl)
                    Log.i("CSPlaybackProbe", "movie links=${movieLinks.map { "${it.name}|${it.quality}" }}")
                    check(movieLinks.any { it.name.contains("Vimeos", true) }) { "no Vimeos link for movie" }
                    check(movieLinks.any { it.name.contains("Videoapp", true) }) { "no Videoapp link for movie" }

                    val errors = mutableListOf<String>()
                    val targets = mutableListOf(
                        "movie La Odisea" to movieLoad.dataUrl,
                        "movie El corazon de la bestia" to beastLoad.dataUrl,
                        "series Palacio S01E01" to seriesLoad.episodes.first().data,
                        "anime Arcane S01E01" to animeLoad.episodes.first().data,
                    )
                    for ((label, data) in targets) {
                        try {
                            testPlayback(context, provider, label, data)
                        } catch (e: TimeoutCancellationException) {
                            errors.add("$label: timeout")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            errors.add("$label: ${t.message}")
                        }
                    }
                    check(errors.isEmpty()) { "playback failures: $errors" }
                }
                Log.i("CSPlaybackProbe", "PASS all")
            } catch (t: Throwable) {
                Log.e("CSPlaybackProbe", "FAIL ${t.javaClass.simpleName}: ${t.message}", t)
            }
        }
    }


    private fun logThrowable(prefix: String, t: Throwable) {
        var current: Throwable? = t
        var depth = 0
        while (current != null && depth < 6) {
            Log.e("CSPlaybackProbe", "$prefix depth=$depth ${current.javaClass.name}: ${current.message}")
            current = current.cause
            depth++
        }
        if (t is ExceptionInInitializerError) {
            Log.e("CSPlaybackProbe", "$prefix initializer=${t.exception?.javaClass?.name}: ${t.exception?.message}")
            t.exception?.stackTrace?.take(8)?.forEach { Log.e("CSPlaybackProbe", "$prefix at $it") }
        }
        val stack = Log.getStackTraceString(t).take(1500).replace("\n", " | ")
        Log.e("CSPlaybackProbe", prefix + " stack=" + stack)
    }

    private suspend fun collectLinks(
        provider: AllCalidadProvider,
        data: String,
    ): List<ExtractorLink> {
        val links = java.util.Collections.synchronizedList(mutableListOf<ExtractorLink>())
        withContext(Dispatchers.IO) {
            provider.loadLinks(data, false, {}, { links.add(it) })
        }
        return synchronized(links) { links.toList() }
    }

    private suspend fun testPlayback(
        context: Context,
        provider: AllCalidadProvider,
        label: String,
        data: String,
    ) {
        val found = collectLinks(provider, data)
        Log.i("CSPlaybackProbe", "$label extracted=${found.size} labels=${found.map { it.name }}")
        check(found.isNotEmpty()) { "$label produced no links" }
        val errors = mutableListOf<String>()
        for (link in found.take(4)) {
            try {
                play(context, link)
                Log.i("CSPlaybackProbe", "PASS $label (${link.name}) frame and playback")
                return
            } catch (e: TimeoutCancellationException) {
                errors.add("${link.name}: playback timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                errors.add(
                    "${link.name}: " + generateSequence(t) { it.cause }.take(5).joinToString(" -> ") {
                        "${it.javaClass.simpleName}: ${it.message?.take(140)}"
                    },
                )
            }
        }
        error("$label no playable link: $errors")
    }

    private suspend fun play(context: Context, link: ExtractorLink) = withTimeout(40_000) {
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        val headers = link.headers.toMutableMap()
        if (link.referer.isNotBlank() && headers.keys.none { it.equals("Referer", true) }) {
            headers["Referer"] = link.referer
        }
        val factory = DefaultHttpDataSource.Factory().setDefaultRequestProperties(headers)
        val item = MediaItem.Builder().setUri(link.url).apply {
            if (link.type == ExtractorLinkType.M3U8) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()
        val media = DefaultMediaSourceFactory(factory).createMediaSource(item)
        val player = ExoPlayer.Builder(context).build()
        try {
            player.setVideoSurface(surface)
            player.setMediaSource(media)
            player.prepare()
            player.playWhenReady = true
            while (true) {
                player.playerError?.let { throw it }
                if ((player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0 && player.currentPosition > 1000) break
                delay(250)
            }
            check(player.videoSize.width > 0 && player.videoSize.height > 0) { "no decoded video" }
            Log.i("CSPlaybackProbe", "decoded ${player.videoSize.width}x${player.videoSize.height} url=${link.url.substringBefore('?')}")
        } finally {
            player.release()
            surface.release()
            texture.release()
        }
    }
}
