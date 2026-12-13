package com.example

import com.example.phonon.AudioDsp
import com.example.phonon.Emotion
import com.example.phonon.EmotionTextAnalyzer
import com.example.phonon.LanguageCatalog
import com.example.phonon.SonicAudioProcessor
import com.example.phonon.TextSegmenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class ExampleUnitTest {
    @Test
    fun iso639MappingCoversAll15PhononLanguages() {
        assertEquals(15, LanguageCatalog.SUPPORTED_CODES.size)
        assertEquals("pl", LanguageCatalog.toIso1("pol"))
        assertEquals("pl", LanguageCatalog.toIso1("pl-PL"))
        assertEquals("pl", LanguageCatalog.toIso1("pol_POL"))
        assertEquals("pol", LanguageCatalog.toIso3T("pl"))
        assertEquals("fr", LanguageCatalog.toIso1("fre"))
        assertEquals("de", LanguageCatalog.toIso1("ger"))
        assertEquals("deu", LanguageCatalog.toIso3T("de"))
        assertEquals("nl", LanguageCatalog.toIso1("dut"))
        assertEquals("ja", LanguageCatalog.toIso1("jpn"))
        assertNull(LanguageCatalog.toIso1("xyz"))
    }

    @Test
    fun audioDspBypassesAtDefault100Percent() {
        val dsp = AudioDsp(speechRatePercent = 100, pitchPercent = 100)
        val input = FloatArray(480) { i -> sin(i * 0.05).toFloat() }
        val output = dsp.process(input)
        assertEquals(input.size, output.size)
        assertTrue(dsp.flush().isEmpty())
    }

    @Test
    fun audioDspProducesCompressedOutputAtDoubleSpeechRate() {
        val dsp = AudioDsp(speechRatePercent = 200, pitchPercent = 100)
        val input = FloatArray(12000) { i -> sin(i * 0.05).toFloat() }
        val out1 = dsp.process(input)
        val out2 = dsp.flush()
        val total = out1.size + out2.size
        assertTrue("Expected roughly half samples for 2x speechRate, got $total", total in 4500..7500)
    }

    @Test
    fun sonicProcessorHandlesPitchVolumeClippingAndTimeScaleIndependently() {
        val sampleRate = 24000
        // 1 sekunda sygnału sinusoidalnego
        val input = ShortArray(sampleRate) { i -> (sin(i * 0.06) * 28000.0).toInt().toShort() }

        // Zmiana pitch bez zmiany tempa powinna zachować przybliżoną długość (tempo ~1.0)
        val pitchUp = SonicAudioProcessor.process(
            samples = input,
            sampleRate = sampleRate,
            speed = 1.0f,
            pitch = 1.15f,
            volume = 1.0f,
        )
        assertTrue(
            "Expected pitch-shifted output length near $sampleRate, got ${pitchUp.size}",
            pitchUp.size in 21000..27000,
        )

        // Wzmocnienie głośności zabezpieczone przed przesterowaniem (Short.MIN_VALUE..Short.MAX_VALUE)
        val boosted = SonicAudioProcessor.process(
            samples = shortArrayOf(30000, -30000, 1000),
            sampleRate = sampleRate,
            speed = 1.0f,
            pitch = 1.0f,
            volume = 1.5f,
        )
        assertEquals(Short.MAX_VALUE, boosted[0])
        assertEquals(Short.MIN_VALUE, boosted[1])
        assertEquals(1500.toShort(), boosted[2])

        // Wyciszenie dla szeptu (0.6x)
        val whispered = SonicAudioProcessor.process(
            samples = shortArrayOf(10000, -10000),
            sampleRate = sampleRate,
            speed = 1.0f,
            pitch = 1.0f,
            volume = 0.60f,
        )
        assertTrue(abs(whispered[0].toInt() - 6000) <= 1)
        assertTrue(abs(whispered[1].toInt() + 6000) <= 1)
    }

    @Test
    fun emotionTextAnalyzerHandlesPolishSampleTextHeadingsDialoguesAndEmotions() {
        val sample = "Rozdział pierwszy\n" +
            "Słońce powoli chowało się za horyzontem...\n" +
            "— Stój! Nie ruszaj się! — krzyknął strażnik.\n" +
            "— Spokojnie, to tylko ja... — szepnęła cicho."

        val analyzed = EmotionTextAnalyzer.analyze(
            rawText = sample,
            headingPauseMs = 550,
            paragraphPauseMs = 300,
            autoProsodyEnabled = true,
            expressionIntensityPercent = 100,
        )

        // Tytuł + narracja smutna + 2 zdania dialogu złości + 1 zdanie dialogu szeptu
        assertEquals(5, analyzed.size)

        // 1. Tytuł bez kropki -> dopisana kropka, pauza 550 ms
        assertEquals("Rozdział pierwszy.", analyzed[0].text)
        assertTrue(analyzed[0].isHeading)
        assertFalse(analyzed[0].isDialogue)
        assertEquals(Emotion.NEUTRAL, analyzed[0].prosody.emotion)
        assertEquals(550, analyzed[0].prosody.pauseAfterMs)

        // 2. Narracja z wielokropkiem -> SADNESS
        assertEquals("Słońce powoli chowało się za horyzontem...", analyzed[1].text)
        assertFalse(analyzed[1].isDialogue)
        assertEquals(Emotion.SADNESS, analyzed[1].prosody.emotion)
        assertEquals(0.88f, analyzed[1].prosody.speed, 0.001f)
        assertEquals(0.93f, analyzed[1].prosody.pitch, 0.001f)
        assertEquals(0.92f, analyzed[1].prosody.volume, 0.001f)
        assertEquals(600, analyzed[1].prosody.pauseAfterMs)

        // 3 & 4. Dialog złości (oba segmenty wewnątrz linii dialogowej są oznaczone jako dialog)
        assertEquals("— Stój!", analyzed[2].text)
        assertTrue(analyzed[2].isDialogue)
        assertEquals(Emotion.ANGER, analyzed[2].prosody.emotion)
        assertEquals(1.10f, analyzed[2].prosody.speed, 0.001f)
        assertEquals(1.15f, analyzed[2].prosody.volume, 0.001f)

        assertEquals("Nie ruszaj się! — krzyknął strażnik.", analyzed[3].text)
        assertTrue(analyzed[3].isDialogue)
        assertEquals(Emotion.ANGER, analyzed[3].prosody.emotion)

        // 5. Dialog szeptu z inquitem po wielokropku -> WHISPER, ostatni segment bez \n ma pauzę 0
        assertEquals("— Spokojnie, to tylko ja... — szepnęła cicho.", analyzed[4].text)
        assertTrue(analyzed[4].isDialogue)
        assertEquals(Emotion.WHISPER, analyzed[4].prosody.emotion)
        assertEquals(0.94f, analyzed[4].prosody.speed, 0.001f)
        assertEquals(0.97f, analyzed[4].prosody.pitch, 0.001f)
        assertEquals(0.60f, analyzed[4].prosody.volume, 0.001f)
        assertEquals(0, analyzed[4].prosody.pauseAfterMs)
    }

    @Test
    fun emotionTextAnalyzerPreservesPolishAbbreviationsAndHandlesTagsAndSsml() {
        val abbrText = "Spotkanie np. przy ul. Długiej u dr. Nowaka, tzn. w piątek w 2026 r. o godz. 18, omawiamy budżet itd. w sali głównej. Wspaniale, wygrałem!"
        val abbrSentences = EmotionTextAnalyzer.analyze(abbrText)
        assertEquals(2, abbrSentences.size)
        assertEquals(
            "Spotkanie np. przy ul. Długiej u dr. Nowaka, tzn. w piątek w 2026 r. o godz. 18, omawiamy budżet itd. w sali głównej.",
            abbrSentences[0].text,
        )
        assertEquals("Wspaniale, wygrałem!", abbrSentences[1].text)
        assertEquals(Emotion.JOY, abbrSentences[1].prosody.emotion)

        val taggedAndSsml = """
            <speak>
            [szept] To jest sekret.
            <prosody rate="90%" pitch="+5%" volume="-6dB">Czy to słyszysz?</prosody> <break time="750ms"/>
            [spokojnie] ALARM!
            </speak>
        """.trimIndent()
        val parsed = EmotionTextAnalyzer.analyze(taggedAndSsml)
        assertEquals(3, parsed.size)
        assertEquals("To jest sekret.", parsed[0].text)
        assertEquals(Emotion.WHISPER, parsed[0].prosody.emotion)

        assertEquals("Czy to słyszysz?", parsed[1].text)
        assertEquals(Emotion.QUESTION, parsed[1].prosody.emotion)
        assertEquals(750, parsed[1].prosody.pauseAfterMs)

        assertEquals("ALARM!", parsed[2].text)
        assertEquals(Emotion.NEUTRAL, parsed[2].prosody.emotion)
    }

    @Test
    fun emotionTextAnalyzerScalesWithExpressionIntensityAndToggle() {
        val text = "Nienawidzę tego! STOP!\n"
        val half = EmotionTextAnalyzer.analyze(text, expressionIntensityPercent = 50).first().prosody
        assertEquals(1.05f, half.speed, 0.001f)
        assertEquals(1.015f, half.pitch, 0.001f)
        assertEquals(1.075f, half.volume, 0.001f)

        val off = EmotionTextAnalyzer.analyze(text, autoProsodyEnabled = false).first().prosody
        assertEquals(Emotion.NEUTRAL, off.emotion)
        assertEquals(1.0f, off.speed, 0.001f)
        assertEquals(1.0f, off.pitch, 0.001f)
        assertEquals(1.0f, off.volume, 0.001f)
    }

    @Test
    fun textSegmenterDetectsHeadingsParagraphsAndTrailingNewline() {
        val segments = TextSegmenter.segment(
            rawText = "  Rozdział pierwszy  \r\n\r\n  Pierwsze zdanie.  \nPytanie?\nUwaga!\nDwukropek:\nŚrednik;\nWielokropek…",
            headingPauseMs = 550,
            paragraphPauseMs = 300,
        )
        assertEquals(7, segments.size)

        assertEquals("Rozdział pierwszy.", segments[0].text)
        assertTrue(segments[0].isHeading)
        assertEquals(550, segments[0].pauseAfterMs)

        assertEquals("Pierwsze zdanie.", segments[1].text)
        assertFalse(segments[1].isHeading)
        assertEquals(300, segments[1].pauseAfterMs)

        assertEquals("Pytanie?", segments[2].text)
        assertFalse(segments[2].isHeading)
        assertEquals(300, segments[2].pauseAfterMs)

        assertEquals("Uwaga!", segments[3].text)
        assertFalse(segments[3].isHeading)
        assertEquals(300, segments[3].pauseAfterMs)

        assertEquals("Dwukropek:", segments[4].text)
        assertFalse(segments[4].isHeading)
        assertEquals(300, segments[4].pauseAfterMs)

        assertEquals("Średnik;", segments[5].text)
        assertFalse(segments[5].isHeading)
        assertEquals(300, segments[5].pauseAfterMs)

        // Ostatni segment bez końcowego '\n' ma pauzę 0
        assertEquals("Wielokropek…", segments[6].text)
        assertFalse(segments[6].isHeading)
        assertEquals(0, segments[6].pauseAfterMs)
    }

    @Test
    fun textSegmenterKeepsPauseWhenInputEndsWithNewline() {
        val segments = TextSegmenter.segment(
            rawText = "Tytuł sekcji\n",
            headingPauseMs = 700,
            paragraphPauseMs = 250,
        )
        assertEquals(1, segments.size)
        assertEquals("Tytuł sekcji.", segments[0].text)
        assertTrue(segments[0].isHeading)
        assertEquals(700, segments[0].pauseAfterMs)

        assertTrue(TextSegmenter.segment("   \n\r\n  ").isEmpty())
    }

    @Test
    fun buildSilencePcm16ProducesEvenZeroByteArrays() {
        val silence550 = TextSegmenter.buildSilencePcm16(sampleRate = 24000, pauseMs = 550)
        assertEquals(26400, silence550.size)
        assertEquals(0, silence550.size % 2)
        assertTrue(silence550.all { it == 0.toByte() })

        val oddSampleRate = TextSegmenter.buildSilencePcm16(sampleRate = 22051, pauseMs = 250)
        assertEquals(0, oddSampleRate.size % 2)

        assertEquals(0, TextSegmenter.buildSilencePcm16(sampleRate = 24000, pauseMs = 0).size)
        assertEquals(0, TextSegmenter.buildSilencePcm16(sampleRate = 0, pauseMs = 300).size)
    }
}
