package com.menorah.cloudyhub

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewParent
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import com.lagradost.cloudstream3.CommonActivity
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

data class CloudyHubRatingSnapshot(
    val canonicalUrl: String,
    val title: String,
    val year: Int?,
    val badges: List<CloudyHubRatingBadge>,
    val plainOverview: String?,
    val logoUrl: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

object CloudyHubRatingRegistry {
    private const val MAX_ENTRIES = 64

    private val byCanonicalPath = object : LinkedHashMap<String, CloudyHubRatingSnapshot>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CloudyHubRatingSnapshot>?): Boolean =
            size > MAX_ENTRIES
    }

    private val byTitleKey = object : LinkedHashMap<String, CloudyHubRatingSnapshot>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CloudyHubRatingSnapshot>?): Boolean =
            size > MAX_ENTRIES
    }

    private val tmdbPathRegex = Regex("""(movie|tv)/(\d+)""", RegexOption.IGNORE_CASE)

    fun normalizeUrlKey(url: String?): String? {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val match = tmdbPathRegex.find(raw)
        if (match != null) {
            return "${match.groupValues[1].lowercase(Locale.ROOT)}/${match.groupValues[2]}"
        }
        return raw.trimEnd('/').lowercase(Locale.ROOT)
    }

    fun normalizeTitleKey(title: String?): String? {
        val clean = title?.trim()?.lowercase(Locale.ROOT)
            ?.replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            ?.trim()
            .orEmpty()
        return clean.takeIf { it.isNotEmpty() }
    }

    @Synchronized
    fun put(snapshot: CloudyHubRatingSnapshot) {
        normalizeUrlKey(snapshot.canonicalUrl)?.let { byCanonicalPath[it] = snapshot }
        normalizeTitleKey(snapshot.title)?.let { byTitleKey[it] = snapshot }
    }

    @Synchronized
    fun find(url: String?, title: String? = null): CloudyHubRatingSnapshot? {
        normalizeUrlKey(url)?.let { key ->
            byCanonicalPath[key]?.let { return it }
        }
        normalizeTitleKey(title)?.let { tKey ->
            byTitleKey[tKey]?.let { return it }
        }
        return null
    }

    @Synchronized
    fun clear() {
        byCanonicalPath.clear()
        byTitleKey.clear()
    }
}

internal object CloudyHubRatingBadges {
    private enum class BadgeArt(val widthDp: Int, val heightDp: Int, val resName: String) {
        IMDB(30, 16, "cloudyhub_rating_imdb"),
        TMDB(22, 16, "cloudyhub_rating_tmdb"),
        TRAKT(16, 16, "cloudyhub_rating_trakt"),
        RT_CERTIFIED_FRESH(23, 23, "cloudyhub_rating_rt_certified_fresh"),
        RT_FRESH(16, 16, "cloudyhub_rating_rt_fresh"),
        RT_ROTTEN(16, 16, "cloudyhub_rating_rt_rotten"),
        AUDIENCE_VERIFIED_HOT(23, 23, "cloudyhub_rating_audience_verified_hot"),
        AUDIENCE_HOT(16, 16, "cloudyhub_rating_audience_hot"),
        AUDIENCE_STALE(16, 16, "cloudyhub_rating_audience_stale"),
        METACRITIC(16, 16, "cloudyhub_rating_metacritic"),
        LETTERBOXD(28, 12, "cloudyhub_rating_letterboxd"),
        MAL(22, 16, "cloudyhub_rating_mal"),
    }

    private val resourcePackages = listOf("com.menorah.cloudyhub", "com.example")
    private val bitmapCache = ConcurrentHashMap<String, Bitmap>()

    @Volatile
    private var pluginResources: Resources? = null

    fun setPluginResources(resources: Resources?) {
        pluginResources = resources
        bitmapCache.clear()
    }

    internal fun expectedResourceNames(): List<String> = BadgeArt.entries.map { it.resName }

    internal fun resolveResourceName(badge: CloudyHubRatingBadge): String = resolveArt(badge).resName

