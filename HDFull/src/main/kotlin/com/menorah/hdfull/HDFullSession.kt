package com.menorah.hdfull

import android.content.Context
import android.webkit.CookieManager
import java.net.URI

data class HDFullSessionData(
    val cookieHeader: String = "",
    val username: String = "",
    val password: String = "",
    val uiLanguage: String = "es",
    val preferredAudio: String = "ALL",
    val baseUrl: String = HDFullAuthHelper.DEFAULT_MAIN_URL,
    val verifiedAtMs: Long = 0L,
) {
    fun cookieMap(): LinkedHashMap<String, String> = HDFullAuthHelper.parseCookieHeader(cookieHeader)

    fun hasPhpSession(): Boolean =
        cookieMap().keys.any { it.equals("PHPSESSID", ignoreCase = true) }

    fun hasCredentials(): Boolean = username.isNotBlank() && password.isNotBlank()

    fun normalizedBaseUrl(): String = HDFullAuthHelper.normalizeBaseUrl(baseUrl)

    fun normalizedLanguage(): String =
        if (uiLanguage.equals("en", ignoreCase = true)) "en" else "es"

    fun normalizedPreferredAudio(): String =
        when (preferredAudio.trim().uppercase()) {
            "LAT", "ESP", "ESPSUB", "ENG", "ENGSUB", "ALL" -> preferredAudio.trim().uppercase()
            else -> "ALL"
        }
}

interface HDFullSessionStore {
    fun read(): HDFullSessionData
    fun save(data: HDFullSessionData)
    fun clearSessionCookiesOnly()
    fun clearAll()
}

class InMemoryHDFullSessionStore(
    initial: HDFullSessionData = HDFullSessionData(),
) : HDFullSessionStore {
    @Volatile
    private var current = initial

    override fun read(): HDFullSessionData = current

    override fun save(data: HDFullSessionData) {
        current = data
    }

    override fun clearSessionCookiesOnly() {
        current = current.copy(cookieHeader = "", verifiedAtMs = 0L)
    }

    override fun clearAll() {
        current = HDFullSessionData()
    }
}

