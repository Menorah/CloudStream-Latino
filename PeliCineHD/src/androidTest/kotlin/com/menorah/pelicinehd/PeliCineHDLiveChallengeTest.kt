package com.menorah.pelicinehd

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Sonda en vivo del reto anti-bots de PeliCineHD.
 *
 * Se ejecuta solo con `-e live true` (workflow «Pruebas WebView en Android» → live). Compara
 * el transporte propio del complemento con el WebView «mínimo» que usa CloudStream en
 * `CloudflareKiller`/`WebViewResolver`, y registra por logcat (etiqueta `PCHDLive`) qué
 * variante obtiene el `cf_clearance` y cuánto tarda.
 */
@RunWith(AndroidJUnit4::class)
class PeliCineHDLiveChallengeTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val root = "https://pelicinehd.com"

    private fun log(event: String, data: Map<String, Any?>) {
        val payload = JSONObject().put("event", event)
        data.forEach { (key, value) -> payload.put(key, value ?: JSONObject.NULL) }
        Log.i(TAG, payload.toString())
    }

    private fun clearCookies() {
        instrumentation.runOnMainSync {
            runCatching { CookieManager.getInstance().removeAllCookies(null) }
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    private fun cookiesFor(url: String): String =
        runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()

    @Test
    fun liveChallengeMatrix() = runBlocking {
        val live = InstrumentationRegistry.getArguments().getString("live") == "true"
        assumeTrue("Pasa -e live true para sondear el reto real de PeliCineHD", live)

        val defaultUa = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty()
        log(
            "setup",
            mapOf(
                "defaultUa" to defaultUa,
                "cleanUa" to SiteClient.cleanBrowserUserAgent(defaultUa),
                "sdk" to android.os.Build.VERSION.SDK_INT,
                "webview" to runCatching {
                    WebSettings.getDefaultUserAgent(context)
                }.getOrNull(),
            ),
        )

        // 1) WebView mínimo, tal como lo usa CloudStream (UA por defecto, sin interceptar nada).
        clearCookies()
        webViewProbe("default-ua", null, 45_000L)

        // 2) Igual, pero con UA de Chrome «limpio» (sin `; wv` ni `Version/4.0`).
        clearCookies()
        webViewProbe("clean-ua", SiteClient.cleanBrowserUserAgent(defaultUa), 45_000L)

        // 3) WebView visible dentro de una Activity: es lo que muestra el diálogo de verificación.
        clearCookies()
        attachedWebViewProbe("attached", 60_000L)

        // 4) El transporte propio del complemento (25 s por navegador).
        clearCookies()
        val started = System.currentTimeMillis()
        val outcome = runCatching {
            val browser = BrowserSiteTransport(context)
            try {
                browser.get("$root/peliculas/", emptyMap())
            } finally {
                browser.close()
            }
        }
        log(
            "transport",
            mapOf(
                "ms" to (System.currentTimeMillis() - started),
                "code" to outcome.getOrNull()?.code,
                "url" to outcome.getOrNull()?.url,
                "bytes" to outcome.getOrNull()?.text?.length,
                "markers" to outcome.getOrNull()?.text?.let { markers(it) },
                "error" to outcome.exceptionOrNull()?.message,
                "cookies" to cookiesFor(root),
            ),
        )
    }

    /**
     * Igual que el diálogo real: el WebView se añade a la ventana de una Activity visible y se
     * espera a que Cloudflare emita `cf_clearance`.
     */
    private suspend fun attachedWebViewProbe(label: String, waitMs: Long) {
        val started = System.currentTimeMillis()
        val testContext = instrumentation.context
        val activity: Activity = instrumentation.startActivitySync(
            Intent(testContext, PCHDTestActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val container = suspendCancellableCoroutine<FrameLayout> { continuation ->
            instrumentation.runOnMainSync {
                continuation.resume((activity as PCHDTestActivity).container)
            }
        }
        val view: WebView = suspendCancellableCoroutine { continuation ->
            instrumentation.runOnMainSync {
                val created = WebView(activity)
                created.settings.javaScriptEnabled = true
                created.settings.domStorageEnabled = true
                created.settings.useWideViewPort = true
                created.settings.loadWithOverviewMode = true
                runCatching { CookieManager.getInstance().setAcceptThirdPartyCookies(created, true) }
                created.webChromeClient = WebChromeClient()
                container.addView(
                    created,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                )
                continuation.resume(created)
            }
        }
        var clearanceMs: Long? = null
        val deadline = started + waitMs
        try {
            instrumentation.runOnMainSync { view.loadUrl("$root/peliculas/") }
            while (System.currentTimeMillis() < deadline) {
                if (cookiesFor(root).contains("cf_clearance")) {
                    clearanceMs = System.currentTimeMillis() - started
                    break
                }
                delay(250)
            }
        } finally {
            val snapshot = suspendCancellableCoroutine<String> { continuation ->
                instrumentation.runOnMainSync {
                    view.evaluateJavascript(
                        "JSON.stringify({title:document.title,url:location.href})",
                    ) { raw -> continuation.resume(raw ?: "null") }
                }
            }
            instrumentation.runOnMainSync {
                runCatching {
                    container.removeView(view)
                    view.stopLoading()
                    view.destroy()
                }
                runCatching { activity.finish() }
            }
            log(
                label,
                mapOf(
                    "ms" to (System.currentTimeMillis() - started),
                    "clearanceMs" to clearanceMs,
                    "cookieNames" to cookiesFor(root).split(";").map { it.trim().substringBefore("=") }
                        .filter { it.isNotBlank() },
                    "snapshot" to snapshot,
                ),
            )
        }
    }

    /**
     * Carga la página en un WebView real y espera a que aparezca `cf_clearance`
     * (o a que termine el tiempo).
     */
    private suspend fun webViewProbe(label: String, userAgent: String?, waitMs: Long) {
        val started = System.currentTimeMillis()
        val navigations = mutableListOf<String>()
        val view = suspendCancellableCoroutine<WebView> { continuation ->
            instrumentation.runOnMainSync {
                val created = WebView(context)
                created.settings.javaScriptEnabled = true
                created.settings.domStorageEnabled = true
                runCatching { CookieManager.getInstance().setAcceptThirdPartyCookies(created, true) }
                if (userAgent != null) created.settings.userAgentString = userAgent
                created.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                        if (url != null) {
                            synchronized(navigations) { navigations += "$url@${System.currentTimeMillis() - started}" }
                        }
                    }
                }
                continuation.resume(created)
            }
        }

        var cookieMs: Long? = null
        var lastCookie = ""
        val deadline = started + waitMs
        try {
            instrumentation.runOnMainSync { view.loadUrl("$root/peliculas/") }
            while (System.currentTimeMillis() < deadline) {
                val cookie = cookiesFor(root)
                if (cookie.contains("cf_clearance") && cookieMs == null) {
                    cookieMs = System.currentTimeMillis() - started
                    lastCookie = cookie
                    break
                }
                lastCookie = cookie
                delay(250)
            }
        } finally {
            val snapshot = suspendCancellableCoroutine<String> { continuation ->
                instrumentation.runOnMainSync {
                    view.evaluateJavascript(
                        "JSON.stringify({title:document.title,url:location.href,html:document.documentElement.outerHTML.slice(0,200000)})",
                    ) { raw -> continuation.resume(raw ?: "null") }
                }
            }
            instrumentation.runOnMainSync {
                runCatching {
                    view.stopLoading()
                    view.destroy()
                }
            }
            log(
                label,
                mapOf(
                    "ms" to (System.currentTimeMillis() - started),
                    "clearanceMs" to cookieMs,
                    "cookieNames" to lastCookie.split(";").map { it.trim().substringBefore("=") }
                        .filter { it.isNotBlank() },
                    "navigations" to synchronized(navigations) { navigations.toList() }.take(12),
                    "snapshot" to summarize(snapshot),
                ),
            )
        }
    }

    private fun summarize(rawEval: String): String {
        val unquoted = runCatching {
            org.json.JSONTokener(rawEval).nextValue() as? String
        }.getOrNull() ?: rawEval
        val json = runCatching { JSONObject(unquoted) }.getOrNull() ?: return "sin snapshot"
        val html = json.optString("html")
        return JSONObject()
            .put("title", json.optString("title"))
            .put("url", json.optString("url"))
            .put("bytes", html.length)
            .put("markers", markers(html))
            .toString()
    }

    private fun markers(text: String): List<String> = MARKERS.filter { text.contains(it, ignoreCase = true) }

    private companion object {
        const val TAG = "PCHDLive"
        val MARKERS = listOf(
            "Just a moment",
            "Un momento",
            "cf-challenge-running",
            "window._cf_chl_opt",
            "challenges.cloudflare.com",
            "cf-turnstile",
            "id=\"challenge-form\"",
            "cf-error-details",
            "Verifying you are human",
            "Verifica que eres humano",
            "post-lst",
            "entry-title",
            "aa-tbs-video",
            "torofilm",
        )
    }
}
