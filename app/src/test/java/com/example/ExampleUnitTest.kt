package com.example

import com.example.phonon.AudioDsp
import com.example.phonon.LanguageCatalog
import com.example.phonon.TextSegmenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
