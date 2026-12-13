package com.example.service

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import com.example.data.ModelRepository
import com.example.data.SettingsStore
import com.example.phonon.LanguageCatalog

/**
 * Obsługuje systemowe zapytania Android TTS o zainstalowane języki (`ACTION_CHECK_TTS_DATA`)
 * oraz przykładowy tekst do odtworzenia w ustawieniach (`ACTION_GET_SAMPLE_TEXT`).
 */
class DataActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settingsStore = SettingsStore(applicationContext)
        val repo = ModelRepository(applicationContext)
        val active = repo.resolveInstalledModel(settingsStore.getSnapshotBlocking().activeModelId)

        when (intent?.action) {
            TextToSpeech.Engine.ACTION_CHECK_TTS_DATA -> {
                val installedLangs = active?.languages.orEmpty()
                val unavailableLangs = LanguageCatalog.SUPPORTED_CODES - installedLangs.toSet()
                val result = Intent()
                    .putStringArrayListExtra(
                        TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES,
                        LanguageCatalog.iso3ListForSettings(installedLangs),
                    )
                    .putStringArrayListExtra(
                        TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES,
                        LanguageCatalog.iso3ListForSettings(unavailableLangs),
                    )
                val status = if (installedLangs.isEmpty()) {
                    TextToSpeech.Engine.CHECK_VOICE_DATA_FAIL
                } else {
                    TextToSpeech.Engine.CHECK_VOICE_DATA_PASS
                }
                setResult(status, result)
            }

            TextToSpeech.Engine.ACTION_GET_SAMPLE_TEXT -> {
                val requestedLang = intent?.getStringExtra("language")
                val sample = LanguageCatalog.sampleFor(requestedLang)
                if (sample == null) {
                    setResult(TextToSpeech.LANG_NOT_SUPPORTED)
                } else {
                    setResult(
                        TextToSpeech.LANG_AVAILABLE,
                        Intent().putExtra(TextToSpeech.Engine.EXTRA_SAMPLE_TEXT, sample),
                    )
                }
            }
        }
        finish()
    }
}
