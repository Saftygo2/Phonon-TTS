package com.example.phonon

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.system.Os
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class ModelMetadata(
    val sampleRate: Int,
    val languages: List<String>,
)

data class SynthesisMetrics(
    val ttfaMs: Double,
    val totalMs: Double,
    val audioDurationMs: Double,
    val rtf: Double,
    val sampleRate: Int,
)

sealed interface EngineLoadState {
    data object Idle : EngineLoadState
    data class Loading(val modelId: String) : EngineLoadState
    data class Ready(
        val modelId: String,
        val modelDir: File,
        val sampleRate: Int,
        val languages: List<String>,
        val voices: List<String>,
    ) : EngineLoadState

    data class Error(val modelId: String, val message: String) : EngineLoadState
}

/**
 * Centralny, bezpieczny wątkowo menedżer kontekstu natywnego PhononTTS.
 *
 * Wszystkie wywołania JNI/FFI (tworzenie, zmiana głosu/języka, synteza, zwalnianie)
 * są serializowane na dedykowanym jednowątkowym dispatcherze [ffiExecutor], ponieważ
 * kontekst GGUF w `libptts_ffi.so` nie jest thread-safe przy równoczesnym wywołaniu.
 */
object PhononEngineManager {
    private const val TAG = "PhononEngineManager"
    const val DEFAULT_SAMPLE_RATE = 24000

