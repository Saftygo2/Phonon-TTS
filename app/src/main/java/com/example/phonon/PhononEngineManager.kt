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

    private val _loadState = MutableStateFlow<EngineLoadState>(EngineLoadState.Idle)
    val loadState: StateFlow<EngineLoadState> = _loadState.asStateFlow()

    @Volatile
    private var activeCancelFlag: AtomicBoolean? = null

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
                if (loadedModelId == modelId && loadedModelDir == modelDir && loadedTts != null) {
                    val meta = loadedMetadata ?: readMetadata(modelDir)
                    val ready = EngineLoadState.Ready(
                        modelId = modelId,
                        modelDir = modelDir,
                        sampleRate = meta.sampleRate,
                        languages = meta.languages,
                        voices = loadedTts!!.voices,
                    )
                    _loadState.value = ready
                    result.complete(ready)
                    return@execute
                }

                loadedTts?.close()
                loadedTts = null
                loadedModelId = null
                loadedModelDir = null
                loadedMetadata = null

                if (!isModelComplete(modelDir)) {
                    val msg = "Model w folderze ${modelDir.name} jest niekompletny."
                    _loadState.value = EngineLoadState.Error(modelId, msg)
                    result.completeExceptionally(IllegalStateException(msg))
                    return@execute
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

                val ready = EngineLoadState.Ready(
                    modelId = modelId,
                    modelDir = modelDir,
                    sampleRate = meta.sampleRate,
                    languages = meta.languages,
                    voices = tts.voices,
                )
                _loadState.value = ready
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
            if (loadedModelId == modelId && loadedModelDir == modelDir && loadedTts != null) {
                val meta = loadedMetadata ?: readMetadata(modelDir)
                return@submit EngineLoadState.Ready(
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
            if (!isModelComplete(modelDir)) return@submit null

            _loadState.value = EngineLoadState.Loading(modelId)
            try {
                Os.setenv("RAYON_NUM_THREADS", "2", false)
                val meta = readMetadata(modelDir)
                val tts = PhononTTS(modelDir.absolutePath, meta.languages.firstOrNull() ?: "none")
                loadedTts = tts
                loadedModelId = modelId
                loadedModelDir = modelDir
                loadedMetadata = meta
                EngineLoadState.Ready(
                    modelId = modelId,
                    modelDir = modelDir,
                    sampleRate = meta.sampleRate,
                    languages = meta.languages,
                    voices = tts.voices,
                ).also { _loadState.value = it }
            } catch (t: Throwable) {
                Log.e(TAG, "ensureLoadedBlocking failed", t)
                _loadState.value = EngineLoadState.Error(modelId, t.message ?: t.toString())
                null
            }
        }
        return future.get()
    }

    suspend fun registerVoiceIfLoaded(modelId: String, voiceName: String, voiceFile: File) {
        val done = CompletableDeferred<Unit>()
        ffiExecutor.execute {
            try {
                if (loadedModelId == modelId && loadedTts != null && voiceFile.isFile) {
                    loadedTts!!.addVoice(voiceName, voiceFile.absolutePath)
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
                _loadState.value = EngineLoadState.Idle
            }
            done.complete(Unit)
        }
        done.await()
    }

    fun cancelActiveSynthesis() {
        activeCancelFlag?.set(true)
    }

    /**
     * Syntetyzuje strumieniowo na wątku FFI, przekazując przetworzone próbki PCM16
     * (po ewentualnym uwzględnieniu [speechRatePercent] i [pitchPercent]) do [onPcm16].
     */
    fun synthesizeBlocking(
        modelId: String,
        modelDir: File,
        languageIso1: String,
        voiceName: String?,
        text: String,
        speechRatePercent: Int,
        pitchPercent: Int,
        cancelToken: AtomicBoolean,
        onStart: (sampleRate: Int) -> Boolean,
        onPcm16: (ByteArray) -> Boolean,
    ): SynthesisMetrics {
        activeCancelFlag = cancelToken
        val future = ffiExecutor.submit<SynthesisMetrics> {
            val ready = if (loadedModelId == modelId && loadedModelDir == modelDir && loadedTts != null) {
                val meta = loadedMetadata ?: readMetadata(modelDir)
                EngineLoadState.Ready(modelId, modelDir, meta.sampleRate, meta.languages, loadedTts!!.voices)
            } else {
                loadedTts?.close()
                loadedTts = null
                Os.setenv("RAYON_NUM_THREADS", "2", false)
                val meta = readMetadata(modelDir)
                val tts = PhononTTS(modelDir.absolutePath, languageIso1)
                loadedTts = tts
                loadedModelId = modelId
                loadedModelDir = modelDir
                loadedMetadata = meta
                EngineLoadState.Ready(modelId, modelDir, meta.sampleRate, meta.languages, tts.voices)
            }

            val tts = loadedTts ?: throw IllegalStateException("Brak załadowanego modelu")
            _loadState.value = ready

            if (!onStart(ready.sampleRate)) {
                return@submit SynthesisMetrics(0.0, 0.0, 0.0, 0.0, ready.sampleRate)
            }

            if (text.isBlank()) {
                return@submit SynthesisMetrics(0.0, 0.0, 0.0, 0.0, ready.sampleRate)
            }

            tts.setLanguage(languageIso1)
            val resolvedVoice = when {
                !voiceName.isNullOrBlank() && voiceName in ready.voices -> voiceName
                "default" in ready.voices -> "default"
                else -> ready.voices.firstOrNull()
            }
            if (resolvedVoice != null) {
                tts.setVoice(resolvedVoice)
            }

            val dsp = AudioDsp(speechRatePercent, pitchPercent)
            var deliveredSamples = 0L
            val result = tts.speak(text) { rawPcm ->
                if (cancelToken.get()) return@speak false
                val processed = dsp.process(rawPcm)
                if (processed.isNotEmpty()) {
                    deliveredSamples += processed.size
                    val bytes = AudioDsp.floatToPcm16(processed)
                    if (!onPcm16(bytes)) return@speak false
                }
                !cancelToken.get()
            }

            if (!cancelToken.get()) {
                val tail = dsp.flush()
                if (tail.isNotEmpty()) {
                    deliveredSamples += tail.size
                    onPcm16(AudioDsp.floatToPcm16(tail))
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
     * Syntetyzuje i odtwarza tekst bezpośrednio przez [AudioTrack] na potrzeby podglądu w aplikacji.
     */
    suspend fun playPreview(
        modelId: String,
        modelDir: File,
        languageIso1: String,
        voiceName: String?,
        text: String,
        speechRatePercent: Int = 100,
        pitchPercent: Int = 100,
        cancelToken: AtomicBoolean,
    ): SynthesisMetrics {
        val deferred = CompletableDeferred<SynthesisMetrics>()
        var track: AudioTrack? = null
        ffiExecutor.execute {
            try {
                if (loadedModelId != modelId || loadedModelDir != modelDir || loadedTts == null) {
                    loadedTts?.close()
                    loadedTts = null
                    loadedModelId = null
                    loadedModelDir = null
                    loadedMetadata = null
                    if (!isModelComplete(modelDir)) {
                        throw IllegalStateException("Model jest niekompletny.")
                    }
                    _loadState.value = EngineLoadState.Loading(modelId)
                    Os.setenv("RAYON_NUM_THREADS", "2", false)
                    val meta = readMetadata(modelDir)
                    val tts = PhononTTS(modelDir.absolutePath, languageIso1)
                    loadedTts = tts
                    loadedModelId = modelId
                    loadedModelDir = modelDir
                    loadedMetadata = meta
                    _loadState.value = EngineLoadState.Ready(
                        modelId, modelDir, meta.sampleRate, meta.languages, tts.voices,
                    )
                }

                val tts = loadedTts!!
                val meta = loadedMetadata!!
                val sampleRate = meta.sampleRate

                tts.setLanguage(languageIso1)
                val availableVoices = tts.voices
                val resolvedVoice = when {
                    !voiceName.isNullOrBlank() && voiceName in availableVoices -> voiceName
                    "default" in availableVoices -> "default"
                    else -> availableVoices.firstOrNull()
                }
                if (resolvedVoice != null) {
                    tts.setVoice(resolvedVoice)
                }

                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(sampleRate / 5 * 2)

                track = AudioTrack.Builder()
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
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                track?.play()

                val dsp = AudioDsp(speechRatePercent, pitchPercent)
                var deliveredSamples = 0L
                val result = tts.speak(text) { rawPcm ->
                    if (cancelToken.get()) return@speak false
                    val processed = dsp.process(rawPcm)
                    if (processed.isNotEmpty()) {
                        deliveredSamples += processed.size
                        val bytes = AudioDsp.floatToPcm16(processed)
                        val written = track?.write(bytes, 0, bytes.size, AudioTrack.WRITE_BLOCKING) ?: -1
                        if (written < 0) return@speak false
                    }
                    !cancelToken.get()
                }

                if (!cancelToken.get()) {
                    val tail = dsp.flush()
                    if (tail.isNotEmpty()) {
                        deliveredSamples += tail.size
                        val bytes = AudioDsp.floatToPcm16(tail)
                        track?.write(bytes, 0, bytes.size, AudioTrack.WRITE_BLOCKING)
                    }
                }

                val audioMs = (deliveredSamples.toDouble() / sampleRate) * 1000.0
                val rtf = if (audioMs > 0.0) result.totalMs / audioMs else 0.0
                deferred.complete(
                    SynthesisMetrics(
                        ttfaMs = result.ttfaMs,
                        totalMs = result.totalMs,
                        audioDurationMs = audioMs,
                        rtf = rtf,
                        sampleRate = sampleRate,
                    ),
                )
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
            } finally {
                try {
                    track?.pause()
                    track?.flush()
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
}
