package com.example.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.phonon.EmotionTextAnalyzer
import com.example.phonon.SamplingTemperature
import com.example.phonon.TextSegmenter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.phononDataStore: DataStore<Preferences> by preferencesDataStore(name = "phonon_settings")

data class CustomPronunciationRule(
    val original: String,
    val phonetic: String,
)

data class AppPreferences(
    val hfToken: String = "",
    val activeModelId: String = ModelCatalog.DEFAULT_MODEL_ID,
    val activeVoiceByModel: Map<String, String> = emptyMap(),
    val dialogueVoiceByModel: Map<String, String> = emptyMap(),
    val testSpeechRate: Int = 100,
    val testPitch: Int = 100,
    val headingPauseMs: Int = TextSegmenter.DEFAULT_HEADING_PAUSE_MS,
    val paragraphPauseMs: Int = TextSegmenter.DEFAULT_PARAGRAPH_PAUSE_MS,
    val autoProsodyEnabled: Boolean = true,
    val expressionIntensityPercent: Int = EmotionTextAnalyzer.DEFAULT_EXPRESSION_INTENSITY_PERCENT,
    val samplingTemperaturePercent: Int = SamplingTemperature.DEFAULT_PERCENT,
    val dynamicTemperatureEnabled: Boolean = false,
    val polishNormalizationEnabled: Boolean = true,
    val smartBatterySaverEnabled: Boolean = true,
    val lookaheadPrefetchEnabled: Boolean = true,
    val skipFootnotesAndSeparators: Boolean = true,
    val autoEnglishPronunciationEnabled: Boolean = true,
    val customDictionary: List<CustomPronunciationRule> = emptyList(),
    val cachedVoicesJsonl: String = "",
)

/**
 * Bezpieczne przechowywanie preferencji silnika i tokena Hugging Face.
 * Token `hf_...` jest szyfrowany algorytmem AES-256-GCM kluczem sprzętowym Android KeyStore
 * przed zapisem do DataStore Preferences.
 */
class SettingsStore(private val context: Context) {
    private val keyAlias = "phonon_hf_token_aes_v1"

    private object Keys {
        val HF_TOKEN_ENC = stringPreferencesKey("hf_token_enc")
        val ACTIVE_MODEL_ID = stringPreferencesKey("active_model_id")
        val ACTIVE_VOICES_JSON = stringPreferencesKey("active_voices_json")
        val DIALOGUE_VOICES_JSON = stringPreferencesKey("dialogue_voices_json")
        val TEST_SPEECH_RATE = intPreferencesKey("test_speech_rate")
        val TEST_PITCH = intPreferencesKey("test_pitch")
        val HEADING_PAUSE_MS = intPreferencesKey("heading_pause_ms")
        val PARAGRAPH_PAUSE_MS = intPreferencesKey("paragraph_pause_ms")
        val AUTO_PROSODY_ENABLED = booleanPreferencesKey("auto_prosody_enabled")
        val EXPRESSION_INTENSITY_PERCENT = intPreferencesKey("expression_intensity_percent")
        val SAMPLING_TEMPERATURE_PERCENT = intPreferencesKey("sampling_temperature_percent")
        val DYNAMIC_TEMPERATURE_ENABLED = booleanPreferencesKey("dynamic_temperature_enabled")
        val POLISH_NORMALIZATION_ENABLED = booleanPreferencesKey("polish_normalization_enabled")
        val SMART_BATTERY_SAVER_ENABLED = booleanPreferencesKey("smart_battery_saver_enabled")
        val LOOKAHEAD_PREFETCH_ENABLED = booleanPreferencesKey("lookahead_prefetch_enabled")
        val SKIP_FOOTNOTES_AND_SEPARATORS = booleanPreferencesKey("skip_footnotes_and_separators")
        val AUTO_ENGLISH_PRONUNCIATION_ENABLED = booleanPreferencesKey("auto_english_pronunciation_enabled")
        val CUSTOM_DICTIONARY_JSON = stringPreferencesKey("custom_dictionary_json")
        val CACHED_VOICES_JSONL = stringPreferencesKey("cached_voices_jsonl")
    }