    private fun resolveArt(badge: CloudyHubRatingBadge): BadgeArt = when (badge.source) {
        RatingSource.IMDB -> BadgeArt.IMDB
        RatingSource.TMDB -> BadgeArt.TMDB
        RatingSource.TRAKT -> BadgeArt.TRAKT
        RatingSource.ROTTEN_TOMATOES -> when (badge.variant) {
            RtBadgeVariant.CERTIFIED_FRESH -> BadgeArt.RT_CERTIFIED_FRESH
            RtBadgeVariant.ROTTEN -> BadgeArt.RT_ROTTEN
            else -> BadgeArt.RT_FRESH
        }
        RatingSource.AUDIENCE -> when (badge.variant) {
            RtBadgeVariant.VERIFIED_HOT -> BadgeArt.AUDIENCE_VERIFIED_HOT
            RtBadgeVariant.STALE -> BadgeArt.AUDIENCE_STALE
            else -> BadgeArt.AUDIENCE_HOT
        }
        RatingSource.METACRITIC -> BadgeArt.METACRITIC
        RatingSource.LETTERBOXD -> BadgeArt.LETTERBOXD
        RatingSource.MAL -> BadgeArt.MAL
    }

    fun displaySizePx(badge: CloudyHubRatingBadge, density: Float): Pair<Int, Int> {
        val art = resolveArt(badge)
        return (art.widthDp * density).roundToInt().coerceAtLeast(1) to
            (art.heightDp * density).roundToInt().coerceAtLeast(1)
    }

    fun getBitmap(badge: CloudyHubRatingBadge, density: Float): Bitmap {
        val art = resolveArt(badge)
        val resCacheKey = "res:${art.name}"
        bitmapCache[resCacheKey]?.takeIf { !it.isRecycled }?.let { return it }

        decodeBundledBitmap(art)?.let { bundled ->
            bitmapCache[resCacheKey] = bundled
            return bundled
        }

        // Fallback vector badge only when plugin resources are unavailable (e.g. JVM unit tests)
        val scale = (density * 2f).coerceAtLeast(2f)
        val bmpW = (art.widthDp * scale).roundToInt().coerceAtLeast(16)
        val bmpH = (art.heightDp * scale).roundToInt().coerceAtLeast(16)
        val fallbackKey = "fallback:${art.name}:${bmpW}x$bmpH"
        bitmapCache[fallbackKey]?.takeIf { !it.isRecycled }?.let { return it }

        val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        drawFallbackArt(Canvas(bmp), art, bmpW.toFloat(), bmpH.toFloat())
        bitmapCache[fallbackKey] = bmp
        return bmp
    }

    private fun decodeBundledBitmap(art: BadgeArt): Bitmap? {
        val res = pluginResources ?: return null
        var resId = 0
        for (pkg in resourcePackages) {
            resId = runCatching { res.getIdentifier(art.resName, "drawable", pkg) }.getOrDefault(0)
            if (resId != 0) break
        }
        if (resId == 0) return null
        return runCatching {
            val opts = BitmapFactory.Options().apply {
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeResource(res, resId, opts)
        }.getOrNull()
    }

    private fun drawCenteredText(
        canvas: Canvas,
        text: String,
        cx: Float,
        cy: Float,
        paint: Paint,
    ) {
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        val x = cx - bounds.width() / 2f - bounds.left
        val y = cy + bounds.height() / 2f - bounds.bottom
        canvas.drawText(text, x, y, paint)
    }

    private fun drawFallbackArt(canvas: Canvas, art: BadgeArt, w: Float, h: Float) {
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            color = Color.WHITE
            textSize = h * 0.56f
        }
        val label = when (art) {
            BadgeArt.IMDB -> "IMDb"
            BadgeArt.TMDB -> "TMDB"
            BadgeArt.TRAKT -> "T"
            BadgeArt.RT_CERTIFIED_FRESH, BadgeArt.RT_FRESH, BadgeArt.RT_ROTTEN -> "RT"
            BadgeArt.AUDIENCE_VERIFIED_HOT, BadgeArt.AUDIENCE_HOT, BadgeArt.AUDIENCE_STALE -> "POP"
            BadgeArt.METACRITIC -> "m"
            BadgeArt.LETTERBOXD -> "LB"
            BadgeArt.MAL -> "MAL"
        }
        fillPaint.color = Color.parseColor(
            when (art) {
                BadgeArt.IMDB -> "#F5C518"
                BadgeArt.TMDB -> "#01B4E4"
                BadgeArt.TRAKT -> "#ED1C24"
                BadgeArt.RT_ROTTEN, BadgeArt.AUDIENCE_STALE -> "#0AC855"
                BadgeArt.RT_CERTIFIED_FRESH, BadgeArt.RT_FRESH,
                BadgeArt.AUDIENCE_VERIFIED_HOT, BadgeArt.AUDIENCE_HOT -> "#FA320A"
                BadgeArt.METACRITIC -> "#0B1220"
                BadgeArt.LETTERBOXD -> "#00E054"
                BadgeArt.MAL -> "#2E51A2"
            },
        )
        canvas.drawRoundRect(RectF(0f, 0f, w, h), h * 0.22f, h * 0.22f, fillPaint)
        if (art == BadgeArt.IMDB) {
            textPaint.color = Color.BLACK
        }
        drawCenteredText(canvas, label, w / 2f, h / 2f, textPaint)
    }
}

