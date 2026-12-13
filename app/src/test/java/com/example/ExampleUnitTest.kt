package com.example

import com.example.phonon.AudioDsp
import com.example.phonon.LanguageCatalog
import org.junit.Assert.assertEquals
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
}
