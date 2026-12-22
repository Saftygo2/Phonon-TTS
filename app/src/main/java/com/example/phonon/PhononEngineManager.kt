package com.example.phonon

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.system.Os
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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

data class AudioSegmentChunk(
    val index: Int,
    val total: Int,
    val displayText: String,
    val pcmBytes: ByteArray,
    val byteCount: Int,
    val pauseBytes: ByteArray?,
    val ttfaMs: Double,
    val synthMs: Double,
    val speechSamples: Long,
    val silenceSamples: Long,
)

data class PlaybackSegmentProgress(
    val currentIndex: Int = 0,
    val totalCount: Int = 0,
    val currentText: String = "",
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
 * - Serializuje wszystkie wywołania JNI/FFI na jednowątkowym [ffiExecutor].
 * - Automatycznie usypia (zwalnia) model z pamięci RAM po 3 minutach bezczynności
 *   ([IDLE_UNLOAD_TIMEOUT_MS]) przy włączonym trybie oszczędzania baterii.
 * - Rozdziela generowanie segmentów od odtwarzania przez kolejkę [Channel] z limitem 2 segmentów
 *   do przodu (`Lookahead Prefetch`) dla płynnego czytania bez mikro-przerw.
 */
object PhononEngineManager {
    private const val TAG = "PhononEngineManager"
    const val DEFAULT_SAMPLE_RATE = 24000
    const val IDLE_UNLOAD_TIMEOUT_MS = 3L * 60L * 1000L
    const val LOOKAHEAD_PREFETCH_LIMIT = 2

    private val ffiExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "PhononFfiThread").apply {
            priority = Thread.MAX_PRIORITY - 1
        }
    }

    // Producenci zdań czekają tu na wolny silnik; sam silnik dostaje po jednym zdaniu naraz,
    // dzięki czemu inne żądania (np. systemowy TTS) nie czekają na koniec całego dokumentu.
    private val producerExecutor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "PhononProducer").apply { isDaemon = true }
    }

    private fun <T> onFfiThread(block: () -> T): T = try {
        ffiExecutor.submit<T>(block).get()
    } catch (e: java.util.concurrent.ExecutionException) {
        throw e.cause ?: e
    }

    private val idleScheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "PhononIdleUnload").apply {
            isDaemon = true
        }
    }
    private val consumerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val idleLock = Any()
    @Volatile
    private var idleAutoUnloadEnabled: Boolean = true
    private var activeOperationsCount: Int = 0
    private var lastActivityElapsedMs: Long = 0L
    private var idleUnloadFuture: ScheduledFuture<*>? = null

    private var loadedModelId: String? = null
    private var loadedModelDir: File? = null
    private var loadedMetadata: ModelMetadata? = null
    private var loadedTts: PhononTTS? = null
    private var loadedLanguageIso1: String? = null
    private var loadedVoiceName: String? = null
    private var loadedTemperature: Float? = null

    private val _loadState = MutableStateFlow<EngineLoadState>(EngineLoadState.Idle)
    val loadState: StateFlow<EngineLoadState> = _loadState.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _lastMetrics = MutableStateFlow<SynthesisMetrics?>(null)
    val lastMetrics: StateFlow<SynthesisMetrics?> = _lastMetrics.asStateFlow()

    private val _segmentProgress = MutableStateFlow(PlaybackSegmentProgress())
    val segmentProgress: StateFlow<PlaybackSegmentProgress> = _segmentProgress.asStateFlow()

    @Volatile
    private var activeCancelFlag: AtomicBoolean? = null

    @Volatile
    private var activePauseFlag: AtomicBoolean? = null

    @Volatile
    private var activeJumpFlag: AtomicInteger? = null

    @Volatile
    private var activeProducerCancelFlag: AtomicBoolean? = null

    @Volatile
    private var activeAudioTrack: AudioTrack? = null

    @Volatile
    private var activeSegmentIndex: Int = 0

    @Volatile
    private var activeSegmentTotal: Int = 0

    @Volatile
    private var activeVolumeMultiplier: Float = 1.0f

    fun setIdleAutoUnloadEnabled(enabled: Boolean) {
        synchronized(idleLock) {
            idleAutoUnloadEnabled = enabled
            if (!enabled) {
                idleUnloadFuture?.cancel(false)
                idleUnloadFuture = null
            } else if (activeOperationsCount == 0 && loadedTts != null) {
                lastActivityElapsedMs = SystemClock.elapsedRealtime()
                scheduleIdleUnloadLocked()
            }
        }
    }

    private fun onSynthesisStart() {
        synchronized(idleLock) {
            activeOperationsCount++
            idleUnloadFuture?.cancel(false)
            idleUnloadFuture = null
            lastActivityElapsedMs = SystemClock.elapsedRealtime()
        }
    }

    private fun onSynthesisFinish() {
        synchronized(idleLock) {
            activeOperationsCount = maxOf(0, activeOperationsCount - 1)
            lastActivityElapsedMs = SystemClock.elapsedRealtime()
            if (activeOperationsCount == 0 && idleAutoUnloadEnabled) {
                scheduleIdleUnloadLocked()
            }
        }
    }

    private fun scheduleIdleUnloadLocked(delayMs: Long = IDLE_UNLOAD_TIMEOUT_MS) {
        idleUnloadFuture?.cancel(false)
        idleUnloadFuture = idleScheduler.schedule(
            {
                ffiExecutor.execute {
                    val shouldFree = synchronized(idleLock) {
                        val elapsed = SystemClock.elapsedRealtime() - lastActivityElapsedMs
                        activeOperationsCount == 0 &&
                            idleAutoUnloadEnabled &&
                            loadedTts != null &&
                            elapsed >= delayMs - 1000L
                    }
                    if (shouldFree) {
                        Log.i(TAG, "Idle timeout reached (3 min) — freeing native model from RAM.")
                        freeModelOnFfiThread()
                    }
                }
            },
            delayMs,
            TimeUnit.MILLISECONDS,
        )
    }

    fun freeModel() {
        ffiExecutor.execute {
            val isIdle = synchronized(idleLock) { activeOperationsCount == 0 }
            if (isIdle) {
                freeModelOnFfiThread()
            }
        }
    }

    private fun freeModelOnFfiThread() {
        loadedTts?.close()
        loadedTts = null
        loadedModelId = null
        loadedModelDir = null
        loadedMetadata = null
        loadedLanguageIso1 = null
        loadedVoiceName = null
        loadedTemperature = null
        _loadState.value = EngineLoadState.Idle
    }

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
                synchronized(idleLock) {
                    lastActivityElapsedMs = SystemClock.elapsedRealtime()
                    if (activeOperationsCount == 0 && idleAutoUnloadEnabled) {
                        scheduleIdleUnloadLocked()
                    }
                }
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
                loadOnFfiThread(modelId, modelDir).also {
                    synchronized(idleLock) {
                        lastActivityElapsedMs = SystemClock.elapsedRealtime()
                        if (activeOperationsCount == 0 && idleAutoUnloadEnabled) {
                            scheduleIdleUnloadLocked()
                        }
                    }
                }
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

        freeModelOnFfiThread()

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
                freeModelOnFfiThread()
            }
            done.complete(Unit)
        }
        done.await()
    }

    fun cancelActiveSynthesis() {
        activeCancelFlag?.set(true)
        activeProducerCancelFlag?.set(true)
        activePauseFlag?.set(false)
        activeJumpFlag?.set(-1)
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

    fun skipToNextSegment(): Boolean {
        val jumpFlag = activeJumpFlag ?: return false
        val total = activeSegmentTotal
        if (!_isPlaying.value || total <= 1) return false
        val current = activeSegmentIndex.coerceIn(0, total - 1)
        if (current >= total - 1) return false
        jumpFlag.set(current + 1)
        activeProducerCancelFlag?.set(true)
        return true
    }

    fun skipToPreviousSegment(): Boolean {
        val jumpFlag = activeJumpFlag ?: return false
        val total = activeSegmentTotal
        if (!_isPlaying.value || total <= 0) return false
        val current = activeSegmentIndex.coerceIn(0, total - 1)
        val target = (current - 1).coerceAtLeast(0)
        jumpFlag.set(target)
        activeProducerCancelFlag?.set(true)
        return true
    }

    suspend fun fadeOutVolume(durationMs: Long = 2000L) {
        val track = activeAudioTrack ?: return
        val steps = 20
        val stepDelayMs = (durationMs / steps).coerceAtLeast(10L)
        for (i in 1..steps) {
            if (activeAudioTrack !== track || activeCancelFlag?.get() == true) break
            val vol = (1.0f - (i.toFloat() / steps)).coerceIn(0.0f, 1.0f)
            activeVolumeMultiplier = vol
            runCatching { track.setVolume(vol) }
            delay(stepDelayMs)
        }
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

    private fun applyTemperatureOnFfiThread(tts: PhononTTS, temperature: Float) {
        val clamped = temperature.coerceIn(0.0f, SamplingTemperature.MAX_PERCENT / 100f)
        val current = loadedTemperature
        if (current != null && kotlin.math.abs(current - clamped) < 0.001f) return
        runCatching {
            tts.setTemperature(clamped)
            loadedTemperature = clamped
        }.onFailure { err ->
            Log.w(TAG, "Failed to set sampling temperature=$clamped", err)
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
        samplingTemperature: Float = SamplingTemperature.percentToFloat(SamplingTemperature.DEFAULT_PERCENT),
        polishNormalizationEnabled: Boolean = true,
        customDictionary: Map<String, String> = emptyMap(),
        skipFootnotesAndSeparators: Boolean = true,
        autoEnglishPronunciationEnabled: Boolean = true,
        cancelToken: AtomicBoolean,
        onPcm16: (bytes: ByteArray, byteCount: Int) -> Boolean,
    ): SynthesisMetrics {
        onSynthesisStart()
        val future = ffiExecutor.submit<SynthesisMetrics> {
            val ready = loadOnFfiThread(modelId, modelDir)
            val tts = loadedTts ?: throw IllegalStateException("Brak załadowanego modelu")
            val finalSegmentText = if (polishNormalizationEnabled && languageIso1 == "pl") {
                PolishTextNormalizer.normalize(
                    text = segmentText,
                    customDictionary = customDictionary,
                    skipFootnotesAndSeparators = skipFootnotesAndSeparators,
                    autoEnglishPronunciationEnabled = autoEnglishPronunciationEnabled,
                )
            } else if (skipFootnotesAndSeparators) {
                PolishTextNormalizer.stripFootnotesAndSeparators(segmentText)
            } else {
                segmentText
            }
            if (finalSegmentText.isBlank() || cancelToken.get()) {
                return@submit SynthesisMetrics(0.0, 0.0, 0.0, 0.0, ready.sampleRate)
            }

            applyLanguageAndVoiceOnFfiThread(tts, ready.voices, languageIso1, voiceName)
            applyTemperatureOnFfiThread(tts, samplingTemperature)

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
            onSynthesisFinish()
        }
    }

    /**
     * Wielozdaniowa synteza dla systemowego [android.speech.tts.TextToSpeechService] z buforowaniem
     * z wyprzedzeniem (`Lookahead Prefetch`, max 2 segmenty w kanale [Channel]).
     */
    fun streamPrefetchedSegmentsBlocking(
        modelId: String,
        modelDir: File,
        languageIso1: String,
        narratorVoiceName: String?,
        dialogueVoiceName: String?,
        sentences: List<AnalyzedSentence>,
        systemRate: Float,
        systemPitch: Float,
        autoProsodyEnabled: Boolean = true,
        expressionIntensityPercent: Int = EmotionTextAnalyzer.DEFAULT_EXPRESSION_INTENSITY_PERCENT,
        samplingTemperaturePercent: Int = SamplingTemperature.DEFAULT_PERCENT,
        dynamicTemperatureEnabled: Boolean = false,
        polishNormalizationEnabled: Boolean,
        customDictionary: Map<String, String>,
        skipFootnotesAndSeparators: Boolean = true,
        autoEnglishPronunciationEnabled: Boolean = true,
        cancelToken: AtomicBoolean,
        onAudioBytes: (bytes: ByteArray, byteCount: Int) -> Boolean,
    ) {
        if (sentences.isEmpty() || cancelToken.get()) return
        onSynthesisStart()

        val channel = Channel<AudioSegmentChunk>(capacity = LOOKAHEAD_PREFETCH_LIMIT)
        val lookaheadPermits = Semaphore(LOOKAHEAD_PREFETCH_LIMIT)
        val producerCancel = AtomicBoolean(false)

        val producerFuture = producerExecutor.submit {
            try {
                for ((index, sentence) in sentences.withIndex()) {
                    if (cancelToken.get() || producerCancel.get()) break
                    if (index > 0) {
                        while (!cancelToken.get() && !producerCancel.get()) {
                            if (lookaheadPermits.tryAcquire(40L, TimeUnit.MILLISECONDS)) break
                        }
                        if (cancelToken.get() || producerCancel.get()) break
                    }

                    val chunk = onFfiThread {
                        val ready = loadOnFfiThread(modelId, modelDir)
                        val tts = loadedTts ?: throw IllegalStateException("Brak załadowanego modelu")
                        synthesizeSentenceChunkOnFfiThread(
                            tts = tts,
                            ready = ready,
                            sentence = sentence,
                            index = index,
                            total = sentences.size,
                            languageIso1 = languageIso1,
                            narratorVoice = resolveVoiceName(narratorVoiceName, ready.voices),
                            dialogueVoice = dialogueVoiceName?.takeIf { it.isNotBlank() && it in ready.voices },
                            baseSpeed = systemRate,
                            basePitch = systemPitch,
                            autoProsodyEnabled = autoProsodyEnabled,
                            expressionIntensityPercent = expressionIntensityPercent,
                            samplingTemperaturePercent = samplingTemperaturePercent,
                            dynamicTemperatureEnabled = dynamicTemperatureEnabled,
                            polishNormalizationEnabled = polishNormalizationEnabled,
                            customDictionary = customDictionary,
                            skipFootnotesAndSeparators = skipFootnotesAndSeparators,
                            autoEnglishPronunciationEnabled = autoEnglishPronunciationEnabled,
                            cancelToken = cancelToken,
                            producerCancel = producerCancel,
                        )
                    } ?: continue

                    if (cancelToken.get() || producerCancel.get()) break
                    runBlocking {
                        channel.send(chunk)
                    }
                }
                channel.close()
            } catch (_: CancellationException) {
                channel.close()
            } catch (t: Throwable) {
                if (!cancelToken.get() && !producerCancel.get()) {
                    channel.close(t)
                } else {
                    channel.close()
                }
            }
        }

        try {
            runBlocking {
                while (!cancelToken.get()) {
                    val result = channel.receiveCatching()
                    if (result.isClosed) {
                        result.exceptionOrNull()?.let { throw it }
                        break
                    }
                    val chunk = result.getOrThrow()
                    if (chunk.byteCount > 0 && !onAudioBytes(chunk.pcmBytes, chunk.byteCount)) {
                        producerCancel.set(true)
                        break
                    }
                    val pause = chunk.pauseBytes
                    if (pause != null && pause.isNotEmpty() && !onAudioBytes(pause, pause.size)) {
                        producerCancel.set(true)
                        break
                    }
                    lookaheadPermits.release()
                }
            }
        } finally {
            producerCancel.set(true)
            channel.cancel()
            runCatching { producerFuture.get(1500L, TimeUnit.MILLISECONDS) }
            onSynthesisFinish()
        }
    }

    /**
     * Syntetyzuje i odtwarza tekst podzielony na zdania przez [EmotionTextAnalyzer].
     * Gdy [lookaheadPrefetchEnabled] jest aktywne dla żądań wielozdaniowych, używa kolejki
     * Producent/Konsument ([Channel] z limitem 2 segmentów do przodu) eliminującej mikro-przerwy.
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
        samplingTemperaturePercent: Int = SamplingTemperature.DEFAULT_PERCENT,
        dynamicTemperatureEnabled: Boolean = false,
        polishNormalizationEnabled: Boolean = true,
        customDictionary: Map<String, String> = emptyMap(),
        batchNeutralSentences: Boolean = true,
        lookaheadPrefetchEnabled: Boolean = true,
        skipFootnotesAndSeparators: Boolean = true,
        autoEnglishPronunciationEnabled: Boolean = true,
        cancelToken: AtomicBoolean,
        pauseToken: AtomicBoolean = AtomicBoolean(false),
        onSegmentStarted: ((segmentText: String, index: Int, total: Int) -> Unit)? = null,
    ): SynthesisMetrics {
        val jumpToken = AtomicInteger(-1)
        activeCancelFlag = cancelToken
        activePauseFlag = pauseToken
        activeJumpFlag = jumpToken
        activeVolumeMultiplier = 1.0f
        _isPlaying.value = true
        _isPaused.value = pauseToken.get()
        onSynthesisStart()

        val deferred = CompletableDeferred<SynthesisMetrics>()

        val sentences = EmotionTextAnalyzer.analyze(
            rawText = text,
            headingPauseMs = headingPauseMs,
            paragraphPauseMs = paragraphPauseMs,
            autoProsodyEnabled = autoProsodyEnabled,
            expressionIntensityPercent = expressionIntensityPercent,
            batchNeutralSentences = batchNeutralSentences,
            skipFootnotesAndSeparators = skipFootnotesAndSeparators,
        )

        if (sentences.isEmpty()) {
            cleanupPlaybackFlags(cancelToken, pauseToken, jumpToken)
            onSynthesisFinish()
            return SynthesisMetrics(0.0, 0.0, 0.0, 0.0, DEFAULT_SAMPLE_RATE)
        }

        activeSegmentIndex = 0
        activeSegmentTotal = sentences.size
        _segmentProgress.value = PlaybackSegmentProgress(1, sentences.size, sentences.first().text)

        if (lookaheadPrefetchEnabled && sentences.size > 1) {
            consumerScope.launch {
                try {
                    val metrics = playPreviewLookaheadConsumer(
                        modelId = modelId,
                        modelDir = modelDir,
                        languageIso1 = languageIso1,
                        voiceName = voiceName,
                        dialogueVoiceName = dialogueVoiceName,
                        sentences = sentences,
                        speechRatePercent = speechRatePercent,
                        pitchPercent = pitchPercent,
                        autoProsodyEnabled = autoProsodyEnabled,
                        expressionIntensityPercent = expressionIntensityPercent,
                        samplingTemperaturePercent = samplingTemperaturePercent,
                        dynamicTemperatureEnabled = dynamicTemperatureEnabled,
                        polishNormalizationEnabled = polishNormalizationEnabled,
                        customDictionary = customDictionary,
                        skipFootnotesAndSeparators = skipFootnotesAndSeparators,
                        autoEnglishPronunciationEnabled = autoEnglishPronunciationEnabled,
                        cancelToken = cancelToken,
                        pauseToken = pauseToken,
                        jumpToken = jumpToken,
                        onSegmentStarted = onSegmentStarted,
                    )
                    _lastMetrics.value = metrics
                    deferred.complete(metrics)
                } catch (t: Throwable) {
                    deferred.completeExceptionally(t)
                } finally {
                    cleanupPlaybackFlags(cancelToken, pauseToken, jumpToken)
                    onSynthesisFinish()
                }
            }
            return deferred.await()
        }

        ffiExecutor.execute {
            var track: AudioTrack? = null
            try {
                val ready = loadOnFfiThread(modelId, modelDir)
                val tts = loadedTts!!
                val sampleRate = ready.sampleRate

                val narratorVoice = resolveVoiceName(voiceName, ready.voices)
                val dialogueVoice = dialogueVoiceName
                    ?.takeIf { it.isNotBlank() && it in ready.voices }

                val audioTrack = createStreamingAudioTrack(sampleRate)
                track = audioTrack
                activeAudioTrack = audioTrack
                runCatching { audioTrack.setVolume(activeVolumeMultiplier) }
                audioTrack.play()

                val baseSpeed = (speechRatePercent / 100f).coerceIn(0.25f, 4.0f)
                val basePitch = (pitchPercent / 100f).coerceIn(0.25f, 4.0f)

                var firstTtfaMs: Double? = null
                var totalSynthMs = 0.0
                var speechSamples = 0L
                var silenceSamples = 0L

                var index = 0
                while (index < sentences.size && !cancelToken.get()) {
                    val pendingJumpBefore = jumpToken.getAndSet(-1)
                    if (pendingJumpBefore >= 0) {
                        flushTrackForJump(audioTrack, pauseToken)
                        index = pendingJumpBefore.coerceIn(0, sentences.lastIndex)
                        continue
                    }

                    val sentence = sentences[index]
                    activeSegmentIndex = index
                    _segmentProgress.value = PlaybackSegmentProgress(index + 1, sentences.size, sentence.text)
                    onSegmentStarted?.invoke(sentence.text, index, sentences.size)

                    if (!waitIfPaused(audioTrack, cancelToken, pauseToken, jumpToken)) break
                    val jumpAfterPause = jumpToken.getAndSet(-1)
                    if (jumpAfterPause >= 0) {
                        flushTrackForJump(audioTrack, pauseToken)
                        index = jumpAfterPause.coerceIn(0, sentences.lastIndex)
                        continue
                    }

                    val spokenText = if (polishNormalizationEnabled && languageIso1 == "pl") {
                        PolishTextNormalizer.normalize(
                            text = sentence.text,
                            customDictionary = customDictionary,
                            skipFootnotesAndSeparators = skipFootnotesAndSeparators,
                            autoEnglishPronunciationEnabled = autoEnglishPronunciationEnabled,
                        )
                    } else if (skipFootnotesAndSeparators) {
                        PolishTextNormalizer.stripFootnotesAndSeparators(sentence.text)
                    } else {
                        sentence.text
                    }
                    if (spokenText.isBlank()) {
                        index++
                        continue
                    }

                    val targetVoice = if (sentence.isDialogue && dialogueVoice != null) {
                        dialogueVoice
                    } else {
                        narratorVoice
                    }
                    applyLanguageAndVoiceOnFfiThread(tts, ready.voices, languageIso1, targetVoice)
                    applyTemperatureOnFfiThread(
                        tts,
                        SamplingTemperature.resolve(
                            baseTemperaturePercent = samplingTemperaturePercent,
                            dynamicEnabled = dynamicTemperatureEnabled,
                            autoProsodyEnabled = autoProsodyEnabled,
                            expressionIntensityPercent = expressionIntensityPercent,
                            emotion = sentence.prosody.emotion,
                            isDialogue = sentence.isDialogue,
                            hasExclamation = '!' in sentence.text,
                        ),
                    )

                    val sonic = SonicAudioProcessor(
                        sampleRate = sampleRate,
                        speed = (baseSpeed * sentence.prosody.speed).coerceIn(0.25f, 4.0f),
                        pitch = (basePitch * sentence.prosody.pitch).coerceIn(0.25f, 4.0f),
                        volume = sentence.prosody.volume,
                        emotion = sentence.prosody.emotion,
                    )

                    val result = tts.speak(spokenText) { rawPcm ->
                        if (jumpToken.get() >= 0) return@speak false
                        if (!waitIfPaused(audioTrack, cancelToken, pauseToken, jumpToken)) return@speak false
                        if (jumpToken.get() >= 0) return@speak false
                        sonic.processFloatToPcm16(rawPcm) { bytes, byteCount ->
                            if (jumpToken.get() >= 0) return@processFloatToPcm16 false
                            speechSamples += byteCount / 2
                            writeAllToTrack(audioTrack, bytes, byteCount, cancelToken, pauseToken, jumpToken)
                        }
                    }

                    if (firstTtfaMs == null && result.ttfaMs > 0.0) {
                        firstTtfaMs = result.ttfaMs
                    }
                    totalSynthMs += result.totalMs

                    val jumpDuringSpeak = jumpToken.getAndSet(-1)
                    if (jumpDuringSpeak >= 0) {
                        flushTrackForJump(audioTrack, pauseToken)
                        index = jumpDuringSpeak.coerceIn(0, sentences.lastIndex)
                        continue
                    }

                    if (!waitIfPaused(audioTrack, cancelToken, pauseToken, jumpToken)) break
                    val jumpBeforeFlush = jumpToken.getAndSet(-1)
                    if (jumpBeforeFlush >= 0) {
                        flushTrackForJump(audioTrack, pauseToken)
                        index = jumpBeforeFlush.coerceIn(0, sentences.lastIndex)
                        continue
                    }

                    val flushedOk = sonic.flushToPcm16 { bytes, byteCount ->
                        if (jumpToken.get() >= 0) return@flushToPcm16 false
                        speechSamples += byteCount / 2
                        writeAllToTrack(audioTrack, bytes, byteCount, cancelToken, pauseToken, jumpToken)
                    }
                    val jumpDuringFlush = jumpToken.getAndSet(-1)
                    if (jumpDuringFlush >= 0) {
                        flushTrackForJump(audioTrack, pauseToken)
                        index = jumpDuringFlush.coerceIn(0, sentences.lastIndex)
                        continue
                    }
                    if (!flushedOk || cancelToken.get()) break

                    if (sentence.prosody.pauseAfterMs > 0) {
                        val silenceBytes = TextSegmenter.buildSilencePcm16(sampleRate, sentence.prosody.pauseAfterMs)
                        if (silenceBytes.isNotEmpty()) {
                            silenceSamples += silenceBytes.size / 2
                            val okPause = writeAllToTrack(audioTrack, silenceBytes, silenceBytes.size, cancelToken, pauseToken, jumpToken)
                            val jumpDuringPause = jumpToken.getAndSet(-1)
                            if (jumpDuringPause >= 0) {
                                flushTrackForJump(audioTrack, pauseToken)
                                index = jumpDuringPause.coerceIn(0, sentences.lastIndex)
                                continue
                            }
                            if (!okPause) break
                        }
                    }

                    index++
                    if (index >= sentences.size && !cancelToken.get()) {
                        drainAudioTrack(audioTrack, speechSamples + silenceSamples, sampleRate, cancelToken, pauseToken, jumpToken)
                        val jumpAfterDrain = jumpToken.getAndSet(-1)
                        if (jumpAfterDrain >= 0) {
                            flushTrackForJump(audioTrack, pauseToken)
                            index = jumpAfterDrain.coerceIn(0, sentences.lastIndex)
                        }
                    }
                }

                val totalFramesWritten = speechSamples + silenceSamples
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
                releaseAudioTrack(track, cancelToken)
                cleanupPlaybackFlags(cancelToken, pauseToken, jumpToken)
                onSynthesisFinish()
            }
        }
        return deferred.await()
    }

    private suspend fun playPreviewLookaheadConsumer(
        modelId: String,
        modelDir: File,
        languageIso1: String,
        voiceName: String?,
        dialogueVoiceName: String?,
        sentences: List<AnalyzedSentence>,
        speechRatePercent: Int,
        pitchPercent: Int,
        autoProsodyEnabled: Boolean = true,
        expressionIntensityPercent: Int = EmotionTextAnalyzer.DEFAULT_EXPRESSION_INTENSITY_PERCENT,
        samplingTemperaturePercent: Int = SamplingTemperature.DEFAULT_PERCENT,
        dynamicTemperatureEnabled: Boolean = false,
        polishNormalizationEnabled: Boolean,
        customDictionary: Map<String, String>,
        skipFootnotesAndSeparators: Boolean,
        autoEnglishPronunciationEnabled: Boolean = true,
        cancelToken: AtomicBoolean,
        pauseToken: AtomicBoolean,
        jumpToken: AtomicInteger,
        onSegmentStarted: ((segmentText: String, index: Int, total: Int) -> Unit)?,
    ): SynthesisMetrics {
        val ready = ensureLoaded(modelId, modelDir)
        val sampleRate = ready.sampleRate
        val audioTrack = createStreamingAudioTrack(sampleRate)
        activeAudioTrack = audioTrack
        runCatching { audioTrack.setVolume(activeVolumeMultiplier) }
        audioTrack.play()

        val baseSpeed = (speechRatePercent / 100f).coerceIn(0.25f, 4.0f)
        val basePitch = (pitchPercent / 100f).coerceIn(0.25f, 4.0f)

        var firstTtfaMs: Double? = null
        var totalSynthMs = 0.0
        var speechSamples = 0L
        var silenceSamples = 0L
        var nextSegmentIndex = 0

        try {
            while (nextSegmentIndex < sentences.size && !cancelToken.get()) {
                val pendingJumpStart = jumpToken.getAndSet(-1)
                if (pendingJumpStart >= 0) {
                    flushTrackForJump(audioTrack, pauseToken)
                    nextSegmentIndex = pendingJumpStart.coerceIn(0, sentences.lastIndex)
                }

                if (pauseToken.get()) {
                    val pausedSentence = sentences[nextSegmentIndex]
                    activeSegmentIndex = nextSegmentIndex
                    _segmentProgress.value = PlaybackSegmentProgress(
                        currentIndex = nextSegmentIndex + 1,
                        totalCount = sentences.size,
                        currentText = pausedSentence.text,
                    )
                    onSegmentStarted?.invoke(pausedSentence.text, nextSegmentIndex, sentences.size)
                    if (!waitIfPaused(audioTrack, cancelToken, pauseToken, jumpToken)) break
                    val jumpAfterPause = jumpToken.getAndSet(-1)
                    if (jumpAfterPause >= 0) {
                        flushTrackForJump(audioTrack, pauseToken)
                        nextSegmentIndex = jumpAfterPause.coerceIn(0, sentences.lastIndex)
                        continue
                    }
                }

                val channel = Channel<AudioSegmentChunk>(capacity = LOOKAHEAD_PREFETCH_LIMIT)
                val lookaheadPermits = Semaphore(LOOKAHEAD_PREFETCH_LIMIT)
                val producerCancel = AtomicBoolean(false)
                activeProducerCancelFlag = producerCancel
                val batchStartIdx = nextSegmentIndex

                producerExecutor.execute {
                    try {
                        for (idx in batchStartIdx until sentences.size) {
                            if (cancelToken.get() || producerCancel.get()) break
                            if (idx > batchStartIdx) {
                                while (!cancelToken.get() && !producerCancel.get()) {
                                    if (lookaheadPermits.tryAcquire(40L, TimeUnit.MILLISECONDS)) break
                                }
                                if (cancelToken.get() || producerCancel.get()) break
                            }

                            val chunk = onFfiThread {
                                val readyOnFfi = loadOnFfiThread(modelId, modelDir)
                                val tts = loadedTts ?: throw IllegalStateException("Brak załadowanego modelu")
                                synthesizeSentenceChunkOnFfiThread(
                                    tts = tts,
                                    ready = readyOnFfi,
                                    sentence = sentences[idx],
                                    index = idx,
                                    total = sentences.size,
                                    languageIso1 = languageIso1,
                                    narratorVoice = resolveVoiceName(voiceName, readyOnFfi.voices),
                                    dialogueVoice = dialogueVoiceName?.takeIf { it.isNotBlank() && it in readyOnFfi.voices },
                                    baseSpeed = baseSpeed,
                                    basePitch = basePitch,
                                    autoProsodyEnabled = autoProsodyEnabled,
                                    expressionIntensityPercent = expressionIntensityPercent,
                                    samplingTemperaturePercent = samplingTemperaturePercent,
                                    dynamicTemperatureEnabled = dynamicTemperatureEnabled,
                                    polishNormalizationEnabled = polishNormalizationEnabled,
                                    customDictionary = customDictionary,
                                    skipFootnotesAndSeparators = skipFootnotesAndSeparators,
                                    autoEnglishPronunciationEnabled = autoEnglishPronunciationEnabled,
                                    cancelToken = cancelToken,
                                    producerCancel = producerCancel,
                                )
                            } ?: continue

                            if (cancelToken.get() || producerCancel.get()) break
                            runBlocking {
                                channel.send(chunk)
                            }
                        }
                        channel.close()
                    } catch (_: CancellationException) {
                        channel.close()
                    } catch (t: Throwable) {
                        if (!cancelToken.get() && !producerCancel.get()) {
                            channel.close(t)
                        } else {
                            channel.close()
                        }
                    }
                }

                var interruptedByControl = false
                try {
                    while (!cancelToken.get()) {
                        val preReceiveJump = jumpToken.getAndSet(-1)
                        if (preReceiveJump >= 0) {
                            producerCancel.set(true)
                            channel.cancel()
                            flushTrackForJump(audioTrack, pauseToken)
                            nextSegmentIndex = preReceiveJump.coerceIn(0, sentences.lastIndex)
                            interruptedByControl = true
                            break
                        }

                        val received = channel.receiveCatching()
                        if (received.isClosed) {
                            received.exceptionOrNull()?.let { throw it }
                            val closedJump = jumpToken.getAndSet(-1)
                            if (closedJump >= 0) {
                                flushTrackForJump(audioTrack, pauseToken)
                                nextSegmentIndex = closedJump.coerceIn(0, sentences.lastIndex)
                            } else if (!producerCancel.get()) {
                                nextSegmentIndex = sentences.size
                            }
                            break
                        }

                        val chunk = received.getOrThrow()
                        nextSegmentIndex = chunk.index + 1
                        activeSegmentIndex = chunk.index
                        _segmentProgress.value = PlaybackSegmentProgress(
                            currentIndex = chunk.index + 1,
                            totalCount = chunk.total,
                            currentText = chunk.displayText,
                        )

                        if (firstTtfaMs == null && chunk.ttfaMs > 0.0) {
                            firstTtfaMs = chunk.ttfaMs
                        }
                        totalSynthMs += chunk.synthMs
                        onSegmentStarted?.invoke(chunk.displayText, chunk.index, chunk.total)

                        var offset = 0
                        val chunkLimit = 2048
                        while (offset < chunk.byteCount && !cancelToken.get()) {
                            val jumpNow = jumpToken.getAndSet(-1)
                            if (jumpNow >= 0) {
                                producerCancel.set(true)
                                channel.cancel()
                                flushTrackForJump(audioTrack, pauseToken)
                                nextSegmentIndex = jumpNow.coerceIn(0, sentences.lastIndex)
                                interruptedByControl = true
                                break
                            }
                            if (pauseToken.get()) {
                                // Nic nie wyrzucamy: producent sam stanie na limicie kolejki, a po wznowieniu
                                // dokończymy to samo zdanie i pauzę po nim.
                                if (!waitIfPaused(audioTrack, cancelToken, pauseToken, jumpToken)) break
                                val jumpAfterPause = jumpToken.getAndSet(-1)
                                if (jumpAfterPause >= 0) {
                                    producerCancel.set(true)
                                    channel.cancel()
                                    interruptedByControl = true
                                    flushTrackForJump(audioTrack, pauseToken)
                                    nextSegmentIndex = jumpAfterPause.coerceIn(0, sentences.lastIndex)
                                    break
                                }
                            }
                            if (cancelToken.get()) break
                            val len = minOf(chunkLimit, chunk.byteCount - offset)
                            val written = audioTrack.write(chunk.pcmBytes, offset, len, AudioTrack.WRITE_BLOCKING)
                            if (written < 0) break
                            speechSamples += written / 2
                            offset += written
                        }

                        if (cancelToken.get() || interruptedByControl) break

                        val pause = chunk.pauseBytes
                        if (pause != null && pause.isNotEmpty()) {
                            var pOff = 0
                            while (pOff < pause.size && !cancelToken.get()) {
                                val jumpNow = jumpToken.getAndSet(-1)
                                if (jumpNow >= 0) {
                                    producerCancel.set(true)
                                    channel.cancel()
                                    flushTrackForJump(audioTrack, pauseToken)
                                    nextSegmentIndex = jumpNow.coerceIn(0, sentences.lastIndex)
                                    interruptedByControl = true
                                    break
                                }
                                if (pauseToken.get()) {
                                    // Nic nie wyrzucamy: producent sam stanie na limicie kolejki, a po wznowieniu
                                    // dokończymy to samo zdanie i pauzę po nim.
                                    if (!waitIfPaused(audioTrack, cancelToken, pauseToken, jumpToken)) break
                                    val jumpAfterPause = jumpToken.getAndSet(-1)
                                    if (jumpAfterPause >= 0) {
                                        producerCancel.set(true)
                                        channel.cancel()
                                        interruptedByControl = true
                                        flushTrackForJump(audioTrack, pauseToken)
                                        nextSegmentIndex = jumpAfterPause.coerceIn(0, sentences.lastIndex)
                                        break
                                    }
                                }
                                if (cancelToken.get()) break
                                val len = minOf(chunkLimit, pause.size - pOff)
                                val written = audioTrack.write(pause, pOff, len, AudioTrack.WRITE_BLOCKING)
                                if (written < 0) break
                                silenceSamples += written / 2
                                pOff += written
                            }
                        }

                        if (cancelToken.get() || interruptedByControl) break
                        lookaheadPermits.release()
                    }
                } finally {
                    producerCancel.set(true)
                    if (activeProducerCancelFlag === producerCancel) {
                        activeProducerCancelFlag = null
                    }
                    channel.cancel()
                }

                if (nextSegmentIndex >= sentences.size && jumpToken.get() < 0 && !cancelToken.get()) {
                    drainAudioTrack(audioTrack, speechSamples + silenceSamples, sampleRate, cancelToken, pauseToken, jumpToken)
                    val jumpAfterDrain = jumpToken.getAndSet(-1)
                    if (jumpAfterDrain >= 0) {
                        flushTrackForJump(audioTrack, pauseToken)
                        nextSegmentIndex = jumpAfterDrain.coerceIn(0, sentences.lastIndex)
                    }
                }
            }

            val totalFramesWritten = speechSamples + silenceSamples
            val speechAudioMs = (speechSamples.toDouble() / sampleRate) * 1000.0
            val totalAudioMs = (totalFramesWritten.toDouble() / sampleRate) * 1000.0
            val rtf = if (speechAudioMs > 0.0) totalSynthMs / speechAudioMs else 0.0
            return SynthesisMetrics(
                ttfaMs = firstTtfaMs ?: 0.0,
                totalMs = totalSynthMs,
                audioDurationMs = totalAudioMs,
                rtf = rtf,
                sampleRate = sampleRate,
            )
        } finally {
            releaseAudioTrack(audioTrack, cancelToken)
        }
    }

    private fun flushTrackForJump(audioTrack: AudioTrack, pauseToken: AtomicBoolean) {
        runCatching {
            audioTrack.pause()
            audioTrack.flush()
            if (!pauseToken.get()) {
                audioTrack.play()
            }
        }
    }

    /**
     * Eksportuje cały tekst (z normalizacją, emocjami, przełączaniem głosów, DSP i pauzami PCM)
     * do lekkiego skompresowanego pliku `.m4a` (AAC-LC 96 kbps) przy użyciu sprzętowego [MediaCodec].
     */
    suspend fun exportToM4aStream(
        modelId: String,
        modelDir: File,
        languageIso1: String,
        voiceName: String?,
        dialogueVoiceName: String?,
        text: String,
        speechRatePercent: Int,
        pitchPercent: Int,
        headingPauseMs: Int,
        paragraphPauseMs: Int,
        autoProsodyEnabled: Boolean,
        expressionIntensityPercent: Int,
        samplingTemperaturePercent: Int = SamplingTemperature.DEFAULT_PERCENT,
        dynamicTemperatureEnabled: Boolean = false,
        polishNormalizationEnabled: Boolean,
        customDictionary: Map<String, String>,
        batchNeutralSentences: Boolean,
        skipFootnotesAndSeparators: Boolean = true,
        autoEnglishPronunciationEnabled: Boolean = true,
        cacheDir: File,
        cancelToken: AtomicBoolean,
        openOutputStream: () -> OutputStream,
    ): SynthesisMetrics {
        onSynthesisStart()
        val deferred = CompletableDeferred<SynthesisMetrics>()
        val tempM4a = File.createTempFile("phonon_export_", ".m4a", cacheDir)

        ffiExecutor.execute {
            try {
                val ready = loadOnFfiThread(modelId, modelDir)
                val tts = loadedTts ?: throw IllegalStateException("Brak załadowanego modelu")
                val sampleRate = ready.sampleRate
                val sentences = EmotionTextAnalyzer.analyze(
                    rawText = text,
                    headingPauseMs = headingPauseMs,
                    paragraphPauseMs = paragraphPauseMs,
                    autoProsodyEnabled = autoProsodyEnabled,
                    expressionIntensityPercent = expressionIntensityPercent,
                    batchNeutralSentences = batchNeutralSentences,
                    skipFootnotesAndSeparators = skipFootnotesAndSeparators,
                )

                val narratorVoice = resolveVoiceName(voiceName, ready.voices)
                val dialogueVoice = dialogueVoiceName?.takeIf { it.isNotBlank() && it in ready.voices }
                val baseSpeed = (speechRatePercent / 100f).coerceIn(0.25f, 4.0f)
                val basePitch = (pitchPercent / 100f).coerceIn(0.25f, 4.0f)

                var speechSamples = 0L
                var silenceSamples = 0L
                var firstTtfaMs: Double? = null
                var totalSynthMs = 0.0

                AudioFileExporter.M4aStreamEncoder(
                    outputFile = tempM4a,
                    sampleRate = sampleRate,
                ).use { encoder ->
                    for (sentence in sentences) {
                        if (cancelToken.get()) break
                        val spokenText = if (polishNormalizationEnabled && languageIso1 == "pl") {
                            PolishTextNormalizer.normalize(
                                text = sentence.text,
                                customDictionary = customDictionary,
                                skipFootnotesAndSeparators = skipFootnotesAndSeparators,
                                autoEnglishPronunciationEnabled = autoEnglishPronunciationEnabled,
                            )
                        } else if (skipFootnotesAndSeparators) {
                            PolishTextNormalizer.stripFootnotesAndSeparators(sentence.text)
                        } else {
                            sentence.text
                        }
                        if (spokenText.isBlank()) continue

                        val targetVoice = if (sentence.isDialogue && dialogueVoice != null) {
                            dialogueVoice
                        } else {
                            narratorVoice
                        }
                        applyLanguageAndVoiceOnFfiThread(tts, ready.voices, languageIso1, targetVoice)
                        applyTemperatureOnFfiThread(
                            tts,
                            SamplingTemperature.resolve(
                                baseTemperaturePercent = samplingTemperaturePercent,
                                dynamicEnabled = dynamicTemperatureEnabled,
                                autoProsodyEnabled = autoProsodyEnabled,
                                expressionIntensityPercent = expressionIntensityPercent,
                                emotion = sentence.prosody.emotion,
                                isDialogue = sentence.isDialogue,
                                hasExclamation = '!' in sentence.text,
                            ),
                        )

                        val sonic = SonicAudioProcessor(
                            sampleRate = sampleRate,
                            speed = (baseSpeed * sentence.prosody.speed).coerceIn(0.25f, 4.0f),
                            pitch = (basePitch * sentence.prosody.pitch).coerceIn(0.25f, 4.0f),
                            volume = sentence.prosody.volume,
                            emotion = sentence.prosody.emotion,
                        )

                        val result = tts.speak(spokenText) { rawPcm ->
                            if (cancelToken.get()) return@speak false
                            sonic.processFloatToPcm16(rawPcm) { bytes, byteCount ->
                                if (cancelToken.get()) return@processFloatToPcm16 false
                                encoder.writePcm16(bytes, byteCount)
                                speechSamples += byteCount / 2
                                true
                            }
                        }

                        if (firstTtfaMs == null && result.ttfaMs > 0.0) {
                            firstTtfaMs = result.ttfaMs
                        }
                        totalSynthMs += result.totalMs

                        if (!cancelToken.get()) {
                            sonic.flushToPcm16 { bytes, byteCount ->
                                if (cancelToken.get()) return@flushToPcm16 false
                                encoder.writePcm16(bytes, byteCount)
                                speechSamples += byteCount / 2
                                true
                            }
                        }

                        if (!cancelToken.get() && sentence.prosody.pauseAfterMs > 0) {
                            val silence = TextSegmenter.buildSilencePcm16(sampleRate, sentence.prosody.pauseAfterMs)
                            if (silence.isNotEmpty()) {
                                encoder.writePcm16(silence, silence.size)
                                silenceSamples += silence.size / 2
                            }
                        }
                    }

                    if (cancelToken.get()) {
                        throw CancellationException("Eksport audio M4A został anulowany.")
                    }
                    encoder.finish()
                }

                AudioFileExporter.copyFileToStream(tempM4a, openOutputStream)

                val totalFrames = speechSamples + silenceSamples
                val speechMs = (speechSamples.toDouble() / sampleRate) * 1000.0
                val totalAudioMs = (totalFrames.toDouble() / sampleRate) * 1000.0
                val rtf = if (speechMs > 0.0) totalSynthMs / speechMs else 0.0
                val metrics = SynthesisMetrics(
                    ttfaMs = firstTtfaMs ?: 0.0,
                    totalMs = totalSynthMs,
                    audioDurationMs = totalAudioMs,
                    rtf = rtf,
                    sampleRate = sampleRate,
                )
                deferred.complete(metrics)
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
            } finally {
                runCatching { tempM4a.delete() }
                onSynthesisFinish()
            }
        }
        return deferred.await()
    }

    private fun synthesizeSentenceChunkOnFfiThread(
        tts: PhononTTS,
        ready: EngineLoadState.Ready,
        sentence: AnalyzedSentence,
        index: Int,
        total: Int,
        languageIso1: String,
        narratorVoice: String?,
        dialogueVoice: String?,
        baseSpeed: Float,
        basePitch: Float,
        autoProsodyEnabled: Boolean = true,
        expressionIntensityPercent: Int = EmotionTextAnalyzer.DEFAULT_EXPRESSION_INTENSITY_PERCENT,
        samplingTemperaturePercent: Int = SamplingTemperature.DEFAULT_PERCENT,
        dynamicTemperatureEnabled: Boolean = false,
        polishNormalizationEnabled: Boolean,
        customDictionary: Map<String, String>,
        skipFootnotesAndSeparators: Boolean = true,
        autoEnglishPronunciationEnabled: Boolean = true,
        cancelToken: AtomicBoolean,
        producerCancel: AtomicBoolean,
    ): AudioSegmentChunk? {
        if (cancelToken.get() || producerCancel.get()) return null

        val spokenText = if (polishNormalizationEnabled && languageIso1 == "pl") {
            PolishTextNormalizer.normalize(
                text = sentence.text,
                customDictionary = customDictionary,
                skipFootnotesAndSeparators = skipFootnotesAndSeparators,
                autoEnglishPronunciationEnabled = autoEnglishPronunciationEnabled,
            )
        } else if (skipFootnotesAndSeparators) {
            PolishTextNormalizer.stripFootnotesAndSeparators(sentence.text)
        } else {
            sentence.text
        }
        if (spokenText.isBlank()) return null

        val targetVoice = if (sentence.isDialogue && dialogueVoice != null) {
            dialogueVoice
        } else {
            narratorVoice
        }
        applyLanguageAndVoiceOnFfiThread(tts, ready.voices, languageIso1, targetVoice)
        applyTemperatureOnFfiThread(
            tts,
            SamplingTemperature.resolve(
                baseTemperaturePercent = samplingTemperaturePercent,
                dynamicEnabled = dynamicTemperatureEnabled,
                autoProsodyEnabled = autoProsodyEnabled,
                expressionIntensityPercent = expressionIntensityPercent,
                emotion = sentence.prosody.emotion,
                isDialogue = sentence.isDialogue,
                hasExclamation = '!' in sentence.text,
            ),
        )

        val sonic = SonicAudioProcessor(
            sampleRate = ready.sampleRate,
            speed = (baseSpeed * sentence.prosody.speed).coerceIn(0.25f, 4.0f),
            pitch = (basePitch * sentence.prosody.pitch).coerceIn(0.25f, 4.0f),
            volume = sentence.prosody.volume,
            emotion = sentence.prosody.emotion,
        )

        val baos = ByteArrayOutputStream(16384)
        var speechSamples = 0L
        val result = tts.speak(spokenText) { rawPcm ->
            if (cancelToken.get() || producerCancel.get()) return@speak false
            sonic.processFloatToPcm16(rawPcm) { bytes, byteCount ->
                if (cancelToken.get() || producerCancel.get()) return@processFloatToPcm16 false
                baos.write(bytes, 0, byteCount)
                speechSamples += byteCount / 2
                true
            }
        }

        if (cancelToken.get() || producerCancel.get()) return null

        sonic.flushToPcm16 { bytes, byteCount ->
            if (cancelToken.get() || producerCancel.get()) return@flushToPcm16 false
            baos.write(bytes, 0, byteCount)
            speechSamples += byteCount / 2
            true
        }

        if (cancelToken.get() || producerCancel.get()) return null

        val pauseBytes = if (sentence.prosody.pauseAfterMs > 0) {
            TextSegmenter.buildSilencePcm16(ready.sampleRate, sentence.prosody.pauseAfterMs)
                .takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val silenceSamples = (pauseBytes?.size ?: 0) / 2L
        val pcmBytes = baos.toByteArray()

        return AudioSegmentChunk(
            index = index,
            total = total,
            displayText = sentence.text,
            pcmBytes = pcmBytes,
            byteCount = pcmBytes.size,
            pauseBytes = pauseBytes,
            ttfaMs = result.ttfaMs,
            synthMs = result.totalMs,
            speechSamples = speechSamples,
            silenceSamples = silenceSamples,
        )
    }

    private fun createStreamingAudioTrack(sampleRate: Int): AudioTrack {
        val minBufferSize = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(sampleRate / 2)
        val streamBufferBytes = maxOf(minBufferSize * 2, sampleRate).let { size ->
            if (size % 2 == 0) size else size + 1
        }
        return AudioTrack.Builder()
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
    }

    private fun drainAudioTrack(
        audioTrack: AudioTrack,
        totalFramesWritten: Long,
        sampleRate: Int,
        cancelToken: AtomicBoolean,
        pauseToken: AtomicBoolean,
        jumpToken: AtomicInteger? = null,
    ) {
        if (!cancelToken.get() && totalFramesWritten > 0L) {
            var startWaitMs = SystemClock.elapsedRealtime()
            val headNow = audioTrack.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            val remainingMs = ((totalFramesWritten - headNow).coerceAtLeast(0L) * 1000L) / sampleRate
            val maxWaitMs = remainingMs.coerceIn(0L, 5000L) + 150L
            while (!cancelToken.get() && (jumpToken == null || jumpToken.get() < 0)) {
                if (pauseToken.get()) {
                    if (!waitIfPaused(audioTrack, cancelToken, pauseToken, jumpToken)) break
                    startWaitMs = SystemClock.elapsedRealtime()
                }
                if (jumpToken != null && jumpToken.get() >= 0) break
                val playedFrames = audioTrack.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                if (playedFrames >= totalFramesWritten) break
                if (SystemClock.elapsedRealtime() - startWaitMs >= maxWaitMs) break
                try {
                    Thread.sleep(20L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun releaseAudioTrack(track: AudioTrack?, cancelToken: AtomicBoolean) {
        if (activeAudioTrack === track) {
            activeAudioTrack = null
        }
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

    private fun cleanupPlaybackFlags(
        cancelToken: AtomicBoolean,
        pauseToken: AtomicBoolean,
        jumpToken: AtomicInteger? = null,
    ) {
        // Nowsze odtwarzanie przejęło już stan; spóźnione sprzątanie nie może go wyzerować.
        val owner = activeCancelFlag
        if (owner != null && owner !== cancelToken) return
        if (activeCancelFlag === cancelToken) {
            activeCancelFlag = null
        }
        if (activePauseFlag === pauseToken) {
            activePauseFlag = null
        }
        if (jumpToken != null && activeJumpFlag === jumpToken) {
            activeJumpFlag = null
        }
        activeAudioTrack = null
        activeProducerCancelFlag = null
        activeSegmentIndex = 0
        activeSegmentTotal = 0
        activeVolumeMultiplier = 1.0f
        _segmentProgress.value = PlaybackSegmentProgress()
        _isPaused.value = false
        _isPlaying.value = false
    }

    private fun waitIfPaused(
        track: AudioTrack?,
        cancelToken: AtomicBoolean,
        pauseToken: AtomicBoolean,
        jumpToken: AtomicInteger? = null,
    ): Boolean {
        if (cancelToken.get()) return false
        if (jumpToken != null && jumpToken.get() >= 0) return true
        if (!pauseToken.get()) return true
        var pausedTrack = false
        while (pauseToken.get() && !cancelToken.get() && (jumpToken == null || jumpToken.get() < 0)) {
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
        if (jumpToken != null && jumpToken.get() >= 0) return true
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
        jumpToken: AtomicInteger? = null,
    ): Boolean {
        val t = track ?: return false
        var offset = 0
        val chunkLimit = 2048
        while (offset < byteCount) {
            if (jumpToken != null && jumpToken.get() >= 0) {
                flushTrackForJump(t, pauseToken)
                return false
            }
            if (!waitIfPaused(t, cancelToken, pauseToken, jumpToken)) return false
            if (jumpToken != null && jumpToken.get() >= 0) {
                flushTrackForJump(t, pauseToken)
                return false
            }
            val len = minOf(chunkLimit, byteCount - offset)
            val written = t.write(bytes, offset, len, AudioTrack.WRITE_BLOCKING)
            if (written < 0) return false
            offset += written
        }
        return true
    }
}
