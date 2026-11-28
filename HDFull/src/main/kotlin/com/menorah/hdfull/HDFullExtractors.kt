package com.menorah.hdfull

import com.lagradost.cloudstream3.APIHolder.getCaptchaToken
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.extractors.GamoVideo
import com.lagradost.cloudstream3.extractors.Streamplay
import com.lagradost.cloudstream3.extractors.UpstreamExtractor
import com.lagradost.cloudstream3.extractors.Vidmoly
import com.lagradost.cloudstream3.extractors.Vidoza
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.INFER_TYPE
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getQualityFromName
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.util.Collections
import java.util.Locale

internal data class HDFullParsedSource(
    val url: String,
    val label: String = "",
    val isM3u8: Boolean = false,
)

internal object HDFullHostParsers {
    private val SITEKEY_REGEX = Regex("""sitekey\s*:\s*['"]([A-Za-z0-9_-]{20,})['"]""")
    private val SOURCE_PAIR_REGEX = Regex(
        """\{\s*['"]?file['"]?\s*:\s*['"](https?://[^'"]+)['"](?:\s*,\s*['"]?label['"]?\s*:\s*['"]([^'"]*)['"])?""",
        RegexOption.IGNORE_CASE,
    )
    private val FILE_PROP_REGEX = Regex("""['"]?file['"]?\s*:\s*['"](https?://[^'"]+)['"]""", RegexOption.IGNORE_CASE)
    private val SRC_TAG_REGEX = Regex("""<source[^>]+src=['"](https?://[^'"]+)['"]""", RegexOption.IGNORE_CASE)
    private val M3U8_ANY_REGEX = Regex("""https?://[^\s'"<>\\]+\.m3u8[^\s'"<>\\]*""", RegexOption.IGNORE_CASE)
    private val MP4_ANY_REGEX = Regex("""https?://[^\s'"<>\\]+\.mp4[^\s'"<>\\]*""", RegexOption.IGNORE_CASE)

    private val MIXDROP_WURL_REGEX = Regex("""MDCore\.wurl\s*=\s*['"]([^'"]+)['"]""")
    private val STREAMTAPE_TOKEN_REGEX =
        Regex("""getElementById\(['"](?:robot|bot)link['"]\)\.innerHTML\s*=\s*([^;\n]+);""")
    private val STR_CONCAT_REGEX = Regex("""['"]([^'"]*)['"]""")
    private val SUBSTRING_CALL_REGEX = Regex("""\.substring\(\s*(\d+)\s*\)""")

    fun hostBaseUrl(rawUrl: String, fallback: String): String {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return fallback
        val scheme = uri.scheme?.takeIf { it.isNotBlank() } ?: "https"
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return fallback
        return "$scheme://$host"
    }

    fun extractRecaptchaSiteKey(html: String): String? =
        SITEKEY_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()

    fun resolvePowVideoPostUrl(embedUrl: String, replacementSegment: String = "/video-"): String {
        val uri = runCatching { URI(embedUrl) }.getOrNull() ?: return embedUrl.replace("/embed-", replacementSegment)
        val path = uri.rawPath.orEmpty()
        val hasDimensions = Regex("""\w{8,}-\d+x\d+""").containsMatchIn(path)
        val replaced = if (hasDimensions) {
            path.replace(Regex("""/embed-"""), replacementSegment)
        } else {
            val idMatch = Regex("""/(?:embed-)?([A-Za-z0-9]{8,})""").find(path)
            if (idMatch != null) {
                val id = idMatch.groupValues[1]
                "${replacementSegment}$id-920x560.html"
            } else {
                path.replace("/embed-", replacementSegment)
            }
        }
        return "${uri.scheme}://${uri.host}$replaced"
    }

    fun extractMediaSourcesFromScript(rawHtml: String): List<HDFullParsedSource> {
        val expanded = buildString {
            append(rawHtml)
            val unpacked = HDFullJsUnpacker.unpackAll(rawHtml)
            if (unpacked != rawHtml) {
                append('\n').append(unpacked)
            }
        }
        val found = linkedMapOf<String, HDFullParsedSource>()

        for (m in SOURCE_PAIR_REGEX.findAll(expanded)) {
            val url = m.groupValues[1].trim().replace("\\/", "/")
            val label = m.groupValues[2].trim()
            if (url.startsWith("http")) {
                found.putIfAbsent(url, HDFullParsedSource(url, label, ".m3u8" in url.lowercase(Locale.ROOT)))
            }
        }
        for (m in FILE_PROP_REGEX.findAll(expanded)) {
            val url = m.groupValues[1].trim().replace("\\/", "/")
            if (url.startsWith("http")) {
                found.putIfAbsent(url, HDFullParsedSource(url, "", ".m3u8" in url.lowercase(Locale.ROOT)))
            }
        }
        for (m in SRC_TAG_REGEX.findAll(expanded)) {
            val url = m.groupValues[1].trim().replace("\\/", "/")
            if (url.startsWith("http")) {
                found.putIfAbsent(url, HDFullParsedSource(url, "", ".m3u8" in url.lowercase(Locale.ROOT)))
            }
        }
        for (m in M3U8_ANY_REGEX.findAll(expanded)) {
            val url = m.value.trim().replace("\\/", "/")
            found.putIfAbsent(url, HDFullParsedSource(url, "", isM3u8 = true))
        }
        for (m in MP4_ANY_REGEX.findAll(expanded)) {
            val url = m.value.trim().replace("\\/", "/")
            found.putIfAbsent(url, HDFullParsedSource(url, "", isM3u8 = false))
        }

        // Prefer non-sample/non-ad URLs
        return found.values.filterNot {
            val lower = it.url.lowercase(Locale.ROOT)
            "blank.mp4" in lower || "teaser" in lower || "doubleclick" in lower
        }
    }

