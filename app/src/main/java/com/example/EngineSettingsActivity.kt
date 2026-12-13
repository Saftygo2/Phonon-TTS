package com.example

import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.ui.PhononApp
import com.example.ui.PhononViewModel
import com.example.ui.theme.PhononTtsTheme

/**
 * Aktywność ustawień silnika otwierana z ustawień systemowych Androida
 * (Ułatwienia dostępu -> Zamiana tekstu na mowę -> ikona koła zębatego)
 * oraz przez akcję `INSTALL_TTS_DATA`.
 */
class EngineSettingsActivity : ComponentActivity() {
    private val viewModel: PhononViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initialTab = if (intent?.action == TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA) 1 else 2
        setContent {
            PhononTtsTheme {
                PhononApp(
                    viewModel = viewModel,
                    initialTab = initialTab,
                    isEmbeddedSettings = true,
                    onNavigateBack = { finish() },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshSystemStatus()
        viewModel.refreshInstalledModels()
    }
}
