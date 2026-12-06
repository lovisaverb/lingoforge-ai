package com.englishcoach.app.core.security

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.englishcoach.app.core.model.DataCategory
import com.englishcoach.app.core.model.FontScaleTier
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.model.ThemeMode
import com.englishcoach.app.core.model.TtsProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

data class AppPreferencesState(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val fontScaleTier: FontScaleTier = FontScaleTier.STANDARD,
    val activeLlmProvider: ProviderId = ProviderId.GEMINI,
    val activeLlmModel: String = "",
    val examAudioProvider: ProviderId = ProviderId.GEMINI,
    val examAudioModel: String = "",
    val defaultTtsProvider: TtsProvider = TtsProvider.ANDROID_NATIVE,
    val defaultNativeAccentTag: String = "en-US",
    val defaultTtsSpeed: Float = 1.0f,
    val sttAutoSendAfterStop: Boolean = false,
    val privacyDisclosureAccepted: Boolean = false,
    val cloudSystemSttConsented: Boolean = false,
    val dailySoftAlertUsd: Double = 2.0,
    val customOpenAiBaseUrl: String = "",
    val allowCustomCleartextDev: Boolean = false,
    val authorizedPairs: Set<String> = emptySet()
) {
    fun isDataAuthorized(provider: ProviderId, category: DataCategory): Boolean =
        "${provider.name}:${category.name}" in authorizedPairs
}

