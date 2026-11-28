package com.menorah.cinehdplus

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.extractors.ByseSX
import com.lagradost.cloudstream3.extractors.FilemoonV2
import com.lagradost.cloudstream3.extractors.Streamplay
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.INFER_TYPE
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.Jsoup
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale

internal object CineHDPlusCrypto {
    private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val B64_DECODE = IntArray(256) { -1 }.apply {
        for (i in B64_ALPHABET.indices) this[B64_ALPHABET[i].code] = i
        this['-'.code] = 62
        this['_'.code] = 63
    }

    val JSON = ObjectMapper()

    fun decodeBase64(input: String): ByteArray {
        val cleaned = input.trim().replace("\r", "").replace("\n", "").replace(" ", "").trimEnd('=')
        if (cleaned.isEmpty()) return ByteArray(0)
        val out = ByteArray((cleaned.length * 3) / 4)
        var outIdx = 0
        var buf = 0
        var bits = 0
        for (ch in cleaned) {
            val v = if (ch.code < 256) B64_DECODE[ch.code] else -1
            if (v < 0) continue
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                if (outIdx < out.size) {
                    out[outIdx++] = ((buf shr bits) and 0xFF).toByte()
                }
            }
        }
        return if (outIdx == out.size) out else out.copyOf(outIdx)
    }

    fun encodeBase64(data: ByteArray): String {
        val sb = StringBuilder(((data.size + 2) / 3) * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val hasB1 = i + 1 < data.size
            val hasB2 = i + 2 < data.size
            val b1 = if (hasB1) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) data[i + 2].toInt() and 0xFF else 0
            sb.append(B64_ALPHABET[(b0 shr 2) and 0x3F])
            sb.append(B64_ALPHABET[((b0 shl 4) or (b1 shr 4)) and 0x3F])
            sb.append(if (hasB1) B64_ALPHABET[((b1 shl 2) or (b2 shr 6)) and 0x3F] else '=')
            sb.append(if (hasB2) B64_ALPHABET[b2 and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    fun rot13(input: String): String = buildString(input.length) {
        for (c in input) {
            when (c) {
                in 'a'..'z' -> append('a' + (c - 'a' + 13) % 26)
                in 'A'..'Z' -> append('A' + (c - 'A' + 13) % 26)
                else -> append(c)
            }
        }
    }

    fun decodeVidPayload(rawVid: String): String? {
        val clean = rawVid.trim()
        if (clean.isEmpty()) return null
        val decodedB64 = runCatching {
            String(decodeBase64(clean), StandardCharsets.UTF_8)
        }.getOrNull() ?: return null
        val url = rot13(decodedB64).trim()
        return url.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
    }
}

internal object CineHDJsUnpacker {
    private val PACKER_START_REGEX =
        Regex("""eval\s*\(\s*function\s*\(\s*p\s*,\s*a\s*,\s*c\s*,\s*k\s*,\s*e\s*,\s*[rd]\s*\)""")
    private val PARAMS_REGEX =
        Regex("""\}\s*\(\s*(['"])([\s\S]*?)\1\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*(['"])([\s\S]*?)\5\s*\.\s*split\s*\(\s*(['"])\|?\7\s*\)""")
    private val WORD_REGEX = Regex("""\b\w+\b""")

    fun unpackAll(source: String): String {
        if (!source.contains("eval(function(p,a,c,k,e,")) return source
        val results = mutableListOf<String>()
        var searchFrom = 0
        while (searchFrom < source.length) {
            val start = PACKER_START_REGEX.find(source, searchFrom) ?: break
            val tail = source.substring(start.range.first)
            val m = PARAMS_REGEX.find(tail)
            if (m != null) {
                val payload = m.groupValues[2]
                    .replace("\\'", "'")
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
                val radix = m.groupValues[3].toIntOrNull() ?: 36
                val count = m.groupValues[4].toIntOrNull() ?: 0
                val symtab = m.groupValues[6].split("|")
                val unpacked = decodePacker(payload, radix, count, symtab)
                if (unpacked.isNotBlank()) results.add(unpacked)
                searchFrom = start.range.first + m.range.last + 1
            } else {
                searchFrom = start.range.last + 1
            }
        }
        return if (results.isEmpty()) source else results.joinToString("\n")
    }

    private fun decodePacker(payload: String, radix: Int, count: Int, symtab: List<String>): String {
        val lookup = HashMap<String, String>(count + 8)
        for (i in 0 until minOf(count, symtab.size)) {
            val token = encodeBaseN(i, radix)
            lookup[token] = symtab[i].ifEmpty { token }
        }
        return WORD_REGEX.replace(payload) { match -> lookup[match.value] ?: match.value }
    }

    private fun encodeBaseN(num: Int, radix: Int): String {
        if (num == 0) return "0"
        val digits = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        var n = num
        val sb = StringBuilder()
        while (n > 0) {
            sb.append(digits[n % radix])
            n /= radix
        }
        return sb.reverse().toString()
    }
}

internal object CineHDHostParsers {
    private val VOE_REDIRECT_PATTERNS = listOf(
        Regex("""window\.location\.href\s*=\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE),
        Regex("""window\.location\.replace\s*\(\s*['"]([^'"]+)['"]\s*\)""", RegexOption.IGNORE_CASE),
        Regex("""<meta[^>]+http-equiv=["']refresh["'][^>]+content=["'][^"']*url=([^"';\s>]+)["']""", RegexOption.IGNORE_CASE),
    )
    private val VOE_JSON_ARRAY_SCRIPT_REGEX = Regex(
        """<script[^>]+type=["']application/json["'][^>]*>\s*\[\s*"([^"]+)"\s*\]\s*</script>""",
        RegexOption.IGNORE_CASE,
    )
    private val VOE_ALTCHA_WIDGET_REGEX = Regex(
        """<altcha-widget[^>]+challengeurl=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val VOE_REPL_TOKENS = listOf("@$", "^^", "~@", "%?", "*~", "!!", "#&")

    private val MIXDROP_WURL_REGEX = Regex("""(?:MDCore\.)?wurl\s*=\s*["']([^"']+)["']""")
    private val FILE_URL_REGEX = Regex("""(?:file|source)\s*:\s*["'](https?://[^"']+\.(?:m3u8|mp4)[^"']*)["']""", RegexOption.IGNORE_CASE)

    private val STREAMTAPE_BOTLINK_ASSIGN_REGEX = Regex(
        """getElementById\(\s*['"](?:ro)?botlink['"]\s*\)\.innerHTML\s*=\s*([^;\n]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val SUBSTRING_CALL_REGEX = Regex("""\.\s*substring\s*\(\s*(\d+)(?:\s*,\s*(\d+))?\s*\)""")

    fun hostBaseUrl(url: String, fallback: String): String {
        val uri = runCatching { URI(url) }.getOrNull() ?: return fallback.trimEnd('/')
        val host = uri.host ?: return fallback.trimEnd('/')
        val scheme = uri.scheme?.takeIf { it.isNotBlank() } ?: "https"
        return "$scheme://$host"
    }

    fun findVoeRedirectUrl(html: String): String? {
        for (rx in VOE_REDIRECT_PATTERNS) {
            val u = rx.find(html)?.groupValues?.getOrNull(1)?.trim()
            if (!u.isNullOrBlank() && u.startsWith("http", ignoreCase = true)) return u
        }
        return null
    }

    fun findAltchaChallengeUrl(html: String): String? =
        VOE_ALTCHA_WIDGET_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()?.ifBlank { null }

    fun solveAltchaPayload(challengeJson: String): String? {
        val node = runCatching { CineHDPlusCrypto.JSON.readTree(challengeJson) }.getOrNull() ?: return null
        val algorithm = node.path("algorithm").asText("SHA-256")
        if (!algorithm.equals("SHA-256", ignoreCase = true)) return null
        val challenge = node.path("challenge").asText("")
        val salt = node.path("salt").asText("")
        val maxNumber = node.path("maxnumber").asLong(100_000L).coerceAtMost(2_000_000L)
        val signature = node.path("signature").asText("")
        if (challenge.isBlank() || salt.isBlank() || signature.isBlank()) return null

        val md = MessageDigest.getInstance("SHA-256")
        var found: Long? = null
        for (n in 0..maxNumber) {
            val digest = md.digest("$salt$n".toByteArray(StandardCharsets.UTF_8))
            if (digest.joinToString("") { "%02x".format(it) } == challenge) {
                found = n
                break
            }
        }
        val number = found ?: return null
        val payloadMap = mapOf(
            "algorithm" to algorithm,
            "challenge" to challenge,
            "number" to number,
            "salt" to salt,
            "signature" to signature,
        )
        return CineHDPlusCrypto.encodeBase64(CineHDPlusCrypto.JSON.writeValueAsBytes(payloadMap))
    }

    fun decryptVoeF7Payload(encoded: String): JsonNode? {
        return runCatching {
            var step = CineHDPlusCrypto.rot13(encoded)
            for (tok in VOE_REPL_TOKENS) {
                step = step.replace(tok, "_")
            }
            step = step.replace("_", "")
            val b1 = String(CineHDPlusCrypto.decodeBase64(step), StandardCharsets.UTF_8)
            val shifted = buildString(b1.length) {
                for (ch in b1) append((ch.code - 3).toChar())
            }
            val b2 = String(CineHDPlusCrypto.decodeBase64(shifted.reversed()), StandardCharsets.UTF_8)
            CineHDPlusCrypto.JSON.readTree(b2)
        }.getOrNull()
    }

    fun extractVoePayloadFromHtml(html: String): JsonNode? {
        val raw = VOE_JSON_ARRAY_SCRIPT_REGEX.find(html)?.groupValues?.getOrNull(1) ?: return null
        return decryptVoeF7Payload(raw)
    }

    fun extractMixDropStream(html: String): String? {
        val rawMatch = MIXDROP_WURL_REGEX.find(html)?.groupValues?.getOrNull(1)
        if (!rawMatch.isNullOrBlank()) return normalizeProtocolRelative(rawMatch)

        val unpacked = CineHDJsUnpacker.unpackAll(html)
        val unpackedMatch = MIXDROP_WURL_REGEX.find(unpacked)?.groupValues?.getOrNull(1)
            ?: FILE_URL_REGEX.find(unpacked)?.groupValues?.getOrNull(1)
        return unpackedMatch?.let(::normalizeProtocolRelative)
    }

    fun extractStreamTapeUrl(html: String): String? {
        for (match in STREAMTAPE_BOTLINK_ASSIGN_REGEX.findAll(html)) {
            val expr = match.groupValues[1].trim()
            val evaluated = evaluateJsConcatSubstrings(expr) ?: continue
            val normalized = normalizeProtocolRelative(evaluated)
            if (normalized.contains("get_video", ignoreCase = true) || normalized.startsWith("http", ignoreCase = true)) {
                return if ("stream=1" in normalized) normalized else "$normalized&stream=1"
            }
        }
        return null
    }

    internal fun evaluateJsConcatSubstrings(expr: String): String? {
        val parts = splitTopLevelPlus(expr)
        if (parts.isEmpty()) return null
        val sb = StringBuilder()
        for (part in parts) {
            val term = part.trim()
            val quoteStart = term.indexOfFirst { it == '\'' || it == '"' }
            if (quoteStart < 0) return null
            val q = term[quoteStart]
            val quoteEnd = term.indexOf(q, quoteStart + 1)
            if (quoteEnd < 0) return null
            var value = term.substring(quoteStart + 1, quoteEnd)
            val tail = term.substring(quoteEnd + 1)
            for (subCall in SUBSTRING_CALL_REGEX.findAll(tail)) {
                val startIdx = subCall.groupValues[1].toIntOrNull() ?: return null
                val endIdx = subCall.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull()
                if (startIdx < 0 || startIdx > value.length) return null
                value = if (endIdx != null) {
                    val safeEnd = endIdx.coerceIn(startIdx, value.length)
                    value.substring(startIdx, safeEnd)
                } else {
                    value.substring(startIdx)
                }
            }
            sb.append(value)
        }
        return sb.toString().takeIf { it.isNotBlank() }
    }

    private fun splitTopLevelPlus(expr: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuote: Char? = null
        var parenDepth = 0
        var i = 0
        while (i < expr.length) {
            val ch = expr[i]
            if (inQuote != null) {
                cur.append(ch)
                if (ch == '\\' && i + 1 < expr.length) {
                    cur.append(expr[++i])
                } else if (ch == inQuote) {
                    inQuote = null
                }
            } else {
                when (ch) {
                    '\'', '"' -> {
                        inQuote = ch
                        cur.append(ch)
                    }
                    '(' -> {
                        parenDepth++
                        cur.append(ch)
                    }
                    ')' -> {
                        if (parenDepth > 0) parenDepth--
                        cur.append(ch)
                    }
                    '+' -> {
                        if (parenDepth == 0) {
                            out.add(cur.toString())
                            cur.clear()
                        } else {
                            cur.append(ch)
                        }
                    }
                    else -> cur.append(ch)
                }
            }
            i++
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }

    fun normalizeProtocolRelative(url: String): String {
        val trimmed = url.trim()
        return when {
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> trimmed
        }
    }

    fun normalizeLangTag(rawLang: String): String {
        val lower = rawLang.trim().lowercase(Locale.ROOT)
        return when {
            lower.contains("lat") || lower == "es-mx" || lower == "mx" -> "LAT"
            lower.contains("cas") || lower == "es" || lower.contains("esp") -> "CAS"
            lower.contains("sub") || lower.contains("ing") || lower == "en" || lower.contains("vose") -> "SUB"
            lower.contains("jap") || lower == "jp" -> "JAP"
            rawLang.isNotBlank() -> rawLang.trim().uppercase(Locale.ROOT)
            else -> "LAT"
        }
    }

    fun normalizeServerDisplayName(domain: String, url: String = ""): String {
        val target = domain.ifBlank { runCatching { URI(url).host.orEmpty() }.getOrDefault("") }
            .lowercase(Locale.ROOT)
            .removePrefix("www.")
        return when {
            "voe" in target || "avoid" in target -> "Voe"
            "mixdrop" in target || "mxdrop" in target || "m1xdrop" in target -> "MixDrop"
            "streamplay" in target || "straemplay" in target -> "Streamplay"
            "streamtape" in target -> "StreamTape"
            "filemoon" in target || "byse" in target -> "Filemoon"
            "dood" in target || "playmogo" in target -> "DoodStream"
            "streamlare" in target -> "Streamlare"
            "upstream" in target -> "Upstream"
            "streamhub" in target -> "StreamHub"
            "waaw" in target || "netu" in target || "hqq" in target -> "Waaw"
            "fembed" in target -> "Fembed"
            "ok.ru" in target -> "OK.ru"
            "veev" in target -> "Veev"
            "sbsonic" in target -> "SbSonic"
            target.isNotBlank() -> target.substringBefore('.').replaceFirstChar { it.uppercase() }
            else -> "Servidor"
        }
    }
}

internal object CineHDIntermediaryResolver {
    private val FORM_ACTION_REGEX = Regex("""<form[^>]+action=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val HIDDEN_INPUT_REGEX = Regex("""<input\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val ATTR_NAME_REGEX = Regex("""\bname=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val ATTR_VALUE_REGEX = Regex("""\bvalue=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val GOTO_LINK_REGEX = Regex("""href=["']([^"']*goto\.php[^"']*)["']""", RegexOption.IGNORE_CASE)
    private val META_REFRESH_REGEX = Regex("""content=["'][^"']*url=([^"';\s]+)["']""", RegexOption.IGNORE_CASE)

    suspend fun resolveToHostUrl(playerOrGotoUrl: String, pageReferer: String): String? {
        val cleanStart = CineHDPlusMarkup.resolveUrl(CineHDPlusMarkup.API_URL, playerOrGotoUrl) ?: return null
        if (!CineHDPlusMarkup.siteHostAllowed(cleanStart)) return cleanStart

        val headers = mapOf(
            "User-Agent" to CineHDPlusMarkup.DEFAULT_USER_AGENT,
            "Accept-Language" to "es-419,es;q=0.9,en;q=0.8",
        )
        val cookies = Collections.synchronizedMap(LinkedHashMap<String, String>())

        var currentUrl = if (cleanStart.contains("/ir/player.php", ignoreCase = true)) {
            cleanStart.replace("/ir/player.php", "/ir/goto.php", ignoreCase = true)
        } else {
            cleanStart
        }
        var referer = pageReferer

        // Fetch initial page (goto.php; fallback to player.php if goto.php fails)
        var resp = runCatching {
            app.get(currentUrl, referer = referer, headers = headers, cookies = cookies, allowRedirects = false, timeout = 12L)
        }.getOrNull()
        if (resp == null || !resp.isSuccessful && resp.code !in 300..399) {
            if (currentUrl != cleanStart) {
                currentUrl = cleanStart
                resp = runCatching {
                    app.get(cleanStart, referer = pageReferer, headers = headers, cookies = cookies, allowRedirects = false, timeout = 12L)
                }.getOrNull()
            }
        }
        if (resp == null) return null
        cookies.putAll(resp.cookies)

        repeat(8) {
            val r = resp ?: return null
            if (r.code in 300..399) {
                val loc = r.headers["Location"] ?: r.headers["location"] ?: return null
                val nextUrl = CineHDPlusMarkup.resolveUrl(currentUrl, loc) ?: return null
                if (!CineHDPlusMarkup.siteHostAllowed(nextUrl)) return nextUrl
                referer = currentUrl
                currentUrl = nextUrl
                resp = runCatching {
                    app.get(nextUrl, referer = referer, headers = headers, cookies = cookies, allowRedirects = false, timeout = 12L)
                }.getOrNull()
                resp?.cookies?.let(cookies::putAll)
                return@repeat
            }

            val body = r.text
            val inputs = parseHiddenInputs(body)
            val vidValue = inputs["vid"]
            if (!vidValue.isNullOrBlank()) {
                CineHDPlusCrypto.decodeVidPayload(vidValue)?.let { return it }
            }

            val formAction = FORM_ACTION_REGEX.find(body)?.groupValues?.getOrNull(1)
            if (!formAction.isNullOrBlank()) {
                val actionUrl = CineHDPlusMarkup.resolveUrl(currentUrl, formAction) ?: return null
                if (!CineHDPlusMarkup.siteHostAllowed(actionUrl)) return actionUrl
                val postHeaders = headers + ("Origin" to CineHDPlusMarkup.API_URL)
                referer = currentUrl
                currentUrl = actionUrl
                resp = runCatching {
                    app.post(
                        actionUrl,
                        data = inputs,
                        referer = referer,
                        headers = postHeaders,
                        cookies = cookies,
                        allowRedirects = false,
                        timeout = 12L,
                    )
                }.getOrNull()
                resp?.cookies?.let(cookies::putAll)
                return@repeat
            }

            val gotoHref = GOTO_LINK_REGEX.find(body)?.groupValues?.getOrNull(1)
            val metaHref = META_REFRESH_REGEX.find(body)?.groupValues?.getOrNull(1)
            val nextHref = gotoHref ?: metaHref
            if (!nextHref.isNullOrBlank()) {
                val nextUrl = CineHDPlusMarkup.resolveUrl(currentUrl, nextHref) ?: return null
                if (!CineHDPlusMarkup.siteHostAllowed(nextUrl)) return nextUrl
                referer = currentUrl
                currentUrl = nextUrl
                resp = runCatching {
                    app.get(nextUrl, referer = referer, headers = headers, cookies = cookies, allowRedirects = false, timeout = 12L)
                }.getOrNull()
                resp?.cookies?.let(cookies::putAll)
                return@repeat
            }

            return null
        }

        return null
    }

    internal fun parseHiddenInputs(html: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (m in HIDDEN_INPUT_REGEX.findAll(html)) {
            val tag = m.value
            val name = ATTR_NAME_REGEX.find(tag)?.groupValues?.getOrNull(1)?.trim() ?: continue
            val value = ATTR_VALUE_REGEX.find(tag)?.groupValues?.getOrNull(1) ?: ""
            out[name] = value
        }
        return out
    }
}

open class CineHDVoeExtractor : ExtractorApi() {
    override var name = "Voe"
    override var mainUrl = "https://voe.sx"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        val baseHeaders = mapOf("User-Agent" to CineHDPlusMarkup.DEFAULT_USER_AGENT)
        var currentUrl = CineHDPlusMarkup.stripFragment(url)
        var html = ""
        var resolvedBase = CineHDHostParsers.hostBaseUrl(currentUrl, mainUrl)

        repeat(4) {
            val resp = runCatching {
                app.get(currentUrl, referer = referer ?: "$resolvedBase/", headers = baseHeaders, timeout = 15L)
            }.getOrNull() ?: return@repeat
            if (!resp.isSuccessful) return@repeat
            currentUrl = resp.url
            resolvedBase = CineHDHostParsers.hostBaseUrl(currentUrl, mainUrl)
            html = resp.text

            val altchaUrl = CineHDHostParsers.findAltchaChallengeUrl(html)
            if (altchaUrl != null) {
                val absAltcha = CineHDPlusMarkup.resolveUrl(resolvedBase, altchaUrl) ?: altchaUrl
                val chJson = runCatching {
                    app.get(absAltcha, referer = currentUrl, headers = baseHeaders, timeout = 10L).text
                }.getOrNull()
                val solved = chJson?.let(CineHDHostParsers::solveAltchaPayload)
                if (solved != null) {
                    val verifyResp = runCatching {
                        app.post(
                            currentUrl,
                            data = mapOf("altcha" to solved),
                            headers = baseHeaders + ("Referer" to currentUrl),
                            timeout = 12L,
                        )
                    }.getOrNull()
                    if (verifyResp != null && verifyResp.isSuccessful) {
                        html = verifyResp.text
                    }
                }
            }

            val nextRedirect = CineHDHostParsers.findVoeRedirectUrl(html)
            if (!nextRedirect.isNullOrBlank() && nextRedirect != currentUrl) {
                currentUrl = CineHDPlusMarkup.resolveUrl(resolvedBase, nextRedirect) ?: nextRedirect
            } else {
                return@repeat
            }
        }

        if (html.isBlank()) return
        val streamHeaders = mapOf(
            "Referer" to "$resolvedBase/",
            "Origin" to resolvedBase,
            "User-Agent" to CineHDPlusMarkup.DEFAULT_USER_AGENT,
        )
        val node = CineHDHostParsers.extractVoePayloadFromHtml(html)
        if (node != null) {
            for (cap in node.path("captions")) {
                val capUrl = cap.path("file").asText("").trim()
                val label = cap.path("label").asText("Español").trim()
                if (capUrl.startsWith("http")) {
                    subtitleCallback(newSubtitleFile(lang = label, url = capUrl))
                }
            }
            val hls = node.path("source").asText("").trim()
            if (hls.startsWith("http")) {
                emitHls(name, name, hls, "$resolvedBase/", streamHeaders, callback)
            }
            val mp4 = node.path("direct_access_url").asText("").trim()
            if (mp4.startsWith("http") && mp4 != hls) {
                callback(
                    newExtractorLink(name, "$name MP4", mp4, ExtractorLinkType.VIDEO) {
                        this.referer = "$resolvedBase/"
                        this.headers = streamHeaders
                    },
                )
            }
            if (hls.startsWith("http") || mp4.startsWith("http")) return
        }

        val directHls = Regex("""['"]hls['"]\s*:\s*['"](https?://[^'"]+)['"]""").find(html)?.groupValues?.getOrNull(1)
        if (!directHls.isNullOrBlank()) {
            emitHls(name, name, directHls, "$resolvedBase/", streamHeaders, callback)
            return
        }
        val directMp4 = Regex("""['"]mp4['"]\s*:\s*['"](https?://[^'"]+)['"]""").find(html)?.groupValues?.getOrNull(1)
        if (!directMp4.isNullOrBlank()) {
            callback(newExtractorLink(name, name, directMp4, ExtractorLinkType.VIDEO) { this.referer = "$resolvedBase/" })
        }
    }

    private suspend fun emitHls(
        sourceName: String,
        displayName: String,
        masterUrl: String,
        referer: String,
        headers: Map<String, String>,
        callback: (ExtractorLink) -> Unit,
    ) {
        val generated = withTimeoutOrNull(4_500L) {
            runCatching {
                M3u8Helper.generateM3u8(
                    source = sourceName,
                    streamUrl = masterUrl,
                    referer = referer,
                    headers = headers,
                    name = displayName,
                )
            }.getOrElse { emptyList() }
        }.orEmpty()
        if (generated.isNotEmpty()) {
            generated.forEach(callback)
        } else {
            callback(
                newExtractorLink(sourceName, displayName, masterUrl, ExtractorLinkType.M3U8) {
                    this.referer = referer
                    this.headers = headers
                    this.quality = Qualities.Unknown.value
                },
            )
        }
    }
}

class CineHDVoeCaseySeeExtractor : CineHDVoeExtractor() {
    override var mainUrl = "https://caseyseemavoid.com"
}

open class CineHDMixDropExtractor : ExtractorApi() {
    override var name = "MixDrop"
    override var mainUrl = "https://mixdrop.top"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        val norm = CineHDPlusMarkup.stripFragment(url).replaceFirst("/f/", "/e/")
        val resp = runCatching {
            app.get(norm, referer = referer, headers = mapOf("User-Agent" to CineHDPlusMarkup.DEFAULT_USER_AGENT), timeout = 15L)
        }.getOrNull() ?: return
        if (!resp.isSuccessful) return
        val finalBase = CineHDHostParsers.hostBaseUrl(resp.url, mainUrl)
        val streamUrl = CineHDHostParsers.extractMixDropStream(resp.text) ?: return
        callback(
            newExtractorLink(name, name, streamUrl, ExtractorLinkType.VIDEO) {
                this.referer = "$finalBase/"
                this.headers = mapOf("Referer" to "$finalBase/")
            },
        )
    }
}

class CineHDMixDropClickExtractor : CineHDMixDropExtractor() {
    override var mainUrl = "https://mxdrop.click"
}

class CineHDMixDropToExtractor : CineHDMixDropExtractor() {
    override var mainUrl = "https://mxdrop.to"
}

open class CineHDStreamTapeExtractor : ExtractorApi() {
    override var name = "StreamTape"
    override var mainUrl = "https://streamtape.to"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        val cleanUrl = CineHDPlusMarkup.stripFragment(url)
        val resp = runCatching {
            app.get(cleanUrl, referer = referer, headers = mapOf("User-Agent" to CineHDPlusMarkup.DEFAULT_USER_AGENT), timeout = 15L)
        }.getOrNull() ?: return
        if (!resp.isSuccessful) return
        val base = CineHDHostParsers.hostBaseUrl(resp.url, mainUrl)
        val streamUrl = CineHDHostParsers.extractStreamTapeUrl(resp.text) ?: return
        callback(
            newExtractorLink(name, name, streamUrl, INFER_TYPE) {
                this.referer = "$base/"
                this.headers = mapOf("Referer" to "$base/", "User-Agent" to CineHDPlusMarkup.DEFAULT_USER_AGENT)
            },
        )
    }
}

class CineHDStreamTapeComExtractor : CineHDStreamTapeExtractor() {
    override var mainUrl = "https://streamtape.com"
}

internal object CineHDExtractorDispatcher {
    private val voeExtractor = CineHDVoeExtractor()
    private val mixDropExtractor = CineHDMixDropExtractor()
    private val streamTapeExtractor = CineHDStreamTapeExtractor()
    private val streamplayExtractor by lazy { Streamplay() }
    private val byseSxExtractor by lazy { ByseSX() }
    private val filemoonExtractor by lazy { FilemoonV2() }

    private val skippedHosts = setOf("mega.nz", "1fichier.com", "1cloudfile.com")

    suspend fun resolveAndExtract(
        tab: CineHDServerTab,
        pageReferer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        val hostUrl = CineHDIntermediaryResolver.resolveToHostUrl(tab.url, pageReferer) ?: return
        val host = runCatching { URI(hostUrl).host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.") }.getOrDefault("")
        if (host.isEmpty() || host in skippedHosts) return

        val langTag = CineHDHostParsers.normalizeLangTag(tab.lang)
        val serverDisplay = CineHDHostParsers.normalizeServerDisplayName(tab.domain, hostUrl)

        val collected = Collections.synchronizedList(mutableListOf<ExtractorLink>())
        withTimeoutOrNull(18_000L) {
            try {
                when {
                    host.startsWith("voe.") || "avoid" in host -> {
                        voeExtractor.getUrl(hostUrl, pageReferer, subtitleCallback) { collected.add(it) }
                    }
                    "mixdrop" in host || "mxdrop" in host || "m1xdrop" in host -> {
                        mixDropExtractor.getUrl(hostUrl, pageReferer, subtitleCallback) { collected.add(it) }
                    }
                    "streamtape" in host -> {
                        streamTapeExtractor.getUrl(hostUrl, pageReferer, subtitleCallback) { collected.add(it) }
                    }
                    "streamplay" in host || "straemplay" in host -> {
                        streamplayExtractor.getUrl(hostUrl, pageReferer, subtitleCallback) { collected.add(it) }
                    }
                    "filemoon" in host || host.startsWith("byse") -> {
                        byseSxExtractor.getUrl(hostUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        if (collected.isEmpty()) {
                            filemoonExtractor.getUrl(hostUrl, pageReferer, subtitleCallback) { collected.add(it) }
                        }
                    }
                    else -> {
                        loadExtractor(hostUrl, pageReferer, subtitleCallback) { collected.add(it) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Skip failing host mirror
            }
        }

        val snapshot = synchronized(collected) { collected.toList() }
        for (link in snapshot) {
            callback(labelLink(link, serverDisplay, langTag, tab.quality))
        }
    }

    private suspend fun labelLink(
        link: ExtractorLink,
        fallbackServer: String,
        langTag: String,
        qualityTag: String?,
    ): ExtractorLink {
        val baseSource = link.source.ifBlank { fallbackServer }
        val baseName = link.name.ifBlank { baseSource }
        val qSuffix = qualityTag?.takeIf { it.isNotBlank() && !baseName.contains(it, ignoreCase = true) }?.let { " · $it" }.orEmpty()
        val taggedName = if (baseName.contains("[$langTag]", ignoreCase = true)) baseName else "$baseName [$langTag]$qSuffix"
        return newExtractorLink(
            source = baseSource,
            name = taggedName,
            url = link.url,
            type = link.type,
        ) {
            this.referer = link.referer
            this.quality = link.quality
            this.headers = link.headers
            this.extractorData = link.extractorData
        }
    }
}