    val preferences: Flow<AppPreferences> = context.phononDataStore.data.map { prefs ->
        AppPreferences(
            hfToken = prefs[Keys.HF_TOKEN_ENC]?.let(::decryptTokenCached).orEmpty(),
            activeModelId = prefs[Keys.ACTIVE_MODEL_ID] ?: ModelCatalog.DEFAULT_MODEL_ID,
            activeVoiceByModel = parseVoicesMap(prefs[Keys.ACTIVE_VOICES_JSON]),
            dialogueVoiceByModel = parseVoicesMap(prefs[Keys.DIALOGUE_VOICES_JSON]),
            testSpeechRate = (prefs[Keys.TEST_SPEECH_RATE] ?: 100).coerceIn(50, 250),
            testPitch = (prefs[Keys.TEST_PITCH] ?: 100).coerceIn(50, 200),
            headingPauseMs = (prefs[Keys.HEADING_PAUSE_MS] ?: TextSegmenter.DEFAULT_HEADING_PAUSE_MS).coerceIn(0, 1500),
            paragraphPauseMs = (prefs[Keys.PARAGRAPH_PAUSE_MS] ?: TextSegmenter.DEFAULT_PARAGRAPH_PAUSE_MS).coerceIn(0, 1000),
            autoProsodyEnabled = prefs[Keys.AUTO_PROSODY_ENABLED] ?: true,
            expressionIntensityPercent = (prefs[Keys.EXPRESSION_INTENSITY_PERCENT]
                ?: EmotionTextAnalyzer.DEFAULT_EXPRESSION_INTENSITY_PERCENT).coerceIn(0, 150),
            samplingTemperaturePercent = SamplingTemperature.clampPercent(
                prefs[Keys.SAMPLING_TEMPERATURE_PERCENT] ?: SamplingTemperature.DEFAULT_PERCENT,
            ),
            dynamicTemperatureEnabled = prefs[Keys.DYNAMIC_TEMPERATURE_ENABLED] ?: false,
            polishNormalizationEnabled = prefs[Keys.POLISH_NORMALIZATION_ENABLED] ?: true,
            smartBatterySaverEnabled = prefs[Keys.SMART_BATTERY_SAVER_ENABLED] ?: true,
            lookaheadPrefetchEnabled = prefs[Keys.LOOKAHEAD_PREFETCH_ENABLED] ?: true,
            skipFootnotesAndSeparators = prefs[Keys.SKIP_FOOTNOTES_AND_SEPARATORS] ?: true,
            autoEnglishPronunciationEnabled = prefs[Keys.AUTO_ENGLISH_PRONUNCIATION_ENABLED] ?: true,
            customDictionary = parseCustomDictionary(prefs[Keys.CUSTOM_DICTIONARY_JSON]),
            cachedVoicesJsonl = prefs[Keys.CACHED_VOICES_JSONL].orEmpty(),
        )
    }

    suspend fun getSnapshot(): AppPreferences = preferences.first()

    fun getSnapshotBlocking(): AppPreferences = runBlocking { preferences.first() }

    suspend fun saveHfToken(token: String) {
        val trimmed = token.trim()
        context.phononDataStore.edit { prefs ->
            if (trimmed.isEmpty()) {
                prefs.remove(Keys.HF_TOKEN_ENC)
                lastDecryptedToken = null
            } else {
                prefs[Keys.HF_TOKEN_ENC] = encryptToken(trimmed)
            }
        }
    }

