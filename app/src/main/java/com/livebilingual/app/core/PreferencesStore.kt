package com.livebilingual.app.core

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.livebilingual.app.model.AppPreferences
import com.livebilingual.app.model.EnginePreference
import com.livebilingual.app.model.SonioxRegion
import com.livebilingual.app.model.ThemeMode
import com.livebilingual.app.model.TinyAsrLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.liveBilingualDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "livebilingual_prefs"
)

class PreferencesStore(private val context: Context) {

    private object Keys {
        val GEMINI_KEY_ENC = stringPreferencesKey("gemini_api_key_enc")
        val DEEPGRAM_KEY_ENC = stringPreferencesKey("deepgram_api_key_enc")
        val SONIOX_KEY_ENC = stringPreferencesKey("soniox_api_key_enc")
        val SONIOX_REGION = stringPreferencesKey("soniox_region")
        val RAW_VERBATIM_MODE = booleanPreferencesKey("raw_verbatim_mode")
        val GEMINI_BILINGUAL_LOCK = booleanPreferencesKey("gemini_bilingual_lock")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val PREFER_BUILTIN_MIC = booleanPreferencesKey("prefer_builtin_mic")
        val ENGINE_PREFERENCE = stringPreferencesKey("engine_preference")
        val TINY_ASR_LANGUAGE = stringPreferencesKey("tiny_asr_language")
        val TINY_ASR_LAST_LANG = stringPreferencesKey("tiny_asr_last_lang")
        val CAPTION_BG_ALPHA = intPreferencesKey("caption_bg_alpha")
        val CLICK_THROUGH_LOCKED = booleanPreferencesKey("click_through_locked")
        val FLOATING_CAPTIONS_ENABLED = booleanPreferencesKey("floating_captions_enabled")
        val NEXT_SESSION_NUMBER = intPreferencesKey("next_session_number")
    }

