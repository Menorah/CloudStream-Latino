package com.menorah.cloudyhub

import android.content.Context
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule

enum class StreamingService(
    val id: String,
    val displayName: String,
    val providerName: String,
    val accentHex: String,
    val watchProviderIds: String,
    val networkIds: String,
    val defaultEnabled: Boolean = true,
    val animeFocused: Boolean = false,
) {
    NETFLIX(
        id = "netflix",
        displayName = "Netflix",
        providerName = "CloudyHub · Netflix",
        accentHex = "#E50914",
        watchProviderIds = "8",
        networkIds = "213",
        defaultEnabled = true,
    ),
    DISNEY_PLUS(
        id = "disney",
        displayName = "Disney+",
        providerName = "CloudyHub · Disney+",
        accentHex = "#1D4ED8",
        watchProviderIds = "337",
        networkIds = "2739",
        defaultEnabled = true,
    ),
    MAX(
        id = "max",
        displayName = "Max (HBO)",
        providerName = "CloudyHub · Max",
        accentHex = "#2563EB",
        watchProviderIds = "1899|384",
        networkIds = "49|3186",
        defaultEnabled = true,
    ),
    PRIME_VIDEO(
        id = "prime",
        displayName = "Prime Video",
        providerName = "CloudyHub · Prime Video",
        accentHex = "#0EA5E9",
        watchProviderIds = "119|9",
        networkIds = "1024",
        defaultEnabled = true,
    ),
    APPLE_TV(
        id = "apple",
        displayName = "Apple TV+",
        providerName = "CloudyHub · Apple TV+",
        accentHex = "#475569",
        watchProviderIds = "350",
        networkIds = "2552",
        defaultEnabled = true,
    ),
    PARAMOUNT_PLUS(
        id = "paramount",
        displayName = "Paramount+",
        providerName = "CloudyHub · Paramount+",
        accentHex = "#1D4ED8",
        watchProviderIds = "531",
        networkIds = "4330",
        defaultEnabled = true,
    ),
    CRUNCHYROLL(
        id = "crunchyroll",
        displayName = "Crunchyroll",
        providerName = "CloudyHub · Crunchyroll",
        accentHex = "#F97316",
        watchProviderIds = "283",
        networkIds = "1112",
        defaultEnabled = true,
        animeFocused = true,
    ),
    HULU(
        id = "hulu",
        displayName = "Hulu",
        providerName = "CloudyHub · Hulu",
        accentHex = "#10B981",
        watchProviderIds = "15",
        networkIds = "453",
        defaultEnabled = false,
    ),
    VIX(
        id = "vix",
        displayName = "ViX",
        providerName = "CloudyHub · ViX",
        accentHex = "#F59E0B",
        watchProviderIds = "457",
        networkIds = "4778",
        defaultEnabled = false,
    ),
    ;

    companion object {
        fun defaultEnabledIds(): Set<String> =
            entries.filter { it.defaultEnabled }.mapTo(LinkedHashSet()) { it.id }

        fun allIds(): Set<String> =
            entries.mapTo(LinkedHashSet()) { it.id }

        fun findByProviderName(name: String): StreamingService? =
            entries.firstOrNull { it.providerName == name }
    }
}

enum class HomeCategory(
    val id: String,
    val label: String,
    val defaultEnabled: Boolean,
) {
    TRENDING_DAY("trending_day", "Tendencias hoy", true),
    POPULAR_MOVIES("popular_movies", "Películas populares", true),
    NOW_PLAYING("now_playing", "Estrenos / En cines", true),
    UPCOMING_MOVIES("upcoming_movies", "Próximos estrenos", true),
    TOP_RATED_MOVIES("top_rated_movies", "Películas mejor valoradas", true),
    POPULAR_SERIES("popular_series", "Series populares", true),
    ON_THE_AIR("on_the_air", "Series en emisión", true),
    TOP_RATED_SERIES("top_rated_series", "Series mejor valoradas", true),
    ANIME_TRENDING("anime_trending", "Anime popular", true),
    ACTION("action", "Acción y aventura", true),
    HORROR("horror", "Terror", true),
    ROMANCE("romance", "Románticas", true),
    COMEDY("comedy", "Comedia", false),
    SCIFI("scifi", "Ciencia ficción", false),
    ANIMATION("animation", "Animación", false),
    THRILLER("thriller", "Suspenso y misterio", false),
    DRAMA("drama", "Drama", false),
    FAMILY("family", "Familia", false),
    DOCUMENTARY("documentary", "Documentales", false),
    ;

    companion object {
        fun defaultEnabledIds(): Set<String> =
            entries.filter { it.defaultEnabled }.mapTo(LinkedHashSet()) { it.id }

        fun allIds(): Set<String> =
            entries.mapTo(LinkedHashSet()) { it.id }

        fun minimalIds(): Set<String> = linkedSetOf(
            TRENDING_DAY.id,
            POPULAR_MOVIES.id,
            NOW_PLAYING.id,
            POPULAR_SERIES.id,
            ANIME_TRENDING.id,
        )
    }
}

