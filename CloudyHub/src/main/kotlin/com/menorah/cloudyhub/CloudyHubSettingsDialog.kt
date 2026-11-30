package com.menorah.cloudyhub

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

internal object CloudyHubSettingsDialog {

    private val BG_ROOT = Color.parseColor("#0B1120")
    private val BG_CARD = Color.parseColor("#131C2E")
    private val BG_INPUT = Color.parseColor("#1B253A")
    private val BG_CHIP_OFF = Color.parseColor("#1E293B")
    private val BG_CHIP_ON = Color.parseColor("#0284C7")
    private val BG_ACCENT = Color.parseColor("#0EA5E9")
    private val BG_SUCCESS = Color.parseColor("#16A34A")
    private val BG_DANGER = Color.parseColor("#7F1D1D")
    private val BG_MUTED = Color.parseColor("#334155")
    private val BORDER_CARD = Color.parseColor("#24324B")
    private val BORDER_FOCUS = Color.parseColor("#38BDF8")
    private val TEXT_PRIMARY = Color.parseColor("#F8FAFC")
    private val TEXT_SECONDARY = Color.parseColor("#94A3B8")
    private val TEXT_ACCENT = Color.parseColor("#38BDF8")

    fun show(
        context: Context,
        configStore: CloudyHubConfigStore,
        aggregator: CloudyHubAggregator,
        onSaved: (CloudyHubSettings) -> Unit,
    ) {
        val activity = findActivity(context) ?: run {
            Toast.makeText(context, "No se pudo abrir la ventana de ajustes.", Toast.LENGTH_SHORT).show()
            return
        }

        activity.runOnUiThread {
            val discovered = aggregator.discoverInstalledProviders()
            var working = configStore.read().syncDiscoveredProviders(discovered.map { it.name })
            var orderedProviderNames = working.orderedProviders(discovered.map { it.name }).toMutableList()
            val selectedProviders = LinkedHashSet<String>().apply {
                for (name in orderedProviderNames) {
                    if (working.isProviderSelected(name)) add(name)
                }
            }
            var autoIncludeNew = working.autoIncludeNewProviders
            var timeoutSec = working.normalizedTimeoutSec()

            val selectedServices = LinkedHashSet(working.enabledServices)
            val selectedCategories = LinkedHashSet(working.enabledCategories)

            var allowLatino = working.allowLatino
            var allowCastellano = working.allowCastellano
            var allowSubtitled = working.allowSubtitled
            var allowEnglish = working.allowEnglish
            var allowUntagged = working.allowUntagged
            var preferredAudio = working.preferredAudioEnum()

            var selectedLang = working.normalizedLanguage()
            var selectedRegion = working.normalizedRegion()
            var showMdblistBadges = working.showMdblistBadges
            var showTitleLogos = working.showTitleLogos
            var showTrailers = working.showTrailers
            var primaryScore = working.primaryScoreEnum()

            val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

            val root = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(BG_ROOT)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }

            // Header bar
            val header = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(BG_CARD)
                val p = dp(activity, 14)
                setPadding(p, p, p, dp(activity, 10))
            }
            header.addView(
                TextView(activity).apply {
                    text = "CloudyHub · Ajustes"
                    setTextColor(TEXT_PRIMARY)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                    setTypeface(typeface, Typeface.BOLD)
                },
            )
            header.addView(
                TextView(activity).apply {
                    text = "Meta-catálogo TMDB + MDBList · Canales por plataforma · Fuentes desde tus complementos instalados"
                    setTextColor(TEXT_SECONDARY)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(0, dp(activity, 3), 0, 0)
                },
            )
            root.addView(header)