    suspend fun setActiveModelId(modelId: String) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.ACTIVE_MODEL_ID] = modelId
        }
    }

    suspend fun setActiveVoice(modelId: String, voiceName: String) {
        context.phononDataStore.edit { prefs ->
            val current = parseVoicesMap(prefs[Keys.ACTIVE_VOICES_JSON]).toMutableMap()
            current[modelId] = voiceName
            prefs[Keys.ACTIVE_VOICES_JSON] = encodeVoicesMap(current)
        }
    }

    suspend fun setDialogueVoice(modelId: String, voiceName: String?) {
        context.phononDataStore.edit { prefs ->
            val current = parseVoicesMap(prefs[Keys.DIALOGUE_VOICES_JSON]).toMutableMap()
            if (voiceName.isNullOrBlank()) {
                current.remove(modelId)
            } else {
                current[modelId] = voiceName
            }
            prefs[Keys.DIALOGUE_VOICES_JSON] = encodeVoicesMap(current)
        }
    }

    suspend fun setTestSpeechRate(rate: Int) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.TEST_SPEECH_RATE] = rate.coerceIn(50, 250)
        }
    }

    suspend fun setTestPitch(pitch: Int) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.TEST_PITCH] = pitch.coerceIn(50, 200)
        }
    }

    suspend fun setHeadingPauseMs(pauseMs: Int) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.HEADING_PAUSE_MS] = pauseMs.coerceIn(0, 1500)
        }
    }

    suspend fun setParagraphPauseMs(pauseMs: Int) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.PARAGRAPH_PAUSE_MS] = pauseMs.coerceIn(0, 1000)
        }
    }

    suspend fun setAutoProsodyEnabled(enabled: Boolean) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.AUTO_PROSODY_ENABLED] = enabled
        }
    }

    suspend fun setExpressionIntensityPercent(percent: Int) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.EXPRESSION_INTENSITY_PERCENT] = percent.coerceIn(0, 150)
        }
    }

    suspend fun setSamplingTemperaturePercent(percent: Int) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.SAMPLING_TEMPERATURE_PERCENT] = SamplingTemperature.clampPercent(percent)
        }
    }

    suspend fun setDynamicTemperatureEnabled(enabled: Boolean) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.DYNAMIC_TEMPERATURE_ENABLED] = enabled
        }
    }

    suspend fun setPolishNormalizationEnabled(enabled: Boolean) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.POLISH_NORMALIZATION_ENABLED] = enabled
        }
    }

    suspend fun setSmartBatterySaverEnabled(enabled: Boolean) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.SMART_BATTERY_SAVER_ENABLED] = enabled
        }
    }

    suspend fun setLookaheadPrefetchEnabled(enabled: Boolean) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.LOOKAHEAD_PREFETCH_ENABLED] = enabled
        }
    }

    suspend fun setSkipFootnotesAndSeparators(enabled: Boolean) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.SKIP_FOOTNOTES_AND_SEPARATORS] = enabled
        }
    }

    suspend fun setAutoEnglishPronunciationEnabled(enabled: Boolean) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.AUTO_ENGLISH_PRONUNCIATION_ENABLED] = enabled
        }
    }

    suspend fun addCustomPronunciationRule(original: String, phonetic: String) {
        val cleanOriginal = original.trim()
        val cleanPhonetic = phonetic.trim()
        if (cleanOriginal.isEmpty() || cleanPhonetic.isEmpty()) return
        context.phononDataStore.edit { prefs ->
            val current = parseCustomDictionary(prefs[Keys.CUSTOM_DICTIONARY_JSON])
                .filterNot { it.original.equals(cleanOriginal, ignoreCase = true) }
                .toMutableList()
            current.add(0, CustomPronunciationRule(original = cleanOriginal, phonetic = cleanPhonetic))
            prefs[Keys.CUSTOM_DICTIONARY_JSON] = encodeCustomDictionary(current)
        }
    }

    suspend fun removeCustomPronunciationRule(original: String) {
        context.phononDataStore.edit { prefs ->
            val updated = parseCustomDictionary(prefs[Keys.CUSTOM_DICTIONARY_JSON])
                .filterNot { it.original.equals(original, ignoreCase = true) }
            prefs[Keys.CUSTOM_DICTIONARY_JSON] = encodeCustomDictionary(updated)
        }
    }

    suspend fun saveCachedVoicesJsonl(raw: String) {
        context.phononDataStore.edit { prefs ->
            prefs[Keys.CACHED_VOICES_JSONL] = raw
        }
    }

    suspend fun exportBackupJson(): String {
        val snapshot = getSnapshot()
        return PhononBackupData.fromPreferences(snapshot).toJsonString()
    }

    suspend fun importBackupJson(raw: String): Int {
        val backup = PhononBackupData.fromJson(raw)
        context.phononDataStore.edit { prefs ->
            prefs[Keys.HEADING_PAUSE_MS] = backup.titlePauseMs.coerceIn(0, 1500)
            prefs[Keys.PARAGRAPH_PAUSE_MS] = backup.paragraphPauseMs.coerceIn(0, 1000)
            prefs[Keys.AUTO_PROSODY_ENABLED] = backup.autoProsodyEnabled
            prefs[Keys.EXPRESSION_INTENSITY_PERCENT] = backup.expressionIntensityPercent.coerceIn(0, 150)
            prefs[Keys.SAMPLING_TEMPERATURE_PERCENT] =
                SamplingTemperature.clampPercent(backup.samplingTemperaturePercent)
            prefs[Keys.DYNAMIC_TEMPERATURE_ENABLED] = backup.dynamicTemperatureEnabled
            prefs[Keys.POLISH_NORMALIZATION_ENABLED] = backup.polishNormalizationEnabled
            prefs[Keys.SMART_BATTERY_SAVER_ENABLED] = backup.smartBatterySaverEnabled
            prefs[Keys.LOOKAHEAD_PREFETCH_ENABLED] = backup.lookaheadPrefetchEnabled
            prefs[Keys.SKIP_FOOTNOTES_AND_SEPARATORS] = backup.skipFootnotesAndSeparators
            prefs[Keys.AUTO_ENGLISH_PRONUNCIATION_ENABLED] = backup.autoEnglishPronunciationEnabled
            prefs[Keys.TEST_SPEECH_RATE] = backup.testSpeechRate.coerceIn(50, 250)
            prefs[Keys.TEST_PITCH] = backup.testPitch.coerceIn(50, 200)

            val targetModel = backup.activeModelId.ifBlank {
                prefs[Keys.ACTIVE_MODEL_ID] ?: ModelCatalog.DEFAULT_MODEL_ID
            }
            prefs[Keys.ACTIVE_MODEL_ID] = targetModel

            val mergedActiveVoices = parseVoicesMap(prefs[Keys.ACTIVE_VOICES_JSON]).toMutableMap()
            mergedActiveVoices.putAll(backup.activeVoiceByModel)
            backup.narratorVoice?.takeIf { it.isNotBlank() }?.let { mergedActiveVoices[targetModel] = it }
            prefs[Keys.ACTIVE_VOICES_JSON] = encodeVoicesMap(mergedActiveVoices)

            val mergedDialogueVoices = parseVoicesMap(prefs[Keys.DIALOGUE_VOICES_JSON]).toMutableMap()
            mergedDialogueVoices.putAll(backup.dialogueVoiceByModel)
            if (backup.dialogueVoice != null) {
                if (backup.dialogueVoice.isBlank()) {
                    mergedDialogueVoices.remove(targetModel)
                } else {
                    mergedDialogueVoices[targetModel] = backup.dialogueVoice
                }
            }
            prefs[Keys.DIALOGUE_VOICES_JSON] = encodeVoicesMap(mergedDialogueVoices)

            val existingDict = parseCustomDictionary(prefs[Keys.CUSTOM_DICTIONARY_JSON])
            val importedKeys = backup.customDictionary.map { it.original.lowercase() }.toSet()
            val mergedDict = backup.customDictionary + existingDict.filterNot { it.original.lowercase() in importedKeys }
            prefs[Keys.CUSTOM_DICTIONARY_JSON] = encodeCustomDictionary(mergedDict)
        }
        return backup.customDictionary.size
    }

    private fun getOrCreateKey(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(keyAlias, null) as? SecretKey)?.let { return it }

            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGen.init(spec)
            keyGen.generateKey()
        } catch (_: Throwable) {
            null
        }
    }

    private fun encryptToken(plain: String): String {
        val key = getOrCreateKey() ?: return "plain:" + Base64.encodeToString(plain.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        return "gcm:$ivB64:$ctB64"
    }

    private fun decryptTokenCached(stored: String): String {
        lastDecryptedToken?.let { (cipherText, plain) -> if (cipherText == stored) return plain }
        val plain = decryptToken(stored)
        if (plain.isNotEmpty()) lastDecryptedToken = stored to plain
        return plain
    }

    private fun decryptToken(stored: String): String {
        if (stored.startsWith("plain:")) {
            return runCatching {
                String(Base64.decode(stored.removePrefix("plain:"), Base64.NO_WRAP), Charsets.UTF_8)
            }.getOrDefault("")
        }
        if (!stored.startsWith("gcm:")) return ""
        return runCatching {
            val parts = stored.removePrefix("gcm:").split(":", limit = 2)
            if (parts.size != 2) return ""
            val key = getOrCreateKey() ?: return ""
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun parseVoicesMap(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    put(k, obj.optString(k))
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun encodeVoicesMap(map: Map<String, String>): String {
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        return obj.toString()
    }

    private fun parseCustomDictionary(raw: String?): List<CustomPronunciationRule> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val orig = obj.optString("original").trim()
                    val phon = obj.optString("phonetic").trim()
                    if (orig.isNotEmpty() && phon.isNotEmpty()) {
                        add(CustomPronunciationRule(original = orig, phonetic = phon))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeCustomDictionary(rules: List<CustomPronunciationRule>): String {
        val array = JSONArray()
        rules.forEach { rule ->
            array.put(
                JSONObject()
                    .put("original", rule.original)
                    .put("phonetic", rule.phonetic),
            )
        }
        return array.toString()
    }

    private companion object {
        // Odszyfrowanie przez Keystore jest kosztowne, a ustawienia są czytane przy każdym żądaniu TTS
        // oraz przy tworzeniu kolejnych instancji SettingsStore (np. w PhononReaderService).
        @Volatile
        var lastDecryptedToken: Pair<String, String>? = null
    }
}
