package com.example

import com.example.data.CustomPronunciationRule
import com.example.data.PhononBackupData
import com.example.phonon.AcronymNormalizer
import com.example.phonon.AudioDsp
import com.example.phonon.AudioFileExporter
import com.example.phonon.Emotion
import com.example.phonon.EmotionTextAnalyzer
import com.example.phonon.EnglishHeuristicTranscriber
import com.example.phonon.LanguageCatalog
import com.example.phonon.PlaybackSegmentProgress
import com.example.phonon.PolishTextNormalizer
import com.example.phonon.SharedTextHelper
import com.example.phonon.SonicAudioProcessor
import com.example.phonon.TextSegmenter
import com.example.service.PhononReaderService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
    fun sonicProcessorHandlesVolumeClippingTimeScaleFadeAndNeutralBypass() {
        val sampleRate = 24000
        // 1 sekunda sygnału sinusoidalnego
        val input = ShortArray(sampleRate) { i -> (sin(i * 0.06) * 28000.0).toInt().toShort() }

        // Profil NEUTRAL (speed = 1.0, volume = 1.0) całkowicie omija WSOLA i zwraca niezmienione próbki
        val neutral = SonicAudioProcessor.process(
            samples = input,
            sampleRate = sampleRate,
            speed = 1.0f,
            pitch = 1.15f,
            volume = 1.0f,
        )
        assertEquals(input.size, neutral.size)
        assertEquals(input[0], neutral[0])
        assertEquals(input[1234], neutral[1234])
        assertEquals(input[input.lastIndex], neutral[neutral.lastIndex])

        // Wzmocnienie + przyspieszenie z 5 ms fade-in / fade-out (120 próbek przy 24 kHz) oraz pełnym flush końcówki
        val stretched = SonicAudioProcessor.process(
            samples = input,
            sampleRate = sampleRate,
            speed = 1.08f,
            pitch = 1.0f,
            volume = 1.12f,
        )
        val expectedApprox = (sampleRate / 1.08f).toInt()
        assertTrue(
            "Expected WSOLA output near $expectedApprox without truncating tail, got ${stretched.size}",
            stretched.size in (expectedApprox - 1000)..(expectedApprox + 1200),
        )
        assertEquals(0.toShort(), stretched[0])
        assertEquals(0.toShort(), stretched[stretched.lastIndex])

        // Weryfikacja trybu strumieniowego processFloatToPcm16 + flushToPcm16 (brak ucinania końcówki)
        val streamProc = SonicAudioProcessor(sampleRate = sampleRate, speed = 0.90f, pitch = 1.0f, volume = 0.92f)
        val floatChunk = FloatArray(4800) { i -> sin(i * 0.06).toFloat() * 0.8f }
        var streamBytes = 0
        streamProc.processFloatToPcm16(floatChunk) { _, byteCount ->
            streamBytes += byteCount
            true
        }
        streamProc.flushToPcm16 { _, byteCount ->
            streamBytes += byteCount
            true
        }
        val streamSamples = streamBytes / 2
        val expectedSlowSamples = (4800 / 0.90f).toInt()
        assertTrue(
            "Expected streamed WSOLA output near $expectedSlowSamples, got $streamSamples",
            streamSamples in (expectedSlowSamples - 800)..(expectedSlowSamples + 1000),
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

        // Wyciszenie dla szeptu (0.7x)
        val whispered = SonicAudioProcessor.process(
            samples = shortArrayOf(10000, -10000),
            sampleRate = sampleRate,
            speed = 1.0f,
            pitch = 1.0f,
            volume = 0.70f,
        )
        assertTrue(abs(whispered[0].toInt() - 7000) <= 1)
        assertTrue(abs(whispered[1].toInt() + 7000) <= 1)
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

        // Tytuł + narracja smutna + 1 spójna linia dialogu złości + 1 spójna linia dialogu szeptu
        assertEquals(4, analyzed.size)

        // 1. Tytuł bez kropki -> dopisana kropka, pauza 550 ms
        assertEquals("Rozdział pierwszy.", analyzed[0].text)
        assertTrue(analyzed[0].isHeading)
        assertFalse(analyzed[0].isDialogue)
        assertEquals(Emotion.NEUTRAL, analyzed[0].prosody.emotion)
        assertEquals(1.00f, analyzed[0].prosody.pitch, 0.001f)
        assertEquals(550, analyzed[0].prosody.pauseAfterMs)

        // 2. Narracja z wielokropkiem -> SADNESS (pauza międzyakapitowa 300 ms, pitch 1.0)
        assertEquals("Słońce powoli chowało się za horyzontem...", analyzed[1].text)
        assertFalse(analyzed[1].isDialogue)
        assertEquals(Emotion.SADNESS, analyzed[1].prosody.emotion)
        assertEquals(0.90f, analyzed[1].prosody.speed, 0.001f)
        assertEquals(1.00f, analyzed[1].prosody.pitch, 0.001f)
        assertEquals(0.92f, analyzed[1].prosody.volume, 0.001f)
        assertEquals(300, analyzed[1].prosody.pauseAfterMs)

        // 3. Cała linia dialogowa z myślnikiem i inquitem jako jeden spójny segment (pauza 300 ms)
        assertEquals("— Stój! Nie ruszaj się! — krzyknął strażnik.", analyzed[2].text)
        assertTrue(analyzed[2].isDialogue)
        assertEquals(Emotion.ANGER, analyzed[2].prosody.emotion)
        assertEquals(1.08f, analyzed[2].prosody.speed, 0.001f)
        assertEquals(1.00f, analyzed[2].prosody.pitch, 0.001f)
        assertEquals(1.12f, analyzed[2].prosody.volume, 0.001f)
        assertEquals(300, analyzed[2].prosody.pauseAfterMs)

        // 4. Dialog szeptu -> WHISPER (volume 0.70, pitch 1.0), ostatni segment bez \n ma pauzę 0
        assertEquals("— Spokojnie, to tylko ja... — szepnęła cicho.", analyzed[3].text)
        assertTrue(analyzed[3].isDialogue)
        assertEquals(Emotion.WHISPER, analyzed[3].prosody.emotion)
        assertEquals(0.94f, analyzed[3].prosody.speed, 0.001f)
        assertEquals(1.00f, analyzed[3].prosody.pitch, 0.001f)
        assertEquals(0.70f, analyzed[3].prosody.volume, 0.001f)
        assertEquals(0, analyzed[3].prosody.pauseAfterMs)
    }

    @Test
    fun emotionTextAnalyzerMergesShortSegmentsAndZeroesIntraParagraphPauses() {
        val mergedParagraph = "O nie! Wszyscy popatrzyli w kierunku ciężkiej bramy w zupełnej ciszy.\n" +
            "Pierwsze długie zdanie opisujące spokojny poranek nad szerokim jeziorem. Drugie równie długie zdanie zamykające ten sam akapit spokojną myślą.\n" +
            "Ostatni akapit."

        val analyzed = EmotionTextAnalyzer.analyze(
            rawText = mergedParagraph,
            headingPauseMs = 550,
            paragraphPauseMs = 300,
            batchNeutralSentences = false,
        )

        // Akapit 1: "O nie!" (< 40 znaków) połączone z kolejnym zdaniem z zachowaniem wyższego priorytetu ANGER
        assertEquals(4, analyzed.size)
        assertEquals("O nie! Wszyscy popatrzyli w kierunku ciężkiej bramy w zupełnej ciszy.", analyzed[0].text)
        assertEquals(Emotion.ANGER, analyzed[0].prosody.emotion)
        assertEquals(300, analyzed[0].prosody.pauseAfterMs)

        // Akapit 2: dwa długie zdania bez zbędnej pauzy PCM między nimi (pauseAfterMs == 0)
        assertEquals("Pierwsze długie zdanie opisujące spokojny poranek nad szerokim jeziorem.", analyzed[1].text)
        assertEquals(0, analyzed[1].prosody.pauseAfterMs)
        assertEquals("Drugie równie długie zdanie zamykające ten sam akapit spokojną myślą.", analyzed[2].text)
        assertEquals(300, analyzed[2].prosody.pauseAfterMs)

        assertEquals("Ostatni akapit.", analyzed[3].text)
        assertEquals(0, analyzed[3].prosody.pauseAfterMs)
    }

    @Test
    fun emotionTextAnalyzerPreservesPolishAbbreviationsAndHandlesTagsAndSsml() {
        val abbrText = "Spotkanie np. przy ul. Długiej u dr. Nowaka, tzn. w piątek w 2026 r. o godz. 18, omawiamy budżet itd. w sali głównej. Wspaniale, w końcu wygrałem ten bardzo trudny konkurs!"
        val abbrSentences = EmotionTextAnalyzer.analyze(abbrText)
        assertEquals(2, abbrSentences.size)
        assertEquals(
            "Spotkanie np. przy ul. Długiej u dr. Nowaka, tzn. w piątek w 2026 r. o godz. 18, omawiamy budżet itd. w sali głównej.",
            abbrSentences[0].text,
        )
        assertEquals(0, abbrSentences[0].prosody.pauseAfterMs)
        assertEquals("Wspaniale, w końcu wygrałem ten bardzo trudny konkurs!", abbrSentences[1].text)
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
        assertEquals(1.04f, half.speed, 0.001f)
        assertEquals(1.00f, half.pitch, 0.001f)
        assertEquals(1.06f, half.volume, 0.001f)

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

    @Test
    fun polishNormalizerExpandsEditorialAbbreviationsAndTitles() {
        assertEquals(
            "między innymi na przykład i tak dalej i tym podobne to znaczy to jest",
            PolishTextNormalizer.normalize("m.in. np. itd. itp. tzn. tj."),
        )
        assertEquals(
            "część pierwsza rozdział trzeci strona dziesięć rysunek dwa tabela pięć punkt cztery artykuł osiem ustęp jeden paragraf dwanaście paragraf piętnaście",
            PolishTextNormalizer.normalize("cz. I rozdz. III str. 10 rys. 2 tab. 5 pkt 4 art. 8 ust. 1 par. 12 § 15"),
        )
        assertEquals(
            "około pięć kilometrów ulica Długa aleja Róż plac Wolności osiedle Słoneczne",
            PolishTextNormalizer.normalize("ok. 5 km ul. Długa al. Róż pl. Wolności os. Słoneczne"),
        )
        assertEquals(
            "profesor doktor inżynier magister święty generał pułkownik kapitan",
            PolishTextNormalizer.normalize("prof. dr inż. mgr św. gen. płk kpt."),
        )
        assertEquals(
            "pięć tysięcy dwa milionów trzy miliardów",
            PolishTextNormalizer.normalize("5 tys. 2 mln 3 mld"),
        )
    }

    @Test
    fun polishNormalizerConvertsRomanNumeralsInContext() {
        assertEquals("Rozdział pierwszy", PolishTextNormalizer.normalize("Rozdział I"))
        assertEquals("Tom czwarty", PolishTextNormalizer.normalize("Tom IV"))
        assertEquals("Jan trzeci", PolishTextNormalizer.normalize("Jan III"))
        assertEquals("Kazimierz trzeci", PolishTextNormalizer.normalize("Kazimierz III"))
        assertEquals("w dziewiętnastym wieku", PolishTextNormalizer.normalize("w XIX w."))
        assertEquals("dwudziestego wieku", PolishTextNormalizer.normalize("XX wieku"))
        assertEquals("druga wojna", PolishTextNormalizer.normalize("II wojna"))
        assertEquals("trzecia Rzeczpospolita", PolishTextNormalizer.normalize("III Rzeczpospolita"))
    }

    @Test
    fun polishNormalizerConvertsDatesYearsAndTimes() {
        assertEquals(
            "trzynastego grudnia dwa tysiące dwudziestego szóstego roku",
            PolishTextNormalizer.normalize("13.12.2026"),
        )
        assertEquals(
            "pierwszego maja dwa tysiące czwartego roku",
            PolishTextNormalizer.normalize("01.05.2004"),
        )
        assertEquals(
            "w dwa tysiące dwudziestym piątym roku",
            PolishTextNormalizer.normalize("w 2025 r."),
        )
        assertEquals(
            "tysiąc dziewięćset osiemdziesiątego dziewiątego roku",
            PolishTextNormalizer.normalize("1989 r."),
        )
        assertEquals(
            "o czternastej trzydzieści",
            PolishTextNormalizer.normalize("o 14:30"),
        )
        assertEquals(
            "godzina ósma zero pięć",
            PolishTextNormalizer.normalize("godz. 8:05"),
        )
    }

    @Test
    fun polishNormalizerConvertsCurrenciesUnitsAndInflectedAcronyms() {
        assertEquals("jeden złoty", PolishTextNormalizer.normalize("1 zł"))
        assertEquals("trzy złote", PolishTextNormalizer.normalize("3 zł"))
        assertEquals("piętnaście złotych", PolishTextNormalizer.normalize("15 zł"))
        assertEquals("jeden grosz", PolishTextNormalizer.normalize("1 gr"))
        assertEquals("cztery grosze", PolishTextNormalizer.normalize("4 gr"))
        assertEquals("dwadzieścia groszy", PolishTextNormalizer.normalize("20 gr"))

        assertEquals("pięćdziesiąt procent", PolishTextNormalizer.normalize("50%"))
        assertEquals("dwadzieścia pięć stopni Celsjusza", PolishTextNormalizer.normalize("25°C"))
        assertEquals("dziewięćdziesiąt kilometrów na godzinę", PolishTextNormalizer.normalize("90 km/h"))
        assertEquals("dziesięć metrów pięć centymetrów osiem milimetrów", PolishTextNormalizer.normalize("10 m 5 cm 8 mm"))
        assertEquals("sześć kilogramów pięćset miligramów", PolishTextNormalizer.normalize("6 kg 500 mg"))
        assertEquals("szesnaście gigabajtów dwieście pięćdziesiąt sześć megabajtów pięćset pięćdziesiąt milisekund", PolishTextNormalizer.normalize("16 GB 256 MB 550 ms"))

        assertEquals("o-en-zetu", AcronymNormalizer.normalize("ONZ-etu"))
        assertEquals("aj-ti-owców", AcronymNormalizer.normalize("IT-owców"))
        assertEquals("pe-ceta", AcronymNormalizer.normalize("PC-ta"))
        assertEquals("o-en-zet", PolishTextNormalizer.normalize("ONZ"))
    }

    @Test
    fun polishNormalizerHandlesDashesEnDashesAndPreservesHyphens() {
        // 1. Myślnik dialogowy na początku linii + 2. wtrącenie po znaku kończącym zdanie
        assertEquals(
            "Stój! Nie ruszaj się! krzyknął strażnik.",
            PolishTextNormalizer.normalize("— Stój! Nie ruszaj się! — krzyknął strażnik."),
        )
        assertEquals(
            "Gdzie idziesz? zapytała cicho.",
            PolishTextNormalizer.normalize("– Gdzie idziesz? – zapytała cicho."),
        )
        assertEquals(
            "Spokojnie, to tylko ja... szepnęła cicho.",
            PolishTextNormalizer.normalize("- Spokojnie, to tylko ja... - szepnęła cicho."),
        )
        assertEquals(
            "Tak właśnie było… powiedział cicho.",
            PolishTextNormalizer.normalize("— Tak właśnie było… — powiedział cicho."),
        )

        // 3. Myślnik śródzdaniowy otoczony spacjami -> "... "
        assertEquals(
            "To było niezwykłe... wręcz niemożliwe.",
            PolishTextNormalizer.normalize("To było niezwykłe — wręcz niemożliwe."),
        )
        assertEquals(
            "Pierwsza myśl... a potem druga... bez pośpiechu.",
            PolishTextNormalizer.normalize("Pierwsza myśl – a potem druga - bez pośpiechu."),
        )

        // 4. Dywizy wewnątrzwyrazowe oraz sylaby fonetyczne ze skrótowców pozostają nienaruszone
        assertEquals(
            "biało-czerwony sztandar u-e oraz ej-aj",
            PolishTextNormalizer.normalize("biało-czerwony sztandar UE oraz AI"),
        )
        assertEquals(
            "minus pięć stopni Celsjusza... mróz trzyma.",
            PolishTextNormalizer.normalize("-5°C — mróz trzyma."),
        )
    }

    @Test
    fun polishNormalizerConvertsContextualOrdinalsAcrossGendersAndHundreds() {
        // Przykłady bazowe ze specyfikacji (3 rodzaje gramatyczne)
        assertEquals("dziewięćdziesiąte drugie urodziny", PolishTextNormalizer.normalize("92 urodziny"))
        assertEquals("osiemdziesiąta rocznica", PolishTextNormalizer.normalize("80 rocznica"))
        assertEquals("trzecie miejsce", PolishTextNormalizer.normalize("3 miejsce"))
        assertEquals("osiemnaste piętro", PolishTextNormalizer.normalize("18 piętro"))
        assertEquals("drugi raz", PolishTextNormalizer.normalize("2 raz"))

        // Zapis z kropką po liczbie oraz formy biernika/miejscownika
        assertEquals("piętnaście... piąty odcinek", PolishTextNormalizer.normalize("15 — 5. odcinek"))
        assertEquals("osiemdziesiątą rocznicę", PolishTextNormalizer.normalize("80 rocznicę"))
        assertEquals("trzecią edycję", PolishTextNormalizer.normalize("3 edycję"))
        assertEquals("na drugą część", PolishTextNormalizer.normalize("na 2 część"))
        assertEquals("na osiemnastym piętrze", PolishTextNormalizer.normalize("na 18 piętrze"))
        assertEquals("w drugiej klasie", PolishTextNormalizer.normalize("w 2 klasie"))

        // Pełne setki oraz liczby złożone 101-999 (odmiana wyłącznie dziesiątek i jedności)
        assertEquals("setna rocznica", PolishTextNormalizer.normalize("100 rocznica"))
        assertEquals("dwusetna rocznica", PolishTextNormalizer.normalize("200 rocznica"))
        assertEquals("trzysetny raz", PolishTextNormalizer.normalize("300. raz"))
        assertEquals("sto dwudziesty piąty odcinek", PolishTextNormalizer.normalize("125 odcinek"))
        assertEquals("dwieście piętnaste miejsce", PolishTextNormalizer.normalize("215 miejsce"))
        assertEquals("siedemset osiemdziesiąta dziewiąta strona", PolishTextNormalizer.normalize("789 strona"))

        // Brak kolizji z pełnymi datami i liczbą mnogą liczebników głównych
        assertEquals(
            "dwunastego maja dwa tysiące dwudziestego szóstego roku",
            PolishTextNormalizer.normalize("12.05.2026"),
        )
        assertEquals("pięć minut trzy razy sto lat", PolishTextNormalizer.normalize("5 minut 3 razy 100 lat"))
    }

    @Test
    fun polishNormalizerHandlesPrepositionalLocativeAndGenitiveOrdinals() {
        // Miejscownik (w, we, na, po, przy, o) — rodzaj męski/nijaki (-ym/-im)
        assertEquals("w dziewięćdziesiątym drugim roku", PolishTextNormalizer.normalize("w 92 roku"))
        assertEquals(
            "w tysiąc dziewięćset dziewięćdziesiątym piątym roku",
            PolishTextNormalizer.normalize("w 1995 roku"),
        )
        assertEquals("na trzecim piętrze", PolishTextNormalizer.normalize("na 3 piętrze"))
        assertEquals("w dwudziestym pierwszym wieku", PolishTextNormalizer.normalize("w 21 wieku"))
        assertEquals("przy setnym spotkaniu", PolishTextNormalizer.normalize("przy 100. spotkaniu"))

        // Miejscownik — rodzaj żeński (-ej)
        assertEquals("w drugiej wojnie", PolishTextNormalizer.normalize("w 2 wojnie"))
        assertEquals("na czwartej stronie", PolishTextNormalizer.normalize("na 4 stronie"))
        assertEquals("o piętnastej godzinie", PolishTextNormalizer.normalize("o 15 godzinie"))
        assertEquals("w osiemdziesiątej rocznicy", PolishTextNormalizer.normalize("w 80 rocznicy"))
        assertEquals("na pierwszej linii", PolishTextNormalizer.normalize("na 1 linii"))
        assertEquals("w trzeciej lidze", PolishTextNormalizer.normalize("w 3 lidze"))

        // Dopełniacz (od, do, z, ze, bez, podczas, około) — rodzaj męski/nijaki (-ego) i żeński (-ej)
        assertEquals("od pierwszego dnia", PolishTextNormalizer.normalize("od 1 dnia"))
        assertEquals(
            "do dwa tysiące dwudziestego szóstego roku",
            PolishTextNormalizer.normalize("do 2026 roku"),
        )
        assertEquals("z trzeciego piętra", PolishTextNormalizer.normalize("z 3 piętra"))
        assertEquals("od dwusetnego odcinka", PolishTextNormalizer.normalize("od 200 odcinka"))
        assertEquals("od pierwszej klasy", PolishTextNormalizer.normalize("od 1 klasy"))
        assertEquals("do dziesiątej minuty", PolishTextNormalizer.normalize("do 10 minuty"))
        assertEquals("z drugiej strony", PolishTextNormalizer.normalize("z 2 strony"))
    }

    @Test
    fun polishNormalizerHandlesDecimalsRangesAndNegativeNumbers() {
        // Ułamki dziesiętne (przecinek i kropka) bez kolizji z datami DD.MM.RRRR
        assertEquals("trzy i pięć dziesiątych", PolishTextNormalizer.normalize("3,5"))
        assertEquals("trzy i pięć dziesiątych", PolishTextNormalizer.normalize("3.5"))
        assertEquals("dwa i dwadzieścia pięć setnych", PolishTextNormalizer.normalize("2,25"))
        assertEquals("zero i pięć dziesiątych", PolishTextNormalizer.normalize("0,5"))
        assertEquals("jeden i dwie dziesiąte", PolishTextNormalizer.normalize("1,2"))
        assertEquals("zero i jedna setna", PolishTextNormalizer.normalize("0,01"))
        assertEquals("minus trzy i pięć dziesiątych", PolishTextNormalizer.normalize("-3,5"))

        // Zakresy liczbowe (łącznik oraz półpauza)
        assertEquals("dziesięciu do piętnastu minut", PolishTextNormalizer.normalize("10-15 minut"))
        assertEquals(
            "w latach tysiąc dziewięćset trzydzieści dziewięć do tysiąc dziewięćset czterdzieści pięć",
            PolishTextNormalizer.normalize("w latach 1939–1945"),
        )
        assertEquals("od pięciu do dziesięciu", PolishTextNormalizer.normalize("5-10"))
        assertEquals("dziesięciu do piętnastu kilometrów", PolishTextNormalizer.normalize("10-15 km"))

        // Liczby ujemne
        assertEquals("minus piętnaście stopni Celsjusza", PolishTextNormalizer.normalize("-15 °C"))
        assertEquals("temperatura wynosi minus dwanaście", PolishTextNormalizer.normalize("temperatura wynosi -12"))
    }

    @Test
    fun polishNormalizerHandlesLoanwordsWebAddressesSymbolsAndOrphans() {
        // Słownik fonetyczny anglicyzmów i nazw własnych (bez zmiany wielkości liter wewnątrz zdania)
        assertEquals(
            "Gugl, Epl, Majkrosoft, Fejsbuk oraz Jutjub i Ajfon",
            PolishTextNormalizer.normalize("Google, Apple, Microsoft, Facebook oraz YouTube i iPhone"),
        )
        assertEquals(
            "Android, Łindołs, Linuks, Czat Dżi-Pi-Ti, Ołpen Ej-Aj, Klod, Dżeminaj, Haging Fejs, Git-Hab",
            PolishTextNormalizer.normalize("Android, Windows, Linux, ChatGPT, OpenAI, Claude, Gemini, Hugging Face, GitHub"),
        )
        assertEquals(
            "Blutuf i Łaj-Faj oraz striming, podkast, startap, fidbek, brifing onlajn i oflajn, dizajn, softłer, hardłer",
            PolishTextNormalizer.normalize("Bluetooth i Wi-Fi oraz streaming, podcast, startup, feedback, briefing online i offline, design, software, hardware"),
        )
        assertEquals("smartfon z łaj-faj", PolishTextNormalizer.normalize("smartfon z wifi"))

        // Adresy URL, e-maile i symbole specjalne
        assertEquals(
            "github kropka kom ukośnik gradium-ai ukośnik xn-ptts",
            PolishTextNormalizer.normalize("https://github.com/gradium-ai/xn-ptts"),
        )
        assertEquals(
            "Zobacz sklep kropka pe-el!",
            PolishTextNormalizer.normalize("Zobacz https://sklep.pl/produkt?id=123&ref=app!"),
        )
        assertEquals(
            "kontakt małpa firma kropka com kropka pe-el",
            PolishTextNormalizer.normalize("kontakt@firma.com.pl"),
        )
        assertEquals(
            "A i B plus C równa się sto euro, pięćdziesiąt dolarów, dwadzieścia funtów, małpa jan, hasztag Polska, dziewięćdziesiąt stopni",
            PolishTextNormalizer.normalize("A & B + C = 100 €, 50 $, 20 £, @jan, #Polska, 90°"),
        )
        assertEquals(
            "sto metrów kwadratowych, pięćdziesiąt metrów sześciennych i dwa kilometrów kwadratowych",
            PolishTextNormalizer.normalize("100 m², 50 m³ i 2 km²"),
        )

        // Sieroty typograficzne i wielokrotne/twarde spacje
        assertEquals(
            "w domu i w pracy o tym a nie u nich z nami",
            PolishTextNormalizer.normalize("w\u00A0domu   i\t w\n pracy o\u00A0tym a\u00A0nie u\u00A0nich z\u00A0nami"),
        )
    }

    @Test
    fun polishNormalizerHandlesBareDomainsPhoneticTldsAndStrictPlacAbbreviation() {
        assertEquals("dziennik kropka pe-el", PolishTextNormalizer.normalize("dziennik.pl"))
        assertEquals("INFOR kropka pe-el", PolishTextNormalizer.normalize("INFOR.pl"))
        assertEquals("forsal kropka pe-el", PolishTextNormalizer.normalize("forsal.pl"))
        assertEquals("github kropka kom", PolishTextNormalizer.normalize("https://github.com"))
        assertEquals("openai kropka kom", PolishTextNormalizer.normalize("openai.com"))
        assertEquals("plac Defilad jeden", PolishTextNormalizer.normalize("pl. Defilad 1"))
        assertEquals("plac Zamkowy", PolishTextNormalizer.normalize("pl. Zamkowy"))
        assertEquals("Plac Zbawiciela", PolishTextNormalizer.normalize("Pl. Zbawiciela"))

        // Skrót "pl" bez kropki ani przed małą literą nigdy nie zamienia się w "plac"
        assertEquals("domena pl oraz pl. testowa", PolishTextNormalizer.normalize("domena pl oraz pl. testowa"))

        // Pozostałe końcówki TLD z mapowaniem fonetycznym
        assertEquals(
            "portal kropka e-u, fundacja kropka org, serwer kropka net, urzad kropka gow, uczelnia kropka edu, serwis kropka info, aplikacja kropka aj-oł, model kropka ej-aj, prasa kropka de-e, news kropka ju-kej",
            PolishTextNormalizer.normalize("portal.eu, fundacja.org, serwer.net, urzad.gov, uczelnia.edu, serwis.info, aplikacja.io, model.ai, prasa.de, news.uk"),
        )
    }

    @Test
    fun polishNormalizerHandlesPressDatesDottedOrdinalsAbbreviationsAndCodes() {
        // Dni z nazwą miesiąca bez roku
        assertEquals("piętnastego grudnia", PolishTextNormalizer.normalize("15 grudnia"))
        assertEquals("pierwszego maja", PolishTextNormalizer.normalize("1. maja"))

        // Liczebniki porządkowe z kropką przed rzeczownikiem (w tym złożone frazy z przyimkiem)
        assertEquals("trzynastej generacji", PolishTextNormalizer.normalize("13. generacji"))
        assertEquals("po sześćdziesiątym piątym roku życia", PolishTextNormalizer.normalize("po 65. roku życia"))
        assertEquals("do dwudziestego piątego roku życia", PolishTextNormalizer.normalize("do 25. roku życia"))

        // Skróty prasowe i urzędowe
        assertEquals("piętnaście procent Polaków", PolishTextNormalizer.normalize("15 proc. Polaków"))
        assertEquals("trzydzieści procent", PolishTextNormalizer.normalize("30 proc"))
        assertEquals(
            "w sprawie do spraw tak zwany bieżącego miesiąca bieżącego roku ubiegłego",
            PolishTextNormalizer.normalize("ws. ds. tzw. bm. br. ub."),
        )
        assertEquals(
            "Orlen es-a, ka-gie-ha-em es-a, Alfa spółka z ograniczoną odpowiedzialnością",
            PolishTextNormalizer.normalize("Orlen S.A., KGHM SA, Alfa Sp. z o.o."),
        )

        // Odmiana tys./mln/mld po liczbach dziesiętnych
        assertEquals("jeden i osiem dziesiątych miliona złotych", PolishTextNormalizer.normalize("1,8 mln zł"))
        assertEquals("cztery i trzy dziesiąte tysiąca seniorów", PolishTextNormalizer.normalize("4,3 tys. seniorów"))

        // Kody i oznaczenia z myślnikiem lub plusem (przed regułą liczb ujemnych)
        assertEquals(
            "kowid dziewiętnaście, u-es-be ce, ef jeden, fał osiem, ka-sef",
            PolishTextNormalizer.normalize("COVID-19, USB-C, F1, V8, KSeF"),
        )
        assertEquals(
            "pięćset plus, osiemset plus, osiemnaście plus, sześćdziesiąt plus dwa",
            PolishTextNormalizer.normalize("500+, 800+, 18+, 60+ 2"),
        )
    }

    @Test
    fun polishNormalizerAppliesCustomPronunciationDictionaryWithWholeWords() {
        val dict = mapOf(
            "KSeF" to "własny ka-sef",
            "B2B" to "bi-tu-bi",
            "kot" to "piesek",
        )
        assertEquals(
            "System własny ka-sef i umowy bi-tu-bi, piesek oraz kotek.",
            PolishTextNormalizer.normalize("System KSeF i umowy B2B, kot oraz kotek.", dict),
        )
    }

    @Test
    fun emotionTextAnalyzerDetectsInquitLexiconAndDynamicLiteraryPacing() {
        // 1. Inquity sterujące emocją całej linii dialogowej (nawet przy ! lub ? w wypowiedzi)
        assertEquals(Emotion.WHISPER, EmotionTextAnalyzer.classifyEmotion("— Nie wierzę w to — wyszeptała drżącym głosem."))
        assertEquals(Emotion.WHISPER, EmotionTextAnalyzer.classifyEmotion("— Nie wierzę w to! — wyszeptała drżącym głosem."))
        assertEquals(Emotion.WHISPER, EmotionTextAnalyzer.classifyEmotion("— Zostań tu — dodał półgłosem w tajemnicy."))
        assertEquals(Emotion.ANGER, EmotionTextAnalyzer.classifyEmotion("— Wyjdź stąd — warknął wściekle."))
        assertEquals(Emotion.ANGER, EmotionTextAnalyzer.classifyEmotion("— Dosyć — syknęła gniewnie."))
        assertEquals(Emotion.ANGER, EmotionTextAnalyzer.classifyEmotion("— Stój! — rzucił ostro."))
        assertEquals(Emotion.SADNESS, EmotionTextAnalyzer.classifyEmotion("— Nie ma już nadziei — szepnęła ze łzami."))
        assertEquals(Emotion.SADNESS, EmotionTextAnalyzer.classifyEmotion("— Trudno — mruknął ponuro."))
        assertEquals(Emotion.SADNESS, EmotionTextAnalyzer.classifyEmotion("— Nie dam rady — westchnęła z rezygnacją i zmęczonym głosem."))
        assertEquals(Emotion.SADNESS, EmotionTextAnalyzer.classifyEmotion("— Odejdź — powiedział cicho."))
        assertEquals(Emotion.JOY, EmotionTextAnalyzer.classifyEmotion("— Naprawdę?! — roześmiała się wesoło."))
        assertEquals(Emotion.JOY, EmotionTextAnalyzer.classifyEmotion("— Udało się! — zawołał radośnie."))
        assertEquals(Emotion.JOY, EmotionTextAnalyzer.classifyEmotion("— Zobaczymy — uśmiechnął się szeroko."))
        // Nie dopasowuje "ostro" wewnątrz "ostrożnie"
        assertEquals(Emotion.NEUTRAL, EmotionTextAnalyzer.classifyEmotion("— Przejdźmy ostrożnie — powiedział."))

        // 2. Scena akcji: seria krótkich zdań (< 35 znaków) -> speed = 1.05f, pause = 100 ms (nie są sklejane)
        val actionText = "Otworzył drzwi. Spojrzał w mrok. Ktoś tam stał. Serce zabiło szybciej.\n"
        val actionResult = EmotionTextAnalyzer.analyze(actionText, paragraphPauseMs = 300)
        assertEquals(4, actionResult.size)
        for (segment in actionResult) {
            assertEquals(1.05f, segment.prosody.speed, 0.001f)
            assertEquals(100, segment.prosody.pauseAfterMs)
        }

        // 3. Długi opis literacki (> 150 znaków, profil NEUTRAL) -> lektorskie zwolnienie 0.96f
        val longNarration = "Stary, drewniany dworek stał na końcu krętej alei otoczonej rozłożystymi lipami, których korony rzucały głębokie cienie na spękane kamienne schody prowadzące do głównych drzwi wejściowych."
        assertTrue(longNarration.length > 150)
        val longResult = EmotionTextAnalyzer.analyze(
            "Weszliśmy na cichą leśną polanę tuż przed zmierzchem zachodzącego słońca.\n$longNarration",
        )
        assertEquals(2, longResult.size)
        assertEquals(Emotion.NEUTRAL, longResult[1].prosody.emotion)
        assertEquals(0.96f, longResult[1].prosody.speed, 0.001f)
    }

    @Test
    fun polishNormalizerAddsConversationalHesitationPausesAndStabilizesPunctuation() {
        assertEquals("Hmm... nie wiem.", PolishTextNormalizer.normalize("Hmm nie wiem."))
        assertEquals("Eee... zapomniałem o tym.", PolishTextNormalizer.normalize("— Eee zapomniałem o tym."))
        assertEquals(
            "No cóż... musimy iść. Wiesz... to ważne. Słuchaj... poczekaj. Chwileczkę... sprawdzę. Zaraz... wracam. Cóż... stało się.",
            PolishTextNormalizer.normalize("No cóż musimy iść. Wiesz to ważne. Słuchaj poczekaj. Chwileczkę sprawdzę. Zaraz wracam. Cóż stało się."),
        )
        // Gdy interpunkcja już istnieje, nie dubluje wielokropka
        assertEquals("Hmm, nie wiem. Słuchaj! To ważne.", PolishTextNormalizer.normalize("Hmm, nie wiem. Słuchaj! To ważne."))
        // Normalizacja wielokrotnych znaków interpunkcyjnych
        assertEquals("Co? Naprawdę? Stój! Cisza...", PolishTextNormalizer.normalize("Co?! Naprawdę!? Stój!!! Cisza....."))
    }

    @Test
    fun sonicProcessorAppliesIntimateWarmthIirFilterOnlyForWhisperAndSadness() {
        val sampleRate = 24000
        val impulse = shortArrayOf(10000, 0, 0)

        // WHISPER i SADNESS stosują lekki filtr IIR (0.85 * x[i] + 0.15 * y[i-1])
        val whisperOut = SonicAudioProcessor.process(
            samples = impulse,
            sampleRate = sampleRate,
            speed = 1.0f,
            volume = 1.0f,
            emotion = Emotion.WHISPER,
        )
        assertEquals(8500.toShort(), whisperOut[0])
        assertEquals(1275.toShort(), whisperOut[1])
        assertEquals(191.toShort(), whisperOut[2])

        val sadnessOut = SonicAudioProcessor.process(
            samples = impulse,
            sampleRate = sampleRate,
            speed = 1.0f,
            volume = 1.0f,
            emotion = Emotion.SADNESS,
        )
        assertEquals(8500.toShort(), sadnessOut[0])
        assertEquals(1275.toShort(), sadnessOut[1])
        assertEquals(191.toShort(), sadnessOut[2])

        // NEUTRAL, JOY oraz ANGER omijają filtr IIR (bit-exact przy speed=1.0, volume=1.0)
        for (noFilterEmotion in listOf(Emotion.NEUTRAL, Emotion.JOY, Emotion.ANGER)) {
            val out = SonicAudioProcessor.process(
                samples = impulse,
                sampleRate = sampleRate,
                speed = 1.0f,
                volume = 1.0f,
                emotion = noFilterEmotion,
            )
            assertEquals(10000.toShort(), out[0])
            assertEquals(0.toShort(), out[1])
            assertEquals(0.toShort(), out[2])
        }
    }

    @Test
    fun polishNormalizerHandlesHistoricalEraYearsAndCenturies() {
        // 1. Miejscownik po przyimkach (w, we, po, przy, o) -> "roku"
        assertEquals(
            "w czterdziestym czwartym roku przed naszą erą",
            PolishTextNormalizer.normalize("w 44 r. p.n.e."),
        )
        assertEquals(
            "w dziewięćset sześćdziesiątym szóstym roku naszej ery",
            PolishTextNormalizer.normalize("w 966 r. n.e."),
        )
        assertEquals(
            "w czterdziestym czwartym roku przed naszą erą",
            PolishTextNormalizer.normalize("w 44 r. p. n. e."),
        )

        // 2. Dopełniacz po przyimkach (od, do, z, ze, około, ok., podczas, przed, za) -> "roku"
        assertEquals(
            "od siedemset pięćdziesiątego trzeciego roku przed naszą erą",
            PolishTextNormalizer.normalize("od 753 r. p.n.e."),
        )
        assertEquals(
            "około siedemset pięćdziesiątego trzeciego roku przed naszą erą",
            PolishTextNormalizer.normalize("ok. 753 r. p.n.e."),
        )
        assertEquals(
            "do trzysta trzynastego roku naszej ery",
            PolishTextNormalizer.normalize("do 313 r. n.e."),
        )

        // 3. Samodzielne lata bez przyimka (mianownik -> "rok")
        assertEquals(
            "czterdziesty czwarty rok przed naszą erą",
            PolishTextNormalizer.normalize("44 r. p.n.e."),
        )
        assertEquals(
            "trzysta trzynasty rok naszej ery",
            PolishTextNormalizer.normalize("313 r. n.e."),
        )
        assertEquals(
            "setny rok przed naszą erą",
            PolishTextNormalizer.normalize("100 r. p. n. e."),
        )

        // 4. Samodzielne skróty p.n.e. / n.e. po wiekach rzymskich (ze spacjami i bez)
        assertEquals(
            "w piątym wieku przed naszą erą",
            PolishTextNormalizer.normalize("w V w. p.n.e."),
        )
        assertEquals(
            "w pierwszym wieku naszej ery",
            PolishTextNormalizer.normalize("w I w. n.e."),
        )
        assertEquals(
            "w piątym wieku przed naszą erą i w pierwszym wieku naszej ery",
            PolishTextNormalizer.normalize("w V w. p. n. e. i w I w. n. e."),
        )
    }

    @Test
    fun acronymNormalizerCoversAgencyMediaAndHardwareEnglishPronunciations() {
        assertEquals(
            "ef-bi-aj, si-aj-ej, en-es-ej, nasa, bi-bi-si, si-en-en, ejcz-bi-oł, en-bi-ej, en-ejcz-el, ju-ef-si",
            AcronymNormalizer.normalize("FBI, CIA, NSA, NASA, BBC, CNN, HBO, NBA, NHL, UFC"),
        )
        assertEquals(
            "si-pi-ju, dżi-pi-ju, es-es-di, ejcz-di-di, es-kju-el, ejcz-ti-em-el, si-es-es, aj-o-es, aj-o-es",
            AcronymNormalizer.normalize("CPU, GPU, SSD, HDD, SQL, HTML, CSS, IOS, iOS"),
        )
        assertEquals(
            "System aj-o-es oraz Epl aj-o-esa",
            PolishTextNormalizer.normalize("System iOS oraz Apple iOS-a"),
        )
    }

    @Test
    fun sharedTextHelperFormatsSubjectAndBodyWithoutDuplication() {
        assertEquals(
            "Tytuł artykułu\nTreść właściwa artykułu do przeczytania.",
            SharedTextHelper.extractSharedText(
                subject = "  Tytuł artykułu  ",
                text = "Treść właściwa artykułu do przeczytania.",
            ),
        )
        assertEquals(
            "Tytuł artykułu już jest na początku akapitu.",
            SharedTextHelper.extractSharedText(
                subject = "Tytuł artykułu",
                text = "Tytuł artykułu już jest na początku akapitu.",
            ),
        )
        assertEquals(
            "Sam nagłówek",
            SharedTextHelper.extractSharedText(subject = "Sam nagłówek", text = "   "),
        )
        assertNull(SharedTextHelper.extractSharedText(subject = "  ", text = null))
    }

    @Test
    fun phononBackupDataRoundTripAndValidation() {
        val original = PhononBackupData(
            version = 1,
            exportedAtEpochMs = 1765620000000L,
            customDictionary = listOf(
                CustomPronunciationRule("KSeF", "ka-sef"),
                CustomPronunciationRule("B2B", "bi-tu-bi"),
            ),
            titlePauseMs = 650,
            paragraphPauseMs = 350,
            autoProsodyEnabled = false,
            expressionIntensityPercent = 120,
            polishNormalizationEnabled = true,
            activeModelId = "gradium/phonon-40m-pl",
            narratorVoice = "marek",
            dialogueVoice = "anna",
            activeVoiceByModel = mapOf("gradium/phonon-40m-pl" to "marek"),
            dialogueVoiceByModel = mapOf("gradium/phonon-40m-pl" to "anna"),
            testSpeechRate = 115,
            testPitch = 95,
        )

        val json = original.toJsonString()
        val decoded = PhononBackupData.fromJson(json)
        assertEquals(2, decoded.customDictionary.size)
        assertEquals("KSeF", decoded.customDictionary[0].original)
        assertEquals("ka-sef", decoded.customDictionary[0].phonetic)
        assertEquals(650, decoded.titlePauseMs)
        assertEquals(350, decoded.paragraphPauseMs)
        assertFalse(decoded.autoProsodyEnabled)
        assertEquals(120, decoded.expressionIntensityPercent)
        assertTrue(decoded.polishNormalizationEnabled)
        assertEquals("marek", decoded.narratorVoice)
        assertEquals("anna", decoded.dialogueVoice)
        assertEquals(115, decoded.testSpeechRate)
        assertEquals(95, decoded.testPitch)
        assertTrue(decoded.smartBatterySaverEnabled)
        assertTrue(decoded.lookaheadPrefetchEnabled)

        val powerDisabled = original.copy(
            smartBatterySaverEnabled = false,
            lookaheadPrefetchEnabled = false,
        )
        val decodedPowerDisabled = PhononBackupData.fromJson(powerDisabled.toJsonString())
        assertFalse(decodedPowerDisabled.smartBatterySaverEnabled)
        assertFalse(decodedPowerDisabled.lookaheadPrefetchEnabled)

        val invalidResult = runCatching { PhononBackupData.fromJson("{\"unrelated\": true}") }
        assertTrue(invalidResult.isFailure)
    }

    @Test
    fun emotionTextAnalyzerBatchesConsecutiveNeutralSentencesUpTo300Chars() {
        val s1 = "Pierwsze spokojne zdanie opisujące drogę przez las ma dokładnie dziewięćdziesiąt znaków."
        val s2 = "Drugie neutralne zdanie o wietrze szumiącym wśród wysokich sosen ma ponad sto dziesięć znaków długości tekstu."
        val s3 = "Trzecie zdanie o małym drewnianym moście nad potokiem ma również ponad sto dziesięć znaków długości tekstu."
        val s4 = "Czwarte zdanie przekracza już trzysta znaków w jednej paczce i powinno trafić do kolejnego segmentu tekstu."
        val paragraph = "$s1 $s2 $s3 $s4\n"

        // Pierwsze zdanie (s1) jest izolowane jako Fast First-Chunk, a kolejne łączą się do 300 znaków
        val batched = EmotionTextAnalyzer.analyze(
            rawText = paragraph,
            paragraphPauseMs = 300,
            batchNeutralSentences = true,
        )
        assertEquals(3, batched.size)
        assertEquals(s1, batched[0].text)
        assertEquals(0, batched[0].prosody.pauseAfterMs)
        assertTrue(batched[1].text.length <= EmotionTextAnalyzer.MAX_NEUTRAL_BATCH_LENGTH)
        assertEquals("$s2 $s3", batched[1].text)
        assertEquals(0, batched[1].prosody.pauseAfterMs)
        assertEquals(s4, batched[2].text)
        assertEquals(300, batched[2].prosody.pauseAfterMs)

        // Zmiana głosu (dialog) lub emocji (QUESTION) rozdziela paczki
        val mixed = "$s1 Czy na pewno słyszysz ten dziwny dźwięk z tak dalekiej odległości? — Zapytajmy naszego przewodnika — rzekł spokojnie.\n"
        val mixedBatched = EmotionTextAnalyzer.analyze(
            rawText = mixed,
            paragraphPauseMs = 300,
            batchNeutralSentences = true,
        )
        assertEquals(3, mixedBatched.size)
        assertEquals(s1, mixedBatched[0].text)
        assertEquals(Emotion.QUESTION, mixedBatched[1].prosody.emotion)
        assertTrue(mixedBatched[2].isDialogue)

        // Wyłączenie batchNeutralSentences pozostawia długie zdania rozdzielone
        val unbatched = EmotionTextAnalyzer.analyze(
            rawText = paragraph,
            paragraphPauseMs = 300,
            batchNeutralSentences = false,
        )
        assertEquals(4, unbatched.size)
    }

    @Test
    fun emotionTextAnalyzerAppliesFastFirstChunkAfterHeadingAndSplitsLongOpeningSentence() {
        val s1 = "Pierwsze krótkie zdanie bezpośrednio po tytule rozdziału ma około sześćdziesięciu pięciu znaków."
        val s2 = "Drugie neutralne zdanie z tego samego akapitu łączy się już z kolejnym zdaniem."
        val s3 = "Trzecie neutralne zdanie zamykające ten sam akapit."
        val afterHeading = "Rozdział pierwszy\n$s1 $s2 $s3\n"

        val analyzed = EmotionTextAnalyzer.analyze(
            rawText = afterHeading,
            headingPauseMs = 550,
            paragraphPauseMs = 300,
            batchNeutralSentences = true,
        )
        assertEquals(3, analyzed.size)
        assertTrue(analyzed[0].isHeading)
        assertEquals("Rozdział pierwszy.", analyzed[0].text)
        assertEquals(550, analyzed[0].prosody.pauseAfterMs)
        // Pierwsze zdanie po tytule pozostaje pojedyncze (brak Smart Batching)
        assertEquals(s1, analyzed[1].text)
        assertEquals(0, analyzed[1].prosody.pauseAfterMs)
        // Od drugiego zdania włącza się paczkowanie neutralnych zdań
        assertEquals("$s2 $s3", analyzed[2].text)
        assertEquals(300, analyzed[2].prosody.pauseAfterMs)

        // Pierwsze zdanie po tytule > 140 znaków -> podział na pierwszym przecinku po 80. znaku
        val longAfterHeading = "Wstęp\n" +
            "Stary, drewniany dworek stał na końcu niezwykle krętej alei otoczonej rozłożystymi lipami, których gęste korony rzucały głębokie cienie na kamienne schody.\n"
        val splitComma = EmotionTextAnalyzer.analyze(
            rawText = longAfterHeading,
            headingPauseMs = 550,
            paragraphPauseMs = 300,
        )
        assertEquals(3, splitComma.size)
        assertEquals("Wstęp.", splitComma[0].text)
        assertEquals(
            "Stary, drewniany dworek stał na końcu niezwykle krętej alei otoczonej rozłożystymi lipami,",
            splitComma[1].text,
        )
        assertEquals(0, splitComma[1].prosody.pauseAfterMs)
        assertEquals(0.96f, splitComma[1].prosody.speed, 0.001f)
        assertEquals(
            "których gęste korony rzucały głębokie cienie na kamienne schody.",
            splitComma[2].text,
        )
        assertEquals(300, splitComma[2].prosody.pauseAfterMs)

        // Długie pierwsze zdanie bez przecinka po 80. znaku -> podział na pierwszym spójniku po 80. znaku
        val conjOpening = "Wędrowiec szedł bardzo powoli szeroką kamienistą ścieżką wzdłuż zamarzniętego górskiego potoku oraz rozglądał się uważnie wokół gęstego lasu.\n"
        val splitConj = EmotionTextAnalyzer.analyze(conjOpening, paragraphPauseMs = 250)
        assertEquals(2, splitConj.size)
        assertEquals(
            "Wędrowiec szedł bardzo powoli szeroką kamienistą ścieżką wzdłuż zamarzniętego górskiego potoku",
            splitConj[0].text,
        )
        assertEquals(0, splitConj[0].prosody.pauseAfterMs)
        assertEquals("oraz rozglądał się uważnie wokół gęstego lasu.", splitConj[1].text)
        assertEquals(250, splitConj[1].prosody.pauseAfterMs)
    }

    @Test
    fun polishNormalizerHandlesSlashUnitPricesAcrossAllUnitsAndForms() {
        assertEquals(
            "jeden złoty dwadzieścia pięć groszy za kilogram",
            PolishTextNormalizer.normalize("1,25 zł/kg"),
        )
        assertEquals(
            "dwa złote pięćdziesiąt groszy za litr",
            PolishTextNormalizer.normalize("2,5 zł/l"),
        )
        assertEquals(
            "pięć złotych jeden grosz za sztukę",
            PolishTextNormalizer.normalize("5,01 zł/szt."),
        )
        assertEquals(
            "dwanaście złotych za metr kwadratowy i osiem złotych za metr sześcienny",
            PolishTextNormalizer.normalize("12 zł/m² i 8 zł/m³"),
        )
        assertEquals(
            "sto złotych za metr kwadratowy i pięćdziesiąt złotych za metr sześcienny",
            PolishTextNormalizer.normalize("100 zł/m2 i 50 zł/m3"),
        )
        assertEquals(
            "zero złotych osiemdziesiąt pięć groszy za kilowatogodzinę, cztery złote za dekagram, jeden złoty dwadzieścia groszy za gram, trzy złote za mililitr, siedem złotych za kilometr, dziewięć złotych za metr, dwa złote za centymetr",
            PolishTextNormalizer.normalize("0,85 zł/kWh, 4 zł/dag, 1,20 zł/g, 3 zł/ml, 7 zł/km, 9 zł/m, 2 zł/cm"),
        )
        assertEquals(
            "dwadzieścia dwa złote za osobę, trzydzieści złotych za osobę, dziewięćdziesiąt dziewięć złotych za miesiąc, osiemdziesiąt złotych za miesiąc, sto pięćdziesiąt złotych za dzień, dwieście złotych za dobę, czterdzieści pięć złotych za godzinę, sześćdziesiąt złotych za godzinę",
            PolishTextNormalizer.normalize("22 zł/os., 30 zł/osobę, 99 zł/msc., 80 zł/mies., 150 zł/dzień, 200 zł/dobę, 45 zł/godz., 60 zł/h"),
        )
        assertEquals(
            "Cena to dziesięć złotych za sztukę. To bardzo dobra oferta.",
            PolishTextNormalizer.normalize("Cena to 10 zł/szt. To bardzo dobra oferta."),
        )
    }

    @Test
    fun sonicProcessorZeroAllocationBypassAndThreadLocalReuseWorkCorrectly() {
        val bypassNeutral = SonicAudioProcessor(sampleRate = 24000, speed = 1.0f, volume = 1.0f, emotion = Emotion.NEUTRAL)
        assertTrue(bypassNeutral.isZeroAllocationBypass)

        val bypassEdge = SonicAudioProcessor(sampleRate = 24000, speed = 0.99f, volume = 1.01f, emotion = Emotion.JOY)
        assertTrue(bypassEdge.isZeroAllocationBypass)

        val floatChunk = floatArrayOf(0.25f, -0.5f, 0.75f, 0.0f)
        val bypassedFloat = bypassNeutral.processFloat(floatChunk)
        assertSame(floatChunk, bypassedFloat)

        val shortChunk = shortArrayOf(1200, -3400, 5600, 0)
        val bypassedShort = bypassNeutral.processShortBuffer(shortChunk)
        assertSame(shortChunk, bypassedShort)

        // Aktywny DSP poza zakresem bypassu
        val speedActive = SonicAudioProcessor(sampleRate = 24000, speed = 1.08f, volume = 1.0f, emotion = Emotion.ANGER)
        assertFalse(speedActive.isZeroAllocationBypass)
        val whisperActive = SonicAudioProcessor(sampleRate = 24000, speed = 1.0f, volume = 1.0f, emotion = Emotion.WHISPER)
        assertFalse(whisperActive.isZeroAllocationBypass)

        // Strumieniowy eksport bajtów PCM16 działa w trybie bypass i z aktywnym WSOLA
        var capturedBytes = 0
        val okBypass = bypassNeutral.processFloatToPcm16(floatChunk) { bytes, count ->
            capturedBytes = count
            assertEquals(8, count)
            // 0.25f * 32767 = 8192 -> little-endian (0x00, 0x20)
            val s0 = (bytes[0].toInt() and 0xFF) or (bytes[1].toInt() shl 8)
            assertTrue(abs(s0 - 8192) <= 1)
            true
        }
        assertTrue(okBypass)
        assertEquals(8, capturedBytes)
    }

    @Test
    fun audioFileExporterComputesAlignedSlicesAndMonotonicAacTimestamps() {
        assertEquals(96_000, AudioFileExporter.DEFAULT_AAC_BITRATE_BPS)
        assertEquals(1, AudioFileExporter.MONO_CHANNEL_COUNT)
        assertEquals("phonon-tts-audio.m4a", AudioFileExporter.DEFAULT_EXPORT_FILE_NAME)
        assertEquals("audio/mp4", AudioFileExporter.EXPORT_MIME_TYPE)

        // Monotoniczne znaczniki czasu PTS w mikrosekundach przy 24 kHz
        assertEquals(0L, AudioFileExporter.computePresentationTimeUs(0L, 24_000))
        assertEquals(500_000L, AudioFileExporter.computePresentationTimeUs(12_000L, 24_000))
        assertEquals(1_000_000L, AudioFileExporter.computePresentationTimeUs(24_000L, 24_000))

        // Wyrównanie bufora wejściowego PCM16 do parzystej liczby bajtów (2 bajty/próbka)
        assertEquals(4096, AudioFileExporter.alignedSliceLength(remainingBytes = 10_000, bufferCapacity = 4097))
        assertEquals(128, AudioFileExporter.alignedSliceLength(remainingBytes = 128, bufferCapacity = 4096))
        assertEquals(0, AudioFileExporter.alignedSliceLength(remainingBytes = 100, bufferCapacity = 1))
    }

    @Test
    fun quoteContinuityAndDialogueIsolationKeepInlineQuotesInSingleNarrationSegment() {
        val pressSentence = "Premier stwierdził, że „sytuacja jest stabilna” i zakończył konferencję."
        val pressSegments = EmotionTextAnalyzer.analyze(pressSentence)
        assertEquals(1, pressSegments.size)
        assertFalse(pressSegments[0].isDialogue)
        assertEquals(
            "Premier stwierdził, że sytuacja jest stabilna i zakończył konferencję.",
            PolishTextNormalizer.normalize(pressSegments[0].text),
        )

        val commaAfterQuote = "Minister powiedział, że „nie ma mowy o podwyżkach”, po czym wyszedł."
        val commaSegments = EmotionTextAnalyzer.analyze(commaAfterQuote)
        assertEquals(1, commaSegments.size)
        assertFalse(commaSegments[0].isDialogue)
        assertEquals(
            "Minister powiedział, że nie ma mowy o podwyżkach, po czym wyszedł.",
            PolishTextNormalizer.normalize(commaSegments[0].text),
        )

        val inlineExclamationInNarration = "Powiedział: „Tak. Zróbmy to.” i wyszedł."
        val inlineExclSegments = EmotionTextAnalyzer.analyze(inlineExclamationInNarration, headingPauseMs = 600)
        assertEquals(1, inlineExclSegments.size)
        assertFalse(inlineExclSegments[0].isDialogue)
        assertFalse(inlineExclSegments[0].isHeading)

        // Pełny akapit zaczynający się od cudzysłowu traktowany jest jako dialog z ciągłością po znakach w cudzysłowie
        val quotedDialogueExcl = "„Nie wierzę!” — krzyknął."
        val quotedDiagSegments = EmotionTextAnalyzer.analyze(quotedDialogueExcl)
        assertEquals(1, quotedDiagSegments.size)
        assertTrue(quotedDiagSegments[0].isDialogue)
        assertEquals(Emotion.ANGER, quotedDiagSegments[0].prosody.emotion)
        assertEquals("Nie wierzę! krzyknął.", PolishTextNormalizer.normalize(quotedDiagSegments[0].text))

        val quotedDialoguePeriod = "„Zrobimy to.” powiedział spokojnie."
        val quotedPeriodSegments = EmotionTextAnalyzer.analyze(quotedDialoguePeriod)
        assertEquals(1, quotedPeriodSegments.size)
        assertTrue(quotedPeriodSegments[0].isDialogue)
        assertEquals("Zrobimy to. powiedział spokojnie.", PolishTextNormalizer.normalize(quotedPeriodSegments[0].text))

        // Cudzysłów zamykający na końcu zdania nie powoduje traktowania akapitu jako nagłówka
        val endingQuoteParagraph = "Powiedział cicho: „Nie ma mowy.”\n"
        val endingQuoteSegments = EmotionTextAnalyzer.analyze(endingQuoteParagraph, headingPauseMs = 700, paragraphPauseMs = 250)
        assertEquals(1, endingQuoteSegments.size)
        assertFalse(endingQuoteSegments[0].isHeading)
        assertEquals(250, endingQuoteSegments[0].prosody.pauseAfterMs)
    }

    @Test
    fun footnotesAndOrnamentalSeparatorsFilterAndBackupSerializationWork() {
        val textWithFootnotes = "Pierwsze badanie[1] potwierdziło wyniki[23] sprzed dekady[przyp. tłum.]. Termin* oraz pojęcie** wyjaśniono dalej."
        assertEquals(
            "Pierwsze badanie potwierdziło wyniki sprzed dekady. Termin oraz pojęcie wyjaśniono dalej.",
            PolishTextNormalizer.normalize(textWithFootnotes, skipFootnotesAndSeparators = true),
        )
        assertTrue(
            PolishTextNormalizer.normalize("Badanie[1] trwa.", skipFootnotesAndSeparators = false).contains("jeden"),
        )

        val chapterWithSeparators = "Pierwszy akapit.\n***\nDrugi akapit.\n---\nTrzeci akapit."
        val filteredSegments = EmotionTextAnalyzer.analyze(
            rawText = chapterWithSeparators,
            paragraphPauseMs = 320,
            skipFootnotesAndSeparators = true,
        )
        assertEquals(3, filteredSegments.size)
        assertEquals("Pierwszy akapit.", filteredSegments[0].text)
        assertEquals(320, filteredSegments[0].prosody.pauseAfterMs)
        assertEquals("Drugi akapit.", filteredSegments[1].text)
        assertEquals(320, filteredSegments[1].prosody.pauseAfterMs)
        assertEquals("Trzeci akapit.", filteredSegments[2].text)

        val unfilteredSegments = EmotionTextAnalyzer.analyze(
            rawText = "Pierwszy akapit.\n***\nDrugi akapit.",
            paragraphPauseMs = 320,
            skipFootnotesAndSeparators = false,
        )
        assertEquals(3, unfilteredSegments.size)
        assertEquals("***.", unfilteredSegments[1].text)

        val backupDisabled = PhononBackupData(skipFootnotesAndSeparators = false)
        val parsedDisabled = PhononBackupData.fromJson(backupDisabled.toJsonString())
        assertFalse(parsedDisabled.skipFootnotesAndSeparators)

        val backupDefault = PhononBackupData()
        val parsedDefault = PhononBackupData.fromJson(backupDefault.toJsonString())
        assertTrue(parsedDefault.skipFootnotesAndSeparators)
    }

    @Test
    fun sleepTimerOptionsFormattingAndSegmentProgressDefaultsAreValid() {
        assertEquals(listOf(null, 15, 30, 45, 60), PhononReaderService.SLEEP_TIMER_OPTIONS_MINUTES)
        assertEquals(2000L, PhononReaderService.SLEEP_TIMER_FADE_OUT_MS)
        assertEquals("00:00", PhononReaderService.formatRemainingTime(0))
        assertEquals("00:00", PhononReaderService.formatRemainingTime(-5))
        assertEquals("15:00", PhononReaderService.formatRemainingTime(900))
        assertEquals("02:05", PhononReaderService.formatRemainingTime(125))

        val idleProgress = PlaybackSegmentProgress()
        assertEquals(0, idleProgress.currentIndex)
        assertEquals(0, idleProgress.totalCount)
        assertEquals("", idleProgress.currentText)
    }

    @Test
    fun expandedLoanwordDictionaryHandlesInflectionsAndProtectsPolishHomonyms() {
        // Odmiany po apostrofie, dywizie i łączone bezpośrednio
        assertEquals("Po apdejtu", PolishTextNormalizer.normalize("Po update'u"))
        assertEquals("Podczas strimingu oraz czytania njusletera.", PolishTextNormalizer.normalize("Podczas streamingu oraz czytania newslettera."))
        assertEquals("Kupił nowego Ajfona na Blek Frajdeju.", PolishTextNormalizer.normalize("Kupił nowego iPhone'a na Black Friday'u."))
        assertEquals("Zrobiła szybki mejkap i wyszła z mejkapem.", PolishTextNormalizer.normalize("Zrobiła szybki make-up i wyszła z make-upem."))
        assertEquals("Nowy spin-of oraz wcześniejsze spin-ofy.", PolishTextNormalizer.normalize("Nowy spin-off oraz wcześniejsze spin-offy."))
        assertEquals(
            "W prajm tajm pojawiły się fejk njusy i plot tłist w sołszal midiach.",
            PolishTextNormalizer.normalize("W prime time pojawiły się fake newsy i plot twist w social mediach."),
        )
        assertEquals(
            "Otwórz setings, sprawdź kukis, daszbord i bekap w klałdzie.",
            PolishTextNormalizer.normalize("Otwórz settings, sprawdź cookies, dashboard i backup w cloudzie."),
        )
        assertEquals(
            "Ten bag naprawiono przed diplojmentem, a kukis zapisano w brałzerze.",
            PolishTextNormalizer.normalize("Ten bug naprawiono przed deploymentem, a cookies zapisano w browserze."),
        )
        assertEquals(
            "Frilanser miał dedlajn, miting, brejnstorming i kouczing w kołorkingu.",
            PolishTextNormalizer.normalize("Freelancer miał deadline, meeting, brainstorming i coaching w coworkingu."),
        )

        // Ochrona polskich homonimów i nazw własnych (nie mogą zostać zamienione na anglicyzmy)
        val homonyms = "Nad Bugiem widać wiejskie chaty, duże sale, nową modę oraz starą ratę."
        assertEquals(homonyms, PolishTextNormalizer.normalize(homonyms))
    }

    @Test
    fun englishHeuristicTranscriberHandlesUnknownEnglishAndProtectsPolishWords() {
        // Słowa o cechach angielskich (zarówno bezpośrednio w transkryberze, jak i przez pełny normalizator)
        assertEquals("akszyn", EnglishHeuristicTranscriber.transcribeWord("action"))
        assertEquals("brajt", EnglishHeuristicTranscriber.transcribeWord("bright"))
        assertEquals("enof", EnglishHeuristicTranscriber.transcribeWord("enough"))
        assertEquals("szadoł", EnglishHeuristicTranscriber.transcribeWord("shadow"))
        assertEquals("łajt", EnglishHeuristicTranscriber.transcribeWord("white"))
        assertEquals("kłik", EnglishHeuristicTranscriber.transcribeWord("quick"))
        assertEquals("klikabl", EnglishHeuristicTranscriber.transcribeWord("clickable"))
        assertEquals("darknes", EnglishHeuristicTranscriber.transcribeWord("darkness"))
        assertEquals("gejt", EnglishHeuristicTranscriber.transcribeWord("gate"))
        assertEquals("lajn", EnglishHeuristicTranscriber.transcribeWord("line"))
        assertEquals("mołd", EnglishHeuristicTranscriber.transcribeWord("mode"))
        assertEquals("kjub", EnglishHeuristicTranscriber.transcribeWord("cube"))

        assertTrue(EnglishHeuristicTranscriber.shouldTranscribe("shadow"))
        assertTrue(EnglishHeuristicTranscriber.shouldTranscribe("clickable"))
        assertTrue(EnglishHeuristicTranscriber.shouldTranscribe("darkness"))
        assertTrue(EnglishHeuristicTranscriber.shouldTranscribe("debugging"))

        val mixed = "Włączył shadow i clickable darkness oraz bright mode."
        assertEquals("Włączył szadoł i klikabl darknes oraz brajt mołd.", PolishTextNormalizer.normalize(mixed))

        // Rodzime polskie słowa na białej liście ochronnej (w tym ch, sz, cz, rz, ea, -er, -ing)
        val polishWords = listOf(
            "chleb", "szkoła", "szkola", "czas", "rzecz", "wszystko", "jeszcze", "może", "moze",
            "rower", "numer", "teatr", "ocean", "przed", "Szwed", "trening", "parking", "chemia",
        )
        for (word in polishWords) {
            assertFalse("Nie powinien transkrybować polskiego słowa: $word", EnglishHeuristicTranscriber.shouldTranscribe(word))
        }
        val polishSentence = "Przed szkołą kupił chleb i pojechał na trening rowerem obok teatru nad ocean."
        assertEquals(polishSentence, PolishTextNormalizer.normalize(polishSentence))
    }

    @Test
    fun loanwordToggleCustomDictionaryProtectionAndBackupSerializationWork() {
        // Gdy przełącznik jest wyłączony, słowa angielskie pozostają bez transkrypcji słownikowej i heurystycznej
        assertEquals(
            "Nowy update, streaming i shadow w ustawieniach.",
            PolishTextNormalizer.normalize(
                "Nowy update, streaming i shadow w ustawieniach.",
                autoEnglishPronunciationEnabled = false,
            ),
        )

        // Własny słownik użytkownika ma pierwszeństwo przed regułami angielskimi
        val custom = mapOf("update" to "aktualizacja")
        assertEquals(
            "Pobierz aktualizacja oraz apgrejd.",
            PolishTextNormalizer.normalize(
                "Pobierz update oraz upgrade.",
                customDictionary = custom,
                autoEnglishPronunciationEnabled = true,
            ),
        )

        // Serializacja i deserializacja flagi autoEnglishPronunciationEnabled w kopii zapasowej JSON
        val backupDisabled = PhononBackupData(autoEnglishPronunciationEnabled = false)
        assertFalse(PhononBackupData.fromJson(backupDisabled.toJsonString()).autoEnglishPronunciationEnabled)

        val backupDefault = PhononBackupData()
        assertTrue(PhononBackupData.fromJson(backupDefault.toJsonString()).autoEnglishPronunciationEnabled)
    }
}