    fun extractMixDropStream(html: String): String? {
        val expanded = buildString {
            append(html)
            val unpacked = HDFullJsUnpacker.unpackAll(html)
            if (unpacked != html) append('\n').append(unpacked)
        }
        val raw = MIXDROP_WURL_REGEX.find(expanded)?.groupValues?.getOrNull(1)?.trim() ?: return null
        return when {
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("http") -> raw
            else -> null
        }
    }

    fun extractStreamTapeUrl(html: String): String? {
        val matches = STREAMTAPE_TOKEN_REGEX.findAll(html)
        for (match in matches) {
            val expr = match.groupValues[1]
            val literals = STR_CONCAT_REGEX.findAll(expr).map { it.groupValues[1] }.toList()
            if (literals.isEmpty()) continue
            val joined = buildString {
                for (part in expr.split('+')) {
                    val lit = STR_CONCAT_REGEX.find(part)?.groupValues?.getOrNull(1) ?: continue
                    val subIdx = SUBSTRING_CALL_REGEX.find(part)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    if (subIdx != null && subIdx in 0..lit.length) {
                        append(lit.substring(subIdx))
                    } else {
                        append(lit)
                    }
                }
            }
            val normalized = when {
                joined.startsWith("//") -> "https:$joined"
                joined.startsWith("/") -> "https://streamtape.com$joined"
                joined.startsWith("http") -> joined
                else -> "https://$joined"
            }
            if ("get_video?" in normalized && "id=" in normalized) {
                return normalized
            }
        }
        return null
    }
}

internal suspend fun emitParsedSources(
    sourceName: String,
    sources: List<HDFullParsedSource>,
    referer: String,
    headers: Map<String, String>,
    callback: (ExtractorLink) -> Unit,
) {
    for (src in sources) {
        if (src.isM3u8) {
            val generated = withTimeoutOrNull(5_000L) {
                runCatching {
                    M3u8Helper.generateM3u8(
                        source = sourceName,
                        streamUrl = src.url,
                        referer = referer,
                        headers = headers,
                        name = sourceName,
                    )
                }.getOrElse { emptyList() }
            }.orEmpty()
            if (generated.isNotEmpty()) {
                generated.forEach(callback)
            } else {
                callback(
                    newExtractorLink(sourceName, sourceName, src.url, ExtractorLinkType.M3U8) {
                        this.referer = referer
                        this.headers = headers
                        this.quality = getQualityFromName(src.label)
                    },
                )
            }
        } else {
            callback(
                newExtractorLink(sourceName, sourceName, src.url, ExtractorLinkType.VIDEO) {
                    this.referer = referer
                    this.headers = headers
                    this.quality = getQualityFromName(src.label)
                },
            )
        }
    }
}

open class HDFullPowVideoExtractor : ExtractorApi() {
    override var name = "PowVideo"
    override var mainUrl = "https://powwideo.org"
    override val requiresReferer = true

    protected open val actionReplacement = "/video-"

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        val getResp = runCatching {
            app.get(
                url,
                referer = referer ?: "${HDFullAuthHelper.DEFAULT_MAIN_URL}/",
                headers = mapOf("User-Agent" to HDFullAuthHelper.DEFAULT_USER_AGENT),
                timeout = 16L,
            )
        }.getOrNull() ?: return
        if (!getResp.isSuccessful || getResp.text.isBlank()) return

        val resolvedUrl = getResp.url.ifBlank { url }
        val baseHost = HDFullHostParsers.hostBaseUrl(resolvedUrl, mainUrl)
        val siteKey = HDFullHostParsers.extractRecaptchaSiteKey(getResp.text)
            ?: "6LfsXx4TAAAAAG7fRIpL2LpS_NLxj1HBlotEDhT7"
        val captchaToken = runCatching {
            getCaptchaToken(resolvedUrl, siteKey, "$baseHost/")
        }.getOrNull().orEmpty()