    private val ffiExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "PhononFfiThread").apply {
            priority = Thread.MAX_PRIORITY - 1
        }
    }

    private var loadedModelId: String? = null
    private var loadedModelDir: File? = null
    private var loadedMetadata: ModelMetadata? = null
    private var loadedTts: PhononTTS? = null
    private var loadedLanguageIso1: String? = null
    private var loadedVoiceName: String? = null

    private val _loadState = MutableStateFlow<EngineLoadState>(EngineLoadState.Idle)
    val loadState: StateFlow<EngineLoadState> = _loadState.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _lastMetrics = MutableStateFlow<SynthesisMetrics?>(null)
    val lastMetrics: StateFlow<SynthesisMetrics?> = _lastMetrics.asStateFlow()

    @Volatile
    private var activeCancelFlag: AtomicBoolean? = null

    @Volatile
    private var activePauseFlag: AtomicBoolean? = null

    fun readMetadata(modelDir: File): ModelMetadata {
        val configFile = File(modelDir, "config.json")
        if (!configFile.isFile) {
            return ModelMetadata(DEFAULT_SAMPLE_RATE, LanguageCatalog.SUPPORTED_CODES)
        }
        return try {
            val root = JSONObject(configFile.readText())
            val mimiObj = root.optJSONObject("mimi")
            val sampleRate = mimiObj?.optInt("sample_rate", DEFAULT_SAMPLE_RATE)
                ?.takeIf { it > 0 }
                ?: root.optInt("sample_rate", DEFAULT_SAMPLE_RATE).takeIf { it > 0 }
                ?: DEFAULT_SAMPLE_RATE

            val langsJson = root.optJSONArray("languages")
            val parsedLangs = buildList {
                if (langsJson != null) {
                    for (i in 0 until langsJson.length()) {
                        LanguageCatalog.toIso1(langsJson.optString(i))?.let { add(it) }
                    }
                }
            }.distinct()
            val languages = if (parsedLangs.isEmpty()) {
                LanguageCatalog.SUPPORTED_CODES
            } else {
                LanguageCatalog.SUPPORTED_CODES.filter { it in parsedLangs }
            }
            ModelMetadata(sampleRate = sampleRate, languages = languages)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse config.json in $modelDir", e)
            ModelMetadata(DEFAULT_SAMPLE_RATE, LanguageCatalog.SUPPORTED_CODES)
        }
    }

    fun isModelComplete(dir: File): Boolean {
        if (!dir.isDirectory) return false
        if (!File(dir, "config.json").isFile) return false
        if (!File(dir, "tokenizer.json").isFile) return false
        return File(dir, "model.q8.gguf").isFile || File(dir, "model.safetensors").isFile
    }

    fun listLocalVoices(modelDir: File): List<String> {
        val found = LinkedHashSet<String>()
        listOf("voices", "embeddings").forEach { sub ->
            File(modelDir, sub).listFiles()
                ?.filter { it.isFile && it.extension.equals("safetensors", ignoreCase = true) }
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { file ->
                    found += file.nameWithoutExtension
                }
        }
        if (File(modelDir, "default-voice.safetensors").isFile) {
            found += "default"
        }
        return found.toList()
    }

    suspend fun ensureLoaded(modelId: String, modelDir: File): EngineLoadState.Ready {
        val result = CompletableDeferred<EngineLoadState.Ready>()
        ffiExecutor.execute {
            try {
                val ready = loadOnFfiThread(modelId, modelDir)
                result.complete(ready)
            } catch (t: Throwable) {
                Log.e(TAG, "Failed loading model $modelId", t)
                val msg = t.message ?: t.toString()
                _loadState.value = EngineLoadState.Error(modelId, msg)
                result.completeExceptionally(t)
            }
        }
        return result.await()
    }

    /** Synchroniczna wersja wywoływana bezpośrednio przez systemowy [android.speech.tts.TextToSpeechService]. */
    fun ensureLoadedBlocking(modelId: String, modelDir: File): EngineLoadState.Ready? {
        val future = ffiExecutor.submit<EngineLoadState.Ready?> {
            try {
                loadOnFfiThread(modelId, modelDir)
            } catch (t: Throwable) {
                Log.e(TAG, "ensureLoadedBlocking failed", t)
                _loadState.value = EngineLoadState.Error(modelId, t.message ?: t.toString())
                null
            }
        }
        return future.get()
    }

    private fun loadOnFfiThread(modelId: String, modelDir: File): EngineLoadState.Ready {
        if (loadedModelId == modelId && loadedModelDir == modelDir && loadedTts != null) {
            val meta = loadedMetadata ?: readMetadata(modelDir)
            return EngineLoadState.Ready(
                modelId = modelId,
                modelDir = modelDir,
                sampleRate = meta.sampleRate,
                languages = meta.languages,
                voices = loadedTts!!.voices,
            ).also { _loadState.value = it }
        }

        loadedTts?.close()
        loadedTts = null
        loadedModelId = null
        loadedModelDir = null
        loadedMetadata = null
        loadedLanguageIso1 = null
        loadedVoiceName = null

        if (!isModelComplete(modelDir)) {
            val msg = "Model w folderze ${modelDir.name} jest niekompletny."
            _loadState.value = EngineLoadState.Error(modelId, msg)
            throw IllegalStateException(msg)
        }

        _loadState.value = EngineLoadState.Loading(modelId)
        Os.setenv("RAYON_NUM_THREADS", "2", false)
        val meta = readMetadata(modelDir)
        val initialLang = meta.languages.firstOrNull() ?: "none"
        val tts = PhononTTS(modelDir.absolutePath, initialLang)
        loadedTts = tts
        loadedModelId = modelId
        loadedModelDir = modelDir
        loadedMetadata = meta
        loadedLanguageIso1 = initialLang

        return EngineLoadState.Ready(
            modelId = modelId,
            modelDir = modelDir,
            sampleRate = meta.sampleRate,
            languages = meta.languages,
            voices = tts.voices,
        ).also { _loadState.value = it }
    }

    suspend fun registerVoiceIfLoaded(modelId: String, voiceName: String, voiceFile: File) {
        val done = CompletableDeferred<Unit>()
        ffiExecutor.execute {
            try {
                if (loadedModelId == modelId && loadedTts != null && voiceFile.isFile) {
                    loadedTts!!.addVoice(voiceName, voiceFile.absolutePath)
                    if (loadedVoiceName == voiceName) {
                        loadedVoiceName = null
                    }
                    val meta = loadedMetadata ?: readMetadata(loadedModelDir!!)
                    _loadState.value = EngineLoadState.Ready(
                        modelId = modelId,
                        modelDir = loadedModelDir!!,
                        sampleRate = meta.sampleRate,
                        languages = meta.languages,
                        voices = loadedTts!!.voices,
                    )
                }
                done.complete(Unit)
            } catch (t: Throwable) {
                done.completeExceptionally(t)
            }
        }
        done.await()
    }

    suspend fun unloadIfMatches(modelId: String) {
        val done = CompletableDeferred<Unit>()
        ffiExecutor.execute {
            if (loadedModelId == modelId) {
                loadedTts?.close()
                loadedTts = null
                loadedModelId = null
                loadedModelDir = null
                loadedMetadata = null
                loadedLanguageIso1 = null
                loadedVoiceName = null
                _loadState.value = EngineLoadState.Idle
            }
            done.complete(Unit)
        }
        done.await()
    }

    fun cancelActiveSynthesis() {
        activeCancelFlag?.set(true)
        activePauseFlag?.set(false)
        _isPaused.value = false
    }

    fun pauseActiveSynthesis() {
        if (activeCancelFlag != null && _isPlaying.value) {
            activePauseFlag?.set(true)
            _isPaused.value = true
        }
    }

    fun resumeActiveSynthesis() {
        activePauseFlag?.set(false)
        _isPaused.value = false
    }

    fun togglePauseActiveSynthesis(): Boolean {
        val next = !_isPaused.value
        if (next) pauseActiveSynthesis() else resumeActiveSynthesis()
        return _isPaused.value
    }

    private fun resolveVoiceName(requestedVoice: String?, availableVoices: List<String>): String? = when {
        !requestedVoice.isNullOrBlank() && requestedVoice in availableVoices -> requestedVoice
        "default" in availableVoices -> "default"
        else -> availableVoices.firstOrNull()
    }

    private fun applyLanguageAndVoiceOnFfiThread(
        tts: PhononTTS,
        availableVoices: List<String>,
        languageIso1: String,
        requestedVoice: String?,
    ) {
        if (loadedLanguageIso1 != languageIso1) {
            tts.setLanguage(languageIso1)
            loadedLanguageIso1 = languageIso1
        }
        val resolvedVoice = resolveVoiceName(requestedVoice, availableVoices)
        if (resolvedVoice != null && loadedVoiceName != resolvedVoice) {
            tts.setVoice(resolvedVoice)
            loadedVoiceName = resolvedVoice
        }
    }

    /**
     * Syntetyzuje pojedyncze zdanie na jednowątkowym executorze FFI (włącznie ze zmianą
     * głosu `.safetensors` bez przeładowywania modelu GGUF), przetwarza audio w czasie
     * rzeczywistym przez [SonicAudioProcessor] i przekazuje bajty PCM16 do [onPcm16].
     */
    fun synthesizeSegmentBlocking(
        modelId: String,
        modelDir: File,
        languageIso1: String,
        voiceName: String?,
        segmentText: String,
        speedFactor: Float,
        pitchFactor: Float,
        volumeFactor: Float,
        emotion: Emotion = Emotion.NEUTRAL,
        polishNormalizationEnabled: Boolean = true,
        customDictionary: Map<String, String> = emptyMap(),
        cancelToken: AtomicBoolean,
        onPcm16: (bytes: ByteArray, byteCount: Int) -> Boolean,
    ): SynthesisMetrics {
        activeCancelFlag = cancelToken
        val future = ffiExecutor.submit<SynthesisMetrics> {
            val ready = loadOnFfiThread(modelId, modelDir)
            val tts = loadedTts ?: throw IllegalStateException("Brak załadowanego modelu")
            val finalSegmentText = if (polishNormalizationEnabled && languageIso1 == "pl") {
                PolishTextNormalizer.normalize(segmentText, customDictionary)
            } else {
                segmentText
            }
            if (finalSegmentText.isBlank() || cancelToken.get()) {
                return@submit SynthesisMetrics(0.0, 0.0, 0.0, 0.0, ready.sampleRate)
            }

            applyLanguageAndVoiceOnFfiThread(tts, ready.voices, languageIso1, voiceName)

            val sonic = SonicAudioProcessor(
                sampleRate = ready.sampleRate,
                speed = speedFactor,
                pitch = pitchFactor,
                volume = volumeFactor,
                emotion = emotion,
            )
            var deliveredSamples = 0L
            val result = tts.speak(finalSegmentText) { rawPcm ->
                if (cancelToken.get()) return@speak false
                sonic.processFloatToPcm16(rawPcm) { bytes, byteCount ->
                    deliveredSamples += byteCount / 2
                    !cancelToken.get() && onPcm16(bytes, byteCount)
                }
            }

            if (!cancelToken.get()) {
                sonic.flushToPcm16 { bytes, byteCount ->
                    deliveredSamples += byteCount / 2
                    !cancelToken.get() && onPcm16(bytes, byteCount)
                }
            }

            val audioMs = if (ready.sampleRate > 0) {
                (deliveredSamples.toDouble() / ready.sampleRate) * 1000.0
            } else {
                0.0
            }
            val rtf = if (audioMs > 0.0) result.totalMs / audioMs else 0.0
            SynthesisMetrics(
                ttfaMs = result.ttfaMs,
                totalMs = result.totalMs,
                audioDurationMs = audioMs,
                rtf = rtf,
                sampleRate = ready.sampleRate,
            )
        }
        return try {
            future.get()
        } finally {
            if (activeCancelFlag === cancelToken) {
                activeCancelFlag = null
            }
        }
    }

    /**
     * Syntetyzuje i odtwarza tekst podzielony na zdania przez [EmotionTextAnalyzer]
     * z dynamiczną zmianą głosu dialogowego, modulacją prosodii w [SonicAudioProcessor]
     * i buforami ciszy PCM bezpośrednio przez [AudioTrack].
     */
    suspend fun playPreview(
        modelId: String,
        modelDir: File,
        languageIso1: String,
        voiceName: String?,
        dialogueVoiceName: String? = null,
        text: String,
        speechRatePercent: Int = 100,
        pitchPercent: Int = 100,
        headingPauseMs: Int = TextSegmenter.DEFAULT_HEADING_PAUSE_MS,
        paragraphPauseMs: Int = TextSegmenter.DEFAULT_PARAGRAPH_PAUSE_MS,
        autoProsodyEnabled: Boolean = true,
        expressionIntensityPercent: Int = EmotionTextAnalyzer.DEFAULT_EXPRESSION_INTENSITY_PERCENT,
        polishNormalizationEnabled: Boolean = true,
        customDictionary: Map<String, String> = emptyMap(),
        cancelToken: AtomicBoolean,
        pauseToken: AtomicBoolean = AtomicBoolean(false),
        onSegmentStarted: ((segmentText: String, index: Int, total: Int) -> Unit)? = null,
    ): SynthesisMetrics {
        activeCancelFlag = cancelToken
        activePauseFlag = pauseToken
        _isPlaying.value = true
        _isPaused.value = pauseToken.get()
        val deferred = CompletableDeferred<SynthesisMetrics>()
        var track: AudioTrack? = null
        ffiExecutor.execute {
            try {
                val ready = loadOnFfiThread(modelId, modelDir)
                val tts = loadedTts!!
                val sampleRate = ready.sampleRate
                val sentences = EmotionTextAnalyzer.analyze(
                    rawText = text,
                    headingPauseMs = headingPauseMs,
                    paragraphPauseMs = paragraphPauseMs,
                    autoProsodyEnabled = autoProsodyEnabled,
                    expressionIntensityPercent = expressionIntensityPercent,
                )

                val narratorVoice = resolveVoiceName(voiceName, ready.voices)
                val dialogueVoice = dialogueVoiceName
                    ?.takeIf { it.isNotBlank() && it in ready.voices }

                val minBufferSize = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(sampleRate / 2)
                val streamBufferBytes = maxOf(minBufferSize * 2, sampleRate).let { size ->
                    if (size % 2 == 0) size else size + 1
                }

                val audioTrack = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(streamBufferBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                track = audioTrack
                audioTrack.play()

                val baseSpeed = (speechRatePercent / 100f).coerceIn(0.25f, 4.0f)
                val basePitch = (pitchPercent / 100f).coerceIn(0.25f, 4.0f)

                var firstTtfaMs: Double? = null
                var totalSynthMs = 0.0
                var speechSamples = 0L
                var silenceSamples = 0L

                for ((index, sentence) in sentences.withIndex()) {
                    if (!waitIfPaused(audioTrack, cancelToken, pauseToken)) break

                    val spokenText = if (polishNormalizationEnabled && languageIso1 == "pl") {
                        PolishTextNormalizer.normalize(sentence.text, customDictionary)
                    } else {
                        sentence.text
                    }
                    if (spokenText.isBlank()) continue

                    onSegmentStarted?.invoke(sentence.text, index, sentences.size)

                    val targetVoice = if (sentence.isDialogue && dialogueVoice != null) {
                        dialogueVoice
                    } else {
                        narratorVoice
                    }
                    applyLanguageAndVoiceOnFfiThread(tts, ready.voices, languageIso1, targetVoice)

                    val sonic = SonicAudioProcessor(
                        sampleRate = sampleRate,
                        speed = (baseSpeed * sentence.prosody.speed).coerceIn(0.25f, 4.0f),
                        pitch = (basePitch * sentence.prosody.pitch).coerceIn(0.25f, 4.0f),
                        volume = sentence.prosody.volume,
                        emotion = sentence.prosody.emotion,
                    )

                    val result = tts.speak(spokenText) { rawPcm ->
                        if (!waitIfPaused(audioTrack, cancelToken, pauseToken)) return@speak false
                        sonic.processFloatToPcm16(rawPcm) { bytes, byteCount ->
                            speechSamples += byteCount / 2
                            writeAllToTrack(audioTrack, bytes, byteCount, cancelToken, pauseToken)
                        }
                    }

                    if (firstTtfaMs == null && result.ttfaMs > 0.0) {
                        firstTtfaMs = result.ttfaMs
                    }
                    totalSynthMs += result.totalMs

                    if (!waitIfPaused(audioTrack, cancelToken, pauseToken)) break

                    val flushedOk = sonic.flushToPcm16 { bytes, byteCount ->
                        speechSamples += byteCount / 2
                        writeAllToTrack(audioTrack, bytes, byteCount, cancelToken, pauseToken)
                    }
                    if (!flushedOk || cancelToken.get()) break

                    if (sentence.prosody.pauseAfterMs > 0) {
                        val silenceBytes = TextSegmenter.buildSilencePcm16(sampleRate, sentence.prosody.pauseAfterMs)
                        if (silenceBytes.isNotEmpty()) {
                            silenceSamples += silenceBytes.size / 2
                            if (!writeAllToTrack(audioTrack, silenceBytes, silenceBytes.size, cancelToken, pauseToken)) break
                        }
                    }
                }

                val totalFramesWritten = speechSamples + silenceSamples
                if (!cancelToken.get() && totalFramesWritten > 0L) {
                    var startWaitMs = android.os.SystemClock.elapsedRealtime()
                    val headNow = audioTrack.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    val remainingMs = ((totalFramesWritten - headNow).coerceAtLeast(0L) * 1000L) / sampleRate
                    val maxWaitMs = remainingMs.coerceIn(0L, 5000L) + 150L
                    while (!cancelToken.get()) {
                        if (pauseToken.get()) {
                            if (!waitIfPaused(audioTrack, cancelToken, pauseToken)) break
                            startWaitMs = android.os.SystemClock.elapsedRealtime()
                        }
                        val playedFrames = audioTrack.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                        if (playedFrames >= totalFramesWritten) break
                        if (android.os.SystemClock.elapsedRealtime() - startWaitMs >= maxWaitMs) break
                        try {
                            Thread.sleep(20L)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }

                val speechAudioMs = (speechSamples.toDouble() / sampleRate) * 1000.0
                val totalAudioMs = (totalFramesWritten.toDouble() / sampleRate) * 1000.0
                val rtf = if (speechAudioMs > 0.0) totalSynthMs / speechAudioMs else 0.0
                val metrics = SynthesisMetrics(
                    ttfaMs = firstTtfaMs ?: 0.0,
                    totalMs = totalSynthMs,
                    audioDurationMs = totalAudioMs,
                    rtf = rtf,
                    sampleRate = sampleRate,
                )
                _lastMetrics.value = metrics
                deferred.complete(metrics)
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
            } finally {
                if (activeCancelFlag === cancelToken) {
                    activeCancelFlag = null
                }
                if (activePauseFlag === pauseToken) {
                    activePauseFlag = null
                }
                _isPaused.value = false
                _isPlaying.value = false
                try {
                    if (cancelToken.get()) {
                        track?.pause()
                        track?.flush()
                    }
                    track?.stop()
                } catch (_: Exception) {
                }
                try {
                    track?.release()
                } catch (_: Exception) {
                }
            }
        }
        return deferred.await()
    }

    private fun waitIfPaused(
        track: AudioTrack?,
        cancelToken: AtomicBoolean,
        pauseToken: AtomicBoolean,
    ): Boolean {
        if (cancelToken.get()) return false
        if (!pauseToken.get()) return true
        var pausedTrack = false
        while (pauseToken.get() && !cancelToken.get()) {
            if (!pausedTrack) {
                runCatching { track?.pause() }
                pausedTrack = true
            }
            try {
                Thread.sleep(40L)
            } catch (_: InterruptedException) {
                return false
            }
        }
        if (cancelToken.get()) return false
        if (pausedTrack) {
            runCatching { track?.play() }
        }
        return true
    }

    private fun writeAllToTrack(
        track: AudioTrack?,
        bytes: ByteArray,
        byteCount: Int,
        cancelToken: AtomicBoolean,
        pauseToken: AtomicBoolean,
    ): Boolean {
        val t = track ?: return false
        var offset = 0
        val chunkLimit = 4096
        while (offset < byteCount) {
            if (!waitIfPaused(t, cancelToken, pauseToken)) return false
            val len = minOf(chunkLimit, byteCount - offset)
            val written = t.write(bytes, offset, len, AudioTrack.WRITE_BLOCKING)
            if (written < 0) return false
            offset += written
        }
        return true
    }
}