internal object PanelsGestureObserverBridge {
    @Volatile
    private var initAttempted = false

    @Volatile
    private var observerInstance: Any? = null

    @Volatile
    private var registerMethod: Method? = null

    @Volatile
    private var unregisterMethod: Method? = null

    private fun ensureInit(classLoader: ClassLoader?) {
        if (initAttempted) return
        synchronized(this) {
            if (initAttempted) return
            initAttempted = true
            runCatching {
                val cl = classLoader ?: PanelsGestureObserverBridge::class.java.classLoader
                val providerCls = Class.forName("com.discord.panels.PanelsChildGestureRegionObserver\$Provider", false, cl)
                val getMethod = providerCls.getMethod("get")
                val receiver = if (Modifier.isStatic(getMethod.modifiers)) {
                    null
                } else {
                    providerCls.getField("INSTANCE").get(null)
                }
                val obs = getMethod.invoke(receiver) ?: return
                val obsCls = obs.javaClass
                registerMethod = obsCls.getMethod("register", View::class.java)
                unregisterMethod = obsCls.getMethod("unregister", View::class.java)
                observerInstance = obs
            }
        }
    }

    fun register(view: View) {
        ensureInit(view.context?.classLoader)
        val obs = observerInstance ?: return
        runCatching { registerMethod?.invoke(obs, view) }
    }

    fun unregister(view: View) {
        val obs = observerInstance ?: return
        runCatching { unregisterMethod?.invoke(obs, view) }
    }
}