class AndroidHDFullSessionStore(
    context: Context,
) : HDFullSessionStore {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var cached: HDFullSessionData = loadFromPrefs()

    private fun loadFromPrefs(): HDFullSessionData = HDFullSessionData(
        cookieHeader = prefs.getString(KEY_COOKIES, "").orEmpty(),
        username = prefs.getString(KEY_USERNAME, "").orEmpty(),
        password = prefs.getString(KEY_PASSWORD, "").orEmpty(),
        uiLanguage = prefs.getString(KEY_UI_LANGUAGE, "es").orEmpty().ifBlank { "es" },
        preferredAudio = prefs.getString(KEY_PREFERRED_AUDIO, "ALL").orEmpty().ifBlank { "ALL" },
        baseUrl = HDFullAuthHelper.normalizeBaseUrl(
            prefs.getString(KEY_BASE_URL, HDFullAuthHelper.DEFAULT_MAIN_URL).orEmpty(),
        ),
        verifiedAtMs = prefs.getLong(KEY_VERIFIED_AT, 0L),
    )

    private fun readWebViewCookies(baseUrl: String): String = runCatching {
        val cm = CookieManager.getInstance()
        val domains = linkedSetOf(
            HDFullAuthHelper.normalizeBaseUrl(baseUrl),
            HDFullAuthHelper.DEFAULT_MAIN_URL,
            HDFullAuthHelper.ALT_MAIN_URL,
        )
        var merged = ""
        for (domain in domains) {
            val c = cm.getCookie(domain).orEmpty()
            if (c.isNotBlank()) {
                merged = HDFullAuthHelper.mergeCookieHeaders(merged, c)
            }
        }
        merged
    }.getOrNull().orEmpty()

    override fun read(): HDFullSessionData {
        val base = cached
        val webViewCookie = readWebViewCookies(base.normalizedBaseUrl())
        if (webViewCookie.isBlank()) return base
        val merged = HDFullAuthHelper.mergeCookieHeaders(base.cookieHeader, webViewCookie)
        return if (merged == base.cookieHeader) base else base.copy(cookieHeader = merged)
    }

    override fun save(data: HDFullSessionData) {
        val normalizedBase = data.normalizedBaseUrl()
        val webViewCookie = readWebViewCookies(normalizedBase)
        val mergedCookies = HDFullAuthHelper.mergeCookieHeaders(webViewCookie, data.cookieHeader)
        val normalized = data.copy(
            cookieHeader = mergedCookies,
            uiLanguage = data.normalizedLanguage(),
            preferredAudio = data.normalizedPreferredAudio(),
            baseUrl = normalizedBase,
        )
        cached = normalized
        prefs.edit()
            .putString(KEY_COOKIES, normalized.cookieHeader)
            .putString(KEY_USERNAME, normalized.username)
            .putString(KEY_PASSWORD, normalized.password)
            .putString(KEY_UI_LANGUAGE, normalized.uiLanguage)
            .putString(KEY_PREFERRED_AUDIO, normalized.preferredAudio)
            .putString(KEY_BASE_URL, normalized.baseUrl)
            .putLong(KEY_VERIFIED_AT, normalized.verifiedAtMs)
            .apply()
        HDFullAuthHelper.syncCookiesToWebView(normalized.normalizedBaseUrl(), normalized.cookieHeader)
    }

    override fun clearSessionCookiesOnly() {
        val updated = cached.copy(cookieHeader = "", verifiedAtMs = 0L)
        cached = updated
        prefs.edit()
            .putString(KEY_COOKIES, "")
            .putLong(KEY_VERIFIED_AT, 0L)
            .apply()
        clearWebViewCookies(updated.normalizedBaseUrl())
    }

    override fun clearAll() {
        val oldBase = cached.normalizedBaseUrl()
        cached = HDFullSessionData()
        prefs.edit().clear().apply()
        clearWebViewCookies(oldBase)
    }

    private fun clearWebViewCookies(baseUrl: String) {
        runCatching {
            val cm = CookieManager.getInstance()
            val domains = linkedSetOf(baseUrl, HDFullAuthHelper.DEFAULT_MAIN_URL, HDFullAuthHelper.ALT_MAIN_URL)
            for (domainUrl in domains) {
                val existing = cm.getCookie(domainUrl).orEmpty()
                for (name in HDFullAuthHelper.parseCookieHeader(existing).keys) {
                    cm.setCookie(domainUrl, "$name=; Max-Age=0; Path=/")
                }
            }
            cm.flush()
        }
    }

    companion object {
        private const val PREFS_NAME = "hdfull_session_v1"
        private const val KEY_COOKIES = "cookie_header"
        private const val KEY_USERNAME = "username"
        private const val KEY_PASSWORD = "password"
        private const val KEY_UI_LANGUAGE = "ui_language"
        private const val KEY_PREFERRED_AUDIO = "preferred_audio"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_VERIFIED_AT = "verified_at_ms"
    }
}

internal object HDFullAuthHelper {
    const val DEFAULT_MAIN_URL = "https://hdfull.org"
    const val ALT_MAIN_URL = "https://hdfull.sbs"
    const val CDN_URL = "https://hdfullcdn.cc"

    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    const val AUTH_REQUIRED_MESSAGE =
        "HDFull requiere iniciar sesión con una cuenta gratuita. Abre Ajustes (⚙) del complemento HDFull e ingresa tu usuario y contraseña."

    private val CSRF_INPUT_REGEX = Regex(
        """name=['"]__csrf_magic['"]\s+value=['"]([^'"]+)['"]""",
        RegexOption.IGNORE_CASE,
    )
    private val UID_VAR_REGEX = Regex("""var\s+uid\s*=\s*['"](\d+)['"]\s*;?""")

    fun normalizeBaseUrl(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return DEFAULT_MAIN_URL
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return DEFAULT_MAIN_URL
        val host = uri.host?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return DEFAULT_MAIN_URL
        return "https://$host"
    }

    fun parseCookieHeader(raw: String): LinkedHashMap<String, String> {
        val out = linkedMapOf<String, String>()
        for (part in raw.split(';')) {
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            val name = part.substring(0, idx).trim()
            val value = part.substring(idx + 1).trim()
            if (name.isNotEmpty() && value.isNotEmpty()) {
                out[name] = value
            }
        }
        return out
    }