    val preferencesFlow: Flow<AppPreferences> = context.liveBilingualDataStore.data.map { prefs ->
        val gemRes = KeystoreCipher.decrypt(prefs[Keys.GEMINI_KEY_ENC])
        val dgRes = KeystoreCipher.decrypt(prefs[Keys.DEEPGRAM_KEY_ENC])
        val sxRes = KeystoreCipher.decrypt(prefs[Keys.SONIOX_KEY_ENC])
        val invalidated = gemRes is DecryptResult.KeyInvalidated ||
            dgRes is DecryptResult.KeyInvalidated || sxRes is DecryptResult.KeyInvalidated
        AppPreferences(
            themeMode = runCatching {
                ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name)
            }.getOrDefault(ThemeMode.SYSTEM),
            preferBuiltInMic = prefs[Keys.PREFER_BUILTIN_MIC] ?: true,
            enginePreference = runCatching {
                EnginePreference.valueOf(
                    prefs[Keys.ENGINE_PREFERENCE] ?: EnginePreference.GEMINI_PRIMARY.name
                )
            }.getOrDefault(EnginePreference.GEMINI_PRIMARY),
            tinyAsrLanguage = TinyAsrLanguage.fromStored(prefs[Keys.TINY_ASR_LANGUAGE]),
            sonioxRegion = SonioxRegion.fromStored(prefs[Keys.SONIOX_REGION]),
            rawVerbatimMode = prefs[Keys.RAW_VERBATIM_MODE] ?: true,
            geminiBilingualLock = prefs[Keys.GEMINI_BILINGUAL_LOCK] ?: true,
            captionBgAlphaPercent = (prefs[Keys.CAPTION_BG_ALPHA] ?: 84).coerceIn(55, 100),
            clickThroughLocked = prefs[Keys.CLICK_THROUGH_LOCKED] ?: false,
            floatingCaptionsEnabled = prefs[Keys.FLOATING_CAPTIONS_ENABLED] ?: false,
            hasGeminiKey = gemRes is DecryptResult.Success,
            hasDeepgramKey = dgRes is DecryptResult.Success,
            hasSonioxKey = sxRes is DecryptResult.Success,
            keystoreInvalidated = invalidated
        )
    }

    suspend fun getGeminiApiKey(): String? = decryptKey(Keys.GEMINI_KEY_ENC)

    suspend fun getDeepgramApiKey(): String? = decryptKey(Keys.DEEPGRAM_KEY_ENC)

    suspend fun getSonioxApiKey(): String? = decryptKey(Keys.SONIOX_KEY_ENC)

    suspend fun getTinyAsrLastDetectedLanguage(): String? =
        context.liveBilingualDataStore.data.first()[Keys.TINY_ASR_LAST_LANG]
            ?.takeIf(String::isNotBlank)

    suspend fun setTinyAsrLastDetectedLanguage(langCode: String) {
        val clean = langCode.trim()
        if (clean.isEmpty()) return
        context.liveBilingualDataStore.edit { it[Keys.TINY_ASR_LAST_LANG] = clean }
    }

    private suspend fun decryptKey(key: Preferences.Key<String>): String? {
        val encrypted = context.liveBilingualDataStore.data.first()[key]
        return when (val result = KeystoreCipher.decrypt(encrypted)) {
            is DecryptResult.Success -> result.plaintext
            is DecryptResult.KeyInvalidated -> {
                clearInvalidatedKeys()
                null
            }
            DecryptResult.Empty -> null
        }
    }

    suspend fun saveGeminiApiKey(rawKey: String) {
        saveEncryptedKey(Keys.GEMINI_KEY_ENC, rawKey)
    }

    suspend fun saveDeepgramApiKey(rawKey: String) {
        saveEncryptedKey(Keys.DEEPGRAM_KEY_ENC, rawKey)
    }

    suspend fun saveSonioxApiKey(rawKey: String) {
        val cleaned = rawKey.trim().removePrefix("Bearer ").removePrefix("bearer ").trim()
        saveEncryptedKey(Keys.SONIOX_KEY_ENC, cleaned)
    }

    private suspend fun saveEncryptedKey(key: Preferences.Key<String>, rawKey: String) {
        val trimmed = rawKey.trim()
        context.liveBilingualDataStore.edit { prefs ->
            if (trimmed.isEmpty()) prefs.remove(key)
            else prefs[key] = KeystoreCipher.encrypt(trimmed)
        }
    }

    suspend fun clearInvalidatedKeys() {
        KeystoreCipher.resetKey()
        context.liveBilingualDataStore.edit { prefs ->
            prefs.remove(Keys.GEMINI_KEY_ENC)
            prefs.remove(Keys.DEEPGRAM_KEY_ENC)
            prefs.remove(Keys.SONIOX_KEY_ENC)
        }
    }

    suspend fun setRawVerbatimMode(enabled: Boolean) {
        context.liveBilingualDataStore.edit { it[Keys.RAW_VERBATIM_MODE] = enabled }
    }

    suspend fun setGeminiBilingualLock(enabled: Boolean) {
        context.liveBilingualDataStore.edit { it[Keys.GEMINI_BILINGUAL_LOCK] = enabled }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.liveBilingualDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setPreferBuiltInMic(prefer: Boolean) {
        context.liveBilingualDataStore.edit { it[Keys.PREFER_BUILTIN_MIC] = prefer }
    }

    suspend fun setEnginePreference(pref: EnginePreference) {
        context.liveBilingualDataStore.edit { it[Keys.ENGINE_PREFERENCE] = pref.name }
    }

    suspend fun setTinyAsrLanguage(language: TinyAsrLanguage) {
        context.liveBilingualDataStore.edit { it[Keys.TINY_ASR_LANGUAGE] = language.name }
    }

    suspend fun setSonioxRegion(region: SonioxRegion) {
        context.liveBilingualDataStore.edit { it[Keys.SONIOX_REGION] = region.name }
    }

    suspend fun setCaptionBgAlpha(percent: Int) {
        context.liveBilingualDataStore.edit { it[Keys.CAPTION_BG_ALPHA] = percent.coerceIn(55, 100) }
    }

    suspend fun setClickThroughLocked(locked: Boolean) {
        context.liveBilingualDataStore.edit { it[Keys.CLICK_THROUGH_LOCKED] = locked }
    }

    suspend fun setFloatingCaptionsEnabled(enabled: Boolean) {
        context.liveBilingualDataStore.edit { it[Keys.FLOATING_CAPTIONS_ENABLED] = enabled }
    }

    suspend fun allocateNextSessionNumber(): Int {
        var allocated = 1
        context.liveBilingualDataStore.edit { prefs ->
            val current = (prefs[Keys.NEXT_SESSION_NUMBER] ?: 1).coerceAtLeast(1)
            allocated = current
            prefs[Keys.NEXT_SESSION_NUMBER] = current + 1
        }
        return allocated
    }
}
