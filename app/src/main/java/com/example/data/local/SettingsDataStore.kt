package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "echovault_prefs")

data class UserPreferences(
    val activeLlmModelId: String = "",
    val activeSttModelId: String = "",
    val strictOfflineLock: Boolean = true,
    val handsFreeContinuous: Boolean = true,
    val wakeWordInBackground: Boolean = false,
    val wakePhrase: String = "echo",
    val ttsSpeechRate: Float = 1.05f,
    val ttsPitch: Float = 1.0f,
    val maxTokens: Int = 768,
    val conciseVoiceReplies: Boolean = true,
    val audioCuesEnabled: Boolean = true,
    val darkTheme: Boolean = true
)

class SettingsDataStore(private val context: Context) {

    private object Keys {
        val ACTIVE_LLM_ID = stringPreferencesKey("active_llm_id")
        val ACTIVE_STT_ID = stringPreferencesKey("active_stt_id")
        val STRICT_OFFLINE_LOCK = booleanPreferencesKey("strict_offline_lock")
        val HANDS_FREE_CONTINUOUS = booleanPreferencesKey("hands_free_continuous")
        val WAKE_WORD_BG = booleanPreferencesKey("wake_word_bg")
        val WAKE_PHRASE = stringPreferencesKey("wake_phrase")
        val TTS_RATE = floatPreferencesKey("tts_rate")
        val TTS_PITCH = floatPreferencesKey("tts_pitch")
        val MAX_TOKENS = intPreferencesKey("max_tokens")
        val CONCISE_VOICE = booleanPreferencesKey("concise_voice")
        val AUDIO_CUES_ENABLED = booleanPreferencesKey("audio_cues_enabled")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
    }

    val preferences: Flow<UserPreferences> = context.dataStore.data.map { prefs ->
        UserPreferences(
            activeLlmModelId = prefs[Keys.ACTIVE_LLM_ID] ?: "",
            activeSttModelId = prefs[Keys.ACTIVE_STT_ID] ?: "",
            strictOfflineLock = prefs[Keys.STRICT_OFFLINE_LOCK] ?: true,
            handsFreeContinuous = prefs[Keys.HANDS_FREE_CONTINUOUS] ?: true,
            wakeWordInBackground = prefs[Keys.WAKE_WORD_BG] ?: false,
            wakePhrase = prefs[Keys.WAKE_PHRASE] ?: "echo",
            ttsSpeechRate = prefs[Keys.TTS_RATE] ?: 1.05f,
            ttsPitch = prefs[Keys.TTS_PITCH] ?: 1.0f,
            maxTokens = prefs[Keys.MAX_TOKENS] ?: 768,
            conciseVoiceReplies = prefs[Keys.CONCISE_VOICE] ?: true,
            audioCuesEnabled = prefs[Keys.AUDIO_CUES_ENABLED] ?: true,
            darkTheme = prefs[Keys.DARK_THEME] ?: true
        )
    }

    suspend fun setActiveLlmModelId(id: String) {
        context.dataStore.edit { it[Keys.ACTIVE_LLM_ID] = id }
    }

    suspend fun setActiveSttModelId(id: String) {
        context.dataStore.edit { it[Keys.ACTIVE_STT_ID] = id }
    }

    suspend fun setStrictOfflineLock(enabled: Boolean) {
        context.dataStore.edit { it[Keys.STRICT_OFFLINE_LOCK] = enabled }
    }

    suspend fun setHandsFreeContinuous(enabled: Boolean) {
        context.dataStore.edit { it[Keys.HANDS_FREE_CONTINUOUS] = enabled }
    }

    suspend fun setWakeWordInBackground(enabled: Boolean) {
        context.dataStore.edit { it[Keys.WAKE_WORD_BG] = enabled }
    }

    suspend fun setWakePhrase(phrase: String) {
        context.dataStore.edit { it[Keys.WAKE_PHRASE] = phrase.trim().lowercase().ifEmpty { "echo" } }
    }

    suspend fun setTtsSpeechRate(rate: Float) {
        context.dataStore.edit { it[Keys.TTS_RATE] = rate.coerceIn(0.6f, 1.8f) }
    }

    suspend fun setMaxTokens(tokens: Int) {
        context.dataStore.edit { it[Keys.MAX_TOKENS] = tokens.coerceIn(256, 1024) }
    }

    suspend fun setConciseVoiceReplies(concise: Boolean) {
        context.dataStore.edit { it[Keys.CONCISE_VOICE] = concise }
    }

    suspend fun setAudioCuesEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUDIO_CUES_ENABLED] = enabled }
    }

    suspend fun setDarkTheme(dark: Boolean) {
        context.dataStore.edit { it[Keys.DARK_THEME] = dark }
    }
}
