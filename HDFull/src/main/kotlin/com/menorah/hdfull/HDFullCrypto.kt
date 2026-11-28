package com.menorah.hdfull

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

internal data class HDFullRawLink(
    val id: String,
    val providerId: String,
    val code: String,
    val lang: String,
    val quality: String,
)

internal enum class HDFullProviderKind {
    STREAM,
    DOWNLOAD,
}

internal data class HDFullProviderSpec(
    val id: String,
    val name: String,
    val kind: HDFullProviderKind,
    val domain: String,
)

internal object HDFullCrypto {
    private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val B64_DECODE = IntArray(256) { -1 }.apply {
        for (i in B64_ALPHABET.indices) this[B64_ALPHABET[i].code] = i
        this['-'.code] = 62
        this['_'.code] = 63
    }

    val JSON = ObjectMapper()

    private val AD_VAR_REGEX = Regex("""var\s+ad\s*=\s*['"]([A-Za-z0-9+/=_-]+)['"]\s*;?""")
    private val HAY_FUTBOL_REGEX = Regex("""var\s+hayFutbol\s*=\s*([^;\n]+)\s*;?""")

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

    /**
     * Exact equivalent of HDFull's JS `atob(ad).substrings(14)`:
     * `substrings(n)` calls `obfs(126 - n)`. For `n = 14`, shift is `112`:
     * each unsigned byte `b <= 126` transforms to `((b + 112) % 126).toChar()`,
     * bytes `> 126` remain unchanged.
     */
    fun applySubstringsCipher(decodedBytes: ByteArray, shiftParam: Int = 14): String {
        val offset = ((126 - shiftParam) % 126 + 126) % 126
        val sb = StringBuilder(decodedBytes.size)
        for (byte in decodedBytes) {
            val b = byte.toInt() and 0xFF
            val mapped = if (b <= 126) (b + offset) % 126 else b
            sb.append(mapped.toChar())
        }
        return sb.toString()
    }

    fun decryptAdPayload(adBase64: String): String {
        val raw = decodeBase64(adBase64)
        if (raw.isEmpty()) return ""
        return applySubstringsCipher(raw, 14)
    }

    fun decryptAdLinks(adBase64: String): List<HDFullRawLink> {
        val jsonText = decryptAdPayload(adBase64).trim()
        if (!jsonText.startsWith("[")) return emptyList()
        val root = runCatching { JSON.readTree(jsonText) }.getOrNull() ?: return emptyList()
        if (!root.isArray) return emptyList()
        val out = ArrayList<HDFullRawLink>(root.size())
        for (node in root) {
            parseRawLinkNode(node)?.let(out::add)
        }
        return out
    }

    private fun parseRawLinkNode(node: JsonNode): HDFullRawLink? {
        val id = node.path("id").asText("").trim()
        val provider = node.path("provider").asText("").trim()
        val code = node.path("code").asText("").trim()
        if (provider.isEmpty() || code.isEmpty()) return null
        val lang = node.path("lang").asText("").trim().uppercase()
        val quality = node.path("quality").asText("").trim().lowercase()
        return HDFullRawLink(
            id = id,
            providerId = provider,
            code = code,
            lang = lang,
            quality = quality,
        )
    }

    fun extractAdVar(html: String): String? =
        AD_VAR_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

    fun extractHayFutbol(html: String): Boolean {
        val raw = HAY_FUTBOL_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()?.lowercase()
            ?: return true
        return raw != "0" && raw != "false" && raw != "null"
    }
}