private class RatingsHorizontalScrollView(context: Context) : HorizontalScrollView(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var gestureLockedHorizontal = false
    private var registeredWithPanels = false

    fun canScrollAnyDirection(): Boolean = canScrollHorizontally(-1) || canScrollHorizontally(1)

    fun refreshPanelGestureRegistration() {
        val shouldRegister = isAttachedToWindow && visibility == View.VISIBLE && canScrollAnyDirection()
        if (shouldRegister) {
            PanelsGestureObserverBridge.register(this)
            registeredWithPanels = true
        } else if (registeredWithPanels) {
            PanelsGestureObserverBridge.unregister(this)
            registeredWithPanels = false
        }
    }

    private fun disallowAllParents(disallow: Boolean) {
        var p: ViewParent? = parent
        while (p != null) {
            p.requestDisallowInterceptTouchEvent(disallow)
            p = p.parent
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post { refreshPanelGestureRegistration() }
    }

    override fun onDetachedFromWindow() {
        if (registeredWithPanels) {
            PanelsGestureObserverBridge.unregister(this)
            registeredWithPanels = false
        }
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        post { refreshPanelGestureRegistration() }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE && registeredWithPanels) {
            PanelsGestureObserverBridge.unregister(this)
            registeredWithPanels = false
        } else if (visibility == View.VISIBLE) {
            post { refreshPanelGestureRegistration() }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                gestureLockedHorizontal = false
                if (canScrollAnyDirection()) {
                    disallowAllParents(true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (canScrollAnyDirection() && !gestureLockedHorizontal) {
                    val dx = abs(ev.x - downX)
                    val dy = abs(ev.y - downY)
                    if (dx > touchSlop && dx >= dy) {
                        gestureLockedHorizontal = true
                        disallowAllParents(true)
                    } else if (dy > touchSlop && dy > dx * 1.15f) {
                        disallowAllParents(false)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                gestureLockedHorizontal = false
                disallowAllParents(false)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && canScrollAnyDirection()) {
            disallowAllParents(true)
        }
        return super.onInterceptTouchEvent(ev)
    }
}

internal object CloudyHubLogoBitmapCache {
    private const val MAX_CACHE = 32
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2)

    private val cache = object : LinkedHashMap<String, Bitmap>(MAX_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean =
            size > MAX_CACHE
    }
    private val failedUrls = Collections.synchronizedSet(HashSet<String>())
    private val inFlight = ConcurrentHashMap<String, MutableList<(Bitmap?) -> Unit>>()

    @Synchronized
    fun getCached(url: String): Bitmap? = cache[url]

    fun isFailed(url: String): Boolean = url in failedUrls

    fun fetchAsync(url: String, onReady: (Bitmap?) -> Unit) {
        getCached(url)?.let {
            onReady(it)
            return
        }
        if (isFailed(url)) {
            onReady(null)
            return
        }

        var shouldStart = false
        val callbacks = inFlight.getOrPut(url) {
            shouldStart = true
            Collections.synchronizedList(mutableListOf())
        }
        callbacks.add(onReady)
        if (!shouldStart) return

        executor.execute {
            val bmp = runCatching { downloadBitmap(url) }.getOrNull()
            if (bmp != null) {
                synchronized(this@CloudyHubLogoBitmapCache) {
                    cache[url] = bmp
                }
            } else {
                failedUrls.add(url)
            }
            val pending = inFlight.remove(url)?.toList().orEmpty()
            mainHandler.post {
                for (cb in pending) {
                    cb(bmp)
                }
            }
        }
    }

    private fun downloadBitmap(urlStr: String): Bitmap? {
        val conn = (URL(urlStr).openConnection() as? HttpURLConnection) ?: return null
        conn.connectTimeout = 8_000
        conn.readTimeout = 8_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        return try {
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > 720) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } finally {
            conn.disconnect()
        }
    }

    @Synchronized
    fun clear() {
        cache.clear()
        failedUrls.clear()
        inFlight.clear()
    }
}

object CloudyHubRatingsOverlayInstaller {
    private const val ROW_TAG = "cloudyhub_nuvio_ratings_row"
    private const val TITLE_LOGO_TAG = "cloudyhub_inline_title_logo"

    @Volatile
    private var appRef: Application? = null

    @Volatile
    private var activityCallbacks: Application.ActivityLifecycleCallbacks? = null

    private val registeredActivities = WeakHashMap<FragmentActivity, FragmentManager.FragmentLifecycleCallbacks>()
    private val hookedTextViews = WeakHashMap<TextView, Boolean>()
    private val hookedLogoObservers = WeakHashMap<View, Boolean>()
    private val inlineLogoRenderedUrls = WeakHashMap<ImageView, String>()

    @Synchronized
    fun install(context: Context) {
        val app = (context as? Application) ?: (context.applicationContext as? Application)
        if (app != null && activityCallbacks == null) {
            appRef = app
            val cb = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    (activity as? FragmentActivity)?.let(::attachToActivity)
                }

                override fun onActivityStarted(activity: Activity) {
                    (activity as? FragmentActivity)?.let(::attachToActivity)
                }

                override fun onActivityResumed(activity: Activity) {
                    (activity as? FragmentActivity)?.let(::attachToActivity)
                }

                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) {
                    (activity as? FragmentActivity)?.let(::detachFromActivity)
                }
            }
            app.registerActivityLifecycleCallbacks(cb)
            activityCallbacks = cb
        }

        val currentActivity = unwrapFragmentActivity(context)
            ?: unwrapFragmentActivity(CommonActivity.activity)
        if (currentActivity != null) {
            currentActivity.runOnUiThread {
                attachToActivity(currentActivity)
            }
        }
    }

    private fun unwrapFragmentActivity(context: Context?): FragmentActivity? {
        var cur = context
        var hops = 0
        while (cur != null && hops < 12) {
            if (cur is FragmentActivity) return cur
            cur = (cur as? ContextWrapper)?.baseContext
            hops++
        }
        return null
    }

    @Synchronized
    fun uninstall() {
        activityCallbacks?.let { cb ->
            appRef?.unregisterActivityLifecycleCallbacks(cb)
        }
        activityCallbacks = null
        appRef = null

        for ((act, fcb) in registeredActivities.entries.toList()) {
            runCatching {
                act.supportFragmentManager.unregisterFragmentLifecycleCallbacks(fcb)
            }
        }
        registeredActivities.clear()
        hookedTextViews.clear()
        hookedLogoObservers.clear()
        inlineLogoRenderedUrls.clear()
        CloudyHubLogoBitmapCache.clear()
        CloudyHubRatingRegistry.clear()
    }

    @Synchronized
    private fun attachToActivity(activity: FragmentActivity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (registeredActivities.containsKey(activity)) return

        val fcb = object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentViewCreated(
                fm: FragmentManager,
                f: Fragment,
                v: View,
                savedInstanceState: Bundle?,
            ) {
                if (!isResultFragment(f, v)) return
                hookResultView(f, v)
            }

            override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
                val view = f.view ?: return
                if (!isResultFragment(f, view)) return
                hookResultView(f, view)
                syncOverlay(f, view)
            }
        }
        activity.supportFragmentManager.registerFragmentLifecycleCallbacks(fcb, true)
        registeredActivities[activity] = fcb
        attachExistingFragments(activity.supportFragmentManager)
    }

    private fun attachExistingFragments(fm: FragmentManager) {
        for (fragment in fm.fragments) {
            val view = fragment.view
            if (view != null && isResultFragment(fragment, view)) {
                hookResultView(fragment, view)
                syncOverlay(fragment, view)
            }
            if (fragment.isAdded) {
                attachExistingFragments(fragment.childFragmentManager)
            }
        }
    }

    @Synchronized
    private fun detachFromActivity(activity: FragmentActivity) {
        val fcb = registeredActivities.remove(activity) ?: return
        runCatching {
            activity.supportFragmentManager.unregisterFragmentLifecycleCallbacks(fcb)
        }
    }

    internal fun isResultClassNameHierarchy(classNames: Sequence<String>): Boolean =
        classNames.any { name ->
            name.contains("ResultFragment", ignoreCase = true) ||
                name.contains("ResultTrailer", ignoreCase = true)
        }

    private fun isResultFragment(fragment: Fragment, rootView: View? = null): Boolean {
        val hierarchy = generateSequence<Class<*>>(fragment.javaClass) { it.superclass }
            .map { it.name }
        if (isResultClassNameHierarchy(hierarchy)) return true
        val view = rootView ?: fragment.view ?: return false
        return findViewByIdName(view, "result_description") != null &&
            findViewByIdName(view, "result_meta_site") != null
    }

    private fun findViewByIdName(root: View, name: String): View? {
        val ctx = root.context ?: return null
        val id = ctx.resources.getIdentifier(name, "id", ctx.packageName)
        if (id == 0) return null
        return root.findViewById(id)
    }

    private fun hookResultView(fragment: Fragment, rootView: View) {
        val argApi = fragment.arguments?.getString("apiName")
        if (argApi != null && !CloudyHubSettings.isSelfProviderName(argApi)) {
            return
        }

        val descView = findViewByIdName(rootView, "result_description") as? TextView ?: return
        if (hookedTextViews[descView] == true) {
            syncOverlay(fragment, rootView)
            return
        }
        hookedTextViews[descView] = true

        val watcher = object : TextWatcher {
            private var applying = false
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (applying) return
                applying = true
                try {
                    syncOverlay(fragment, rootView)
                } finally {
                    applying = false
                }
            }
        }
        descView.addTextChangedListener(watcher)

        val watermarkView = findViewByIdName(rootView, "background_poster_watermark_badge")
            ?: findViewByIdName(rootView, "background_poster_watermark_badge_holder")
        val titleView = findViewByIdName(rootView, "result_title") as? TextView
        attachLogoSyncObserver(watermarkView, fragment, rootView)
        attachLogoSyncObserver(titleView, fragment, rootView)

        rootView.post {
            syncOverlay(fragment, rootView)
        }
    }

    private fun attachLogoSyncObserver(target: View?, fragment: Fragment, rootView: View) {
        if (target == null || hookedLogoObservers[target] == true) return
        hookedLogoObservers[target] = true
        target.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            rootView.post {
                if (fragment.isAdded && fragment.view === rootView) {
                    syncOverlay(fragment, rootView)
                }
            }
        }
    }

    private fun syncOverlay(fragment: Fragment, rootView: View) {
        val descView = findViewByIdName(rootView, "result_description") as? TextView ?: return
        val siteView = findViewByIdName(rootView, "result_meta_site") as? TextView
        val titleView = findViewByIdName(rootView, "result_title") as? TextView
        val watermarkView = findViewByIdName(rootView, "background_poster_watermark_badge")
            ?: findViewByIdName(rootView, "background_poster_watermark_badge_holder")

        val activeApiName = siteView?.text?.toString()?.takeIf { it.isNotBlank() }
            ?: fragment.arguments?.getString("apiName")
        if (!CloudyHubSettings.isSelfProviderName(activeApiName)) {
            hideRatingsRow(rootView)
            hideInlineTitleLogo(rootView, titleView, watermarkView)
            return
        }

        val argUrl = fragment.arguments?.getString("url")
        val titleText = titleView?.text?.toString()?.takeIf { it.isNotBlank() }
            ?: fragment.arguments?.getString("name")
        val snapshot = CloudyHubRatingRegistry.find(argUrl, titleText)

        if (snapshot == null) {
            hideRatingsRow(rootView)
            hideInlineTitleLogo(rootView, titleView, watermarkView)
            return
        }

        if (snapshot.badges.isEmpty()) {
            hideRatingsRow(rootView)
        } else {
            renderRatingsRowAbove(descView, snapshot)
            applyCleanSynopsis(descView, snapshot)
        }

        syncTitleLogoOverlay(fragment, rootView, titleView, watermarkView, snapshot)
    }

    private fun hideInlineTitleLogo(rootView: View, titleView: TextView?, watermarkView: View?) {
        rootView.findViewWithTag<ImageView>(TITLE_LOGO_TAG)?.let { logoIv ->
            logoIv.visibility = View.GONE
        }
        if (titleView != null && watermarkView?.visibility != View.VISIBLE && titleView.visibility != View.VISIBLE) {
            titleView.visibility = View.VISIBLE
        }
    }

    private fun syncTitleLogoOverlay(
        fragment: Fragment,
        rootView: View,
        titleView: TextView?,
        watermarkView: View?,
        snapshot: CloudyHubRatingSnapshot,
    ) {
        val logoUrl = snapshot.logoUrl
        // If native backdrop watermark is visible (e.g. trailers disabled / TV / no trailer), do not duplicate
        if (logoUrl.isNullOrBlank() || titleView == null || watermarkView?.visibility == View.VISIBLE) {
            hideInlineTitleLogo(rootView, titleView, watermarkView)
            return
        }

        val cachedBmp = CloudyHubLogoBitmapCache.getCached(logoUrl)
        if (cachedBmp != null) {
            renderInlineTitleLogo(titleView, logoUrl, cachedBmp)
            return
        }

        hideInlineTitleLogo(rootView, titleView, watermarkView)
        if (!CloudyHubLogoBitmapCache.isFailed(logoUrl)) {
            CloudyHubLogoBitmapCache.fetchAsync(logoUrl) { bmp ->
                if (bmp != null && fragment.isAdded && fragment.view === rootView) {
                    syncOverlay(fragment, rootView)
                }
            }
        }
    }

    private fun renderInlineTitleLogo(titleView: TextView, logoUrl: String, bitmap: Bitmap) {
        val parent = titleView.parent as? ViewGroup ?: return
        val ctx = titleView.context ?: return
        val density = ctx.resources.displayMetrics.density

        val existing = parent.findViewWithTag<ImageView>(TITLE_LOGO_TAG)
        val logoIv = existing ?: ImageView(ctx).apply {
            tag = TITLE_LOGO_TAG
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_START
            maxWidth = dp(density, 230f)
            maxHeight = dp(density, 52f)
            minimumHeight = dp(density, 28f)
            isFocusable = false
            isClickable = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(density, 6f)
            }
        }

        if (inlineLogoRenderedUrls[logoIv] != logoUrl) {
            logoIv.setImageBitmap(bitmap)
            inlineLogoRenderedUrls[logoIv] = logoUrl
        }
        logoIv.contentDescription = titleView.text
        logoIv.visibility = View.VISIBLE

        if (existing == null) {
            val idx = parent.indexOfChild(titleView).coerceAtLeast(0)
            parent.addView(logoIv, idx)
        }

        if (titleView.visibility != View.GONE) {
            titleView.visibility = View.GONE
        }
    }

    private fun findTargetContainerAndIndex(descView: TextView): Pair<ViewGroup, Int>? {
        val directParent = descView.parent as? ViewGroup ?: return null
        // Phone layout wraps result_description inside a FrameLayout within a vertical LinearLayout
        if (directParent is FrameLayout && directParent.parent is LinearLayout) {
            val outer = directParent.parent as LinearLayout
            val idx = outer.indexOfChild(directParent)
            if (idx >= 0) return outer to idx
        }
        // TV layout places result_description directly inside LinearLayout (@id/right_layout)
        val idx = directParent.indexOfChild(descView)
        if (idx >= 0) return directParent to idx
        return null
    }

    private fun hideRatingsRow(rootView: View) {
        rootView.findViewWithTag<View>(ROW_TAG)?.let { existing ->
            existing.visibility = View.GONE
            (existing as? RatingsHorizontalScrollView)?.refreshPanelGestureRegistration()
        }
    }

    private fun renderRatingsRowAbove(descView: TextView, snapshot: CloudyHubRatingSnapshot) {
        val ctx = descView.context ?: return
        val density = ctx.resources.displayMetrics.density
        val (container, anchorIndex) = findTargetContainerAndIndex(descView) ?: return

        val stateSignature = buildString {
            append(snapshot.canonicalUrl)
            append('|')
            append(snapshot.updatedAtMs)
            for (b in snapshot.badges) {
                append('|')
                append(b.source.id)
                append(':')
                append(b.variant.name)
                append(':')
                append(b.formattedValue)
            }
        }

        val existing = container.findViewWithTag<RatingsHorizontalScrollView>(ROW_TAG)
        val existingInner = existing?.getChildAt(0)
        if (existing != null && existingInner?.tag == stateSignature) {
            existing.visibility = View.VISIBLE
            existing.post { existing.refreshPanelGestureRegistration() }
            return
        }

        val rowScroll = existing ?: RatingsHorizontalScrollView(ctx).apply {
            tag = ROW_TAG
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isFocusable = false
            isFocusableInTouchMode = false
            isClickable = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(density, 8f)
                bottomMargin = dp(density, 6f)
            }
        }

        rowScroll.visibility = View.VISIBLE
        rowScroll.removeAllViews()

        val innerRow = LinearLayout(ctx).apply {
            tag = stateSignature
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
            isFocusableInTouchMode = false
            setPadding(0, 0, dp(density, 8f), 0)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            minimumHeight = dp(density, 24f)
        }

        val badges = snapshot.badges
        for (i in badges.indices) {
            val badge = badges[i]
            val itemLayout = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (i < badges.lastIndex) {
                        marginEnd = dp(density, 11f)
                    }
                }
            }

            val (wPx, hPx) = CloudyHubRatingBadges.displaySizePx(badge, density)
            val iconView = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(CloudyHubRatingBadges.getBitmap(badge, density))
                contentDescription = badge.source.displayName
                isFocusable = false
                layoutParams = LinearLayout.LayoutParams(wPx, hPx)
            }

            val valueTv = TextView(ctx).apply {
                text = badge.formattedValue
                setTextColor(Color.parseColor(badge.source.valueColorHex))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
                includeFontPadding = false
                maxLines = 1
                isFocusable = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginStart = dp(density, 4f)
                }
            }

            itemLayout.addView(iconView)
            itemLayout.addView(valueTv)
            innerRow.addView(itemLayout)
        }

        rowScroll.addView(innerRow)

        if (existing == null) {
            container.addView(rowScroll, anchorIndex.coerceAtLeast(0))
        }
        rowScroll.post { rowScroll.refreshPanelGestureRegistration() }
    }

    private fun applyCleanSynopsis(descView: TextView, snapshot: CloudyHubRatingSnapshot) {
        val clean = snapshot.plainOverview?.trim().orEmpty()
        val current = descView.text?.toString()?.trim().orEmpty()
        if (clean.isEmpty()) {
            if (descView.visibility != View.GONE) {
                descView.text = ""
                descView.visibility = View.GONE
            }
            return
        }
        if (descView.visibility != View.VISIBLE) {
            descView.visibility = View.VISIBLE
        }
        if (current != clean) {
            descView.text = clean
        }
    }

    private fun dp(density: Float, value: Float): Int = (value * density).roundToInt().coerceAtLeast(1)
}
