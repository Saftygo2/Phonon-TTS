package com.example.service

import android.content.Context
import android.media.AudioFormat
import android.os.PowerManager
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import com.example.data.InstalledModel
import com.example.data.ModelRepository
import com.example.data.SettingsStore
import com.example.phonon.EmotionTextAnalyzer
import com.example.phonon.LanguageCatalog
import com.example.phonon.PhononEngineManager
import com.example.phonon.SamplingTemperature
import com.example.phonon.TextSegmenter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Systemowy silnik zamiany tekstu na mowę Androida oparty o Gradium Phonon TTS.
 *
 * - Zarządza blokadą `PARTIAL_WAKE_LOCK` wyłącznie podczas aktywnego przetwarzania [onSynthesizeText].
 * - Stosuje `Smart Sentence Batching` oraz `Lookahead Prefetch` (max 2 segmenty) przy wielozdaniowych
 *   żądaniach zgodnie z ustawieniami wydajności i baterii.
 */
class PhononTtsService : TextToSpeechService() {
    private val settingsStore: SettingsStore by lazy { SettingsStore(applicationContext) }
    private val modelRepository: ModelRepository by lazy { ModelRepository(applicationContext) }

    @Volatile
    private var currentLanguageIso1: String? = null

    @Volatile
    private var isStopped: Boolean = false

    @Volatile
    private var activeCancelToken: AtomicBoolean? = null

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()