        val postUrl = HDFullHostParsers.resolvePowVideoPostUrl(resolvedUrl, actionReplacement)
        val headers = mapOf(
            "User-Agent" to HDFullAuthHelper.DEFAULT_USER_AGENT,
            "Referer" to resolvedUrl,
            "Origin" to baseHost,
        )
        val postResp = runCatching {
            app.post(
                postUrl,
                referer = resolvedUrl,
                headers = headers,
                data = mapOf("op" to "embed", "token" to captchaToken),
                timeout = 16L,
            )
        }.getOrNull()

        val candidateHtml = postResp?.text?.takeIf { it.isNotBlank() } ?: getResp.text
        val parsed = HDFullHostParsers.extractMediaSourcesFromScript(candidateHtml)
        if (parsed.isNotEmpty()) {
            emitParsedSources(name, parsed, "$baseHost/", headers, callback)
        }
    }
}

class HDFullPowVideoOrgExtractor : HDFullPowVideoExtractor() {
    override var name = "PowVideo"
    override var mainUrl = "https://powvideo.org"
}

class HDFullStreamplayExtractor : HDFullPowVideoExtractor() {
    override var name = "Streamplay"
    override var mainUrl = "https://streamplay.to"
    override val actionReplacement = "/player-"
}

open class HDFullVidmolyExtractor : ExtractorApi() {
    override var name = "Vidmoly"
    override var mainUrl = "https://vidmoly.biz"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        val fixedUrl = url.replace("/embed-", "/w/").let { candidate ->
            // Vidmoly serves /embed-CODE-WxH.html cleanly too; try original URL first
            url
        }
        val base = HDFullHostParsers.hostBaseUrl(fixedUrl, mainUrl)
        val headers = mapOf(
            "User-Agent" to HDFullAuthHelper.DEFAULT_USER_AGENT,
            "Referer" to (referer ?: "$base/"),
            "Sec-Fetch-Dest" to "iframe",
        )
        val resp = runCatching {
            app.get(fixedUrl, headers = headers, timeout = 15L)
        }.getOrNull() ?: return
        if (!resp.isSuccessful) return
        val parsed = HDFullHostParsers.extractMediaSourcesFromScript(resp.text)
        if (parsed.isNotEmpty()) {
            val streamHeaders = mapOf(
                "User-Agent" to HDFullAuthHelper.DEFAULT_USER_AGENT,
                "Referer" to "$base/",
                "Origin" to base,
            )
            emitParsedSources(name, parsed, "$base/", streamHeaders, callback)
        }
    }
}

class HDFullVidmolyMeExtractor : HDFullVidmolyExtractor() {
    override var mainUrl = "https://vidmoly.me"
}

class HDFullVidmolyToExtractor : HDFullVidmolyExtractor() {
    override var mainUrl = "https://vidmoly.to"
}

open class HDFullMixDropExtractor : ExtractorApi() {
    override var name = "MixDrop"
    override var mainUrl = "https://mixdrop.bz"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        val norm = url.replaceFirst("/f/", "/e/")
        val resp = runCatching {
            app.get(
                norm,
                referer = referer,
                headers = mapOf("User-Agent" to HDFullAuthHelper.DEFAULT_USER_AGENT),
                timeout = 15L,
            )
        }.getOrNull() ?: return
        if (!resp.isSuccessful) return
        val base = HDFullHostParsers.hostBaseUrl(resp.url, mainUrl)
        val streamUrl = HDFullHostParsers.extractMixDropStream(resp.text) ?: return
        callback(
            newExtractorLink(name, name, streamUrl, ExtractorLinkType.VIDEO) {
                this.referer = "$base/"
                this.headers = mapOf("Referer" to "$base/")
            },
        )
    }
}

class HDFullMixDropCoExtractor : HDFullMixDropExtractor() {
    override var mainUrl = "https://mixdrop.co"
}

class HDFullMixDropAgExtractor : HDFullMixDropExtractor() {
    override var mainUrl = "https://mixdrop.ag"
}

open class HDFullStreamTapeExtractor : ExtractorApi() {
    override var name = "StreamTape"
    override var mainUrl = "https://streamtape.com"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        val resp = runCatching {
            app.get(
                url,
                referer = referer,
                headers = mapOf("User-Agent" to HDFullAuthHelper.DEFAULT_USER_AGENT),
                timeout = 15L,
            )
        }.getOrNull() ?: return
        if (!resp.isSuccessful) return
        val base = HDFullHostParsers.hostBaseUrl(resp.url, mainUrl)
        val streamUrl = HDFullHostParsers.extractStreamTapeUrl(resp.text) ?: return
        callback(
            newExtractorLink(name, name, streamUrl, INFER_TYPE) {
                this.referer = "$base/"
                this.headers = mapOf("Referer" to "$base/", "User-Agent" to HDFullAuthHelper.DEFAULT_USER_AGENT)
            },
        )
    }
}