enum class AudioLanguage(val code: String, val badge: String, val label: String) {
    LATINO("LAT", "LAT", "Latino"),
    CASTELLANO("ESP", "ESP", "Castellano / Español"),
    SUBTITLED("SUB", "SUB", "Subtitulado"),
    ENGLISH("ENG", "ENG", "Inglés"),
    UNKNOWN("OTR", "", "Sin etiqueta"),
}

enum class PreferredAudio(val id: String, val label: String) {
    LATINO("LAT", "Latino primero"),
    CASTELLANO("ESP", "Castellano primero"),
    SUBTITLED("SUB", "Subtitulado primero"),
    ENGLISH("ENG", "Inglés primero"),
    ALL("ALL", "Sin prioridad (por calidad)"),
    ;

    fun targetLanguage(): AudioLanguage? = when (this) {
        LATINO -> AudioLanguage.LATINO
        CASTELLANO -> AudioLanguage.CASTELLANO
        SUBTITLED -> AudioLanguage.SUBTITLED
        ENGLISH -> AudioLanguage.ENGLISH
        ALL -> null
    }

    companion object {
        fun fromId(raw: String?): PreferredAudio =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: LATINO
    }
}

enum class PrimaryScoreSource(val id: String, val label: String) {
    AUTO("AUTO", "Automático (IMDb → MDBList → TMDB)"),
    IMDB("IMDB", "IMDb"),
    RT_CRITICS("RT_CRITICS", "Rotten Tomatoes (Crítica)"),
    RT_AUDIENCE("RT_AUDIENCE", "Rotten Tomatoes (Audiencia)"),
    METACRITIC("METACRITIC", "Metacritic"),
    LETTERBOXD("LETTERBOXD", "Letterboxd"),
    TRAKT("TRAKT", "Trakt"),
    MDBLIST("MDBLIST", "MDBList Score"),
    TMDB("TMDB", "TMDB"),
    ;