    fun mergeCookieHeaders(primary: String, secondary: String): String {
        val merged = linkedMapOf<String, String>()
        merged.putAll(parseCookieHeader(primary))
        merged.putAll(parseCookieHeader(secondary))
        return merged.entries.joinToString("; ") { (k, v) -> "$k=$v" }
    }

    fun buildEffectiveCookieHeader(session: HDFullSessionData): String {
        val cookies = parseCookieHeader(session.cookieHeader)
        cookies["language"] = session.normalizedLanguage()
        return cookies.entries.joinToString("; ") { (k, v) -> "$k=$v" }
    }

    fun syncCookiesToWebView(baseUrl: String, cookieHeader: String?) {
        if (cookieHeader.isNullOrBlank()) return
        val desired = parseCookieHeader(cookieHeader)
        if (desired.isEmpty()) return
        runCatching {
            val cm = CookieManager.getInstance()
            val targetUrl = normalizeBaseUrl(baseUrl)
            for ((name, value) in desired) {
                cm.setCookie(targetUrl, "$name=$value; Path=/; Secure")
            }
            cm.flush()
        }
    }

    fun buildRequestHeaders(
        session: HDFullSessionData,
        referer: String = "${session.normalizedBaseUrl()}/",
        isAjax: Boolean = false,
        includeCookieHeader: Boolean = true,
    ): Map<String, String> {
        val headers = linkedMapOf(
            "user-agent" to DEFAULT_USER_AGENT,
            "Accept" to if (isAjax) "application/json, text/javascript, */*; q=0.01" else "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to if (session.normalizedLanguage() == "en") "en-US,en;q=0.9,es;q=0.8" else "es-419,es;q=0.9,en;q=0.8",
            "Referer" to referer,
            "Sec-Fetch-Dest" to if (isAjax) "empty" else "document",
            "Sec-Fetch-Mode" to if (isAjax) "cors" else "navigate",
            "Sec-Fetch-Site" to "same-origin",
        )
        if (isAjax) {
            headers["X-Requested-With"] = "XMLHttpRequest"
        }
        if (includeCookieHeader) {
            val cookieStr = buildEffectiveCookieHeader(session)
            if (cookieStr.isNotBlank()) {
                headers["Cookie"] = cookieStr
            }
        }
        return headers
    }

    fun extractCsrfToken(html: String): String? =
        CSRF_INPUT_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

    fun extractLoggedUid(html: String): String? {
        val uid = UID_VAR_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim() ?: return null
        return uid.takeIf { it.isNotEmpty() && it != "0" }
    }

    fun looksLikeLoginPage(statusCode: Int, finalUrl: String, body: String): Boolean {
        val lowerUrl = finalUrl.lowercase()
        if (lowerUrl.contains("/login")) return true
        if (statusCode in 300..399) return true
        val hasLoginForm = body.contains("id=\"popup_login_form\"", ignoreCase = true) ||
            body.contains("id='popup_login_form'", ignoreCase = true)
        if (hasLoginForm && extractLoggedUid(body) == null) return true
        return false
    }

    fun looksLikeCsrfFailure(statusCode: Int, body: String): Boolean {
        if (statusCode == 403 && body.contains("CSRF check failed", ignoreCase = true)) return true
        return body.contains("<title>CSRF check failed</title>", ignoreCase = true)
    }

    fun looksLikeCloudflareChallenge(statusCode: Int, body: String): Boolean {
        if ((statusCode == 403 || statusCode == 503) && (
                body.contains("Just a moment", ignoreCase = true) ||
                    body.contains("_cf_chl", ignoreCase = true) ||
                    body.contains("cf-turnstile", ignoreCase = true)
                )
        ) {
            return true
        }
        return body.contains("<title>Just a moment...</title>", ignoreCase = true)
    }

    fun translateLoginError(messageCode: String?): String = when (messageCode?.trim()?.lowercase()) {
        "missing_user_pass" -> "Falta usuario/email o contraseña."
        "can_not_find_user" -> "Usuario o email inexistente en HDFull."
        "invalid_credentials" -> "Contraseña incorrecta."
        null, "" -> "No se pudo iniciar sesión en HDFull. Verifica tus datos o usa el navegador integrado."
        else -> "Error al iniciar sesión en HDFull ($messageCode)."
    }
}
