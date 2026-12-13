package com.example.service

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import com.example.data.InstalledModel
import com.example.data.ModelRepository
import com.example.data.SettingsStore
import com.example.phonon.LanguageCatalog
import com.example.phonon.PhononEngineManager
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Systemowy silnik zamiany tekstu na mowę Androida oparty o Gradium Phonon TTS.
 */
class PhononTtsService : TextToSpeechService() {
    private val settingsStore: SettingsStore by lazy { SettingsStore(applicationContext) }
    private val modelRepository: ModelRepository by lazy { ModelRepository(applicationContext) }

    @Volatile
    private var currentLanguageIso1: String? = null

    @Volatile
    private var activeCancelToken: AtomicBoolean? = null

    override fun onCreate() {
        super.onCreate()

        // Rozpocznij wstępne ładowanie aktywnego modelu w tle na jednowątkowym executorze
        val prefs = settingsStore.getSnapshotBlocking()
        val active = modelRepository.resolveInstalledModel(prefs.activeModelId)
        if (active != null) {
            Thread {
                PhononEngineManager.ensureLoadedBlocking(active.id, active.dir)
            }.start()
        }
    }

    private fun resolveActiveModel(): InstalledModel? {
        val prefs = settingsStore.getSnapshotBlocking()
        return modelRepository.resolveInstalledModel(prefs.activeModelId)
    }

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int {
        val iso1 = LanguageCatalog.toIso1(lang) ?: return TextToSpeech.LANG_NOT_SUPPORTED
        val model = resolveActiveModel() ?: return TextToSpeech.LANG_MISSING_DATA
        return if (iso1 in model.languages) {
            TextToSpeech.LANG_AVAILABLE
        } else {
            TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int {
        val availability = onIsLanguageAvailable(lang, country, variant)
        if (availability >= TextToSpeech.LANG_AVAILABLE) {
            currentLanguageIso1 = LanguageCatalog.toIso1(lang)
        }
        return availability
    }

    override fun onGetLanguage(): Array<String> {
        val code = currentLanguageIso1
            ?: resolveActiveModel()?.languages?.firstOrNull()
            ?: return arrayOf("", "", "")
        return arrayOf(LanguageCatalog.toIso3T(code), "", "")
    }

    override fun onGetVoices(): List<Voice> {
        val model = resolveActiveModel() ?: return emptyList()
        val speakers = model.voices.ifEmpty { listOf(DEFAULT_SPEAKER) }
        return model.languages.flatMap { lang ->
            speakers.map { speaker -> buildAndroidVoice(lang, speaker) }
        }
    }

    override fun onIsValidVoiceName(voiceName: String?): Int {
        val model = resolveActiveModel() ?: return TextToSpeech.ERROR
        return if (parseVoiceName(voiceName, model) != null) TextToSpeech.SUCCESS else TextToSpeech.ERROR
    }

    override fun onLoadVoice(voiceName: String?): Int = onIsValidVoiceName(voiceName)

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? {
        val iso1 = LanguageCatalog.toIso1(lang) ?: return null
        val prefs = settingsStore.getSnapshotBlocking()
        val model = modelRepository.resolveInstalledModel(prefs.activeModelId) ?: return null
        if (iso1 !in model.languages) return null
        val preferred = prefs.activeVoiceByModel[model.id]
        val speakers = model.voices.ifEmpty { listOf(DEFAULT_SPEAKER) }
        val speaker = when {
            !preferred.isNullOrBlank() && preferred in speakers -> preferred
            DEFAULT_SPEAKER in speakers -> DEFAULT_SPEAKER
            else -> speakers.first()
        }
        return formatVoiceName(iso1, speaker)
    }

    override fun onStop() {
        activeCancelToken?.set(true)
        PhononEngineManager.cancelActiveSynthesis()
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val cancelToken = AtomicBoolean(false)
        activeCancelToken = cancelToken

        val prefs = settingsStore.getSnapshotBlocking()
        val model = modelRepository.resolveInstalledModel(prefs.activeModelId)
        if (model == null) {
            fail(callback, TextToSpeech.ERROR_NOT_INSTALLED_YET)
            return
        }

        val preferredSpeaker = prefs.activeVoiceByModel[model.id]
            ?: if (DEFAULT_SPEAKER in model.voices) DEFAULT_SPEAKER else model.voices.firstOrNull()

        val parsedFromVoice = parseVoiceName(request.voiceName, model)
        val (langIso1, speaker) = when {
            parsedFromVoice != null -> parsedFromVoice
            else -> {
                val lang = LanguageCatalog.toIso1(request.language)
                    ?.takeIf { it in model.languages }
                    ?: currentLanguageIso1?.takeIf { it in model.languages }
                    ?: model.languages.firstOrNull()
                if (lang == null) {
                    fail(callback, TextToSpeech.ERROR_INVALID_REQUEST)
                    return
                }
                lang to preferredSpeaker
            }
        }

        val text = request.charSequenceText?.toString().orEmpty()
        val speechRate = request.speechRate.takeIf { it > 0 } ?: 100
        val pitch = request.pitch.takeIf { it > 0 } ?: 100

        try {
            var started = false
            var maxBuffer = 8192
            PhononEngineManager.synthesizeBlocking(
                modelId = model.id,
                modelDir = model.dir,
                languageIso1 = langIso1,
                voiceName = speaker,
                text = text,
                speechRatePercent = speechRate,
                pitchPercent = pitch,
                cancelToken = cancelToken,
                onStart = { sampleRate ->
                    started = callback.start(sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1) == TextToSpeech.SUCCESS
                    maxBuffer = callback.maxBufferSize.coerceAtLeast(1024)
                    started
                },
                onPcm16 = { bytes ->
                    if (cancelToken.get()) return@synthesizeBlocking false
                    var offset = 0
                    while (offset < bytes.size) {
                        if (cancelToken.get()) return@synthesizeBlocking false
                        val chunkLen = minOf(maxBuffer, bytes.size - offset)
                        if (callback.audioAvailable(bytes, offset, chunkLen) != TextToSpeech.SUCCESS) {
                            return@synthesizeBlocking false
                        }
                        offset += chunkLen
                    }
                    true
                },
            )
            if (started) {
                callback.done()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Synthesis failed", t)
            fail(callback, TextToSpeech.ERROR_SYNTHESIS)
        } finally {
            if (activeCancelToken === cancelToken) {
                activeCancelToken = null
            }
        }
    }

    private fun fail(callback: SynthesisCallback, errorCode: Int) {
        callback.error(errorCode)
        callback.done()
    }

    private fun formatVoiceName(langIso1: String, speaker: String): String = "$langIso1-$speaker"

    private fun buildAndroidVoice(langIso1: String, speaker: String): Voice = Voice(
        formatVoiceName(langIso1, speaker),
        Locale.forLanguageTag(langIso1),
        Voice.QUALITY_HIGH,
        Voice.LATENCY_LOW,
        false,
        emptySet(),
    )

    private fun parseVoiceName(voiceName: String?, model: InstalledModel): Pair<String, String?>? {
        if (voiceName.isNullOrBlank()) return null
        val parts = voiceName.split('-', limit = 2)
        if (parts.size != 2) return null
        val lang = LanguageCatalog.toIso1(parts[0]) ?: return null
        val speaker = parts[1]
        if (lang !in model.languages) return null
        val speakers = model.voices.ifEmpty { listOf(DEFAULT_SPEAKER) }
        if (speaker !in speakers) return null
        return lang to speaker.takeIf { it in model.voices }
    }

    private companion object {
        const val TAG = "PhononTtsService"
        const val DEFAULT_SPEAKER = "default"
    }
}
