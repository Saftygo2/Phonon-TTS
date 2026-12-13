package com.example

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import com.example.data.ModelRepository
import com.example.data.SettingsStore
import com.example.phonon.PhononEngineManager
import com.example.service.DataActivity
import com.example.service.PhononTtsService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read app name and default polish sample from context`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Phonon TTS", context.getString(R.string.app_name))
        val sample = context.getString(R.string.default_polish_sample)
        assertTrue(sample.contains("\n"))
        assertTrue(sample.contains("—"))
        val prefs = SettingsStore(context).getSnapshotBlocking()
        assertEquals(550, prefs.headingPauseMs)
        assertEquals(300, prefs.paragraphPauseMs)
        assertEquals(true, prefs.autoProsodyEnabled)
        assertEquals(100, prefs.expressionIntensityPercent)
        assertEquals(true, prefs.polishNormalizationEnabled)
        assertTrue(prefs.dialogueVoiceByModel.isEmpty())
    }

    @Test
    fun `parse voices jsonl and filter polish voices`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = ModelRepository(context)
        val raw = """
            {"name": "Zofia", "filename": "voices/pl_zofia.safetensors", "language": "pl", "description": "Ciepły głos"}
            {"name": "Zoey", "filename": "voices/en_zoey.safetensors", "language": "en"}
            {"name": "Marek", "filename": "voices/pl_marek.safetensors", "language": "pl"}
        """.trimIndent()
        val parsed = repo.parseVoicesJsonl(raw)
        assertEquals(3, parsed.size)
        val polish = parsed.filter { it.language == "pl" }
        assertEquals(listOf("Zofia", "Marek"), polish.map { it.name })
    }

    @Test
    fun `model metadata reads config sampleRate, lists default voice, and DataActivity reports pol`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = ModelRepository(context)
        val modelDir = repo.dirForModel("gradium/phonon-40m-pl").apply {
            deleteRecursively()
            mkdirs()
        }
        File(modelDir, "config.json").writeText("""{"mimi":{"sample_rate":24000},"languages":["pl"]}""")
        File(modelDir, "tokenizer.json").writeText("{}")
        File(modelDir, "model.q8.gguf").writeText("dummy")
        File(modelDir, "default-voice.safetensors").writeText("dummy")

        SettingsStore(context).setActiveModelId("gradium/phonon-40m-pl")

        assertTrue(PhononEngineManager.isModelComplete(modelDir))
        val meta = PhononEngineManager.readMetadata(modelDir)
        assertEquals(24000, meta.sampleRate)
        assertEquals(listOf("pl"), meta.languages)
        assertEquals(listOf("default"), PhononEngineManager.listLocalVoices(modelDir))

        val service = Robolectric.buildService(PhononTtsService::class.java).create().get()
        val method = PhononTtsService::class.java.getDeclaredMethod(
            "onIsLanguageAvailable",
            String::class.java,
            String::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        assertEquals(TextToSpeech.LANG_AVAILABLE, method.invoke(service, "pol", "POL", ""))
        assertEquals(TextToSpeech.LANG_NOT_SUPPORTED, method.invoke(service, "eng", "USA", ""))

        val activity = Robolectric.buildActivity(
            DataActivity::class.java,
            Intent(TextToSpeech.Engine.ACTION_CHECK_TTS_DATA),
        ).create().get()
        val shadow = shadowOf(activity)
        assertEquals(TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, shadow.resultCode)
        val available = shadow.resultIntent.getStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES)
        assertTrue(available != null && "pol" in available && "pol-POL" in available)

        assertTrue(modelDir.deleteRecursively())
    }
}
