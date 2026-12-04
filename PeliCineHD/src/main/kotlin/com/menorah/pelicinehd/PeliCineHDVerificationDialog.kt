package com.menorah.pelicinehd

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Verificación anti-bots visible.
 *
 * PeliCineHD está detrás de Cloudflare: cuando el reto es interactivo (Turnstile) no hay forma de
 * resolverlo en un WebView invisible, así que se muestra el navegador para que la persona lo
 * complete. Al aparecer `cf_clearance` la sesión queda lista y las peticiones HTTP siguen solas.
 */
internal object PeliCineHDVerificationDialog {

    private const val TAG = "PCHDLive"
    private const val WAIT_LIMIT_MS = 240_000L
    private const val POLL_MS = 700L

    private fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    private fun log(data: Map<String, Any?>) {
        val payload = JSONObject().put("event", "verification-dialog")
        data.forEach { (key, value) -> payload.put(key, value ?: JSONObject.NULL) }
        Log.i(TAG, payload.toString())
    }

    fun siteCookies(): String = runCatching {
        CookieManager.getInstance().getCookie(PeliCineHDMarkup.BASE).orEmpty()
    }.getOrNull().orEmpty()

    fun hasClearance(): Boolean = SiteClient.cookieHasClearance(siteCookies())

    /** Devuelve true cuando la sesión ya tiene `cf_clearance` (resuelto antes o por la persona). */
    suspend fun ensure(
        context: Context,
        userAgent: String? = null,
        target: String = "${PeliCineHDMarkup.BASE}/peliculas/",
    ): Boolean {
        if (hasClearance()) return true

        val activity = context.findActivity()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            log(mapOf("result" to "sin-actividad", "url" to target))
            runCatching {
                android.widget.Toast.makeText(
                    context.applicationContext,
                    "PeliCineHD necesita que completes la verificación de Cloudflare: " +
                        "vuelve a abrir el complemento.",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
            return false
        }

        val cleared = withTimeoutOrNull(WAIT_LIMIT_MS) {
            withContext(Dispatchers.Main) { showAndWait(activity, target, userAgent) }
        } ?: hasClearance()
        runCatching { CookieManager.getInstance().flush() }
        log(mapOf("result" to if (cleared) "ok" else "timeout", "url" to target, "clearance" to hasClearance()))
        return cleared || hasClearance()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun showAndWait(activity: Activity, target: String, userAgent: String?): Boolean =
        suspendCancellableCoroutine { continuation ->
            val handler = Handler(Looper.getMainLooper())
            val finished = AtomicBoolean(false)
            var webView: WebView? = null
            var dialog: Dialog? = null

            fun finish(result: Boolean) {
                if (!finished.compareAndSet(false, true)) return
                handler.removeCallbacksAndMessages(null)
                runCatching { CookieManager.getInstance().flush() }
                val currentDialog = dialog
                dialog = null
                if (currentDialog != null && currentDialog.isShowing) {
                    runCatching { currentDialog.dismiss() }
                }
                val view = webView
                webView = null
                if (view != null) {
                    runCatching {
                        (view.parent as? ViewGroup)?.removeView(view)
                        view.stopLoading()
                        view.destroy()
                    }
                }
                if (continuation.isActive) continuation.resume(result)
            }

            fun clearanceNow(): Boolean = SiteClient.cookieHasClearance(siteCookies())

            val dialogView = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
            }

            val density = activity.resources.displayMetrics.density
            fun dp(value: Int): Int = (value * density).toInt()

            val root = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#111318"))
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            val topBar = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.parseColor("#1B1F2A"))
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            val status = TextView(activity).apply {
                text = "Cloudflare pide una verificación. Espera un momento o toca «No soy un robot»."
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(typeface, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            fun button(label: String, color: String) = Button(activity).apply {
                text = label
                isAllCaps = false
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setBackgroundColor(Color.parseColor(color))
                setPadding(dp(10), dp(4), dp(10), dp(4))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(6) }
            }
            val reload = button("Recargar", "#2D3748")
            val done = button("Continuar", "#1F6F43")

            val holder = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            val view = WebView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                isFocusable = true
                isFocusableInTouchMode = true
            }
            webView = view

            runCatching {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(view, true)
            }
            if (!userAgent.isNullOrBlank()) {
                // Mismo UA que usará OkHttp: Cloudflare liga `cf_clearance` al navegador que lo obtuvo.
                view.settings.userAgentString = userAgent
            }
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                allowFileAccess = false
                allowContentAccess = false
                javaScriptCanOpenWindowsAutomatically = false
            }
            view.webChromeClient = WebChromeClient()
            view.webViewClient = object : WebViewClient() {
                override fun onPageFinished(webView: WebView, url: String?) {
                    if (finished.get()) return
                    if (clearanceNow()) {
                        status.text = "✅ Verificación completada"
                        handler.postDelayed({ finish(true) }, 400L)
                    }
                }
            }

            topBar.addView(status)
            topBar.addView(reload)
            topBar.addView(done)
            holder.addView(view)
            root.addView(topBar)
            root.addView(holder)
            dialogView.setContentView(root)
            dialogView.window?.apply {
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                clearFlags(
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
                )
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
            dialog = dialogView

            lateinit var poll: Runnable
            poll = Runnable {
                if (finished.get()) return@Runnable
                if (clearanceNow()) {
                    status.text = "✅ Verificación completada"
                    handler.postDelayed({ finish(true) }, 300L)
                    return@Runnable
                }
                handler.postDelayed(poll, POLL_MS)
            }

            reload.setOnClickListener { view.reload() }
            done.setOnClickListener { finish(clearanceNow()) }
            dialogView.setOnDismissListener { finish(clearanceNow()) }
            continuation.invokeOnCancellation { finish(false) }

            log(mapOf("result" to "showing", "url" to target))
            runCatching { dialogView.show() }
            view.requestFocus()
            view.loadUrl(target)
            handler.postDelayed(poll, POLL_MS)
        }

    /** True si el HTML ya es contenido del catálogo (no el reto). Usado por las pruebas. */
    internal fun pageLooksSolved(rawEval: String?): Boolean {
        val html = runCatching {
            JSONTokener(rawEval ?: "null").nextValue() as? String
        }.getOrNull().orEmpty()
        return html.isNotBlank() && BrowserSiteTransport.looksLikeSiteContent(html)
    }
}
