package com.menorah.pelicinehd

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Off-screen WebView transport.
 *
 * When [reuseResident] is enabled (default in production), once a single WebView solves any
 * Cloudflare challenge and lands on PeliCineHD, it stays warm so concurrent catalog, search,
 * detail, AJAX season, and wrapper requests run directly via same-origin `fetch()` inside that
 * single Chromium session using a zero-polling `@JavascriptInterface` bridge—avoiding repeated
 * WebView creation, sub-resource downloads, and redundant page navigations.
 */
internal class BrowserSiteTransport(
    private val context: Context,
    private val userAgent: String? = null,
    reuseResident: Boolean? = null,
    private val testResponse: ((WebResourceRequest) -> WebResourceResponse?)? = null,
) : SiteTransport {
    private val reuseResident: Boolean = reuseResident ?: (testResponse == null)
    private val navigationSlots = Semaphore(3)
    private val residentMutex = Mutex()
    private val residentFetchSlots = Semaphore(8)
    private val handler = Handler(Looper.getMainLooper())
    private val fetchSeq = AtomicLong(0L)
    private val pendingFetches = ConcurrentHashMap<String, (String) -> Unit>()

    private data class ResidentSession(val view: WebView, val origin: String)

    @Volatile
    private var residentSession: ResidentSession? = null

    private val idleDisposeRunnable = Runnable {
        val session = residentSession ?: return@Runnable
        residentSession = null
        destroyViewOnMain(session.view)
    }

    private inner class FetchBridge {
        @Suppress("unused")
        @JavascriptInterface
        fun onResult(requestId: String, payload: String) {
            pendingFetches.remove(requestId)?.invoke(payload)
        }
    }

    override suspend fun get(url: String, headers: Map<String, String>): SiteResponse {
        require(PeliCineHDMarkup.siteUrl(url)) { "URL ajena a PeliCineHD" }
        if (!reuseResident) {
            return navigationSlots.withPermit { loadIsolated(url, null, headers, keepOnSuccess = false).response }
        }
        return executeWithResident(url, null, headers)
    }

    override suspend fun post(url: String, form: Map<String, String>, headers: Map<String, String>): SiteResponse {
        require(PeliCineHDMarkup.siteUrl(url)) { "URL ajena a PeliCineHD" }
        if (!reuseResident) {
            return navigationSlots.withPermit { loadIsolated(url, form, headers, keepOnSuccess = false).response }
        }
        return executeWithResident(url, form, headers)
    }

    fun close() {
        handler.removeCallbacks(idleDisposeRunnable)
        val session = residentSession
        residentSession = null
        failPendingFetches()
        if (session != null) {
            handler.post { destroyViewOnMain(session.view) }
        }
    }

    private fun touchIdleTimer() {
        if (!reuseResident) return
        handler.removeCallbacks(idleDisposeRunnable)
        handler.postDelayed(idleDisposeRunnable, IDLE_DISPOSE_MS)
    }

    private fun failPendingFetches() {
        val iterator = pendingFetches.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            iterator.remove()
            entry.value.invoke("""{"status":0,"url":"","text":""}""")
        }
    }

    private fun invalidateResident(expected: ResidentSession?) {
        if (expected == null) return
        if (residentSession === expected) {
            residentSession = null
            handler.removeCallbacks(idleDisposeRunnable)
            failPendingFetches()
            handler.post { destroyViewOnMain(expected.view) }
        }
    }

    private suspend fun executeWithResident(
        url: String,
        form: Map<String, String>?,
        headers: Map<String, String>,
    ): SiteResponse {
        val warm = residentSession
        if (warm != null) {
            val fetched = residentFetchSlots.withPermit {
                fetchOnResident(warm, url, form, headers)
            }
            if (fetched != null) {
                if (fetched.isSuccessful && !SiteClient.looksLikeChallenge(fetched.text)) {
                    touchIdleTimer()
                    return fetched
                }
                val isChallengeOrThrottle =
                    fetched.code in listOf(0, 403, 429, 503) || SiteClient.looksLikeChallenge(fetched.text)
                if (!isChallengeOrThrottle) {
                    touchIdleTimer()
                    return fetched
                }
                // For GET, a 403 without challenge HTML could be a CORS fetch refusal while full
                // navigation works, OR an expired cf_clearance requiring one fresh navigation.
                if (fetched.code == 403 && form == null && !SiteClient.looksLikeChallenge(fetched.text)) {
                    val refreshed = refreshResidentAndFetch(warm, url, null, headers)
                    if (refreshed.isSuccessful && !SiteClient.looksLikeChallenge(refreshed.text)) {
                        return refreshed
                    }
                    if (refreshed.code !in listOf(403, 429, 503)) {
                        return refreshed
                    }
                }
            }
            return refreshResidentAndFetch(warm, url, form, headers)
        }

        // Cold start: coalesce concurrent callers so only ONE WebView initializes and solves Cloudflare.
        var navigatedResult: SiteResponse? = null
        val readySession: ResidentSession = residentMutex.withLock {
            val current = residentSession
            if (current != null) {
                current
            } else {
                val bootstrapTarget = if (form == null) url else refererOrRoot(url, headers)
                val outcome = loadIsolated(bootstrapTarget, null, headers, keepOnSuccess = true)
                val keptView = outcome.keptView
                if (keptView != null && outcome.response.isSuccessful && !SiteClient.looksLikeChallenge(outcome.response.text)) {
                    val created = ResidentSession(keptView, originOf(outcome.response.url))
                    residentSession = created
                    touchIdleTimer()
                    if (form == null) {
                        navigatedResult = outcome.response
                    }
                    created
                } else {
                    if (keptView != null) {
                        handler.post { destroyViewOnMain(keptView) }
                    }
                    if (form == null) {
                        return outcome.response
                    }
                    throw IllegalStateException("No se pudo iniciar sesión en PeliCineHD para la petición AJAX.")
                }
            }
        }

        navigatedResult?.let { return it }

        val fetched = residentFetchSlots.withPermit {
            fetchOnResident(readySession, url, form, headers)
        }
        if (fetched != null && !SiteClient.looksLikeChallenge(fetched.text) && fetched.code > 0) {
            touchIdleTimer()
            return fetched
        }
        return navigationSlots.withPermit {
            loadIsolated(url, form, headers, keepOnSuccess = false).response
        }
    }

    private suspend fun refreshResidentAndFetch(
        stale: ResidentSession,
        url: String,
        form: Map<String, String>?,
        headers: Map<String, String>,
    ): SiteResponse {
        var navigatedResult: SiteResponse? = null
        val activeSession: ResidentSession = residentMutex.withLock {
            val current = residentSession
            if (current != null && current !== stale) {
                current
            } else {
                invalidateResident(stale)
                val bootstrapTarget = if (form == null) url else refererOrRoot(url, headers)
                val outcome = loadIsolated(bootstrapTarget, null, headers, keepOnSuccess = true)
                val keptView = outcome.keptView
                if (keptView != null && outcome.response.isSuccessful && !SiteClient.looksLikeChallenge(outcome.response.text)) {
                    val created = ResidentSession(keptView, originOf(outcome.response.url))
                    residentSession = created
                    touchIdleTimer()
                    if (form == null) {
                        navigatedResult = outcome.response
                    }
                    created
                } else {
                    if (keptView != null) {
                        handler.post { destroyViewOnMain(keptView) }
                    }
                    if (form == null) {
                        return outcome.response
                    }
                    throw IllegalStateException("No se pudo renovar la sesión de PeliCineHD.")
                }
            }
        }

        navigatedResult?.let { return it }

        val fetched = residentFetchSlots.withPermit {
            fetchOnResident(activeSession, url, form, headers)
        }
        if (fetched != null && fetched.code > 0) {
            touchIdleTimer()
            return fetched
        }
        return navigationSlots.withPermit {
            loadIsolated(url, form, headers, keepOnSuccess = false).response
        }
    }

    private suspend fun fetchOnResident(
        session: ResidentSession,
        target: String,
        form: Map<String, String>?,
        headers: Map<String, String>,
    ): SiteResponse? {
        val alignedTarget = alignOrigin(session.origin, target)
        val rawReferer = headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value
        val alignedReferer = rawReferer
            ?.takeIf { PeliCineHDMarkup.siteUrl(it) }
            ?.let { alignOrigin(session.origin, it) }

        val requestId = fetchSeq.incrementAndGet().toString()
        val deferred = CompletableDeferred<String>()
        pendingFetches[requestId] = { payload -> deferred.complete(payload) }

        val script = buildFetchScript(
            target = alignedTarget,
            form = form,
            sameOriginReferrer = alignedReferer,
            bridgeId = requestId,
            globalFallbackVar = null,
        )

        try {
            handler.post {
                if (residentSession !== session) {
                    pendingFetches.remove(requestId)?.invoke("""{"status":0,"url":"","text":""}""")
                    return@post
                }
                session.view.evaluateJavascript(script, null)
            }

            val rawJson = withTimeoutOrNull(RESIDENT_FETCH_TIMEOUT_MS) {
                deferred.await()
            } ?: return null

            val data = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
            val resultUrl = data.optString("url").ifBlank { alignedTarget }
            if (!PeliCineHDMarkup.siteUrl(resultUrl)) {
                return null
            }
            val text = data.optString("text")
            if (text.length > MAX_BODY_CHARS) {
                throw IllegalStateException("La respuesta de PeliCineHD es demasiado grande.")
            }
            val code = data.optInt("status", 0)
            if (code <= 0) return null
            val finalCode = if (SiteClient.looksLikeChallenge(text) && code in 200..299) 403 else code
            return SiteResponse(finalCode, resultUrl, text)
        } finally {
            pendingFetches.remove(requestId)
        }
    }

    private data class LoadOutcome(val response: SiteResponse, val keptView: WebView?)

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun loadIsolated(
        target: String,
        form: Map<String, String>?,
        headers: Map<String, String>,
        keepOnSuccess: Boolean,
    ): LoadOutcome = suspendCancellableCoroutine { continuation ->
        val finished = AtomicBoolean(false)
        var webView: WebView? = null
        var status = 200
        var fetchStarted = false
        var sawChallenge = false
        var interactiveChallengeSince = 0L
        var generation = 0
        var navigatedPageUrl: String? = null
        var navigatedPageText: String? = null
        val isAjaxOrPost = form != null || URI(target).path.orEmpty().contains("/wp-admin/admin-ajax.php")
        val base = refererOrRoot(target, headers)
        val fallbackBridgeId = "iso_${fetchSeq.incrementAndGet()}"
        val globalResultVar = "__pelicineResult_${fallbackBridgeId}"

        lateinit var poll: Runnable

        fun finish(result: Result<LoadOutcome>?, keepView: Boolean = false) {
            if (!finished.compareAndSet(false, true)) return
            pendingFetches.remove(fallbackBridgeId)
            val kept = if (keepView && result?.isSuccess == true) webView else null
            if (kept == null) {
                val toDestroy = webView
                webView = null
                handler.post {
                    handler.removeCallbacks(poll)
                    runCatching { CookieManager.getInstance().flush() }
                    destroyViewOnMain(toDestroy)
                }
            } else {
                webView = null
                handler.post {
                    handler.removeCallbacks(poll)
                    runCatching { CookieManager.getInstance().flush() }
                }
            }
            if (result != null && continuation.isActive) {
                result.fold(
                    onSuccess = { continuation.resume(it) },
                    onFailure = { continuation.resumeWithException(it) },
                )
            }
        }

        fun completeFetch(data: JSONObject, defaultStatus: Int) {
            val resultUrl = data.optString("url")
            if (!PeliCineHDMarkup.siteUrl(resultUrl)) {
                finish(Result.failure(IllegalStateException("PeliCineHD redirigió fuera del sitio.")))
                return
            }
            val text = data.optString("text")
            val code = data.optInt("status", defaultStatus).let { if (it > 0) it else defaultStatus }
            if (text.length > MAX_BODY_CHARS) {
                finish(Result.failure(IllegalStateException("La respuesta de PeliCineHD es demasiado grande.")))
                return
            }
            if (SiteClient.looksLikeChallenge(text)) {
                sawChallenge = true
                finish(Result.success(LoadOutcome(SiteResponse(if (code in 200..299) 403 else code, resultUrl, text), null)))
                return
            }
            val navText = navigatedPageText
            val navUrl = navigatedPageUrl
            if (!isAjaxOrPost && form == null && code !in 200..299 &&
                navText != null && navUrl != null && looksLikeSiteContent(navText)
            ) {
                val res = SiteResponse(200, navUrl, navText)
                finish(Result.success(LoadOutcome(res, if (keepOnSuccess) webView else null)), keepView = keepOnSuccess)
                return
            }
            val res = SiteResponse(code, resultUrl, text)
            val canKeep = keepOnSuccess && res.isSuccessful
            finish(Result.success(LoadOutcome(res, if (canKeep) webView else null)), keepView = canKeep)
        }

        pendingFetches[fallbackBridgeId] = { raw ->
            if (!finished.get()) {
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                if (obj != null) completeFetch(obj, 0)
            }
        }

        val quotedGlobalResultVar = JSONObject.quote(globalResultVar)
        poll = Runnable {
            if (finished.get()) return@Runnable
            val view = webView ?: return@Runnable
            view.evaluateJavascript("window[$quotedGlobalResultVar] || null") { raw ->
                if (finished.get()) return@evaluateJavascript
                val result = parseEvalJson(raw)
                if (result != null) completeFetch(result, 0) else handler.postDelayed(poll, FETCH_FALLBACK_POLL_MS)
            }
        }
        val timeout = Runnable {
            val message = if (sawChallenge) {
                "PeliCineHD solicitó verificación anti-bots y el navegador integrado agotó el tiempo."
            } else {
                "El navegador integrado no pudo abrir PeliCineHD a tiempo."
            }
            finish(Result.failure(IllegalStateException(message)))
        }
        continuation.invokeOnCancellation { finish(null, keepView = false) }

        handler.post {
            if (finished.get()) return@post
            try {
                val view = WebView(context)
                webView = view
                runCatching {
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(view, true)
                }
                view.settings.javaScriptEnabled = true
                view.settings.domStorageEnabled = true
                view.settings.allowFileAccess = false
                view.settings.allowContentAccess = false
                view.settings.javaScriptCanOpenWindowsAutomatically = false
                if (!userAgent.isNullOrBlank()) {
                    view.settings.userAgentString = userAgent
                }
                view.addJavascriptInterface(FetchBridge(), "__pelicineBridge")
                // Give Cloudflare/Turnstile a non-zero mobile viewport instead of a 0x0 detached WebView.
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, 1080, 1920)
                view.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        !PeliCineHDMarkup.siteUrl(request.url.toString())

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        val uri = request.url
                        val scheme = uri.scheme?.lowercase().orEmpty()
                        if (scheme in listOf("blob", "data", "about")) {
                            return testResponse?.invoke(request)
                        }
                        // Cloudflare encadena varios orígenes (challenge-platform, turnstile, insights) y
                        // bloquea la verificación si alguno falta; solo se descartan imágenes, fuentes y
                        // vídeo de la propia web, que no aportan a la resolución del reto.
                        if (!request.isForMainFrame && isSkippableSiteAsset(uri.path)) {
                            return EMPTY_INTERCEPT_RESPONSE()
                        }
                        return testResponse?.invoke(request)
                    }

                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        status = 200
                        fetchStarted = false
                        navigatedPageUrl = null
                        navigatedPageText = null
                        generation++
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                        if (request.isForMainFrame) status = errorResponse.statusCode
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) status = 0
                    }

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?): Boolean {
                        if (residentSession?.view === view) {
                            residentSession = null
                            failPendingFetches()
                        }
                        finish(Result.failure(IllegalStateException("El navegador integrado se cerró inesperadamente.")))
                        return true
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        checkReady(view, url, generation)
                    }

                    private fun checkReady(view: WebView, url: String, currentGeneration: Int) {
                        if (finished.get() || generation != currentGeneration || !PeliCineHDMarkup.siteUrl(url)) return
                        val inspect = "JSON.stringify({url:location.href,ready:document.readyState,text:document.documentElement.outerHTML.slice(0,${MAX_BODY_CHARS + 1})})"
                        view.evaluateJavascript(inspect) { raw ->
                            if (finished.get() || generation != currentGeneration) return@evaluateJavascript
                            val page = parseEvalJson(raw) ?: run {
                                handler.postDelayed({ checkReady(view, url, currentGeneration) }, READY_POLL_MS)
                                return@evaluateJavascript
                            }
                            val pageUrl = page.optString("url").ifBlank { url }
                            val pageText = page.optString("text")
                            val readyState = page.optString("ready")
                            if (SiteClient.looksLikeChallenge(pageText)) {
                                sawChallenge = true
                                // Un Turnstile con widget no se resuelve en un WebView invisible: se
                                // corta pronto para pasar a la verificación en pantalla.
                                val interactive = pageText.contains("cf-turnstile", true)
                                if (interactive) {
                                    val now = System.currentTimeMillis()
                                    if (interactiveChallengeSince == 0L) interactiveChallengeSince = now
                                    if (now - interactiveChallengeSince >= INTERACTIVE_GRACE_MS) {
                                        finish(Result.failure(IllegalStateException(INTERACTIVE_CHALLENGE_MESSAGE)))
                                        return@evaluateJavascript
                                    }
                                }
                                handler.postDelayed({ checkReady(view, url, currentGeneration) }, CHALLENGE_POLL_MS)
                                return@evaluateJavascript
                            }
                            if (pageText.length > MAX_BODY_CHARS) {
                                finish(Result.failure(IllegalStateException("La respuesta de PeliCineHD es demasiado grande.")))
                                return@evaluateJavascript
                            }
                            if (status == 0) {
                                finish(Result.failure(IllegalStateException("El navegador no pudo cargar PeliCineHD.")))
                                return@evaluateJavascript
                            }
                            if (!PeliCineHDMarkup.siteUrl(pageUrl)) {
                                finish(Result.failure(IllegalStateException("PeliCineHD redirigió fuera del sitio.")))
                                return@evaluateJavascript
                            }

                            val hasRealContent = looksLikeSiteContent(pageText)
                            if (!isAjaxOrPost && form == null && !hasRealContent && readyState != "complete") {
                                handler.postDelayed({ checkReady(view, url, currentGeneration) }, READY_POLL_MS)
                                return@evaluateJavascript
                            }

                            val sameOrigin = URI(pageUrl).host.equals(URI(target).host, true)
                            if (!isAjaxOrPost && form == null && hasRealContent && (status in 200..299 || sawChallenge)) {
                                handler.removeCallbacks(timeout)
                                val res = SiteResponse(200, pageUrl, pageText)
                                finish(Result.success(LoadOutcome(res, if (keepOnSuccess) view else null)), keepView = keepOnSuccess)
                                return@evaluateJavascript
                            }

                            if (!isAjaxOrPost && form == null && status !in 200..299 && !hasRealContent) {
                                handler.removeCallbacks(timeout)
                                val res = SiteResponse(status, pageUrl, pageText)
                                finish(Result.success(LoadOutcome(res, null)), keepView = false)
                                return@evaluateJavascript
                            }

                            if (!fetchStarted) {
                                if (isAjaxOrPost && !sameOrigin) {
                                    finish(Result.failure(IllegalStateException("El navegador fue redirigido fuera del catálogo.")))
                                    return@evaluateJavascript
                                }
                                if (!isAjaxOrPost && form == null) {
                                    navigatedPageUrl = pageUrl
                                    navigatedPageText = pageText
                                }
                                fetchStarted = true
                                val fetchTarget = if (sameOrigin || isAjaxOrPost) target else pageUrl
                                val fetchScript = buildFetchScript(
                                    target = fetchTarget,
                                    form = form,
                                    sameOriginReferrer = null,
                                    bridgeId = fallbackBridgeId,
                                    globalFallbackVar = globalResultVar,
                                )
                                view.evaluateJavascript(fetchScript, null)
                                handler.postDelayed(poll, FETCH_FALLBACK_POLL_MS)
                            }
                        }
                    }
                }
                handler.postDelayed(timeout, WEBVIEW_MILLIS)
                view.loadUrl(if (isAjaxOrPost) base else target)
            } catch (e: Exception) {
                finish(Result.failure(e))
            }
        }
    }

    private fun buildFetchScript(
        target: String,
        form: Map<String, String>?,
        sameOriginReferrer: String?,
        bridgeId: String,
        globalFallbackVar: String?,
    ): String {
        val quotedTarget = JSONObject.quote(target)
        val quotedId = JSONObject.quote(bridgeId)
        val quotedGlobal = globalFallbackVar?.let { JSONObject.quote(it) }
        val optionsParts = mutableListOf("credentials:'same-origin'")
        if (!sameOriginReferrer.isNullOrBlank()) {
            optionsParts += "referrer:${JSONObject.quote(sameOriginReferrer)}"
        }
        if (form != null) {
            val encodedBody = form.entries.joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }
            optionsParts += "method:'POST'"
            optionsParts += "headers:{'Content-Type':'application/x-www-form-urlencoded; charset=UTF-8','X-Requested-With':'XMLHttpRequest'}"
            optionsParts += "body:${JSONObject.quote(encodedBody)}"
        }
        val opts = "{${optionsParts.joinToString(",")}}"
        val assignGlobal = if (quotedGlobal != null) "window[$quotedGlobal]=p;" else ""
        val initGlobal = if (quotedGlobal != null) "window[$quotedGlobal]=null;" else ""
        return """(function(){$initGlobal
function deliver(p){$assignGlobal if(window.__pelicineBridge&&window.__pelicineBridge.onResult){window.__pelicineBridge.onResult($quotedId,p);}}
fetch($quotedTarget,$opts).then(async function(r){var t=await r.text();deliver(JSON.stringify({status:r.status,url:r.url||$quotedTarget,text:t.slice(0,${MAX_BODY_CHARS + 1})}));}).catch(function(){deliver(JSON.stringify({status:0,url:location.href,text:''}));});
})();"""
    }

    private fun destroyViewOnMain(view: WebView?) {
        if (view == null) return
        runCatching {
            view.stopLoading()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.HONEYCOMB) {
                view.removeJavascriptInterface("__pelicineBridge")
            }
            view.destroy()
        }
    }

    private fun refererOrRoot(target: String, headers: Map<String, String>): String {
        val referer = headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value
        return referer?.takeIf { PeliCineHDMarkup.siteUrl(it) && URI(it).host.equals(URI(target).host, true) }
            ?: URI(target).let { "${it.scheme}://${it.host}/" }
    }

    private fun originOf(url: String): String =
        URI(url).let { "${it.scheme}://${it.authority}" }

    private fun alignOrigin(origin: String, url: String): String = runCatching {
        val u = URI(url)
        val o = URI(origin)
        if (u.host.equals(o.host, true) && u.scheme.equals(o.scheme, true)) {
            url
        } else {
            val pathAndQuery = buildString {
                append(u.rawPath?.ifEmpty { "/" } ?: "/")
                if (!u.rawQuery.isNullOrEmpty()) {
                    append('?').append(u.rawQuery)
                }
            }
            "$origin$pathAndQuery"
        }
    }.getOrDefault(url)

    private fun parseEvalJson(raw: String?): JSONObject? = try {
        val string = org.json.JSONTokener(raw ?: "null").nextValue() as? String ?: return null
        JSONObject(string)
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val WEBVIEW_MILLIS = 25_000L
        private const val INTERACTIVE_GRACE_MS = 4_000L
        const val INTERACTIVE_CHALLENGE_MESSAGE = "PeliCineHD pidió una verificación interactiva."
        private const val RESIDENT_FETCH_TIMEOUT_MS = 12_000L
        private const val IDLE_DISPOSE_MS = 180_000L
        private const val READY_POLL_MS = 60L
        private const val CHALLENGE_POLL_MS = 100L
        private const val FETCH_FALLBACK_POLL_MS = 120L
        private const val MAX_BODY_CHARS = 2_000_000

        private val SKIPPABLE_ASSET_EXT = Regex(
            """\.(?:jpe?g|png|webp|gif|avif|ico|svg|woff2?|ttf|otf|eot|mp4|webm|mp3)(?:$|[?#])""",
            RegexOption.IGNORE_CASE
        )

        private val CHALLENGE_HOSTS = listOf(
            "challenges.cloudflare.com",
            "cloudflare.com",
            "cloudflareinsights.com",
            "cdnjs.cloudflare.com",
            "hcaptcha.com",
        )

        private fun EMPTY_INTERCEPT_RESPONSE(): WebResourceResponse =
            WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

        internal fun isSkippableSiteAsset(path: String?): Boolean =
            !path.isNullOrBlank() && SKIPPABLE_ASSET_EXT.containsMatchIn(path)

        internal fun isAllowedChallengeHost(host: String): Boolean =
            CHALLENGE_HOSTS.any { host == it || host.endsWith(".$it") }

        internal fun cookieHasClearance(cookie: String?): Boolean = SiteClient.cookieHasClearance(cookie)

        internal fun looksLikeSiteContent(text: String): Boolean =
            !SiteClient.looksLikeChallenge(text) && (
                text.contains("torofilm", true) ||
                    text.contains("post-lst", true) ||
                    text.contains("entry-title", true) ||
                    text.contains("aa-tbs-video", true) ||
                    text.contains("choose-season", true) ||
                    text.contains("<iframe", true)
                )
    }
}