class HDFullStreamTapeToExtractor : HDFullStreamTapeExtractor() {
    override var mainUrl = "https://streamtape.to"
}

open class HDFullGenericUnpackedExtractor(
    override var name: String,
    override var mainUrl: String,
) : ExtractorApi() {
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        val base = HDFullHostParsers.hostBaseUrl(url, mainUrl)
        val resp = runCatching {
            app.get(
                url,
                referer = referer,
                headers = mapOf("User-Agent" to HDFullAuthHelper.DEFAULT_USER_AGENT),
                timeout = 15L,
            )
        }.getOrNull() ?: return
        if (!resp.isSuccessful) return
        val sources = HDFullHostParsers.extractMediaSourcesFromScript(resp.text)
        if (sources.isNotEmpty()) {
            val streamHeaders = mapOf("Referer" to "$base/", "User-Agent" to HDFullAuthHelper.DEFAULT_USER_AGENT)
            emitParsedSources(name, sources, "$base/", streamHeaders, callback)
        }
    }
}

internal object HDFullExtractorDispatcher {
    private val powVideo = HDFullPowVideoExtractor()
    private val streamplayCustom = HDFullStreamplayExtractor()
    private val streamplayUpstream by lazy { Streamplay() }
    private val vidmolyCustom = HDFullVidmolyExtractor()
    private val vidmolyUpstream by lazy { Vidmoly() }
    private val mixDrop = HDFullMixDropExtractor()
    private val streamTape = HDFullStreamTapeExtractor()
    private val vidozaUpstream by lazy { Vidoza() }
    private val gamoUpstream by lazy { GamoVideo() }
    private val upstreamExtractor by lazy { UpstreamExtractor() }
    private val vidozaFallback = HDFullGenericUnpackedExtractor("Vidoza", "https://vidoza.net")
    private val gamoFallback = HDFullGenericUnpackedExtractor("GamoVideo", "https://gamovideo.com")
    private val upstreamFallback = HDFullGenericUnpackedExtractor("Upstream", "https://upstream.to")
    private val cloudvideoFallback = HDFullGenericUnpackedExtractor("Cloudvideo", "https://cloudvideo.tv")

    suspend fun extractMirror(
        mirror: HDFullPlayableMirror,
        pageReferer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        val host = runCatching { URI(mirror.embedUrl).host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.") }
            .getOrDefault("")
        if (host.isEmpty()) return

        val collected = Collections.synchronizedList(mutableListOf<ExtractorLink>())
        withTimeoutOrNull(18_000L) {
            try {
                when {
                    "powwideo" in host || "powvideo" in host -> {
                        powVideo.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                    }
                    "streamplay" in host -> {
                        streamplayUpstream.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        if (collected.isEmpty()) {
                            streamplayCustom.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        }
                    }
                    "vidmoly" in host -> {
                        vidmolyCustom.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        if (collected.isEmpty()) {
                            vidmolyUpstream.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        }
                    }
                    "mixdrop" in host || "mxdrop" in host -> {
                        mixDrop.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                    }
                    "streamtape" in host -> {
                        streamTape.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                    }
                    "vidoza" in host || "videzz" in host -> {
                        vidozaUpstream.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        if (collected.isEmpty()) {
                            vidozaFallback.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        }
                    }
                    "gamovideo" in host -> {
                        gamoUpstream.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        if (collected.isEmpty()) {
                            gamoFallback.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        }
                    }
                    "upstream" in host -> {
                        upstreamExtractor.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        if (collected.isEmpty()) {
                            upstreamFallback.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        }
                    }
                    "cloudvideo" in host -> {
                        cloudvideoFallback.getUrl(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        if (collected.isEmpty()) {
                            loadExtractor(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        }
                    }
                    else -> {
                        loadExtractor(mirror.embedUrl, pageReferer, subtitleCallback) { collected.add(it) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Skip failing host mirror
            }
        }

        val badge = HDFullMarkup.displayLangBadge(mirror.langCode)
        val qSuffix = mirror.quality.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        val snapshot = synchronized(collected) { collected.toList() }
        for (link in snapshot) {
            val baseSource = link.source.ifBlank { mirror.serverName }
            val baseName = link.name.ifBlank { baseSource }
            val taggedName = if (baseName.contains("[$badge]", ignoreCase = true)) {
                baseName
            } else {
                "$baseName [$badge]$qSuffix"
            }
            callback(
                newExtractorLink(
                    source = baseSource,
                    name = taggedName,
                    url = link.url,
                    type = link.type,
                ) {
                    this.referer = link.referer
                    this.quality = link.quality
                    this.headers = link.headers
                    this.extractorData = link.extractorData
                },
            )
        }
    }
}