    companion object {
        fun fromId(raw: String?): PrimaryScoreSource =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class CloudyHubSettings(
    val tmdbApiKey: String = DEFAULT_TMDB_API_KEY,
    val tmdbLanguage: String = DEFAULT_TMDB_LANGUAGE,
    val tmdbRegion: String = DEFAULT_TMDB_REGION,
    val mdblistApiKey: String = "",
    val mdblistPrimaryScore: String = PrimaryScoreSource.AUTO.id,
    val showMdblistBadges: Boolean = true,
    val showTitleLogos: Boolean = true,
    val showTrailers: Boolean = true,
    val enabledCategories: Set<String> = HomeCategory.defaultEnabledIds(),
    val enabledServices: Set<String> = StreamingService.defaultEnabledIds(),
    val allowLatino: Boolean = true,
    val allowCastellano: Boolean = true,
    val allowSubtitled: Boolean = true,
    val allowEnglish: Boolean = true,
    val allowUntagged: Boolean = true,
    val preferredAudio: String = PreferredAudio.LATINO.id,
    val autoIncludeNewProviders: Boolean = true,
    val knownProviders: Set<String> = emptySet(),
    val enabledProviders: Set<String> = emptySet(),
    val providerOrder: List<String> = emptyList(),
    val perProviderTimeoutSec: Int = 10,
) {
    fun effectiveTmdbApiKey(): String = tmdbApiKey.trim().ifBlank { DEFAULT_TMDB_API_KEY }

    fun normalizedLanguage(): String = when (tmdbLanguage.trim()) {
        "es-MX", "es-ES", "en-US" -> tmdbLanguage.trim()
        else -> DEFAULT_TMDB_LANGUAGE
    }

    fun normalizedRegion(): String = when (tmdbRegion.trim().uppercase()) {
        "MX", "AR", "CO", "CL", "ES", "US" -> tmdbRegion.trim().uppercase()
        else -> DEFAULT_TMDB_REGION
    }

    fun normalizedTimeoutSec(): Int = perProviderTimeoutSec.coerceIn(4, 30)

    fun preferredAudioEnum(): PreferredAudio = PreferredAudio.fromId(preferredAudio)

    fun primaryScoreEnum(): PrimaryScoreSource = PrimaryScoreSource.fromId(mdblistPrimaryScore)

    fun isAudioAllowed(audio: AudioLanguage): Boolean = when (audio) {
        AudioLanguage.LATINO -> allowLatino
        AudioLanguage.CASTELLANO -> allowCastellano
        AudioLanguage.SUBTITLED -> allowSubtitled
        AudioLanguage.ENGLISH -> allowEnglish
        AudioLanguage.UNKNOWN -> allowUntagged
    }

    fun isProviderSelected(providerName: String): Boolean {
        val clean = providerName.trim()
        if (clean.isEmpty()) return false
        return if (clean in knownProviders) {
            clean in enabledProviders
        } else {
            autoIncludeNewProviders
        }
    }

    fun syncDiscoveredProviders(discoveredNames: List<String>): CloudyHubSettings {
        val cleanDiscovered = discoveredNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanDiscovered.isEmpty()) return this

        val newKnown = LinkedHashSet(knownProviders)
        val newEnabled = LinkedHashSet(enabledProviders)
        val newOrder = providerOrder.toMutableList()
        var changed = false

        for (name in cleanDiscovered) {
            if (newKnown.add(name)) {
                changed = true
                if (autoIncludeNewProviders) {
                    newEnabled.add(name)
                }
            }
            if (name !in newOrder) {
                changed = true
                newOrder.add(name)
            }
        }

        return if (!changed) {
            this
        } else {
            copy(
                knownProviders = newKnown,
                enabledProviders = newEnabled,
                providerOrder = newOrder,
            )
        }
    }

    fun orderedProviders(discoveredNames: List<String>): List<String> {
        val cleanDiscovered = discoveredNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val discoveredSet = cleanDiscovered.toSet()
        val ordered = LinkedHashSet<String>()
        for (name in providerOrder) {
            if (name in discoveredSet) ordered.add(name)
        }
        for (name in cleanDiscovered) {
            ordered.add(name)
        }
        return ordered.toList()
    }

    fun normalized(): CloudyHubSettings = copy(
        tmdbApiKey = tmdbApiKey.trim().ifBlank { DEFAULT_TMDB_API_KEY },
        tmdbLanguage = normalizedLanguage(),
        tmdbRegion = normalizedRegion(),
        mdblistApiKey = mdblistApiKey.trim(),
        mdblistPrimaryScore = primaryScoreEnum().id,
        preferredAudio = preferredAudioEnum().id,
        perProviderTimeoutSec = normalizedTimeoutSec(),
        enabledCategories = enabledCategories.ifEmpty { HomeCategory.defaultEnabledIds() },
    )

    companion object {
        const val GENERAL_PROVIDER_NAME = "CloudyHub"
        const val DEFAULT_TMDB_API_KEY = "e6333b32409e02a4a6eba6fb7ff866bb"
        const val DEFAULT_TMDB_LANGUAGE = "es-MX"
        const val DEFAULT_TMDB_REGION = "MX"

        fun isSelfProviderName(name: String?): Boolean {
            val clean = name?.trim().orEmpty()
            return clean == GENERAL_PROVIDER_NAME || clean.startsWith("$GENERAL_PROVIDER_NAME ·")
        }
    }
}

interface CloudyHubConfigStore {
    fun read(): CloudyHubSettings
    fun save(settings: CloudyHubSettings)
    fun resetToDefaults()
}

internal object CloudyHubJson {
    val mapper: ObjectMapper = ObjectMapper()
        .registerKotlinModule()
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
}

class InMemoryCloudyHubConfigStore(
    initial: CloudyHubSettings = CloudyHubSettings(),
) : CloudyHubConfigStore {
    @Volatile
    private var current = initial.normalized()

    override fun read(): CloudyHubSettings = current

    override fun save(settings: CloudyHubSettings) {
        current = settings.normalized()
    }

    override fun resetToDefaults() {
        current = CloudyHubSettings()
    }
}

class AndroidCloudyHubConfigStore(
    context: Context,
) : CloudyHubConfigStore {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var cached: CloudyHubSettings = loadFromPrefs()

    private fun loadFromPrefs(): CloudyHubSettings {
        val raw = prefs.getString(KEY_SETTINGS_JSON, null).orEmpty()
        if (raw.isBlank()) return CloudyHubSettings()
        return runCatching {
            CloudyHubJson.mapper.readValue(raw, CloudyHubSettings::class.java).normalized()
        }.getOrElse {
            CloudyHubSettings()
        }
    }

    override fun read(): CloudyHubSettings = cached

    override fun save(settings: CloudyHubSettings) {
        val normalized = settings.normalized()
        cached = normalized
        val encoded = runCatching {
            CloudyHubJson.mapper.writeValueAsString(normalized)
        }.getOrNull() ?: return
        prefs.edit().putString(KEY_SETTINGS_JSON, encoded).apply()
    }

    override fun resetToDefaults() {
        val fresh = CloudyHubSettings()
        cached = fresh
        prefs.edit().remove(KEY_SETTINGS_JSON).apply()
    }

    companion object {
        private const val PREFS_NAME = "cloudyhub_settings_v1"
        private const val KEY_SETTINGS_JSON = "settings_json"
    }
}