class AppPreferencesStore(
    private val dataStore: DataStore<Preferences>
) : ProviderConsentChecker {

    @Volatile
    private var latestSnapshot: AppPreferencesState = AppPreferencesState()

    val stateFlow: Flow<AppPreferencesState> = dataStore.data.map { p ->
        val state = AppPreferencesState(
            themeMode = runCatching { ThemeMode.valueOf(p[KEY_THEME] ?: "") }
                .getOrDefault(ThemeMode.SYSTEM),
            fontScaleTier = runCatching { FontScaleTier.valueOf(p[KEY_FONT_TIER] ?: "") }
                .getOrDefault(FontScaleTier.STANDARD),
            activeLlmProvider = runCatching { ProviderId.valueOf(p[KEY_ACTIVE_LLM] ?: "") }
                .getOrDefault(ProviderId.GEMINI),
            activeLlmModel = p[KEY_ACTIVE_MODEL] ?: "",
            examAudioProvider = runCatching { ProviderId.valueOf(p[KEY_EXAM_AUDIO_PROVIDER] ?: "") }
                .getOrDefault(ProviderId.GEMINI),
            examAudioModel = p[KEY_EXAM_AUDIO_MODEL] ?: "",
            defaultTtsProvider = runCatching { TtsProvider.valueOf(p[KEY_DEFAULT_TTS] ?: "") }
                .getOrDefault(TtsProvider.ANDROID_NATIVE),
            defaultNativeAccentTag = p[KEY_NATIVE_ACCENT] ?: "en-US",
            defaultTtsSpeed = p[KEY_TTS_SPEED] ?: 1.0f,
            sttAutoSendAfterStop = p[KEY_STT_AUTOSEND] ?: false,
            privacyDisclosureAccepted = p[KEY_PRIVACY_ACCEPTED] ?: false,
            cloudSystemSttConsented = p[KEY_CLOUD_SYS_STT] ?: false,
            dailySoftAlertUsd = p[KEY_DAILY_ALERT_USD] ?: 2.0,
            customOpenAiBaseUrl = p[KEY_CUSTOM_BASE_URL] ?: "",
            allowCustomCleartextDev = p[KEY_CUSTOM_CLEARTEXT] ?: false,
            authorizedPairs = p[KEY_AUTH_PAIRS] ?: emptySet()
        )
        latestSnapshot = state
        state
    }

    suspend fun current(): AppPreferencesState = stateFlow.first()

    override fun isAuthorized(provider: ProviderId, category: DataCategory): Boolean =
        latestSnapshot.isDataAuthorized(provider, category)

    suspend fun setThemeMode(mode: ThemeMode) = dataStore.edit { it[KEY_THEME] = mode.name }
    suspend fun setFontScaleTier(tier: FontScaleTier) = dataStore.edit { it[KEY_FONT_TIER] = tier.name }

    suspend fun setActiveLlm(provider: ProviderId, model: String) = dataStore.edit {
        it[KEY_ACTIVE_LLM] = provider.name
        it[KEY_ACTIVE_MODEL] = model.trim()
    }

    suspend fun setExamAudioTranscription(provider: ProviderId, model: String) = dataStore.edit {
        it[KEY_EXAM_AUDIO_PROVIDER] = provider.name
        it[KEY_EXAM_AUDIO_MODEL] = model.trim()
    }

    suspend fun setDefaultTts(provider: TtsProvider, accentTag: String, speed: Float) = dataStore.edit {
        it[KEY_DEFAULT_TTS] = provider.name
        it[KEY_NATIVE_ACCENT] = accentTag
        it[KEY_TTS_SPEED] = speed.coerceIn(0.6f, 1.5f)
    }

    suspend fun setSttAutoSend(enabled: Boolean) = dataStore.edit { it[KEY_STT_AUTOSEND] = enabled }
    suspend fun setPrivacyAccepted(accepted: Boolean) = dataStore.edit { it[KEY_PRIVACY_ACCEPTED] = accepted }
    suspend fun setCloudSystemSttConsented(consented: Boolean) = dataStore.edit { it[KEY_CLOUD_SYS_STT] = consented }
    suspend fun setDailySoftAlertUsd(usd: Double) = dataStore.edit { it[KEY_DAILY_ALERT_USD] = usd.coerceAtLeast(0.0) }
    suspend fun setCustomEndpoint(baseUrl: String, allowCleartext: Boolean) = dataStore.edit {
        it[KEY_CUSTOM_BASE_URL] = baseUrl.trim()
        it[KEY_CUSTOM_CLEARTEXT] = allowCleartext
    }

    suspend fun setDataCategoryConsent(provider: ProviderId, category: DataCategory, granted: Boolean) =
        dataStore.edit { prefs ->
            val current = prefs[KEY_AUTH_PAIRS] ?: emptySet()
            val key = "${provider.name}:${category.name}"
            prefs[KEY_AUTH_PAIRS] = if (granted) current + key else current - key
        }

    companion object {
        private val KEY_THEME = stringPreferencesKey("theme_mode")
        private val KEY_FONT_TIER = stringPreferencesKey("font_scale_tier")
        private val KEY_ACTIVE_LLM = stringPreferencesKey("active_llm_provider")
        private val KEY_ACTIVE_MODEL = stringPreferencesKey("active_llm_model")
        private val KEY_EXAM_AUDIO_PROVIDER = stringPreferencesKey("exam_audio_provider")
        private val KEY_EXAM_AUDIO_MODEL = stringPreferencesKey("exam_audio_model")
        private val KEY_DEFAULT_TTS = stringPreferencesKey("default_tts_provider")
        private val KEY_NATIVE_ACCENT = stringPreferencesKey("default_native_accent")
        private val KEY_TTS_SPEED = floatPreferencesKey("default_tts_speed")
        private val KEY_STT_AUTOSEND = booleanPreferencesKey("stt_auto_send")
        private val KEY_PRIVACY_ACCEPTED = booleanPreferencesKey("privacy_accepted")
        private val KEY_CLOUD_SYS_STT = booleanPreferencesKey("cloud_sys_stt_consented")
        private val KEY_DAILY_ALERT_USD = doublePreferencesKey("daily_soft_alert_usd")
        private val KEY_CUSTOM_BASE_URL = stringPreferencesKey("custom_base_url")
        private val KEY_CUSTOM_CLEARTEXT = booleanPreferencesKey("custom_allow_cleartext")
        private val KEY_AUTH_PAIRS = stringSetPreferencesKey("authorized_provider_data_pairs")

        fun createAndroid(context: Context): AppPreferencesStore {
            val ds = PreferenceDataStoreFactory.create(
                produceFile = { context.preferencesDataStoreFile("app_prefs") }
            )
            return AppPreferencesStore(ds)
        }
    }
}
