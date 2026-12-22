package com.example

import com.example.phonon.EmotionTextAnalyzer
import com.example.phonon.PolishTextNormalizer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class PolishFixesUnitTest {
    private fun check(vararg cases: Pair<String, String>) {
        val failures = cases.mapNotNull { (input, expected) ->
            val actual = PolishTextNormalizer.normalize(input)
            if (actual == expected) null else "\n  '$input' -> '$actual' (oczekiwano '$expected')"
        }
        assertEquals("", failures.joinToString(""))
    }

    @Test
    fun polishWordsAreNeverReadAsEnglish() {
        for (text in listOf(
            "Ten wpis jest nieaktualny.", "Teatry i oceany.", "Idealnie, realizowali to.",
            "Poobiednia drzemka w zoo.", "Byli w Izraelu z Beata.", "Pojechał Volvo.",
        )) {
            check(text to text)
        }
        check("Zrobiłem update i backup." to "Zrobiłem apdejt i bekap.")
    }

    @Test
    fun noArtificialHesitation() {
        check(
            "Wiesz o tym?" to "Wiesz o tym?",
            "Słuchaj to ważne. Zaraz wracam." to "Słuchaj to ważne. Zaraz wracam.",
        )
    }

    @Test
    fun cardinalsAgreeInGenderAndCase() {
        check(
            "Mam 2 córki." to "Mam dwie córki.",
            "Czekałem 2 godziny." to "Czekałem dwie godziny.",
            "Ma 22 złotówki i 12 książek." to "Ma dwadzieścia dwie złotówki i dwanaście książek.",
            "Idę z 2 psami." to "Idę z dwoma psami.",
            "Mam 1 dziecko i 2 koty." to "Mam jedno dziecko i dwa koty.",
            "To 1 książka." to "To jedna książka.",
            "Mam 2 dzieci." to "Mam dwoje dzieci.",
            "Zajął 1 miejsce." to "Zajął pierwsze miejsce.",
        )
    }

    @Test
    fun groupedThousandsYearsAndFractions() {
        check(
            "Kosztuje 1 500 zł." to "Kosztuje tysiąc pięćset złotych",
            "Rok 2025 był dobry." to "Rok dwa tysiące dwudziesty piąty był dobry.",
            "od 2020 do 2024 r." to
                "od dwa tysiące dwudziestego do dwa tysiące dwudziestego czwartego roku.",
            "Dodaj 1/2 szklanki i 3/4 łyżeczki." to "Dodaj pół szklanki i trzy czwarte łyżeczki.",
            "Telefon: 600 123 456." to "Telefon: sześćset sto dwadzieścia trzy czterysta pięćdziesiąt sześć.",
        )
    }

    @Test
    fun abbreviationsDependOnContext() {
        check(
            "Ok. Zrobię to." to "Okej. Zrobię to.",
            "Mam ok. 5 minut." to "Mam około pięć minut.",
            "Mam kilka par. Potem wyszedł." to "Mam kilka par. Potem wyszedł.",
            "Zobacz par. 5." to "Zobacz paragraf pięć.",
            "Lubię to itp. Potem poszedłem." to "Lubię to i tym podobne. Potem poszedłem.",
            "Koty, psy itd." to "Koty, psy i tak dalej.",
        )
    }

    @Test
    fun timesAndScores() {
        check(
            "Jest 17:30." to "Jest siedemnasta trzydzieści.",
            "Wynik 3:1." to "Wynik trzy do jednego.",
            "godz. 8:00-16:00" to "godziny od ósmej do szesnastej",
            "Godz. 8.00-16.00" to "Godziny od ósmej do szesnastej",
            "Przyjdź o godz. 10." to "Przyjdź o godzinie dziesiątej.",
        )
    }

    @Test
    fun hardWrappedLinesAreJoinedButListsStay() {
        val wrapped = "To jest bardzo długie zdanie, które w pliku PDF zostało\nzłamane na dwie linie."
        assertEquals(
            listOf("To jest bardzo długie zdanie, które w pliku PDF zostało złamane na dwie linie."),
            EmotionTextAnalyzer.analyze(wrapped).map { it.text },
        )
        assertEquals(3, EmotionTextAnalyzer.analyze("Lista zakupów:\nmleko\nchleb").size)
    }

    @Test
    fun englishPhrasesAreTranscribed() {
        check(
            "Powiedział thank you i wyszedł." to "Powiedział fenk ju i wyszedł.",
            "See you tomorrow!" to "Si ju tumoroł!",
            "I love you, mówiła." to "Aj low ju, mówiła.",
            "Kup coffee to go." to "Kup kofi tu goł.",
            "Hello, jak się masz?" to "Heloł, jak się masz?",
        )
    }

    @Test
    fun englishPhraseDetectionLeavesPolishAlone() {
        for (text in listOf(
            "No to do domu.", "To on i my.", "A to man.", "Daj mi to, bo on go ma.",
            "No problem, to list do pana.", "Most na Wiśle.", "Sam pan to wie.", "I to by było na tyle.",
        )) {
            check(text to text)
        }
    }

    @Test
    fun scalesDaySpansAndContractions() {
        check(
            "Mam 2 tys. zł." to "Mam dwa tysiące złotych.",
            "Zarobił 5 mln." to "Zarobił pięć milionów.",
            "Od 2 do 4 maja." to "Od drugiego do czwartego maja.",
            "Let's go, kochanie." to "Lets goł, kochanie.",
            "To all inclusive." to "To ol inkluziw.",
        )
    }

    @Test
    fun masculinePersonalNounsTakeGenitiveNumeral() {
        check(
            "Ma 3 synów." to "Ma trzech synów.",
            "Przyszło 2 młodych mężczyzn." to "Przyszło dwóch młodych mężczyzn.",
            "Przyszło 2 naszych młodych mężczyzn." to "Przyszło dwóch naszych młodych mężczyzn.",
            "Było tam 5 policjantów." to "Było tam pięciu policjantów.",
            "Czekało 22 pasażerów." to "Czekało dwudziestu dwóch pasażerów.",
            "Czekało 21 pasażerów." to "Czekało dwudziestu jeden pasażerów.",
        )
    }

    @Test
    fun foreignSurnamesAreReadPhonetically() {
        check(
            "Elon Musk i agenci Mulder oraz Scully." to "Ilon Mask i agenci Malder oraz Skali.",
            "Widziałem Muska z Mulderem." to "Widziałem Maska z Malderem.",
            "Wiatr muska jej włosy." to "Wiatr muska jej włosy.",
        )
    }

    @Test
    fun interruptionResumesOnlyWhatItPaused() {
        val policy = com.example.phonon.InterruptionPolicy()
        assertTrue(policy.onTransientLoss(isPaused = false))
        assertFalse(policy.onTransientLoss(isPaused = true))
        assertTrue(policy.onGain())
        assertFalse(policy.onGain())

        assertFalse(policy.onTransientLoss(isPaused = true)) // pauza użytkownika
        assertFalse(policy.onGain())

        policy.onTransientLoss(isPaused = false)
        policy.cancelAutoResume() // odłączone słuchawki
        assertFalse(policy.onGain())
    }

    @Test
    fun emotionClassifierAvoidsFalseAlarms() {
        val c = com.example.phonon.EmotionTextAnalyzer::classifyEmotion
        val n = com.example.phonon.Emotion.NEUTRAL
        val anger = com.example.phonon.Emotion.ANGER
        val joy = com.example.phonon.Emotion.JOY
        assertEquals(n, c("NASA wystrzeliła nową rakietę."))
        assertEquals(n, c("Wynik jest dość dobry."))
        assertEquals(n, c("Zwróć uwagę na ten szczegół."))
        assertEquals(n, c("Pojechał ostro w prawo."))
        assertEquals(n, c("Nie kocham tej pracy."))
        assertEquals(n, c("Hmm... może tak."))
        assertEquals(n, c("Dzisiaj mamy ładną pogodę!"))
        assertEquals(joy, c("Hej!"))
        assertEquals(joy, c("Super, udało się!"))
        assertEquals(anger, c("Stój!"))
        assertEquals(anger, c("Uwaga! Natychmiast stąd wyjdź!"))
        assertEquals(anger, c("Mam tego dość!!"))
        assertEquals(anger, c("TO JEST NIEDOPUSZCZALNE!"))
        assertEquals(anger, c("Czy ty oszalałeś?! WYNOŚ SIĘ"))
    }

    @Test
    fun decadesUsePluralOrdinalForms() {
        check(
            "w latach 70." to "w latach siedemdziesiątych.",
            "w latach 70. powstał film." to "w latach siedemdziesiątych powstał film.",
            "Lata 80. to ciekawy czas." to "Lata osiemdziesiąte to ciekawy czas.",
            "z lat 90." to "z lat dziewięćdziesiątych.",
            "w latach 70. i 80." to "w latach siedemdziesiątych i osiemdziesiątych.",
            "w latach 70–80" to "w latach siedemdziesiątych do osiemdziesiątych",
            "w latach 20. XX wieku" to "w latach dwudziestych dwudziestego wieku",
            "od lat 80. do 90." to "od lat osiemdziesiątych do dziewięćdziesiątych.",
            "w latach 1939–1945" to
                "w latach tysiąc dziewięćset trzydzieści dziewięć do tysiąc dziewięćset czterdzieści pięć",
        )
    }

    @Test
    fun genitiveContextNumeralsAgree() {
        check(
            "Analiza 141 gatunków" to "Analiza stu czterdziestu jeden gatunków",
            "około 50 osobników" to "około pięćdziesięciu osobników",
            "poniżej 50 osobników" to "poniżej pięćdziesięciu osobników",
            "powyżej 200 gatunków" to "powyżej dwustu gatunków",
            "z 23 osobników" to "z dwudziestu trzech osobników",
            "do ponad 1600 obecnie" to "do ponad tysiąca sześciuset obecnie",
            "z około 100 osobników do około 400" to "z około stu osobników do około czterystu",
            "do około 400." to "do około czterystu.",
            "Analiza 2." to "Analiza dwa.",
            "Mam ok. 5 minut." to "Mam około pięć minut.",
        )
    }

    @Test
    fun versionNumbersReadWithDotInsteadOfDecimalFraction() {
        check(
            "GPT-6.3 Astra" to "gie-pe-te sześć kropka trzy Astra",
            "iOS 18.2" to "aj-o-es osiemnaście kropka dwa",
            "Android 15.1" to "Android piętnaście kropka jeden",
            "Claude 3.5" to "Klod trzy kropka pięć",
            "Gemini 2.5" to "Dżeminaj dwa kropka pięć",
            "wersja 2.4." to "wersja dwa kropka cztery.",
            "ver. 2.04" to "wersja dwa kropka zero cztery",
            "v2.4" to "wersja dwa kropka cztery",
            "v1.2.3" to "wersja jeden kropka dwa kropka trzy",
            "3.5" to "trzy i pięć dziesiątych",
        )
    }

    @Test
    fun shaderAndPremierePronunciationsAvoidPolishCollisions() {
        check(
            "Modele, shadery i dźwięki." to "Modele, szejdery i dźwięki.",
            "Ten shader i shaderów oraz shaderem." to "Ten szejder i szejderów oraz szejderem.",
            "Adobe Premiere Pro" to "Adobe Primjer Pro",
            "Ostatnia premiera filmu i premier rządu." to "Ostatnia premiera filmu i premier rządu.",
            "Po premierze oraz z premierem." to "Po premierze oraz z premierem.",
        )
    }

    @Test
    fun samplingTemperatureResolutionAndBounds() {
        val temp = com.example.phonon.SamplingTemperature

        assertEquals(0.30f, temp.resolve(30, dynamicEnabled = false, autoProsodyEnabled = true, 100, com.example.phonon.Emotion.JOY, isDialogue = true), 0.001f)
        assertEquals(0.30f, temp.resolve(30, dynamicEnabled = true, autoProsodyEnabled = false, 100, com.example.phonon.Emotion.JOY, isDialogue = true), 0.001f)
        assertEquals(0.30f, temp.resolve(30, dynamicEnabled = true, autoProsodyEnabled = true, 100, com.example.phonon.Emotion.NEUTRAL, isDialogue = false), 0.001f)
        assertEquals(0.40f, temp.resolve(30, dynamicEnabled = true, autoProsodyEnabled = true, 100, com.example.phonon.Emotion.NEUTRAL, isDialogue = true), 0.001f)
        assertEquals(0.45f, temp.resolve(30, dynamicEnabled = true, autoProsodyEnabled = true, 100, com.example.phonon.Emotion.QUESTION, isDialogue = false), 0.001f)
        assertEquals(0.60f, temp.resolve(30, dynamicEnabled = true, autoProsodyEnabled = true, 100, com.example.phonon.Emotion.JOY, isDialogue = true), 0.001f)
        assertEquals(0.25f, temp.resolve(30, dynamicEnabled = true, autoProsodyEnabled = true, 100, com.example.phonon.Emotion.WHISPER, isDialogue = false), 0.001f)
        assertEquals(0.45f, temp.resolve(30, dynamicEnabled = true, autoProsodyEnabled = true, 50, com.example.phonon.Emotion.JOY, isDialogue = true), 0.001f)
        assertEquals(1.00f, temp.resolve(90, dynamicEnabled = true, autoProsodyEnabled = true, 150, com.example.phonon.Emotion.ANGER, isDialogue = true), 0.001f)
        assertEquals(0.00f, temp.resolve(0, dynamicEnabled = true, autoProsodyEnabled = true, 100, com.example.phonon.Emotion.WHISPER, isDialogue = false), 0.001f)
        assertEquals("0.30", temp.format(30))
        assertEquals(35, temp.snapPercent(33))
    }

    @Test
    fun backupRoundTripPreservesSamplingTemperature() {
        val original = com.example.data.PhononBackupData(
            samplingTemperaturePercent = 55,
            dynamicTemperatureEnabled = true,
        )
        val decoded = com.example.data.PhononBackupData.fromJson(original.toJsonString())
        assertEquals(55, decoded.samplingTemperaturePercent)
        assertTrue(decoded.dynamicTemperatureEnabled)

        val legacy = com.example.data.PhononBackupData.fromJson("""{"version": 1, "autoProsodyEnabled": true}""")
        assertEquals(30, legacy.samplingTemperaturePercent)
        assertFalse(legacy.dynamicTemperatureEnabled)
    }

    @Test
    fun voiceFileNamesAndHeadersAreValidated() {
        val v = com.example.phonon.VoiceFileUtils
        assertEquals("Moj glos", v.sanitizeName("Moj glos.safetensors"))
        assertEquals("zalotny_v2", v.sanitizeName("/storage/../zalotny_v2.SAFETENSORS"))
        assertEquals(null, v.sanitizeName("default.safetensors"))
        assertEquals(null, v.sanitizeName("...safetensors"))
        assertEquals(null, v.sanitizeName(null))

        fun file(headerJson: String, tail: Int = 16): ByteArray {
            val h = headerJson.toByteArray()
            val len = ByteArray(8) { i -> ((h.size.toLong() shr (8 * i)) and 0xFF).toByte() }
            return len + h + ByteArray(tail)
        }
        val good = file("""{"voice":{"dtype":"F32","shape":[1,4],"data_offsets":[0,16]}}""")
        assertTrue(v.looksLikeSafetensors(good.inputStream(), good.size.toLong()))
        val noDtype = file("""{"x":1}""")
        assertFalse(v.looksLikeSafetensors(noDtype.inputStream(), noDtype.size.toLong()))
        val text = "To na pewno nie jest głos, tylko zwykły tekst.".toByteArray()
        assertFalse(v.looksLikeSafetensors(text.inputStream(), text.size.toLong()))
        val truncated = good.copyOf(20)
        assertFalse(v.looksLikeSafetensors(truncated.inputStream(), good.size.toLong()))
    }

    @Test
    fun quotedTitleIsNarratorButQuotedSpeechIsDialogue() {
        val title = EmotionTextAnalyzer.analyze("„Frisco King”\n\n„Frisco King” to serial, który wraca do znajomego schematu.")
        assertEquals(false, title.any { it.isDialogue })
        val titleWithLaterQuote = EmotionTextAnalyzer.analyze("„Frisco King” to serial o „rodzinie”.")
        assertEquals(false, titleWithLaterQuote.any { it.isDialogue })
        val speech = EmotionTextAnalyzer.analyze("„Chodź tu!” — rzekł stary.")
        assertEquals(true, speech.all { it.isDialogue })
        val whole = EmotionTextAnalyzer.analyze("„Nie wiem, co robić.”")
        assertEquals(true, whole.all { it.isDialogue })
    }

    @Test
    fun numberedLabelsAreNotDeclinedButCountedNounsAre() {
        check(
            "Próbka 2 brzmi bardzo dobrze." to "Próbka dwa brzmi bardzo dobrze.",
            "Próbka 3 jest gotowa." to "Próbka trzy jest gotowa.",
            "Analiza 2 wykazała różnice." to "Analiza dwa wykazała różnice.",
            "Liczba 15 wzrosła." to "Liczba piętnaście wzrosła.",
            "Analiza 141 gatunków wykazała różnice." to "Analiza stu czterdziestu jeden gatunków wykazała różnice.",
            "Analiza 10 firm wykazała różnice." to "Analiza dziesięciu firm wykazała różnice.",
            "Liczba 5 miast wzrosła." to "Liczba pięciu miast wzrosła.",
            "Liczba 15 osób wzrosła." to "Liczba piętnastu osób wzrosła.",
            "Po 10 latach wrócił." to "Po dziesięciu latach wrócił.",
            "Po 1000 latach wrócił." to "Po tysiącu latach wrócił.",
            "W 2000 miejscach było czysto." to "W dwóch tysiącach miejscach było czysto.",
            "W 5 minutach dojedziesz." to "W pięciu minutach dojedziesz.",
            "Badanie 12 pacjentów trwało rok." to "Badanie dwunastu pacjentów trwało rok.",
        )
    }

    @Test
    fun compoundConjunctionsAreNotSplitInFastFirstChunk() {
        val text = "Piotr Parzyszek odchodzi z KuPS\n\nKuPS rozwiązało kontrakt z Piotrem Parzyszkiem, mimo że umowa miała obowiązywać do czerwca 2027 roku."
        val segments = EmotionTextAnalyzer.analyze(text, batchNeutralSentences = false)
        assertTrue(segments.size >= 2)
        assertFalse(
            "Nie wolno rozdzielać 'mimo' i 'że': ${segments.map { it.text }}",
            segments.any { it.text.trimEnd().endsWith("mimo") || it.text.trimStart().startsWith("że ") },
        )

        val withComma = "Piotr Parzyszek odchodzi z KuPS\n\nKuPS rozwiązało kontrakt z Piotrem Parzyszkiem, mimo, że umowa miała obowiązywać do czerwca 2027 roku."
        val commaSegments = EmotionTextAnalyzer.analyze(withComma, batchNeutralSentences = false)
        assertFalse(
            "Nie wolno rozdzielać 'mimo,' i 'że': ${commaSegments.map { it.text }}",
            commaSegments.any { it.text.trimEnd().endsWith("mimo,") || it.text.trimStart().startsWith("że ") },
        )
    }

    @Test
    fun inquitDashUsesLightCommaPauseInsteadOfEllipsis() {
        assertEquals("O, to ciekawe, stwierdziła.", PolishTextNormalizer.normalize("— O, to ciekawe — stwierdziła."))
        assertEquals("Serio, potwierdziłem.", PolishTextNormalizer.normalize("— Serio — potwierdziłem."))
        assertEquals("O, to ciekawe, stwierdziła.", PolishTextNormalizer.normalize("„O, to ciekawe” — stwierdziła."))
        // Zwykły myślnik wtrącenia w narracji pozostaje bez zmian
        assertEquals("To było niezwykłe... wręcz niemożliwe.", PolishTextNormalizer.normalize("To było niezwykłe — wręcz niemożliwe."))
    }

    @Test
    fun techUnitsAcronymsAndHyphenatedCompounds() {
        check(
            "24 TB" to "dwadzieścia cztery terabajty",
            "512 KB" to "pięćset dwanaście kilobajtów",
            "2 PB" to "dwa petabajty",
            "768 GB RAM" to "siedemset sześćdziesiąt osiem gigabajtów ram",
            "ekran OLED i dioda LED" to "ekran oled i dioda led",
            "Cloudflare Everywhere" to "Cloudflare Ewriłer",
        )
        val core = PolishTextNormalizer.normalize("serwer z 192-rdzeniowym procesorem")
        assertFalse("Nie wolno odmieniać 192 w złożeniu przymiotnikowym: $core", core.contains("stu dziewięćdziesięciu dwóch"))
        assertTrue(core.contains("stodziewięćdziesięciodwurdzeniowym"))
    }

    @Test
    fun genitiveUnitsAndNumberAdjectiveCompounds() {
        check(
            "Dysk do 2 TB miejsca." to "Dysk do dwóch terabajtów miejsca.",
            "Z 24 TB danych." to "Z dwudziestu czterech terabajtów danych.",
            "Poniżej 50 GB." to "Poniżej pięćdziesięciu gigabajtów.",
            "Bez 1 GB." to "Bez jednego gigabajta.",
            "Opóźnienie poniżej 1 ms." to "Opóźnienie poniżej jednej milisekundy.",
            "Pamięć od 2 do 4 TB." to "Pamięć od dwóch do czterech terabajtów.",
            "Mamy 24 TB danych." to "Mamy dwadzieścia cztery terabajty danych.",
            "Procesor z 192-rdzeniowym układem." to "Procesor ze stodziewięćdziesięciodwurdzeniowym układem.",
            "Spacer z 7-letnim synem." to "Spacer z siedmioletnim synem.",
            "Film z 60-letnim aktorem." to "Film z sześćdziesięcioletnim aktorem.",
            "To 12-letni chłopiec i 3-letnie dziecko." to "To dwunastoletni chłopiec i trzyletnie dziecko.",
            "Stuletni dąb i 100-letni dąb." to "Stuletni dąb i stuletni dąb.",
            "Jest 64-rdzeniowy." to "Jest sześćdziesięcioczterordzeniowy.",
        )
    }

    @Test
    fun inflectedAndChainedVersionsReadWithDot() {
        check(
            "Linux 7.4 jest dostępny." to "Linuks siedem kropka cztery jest dostępny.",
            "Wraz z publikacją 7.4 rozpoczęło się." to "Wraz z publikacją siedem kropka cztery rozpoczęło się.",
            "Zmiany trafią do Linuksa 7.5." to "Zmiany trafią do Linuksa siedem kropka pięć.",
            "Wsparcie dla jąder 5.10 i 5.15." to "Wsparcie dla jąder pięć kropka dziesięć i pięć kropka piętnaście.",
            "Wsparcie dla jąder 5.10, 5.15 oraz 6.1." to "Wsparcie dla jąder pięć kropka dziesięć, pięć kropka piętnaście oraz sześć kropka jeden.",
            "W wydaniu 1.5 poprawiono błędy." to "W wydaniu jeden kropka pięć poprawiono błędy.",
            "Aktualizacja Androida 15.1 i Windowsa 11.2." to "Aktualizacja Androida piętnaście kropka jeden i Łindołsa jedenaście kropka dwa.",
            // Konteksty ilościowe/skalowane po "publikacją" / "wydaniu" pozostają ułamkami dziesiętnymi
            "Z publikacją 2.5 mln dokumentów." to "Z publikacją dwa i pięć dziesiątych miliona dokumentów.",
            "W wydaniu 1.5 km dalej." to "W wydaniu jeden przecinek pięć kilometra dalej.",
            "Wartość 5.10 bez kontekstu." to "Wartość pięć i dziesięć setnych bez kontekstu.",
        )
    }

    @Test
    fun exclamatoryDialogueGetsExpressiveLiftWithoutBreakingCalmTagsOrNarration() {
        val diag = EmotionTextAnalyzer.analyze("— Uważaj na te schody!").single()
        assertTrue(diag.isDialogue)
        assertEquals(com.example.phonon.Emotion.NEUTRAL, diag.prosody.emotion)
        assertEquals(EmotionTextAnalyzer.EXCLAMATION_DIALOGUE_SPEED, diag.prosody.speed, 0.001f)
        assertEquals(EmotionTextAnalyzer.EXCLAMATION_DIALOGUE_VOLUME, diag.prosody.volume, 0.001f)

        val calmTagged = EmotionTextAnalyzer.analyze("[spokojnie] — Uważaj na te schody!").single()
        assertEquals(1.00f, calmTagged.prosody.speed, 0.001f)
        assertEquals(1.00f, calmTagged.prosody.volume, 0.001f)

        val narration = EmotionTextAnalyzer.analyze("Dzisiaj mamy ładną pogodę!").single()
        assertFalse(narration.isDialogue)
        assertEquals(1.00f, narration.prosody.speed, 0.001f)
        assertEquals(1.00f, narration.prosody.volume, 0.001f)

        val temp = com.example.phonon.SamplingTemperature
        assertEquals(
            0.55f,
            temp.resolve(30, dynamicEnabled = true, autoProsodyEnabled = true, 100, com.example.phonon.Emotion.NEUTRAL, isDialogue = true, hasExclamation = true),
            0.001f,
        )
        assertEquals(
            0.35f,
            temp.resolve(30, dynamicEnabled = true, autoProsodyEnabled = true, 100, com.example.phonon.Emotion.NEUTRAL, isDialogue = false, hasExclamation = true),
            0.001f,
        )
        // Dla jawnych emocji (ANGER/JOY/WHISPER) nie dublujemy delty wykrzyknika
        assertEquals(
            0.60f,
            temp.resolve(30, dynamicEnabled = true, autoProsodyEnabled = true, 100, com.example.phonon.Emotion.ANGER, isDialogue = true, hasExclamation = true),
            0.001f,
        )
        assertEquals(
            0.35f,
            temp.resolve(30, dynamicEnabled = true, autoProsodyEnabled = true, 100, com.example.phonon.Emotion.WHISPER, isDialogue = true, hasExclamation = true),
            0.001f,
        )
    }
}