        // Rozpocznij wstępne ładowanie aktywnego modelu w tle na jednowątkowym executorze
        val prefs = settingsStore.getSnapshotBlocking()
        PhononEngineManager.setIdleAutoUnloadEnabled(prefs.smartBatterySaverEnabled)
        val active = modelRepository.resolveInstalledModel(prefs.activeModelId)
        if (active != null) {
            Thread {
                PhononEngineManager.ensureLoadedBlocking(active.id, active.dir)
            }.start()
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val lock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
            wakeLock = this
        }
        if (!lock.isHeld) {
            runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        if (lock.isHeld) {
            runCatching { lock.release() }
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
        isStopped = true
        // Tylko własny token: cancelActiveSynthesis() zatrzymałoby czytnik w aplikacji.
        activeCancelToken?.set(true)
        releaseWakeLock()
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        isStopped = false
        val cancelToken = AtomicBoolean(false)
        activeCancelToken = cancelToken

        val prefs = settingsStore.getSnapshotBlocking()
        PhononEngineManager.setIdleAutoUnloadEnabled(prefs.smartBatterySaverEnabled)
        val model = modelRepository.resolveInstalledModel(prefs.activeModelId)
        if (model == null) {
            fail(callback, TextToSpeech.ERROR_NOT_INSTALLED_YET)
            return
        }

        val preferredSpeaker = prefs.activeVoiceByModel[model.id]
            ?: if (DEFAULT_SPEAKER in model.voices) DEFAULT_SPEAKER else model.voices.firstOrNull()

        val parsedFromVoice = parseVoiceName(request.voiceName, model)
        val (langIso1, narratorSpeaker) = when {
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

        val dialogueSpeaker = prefs.dialogueVoiceByModel[model.id]
            ?.takeIf { it.isNotBlank() && it in model.voices }

        val text = request.charSequenceText?.toString().orEmpty()
        val systemRate = (request.speechRate.takeIf { it > 0 } ?: 100) / 100f
        val systemPitch = (request.pitch.takeIf { it > 0 } ?: 100) / 100f
        val sampleRate = model.sampleRate.takeIf { it > 0 } ?: PhononEngineManager.DEFAULT_SAMPLE_RATE

        if (callback.start(sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) {
            return
        }

        val sentences = EmotionTextAnalyzer.analyze(
            rawText = text,
            headingPauseMs = prefs.headingPauseMs,
            paragraphPauseMs = prefs.paragraphPauseMs,
            autoProsodyEnabled = prefs.autoProsodyEnabled,
            expressionIntensityPercent = prefs.expressionIntensityPercent,
            batchNeutralSentences = prefs.smartBatterySaverEnabled,
            skipFootnotesAndSeparators = prefs.skipFootnotesAndSeparators,
        )
        if (sentences.isEmpty()) {
            callback.done()
            return
        }

        val maxBuffer = callback.maxBufferSize.coerceAtLeast(1024)
        val customDict = prefs.customDictionary.associate { it.original to it.phonetic }

        acquireWakeLock()
        try {
            if (prefs.lookaheadPrefetchEnabled && sentences.size > 1) {
                PhononEngineManager.streamPrefetchedSegmentsBlocking(
                    modelId = model.id,
                    modelDir = model.dir,
                    languageIso1 = langIso1,
                    narratorVoiceName = narratorSpeaker,
                    dialogueVoiceName = dialogueSpeaker,
                    sentences = sentences,
                    systemRate = systemRate,
                    systemPitch = systemPitch,
                    autoProsodyEnabled = prefs.autoProsodyEnabled,
                    expressionIntensityPercent = prefs.expressionIntensityPercent,
                    samplingTemperaturePercent = prefs.samplingTemperaturePercent,
                    dynamicTemperatureEnabled = prefs.dynamicTemperatureEnabled,
                    polishNormalizationEnabled = prefs.polishNormalizationEnabled,
                    customDictionary = customDict,
                    skipFootnotesAndSeparators = prefs.skipFootnotesAndSeparators,
                    autoEnglishPronunciationEnabled = prefs.autoEnglishPronunciationEnabled,
                    cancelToken = cancelToken,
                    onAudioBytes = { bytes, byteCount ->
                        !isStopped && sendBufferToCallback(callback, bytes, byteCount, maxBuffer, cancelToken)
                    },
                )
            } else {
                for (sentence in sentences) {
                    if (isStopped || cancelToken.get()) break

                    val targetSpeaker = if (sentence.isDialogue && dialogueSpeaker != null) {
                        dialogueSpeaker
                    } else {
                        narratorSpeaker
                    }
                    val effectiveSpeed = (systemRate * sentence.prosody.speed).coerceIn(0.25f, 4.0f)
                    val effectivePitch = (systemPitch * sentence.prosody.pitch).coerceIn(0.25f, 4.0f)

                    PhononEngineManager.synthesizeSegmentBlocking(
                        modelId = model.id,
                        modelDir = model.dir,
                        languageIso1 = langIso1,
                        voiceName = targetSpeaker,
                        segmentText = sentence.text,
                        speedFactor = effectiveSpeed,
                        pitchFactor = effectivePitch,
                        volumeFactor = sentence.prosody.volume,
                        emotion = sentence.prosody.emotion,
                        samplingTemperature = SamplingTemperature.resolve(
                            baseTemperaturePercent = prefs.samplingTemperaturePercent,
                            dynamicEnabled = prefs.dynamicTemperatureEnabled,
                            autoProsodyEnabled = prefs.autoProsodyEnabled,
                            expressionIntensityPercent = prefs.expressionIntensityPercent,
                            emotion = sentence.prosody.emotion,
                            isDialogue = sentence.isDialogue,
                            hasExclamation = '!' in sentence.text,
                        ),
                        polishNormalizationEnabled = prefs.polishNormalizationEnabled,
                        customDictionary = customDict,
                        skipFootnotesAndSeparators = prefs.skipFootnotesAndSeparators,
                        autoEnglishPronunciationEnabled = prefs.autoEnglishPronunciationEnabled,
                        cancelToken = cancelToken,
                        onPcm16 = { bytes, byteCount ->
                            !isStopped && sendBufferToCallback(callback, bytes, byteCount, maxBuffer, cancelToken)
                        },
                    )

                    if (isStopped || cancelToken.get()) break

                    if (sentence.prosody.pauseAfterMs > 0) {
                        val silenceBytes = TextSegmenter.buildSilencePcm16(sampleRate, sentence.prosody.pauseAfterMs)
                        if (silenceBytes.isNotEmpty() &&
                            !sendBufferToCallback(callback, silenceBytes, silenceBytes.size, maxBuffer, cancelToken)
                        ) {
                            break
                        }
                    }
                }
            }
            callback.done()
        } catch (t: Throwable) {
            Log.e(TAG, "Synthesis failed", t)
            fail(callback, TextToSpeech.ERROR_SYNTHESIS)
        } finally {
            releaseWakeLock()
            if (activeCancelToken === cancelToken) {
                activeCancelToken = null
            }
        }
    }

    private fun sendBufferToCallback(
        callback: SynthesisCallback,
        bytes: ByteArray,
        byteCount: Int,
        maxBuffer: Int,
        cancelToken: AtomicBoolean,
    ): Boolean {
        var offset = 0
        while (offset < byteCount) {
            if (isStopped || cancelToken.get()) return false
            val chunkLen = minOf(maxBuffer, byteCount - offset)
            if (callback.audioAvailable(bytes, offset, chunkLen) != TextToSpeech.SUCCESS) {
                return false
            }
            offset += chunkLen
        }
        return true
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
        const val WAKE_LOCK_TAG = "PhononTTS:SystemTtsWakeLock"
        const val WAKE_LOCK_TIMEOUT_MS = 10L * 60L * 1000L
    }
}
