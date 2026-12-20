package com.example.ui

import android.app.Application
import android.net.Uri
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.data.CatalogVoiceEntry
import com.example.data.CustomPronunciationRule
import com.example.data.DownloadProgress
import com.example.data.InstalledModel
import com.example.data.ModelCatalog
import com.example.data.ModelRepository
import com.example.data.SettingsStore
import com.example.phonon.EmotionTextAnalyzer
import com.example.phonon.EngineLoadState
import com.example.phonon.LanguageCatalog
import com.example.phonon.PhononEngineManager
import com.example.phonon.SamplingTemperature
import com.example.phonon.SynthesisMetrics
import com.example.phonon.TextSegmenter
import com.example.service.PhononReaderService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

data class VoiceItemUi(
    val id: String,
    val displayLabel: String,
    val isDefault: Boolean,
)

data class PhononUiState(
    val isSystemDefaultTts: Boolean = false,
    val currentSystemEngine: String? = null,
    val installedModels: List<InstalledModel> = emptyList(),
    val activeModelId: String = ModelCatalog.DEFAULT_MODEL_ID,
    val activeVoiceId: String = "default",
    val activeLanguageIso1: String = "pl",
    val engineLoadState: EngineLoadState = EngineLoadState.Idle,
    val hfTokenInput: String = "",
    val hasSavedToken: Boolean = false,
    val downloadProgress: DownloadProgress? = null,
    val activeVoiceDownload: String? = null,
    val importingStatus: String? = null,
    val isCatalogLoading: Boolean = false,
    val catalogVoices: List<CatalogVoiceEntry> = emptyList(),
    val catalogError: String? = null,
    val testText: String = "",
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
    val customDictOriginalInput: String = "",
    val customDictPhoneticInput: String = "",
    val dialogueVoiceId: String? = null,
    val isSynthesizing: Boolean = false,
    val isPaused: Boolean = false,
    val isExportingAudio: Boolean = false,
    val previewingVoiceName: String? = null,
    val segmentCurrentIndex: Int = 0,
    val segmentTotalCount: Int = 0,
    val sleepTimerMinutes: Int? = null,
    val sleepTimerRemainingSeconds: Int? = null,
    val requestedTab: Int? = null,
    val lastMetrics: SynthesisMetrics? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val activeModel: InstalledModel?
        get() = installedModels.firstOrNull { it.id == activeModelId } ?: installedModels.firstOrNull()

    val availableVoicesForActiveModel: List<VoiceItemUi>
        get() {
            val model = activeModel ?: return emptyList()
            val voices = model.voices.ifEmpty {
                if (model.dir.resolve("default-voice.safetensors").isFile) listOf("default") else emptyList()
            }
            return voices.sortedWith(compareByDescending<String> { it == "default" }.thenBy { it.lowercase() })
                .map { name ->
                    if (name == "default") {
                        VoiceItemUi(id = "default", displayLabel = "Domyślny głos (default)", isDefault = true)
                    } else {
                        VoiceItemUi(id = name, displayLabel = name, isDefault = false)
                    }
                }
        }

    val filteredCatalogVoices: List<CatalogVoiceEntry>
        get() {
            val langs = activeModel?.languages?.toSet() ?: setOf(activeLanguageIso1)
            return catalogVoices.filter { entry ->
                val voiceLang = LanguageCatalog.toIso1(entry.language)
                voiceLang == null || voiceLang in langs
            }
        }
}

class PhononViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val settingsStore = SettingsStore(application)
    private val repository = ModelRepository(application)

    private val _uiState = MutableStateFlow(
        PhononUiState(
            testText = application.getString(R.string.default_polish_sample),
        ),
    )
    val uiState: StateFlow<PhononUiState> = _uiState.asStateFlow()

    private var activeCancelToken: AtomicBoolean? = null

    init {
        viewModelScope.launch {
            PhononEngineManager.loadState.collect { loadState ->
                _uiState.update { it.copy(engineLoadState = loadState) }
            }
        }
        viewModelScope.launch {
            PhononEngineManager.isPlaying.collect { playing ->
                _uiState.update { state ->
                    state.copy(
                        isSynthesizing = playing,
                        previewingVoiceName = if (playing) state.previewingVoiceName else null,
                    )
                }
            }
        }
        viewModelScope.launch {
            PhononEngineManager.isPaused.collect { paused ->
                _uiState.update { it.copy(isPaused = paused) }
            }
        }
        viewModelScope.launch {
            PhononEngineManager.lastMetrics.collect { metrics ->
                if (metrics != null) {
                    _uiState.update { it.copy(lastMetrics = metrics) }
                }
            }
        }
        viewModelScope.launch {
            PhononEngineManager.segmentProgress.collect { progress ->
                _uiState.update {
                    it.copy(
                        segmentCurrentIndex = progress.currentIndex,
                        segmentTotalCount = progress.totalCount,
                    )
                }
            }
        }
        viewModelScope.launch {
            PhononReaderService.sleepTimerMinutes.collect { mins ->
                _uiState.update { it.copy(sleepTimerMinutes = mins) }
            }
        }
        viewModelScope.launch {
            PhononReaderService.sleepTimerRemainingSeconds.collect { rem ->
                _uiState.update { it.copy(sleepTimerRemainingSeconds = rem) }
            }
        }
        viewModelScope.launch {
            PhononReaderService.errorFlow.collect { serviceError ->
                if (serviceError != null) {
                    _uiState.update { it.copy(errorMessage = serviceError) }
                    PhononReaderService.clearError()
                }
            }
        }
        viewModelScope.launch {
            settingsStore.preferences.collect { prefs ->
                val installed = withContext(Dispatchers.IO) { repository.listInstalledModels() }
                val resolvedModel = installed.firstOrNull { it.id == prefs.activeModelId }
                    ?: installed.firstOrNull()
                val effectiveModelId = resolvedModel?.id ?: prefs.activeModelId
                val preferredVoice = prefs.activeVoiceByModel[effectiveModelId] ?: "default"
                val voices = resolvedModel?.voices.orEmpty()
                val resolvedVoice = when {
                    preferredVoice in voices -> preferredVoice
                    "default" in voices -> "default"
                    voices.isNotEmpty() -> voices.first()
                    else -> "default"
                }
                val resolvedLang = resolvedModel?.languages?.let { langs ->
                    if (_uiState.value.activeLanguageIso1 in langs) {
                        _uiState.value.activeLanguageIso1
                    } else if ("pl" in langs) {
                        "pl"
                    } else {
                        langs.firstOrNull() ?: "pl"
                    }
                } ?: "pl"

                val cachedVoices = if (prefs.cachedVoicesJsonl.isNotBlank() && _uiState.value.catalogVoices.isEmpty()) {
                    repository.parseVoicesJsonl(prefs.cachedVoicesJsonl)
                } else {
                    _uiState.value.catalogVoices
                }

                val rawDialogueVoice = prefs.dialogueVoiceByModel[effectiveModelId]
                val resolvedDialogueVoice = rawDialogueVoice?.takeIf { it.isNotBlank() && it in voices }

                _uiState.update { state ->
                    state.copy(
                        installedModels = installed,
                        activeModelId = effectiveModelId,
                        activeVoiceId = resolvedVoice,
                        dialogueVoiceId = resolvedDialogueVoice,
                        activeLanguageIso1 = resolvedLang,
                        hfTokenInput = if (state.hfTokenInput.isBlank() && prefs.hfToken.isNotBlank()) prefs.hfToken else state.hfTokenInput,
                        hasSavedToken = prefs.hfToken.isNotBlank(),
                        testSpeechRate = prefs.testSpeechRate,
                        testPitch = prefs.testPitch,
                        headingPauseMs = prefs.headingPauseMs,
                        paragraphPauseMs = prefs.paragraphPauseMs,
                        autoProsodyEnabled = prefs.autoProsodyEnabled,
                        expressionIntensityPercent = prefs.expressionIntensityPercent,
                        samplingTemperaturePercent = prefs.samplingTemperaturePercent,
                        dynamicTemperatureEnabled = prefs.dynamicTemperatureEnabled,
                        polishNormalizationEnabled = prefs.polishNormalizationEnabled,
                        smartBatterySaverEnabled = prefs.smartBatterySaverEnabled,
                        lookaheadPrefetchEnabled = prefs.lookaheadPrefetchEnabled,
                        skipFootnotesAndSeparators = prefs.skipFootnotesAndSeparators,
                        autoEnglishPronunciationEnabled = prefs.autoEnglishPronunciationEnabled,
                        customDictionary = prefs.customDictionary,
                        catalogVoices = cachedVoices,
                    )
                }
                PhononEngineManager.setIdleAutoUnloadEnabled(prefs.smartBatterySaverEnabled)

                if (resolvedModel != null) {
                    runCatching { PhononEngineManager.ensureLoaded(resolvedModel.id, resolvedModel.dir) }
                }
            }
        }
        refreshSystemStatus()
    }

    fun refreshSystemStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            val secureDefault = runCatching {
                Settings.Secure.getString(app.contentResolver, "tts_default_synth")
            }.getOrNull()
            var ttsDefault: String? = secureDefault
            if (ttsDefault.isNullOrBlank()) {
                var probe: TextToSpeech? = null
                try {
                    val latch = java.util.concurrent.CountDownLatch(1)
                    probe = TextToSpeech(app) {
                        ttsDefault = probe?.defaultEngine
                        latch.countDown()
                    }
                    latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch (_: Throwable) {
                } finally {
                    runCatching { probe?.shutdown() }
                }
            }
            val isDefault = ttsDefault == app.packageName
            _uiState.update {
                it.copy(
                    isSystemDefaultTts = isDefault,
                    currentSystemEngine = ttsDefault,
                )
            }
        }
    }

    fun refreshInstalledModels() {
        viewModelScope.launch(Dispatchers.IO) {
            val installed = repository.listInstalledModels()
            _uiState.update { it.copy(installedModels = installed) }
            val active = installed.firstOrNull { it.id == _uiState.value.activeModelId } ?: installed.firstOrNull()
            if (active != null) {
                runCatching { PhononEngineManager.ensureLoaded(active.id, active.dir) }
            }
        }
    }

    fun selectModel(modelId: String) {
        viewModelScope.launch {
            settingsStore.setActiveModelId(modelId)
            val model = _uiState.value.installedModels.firstOrNull { it.id == modelId } ?: return@launch
            try {
                PhononEngineManager.ensureLoaded(model.id, model.dir)
                _uiState.update { it.copy(statusMessage = "Aktywowano model ${model.displayName}", errorMessage = null) }
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = "Błąd ładowania modelu: ${t.message}") }
            }
        }
    }

    fun selectVoice(voiceId: String) {
        viewModelScope.launch {
            val modelId = _uiState.value.activeModel?.id ?: _uiState.value.activeModelId
            settingsStore.setActiveVoice(modelId, voiceId)
            _uiState.update { it.copy(activeVoiceId = voiceId) }
        }
    }

    fun selectLanguage(iso1: String) {
        _uiState.update { state ->
            val currentDefaultSample = LanguageCatalog.sampleFor(state.activeLanguageIso1)
            val nextText = if (state.testText.isBlank() || state.testText == currentDefaultSample ||
                state.testText == app.getString(R.string.default_polish_sample)
            ) {
                if (iso1 == "pl") app.getString(R.string.default_polish_sample)
                else LanguageCatalog.sampleFor(iso1) ?: state.testText
            } else {
                state.testText
            }
            state.copy(activeLanguageIso1 = iso1, testText = nextText)
        }
    }

    fun updateTestText(value: String) {
        _uiState.update { it.copy(testText = value) }
    }

    fun updateSpeechRate(rate: Int) {
        _uiState.update { it.copy(testSpeechRate = rate) }
        viewModelScope.launch { settingsStore.setTestSpeechRate(rate) }
    }

    fun updatePitch(pitch: Int) {
        _uiState.update { it.copy(testPitch = pitch) }
        viewModelScope.launch { settingsStore.setTestPitch(pitch) }
    }

    fun updateHeadingPauseMs(pauseMs: Int) {
        val snapped = ((pauseMs + 25) / 50 * 50).coerceIn(0, 1500)
        _uiState.update { it.copy(headingPauseMs = snapped) }
        viewModelScope.launch { settingsStore.setHeadingPauseMs(snapped) }
    }

    fun updateParagraphPauseMs(pauseMs: Int) {
        val snapped = ((pauseMs + 25) / 50 * 50).coerceIn(0, 1000)
        _uiState.update { it.copy(paragraphPauseMs = snapped) }
        viewModelScope.launch { settingsStore.setParagraphPauseMs(snapped) }
    }

    fun updateAutoProsodyEnabled(enabled: Boolean) {
        _uiState.update { it.copy(autoProsodyEnabled = enabled) }
        viewModelScope.launch { settingsStore.setAutoProsodyEnabled(enabled) }
    }

    fun updateExpressionIntensityPercent(percent: Int) {
        val snapped = ((percent + 2) / 5 * 5).coerceIn(0, 150)
        _uiState.update { it.copy(expressionIntensityPercent = snapped) }
        viewModelScope.launch { settingsStore.setExpressionIntensityPercent(snapped) }
    }

    fun updateSamplingTemperaturePercent(percent: Int) {
        val snapped = SamplingTemperature.snapPercent(percent)
        _uiState.update { it.copy(samplingTemperaturePercent = snapped) }
        viewModelScope.launch { settingsStore.setSamplingTemperaturePercent(snapped) }
    }

    fun updateDynamicTemperatureEnabled(enabled: Boolean) {
        _uiState.update { it.copy(dynamicTemperatureEnabled = enabled) }
        viewModelScope.launch { settingsStore.setDynamicTemperatureEnabled(enabled) }
    }

    fun importVoiceFromUri(uri: Uri) {
        val model = _uiState.value.activeModel
        if (model == null) {
            _uiState.update { it.copy(errorMessage = "Najpierw zainstaluj i aktywuj model w zakładce „Modele”.") }
            return
        }
        viewModelScope.launch {
            try {
                val name = repository.importVoiceFile(model.id, uri)
                val updated = withContext(Dispatchers.IO) { repository.listInstalledModels() }
                settingsStore.setActiveVoice(model.id, name)
                _uiState.update {
                    it.copy(
                        installedModels = updated,
                        activeVoiceId = name,
                        statusMessage = "Zaimportowano głos „$name” do modelu ${model.displayName}.",
                        errorMessage = null,
                    )
                }
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = t.message ?: "Nie udało się zaimportować głosu.") }
            }
        }
    }

    fun updatePolishNormalizationEnabled(enabled: Boolean) {
        _uiState.update { it.copy(polishNormalizationEnabled = enabled) }
        viewModelScope.launch { settingsStore.setPolishNormalizationEnabled(enabled) }
    }

    fun updateSmartBatterySaverEnabled(enabled: Boolean) {
        _uiState.update { it.copy(smartBatterySaverEnabled = enabled) }
        PhononEngineManager.setIdleAutoUnloadEnabled(enabled)
        viewModelScope.launch { settingsStore.setSmartBatterySaverEnabled(enabled) }
    }

    fun updateLookaheadPrefetchEnabled(enabled: Boolean) {
        _uiState.update { it.copy(lookaheadPrefetchEnabled = enabled) }
        viewModelScope.launch { settingsStore.setLookaheadPrefetchEnabled(enabled) }
    }

    fun updateSkipFootnotesAndSeparators(enabled: Boolean) {
        _uiState.update { it.copy(skipFootnotesAndSeparators = enabled) }
        viewModelScope.launch { settingsStore.setSkipFootnotesAndSeparators(enabled) }
    }

    fun updateAutoEnglishPronunciationEnabled(enabled: Boolean) {
        _uiState.update { it.copy(autoEnglishPronunciationEnabled = enabled) }
        viewModelScope.launch { settingsStore.setAutoEnglishPronunciationEnabled(enabled) }
    }

    fun updateCustomDictOriginalInput(value: String) {
        _uiState.update { it.copy(customDictOriginalInput = value) }
    }

    fun updateCustomDictPhoneticInput(value: String) {
        _uiState.update { it.copy(customDictPhoneticInput = value) }
    }

    fun addCustomPronunciationRule() {
        val original = _uiState.value.customDictOriginalInput.trim()
        val phonetic = _uiState.value.customDictPhoneticInput.trim()
        if (original.isEmpty() || phonetic.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Wpisz zarówno tekst oryginalny, jak i wymowę fonetyczną.") }
            return
        }
        viewModelScope.launch {
            settingsStore.addCustomPronunciationRule(original, phonetic)
            _uiState.update {
                it.copy(
                    customDictOriginalInput = "",
                    customDictPhoneticInput = "",
                    statusMessage = "Dodano regułę wymowy: „$original” → „$phonetic”.",
                    errorMessage = null,
                )
            }
        }
    }

    fun removeCustomPronunciationRule(original: String) {
        viewModelScope.launch {
            settingsStore.removeCustomPronunciationRule(original)
            _uiState.update {
                it.copy(statusMessage = "Usunięto regułę dla „$original”.", errorMessage = null)
            }
        }
    }

    fun selectDialogueVoice(voiceId: String?) {
        viewModelScope.launch {
            val modelId = _uiState.value.activeModel?.id ?: _uiState.value.activeModelId
            settingsStore.setDialogueVoice(modelId, voiceId)
            _uiState.update { it.copy(dialogueVoiceId = voiceId?.takeIf { v -> v.isNotBlank() }) }
        }
    }

    fun updateTokenInput(value: String) {
        _uiState.update { it.copy(hfTokenInput = value) }
    }

    fun saveHfToken() {
        val token = _uiState.value.hfTokenInput.trim()
        viewModelScope.launch {
            settingsStore.saveHfToken(token)
            _uiState.update {
                it.copy(
                    hasSavedToken = token.isNotEmpty(),
                    statusMessage = if (token.isNotEmpty()) {
                        "Token Hugging Face zapisany bezpiecznie w Android KeyStore."
                    } else {
                        "Usunięto token Hugging Face."
                    },
                    errorMessage = null,
                )
            }
        }
    }

    fun clearHfToken() {
        viewModelScope.launch {
            settingsStore.saveHfToken("")
            _uiState.update {
                it.copy(
                    hfTokenInput = "",
                    hasSavedToken = false,
                    statusMessage = "Token Hugging Face został wyczyszczony.",
                )
            }
        }
    }

    fun consumeRequestedTab() {
        _uiState.update { it.copy(requestedTab = null) }
    }

    fun handleSharedText(sharedText: String) {
        val clean = sharedText.trim()
        if (clean.isEmpty()) return
        _uiState.update {
            it.copy(
                testText = clean,
                requestedTab = 0,
                errorMessage = null,
                statusMessage = "Odebrano tekst do odsłuchania w tle.",
            )
        }
        activeCancelToken?.set(true)
        val state = _uiState.value
        PhononReaderService.startReading(
            context = app,
            text = clean,
            modelId = state.activeModel?.id,
            languageIso1 = state.activeLanguageIso1,
            voiceName = state.activeVoiceId,
        )
    }

    fun exportBackupToUri(uri: Uri) {
        viewModelScope.launch {
            try {
                val json = withContext(Dispatchers.IO) {
                    settingsStore.exportBackupJson()
                }
                withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: throw IllegalStateException("Nie można otworzyć pliku do zapisu.")
                }
                val msg = "Wyeksportowano kopię zapasową ustawień i słownika."
                Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()
                _uiState.update { it.copy(statusMessage = msg, errorMessage = null) }
            } catch (t: Throwable) {
                val err = "Błąd eksportu kopii zapasowej: ${t.message ?: t}"
                Toast.makeText(app, err, Toast.LENGTH_LONG).show()
                _uiState.update { it.copy(errorMessage = err) }
            }
        }
    }

    fun importBackupFromUri(uri: Uri) {
        viewModelScope.launch {
            try {
                val rawJson = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        input.bufferedReader(Charsets.UTF_8).readText()
                    } ?: throw IllegalStateException("Nie można otworzyć wybranego pliku.")
                }
                val importedCount = withContext(Dispatchers.IO) {
                    settingsStore.importBackupJson(rawJson)
                }
                val msg = "Zaimportowano ustawienia oraz $importedCount reguł słownika."
                Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
                _uiState.update { it.copy(statusMessage = msg, errorMessage = null) }
            } catch (t: Throwable) {
                val err = "Błąd importu kopii: ${t.message ?: "nieprawidłowy plik JSON"}"
                Toast.makeText(app, err, Toast.LENGTH_LONG).show()
                _uiState.update { it.copy(errorMessage = err) }
            }
        }
    }

    fun exportTestAudioToM4a(uri: Uri) {
        val state = _uiState.value
        val model = state.activeModel
        if (model == null) {
            _uiState.update {
                it.copy(errorMessage = "Najpierw pobierz lub zaimportuj model w zakładce „Modele”.")
            }
            return
        }
        if (state.testText.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Wpisz tekst do zapisania jako plik audio (.m4a).") }
            return
        }
        if (state.isExportingAudio) return

        val cancelToken = AtomicBoolean(false)
        viewModelScope.launch {
            _uiState.update {
                it.copy(isExportingAudio = true, errorMessage = null, statusMessage = "Kodowanie pliku audio (.m4a)…")
            }
            try {
                val metrics = withContext(Dispatchers.IO) {
                    PhononEngineManager.exportToM4aStream(
                        modelId = model.id,
                        modelDir = model.dir,
                        languageIso1 = state.activeLanguageIso1,
                        voiceName = state.activeVoiceId,
                        dialogueVoiceName = state.dialogueVoiceId,
                        text = state.testText,
                        speechRatePercent = state.testSpeechRate,
                        pitchPercent = state.testPitch,
                        headingPauseMs = state.headingPauseMs,
                        paragraphPauseMs = state.paragraphPauseMs,
                        autoProsodyEnabled = state.autoProsodyEnabled,
                        expressionIntensityPercent = state.expressionIntensityPercent,
                        samplingTemperaturePercent = state.samplingTemperaturePercent,
                        dynamicTemperatureEnabled = state.dynamicTemperatureEnabled,
                        polishNormalizationEnabled = state.polishNormalizationEnabled,
                        customDictionary = state.customDictionary.associate { it.original to it.phonetic },
                        batchNeutralSentences = state.smartBatterySaverEnabled,
                        skipFootnotesAndSeparators = state.skipFootnotesAndSeparators,
                        autoEnglishPronunciationEnabled = state.autoEnglishPronunciationEnabled,
                        cacheDir = app.cacheDir,
                        cancelToken = cancelToken,
                        openOutputStream = {
                            app.contentResolver.openOutputStream(uri, "wt")
                                ?: throw IllegalStateException("Nie można otworzyć pliku audio (.m4a) do zapisu.")
                        },
                    )
                }
                val sec = String.format(java.util.Locale.US, "%.1f", metrics.audioDurationMs / 1000.0)
                val msg = "Zapisano plik audio .m4a ($sec s, AAC 96 kbps)."
                Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
                _uiState.update {
                    it.copy(
                        isExportingAudio = false,
                        lastMetrics = metrics,
                        statusMessage = msg,
                        errorMessage = null,
                    )
                }
            } catch (t: Throwable) {
                val err = "Błąd eksportu audio (.m4a): ${t.message ?: t}"
                Toast.makeText(app, err, Toast.LENGTH_LONG).show()
                _uiState.update { it.copy(isExportingAudio = false, errorMessage = err) }
            }
        }
    }

    fun playTest() {
        val state = _uiState.value
        val model = state.activeModel
        if (model == null) {
            _uiState.update {
                it.copy(errorMessage = "Najpierw pobierz lub zaimportuj model w zakładce „Modele”.")
            }
            return
        }
        if (state.testText.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Wpisz tekst do syntezy.") }
            return
        }
        activeCancelToken?.set(true)
        _uiState.update { it.copy(errorMessage = null, previewingVoiceName = null) }
        PhononReaderService.startReading(
            context = app,
            text = state.testText,
            modelId = model.id,
            languageIso1 = state.activeLanguageIso1,
            voiceName = state.activeVoiceId,
        )
    }

    fun previewVoice(voiceId: String) {
        val state = _uiState.value
        val model = state.activeModel ?: return
        PhononReaderService.stopReading(app)
        val lang = state.activeLanguageIso1.takeIf { it in model.languages }
            ?: model.languages.firstOrNull()
            ?: "pl"
        val sample = if (lang == "pl") {
            "Cześć! To jest szybki podgląd głosu $voiceId w silniku Phonon TTS."
        } else {
            LanguageCatalog.sampleFor(lang) ?: "Hello from Phonon voice $voiceId."
        }
        synthesizePreviewInternal(
            model = model,
            language = lang,
            voiceName = voiceId,
            text = sample,
            speechRate = state.testSpeechRate,
            pitch = state.testPitch,
            previewVoiceTag = voiceId,
        )
    }

    private fun synthesizePreviewInternal(
        model: InstalledModel,
        language: String,
        voiceName: String,
        text: String,
        speechRate: Int,
        pitch: Int,
        previewVoiceTag: String?,
    ) {
        activeCancelToken?.set(true)
        val token = AtomicBoolean(false)
        activeCancelToken = token

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSynthesizing = true,
                    previewingVoiceName = previewVoiceTag,
                    errorMessage = null,
                )
            }
            try {
                val stateSnapshot = _uiState.value
                val metrics = PhononEngineManager.playPreview(
                    modelId = model.id,
                    modelDir = model.dir,
                    languageIso1 = language,
                    voiceName = voiceName,
                    dialogueVoiceName = if (previewVoiceTag == null) stateSnapshot.dialogueVoiceId else null,
                    text = text,
                    speechRatePercent = speechRate,
                    pitchPercent = pitch,
                    headingPauseMs = stateSnapshot.headingPauseMs,
                    paragraphPauseMs = stateSnapshot.paragraphPauseMs,
                    autoProsodyEnabled = if (previewVoiceTag == null) stateSnapshot.autoProsodyEnabled else false,
                    expressionIntensityPercent = stateSnapshot.expressionIntensityPercent,
                    samplingTemperaturePercent = stateSnapshot.samplingTemperaturePercent,
                    dynamicTemperatureEnabled = if (previewVoiceTag == null) stateSnapshot.dynamicTemperatureEnabled else false,
                    polishNormalizationEnabled = stateSnapshot.polishNormalizationEnabled,
                    customDictionary = stateSnapshot.customDictionary.associate { it.original to it.phonetic },
                    batchNeutralSentences = stateSnapshot.smartBatterySaverEnabled,
                    lookaheadPrefetchEnabled = stateSnapshot.lookaheadPrefetchEnabled,
                    skipFootnotesAndSeparators = stateSnapshot.skipFootnotesAndSeparators,
                    autoEnglishPronunciationEnabled = stateSnapshot.autoEnglishPronunciationEnabled,
                    cancelToken = token,
                )
                _uiState.update { it.copy(lastMetrics = metrics) }
            } catch (t: Throwable) {
                if (!token.get()) {
                    _uiState.update { it.copy(errorMessage = "Błąd syntezy: ${t.message ?: t}") }
                }
            } finally {
                _uiState.update { it.copy(isSynthesizing = false, previewingVoiceName = null) }
            }
        }
    }

    fun togglePausePlayback() {
        PhononReaderService.togglePause(app)
    }

    fun skipToNextSegment() {
        PhononReaderService.skipNext(app)
    }

    fun skipToPreviousSegment() {
        PhononReaderService.skipPrevious(app)
    }

    fun setSleepTimer(minutes: Int?) {
        PhononReaderService.setSleepTimer(app, minutes)
    }

    fun stopPlayback() {
        activeCancelToken?.set(true)
        PhononReaderService.stopReading(app)
        PhononEngineManager.cancelActiveSynthesis()
        _uiState.update { it.copy(isSynthesizing = false, isPaused = false, previewingVoiceName = null) }
    }

    fun downloadModel(modelId: String) {
        if (_uiState.value.downloadProgress != null) return
        viewModelScope.launch {
            val token = settingsStore.getSnapshot().hfToken
            _uiState.update { it.copy(errorMessage = null, statusMessage = null) }
            try {
                val installed = repository.downloadModelFromHuggingFace(modelId, token) { progress ->
                    _uiState.update { it.copy(downloadProgress = progress) }
                }
                settingsStore.setActiveModelId(installed.id)
                refreshInstalledModels()
                PhononEngineManager.ensureLoaded(installed.id, installed.dir)
                _uiState.update {
                    it.copy(
                        downloadProgress = null,
                        activeModelId = installed.id,
                        statusMessage = "Pobrano i załadowano model ${installed.displayName}.",
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        downloadProgress = null,
                        errorMessage = t.message ?: "Błąd pobierania modelu $modelId.",
                    )
                }
            }
        }
    }

    fun deleteModel(modelId: String) {
        viewModelScope.launch {
            repository.deleteModel(modelId)
            val remaining = withContext(Dispatchers.IO) { repository.listInstalledModels() }
            val nextId = remaining.firstOrNull()?.id ?: ModelCatalog.DEFAULT_MODEL_ID
            if (_uiState.value.activeModelId == modelId) {
                settingsStore.setActiveModelId(nextId)
            }
            _uiState.update {
                it.copy(
                    installedModels = remaining,
                    activeModelId = if (it.activeModelId == modelId) nextId else it.activeModelId,
                    statusMessage = "Usunięto model $modelId.",
                )
            }
        }
    }

    fun importLocalFolder(treeUri: Uri) {
        if (_uiState.value.importingStatus != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(importingStatus = "Skanowanie folderu...", errorMessage = null) }
            try {
                val imported = repository.importFromTreeUri(treeUri) { fileName ->
                    _uiState.update { it.copy(importingStatus = "Kopiowanie: $fileName") }
                }
                settingsStore.setActiveModelId(imported.id)
                refreshInstalledModels()
                PhononEngineManager.ensureLoaded(imported.id, imported.dir)
                _uiState.update {
                    it.copy(
                        importingStatus = null,
                        activeModelId = imported.id,
                        statusMessage = "Zaimportowano model lokalny: ${imported.displayName}.",
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        importingStatus = null,
                        errorMessage = "Import nie powiódł się: ${t.message}",
                    )
                }
            }
        }
    }

    fun refreshVoiceCatalog() {
        viewModelScope.launch {
            _uiState.update { it.copy(isCatalogLoading = true, catalogError = null) }
            try {
                val token = settingsStore.getSnapshot().hfToken
                val (raw, entries) = repository.fetchVoiceCatalog(token)
                settingsStore.saveCachedVoicesJsonl(raw)
                _uiState.update {
                    it.copy(
                        isCatalogLoading = false,
                        catalogVoices = entries,
                        catalogError = null,
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isCatalogLoading = false,
                        catalogError = t.message ?: "Nie udało się pobrać katalogu głosów.",
                    )
                }
            }
        }
    }

    fun downloadCatalogVoice(entry: CatalogVoiceEntry) {
        val model = _uiState.value.activeModel
        if (model == null) {
            _uiState.update {
                it.copy(errorMessage = "Najpierw zainstaluj i aktywuj model w zakładce „Modele”.")
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(activeVoiceDownload = entry.name, errorMessage = null) }
            try {
                val token = settingsStore.getSnapshot().hfToken
                repository.downloadVoiceToModel(model.id, entry, token) { _ -> }
                val updated = withContext(Dispatchers.IO) { repository.listInstalledModels() }
                val safeVoiceName = entry.name.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim()
                settingsStore.setActiveVoice(model.id, safeVoiceName)
                _uiState.update {
                    it.copy(
                        installedModels = updated,
                        activeVoiceId = safeVoiceName,
                        activeVoiceDownload = null,
                        statusMessage = "Pobrano głos „${entry.name}” do modelu ${model.displayName}.",
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        activeVoiceDownload = null,
                        errorMessage = t.message ?: "Nie udało się pobrać głosu ${entry.name}.",
                    )
                }
            }
        }
    }

    fun deleteLocalVoice(voiceName: String) {
        val model = _uiState.value.activeModel ?: return
        viewModelScope.launch {
            if (repository.deleteLocalVoice(model.id, voiceName)) {
                val updated = withContext(Dispatchers.IO) { repository.listInstalledModels() }
                if (_uiState.value.activeVoiceId == voiceName) {
                    settingsStore.setActiveVoice(model.id, "default")
                }
                if (_uiState.value.dialogueVoiceId == voiceName) {
                    settingsStore.setDialogueVoice(model.id, null)
                }
                _uiState.update {
                    it.copy(
                        installedModels = updated,
                        activeVoiceId = if (it.activeVoiceId == voiceName) "default" else it.activeVoiceId,
                        dialogueVoiceId = if (it.dialogueVoiceId == voiceName) null else it.dialogueVoiceId,
                        statusMessage = "Usunięto głos $voiceName.",
                    )
                }
            }
        }
    }

    fun dismissMessages() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }
}