            val scroll = ScrollView(activity).apply {
                isFillViewport = true
                isFocusable = false
                descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f,
                )
            }

            val body = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                val p = dp(activity, 14)
                setPadding(p, dp(activity, 10), p, dp(activity, 16))
            }

            // ── SECTION 1: INSTALLED SOURCES ───────────────────────────────────────────
            val sourcesSection = buildCollapsibleCard(
                activity,
                title = "1. Fuentes instaladas (${selectedProviders.size}/${discovered.size} activas)",
                subtitle = "Elige qué complementos instalados en CloudStream se consultarán para buscar enlaces y su orden de prioridad.",
                expandedInitially = true,
            )
            val sourcesTitleTv = sourcesSection.headerTitle
            val sourcesContent = sourcesSection.content
            val providerListContainer = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = topMargin(activity, 8)
            }

            val discoveredByName = discovered.associateBy { it.name }

            fun updateSourcesHeader() {
                sourcesTitleTv.text = "1. Fuentes instaladas (${selectedProviders.size}/${discovered.size} activas)"
            }

            lateinit var renderProviderRows: () -> Unit
            renderProviderRows = {
                providerListContainer.removeAllViews()
                if (orderedProviderNames.isEmpty()) {
                    providerListContainer.addView(
                        TextView(activity).apply {
                            text = "No se detectaron otros complementos de sitios instalados todavía.\n" +
                                "Instala complementos (ej. SoloLatino, GnulaHD, AnimeOnlineNinja, PelishaxPro, HDFull) y vuelve aquí para activarlos o desactivarlos."
                            setTextColor(TEXT_SECONDARY)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                            setPadding(dp(activity, 4), dp(activity, 8), dp(activity, 4), dp(activity, 4))
                        },
                    )
                } else {
                    for ((index, pName) in orderedProviderNames.withIndex()) {
                        val info = discoveredByName[pName] ?: continue
                        val isOn = pName in selectedProviders

                        val row = LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = roundedBox(
                                color = if (isOn) Color.parseColor("#17253D") else Color.parseColor("#111827"),
                                border = if (isOn) Color.parseColor("#0284C7") else BORDER_CARD,
                                radiusPx = dp(activity, 8).toFloat(),
                            )
                            val hp = dp(activity, 10)
                            val vp = dp(activity, 8)
                            setPadding(hp, vp, hp, vp)
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            ).apply {
                                bottomMargin = dp(activity, 6)
                            }
                        }

                        val toggleBtn = pillButton(
                            activity,
                            if (isOn) "✓" else " ",
                            if (isOn) BG_CHIP_ON else BG_CHIP_OFF,
                            radiusDp = 6,
                            padHDp = 10,
                            padVDp = 6,
                        ).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                dp(activity, 38),
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            ).apply {
                                marginEnd = dp(activity, 8)
                            }
                            setOnClickListener {
                                if (pName in selectedProviders) selectedProviders.remove(pName) else selectedProviders.add(pName)
                                updateSourcesHeader()
                                renderProviderRows()
                            }
                        }

                        val caps = buildList {
                            if (info.supportsMovies) add("Pelis")
                            if (info.supportsSeries) add("Series")
                            if (info.supportsAnime) add("Anime")
                        }.joinToString(" · ")

                        val labelCol = LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            isClickable = true
                            isFocusable = true
                            setOnClickListener { toggleBtn.performClick() }
                        }
                        labelCol.addView(
                            TextView(activity).apply {
                                text = "${info.name}  [${info.lang.uppercase()}]"
                                setTextColor(if (isOn) TEXT_PRIMARY else TEXT_SECONDARY)
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                                setTypeface(typeface, Typeface.BOLD)
                            },
                        )
                        if (caps.isNotEmpty()) {
                            labelCol.addView(
                                TextView(activity).apply {
                                    text = caps
                                    setTextColor(TEXT_SECONDARY)
                                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                                },
                            )
                        }

                        val upBtn = pillButton(activity, "▲", BG_MUTED, radiusDp = 6, padHDp = 8, padVDp = 5).apply {
                            isEnabled = index > 0
                            alpha = if (index > 0) 1f else 0.35f
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            ).apply { marginEnd = dp(activity, 4) }
                            setOnClickListener {
                                if (index > 0) {
                                    val tmp = orderedProviderNames[index - 1]
                                    orderedProviderNames[index - 1] = orderedProviderNames[index]
                                    orderedProviderNames[index] = tmp
                                    renderProviderRows()
                                }
                            }
                        }

                        val downBtn = pillButton(activity, "▼", BG_MUTED, radiusDp = 6, padHDp = 8, padVDp = 5).apply {
                            isEnabled = index < orderedProviderNames.lastIndex
                            alpha = if (index < orderedProviderNames.lastIndex) 1f else 0.35f
                            setOnClickListener {
                                if (index < orderedProviderNames.lastIndex) {
                                    val tmp = orderedProviderNames[index + 1]
                                    orderedProviderNames[index + 1] = orderedProviderNames[index]
                                    orderedProviderNames[index] = tmp
                                    renderProviderRows()
                                }
                            }
                        }

                        row.addView(toggleBtn)
                        row.addView(labelCol)
                        row.addView(upBtn)
                        row.addView(downBtn)
                        providerListContainer.addView(row)
                    }
                }
            }

            // Quick source filter actions
            val srcActionsRow = horizontalWrapRow(activity)
            srcActionsRow.addView(
                pillButton(activity, "✓ Todos", BG_MUTED, padHDp = 10, padVDp = 6).apply {
                    setOnClickListener {
                        selectedProviders.addAll(orderedProviderNames)
                        updateSourcesHeader()
                        renderProviderRows()
                    }
                },
            )
            srcActionsRow.addView(
                pillButton(activity, "✗ Ninguno", BG_MUTED, padHDp = 10, padVDp = 6).apply {
                    setOnClickListener {
                        selectedProviders.clear()
                        updateSourcesHeader()
                        renderProviderRows()
                    }
                },
            )
            srcActionsRow.addView(
                pillButton(activity, "🇲🇽 Solo MX / ES", BG_MUTED, padHDp = 10, padVDp = 6).apply {
                    setOnClickListener {
                        selectedProviders.clear()
                        discovered.filter {
                            it.lang.equals("mx", true) ||
                                it.lang.equals("es", true) ||
                                it.lang.equals("es-419", true) ||
                                it.lang.equals("la", true)
                        }.forEach { selectedProviders.add(it.name) }
                        updateSourcesHeader()
                        renderProviderRows()
                    }
                },
            )
            srcActionsRow.addView(
                pillButton(activity, "A-Z Orden", BG_MUTED, padHDp = 10, padVDp = 6).apply {
                    setOnClickListener {
                        orderedProviderNames = orderedProviderNames.sortedBy { it.lowercase() }.toMutableList()
                        renderProviderRows()
                    }
                },
            )
            sourcesContent.addView(srcActionsRow)

            // Auto-include new providers & timeout
            val srcMetaRow = horizontalWrapRow(activity)
            lateinit var autoIncludeBtn: Button
            autoIncludeBtn = pillButton(
                activity,
                if (autoIncludeNew) "Nuevos complementos: Auto ON" else "Nuevos complementos: Auto OFF",
                if (autoIncludeNew) BG_CHIP_ON else BG_CHIP_OFF,
                padHDp = 10,
                padVDp = 6,
            ).apply {
                setOnClickListener {
                    autoIncludeNew = !autoIncludeNew
                    text = if (autoIncludeNew) "Nuevos complementos: Auto ON" else "Nuevos complementos: Auto OFF"
                    background = selectablePill(activity, if (autoIncludeNew) BG_CHIP_ON else BG_CHIP_OFF, 8)
                }
            }
            srcMetaRow.addView(autoIncludeBtn)

            val timeoutChoices = listOf(6, 10, 15, 20)
            val timeoutBtns = mutableListOf<Pair<Int, Button>>()
            for (sec in timeoutChoices) {
                val b = pillButton(
                    activity,
                    "Espera ${sec}s",
                    if (timeoutSec == sec) BG_CHIP_ON else BG_CHIP_OFF,
                    padHDp = 9,
                    padVDp = 6,
                )
                timeoutBtns.add(sec to b)
                srcMetaRow.addView(b)
            }
            for ((sec, b) in timeoutBtns) {
                b.setOnClickListener {
                    timeoutSec = sec
                    for ((s2, b2) in timeoutBtns) {
                        b2.background = selectablePill(activity, if (s2 == timeoutSec) BG_CHIP_ON else BG_CHIP_OFF, 8)
                    }
                }
            }
            sourcesContent.addView(srcMetaRow)
            sourcesContent.addView(providerListContainer)
            renderProviderRows()
            body.addView(sourcesSection.card)

            // ── SECTION 2: STREAMING SERVICE PROVIDERS (ALTERNATIVE A) ─────────────────
            val servicesSection = buildCollapsibleCard(
                activity,
                title = "2. Canales por plataforma de streaming (${selectedServices.size}/${StreamingService.entries.size})",
                subtitle = "Activa proveedores independientes en tu inicio para Netflix, Disney+, Max, Prime Video, Apple TV+, Paramount+, Crunchyroll, etc.",
                expandedInitially = true,
            )
            val svcTitleTv = servicesSection.headerTitle
            val svcContent = servicesSection.content

            fun updateServicesHeader() {
                svcTitleTv.text = "2. Canales por plataforma de streaming (${selectedServices.size}/${StreamingService.entries.size})"
            }

            val svcButtons = mutableMapOf<StreamingService, Button>()
            val svcGrid = horizontalWrapRow(activity)
            for (svc in StreamingService.entries) {
                val isOn = svc.id in selectedServices
                val btn = pillButton(
                    activity,
                    (if (isOn) "✓ " else "") + svc.displayName,
                    if (isOn) BG_CHIP_ON else BG_CHIP_OFF,
                    padHDp = 11,
                    padVDp = 7,
                )
                svcButtons[svc] = btn
                btn.setOnClickListener {
                    if (svc.id in selectedServices) selectedServices.remove(svc.id) else selectedServices.add(svc.id)
                    val active = svc.id in selectedServices
                    btn.text = (if (active) "✓ " else "") + svc.displayName
                    btn.background = selectablePill(activity, if (active) BG_CHIP_ON else BG_CHIP_OFF, 8)
                    updateServicesHeader()
                }
                svcGrid.addView(btn)
            }

            val svcQuickRow = horizontalWrapRow(activity)
            svcQuickRow.addView(
                pillButton(activity, "✓ Todos", BG_MUTED, padHDp = 10, padVDp = 6).apply {
                    setOnClickListener {
                        selectedServices.addAll(StreamingService.allIds())
                        svcButtons.forEach { (svc, b) ->
                            b.text = "✓ ${svc.displayName}"
                            b.background = selectablePill(activity, BG_CHIP_ON, 8)
                        }
                        updateServicesHeader()
                    }
                },
            )
            svcQuickRow.addView(
                pillButton(activity, "Solo recomendados", BG_MUTED, padHDp = 10, padVDp = 6).apply {
                    setOnClickListener {
                        selectedServices.clear()
                        selectedServices.addAll(StreamingService.defaultEnabledIds())
                        svcButtons.forEach { (svc, b) ->
                            val on = svc.id in selectedServices
                            b.text = (if (on) "✓ " else "") + svc.displayName
                            b.background = selectablePill(activity, if (on) BG_CHIP_ON else BG_CHIP_OFF, 8)
                        }
                        updateServicesHeader()
                    }
                },
            )
            svcQuickRow.addView(
                pillButton(activity, "✗ Ninguno (Solo CloudyHub General)", BG_MUTED, padHDp = 10, padVDp = 6).apply {
                    setOnClickListener {
                        selectedServices.clear()
                        svcButtons.forEach { (svc, b) ->
                            b.text = svc.displayName
                            b.background = selectablePill(activity, BG_CHIP_OFF, 8)
                        }
                        updateServicesHeader()
                    }
                },
            )
            svcContent.addView(svcQuickRow)
            svcContent.addView(svcGrid)
            body.addView(servicesSection.card)

            // ── SECTION 3: HOME CATEGORIES ─────────────────────────────────────────────
            val catSection = buildCollapsibleCard(
                activity,
                title = "3. Categorías en CloudyHub General (${selectedCategories.size}/${HomeCategory.entries.size})",
                subtitle = "Elige las filas dinámicas del inicio (Estrenos, Populares, Acción, Terror, Románticas, Anime, etc.).",
                expandedInitially = false,
            )
            val catTitleTv = catSection.headerTitle
            val catContent = catSection.content

            fun updateCatHeader() {
                catTitleTv.text = "3. Categorías en CloudyHub General (${selectedCategories.size}/${HomeCategory.entries.size})"
            }

            val catButtons = mutableMapOf<HomeCategory, Button>()
            val catGrid = horizontalWrapRow(activity)
            for (cat in HomeCategory.entries) {
                val on = cat.id in selectedCategories
                val btn = pillButton(
                    activity,
                    (if (on) "✓ " else "") + cat.label,
                    if (on) BG_CHIP_ON else BG_CHIP_OFF,
                    padHDp = 10,
                    padVDp = 6,
                )
                catButtons[cat] = btn
                btn.setOnClickListener {
                    if (cat.id in selectedCategories) {
                        if (selectedCategories.size > 1) {
                            selectedCategories.remove(cat.id)
                        } else {
                            Toast.makeText(activity, "Deja al menos 1 categoría activa.", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        selectedCategories.add(cat.id)
                    }
                    val active = cat.id in selectedCategories
                    btn.text = (if (active) "✓ " else "") + cat.label
                    btn.background = selectablePill(activity, if (active) BG_CHIP_ON else BG_CHIP_OFF, 8)
                    updateCatHeader()
                }
                catGrid.addView(btn)
            }

            fun applyCategoryPreset(ids: Set<String>) {
                selectedCategories.clear()
                selectedCategories.addAll(ids)
                catButtons.forEach { (cat, b) ->
                    val on = cat.id in selectedCategories
                    b.text = (if (on) "✓ " else "") + cat.label
                    b.background = selectablePill(activity, if (on) BG_CHIP_ON else BG_CHIP_OFF, 8)
                }
                updateCatHeader()
            }

            val catQuickRow = horizontalWrapRow(activity)
            catQuickRow.addView(
                pillButton(activity, "✓ Todas", BG_MUTED, padHDp = 10, padVDp = 6).apply {
                    setOnClickListener { applyCategoryPreset(HomeCategory.allIds()) }
                },
            )
            catQuickRow.addView(
                pillButton(activity, "Recomendadas", BG_MUTED, padHDp = 10, padVDp = 6).apply {
                    setOnClickListener { applyCategoryPreset(HomeCategory.defaultEnabledIds()) }
                },
            )
            catQuickRow.addView(
                pillButton(activity, "Mínimas (5)", BG_MUTED, padHDp = 10, padVDp = 6).apply {
                    setOnClickListener { applyCategoryPreset(HomeCategory.minimalIds()) }
                },
            )
            catContent.addView(catQuickRow)
            catContent.addView(catGrid)
            body.addView(catSection.card)

            // ── SECTION 4: AUDIO FILTER & PRIORITY ─────────────────────────────────────
            val audioSection = buildCollapsibleCard(
                activity,
                title = "4. Filtro y prioridad de audio",
                subtitle = "Filtra enlaces según el idioma detectado y ordena tus preferidos al inicio.",
                expandedInitially = false,
            )
            val audioContent = audioSection.content
            audioContent.addView(sectionLabel(activity, "Idiomas permitidos:"))
            val allowAudioRow = horizontalWrapRow(activity)

            fun addAudioToggle(label: String, initial: Boolean, onChange: (Boolean) -> Unit) {
                var state = initial
                val btn = pillButton(
                    activity,
                    (if (state) "✓ " else "✗ ") + label,
                    if (state) BG_CHIP_ON else BG_CHIP_OFF,
                    padHDp = 10,
                    padVDp = 6,
                )
                btn.setOnClickListener {
                    state = !state
                    onChange(state)
                    btn.text = (if (state) "✓ " else "✗ ") + label
                    btn.background = selectablePill(activity, if (state) BG_CHIP_ON else BG_CHIP_OFF, 8)
                }
                allowAudioRow.addView(btn)
            }
            addAudioToggle("Latino", allowLatino) { allowLatino = it }
            addAudioToggle("Castellano / Español", allowCastellano) { allowCastellano = it }
            addAudioToggle("Subtitulado", allowSubtitled) { allowSubtitled = it }
            addAudioToggle("Inglés", allowEnglish) { allowEnglish = it }
            addAudioToggle("Sin etiqueta", allowUntagged) { allowUntagged = it }
            audioContent.addView(allowAudioRow)

            audioContent.addView(sectionLabel(activity, "Orden de prioridad:"))
            val prefAudioRow = horizontalWrapRow(activity)
            val prefAudioBtns = mutableMapOf<PreferredAudio, Button>()
            for (pa in PreferredAudio.entries) {
                val b = pillButton(
                    activity,
                    pa.label,
                    if (preferredAudio == pa) BG_CHIP_ON else BG_CHIP_OFF,
                    padHDp = 10,
                    padVDp = 6,
                )
                prefAudioBtns[pa] = b
                b.setOnClickListener {
                    preferredAudio = pa
                    prefAudioBtns.forEach { (p2, b2) ->
                        b2.background = selectablePill(activity, if (p2 == preferredAudio) BG_CHIP_ON else BG_CHIP_OFF, 8)
                    }
                }
                prefAudioRow.addView(b)
            }
            audioContent.addView(prefAudioRow)
            body.addView(audioSection.card)

            // ── SECTION 5: TMDB, LOGOS, TRAILERS & MDBLIST ─────────────────────────────
            val apiSection = buildCollapsibleCard(
                activity,
                title = "5. TMDB, Logos, Tráilers y MDBList",
                subtitle = "Personaliza tu clave de TMDB, idioma/región, logos estilizados (ClearLogo), tráilers y barra de calificaciones de IMDb, Rotten Tomatoes, Metacritic y Letterboxd.",
                expandedInitially = false,
            )
            val apiContent = apiSection.content

            apiContent.addView(sectionLabel(activity, "TMDB API Key v3 (deja por defecto si no tienes una propia):"))
            val tmdbInput = styledInput(
                activity,
                hint = "TMDB API Key v3",
                initial = working.tmdbApiKey,
            )
            apiContent.addView(tmdbInput)
            val resetTmdbRow = horizontalWrapRow(activity)
            resetTmdbRow.addView(
                pillButton(activity, "Usar clave TMDB base", BG_MUTED, padHDp = 10, padVDp = 6).apply {
                    setOnClickListener {
                        tmdbInput.setText(CloudyHubSettings.DEFAULT_TMDB_API_KEY)
                    }
                },
            )
            apiContent.addView(resetTmdbRow)

            apiContent.addView(sectionLabel(activity, "Idioma de TMDB:"))
            val langRow = horizontalWrapRow(activity)
            val langChoices = listOf("es-MX" to "Español Latino (es-MX)", "es-ES" to "Español España (es-ES)", "en-US" to "English (en-US)")
            val langBtns = mutableMapOf<String, Button>()
            for ((code, lbl) in langChoices) {
                val b = pillButton(activity, lbl, if (selectedLang == code) BG_CHIP_ON else BG_CHIP_OFF, padHDp = 10, padVDp = 6)
                langBtns[code] = b
                b.setOnClickListener {
                    selectedLang = code
                    langBtns.forEach { (c2, b2) ->
                        b2.background = selectablePill(activity, if (c2 == selectedLang) BG_CHIP_ON else BG_CHIP_OFF, 8)
                    }
                }
                langRow.addView(b)
            }
            apiContent.addView(langRow)

            apiContent.addView(sectionLabel(activity, "Región para catálogos de plataformas (Watch Region):"))
            val regRow = horizontalWrapRow(activity)
            val regChoices = listOf("MX", "AR", "CO", "CL", "ES", "US")
            val regBtns = mutableMapOf<String, Button>()
            for (rCode in regChoices) {
                val b = pillButton(activity, rCode, if (selectedRegion == rCode) BG_CHIP_ON else BG_CHIP_OFF, padHDp = 10, padVDp = 6)
                regBtns[rCode] = b
                b.setOnClickListener {
                    selectedRegion = rCode
                    regBtns.forEach { (r2, b2) ->
                        b2.background = selectablePill(activity, if (r2 == selectedRegion) BG_CHIP_ON else BG_CHIP_OFF, 8)
                    }
                }
                regRow.addView(b)
            }
            apiContent.addView(regRow)

            apiContent.addView(sectionLabel(activity, "MDBList API Key (opcional · gratis en mdblist.com/preferences):"))
            val mdbInput = styledInput(
                activity,
                hint = "Pega tu MDBList API Key aquí (opcional)",
                initial = working.mdblistApiKey,
            )
            apiContent.addView(mdbInput)

            apiContent.addView(sectionLabel(activity, "Apariencia en inicio y ficha de títulos:"))
            val mdbToggleRow = horizontalWrapRow(activity)

            fun addVisualToggle(
                onLabel: String,
                offLabel: String,
                initial: Boolean,
                onChange: (Boolean) -> Unit,
            ) {
                var state = initial
                val btn = pillButton(
                    activity,
                    if (state) onLabel else offLabel,
                    if (state) BG_CHIP_ON else BG_CHIP_OFF,
                    padHDp = 10,
                    padVDp = 6,
                )
                btn.setOnClickListener {
                    state = !state
                    onChange(state)
                    btn.text = if (state) onLabel else offLabel
                    btn.background = selectablePill(activity, if (state) BG_CHIP_ON else BG_CHIP_OFF, 8)
                }
                mdbToggleRow.addView(btn)
            }

            addVisualToggle(
                onLabel = "✓ Logos estilizados de títulos (ClearLogo)",
                offLabel = "✗ Ocultar logos de títulos (solo texto)",
                initial = showTitleLogos,
            ) { showTitleLogos = it }

            addVisualToggle(
                onLabel = "✓ Tráilers activos en ficha del título",
                offLabel = "✗ Desactivar tráilers en ficha del título",
                initial = showTrailers,
            ) { showTrailers = it }

            addVisualToggle(
                onLabel = "✓ Mostrar barra visual de ratings (estilo Nuvio)",
                offLabel = "✗ Ocultar barra de ratings",
                initial = showMdblistBadges,
            ) { showMdblistBadges = it }

            apiContent.addView(mdbToggleRow)

            apiContent.addView(sectionLabel(activity, "Puntuación principal en la tarjeta:"))
            val scoreRow = horizontalWrapRow(activity)
            val scoreBtns = mutableMapOf<PrimaryScoreSource, Button>()
            for (src in PrimaryScoreSource.entries) {
                val b = pillButton(activity, src.label, if (primaryScore == src) BG_CHIP_ON else BG_CHIP_OFF, padHDp = 9, padVDp = 6)
                scoreBtns[src] = b
                b.setOnClickListener {
                    primaryScore = src
                    scoreBtns.forEach { (s2, b2) ->
                        b2.background = selectablePill(activity, if (s2 == primaryScore) BG_CHIP_ON else BG_CHIP_OFF, 8)
                    }
                }
                scoreRow.addView(b)
            }
            apiContent.addView(scoreRow)
            body.addView(apiSection.card)

            scroll.addView(body)
            root.addView(scroll)

            // Sticky footer actions
            val footer = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(BG_CARD)
                val p = dp(activity, 12)
                setPadding(p, p, p, p)
            }

            val saveBtn = pillButton(activity, "Guardar y aplicar", BG_SUCCESS, padHDp = 14, padVDp = 10).apply {
                setTypeface(typeface, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(activity, 8)
                }
            }
            val resetBtn = pillButton(activity, "Restablecer", BG_DANGER, padHDp = 12, padVDp = 10).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(activity, 8) }
            }
            val closeBtn = pillButton(activity, "Cerrar", BG_MUTED, padHDp = 12, padVDp = 10)

            saveBtn.setOnClickListener {
                val updated = CloudyHubSettings(
                    tmdbApiKey = tmdbInput.text?.toString().orEmpty(),
                    tmdbLanguage = selectedLang,
                    tmdbRegion = selectedRegion,
                    mdblistApiKey = mdbInput.text?.toString().orEmpty(),
                    mdblistPrimaryScore = primaryScore.id,
                    showMdblistBadges = showMdblistBadges,
                    showTitleLogos = showTitleLogos,
                    showTrailers = showTrailers,
                    enabledCategories = selectedCategories.toSet(),
                    enabledServices = selectedServices.toSet(),
                    allowLatino = allowLatino,
                    allowCastellano = allowCastellano,
                    allowSubtitled = allowSubtitled,
                    allowEnglish = allowEnglish,
                    allowUntagged = allowUntagged,
                    preferredAudio = preferredAudio.id,
                    autoIncludeNewProviders = autoIncludeNew,
                    knownProviders = (working.knownProviders + orderedProviderNames).toSet(),
                    enabledProviders = selectedProviders.toSet(),
                    providerOrder = orderedProviderNames.toList(),
                    perProviderTimeoutSec = timeoutSec,
                ).normalized()

                configStore.save(updated)
                onSaved(updated)
                Toast.makeText(activity, "Ajustes de CloudyHub guardados y aplicados.", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }

            resetBtn.setOnClickListener {
                configStore.resetToDefaults()
                val fresh = configStore.read()
                onSaved(fresh)
                Toast.makeText(activity, "Ajustes restablecidos a los valores iniciales.", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }

            closeBtn.setOnClickListener { dialog.dismiss() }

            footer.addView(saveBtn)
            footer.addView(resetBtn)
            footer.addView(closeBtn)
            root.addView(footer)

            dialog.setContentView(root)
            dialog.window?.apply {
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
            dialog.show()
            saveBtn.requestFocus()
        }
    }

    private data class CollapsibleSection(
        val card: LinearLayout,
        val headerTitle: TextView,
        val content: LinearLayout,
    )

    private fun buildCollapsibleCard(
        activity: Activity,
        title: String,
        subtitle: String,
        expandedInitially: Boolean,
    ): CollapsibleSection {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBox(BG_CARD, BORDER_CARD, dp(activity, 12).toFloat())
            val p = dp(activity, 12)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(activity, 10)
            }
        }

        var expanded = expandedInitially
        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
        }
        val titleTv = TextView(activity).apply {
            text = title
            setTextColor(TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val arrowTv = TextView(activity).apply {
            text = if (expanded) "▾" else "▸"
            setTextColor(TEXT_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(activity, 8), 0, 0, 0)
        }
        headerRow.addView(titleTv)
        headerRow.addView(arrowTv)

        val subtitleTv = TextView(activity).apply {
            text = subtitle
            setTextColor(TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(activity, 4), 0, dp(activity, 6))
        }

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (expanded) View.VISIBLE else View.GONE
        }

        headerRow.setOnClickListener {
            expanded = !expanded
            content.visibility = if (expanded) View.VISIBLE else View.GONE
            arrowTv.text = if (expanded) "▾" else "▸"
        }

        card.addView(headerRow)
        card.addView(subtitleTv)
        card.addView(content)
        return CollapsibleSection(card, titleTv, content)
    }

    private fun sectionLabel(activity: Activity, text: String): TextView =
        TextView(activity).apply {
            this.text = text
            setTextColor(TEXT_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(activity, 10), 0, dp(activity, 4))
        }

    private fun styledInput(
        activity: Activity,
        hint: String,
        initial: String,
    ): EditText = EditText(activity).apply {
        this.hint = hint
        setText(initial)
        setTextColor(TEXT_PRIMARY)
        setHintTextColor(TEXT_SECONDARY)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        isSingleLine = true
        background = roundedBox(BG_INPUT, BORDER_CARD, dp(activity, 8).toFloat())
        val hp = dp(activity, 10)
        val vp = dp(activity, 9)
        setPadding(hp, vp, hp, vp)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }

    private fun horizontalWrapRow(activity: Activity): WrapLayout =
        WrapLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(activity, 4)
            }
        }

    private fun pillButton(
        activity: Activity,
        label: String,
        bgColor: Int,
        radiusDp: Int = 8,
        padHDp: Int = 10,
        padVDp: Int = 7,
    ): Button = Button(activity).apply {
        text = label
        isAllCaps = false
        setTextColor(TEXT_PRIMARY)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        minHeight = 0
        minimumHeight = 0
        minWidth = 0
        minimumWidth = 0
        isFocusable = true
        isFocusableInTouchMode = false
        background = selectablePill(activity, bgColor, radiusDp)
        setPadding(dp(activity, padHDp), dp(activity, padVDp), dp(activity, padHDp), dp(activity, padVDp))
    }

    private fun selectablePill(context: Context, baseColor: Int, radiusDp: Int): StateListDrawable {
        val radius = dp(context, radiusDp).toFloat()
        val focused = GradientDrawable().apply {
            setColor(baseColor)
            cornerRadius = radius
            setStroke(3, BORDER_FOCUS)
        }
        val pressed = GradientDrawable().apply {
            setColor(BG_ACCENT)
            cornerRadius = radius
            setStroke(2, Color.WHITE)
        }
        val normal = GradientDrawable().apply {
            setColor(baseColor)
            cornerRadius = radius
            setStroke(1, BORDER_CARD)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), normal)
        }
    }

    private fun roundedBox(color: Int, border: Int, radiusPx: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusPx
            setStroke(2, border)
        }

    private fun topMargin(activity: Activity, topDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(activity, topDp)
        }

    private fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics,
        ).toInt()

    private fun findActivity(context: Context): Activity? {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is Activity) return cur
            cur = cur.baseContext
        }
        return null
    }

    /**
     * Lightweight flowing chip container so filter pills wrap naturally across mobile & Android TV widths.
     */
    private class WrapLayout(context: Context) : ViewGroup(context) {
        private val hGap = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            6f,
            context.resources.displayMetrics,
        ).toInt()
        private val vGap = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            6f,
            context.resources.displayMetrics,
        ).toInt()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxWidth = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            val childWidthSpec = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            } else {
                MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST)
            }
            val childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

            var x = 0
            var y = 0
            var rowHeight = 0

            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == View.GONE) continue
                child.measure(childWidthSpec, childHeightSpec)
                val cw = child.measuredWidth
                val ch = child.measuredHeight

                if (x > 0 && maxWidth > 0 && x + cw > maxWidth) {
                    x = 0
                    y += rowHeight + vGap
                    rowHeight = 0
                }
                x += cw + hGap
                if (ch > rowHeight) rowHeight = ch
            }

            val totalHeight = paddingTop + paddingBottom + y + rowHeight
            setMeasuredDimension(
                MeasureSpec.getSize(widthMeasureSpec),
                resolveSize(totalHeight, heightMeasureSpec),
            )
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val maxWidth = (r - l) - paddingLeft - paddingRight
            var x = paddingLeft
            var y = paddingTop
            var rowHeight = 0

            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == View.GONE) continue
                val cw = child.measuredWidth
                val ch = child.measuredHeight

                if (x > paddingLeft && maxWidth > 0 && (x - paddingLeft) + cw > maxWidth) {
                    x = paddingLeft
                    y += rowHeight + vGap
                    rowHeight = 0
                }
                child.layout(x, y, x + cw, y + ch)
                x += cw + hGap
                if (ch > rowHeight) rowHeight = ch
            }
        }
    }
}