internal object HDFullProviders {
    private val specs: Map<String, HDFullProviderSpec> = mapOf(
        "1" to HDFullProviderSpec("1", "PowVideo", HDFullProviderKind.STREAM, "https://powvideo.org"),
        "2" to HDFullProviderSpec("2", "Streamplay", HDFullProviderKind.STREAM, "https://streamplay.to"),
        "4" to HDFullProviderSpec("4", "Upstream", HDFullProviderKind.STREAM, "https://upstream.to"),
        "5" to HDFullProviderSpec("5", "Cloudvideo", HDFullProviderKind.STREAM, "https://cloudvideo.tv"),
        "6" to HDFullProviderSpec("6", "StreamTape", HDFullProviderKind.STREAM, "https://streamtape.com"),
        "8" to HDFullProviderSpec("8", "FileFactory", HDFullProviderKind.DOWNLOAD, "https://www.filefactory.com"),
        "10" to HDFullProviderSpec("10", "Rapidgator", HDFullProviderKind.DOWNLOAD, "https://rapidgator.net"),
        "12" to HDFullProviderSpec("12", "GamoVideo", HDFullProviderKind.STREAM, "https://gamovideo.com"),
        "15" to HDFullProviderSpec("15", "MixDrop", HDFullProviderKind.STREAM, "https://mixdrop.bz"),
        "22" to HDFullProviderSpec("22", "MexaShare", HDFullProviderKind.DOWNLOAD, "https://mexa.sh"),
        "23" to HDFullProviderSpec("23", "1Fichier", HDFullProviderKind.DOWNLOAD, "https://1fichier.com"),
        "24" to HDFullProviderSpec("24", "Katfile", HDFullProviderKind.DOWNLOAD, "https://katfile.co"),
        "27" to HDFullProviderSpec("27", "Nitroflare", HDFullProviderKind.DOWNLOAD, "http://nitroflare.com"),
        "31" to HDFullProviderSpec("31", "Vidoza", HDFullProviderKind.STREAM, "https://vidoza.net"),
        "35" to HDFullProviderSpec("35", "Uptobox", HDFullProviderKind.DOWNLOAD, "https://uptobox.com"),
        "38" to HDFullProviderSpec("38", "ClicknUpload", HDFullProviderKind.DOWNLOAD, "https://clicknupload.cc"),
        "40" to HDFullProviderSpec("40", "Vidmoly", HDFullProviderKind.STREAM, "https://vidmoly.biz"),
        "45" to HDFullProviderSpec("45", "Waaw", HDFullProviderKind.STREAM, "https://hqq.tv"),
    )

    fun specFor(providerId: String): HDFullProviderSpec? = specs[providerId.trim()]

    fun isStreamProvider(providerId: String): Boolean =
        specFor(providerId)?.kind == HDFullProviderKind.STREAM

    fun buildEmbedUrl(providerId: String, code: String, hayFutbol: Boolean): String? {
        val cleanCode = code.trim()
        if (cleanCode.isEmpty()) return null
        return when (providerId.trim()) {
            "1" -> {
                val host = if (hayFutbol) "https://powwideo.org" else "https://powvideo.org"
                "$host/embed-$cleanCode-920x560.html"
            }
            "2" -> "https://streamplay.to/embed-$cleanCode-920x560.html"
            "4" -> "https://upstream.to/embed-$cleanCode-920x560.html"
            "5" -> "https://cloudvideo.tv/embed-$cleanCode-920x560.html"
            "6" -> "https://streamtape.com/e/$cleanCode"
            "12" -> "https://gamovideo.com/embed-$cleanCode-920x560.html"
            "15" -> "https://mixdrop.bz/e/$cleanCode"
            "31" -> "https://vidoza.net/embed-$cleanCode-920x560.html"
            "40" -> "https://vidmoly.biz/embed-$cleanCode-920x560.html"
            "45" -> "https://hqq.tv/player/embed_player.php?vid=$cleanCode&autoplay=no"
            else -> null
        }
    }

    fun providerPriority(providerId: String): Int = when (providerId.trim()) {
        "40" -> 0 // Vidmoly (fast, no captcha)
        "6" -> 1  // StreamTape
        "15" -> 2 // MixDrop
        "31" -> 3 // Vidoza
        "12" -> 4 // GamoVideo
        "4" -> 5  // Upstream
        "2" -> 6  // Streamplay
        "1" -> 7  // PowVideo
        "5" -> 8  // Cloudvideo
        "45" -> 9 // Waaw / Hqq
        else -> 20
    }
}

internal object HDFullJsUnpacker {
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
