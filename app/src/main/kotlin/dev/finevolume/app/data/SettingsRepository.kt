package dev.finevolume.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>
) {
    private val MEDIA_RES = intPreferencesKey("media_resolution")
    private val MEDIA_INC = intPreferencesKey("media_increment")
    private val LONG_PRESS_INTERVAL = intPreferencesKey("long_press_interval_ms")
    private val HAPTIC_LVL = intPreferencesKey("haptic_level")
    private val ACCEL_MODE = stringPreferencesKey("accel_mode")
    private val IS_ENABLED = booleanPreferencesKey("is_finevolume_enabled")
    private val THEME_STYLE = stringPreferencesKey("app_theme_style")

    private val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
    private val CAPTION_OUTPUT_MODE = stringPreferencesKey("caption_output_mode")
    private val CAPTION_AUDIO_SOURCE = stringPreferencesKey("caption_audio_source")
    private val CAPTION_FONT_SIZE = stringPreferencesKey("caption_font_size")
    private val GEMINI_MODEL = stringPreferencesKey("gemini_model")
    private val GEMINI_BASE_URL = stringPreferencesKey("gemini_base_url")
    private val CAPTION_CHUNK_SEC = floatPreferencesKey("caption_chunk_seconds")

    @Volatile
    var cachedSettings: AppSettings = AppSettings()
        private set

    private val repoScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )

    val settings: Flow<AppSettings> = dataStore.data.map { prefs ->
        val s = AppSettings(
            mediaResolution = prefs[MEDIA_RES] ?: DEFAULT_MEDIA_RESOLUTION,
            mediaIncrement = prefs[MEDIA_INC] ?: DEFAULT_MEDIA_INCREMENT,
            longPressRepeatIntervalMs = prefs[LONG_PRESS_INTERVAL] ?: DEFAULT_LONG_PRESS_INTERVAL_MS,
            hapticLevel = prefs[HAPTIC_LVL] ?: DEFAULT_HAPTIC_LEVEL,
            accelerationMode = runCatching {
                AccelerationMode.valueOf(prefs[ACCEL_MODE] ?: "EXPONENTIAL")
            }.getOrDefault(AccelerationMode.EXPONENTIAL),
            isEnabled = prefs[IS_ENABLED] ?: true,
            themeStyle = runCatching {
                AppThemeStyle.valueOf(prefs[THEME_STYLE] ?: AppThemeStyle.MAGIC_OS.name)
            }.getOrDefault(AppThemeStyle.MAGIC_OS),
            geminiApiKey = prefs[GEMINI_API_KEY] ?: "",
            captionOutputMode = runCatching {
                CaptionOutputMode.valueOf(prefs[CAPTION_OUTPUT_MODE] ?: "PERSIAN")
            }.getOrDefault(CaptionOutputMode.PERSIAN),
            captionAudioSource = runCatching {
                CaptionAudioSource.valueOf(prefs[CAPTION_AUDIO_SOURCE] ?: "INTERNAL_MEDIA")
            }.getOrDefault(CaptionAudioSource.INTERNAL_MEDIA),
            captionFontSize = runCatching {
                CaptionFontSize.valueOf(prefs[CAPTION_FONT_SIZE] ?: "MEDIUM")
            }.getOrDefault(CaptionFontSize.MEDIUM),
            geminiModel = prefs[GEMINI_MODEL]?.takeIf { it.isNotBlank() } ?: DEFAULT_GEMINI_MODEL,
            geminiBaseUrl = prefs[GEMINI_BASE_URL]?.takeIf { it.isNotBlank() } ?: DEFAULT_GEMINI_BASE_URL,
            captionChunkSeconds = (prefs[CAPTION_CHUNK_SEC] ?: 2.0f).coerceIn(1.0f, 4.0f),
            isLoaded = true
        )
        cachedSettings = s
        s
    }

    init {
        repoScope.launch {
            try {
                settings.collect { cachedSettings = it }
            } catch (_: Exception) {}
        }
    }

    suspend fun getLatestSettings(): AppSettings {
        return settings.first()
    }

    suspend fun updateIsEnabled(enabled: Boolean) {
        dataStore.edit { it[IS_ENABLED] = enabled }
    }
    suspend fun updateThemeStyle(style: AppThemeStyle) {
        dataStore.edit { it[THEME_STYLE] = style.name }
    }
    suspend fun updateMediaResolution(res: Int) {
        dataStore.edit { it[MEDIA_RES] = res }
    }
    suspend fun updateMediaIncrement(inc: Int) {
        dataStore.edit { it[MEDIA_INC] = inc }
    }
    suspend fun updateLongPressRepeatInterval(ms: Int) {
        dataStore.edit { it[LONG_PRESS_INTERVAL] = ms.coerceIn(20, 500) }
    }
    suspend fun updateHapticLevel(lvl: Int) {
        dataStore.edit { it[HAPTIC_LVL] = lvl }
    }
    suspend fun updateAccelerationMode(mode: AccelerationMode) {
        dataStore.edit { it[ACCEL_MODE] = mode.name }
    }
    suspend fun updateGeminiApiKey(apiKey: String) {
        dataStore.edit { it[GEMINI_API_KEY] = apiKey.trim() }
    }
    suspend fun updateCaptionOutputMode(mode: CaptionOutputMode) {
        dataStore.edit { it[CAPTION_OUTPUT_MODE] = mode.name }
    }
    suspend fun updateCaptionAudioSource(source: CaptionAudioSource) {
        dataStore.edit { it[CAPTION_AUDIO_SOURCE] = source.name }
    }
    suspend fun updateCaptionFontSize(size: CaptionFontSize) {
        dataStore.edit { it[CAPTION_FONT_SIZE] = size.name }
    }
    suspend fun updateGeminiModel(model: String) {
        dataStore.edit { it[GEMINI_MODEL] = model.trim() }
    }
    suspend fun updateGeminiBaseUrl(url: String) {
        dataStore.edit { it[GEMINI_BASE_URL] = url.trim() }
    }
    suspend fun updateCaptionChunkSeconds(seconds: Float) {
        dataStore.edit { it[CAPTION_CHUNK_SEC] = seconds.coerceIn(1.0f, 4.0f) }
    }
    suspend fun saveLiveCaptionSettings(
        apiKey: String,
        baseUrl: String,
        model: String,
        chunkSeconds: Float
    ) {
        dataStore.edit { prefs ->
            prefs[GEMINI_API_KEY] = apiKey.trim()
            prefs[GEMINI_BASE_URL] = baseUrl.trim().ifEmpty { DEFAULT_GEMINI_BASE_URL }
            prefs[GEMINI_MODEL] = model.trim().ifEmpty { DEFAULT_GEMINI_MODEL }
            prefs[CAPTION_CHUNK_SEC] = chunkSeconds.coerceIn(1.0f, 4.0f)
        }
    }

    companion object {
        const val DEFAULT_MEDIA_RESOLUTION = 500
        const val DEFAULT_MEDIA_INCREMENT = 32
        const val DEFAULT_LONG_PRESS_INTERVAL_MS = 49
        const val DEFAULT_HAPTIC_LEVEL = 1
        const val DEFAULT_GEMINI_MODEL = "gemini-4-live-translate"
        const val DEFAULT_GEMINI_BASE_URL = "https://generativelanguage.googleapis.com"
    }
}
