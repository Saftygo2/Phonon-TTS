package com.example.phonon

/**
 * Kompleksowy normalizator języka polskiego uruchamiany przed natywnym `ptts-ffi`.
 *
 * Moduły uruchamiane są w ściśle określonej kolejności:
 * 0. Własny słownik wymowy użytkownika (dopasowanie całych słów na samym początku)
 * 1. [WebAndSymbolNormalizer] — linki URL, e-maile, waluty symboliczne i symbole specjalne
 * 2. [DateAndNumberNormalizer] — daty DD.MM.RRRR, dni z miesiącem, lata z `r.`/`roku`, godziny HH:MM
 * 3. [RomanNumeralNormalizer] — liczby rzymskie I–XXX w kontekście gramatycznym
 * 4. [PrepositionalOrdinalNormalizer] — liczebniki porządkowe po przyimkach (miejscownik i dopełniacz)
 * 5. [OrdinalNumberNormalizer] — liczebniki porządkowe 1–999 z kropką i bez kropki
 * 6. [CodeAndDesignationNormalizer] + [UnitAndCurrencyNormalizer] + [MathAndRangeNormalizer] — kody, jednostki, ułamki, zakresy i liczby ujemne
 * 7. [AbbreviationExpander] — skróty redakcyjne, prasowe, urzędowe i tytuły
 * 8. [AcronymNormalizer] + [LoanwordPhoneticNormalizer] — skrótowce oraz fonetyka nazw obcych
 * 9. [DashAndPauseNormalizer] + czyszczenie sierot typograficznych i wielokrotnych spacji
 */
object PolishTextNormalizer {
    private val MULTI_SPACE_REGEX = Regex("[ \\t\\u00A0\\u202F\\u2007\\u200B]+")
    private val ORPHAN_CONJUNCTION_REGEX = Regex("""(?<![\p{L}\d-])([wziaouWZIAOU])\s+(?=\S)""")
    private val ORNAMENTAL_SEPARATOR_LINE_REGEX = Regex("""^[ \t]*(?:[-—–*=~•][ \t]*){3,}$""", RegexOption.MULTILINE)
    private val BRACKET_NUMERIC_FOOTNOTE_REGEX = Regex("""\[[0-9]{1,3}\]""")
    private val BRACKET_PRZYP_FOOTNOTE_REGEX = Regex("""\[przyp\.[^\]]*\]""", RegexOption.IGNORE_CASE)
    private val TRAILING_WORD_ASTERISK_REGEX = Regex("""(?<=[\p{L}])\*+""")
    private val QUOTE_CHARS_REGEX = Regex("""[„”«»"]""")
    private val SPACE_BEFORE_PUNCT_CLEANUP_REGEX = Regex("""[ \t]+([.,!?;:])""")

    fun normalize(
        text: String,
        customDictionary: Map<String, String> = emptyMap(),
        skipFootnotesAndSeparators: Boolean = true,
        autoEnglishPronunciationEnabled: Boolean = true,
    ): String {
        if (text.isBlank()) return text
        var result = if (skipFootnotesAndSeparators) {
            stripFootnotesAndSeparators(text)
        } else {
            text
        }
        if (result.isBlank()) return ""
        val customProtectedWords = buildCustomProtectedWords(customDictionary)
        result = applyCustomDictionary(result, customDictionary)
        result = PolishContextFixes.beforeNumbers(result)
        result = UnitAndCurrencyNormalizer.normalizeUnitPrices(result)
        result = WebAndSymbolNormalizer.normalize(result)
        result = DateAndNumberNormalizer.normalize(result)
        result = PolishContextFixes.afterDates(result)
        result = RomanNumeralNormalizer.normalize(result)
        result = PrepositionalOrdinalNormalizer.normalize(result)
        result = OrdinalNumberNormalizer.normalize(result)
        result = CodeAndDesignationNormalizer.normalize(result)
        result = UnitAndCurrencyNormalizer.normalizeUnitsAndCurrencies(result)
        result = MathAndRangeNormalizer.normalize(result)
        result = PolishContextFixes.beforeStandaloneNumbers(result)
        result = UnitAndCurrencyNormalizer.normalizeStandaloneNumbers(result)
        result = AbbreviationExpander.normalize(result)
        result = AcronymNormalizer.normalize(result)
        result = com.example.phonon.LoanwordPhoneticNormalizer.normalize(
            text = result,
            autoEnglishEnabled = autoEnglishPronunciationEnabled,
            protectedWords = customProtectedWords,
        )
        result = DashAndPauseNormalizer.normalize(result)
        result = ConversationalBreathAndPunctuationNormalizer.normalize(result)
        result = QUOTE_CHARS_REGEX.replace(result, "")
        result = SPACE_BEFORE_PUNCT_CLEANUP_REGEX.replace(result, "$1")
        result = ORPHAN_CONJUNCTION_REGEX.replace(result, "$1 ")
        return MULTI_SPACE_REGEX.replace(result, " ").trim()
    }

    private fun buildCustomProtectedWords(customDictionary: Map<String, String>): Set<String> {
        if (customDictionary.isEmpty()) return emptySet()
        val out = HashSet<String>(customDictionary.size * 2)
        for (value in customDictionary.values) {
            val trimmed = value.trim()
            if (trimmed.isEmpty()) continue
            out += trimmed.lowercase()
            for (token in trimmed.split(Regex("""[\s\-.,!?;:()\[\]"'„”«»]+"""))) {
                if (token.isNotBlank()) out += token.lowercase()
            }
        }
        return out
    }

    fun stripFootnotesAndSeparators(text: String): String {
        if (text.isBlank()) return text
        var res = ORNAMENTAL_SEPARATOR_LINE_REGEX.replace(text, "")
        res = BRACKET_NUMERIC_FOOTNOTE_REGEX.replace(res, "")
        res = BRACKET_PRZYP_FOOTNOTE_REGEX.replace(res, "")
        res = TRAILING_WORD_ASTERISK_REGEX.replace(res, "")
        res = SPACE_BEFORE_PUNCT_CLEANUP_REGEX.replace(res, "$1")
        return MULTI_SPACE_REGEX.replace(res, " ").trim()
    }

    fun applyCustomDictionary(text: String, customDictionary: Map<String, String>): String {
        if (text.isBlank() || customDictionary.isEmpty()) return text
        var result = text
        val entries = customDictionary.entries
            .mapNotNull { (rawKey, rawVal) ->
                val key = rawKey.trim()
                val value = rawVal.trim()
                if (key.isEmpty() || value.isEmpty()) null else key to value
            }
            .sortedByDescending { it.first.length }

        for ((key, phonetic) in entries) {
            val leftBoundary = if (key.first().isLetterOrDigit()) {
                """(?<![\p{L}\d])"""
            } else {
                """(?<=^|\s|[(\["'„—–-])"""
            }
            val rightBoundary = if (key.last().isLetterOrDigit()) {
                """(?![\p{L}\d])"""
            } else {
                """(?=$|\s|[.,!?;:)\]"'”»…—–-])"""
            }
            val regex = Regex(
                "$leftBoundary${Regex.escape(key)}$rightBoundary",
                RegexOption.IGNORE_CASE,
            )
            result = regex.replace(result) { phonetic }
        }
        return result
    }

    // -------------------------------------------------------------------------
    // 1. Adresy URL, e-maile, hashtagi i symbole specjalne
    // -------------------------------------------------------------------------
    object WebAndSymbolNormalizer {
        private val TLD_PHONETIC_MAP = mapOf(
            "pl" to "pe-el",
            "eu" to "e-u",
            "com" to "kom",
            "org" to "org",
            "net" to "net",
            "gov" to "gow",
            "edu" to "edu",
            "info" to "info",
            "io" to "aj-oł",
            "ai" to "ej-aj",
            "de" to "de-e",
            "uk" to "ju-kej",
            "cz" to "ce-zet",
            "sk" to "es-ka",
        )
        private val HOST_WITH_KNOWN_TLD_REGEX = Regex(
            """^(.+)\.(pl|eu|com|org|net|gov|edu|info|io|ai|de|uk|cz|sk)$""",
            RegexOption.IGNORE_CASE,
        )
        private val URL_REGEX = Regex(
            """(?<![\p{L}\d])((?:https?://|www\.)[^\s<>()\[\]{}"']+)""",
            RegexOption.IGNORE_CASE,
        )
        private val EMAIL_REGEX = Regex(
            """(?<![\p{L}\d])([A-Za-z0-9._%+-]+)@([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+)(?!\p{L})""",
        )
        private val BARE_DOMAIN_REGEX = Regex(
            """\b([a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)*)\.(pl|eu|com|org|net|gov|edu|info|io|ai|de|uk|cz|sk)\b(?:[/?][^\s<>()\[\]{}"']*)?""",
            RegexOption.IGNORE_CASE,
        )
        private val PREFIX_SYMBOL_CURRENCY_REGEX = Regex(
            """(?<![\p{L}\d])([€$£])(\d+(?:[.,]\d+)?)(?!\p{L})""",
        )
        private val KM2_REGEX = Regex("""(?<!\p{L})km²(?!\p{L})""")
        private val M2_REGEX = Regex("""(?<!\p{L})m²(?!\p{L})""")
        private val M3_REGEX = Regex("""(?<!\p{L})m³(?!\p{L})""")
        private val DEGREE_STANDALONE_REGEX = Regex("""°(?!\s*[CcFf]\b)""")
        private val SPACE_BEFORE_PUNCT_REGEX = Regex("""[ \t]+(\.(?!\.)|[,;!?)\]])""")

        private val STANDALONE_PLUS_SYMBOL_REGEX = Regex("""(?<!\d)\+|(?<=\d)\+(?=\d)""")

        fun normalize(text: String): String {
            var res = URL_REGEX.replace(text) { match ->
                normalizeUrlMatch(match.groupValues[1])
            }
            res = EMAIL_REGEX.replace(res) { match ->
                val local = match.groupValues[1]
                val domain = normalizeDomainHost(match.groupValues[2])
                "$local małpa $domain"
            }
            res = BARE_DOMAIN_REGEX.replace(res) { match ->
                normalizeUrlMatch(match.value)
            }
            res = PREFIX_SYMBOL_CURRENCY_REGEX.replace(res) { match ->
                val symbol = match.groupValues[1]
                val amount = match.groupValues[2]
                val currencyWord = when (symbol) {
                    "€" -> "euro"
                    "$" -> "dolarów"
                    "£" -> "funtów"
                    else -> symbol
                }
                "$amount $currencyWord"
            }
            res = KM2_REGEX.replace(res, " kilometrów kwadratowych ")
            res = M2_REGEX.replace(res, " metrów kwadratowych ")
            res = M3_REGEX.replace(res, " metrów sześciennych ")
            res = DEGREE_STANDALONE_REGEX.replace(res, " stopni ")
            res = STANDALONE_PLUS_SYMBOL_REGEX.replace(res, " plus ")
            res = res
                .replace("&", " i ")
                .replace("=", " równa się ")
                .replace("€", " euro ")
                .replace("$", " dolarów ")
                .replace("£", " funtów ")
                .replace("@", " małpa ")
                .replace("#", " hasztag ")
            return SPACE_BEFORE_PUNCT_REGEX.replace(res, "$1")
        }

        private fun normalizeDomainHost(host: String): String {
            val match = HOST_WITH_KNOWN_TLD_REGEX.matchEntire(host)
            if (match != null) {
                val prefix = match.groupValues[1].replace(".", " kropka ")
                val tld = match.groupValues[2].lowercase()
                val spokenTld = TLD_PHONETIC_MAP[tld] ?: tld
                return "$prefix kropka $spokenTld"
            }
            return host.replace(".", " kropka ")
        }

        private fun normalizeUrlMatch(rawWithPunct: String): String {
            var end = rawWithPunct.length
            while (end > 0 && rawWithPunct[end - 1] in charArrayOf('.', ',', '!', '?', ';', ':', ')', ']', '"', '\'', '…', '”', '»')) {
                end--
            }
            val rawUrl = rawWithPunct.substring(0, end)
            val trailingPunct = rawWithPunct.substring(end)
            val withoutProtocol = rawUrl.replace(Regex("""^https?://""", RegexOption.IGNORE_CASE), "")

            val slashIdx = withoutProtocol.indexOf('/')
            val queryIdx = withoutProtocol.indexOfAny(charArrayOf('?', '#'))
            val hostEnd = listOf(slashIdx, queryIdx).filter { it >= 0 }.minOrNull() ?: withoutProtocol.length
            val host = withoutProtocol.substring(0, hostEnd)
            val spokenHost = normalizeDomainHost(host)

            val spoken = if ('?' in withoutProtocol || '&' in withoutProtocol) {
                spokenHost
            } else {
                val path = if (slashIdx >= 0) withoutProtocol.substring(slashIdx).trimEnd('/') else ""
                if (path.isEmpty()) {
                    spokenHost
                } else {
                    val spokenPath = path
                        .replace(".", " kropka ")
                        .replace("/", " ukośnik ")
                    "$spokenHost$spokenPath"
                }
            }
            return "$spoken$trailingPunct"
        }
    }

    // -------------------------------------------------------------------------
    // 7. Skróty redakcyjne, prasowe, urzędowe i tytuły
    // -------------------------------------------------------------------------
    object AbbreviationExpander {
        // Najpierw skróty wielokropkowe, spółki i symbol §
        private val SECTION_SIGN_REGEX = Regex("""§\s*""")
        private val M_IN_REGEX = Regex("""(?<!\p{L})m\.in\.""", RegexOption.IGNORE_CASE)
        private val SP_Z_OO_REGEX = Regex(
            """(?<!\p{L})sp\.\s*z\s*o\.?\s*o\.?(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )
        private val SA_DOTTED_REGEX = Regex("""(?<!\p{L})S\.A\.(?!\p{L})""", RegexOption.IGNORE_CASE)
        private val SA_AFTER_COMPANY_REGEX = Regex(
            """(?<=(?:\p{Lu}[\p{L}\d.-]{0,30}|["»”])\s{1,3})SA(?!\p{L})""",
        )
        private val PROC_DOTTED_REGEX = Regex("""(?<!\p{L})proc\.(?!\p{L})""", RegexOption.IGNORE_CASE)
        private val PROC_AFTER_NUMBER_REGEX = Regex(
            """(?<!\p{L})(zero|jeden|dwa|trzy|cztery|pięć|sześć|siedem|osiem|dziewięć|dziesięć|\p{L}*naście|dwadzieścia|\p{L}*dzieści|\p{L}*dziesiąt|sto|dwieście|\p{L}*sta|\p{L}*set|tysiąc\p{L}*|milion\p{L}*|miliard\p{L}*|dziesiąt\p{L}*|setn\p{L}*|tysięczn\p{L}*)\s+(proc)(?!\p{L}|\.)""",
            RegexOption.IGNORE_CASE,
        )
        private val SCALED_ZLOTY_REGEX = Regex(
            """(?<!\p{L})(tysięcy|tysiąca|milionów|miliona|miliardów|miliarda)\s+zł\.?(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )
        private val P_N_E_REGEX = Regex("""(?<!\p{L})p\.\s*n\.\s*e\.?(?!\p{L})""", RegexOption.IGNORE_CASE)
        private val N_E_REGEX = Regex("""(?<!\p{L})n\.\s*e\.?(?!\p{L})""", RegexOption.IGNORE_CASE)

        // Skróty z obowiązkową kropką (dopasowanie niezależne od wielkości liter)
        private val DOTTED_ABBREVIATIONS: List<Pair<Regex, String>> = listOf(
            Regex("""(?<!\p{L})np\.""", RegexOption.IGNORE_CASE) to "na przykład",
            Regex("""(?<!\p{L})itd\.""", RegexOption.IGNORE_CASE) to "i tak dalej",
            Regex("""(?<!\p{L})itp\.""", RegexOption.IGNORE_CASE) to "i tym podobne",
            Regex("""(?<!\p{L})tzn\.""", RegexOption.IGNORE_CASE) to "to znaczy",
            Regex("""(?<!\p{L})tzw\.""", RegexOption.IGNORE_CASE) to "tak zwany",
            Regex("""(?<!\p{L})tj\.""", RegexOption.IGNORE_CASE) to "to jest",
            Regex("""(?<!\p{L})ws\.""", RegexOption.IGNORE_CASE) to "w sprawie",
            Regex("""(?<!\p{L})ds\.""", RegexOption.IGNORE_CASE) to "do spraw",
            Regex("""(?<!\p{L})bm\.""", RegexOption.IGNORE_CASE) to "bieżącego miesiąca",
            Regex("""(?<!\p{L})br\.""", RegexOption.IGNORE_CASE) to "bieżącego roku",
            Regex("""(?<!\p{L})ub\.""", RegexOption.IGNORE_CASE) to "ubiegłego",
            Regex("""(?<!\p{L})cz\.""", RegexOption.IGNORE_CASE) to "część",
            Regex("""(?<!\p{L})rozdz\.""", RegexOption.IGNORE_CASE) to "rozdział",
            Regex("""(?<!\p{L})ul\.""", RegexOption.IGNORE_CASE) to "ulica",
            Regex("""(?<!\p{L})al\.""", RegexOption.IGNORE_CASE) to "aleja",
            Regex("""(?<!\p{L})prof\.""", RegexOption.IGNORE_CASE) to "profesor",
            Regex("""(?<!\p{L})inż\.""", RegexOption.IGNORE_CASE) to "inżynier",
            Regex("""(?<!\p{L})św\.""", RegexOption.IGNORE_CASE) to "święty",
            Regex("""(?<!\p{L})gen\.""", RegexOption.IGNORE_CASE) to "generał",
            Regex("""(?<!\p{L})kpt\.""", RegexOption.IGNORE_CASE) to "kapitan",
            Regex("""(?<!\p{L})tys\.""", RegexOption.IGNORE_CASE) to "tysięcy",
        )

        // "pl." rozwijane na "plac" wyłącznie z obowiązkową kropką i przed nazwą własną od wielkiej litery
        private val PLAC_ABBREVIATION_REGEX = Regex("""(?<!\p{L})[Pp][Ll]\.\s+(?=[A-ZĄĆĘŁŃÓŚŹŻ])""")

        // Skróty występujące w Polsce z kropką lub bez kropki
        private val OPTIONAL_DOT_ABBREVIATIONS: List<Pair<Regex, String>> = listOf(
            Regex("""(?<!\p{L})pkt\.?(?!\p{L})""", RegexOption.IGNORE_CASE) to "punkt",
            Regex("""(?<!\p{L})dr\.?(?!\p{L})""", RegexOption.IGNORE_CASE) to "doktor",
            Regex("""(?<!\p{L})mgr\.?(?!\p{L})""", RegexOption.IGNORE_CASE) to "magister",
            Regex("""(?<!\p{L})płk\.?(?!\p{L})""", RegexOption.IGNORE_CASE) to "pułkownik",
            Regex("""(?<!\p{L})mln\.?(?!\p{L})""", RegexOption.IGNORE_CASE) to "milionów",
            Regex("""(?<!\p{L})mld\.?(?!\p{L})""", RegexOption.IGNORE_CASE) to "miliardów",
        )

        fun normalize(text: String): String {
            var res = SECTION_SIGN_REGEX.replace(text, "paragraf ")
            res = SP_Z_OO_REGEX.replace(res, "spółka z ograniczoną odpowiedzialnością")
            res = SA_DOTTED_REGEX.replace(res, "es-a")
            res = SA_AFTER_COMPANY_REGEX.replace(res, "es-a")
            res = M_IN_REGEX.replace(res) { match ->
                preserveLeadingCapital(match.value, "między innymi")
            }
            res = PROC_DOTTED_REGEX.replace(res) { match ->
                preserveLeadingCapital(match.value, "procent")
            }
            res = PROC_AFTER_NUMBER_REGEX.replace(res) { match ->
                "${match.groupValues[1]} ${preserveLeadingCapital(match.groupValues[2], "procent")}"
            }
            res = PLAC_ABBREVIATION_REGEX.replace(res) { match ->
                "${preserveLeadingCapital(match.value, "plac")} "
            }
            for ((regex, replacement) in DOTTED_ABBREVIATIONS) {
                res = regex.replace(res) { match ->
                    preserveLeadingCapital(match.value, replacement)
                }
            }
            for ((regex, replacement) in OPTIONAL_DOT_ABBREVIATIONS) {
                res = regex.replace(res) { match ->
                    preserveLeadingCapital(match.value, replacement)
                }
            }
            res = SCALED_ZLOTY_REGEX.replace(res) { match ->
                "${match.groupValues[1]} złotych"
            }
            res = P_N_E_REGEX.replace(res) { match ->
                val hasEndDot = match.value.endsWith(".") && isAtSentenceEnd(res, match.range.last + 1)
                if (hasEndDot) "przed naszą erą." else "przed naszą erą"
            }
            res = N_E_REGEX.replace(res) { match ->
                val hasEndDot = match.value.endsWith(".") && isAtSentenceEnd(res, match.range.last + 1)
                if (hasEndDot) "naszej ery." else "naszej ery"
            }
            return res
        }

        private fun isAtSentenceEnd(fullText: String, nextIndex: Int): Boolean {
            var idx = nextIndex
            while (idx < fullText.length && fullText[idx].isWhitespace()) idx++
            if (idx >= fullText.length) return false
            val next = fullText[idx]
            return next.isUpperCase() || next in charArrayOf('—', '–', '„', '"')
        }

        private fun preserveLeadingCapital(original: String, replacement: String): String {
            val firstLetter = original.firstOrNull { it.isLetter() }
            return if (firstLetter != null && firstLetter.isUpperCase()) {
                replacement.replaceFirstChar { it.uppercaseChar() }
            } else {
                replacement
            }
        }
    }

    // -------------------------------------------------------------------------
    // 3. Liczby rzymskie (I..XXX)
    // -------------------------------------------------------------------------
    object RomanNumeralNormalizer {
        private val ROMAN_AFTER_MASC_NOUN = Regex(
            """(?<!\p{L})(Rozdział|rozdz\.|Tom|Akt|Wiek|Punkt|pkt\.?|Numer)\s+([IVX]{1,6})(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        private val RULER_NAMES = listOf(
            "Jan", "Kazimierz", "Władysław", "Bolesław", "Zygmunt", "Henryk",
            "Karol", "Ludwik", "Piotr", "Paweł", "Benedykt", "Franciszek",
            "Mieszko", "Stanisław", "August", "Stefan", "Fryderyk", "Edward",
            "Jerzy", "Filip", "Aleksander", "Mikołaj", "Pius", "Leon", "Grzegorz",
            "Elżbieta", "Katarzyna",
        ).joinToString("|")

        private val ROMAN_AFTER_RULER = Regex(
            """(?<!\p{L})($RULER_NAMES)\s+([IVX]{1,6})(?!\p{L})""",
        )

        private val ROMAN_CENTURY = Regex(
            """(?:(?<=\s)|^)(?:(w|we|po|o|na|przy)\s+)?([IVX]{1,6})\s+(w\.|wiek|wieku)(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        private val FEM_NOUNS = "Część|Księga|Wojna|Wojnie|Wojny|Wojną|Klasa|Klasie|Klasy|Klasą|Liga|Lidze|Ligi|Ligą|Rzeczpospolita|Rzeczypospolitej|Rzeczpospolitą"

        private val ROMAN_BEFORE_FEM = Regex(
            """(?:(?<=\s)|^)(?:(w|we|o|po|na|przed|podczas|od|do)\s+)?([IVX]{1,6})\s+($FEM_NOUNS)(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        private val ROMAN_AFTER_FEM = Regex(
            """(?<!\p{L})(Część|cz\.|Księga|Klasa|Liga)\s+([IVX]{1,6})(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        fun normalize(text: String): String {
            var res = ROMAN_CENTURY.replace(text) { match ->
                val prep = match.groupValues[1]
                val roman = match.groupValues[2]
                val unit = match.groupValues[3]
                val n = parseRoman(roman) ?: return@replace match.value

                val unitLower = unit.lowercase()
                val ord = when {
                    prep.isNotEmpty() && unitLower != "wiek" ->
                        PolishNumberWords.ordinalMasculineLocative(n)
                    unitLower == "wiek" ->
                        PolishNumberWords.ordinalMasculineNominative(n)
                    else ->
                        PolishNumberWords.ordinalMasculineGenitive(n)
                }
                val outUnit = if (unitLower == "w.") "wieku" else unit
                val phrase = if (prep.isNotEmpty()) "$prep $ord $outUnit" else "$ord $outUnit"
                if (unitLower == "w." && isAtCenturySentenceEnd(text, match.range.last + 1)) {
                    "$phrase."
                } else {
                    phrase
                }
            }

            res = ROMAN_AFTER_MASC_NOUN.replace(res) { match ->
                val rawNoun = match.groupValues[1]
                val roman = match.groupValues[2]
                val n = parseRoman(roman) ?: return@replace match.value
                val noun = when (rawNoun.lowercase()) {
                    "rozdz." -> matchLeadingCase(rawNoun, "rozdział")
                    "pkt", "pkt." -> matchLeadingCase(rawNoun, "punkt")
                    else -> rawNoun
                }
                "$noun ${PolishNumberWords.ordinalMasculineNominative(n)}"
            }

            res = ROMAN_AFTER_RULER.replace(res) { match ->
                val ruler = match.groupValues[1]
                val roman = match.groupValues[2]
                val n = parseRoman(roman) ?: return@replace match.value
                "$ruler ${PolishNumberWords.ordinalMasculineNominative(n)}"
            }

            res = ROMAN_BEFORE_FEM.replace(res) { match ->
                val prep = match.groupValues[1]
                val roman = match.groupValues[2]
                val noun = match.groupValues[3]
                val n = parseRoman(roman) ?: return@replace match.value
                val ord = when (prep.lowercase()) {
                    "w", "we", "o", "po", "na", "od", "do", "podczas" ->
                        PolishNumberWords.ordinalFeminineOblique(n)
                    else ->
                        PolishNumberWords.ordinalFeminineNominative(n)
                }
                if (prep.isNotEmpty()) "$prep $ord $noun" else "$ord $noun"
            }

            res = ROMAN_AFTER_FEM.replace(res) { match ->
                val rawNoun = match.groupValues[1]
                val roman = match.groupValues[2]
                val n = parseRoman(roman) ?: return@replace match.value
                val noun = when (rawNoun.lowercase()) {
                    "cz." -> matchLeadingCase(rawNoun, "część")
                    else -> rawNoun
                }
                "$noun ${PolishNumberWords.ordinalFeminineNominative(n)}"
            }

            return res
        }

        private fun matchLeadingCase(original: String, expanded: String): String {
            return if (original.firstOrNull()?.isUpperCase() == true) {
                expanded.replaceFirstChar { it.uppercaseChar() }
            } else {
                expanded
            }
        }

        private fun isAtCenturySentenceEnd(fullText: String, nextIndex: Int): Boolean {
            var idx = nextIndex
            while (idx < fullText.length && fullText[idx].isWhitespace()) idx++
            if (idx >= fullText.length) return false
            val next = fullText[idx]
            return next.isUpperCase() || next in charArrayOf('—', '–', '„', '"')
        }

        fun parseRoman(token: String): Int? {
            if (token.isEmpty() || token != token.uppercase()) return null
            var total = 0
            var i = 0
            while (i < token.length) {
                val curr = romanCharVal(token[i]) ?: return null
                val next = if (i + 1 < token.length) romanCharVal(token[i + 1]) ?: return null else 0
                if (curr < next) {
                    total += (next - curr)
                    i += 2
                } else {
                    total += curr
                    i++
                }
            }
            if (total !in 1..30) return null
            // Weryfikacja kanoniczności zapisu (odrzuca np. "IIII", "IIX")
            return if (toCanonicalRoman(total) == token) total else null
        }

        private fun romanCharVal(c: Char): Int? = when (c) {
            'I' -> 1
            'V' -> 5
            'X' -> 10
            else -> null
        }

        private fun toCanonicalRoman(n: Int): String {
            var rem = n
            val sb = StringBuilder()
            while (rem >= 10) {
                sb.append('X')
                rem -= 10
            }
            when (rem) {
                9 -> sb.append("IX")
                in 5..8 -> {
                    sb.append('V')
                    repeat(rem - 5) { sb.append('I') }
                }
                4 -> sb.append("IV")
                in 1..3 -> repeat(rem) { sb.append('I') }
            }
            return sb.toString()
        }
    }

    // -------------------------------------------------------------------------
    // 3. Daty, lata, godziny i liczebniki porządkowe
    // -------------------------------------------------------------------------
    object DateAndNumberNormalizer {
        // Lata historyczne z "r. p.n.e." lub "r. n.e." po przyimkach miejscownika i dopełniacza
        private val ERA_YEAR_WITH_PREP_REGEX = Regex(
            """(?<![\p{L}\d])(w|we|po|przy|o|od|do|z|ze|około|ok\.|podczas|przed|za)\s+([1-9][0-9]{0,3})\s*r\.\s*(p\.?\s*n\.?\s*e\.?|n\.?\s*e\.?)(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        // Samodzielne lata historyczne z "r. p.n.e." lub "r. n.e." bez przyimka (mianownik -> "rok")
        private val ERA_YEAR_BARE_REGEX = Regex(
            """(?<![\p{L}\d])([1-9][0-9]{0,3})\s*r\.\s*(p\.?\s*n\.?\s*e\.?|n\.?\s*e\.?)(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        private val ERA_LOCATIVE_PREPS = setOf("w", "we", "po", "przy", "o")

        // DD.MM.RRRR (opcjonalnie " r." lub " roku")
        private val DATE_REGEX = Regex(
            """(?<!\d)(0?[1-9]|[12]\d|3[01])\.(0?[1-9]|1[0-2])\.(\d{4})(?:\s*(?:r\.|roku))?(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        // Rok z "r." lub "roku", z opcjonalnym przyimkiem
        private val YEAR_REGEX = Regex(
            """(?:(?<=\s)|^)(?:(w|we|po|o|na|przy|od|do|z|ze|bez|podczas|około)\s+)?(\d{4})\s*(?:r\.|roku)(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        // "roku 2025" / "w roku 2025"
        private val ROKU_YEAR_REGEX = Regex(
            """(?:(?<=\s)|^)(?:(w)\s+)?roku\s+(\d{4})(?!\p{L}|\d)""",
            RegexOption.IGNORE_CASE,
        )

        // Godziny: "o 14:30", "godz. 8:05", "o godz. 8:05", "od 9:00", "do 17:15"
        private val TIME_WITH_CONTEXT_REGEX = Regex(
            """(?:(?<=\s)|^)(?:(o|od|do|po|przed|około|koło)\s+)?(?:(godz\.?|godzina|godziny|godzinie)\s+)?([01]?\d|2[0-4]):([0-5]\d)(?!\p{L}|\d)""",
            RegexOption.IGNORE_CASE,
        )

        // Dni z nazwą miesiąca bez roku (np. "15 grudnia", "1. maja")
        private val DAY_MONTH_REGEX = Regex(
            """(?<![\p{L}\d.,–-])(0?[1-9]|[12]\d|3[01])\.?\s+(stycznia|lutego|marca|kwietnia|maja|czerwca|lipca|sierpnia|września|października|listopada|grudnia)(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        private val MONTHS_GENITIVE = arrayOf(
            "", "stycznia", "lutego", "marca", "kwietnia", "maja", "czerwca",
            "lipca", "sierpnia", "września", "października", "listopada", "grudnia",
        )

        fun normalize(text: String): String {
            var res = ERA_YEAR_WITH_PREP_REGEX.replace(text) { match ->
                val rawPrep = match.groupValues[1]
                val year = match.groupValues[2].toIntOrNull() ?: return@replace match.value
                val eraRaw = match.groupValues[3]
                val prepLower = rawPrep.lowercase()
                val prepOut = if (prepLower == "ok.") {
                    if (rawPrep.firstOrNull()?.isUpperCase() == true) "Około" else "około"
                } else {
                    rawPrep
                }
                val yearWord = if (prepLower in ERA_LOCATIVE_PREPS) {
                    PolishNumberWords.yearOrdinalLocative(year)
                } else {
                    PolishNumberWords.yearOrdinalGenitive(year)
                }
                val eraWord = expandEraToken(eraRaw)
                val phrase = "$prepOut $yearWord roku $eraWord"
                if (eraRaw.endsWith(".") && isAtSentenceEnd(text, match.range.last + 1)) {
                    "$phrase."
                } else {
                    phrase
                }
            }

            res = ERA_YEAR_BARE_REGEX.replace(res) { match ->
                val year = match.groupValues[1].toIntOrNull() ?: return@replace match.value
                val eraRaw = match.groupValues[2]
                val yearWord = PolishNumberWords.yearOrdinalNominative(year)
                val eraWord = expandEraToken(eraRaw)
                val phrase = "$yearWord rok $eraWord"
                if (eraRaw.endsWith(".") && isAtSentenceEnd(res, match.range.last + 1)) {
                    "$phrase."
                } else {
                    phrase
                }
            }

            res = DATE_REGEX.replace(res) { match ->
                val day = match.groupValues[1].toIntOrNull() ?: return@replace match.value
                val month = match.groupValues[2].toIntOrNull() ?: return@replace match.value
                val year = match.groupValues[3].toIntOrNull() ?: return@replace match.value
                val dayWord = PolishNumberWords.ordinalMasculineGenitive(day)
                val monthWord = MONTHS_GENITIVE.getOrElse(month) { return@replace match.value }
                val yearWord = PolishNumberWords.yearOrdinalGenitive(year)
                val hasTrailingSentenceDot = match.value.endsWith("r.", ignoreCase = true)
                val base = "$dayWord $monthWord $yearWord roku"
                // Zachowaj kropkę kończącą zdanie, jeśli "r." zamykało frazę na końcu zdania
                if (hasTrailingSentenceDot && isAtSentenceEnd(text, match.range.last + 1)) {
                    "$base."
                } else {
                    base
                }
            }

            res = YEAR_REGEX.replace(res) { match ->
                val prep = match.groupValues[1]
                val year = match.groupValues[2].toIntOrNull() ?: return@replace match.value
                if (year !in 1000..2999) return@replace match.value

                val prepLower = prep.lowercase()
                val yearWord = when (prepLower) {
                    "w", "we", "po", "o", "na", "przy" -> PolishNumberWords.yearOrdinalLocative(year)
                    else -> PolishNumberWords.yearOrdinalGenitive(year)
                }
                val phrase = if (prep.isNotEmpty()) "$prep $yearWord roku" else "$yearWord roku"
                val hasTrailingDot = match.value.endsWith("r.", ignoreCase = true)
                if (hasTrailingDot && isAtSentenceEnd(res, match.range.last + 1)) {
                    "$phrase."
                } else {
                    phrase
                }
            }

            res = ROKU_YEAR_REGEX.replace(res) { match ->
                val prep = match.groupValues[1]
                val year = match.groupValues[2].toIntOrNull() ?: return@replace match.value
                if (year !in 1000..2999) return@replace match.value
                if (prep.isNotEmpty()) {
                    "$prep roku ${PolishNumberWords.yearOrdinalLocative(year)}"
                } else {
                    "roku ${PolishNumberWords.yearOrdinalGenitive(year)}"
                }
            }

            res = TIME_WITH_CONTEXT_REGEX.replace(res) { match ->
                val prep = match.groupValues[1]
                val godzToken = match.groupValues[2]
                val hour = match.groupValues[3].toIntOrNull() ?: return@replace match.value
                val minute = match.groupValues[4].toIntOrNull() ?: return@replace match.value

                // Wymagaj kontekstu ("o"/"od"/"do"/"godz.") albo poprawnego zapisu 2-cyfrowego / wiodącego
                if (prep.isEmpty() && godzToken.isEmpty()) {
                    return@replace match.value
                }

                val useOblique = prep.isNotEmpty()
                val hourWord = if (prep.equals("przed", ignoreCase = true)) {
                    PolishNumberWords.ordinalUpTo999FeminineAccusative(hour)
                } else if (useOblique) {
                    PolishNumberWords.ordinalFeminineOblique(hour)
                } else {
                    PolishNumberWords.ordinalFeminineNominative(hour)
                }

                val minutePart = when {
                    minute == 0 -> ""
                    minute < 10 -> " zero ${PolishNumberWords.cardinalInt(minute)}"
                    else -> " ${PolishNumberWords.cardinalInt(minute)}"
                }

                val godzOut = when {
                    godzToken.isEmpty() -> ""
                    prep.lowercase() in setOf("o", "po", "przy") -> "godzinie "
                    prep.lowercase() in setOf("od", "do", "około", "koło") -> "godziny "
                    prep.lowercase() == "przed" -> "godziną "
                    else -> "godzina "
                }

                val prefix = if (prep.isNotEmpty()) "$prep " else ""
                "$prefix$godzOut$hourWord$minutePart"
            }

            res = DAY_MONTH_REGEX.replace(res) { match ->
                val day = match.groupValues[1].toIntOrNull() ?: return@replace match.value
                val month = match.groupValues[2]
                "${PolishNumberWords.ordinalMasculineGenitive(day)} $month"
            }

            return res
        }

        private fun expandEraToken(rawEra: String): String =
            if (rawEra.lowercase().startsWith("p")) "przed naszą erą" else "naszej ery"

        private fun isAtSentenceEnd(fullText: String, nextIndex: Int): Boolean {
            var idx = nextIndex
            while (idx < fullText.length && fullText[idx].isWhitespace()) idx++
            if (idx >= fullText.length) return false
            val next = fullText[idx]
            return next.isUpperCase() || next in charArrayOf('—', '–', '„', '"')
        }
    }

    // -------------------------------------------------------------------------
    // 4. Liczebniki porządkowe po przyimkach (Miejscownik i Dopełniacz)
    // -------------------------------------------------------------------------
    object PrepositionalOrdinalNormalizer {
        private val PREP_ORDINAL_REGEX = Regex(
            """(?<![\p{L}\d.,-])(w|we|na|po|przy|o|od|do|z|ze|bez|podczas|około)\s+([1-9][0-9]{0,2})\.?\s+([\p{L}]+)(?![.,]\d|\p{L}|\s*[–-]\s*\d)""",
            RegexOption.IGNORE_CASE,
        )

        private val LOCATIVE_PREPS = setOf("w", "we", "na", "po", "przy", "o")
        private val GENITIVE_PREPS = setOf("od", "do", "z", "ze", "bez", "podczas", "około")

        private val MASC_NEUTER_LOCATIVE_NOUNS = setOf(
            "roku", "wieku", "piętrze", "miejscu", "dniu", "miesiącu", "tygodniu",
            "odcinku", "sezonie", "rozdziale", "tomie", "punkcie", "etapie",
            "stopniu", "poziomie", "numerze", "biegu", "meczu", "secie", "kręgu",
            "rzędzie", "przystanku", "okrążeniu", "zadaniu", "pytaniu", "zdaniu",
            "wydaniu", "spotkaniu", "podejściu", "stuleciu", "tysiącleciu",
            "półroczu", "ćwierćwieczu", "województwie", "święcie", "oknie",
            "kilometrze", "metrze",
        )

        private val FEMININE_LOCATIVE_NOUNS = setOf(
            "wojnie", "stronie", "godzinie", "rocznicy", "linii", "lidze", "klasie",
            "edycji", "części", "minucie", "sekundzie", "serii", "rundzie", "turze",
            "połowie", "ćwiartce", "ulicy", "alei", "strefie", "kategorii",
            "pozycji", "nagrodzie", "lokacie", "zmianie", "próbie", "szansie",
            "gwiazdce",
        )

        private val MASC_NEUTER_GENITIVE_NOUNS = setOf(
            "dnia", "roku", "wieku", "miesiąca", "tygodnia", "odcinka", "sezonu",
            "rozdziału", "tomu", "punktu", "etapu", "stopnia", "poziomu", "numeru",
            "biegu", "meczu", "gola", "seta", "kręgu", "rzędu", "przystanku",
            "kilometra", "metra", "miejsca", "piętra", "okrążenia", "zadania",
            "pytania", "zdania", "wydania", "spotkania", "podejścia", "stulecia",
            "tysiąclecia", "półrocza", "ćwierćwiecza", "województwa", "święta",
            "okna", "razu",
        )

        private val FEMININE_GENITIVE_NOUNS = setOf(
            "klasy", "minuty", "sekundy", "godziny", "strony", "rocznicy", "edycji",
            "części", "ligi", "serii", "rundy", "tury", "połowy", "ćwiartki",
            "ulicy", "alei", "linii", "strefy", "kategorii", "pozycji", "nagrody",
            "lokaty", "zmiany", "próby", "szansy", "gwiazdki", "wojny",
        )

        fun normalize(text: String): String = PREP_ORDINAL_REGEX.replace(text) { match ->
            val prep = match.groupValues[1]
            val prepLower = prep.lowercase()
            val number = match.groupValues[2].toIntOrNull() ?: return@replace match.value
            if (number !in 1..999) return@replace match.value

            val noun = match.groupValues[3]
            val nounLower = noun.lowercase()

            val ordinalWord = when (prepLower) {
                in LOCATIVE_PREPS -> when (nounLower) {
                    in MASC_NEUTER_LOCATIVE_NOUNS -> PolishNumberWords.ordinalUpTo999MasculineLocative(number)
                    in FEMININE_LOCATIVE_NOUNS -> PolishNumberWords.ordinalUpTo999FeminineOblique(number)
                    else -> return@replace match.value
                }
                in GENITIVE_PREPS -> when (nounLower) {
                    in MASC_NEUTER_GENITIVE_NOUNS -> PolishNumberWords.ordinalUpTo999MasculineGenitive(number)
                    in FEMININE_GENITIVE_NOUNS -> PolishNumberWords.ordinalUpTo999FeminineOblique(number)
                    else -> return@replace match.value
                }
                else -> return@replace match.value
            }

            "$prep $ordinalWord $noun"
        }
    }

    // -------------------------------------------------------------------------
    // 5. Liczebniki porządkowe (1–999) w kontekście rzeczowników (mianownik/biernik)
    // -------------------------------------------------------------------------
    object OrdinalNumberNormalizer {
        enum class OrdinalGender {
            MASCULINE,
            FEMININE,
            FEMININE_ACCUSATIVE,
            NEUTER_OR_PLURAL,
            MASC_NEUTER_LOCATIVE,
            FEMININE_OBLIQUE,
        }

        private val ORDINAL_NOUN_REGEX = Regex(
            """(?<![\p{L}\d.,-])(?:(na|przez|za)\s+)?([1-9][0-9]{0,2})\.?\s+([\p{L}]+)(?![.,]\d|\p{L}|\s*[–-]\s*\d)""",
            RegexOption.IGNORE_CASE,
        )

        private val MASCULINE_NOUNS = setOf(
            "raz", "dzień", "rok", "wiek", "miesiąc", "tydzień", "odcinek", "sezon",
            "rozdział", "tom", "punkt", "etap", "stopień", "poziom", "numer", "bieg",
            "mecz", "gol", "set", "krąg", "rząd", "przystanek", "kilometr", "metr",
        )

        private val FEMININE_NOUNS = setOf(
            "rocznica", "edycja", "część", "strona", "minuta", "sekunda", "godzina",
            "klasa", "liga", "seria", "runda", "tura", "połowa", "ćwiartka", "ulica",
            "aleja", "linia", "strefa", "kategoria", "pozycja", "nagroda", "lokata",
            "zmiana", "próba", "szansa", "gwiazdka",
        )

        private val FEMININE_ACCUSATIVE_NOUNS = setOf(
            "rocznicę", "edycję", "minutę", "sekundę", "godzinę", "klasę", "ligę",
            "serię", "rundę", "turę", "połowę", "ćwiartkę", "ulicę", "aleję", "linię",
            "strefę", "kategorię", "pozycję", "nagrodę", "lokatę", "zmianę", "próbę",
            "szansę", "gwiazdkę",
        )

        private val NEUTER_OR_PLURAL_NOUNS = setOf(
            "urodziny", "imieniny", "miejsce", "piętro", "okrążenie", "zadanie",
            "pytanie", "zdanie", "wydanie", "spotkanie", "podejście", "stulecie",
            "tysiąclecie", "półrocze", "ćwierćwiecze", "województwo", "mistrzostwa",
            "igrzyska", "święto", "dziecko", "okno", "drzwi",
        )

        private val MASC_NEUTER_LOCATIVE_NOUNS = setOf(
            "dniu", "roku", "wieku", "miesiącu", "tygodniu", "odcinku", "sezonie",
            "rozdziale", "tomie", "punkcie", "etapie", "stopniu", "poziomie",
            "numerze", "biegu", "meczu", "secie", "kręgu", "rzędzie", "przystanku",
            "miejscu", "piętrze", "okrążeniu", "zadaniu", "pytaniu", "zdaniu",
            "wydaniu", "spotkaniu", "podejściu", "stuleciu", "tysiącleciu",
            "półroczu", "ćwierćwieczu", "województwie", "święcie", "oknie",
            "pokoleniu", "progu", "pułapie", "powiecie", "szczycie",
        )

        private val FEMININE_OBLIQUE_NOUNS = setOf(
            "rocznicy", "minucie", "sekundzie", "godzinie", "klasie", "lidze",
            "rundzie", "turze", "połowie", "ćwiartce", "strefie", "nagrodzie",
            "lokacie", "zmianie", "próbie", "gwiazdce", "stronie",
            "generacji", "kadencji", "kolejki", "kolejce", "wersji", "edycji",
            "sesji", "komisji", "dywizji", "brygady", "brygadzie", "armii",
            "dekady", "dekadzie", "kategorii", "pozycji", "alei", "ulicy",
            "dzielnicy", "gminy", "gminie", "próby", "szansy",
        )

        private val LABEL_NOUNS_BEFORE_CARDINAL: Set<String> =
            MASCULINE_NOUNS + FEMININE_NOUNS + NEUTER_OR_PLURAL_NOUNS + setOf(
                "tabela", "rysunek", "artykuł", "ustęp", "paragraf",
                "dział", "załącznik", "wykres", "schemat",
            )

        private val NON_NOUN_AFTER_DOT_STOPWORDS = setOf(
            "i", "oraz", "lub", "albo", "czy", "a", "ale", "lecz", "że", "bo", "gdy",
            "jak", "to", "jest", "był", "była", "było", "są", "będzie", "ma", "mają",
            "w", "we", "z", "ze", "na", "do", "od", "po", "o", "u", "za", "nad",
            "pod", "przed", "przez", "przy", "dla", "bez", "około", "proc", "tys",
            "mln", "mld", "zł", "gr",
        )

        private val FEMININE_OBLIQUE_SUFFIX_REGEX = Regex(
            """.*(?:cji|sji|zji|rii|nii|kii)$""",
        )

        fun normalize(text: String): String = ORDINAL_NOUN_REGEX.replace(text) { match ->
            val prep = match.groupValues[1]
            if (prep.isEmpty() && isPrecededByLabelNoun(text, match.range.first)) {
                return@replace match.value
            }
            val number = match.groupValues[2].toIntOrNull() ?: return@replace match.value
            if (number !in 1..999) return@replace match.value

            val hasDot = match.value.trimStart().drop(if (prep.isNotEmpty()) prep.length else 0).trimStart().let {
                val afterNum = it.dropWhile { ch -> ch.isDigit() }
                afterNum.startsWith(".")
            }

            val noun = match.groupValues[3]
            val nounLower = noun.lowercase()
            val gender = resolveGender(nounLower, prep.lowercase(), hasDot) ?: return@replace match.value

            val ordinalWord = when (gender) {
                OrdinalGender.MASCULINE -> PolishNumberWords.ordinalUpTo999Masculine(number)
                OrdinalGender.FEMININE -> PolishNumberWords.ordinalUpTo999Feminine(number)
                OrdinalGender.FEMININE_ACCUSATIVE -> PolishNumberWords.ordinalUpTo999FeminineAccusative(number)
                OrdinalGender.NEUTER_OR_PLURAL -> PolishNumberWords.ordinalUpTo999NeuterOrPlural(number)
                OrdinalGender.MASC_NEUTER_LOCATIVE -> PolishNumberWords.ordinalUpTo999MasculineLocative(number)
                OrdinalGender.FEMININE_OBLIQUE -> PolishNumberWords.ordinalUpTo999FeminineOblique(number)
            }
            if (prep.isNotEmpty()) "$prep $ordinalWord $noun" else "$ordinalWord $noun"
        }

        private fun isPrecededByLabelNoun(fullText: String, startIndex: Int): Boolean {
            var end = startIndex - 1
            while (end >= 0 && fullText[end].isWhitespace()) end--
            if (end < 0 || !fullText[end].isLetter()) return false
            var start = end
            while (start > 0 && fullText[start - 1].isLetter()) start--
            val prevWord = fullText.substring(start, end + 1).lowercase()
            return prevWord in LABEL_NOUNS_BEFORE_CARDINAL
        }

        private fun resolveGender(nounLower: String, prepLower: String, hasDot: Boolean): OrdinalGender? = when (nounLower) {
            in FEMININE_ACCUSATIVE_NOUNS -> OrdinalGender.FEMININE_ACCUSATIVE
            "część" -> if (prepLower in setOf("na", "przez", "za")) {
                OrdinalGender.FEMININE_ACCUSATIVE
            } else {
                OrdinalGender.FEMININE
            }
            in FEMININE_NOUNS -> OrdinalGender.FEMININE
            in MASCULINE_NOUNS -> OrdinalGender.MASCULINE
            in NEUTER_OR_PLURAL_NOUNS -> OrdinalGender.NEUTER_OR_PLURAL
            in MASC_NEUTER_LOCATIVE_NOUNS -> OrdinalGender.MASC_NEUTER_LOCATIVE
            in FEMININE_OBLIQUE_NOUNS -> OrdinalGender.FEMININE_OBLIQUE
            else -> if (hasDot && nounLower !in NON_NOUN_AFTER_DOT_STOPWORDS && FEMININE_OBLIQUE_SUFFIX_REGEX.matches(nounLower)) {
                OrdinalGender.FEMININE_OBLIQUE
            } else {
                null
            }
        }
    }

    // -------------------------------------------------------------------------
    // 6a. Kody i oznaczenia z myślnikiem lub plusem (przed regułą liczb ujemnych)
    // -------------------------------------------------------------------------
    object CodeAndDesignationNormalizer {
        private val COVID_19_REGEX = Regex("""(?<![\p{L}\d])COVID-19(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
        private val USB_C_REGEX = Regex("""(?<![\p{L}\d])USB-C(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
        private val F1_REGEX = Regex("""(?<![\p{L}\d])F1(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
        private val V8_REGEX = Regex("""(?<![\p{L}\d])V8(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
        private val KSEF_REGEX = Regex("""(?<![\p{L}\d])KSeF(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
        private const val VERSION_STRICT_PREFIX_PATTERN =
            """GPT|Claude|Gemini|Llama|Qwen|Mistral|DeepSeek|Grok|iOS|iPadOS|macOS|watchOS|tvOS|Android(?:a|owi|em|zie)?|Windows(?:a|owi|em|ie)?|Linux|Linuks(?:a|owi|em|ie)|Ubuntu|Python(?:a|owi|em|ie)?|Kotlin|Java|PHP|CUDA|DirectX|OpenGL|Vulkan|HTTP|TLS|USB|Bluetooth|Wi-Fi|HDMI|DisplayPort|API|SDK|Kernel(?:a|u|em)?|jądr(?:o|a|u|em|ze|ach|ami|om)|jąder|wersj(?:a|e|ę|i|ą|ach|ami|om)|ver\.?"""
        private const val VERSION_RELEASE_NOUN_PATTERN =
            """wydani(?:e|a|u|em|ach|ami|om)|publikacj(?:a|e|ę|i|ą|ach|ami|om)|gałęzią?|gałąź"""
        private const val VERSION_CHAIN_PATTERN =
            """\d+(?:\.\d+)+(?:\s*(?:,|oraz|i|lub|albo)\s*\d+(?:\.\d+)+)*"""
        private val VERSION_TOKEN_REGEX = Regex("""\d+(?:\.\d+)+""")
        private val VERSION_AFTER_PRODUCT_REGEX = Regex(
            """(?<![\p{L}\d])($VERSION_STRICT_PREFIX_PATTERN)\s*[-–]?\s*($VERSION_CHAIN_PATTERN)(?![\p{L}\d]|\.\d)""",
            RegexOption.IGNORE_CASE,
        )
        private val VERSION_AFTER_RELEASE_NOUN_REGEX = Regex(
            """(?<![\p{L}\d])($VERSION_RELEASE_NOUN_PATTERN)\s+($VERSION_CHAIN_PATTERN)(?![\p{L}\d]|\.\d)(?!\s*(?:tys\.?|mln\.?|mld\.?|milion\p{L}*|miliard\p{L}*|tysiąc\p{L}*|%|procent|zł|gr|km|cm|mm|kg|mg|TB|PB|GB|MB|KB|ms|°\s*C|℃))""",
            RegexOption.IGNORE_CASE,
        )
        private val VERSION_V_PREFIX_REGEX = Regex(
            """(?<![\p{L}\d])v(?:\.\s*|\s*)(\d+(?:\.\d+)+)(?![\p{L}\d]|\.\d)""",
            RegexOption.IGNORE_CASE,
        )
        private val MULTIDOT_VERSION_REGEX = Regex(
            """(?<![\p{L}\d.,])(\d+(?:\.\d+){2,})(?![\p{L}\d]|\.\d)""",
        )
        private val NUMBER_PLUS_REGEX = Regex("""(?<![\p{L}\d.,-])(\d+)\+(?!\d)""")

        fun normalize(text: String): String {
            var res = COVID_19_REGEX.replace(text, "kowid dziewiętnaście")
            res = USB_C_REGEX.replace(res, "u-es-be ce")
            res = F1_REGEX.replace(res, "ef jeden")
            res = V8_REGEX.replace(res, "fał osiem")
            res = KSEF_REGEX.replace(res, "ka-sef")
            res = VERSION_AFTER_PRODUCT_REGEX.replace(res) { match ->
                val rawPrefix = match.groupValues[1]
                val prefix = if (rawPrefix.lowercase().startsWith("ver")) {
                    if (rawPrefix.first().isUpperCase()) "Wersja" else "wersja"
                } else {
                    rawPrefix
                }
                "$prefix ${formatVersionChain(match.groupValues[2])}"
            }
            res = VERSION_AFTER_RELEASE_NOUN_REGEX.replace(res) { match ->
                "${match.groupValues[1]} ${formatVersionChain(match.groupValues[2])}"
            }
            res = VERSION_V_PREFIX_REGEX.replace(res) { match ->
                "wersja ${formatVersionNumber(match.groupValues[1])}"
            }
            res = MULTIDOT_VERSION_REGEX.replace(res) { match ->
                formatVersionNumber(match.groupValues[1])
            }
            res = NUMBER_PLUS_REGEX.replace(res) { match ->
                val n = match.groupValues[1].toLongOrNull() ?: return@replace match.value
                "${PolishNumberWords.cardinalLong(n)} plus"
            }
            return res
        }

        private fun formatVersionChain(raw: String): String =
            VERSION_TOKEN_REGEX.replace(raw) { formatVersionNumber(it.value) }

        private fun formatVersionNumber(raw: String): String =
            raw.split('.').joinToString(" kropka ") { part ->
                val leadingZeros = part.takeWhile { it == '0' }.length
                when {
                    leadingZeros == part.length -> List(part.length) { "zero" }.joinToString(" ")
                    leadingZeros > 0 -> {
                        val zeros = List(leadingZeros) { "zero" }.joinToString(" ")
                        val rest = part.drop(leadingZeros).toLongOrNull()
                        if (rest != null) "$zeros ${PolishNumberWords.cardinalLong(rest)}" else part
                    }
                    else -> part.toLongOrNull()?.let { PolishNumberWords.cardinalLong(it) } ?: part
                }
            }
    }

    // -------------------------------------------------------------------------
    // 6. Waluty, jednostki miary, ułamki dziesiętne, zakresy i liczby ujemne
    // -------------------------------------------------------------------------
    object UnitAndCurrencyNormalizer {
        private val UNIT_PRICE_REGEX = Regex(
            """(?<![\p{L}\d])(\d+)(?:[,.](\d{1,2}))?\s*zł\s*/\s*(kg|dag|g|ml|l|m2|m²|m3|m³|km|cm|m|szt\.?|osobę|os\.?|msc\.?|mies\.?|dzień|dobę|godz\.?|h|kWh)(?![\p{L}\d²³])""",
            RegexOption.IGNORE_CASE,
        )
        private val SCALED_CURRENCY_ZL_REGEX = Regex(
            """(?<!\p{L})(tysięcy|milionów|miliardów)\s+zł\.?(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )
        private val CURRENCY_ZL_REGEX = Regex(
            """(?<![\p{L}\d–-])(-?\d+(?:[.,]\d+)?)\s*zł\.?(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )
        private val CURRENCY_GR_REGEX = Regex(
            """(?<![\p{L}\d–-])(-?\d+(?:[.,]\d+)?)\s*gr\.?(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )
        private val PERCENT_REGEX = Regex("""(?<![\p{L}\d–-])(-?\d+(?:[.,]\d+)?)\s*%""")
        private val CELSIUS_REGEX = Regex("""(?<![\p{L}\d–-])(-?\d+(?:[.,]\d+)?)\s*(?:°\s*C|℃)(?!\p{L})""", RegexOption.IGNORE_CASE)
        private val UNIT_REGEX = Regex(
            """(?<![\p{L}\d–-])(-?\d+(?:[.,]\d+)?)\s*(km/h|km|cm|mm|kg|mg|TB|PB|GB|MB|KB|ms|m)(?!\p{L})""",
        )
        // Przyimki rządzące dopełniaczem tuż przed liczbą z jednostką: "do 2 TB", "z 24 TB", "poniżej 50 GB".
        private val GENITIVE_PREPOSITION_BEFORE = Regex(
            """(?<![\p{L}\d])(?:do|od|z|ze|bez|poniżej|powyżej|wobec|spośród|wśród|według|oprócz|obok)\s+(?:(?:około|prawie|niemal|blisko|przeszło|co\s+najmniej|najwyżej|maksymalnie|minimalnie)\s+)?$""",
            RegexOption.IGNORE_CASE,
        )
        private val STANDALONE_NUMBER_REGEX = Regex("""(?<![\p{L}\d])-?\d+(?:[.,]\d+)?(?![\p{L}\d])""")

        fun normalize(text: String): String {
            val unitsDone = normalizeUnitsAndCurrencies(text)
            return normalizeStandaloneNumbers(unitsDone)
        }

        fun normalizeUnitPrices(text: String): String {
            return UNIT_PRICE_REGEX.replace(text) { match ->
                val whole = match.groupValues[1].toLongOrNull() ?: return@replace match.value
                val rawFrac = match.groupValues[2]
                val rawUnit = match.groupValues[3]

                val wholePart = "${PolishNumberWords.cardinalLong(whole)} ${pluralize(whole, "złoty", "złote", "złotych")}"
                val amountWords = if (rawFrac.isNotEmpty()) {
                    val grosze = rawFrac.padEnd(2, '0').toLongOrNull() ?: 0L
                    if (grosze > 0L) {
                        "$wholePart ${PolishNumberWords.cardinalLong(grosze)} ${pluralize(grosze, "grosz", "grosze", "groszy")}"
                    } else {
                        wholePart
                    }
                } else {
                    wholePart
                }

                val perUnit = when (rawUnit.lowercase().trimEnd('.')) {
                    "kg" -> "za kilogram"
                    "g" -> "za gram"
                    "dag" -> "za dekagram"
                    "l" -> "za litr"
                    "ml" -> "za mililitr"
                    "m2", "m²" -> "za metr kwadratowy"
                    "m3", "m³" -> "za metr sześcienny"
                    "km" -> "za kilometr"
                    "m" -> "za metr"
                    "cm" -> "za centymetr"
                    "szt" -> "za sztukę"
                    "os", "osobę" -> "za osobę"
                    "msc", "mies" -> "za miesiąc"
                    "dzień" -> "za dzień"
                    "dobę" -> "za dobę"
                    "godz", "h" -> "za godzinę"
                    "kwh" -> "za kilowatogodzinę"
                    else -> return@replace match.value
                }

                val phrase = "$amountWords $perUnit"
                if (rawUnit.endsWith(".") && isSentenceBreakAfter(text, match.range.last + 1)) {
                    "$phrase."
                } else {
                    phrase
                }
            }
        }

        private fun isSentenceBreakAfter(fullText: String, nextIndex: Int): Boolean {
            var idx = nextIndex
            while (idx < fullText.length && fullText[idx].isWhitespace()) idx++
            if (idx >= fullText.length) return false
            val next = fullText[idx]
            return next.isUpperCase() || next in charArrayOf('—', '–', '„', '"')
        }

        fun normalizeUnitsAndCurrencies(text: String): String {
            var res = normalizeUnitPrices(text)
            res = SCALED_CURRENCY_ZL_REGEX.replace(res) { match ->
                "${match.groupValues[1]} złotych"
            }
            res = CURRENCY_ZL_REGEX.replace(res) { match ->
                formatZloty(match.groupValues[1])
            }
            res = CURRENCY_GR_REGEX.replace(res) { match ->
                formatGrosz(match.groupValues[1])
            }
            res = PERCENT_REGEX.replace(res) { match ->
                "${formatNumberOrDecimal(match.groupValues[1])} procent"
            }
            res = CELSIUS_REGEX.replace(res) { match ->
                val raw = match.groupValues[1]
                val unit = if ('.' in raw || ',' in raw) {
                    "stopnia Celsjusza"
                } else {
                    pluralize(raw.toLongOrNull() ?: 0L, "stopień Celsjusza", "stopnie Celsjusza", "stopni Celsjusza")
                }
                "${formatNumberOrDecimal(raw)} $unit"
            }
            res = UNIT_REGEX.replace(res) { match ->
                val rawNum = match.groupValues[1]
                val unit = match.groupValues[2]
                val genitive = GENITIVE_PREPOSITION_BEFORE.containsMatchIn(res.substring(0, match.range.first))
                formatNumberWithUnit(rawNum, unit, genitive)
            }
            return res
        }

        fun normalizeStandaloneNumbers(text: String): String {
            return STANDALONE_NUMBER_REGEX.replace(text) { match ->
                formatNumberOrDecimal(match.value)
            }
        }

        private fun formatZloty(rawNum: String): String {
            val sepIdx = rawNum.indexOfAny(charArrayOf(',', '.'))
            if (sepIdx < 0) {
                val n = rawNum.toLongOrNull() ?: return "$rawNum złotych"
                val numWord = PolishNumberWords.cardinalLong(n)
                val form = pluralize(n, "złoty", "złote", "złotych")
                return "$numWord $form"
            }
            val wholeStr = rawNum.substring(0, sepIdx)
            val fracStr = rawNum.substring(sepIdx + 1)
            val whole = wholeStr.toLongOrNull() ?: 0L
            if (fracStr.length == 2) {
                val gr = fracStr.toLongOrNull() ?: 0L
                val wholePart = "${PolishNumberWords.cardinalLong(whole)} ${pluralize(whole, "złoty", "złote", "złotych")}"
                return if (gr > 0) {
                    "$wholePart ${PolishNumberWords.cardinalLong(gr)} ${pluralize(gr, "grosz", "grosze", "groszy")}"
                } else {
                    wholePart
                }
            }
            return "${formatNumberOrDecimal(rawNum)} złotego"
        }

        private fun formatGrosz(rawNum: String): String {
            val sepIdx = rawNum.indexOfAny(charArrayOf(',', '.'))
            if (sepIdx < 0) {
                val n = rawNum.toLongOrNull() ?: return "$rawNum groszy"
                return "${PolishNumberWords.cardinalLong(n)} ${pluralize(n, "grosz", "grosze", "groszy")}"
            }
            return "${formatNumberOrDecimal(rawNum)} grosza"
        }

        private fun formatNumberWithUnit(rawNum: String, unit: String, genitive: Boolean = false): String {
            val isDecimal = '.' in rawNum || ',' in rawNum
            val n = if (!isDecimal) rawNum.toLongOrNull() ?: 0L else 0L
            val useGenitive = genitive && !isDecimal && !rawNum.startsWith("-")
            // Dopełniacz liczby pojedynczej ("jednego gigabajta", "jednej milisekundy") = forma jak przy ułamku; l.mn. = ostatnia forma.
            val isDecimalOrGenSg = isDecimal || (useGenitive && n == 1L)
            val numWord = when {
                useGenitive && n == 1L && unit == "ms" -> "jednej"
                useGenitive -> PolishNumberWords.cardinalGenitive(n)
                else -> formatNumberOrDecimal(rawNum)
            }
            fun pluralize(n: Long, singular: String, paucal: String, genitivePlural: String): String =
                if (useGenitive && n != 1L) genitivePlural else pluralize0(n, singular, paucal, genitivePlural)

            val unitWord = when (unit) {
                "km/h" -> if (isDecimalOrGenSg) "kilometra na godzinę" else pluralize(n, "kilometr na godzinę", "kilometry na godzinę", "kilometrów na godzinę")
                "km" -> if (isDecimalOrGenSg) "kilometra" else pluralize(n, "kilometr", "kilometry", "kilometrów")
                "m" -> if (isDecimalOrGenSg) "metra" else pluralize(n, "metr", "metry", "metrów")
                "cm" -> if (isDecimalOrGenSg) "centymetra" else pluralize(n, "centymetr", "centymetry", "centymetrów")
                "mm" -> if (isDecimalOrGenSg) "milimetra" else pluralize(n, "milimetr", "milimetry", "milimetrów")
                "kg" -> if (isDecimalOrGenSg) "kilograma" else pluralize(n, "kilogram", "kilogramy", "kilogramów")
                "mg" -> if (isDecimalOrGenSg) "miligrama" else pluralize(n, "miligram", "miligramy", "miligramów")
                "TB" -> if (isDecimalOrGenSg) "terabajta" else pluralize(n, "terabajt", "terabajty", "terabajtów")
                "PB" -> if (isDecimalOrGenSg) "petabajta" else pluralize(n, "petabajt", "petabajty", "petabajtów")
                "GB" -> if (isDecimalOrGenSg) "gigabajta" else pluralize(n, "gigabajt", "gigabajty", "gigabajtów")
                "MB" -> if (isDecimalOrGenSg) "megabajta" else pluralize(n, "megabajt", "megabajty", "megabajtów")
                "KB" -> if (isDecimalOrGenSg) "kilobajta" else pluralize(n, "kilobajt", "kilobajty", "kilobajtów")
                "ms" -> if (isDecimalOrGenSg) "milisekundy" else pluralize(n, "milisekunda", "milisekundy", "milisekund")
                else -> unit
            }
            return "$numWord $unitWord"
        }

        private fun formatNumberOrDecimal(raw: String): String {
            val negative = raw.startsWith("-")
            val unsigned = if (negative) raw.substring(1) else raw
            val sepIdx = unsigned.indexOfAny(charArrayOf(',', '.'))
            val body = if (sepIdx < 0) {
                val n = unsigned.toLongOrNull() ?: return raw
                PolishNumberWords.cardinalLong(n)
            } else {
                val wholeStr = unsigned.substring(0, sepIdx)
                val fracStr = unsigned.substring(sepIdx + 1)
                val whole = wholeStr.toLongOrNull() ?: return raw
                val wholeWord = PolishNumberWords.cardinalLong(whole)
                val fracTrimmed = fracStr.trimEnd('0')
                if (fracTrimmed.isEmpty()) {
                    wholeWord
                } else {
                    val leadingZeros = fracStr.takeWhile { it == '0' }.length
                    val fracWords = buildString {
                        repeat(leadingZeros) { append("zero ") }
                        val fracVal = fracStr.drop(leadingZeros).toLongOrNull()
                        if (fracVal != null) {
                            append(PolishNumberWords.cardinalLong(fracVal))
                        }
                    }.trim()
                    "$wholeWord przecinek $fracWords"
                }
            }
            return if (negative) "minus $body" else body
        }

        private fun pluralize(n: Long, singular: String, paucal: String, genitivePlural: String): String =
            pluralize0(n, singular, paucal, genitivePlural)

        private fun pluralize0(n: Long, singular: String, paucal: String, genitivePlural: String): String {
            val absN = kotlin.math.abs(n)
            if (absN == 1L) return singular
            val mod10 = absN % 10L
            val mod100 = absN % 100L
            return if (mod10 in 2L..4L && mod100 !in 12L..14L) {
                paucal
            } else {
                genitivePlural
            }
        }
    }

    // -------------------------------------------------------------------------
    // 6b. Ułamki dziesiętne, zakresy liczbowe i liczby ujemne
    // -------------------------------------------------------------------------
    object MathAndRangeNormalizer {
        private val RANGE_REGEX = Regex(
            """(?<![\p{L}\d.,-])(?:(w\s+latach|lata|latach|od)\s+)?(0|[1-9]\d*)\s*[–-]\s*(0|[1-9]\d*)(?:\s*(km/h|km|cm|mm|kg|mg|TB|PB|GB|MB|KB|ms|m|zł|gr|%|°\s*C|℃))?(?![.,]\d|\p{L}|\d|\s*[–-]\s*\d)""",
            RegexOption.IGNORE_CASE,
        )
        private val DECIMAL_SCALED_REGEX = Regex(
            """(?<![\p{L}\d.,])(-?(?:0|[1-9]\d*))[,.](\d+)\s*(tys\.|mln\.?|mld\.?)(?:\s*(zł\.?))?(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )
        private val DECIMAL_REGEX = Regex(
            """(?<![\p{L}\d.,])(-?(?:0|[1-9]\d*))[,.](\d+)(?![.,]\d|[\p{L}\d])""",
        )
        private val NEGATIVE_INT_REGEX = Regex(
            """(?<![\p{L}\d])-(\d+)(?![\p{L}\d])""",
        )
        private val NEXT_WORD_REGEX = Regex("""^\s*([\p{L}]+)""")
        private val CONJUNCTIONS = setOf("i", "lub", "albo", "czy", "a", "ale", "oraz", "bo", "że")

        fun normalize(text: String): String {
            var res = RANGE_REGEX.replace(text) { match ->
                val prefix = match.groupValues[1]
                val n1 = match.groupValues[2].toLongOrNull() ?: return@replace match.value
                val n2 = match.groupValues[3].toLongOrNull() ?: return@replace match.value
                if (n1 >= n2) return@replace match.value

                val unit = match.groupValues[4]
                val unitPart = if (unit.isNotEmpty()) " ${genitiveUnit(unit)}" else ""
                val prefixLower = prefix.lowercase().replace(Regex("\\s+"), " ")

                if (prefixLower in setOf("w latach", "lata", "latach") && n1 in 1000..2999 && n2 in 1000..2999) {
                    "$prefix ${PolishNumberWords.cardinalLong(n1)} do ${PolishNumberWords.cardinalLong(n2)}$unitPart"
                } else {
                    val g1 = PolishNumberWords.cardinalGenitive(n1)
                    val g2 = PolishNumberWords.cardinalGenitive(n2)
                    when {
                        prefix.isNotEmpty() -> "$prefix $g1 do $g2$unitPart"
                        unit.isNotEmpty() || isFollowedByCountedWord(text, match.range.last + 1) -> "$g1 do $g2$unitPart"
                        else -> "od $g1 do $g2"
                    }
                }
            }

            res = DECIMAL_SCALED_REGEX.replace(res) { match ->
                val rawWhole = match.groupValues[1]
                val negative = rawWhole.startsWith("-")
                val whole = rawWhole.removePrefix("-").toLongOrNull() ?: return@replace match.value
                val fracStr = match.groupValues[2]
                val scaleRaw = match.groupValues[3].lowercase().trimEnd('.')
                val zlotyRaw = match.groupValues[4]

                val decimalWords = formatDecimal(negative, whole, fracStr)
                val scaleWord = when (scaleRaw) {
                    "tys" -> "tysiąca"
                    "mln" -> "miliona"
                    "mld" -> "miliarda"
                    else -> scaleRaw
                }
                if (zlotyRaw.isNotEmpty()) {
                    "$decimalWords $scaleWord złotych"
                } else {
                    "$decimalWords $scaleWord"
                }
            }

            res = DECIMAL_REGEX.replace(res) { match ->
                val rawWhole = match.groupValues[1]
                val negative = rawWhole.startsWith("-")
                val whole = rawWhole.removePrefix("-").toLongOrNull() ?: return@replace match.value
                val fracStr = match.groupValues[2]
                formatDecimal(negative, whole, fracStr)
            }

            res = NEGATIVE_INT_REGEX.replace(res) { match ->
                val n = match.groupValues[1].toLongOrNull() ?: return@replace match.value
                "minus ${PolishNumberWords.cardinalLong(n)}"
            }

            return res
        }

        private fun isFollowedByCountedWord(fullText: String, nextIndex: Int): Boolean {
            if (nextIndex >= fullText.length) return false
            val nextMatch = NEXT_WORD_REGEX.find(fullText.substring(nextIndex)) ?: return false
            val word = nextMatch.groupValues[1].lowercase()
            return word !in CONJUNCTIONS
        }

        private fun genitiveUnit(unit: String): String = when (unit.lowercase()) {
            "km/h" -> "kilometrów na godzinę"
            "km" -> "kilometrów"
            "cm" -> "centymetrów"
            "mm" -> "milimetrów"
            "kg" -> "kilogramów"
            "mg" -> "miligramów"
            "tb" -> "terabajtów"
            "pb" -> "petabajtów"
            "gb" -> "gigabajtów"
            "mb" -> "megabajtów"
            "kb" -> "kilobajtów"
            "ms" -> "milisekund"
            "m" -> "metrów"
            "zł" -> "złotych"
            "gr" -> "groszy"
            "%" -> "procent"
            else -> "stopni Celsjusza"
        }

        private fun formatDecimal(negative: Boolean, whole: Long, fracStr: String): String {
            val wholeWord = PolishNumberWords.cardinalLong(whole)
            val body = when (fracStr.length) {
                1 -> {
                    val v = fracStr.toIntOrNull() ?: return "$wholeWord przecinek $fracStr"
                    val fracPhrase = when (v) {
                        0 -> "zero dziesiątych"
                        1 -> "jedna dziesiąta"
                        2 -> "dwie dziesiąte"
                        3, 4 -> "${PolishNumberWords.cardinalInt(v)} dziesiąte"
                        else -> "${PolishNumberWords.cardinalInt(v)} dziesiątych"
                    }
                    "$wholeWord i $fracPhrase"
                }
                2 -> {
                    val v = fracStr.toIntOrNull() ?: return "$wholeWord przecinek $fracStr"
                    val mod10 = v % 10
                    val fracPhrase = when {
                        v == 0 -> "zero setnych"
                        v == 1 -> "jedna setna"
                        mod10 == 2 && v != 12 -> "${PolishNumberWords.cardinalFeminineUnder100(v)} setne"
                        mod10 in 3..4 && v !in 12..14 -> "${PolishNumberWords.cardinalInt(v)} setne"
                        else -> "${PolishNumberWords.cardinalInt(v)} setnych"
                    }
                    "$wholeWord i $fracPhrase"
                }
                3 -> {
                    val v = fracStr.toIntOrNull() ?: return "$wholeWord przecinek $fracStr"
                    val mod10 = v % 10
                    val mod100 = v % 100
                    val fracPhrase = when {
                        v == 0 -> "zero tysięcznych"
                        v == 1 -> "jedna tysięczna"
                        mod10 == 2 && mod100 != 12 -> "${PolishNumberWords.cardinalFeminineUnder1000(v)} tysięczne"
                        mod10 in 3..4 && mod100 !in 12..14 -> "${PolishNumberWords.cardinalInt(v)} tysięczne"
                        else -> "${PolishNumberWords.cardinalInt(v)} tysięcznych"
                    }
                    "$wholeWord i $fracPhrase"
                }
                else -> {
                    val trimmed = fracStr.trimEnd('0')
                    if (trimmed.isEmpty()) {
                        wholeWord
                    } else {
                        val leadingZeros = fracStr.takeWhile { it == '0' }.length
                        val fracWords = buildString {
                            repeat(leadingZeros) { append("zero ") }
                            val fracVal = fracStr.drop(leadingZeros).toLongOrNull()
                            if (fracVal != null) append(PolishNumberWords.cardinalLong(fracVal))
                        }.trim()
                        "$wholeWord przecinek $fracWords"
                    }
                }
            }
            return if (negative) "minus $body" else body
        }
    }

    // -------------------------------------------------------------------------
    // 8. Słownik fonetyczny anglicyzmów i transkrypcja heurystyczna (delegacja do LoanwordPhoneticNormalizer.kt)
    // -------------------------------------------------------------------------
    object LoanwordPhoneticNormalizer {
        fun normalize(
            text: String,
            autoEnglishEnabled: Boolean = true,
            protectedWords: Set<String> = emptySet(),
        ): String = com.example.phonon.LoanwordPhoneticNormalizer.normalize(
            text = text,
            autoEnglishEnabled = autoEnglishEnabled,
            protectedWords = protectedWords,
        )
    }

    // -------------------------------------------------------------------------
    // 9. Myślniki dialogowe, wtrącenia i pauzy (z zachowaniem dywizów wewnątrzwyrazowych)
    // -------------------------------------------------------------------------
    object DashAndPauseNormalizer {
        private val LEADING_DIALOGUE_DASH_REGEX = Regex("""^\s*[—–-]\s*""")
        private val SENTENCE_END_INQUIT_DASH_REGEX = Regex("""([!?.…])[”"»]?\s+[—–-]\s+""")
        private val INQUIT_QUOTE_DASH_REGEX = Regex("""([”"»])\s+[—–-]\s+(?=\p{Ll})""")
        private val INQUIT_VERB_DASH_REGEX = Regex(
            """(\p{L})\s+[—–-]\s+(?=(?:powiedz|rzek|spyta|zapyta|odpowiedz|odpar|stwierdz|uciesz|potwierdz|szepn|wyszepta|krzykn|warkn|sykn|mrukn|westchn|roześmia|zaśmia|uśmiechn|doda|przerwa|kontynuowa|oznajmi|wyjaśni|tłumaczy|zapewni|rzuci|zawoła|poprosi|zaproponowa|wtrąci|przyzna|pomyśla|pomyśli|zawaha|zauważy|odrzek|wycedzi|jękn)\p{L}*)""",
            RegexOption.IGNORE_CASE,
        )
        private val INLINE_SPACED_DASH_REGEX = Regex("""\s+[—–-]\s+""")

        fun normalize(text: String): String {
            var res = LEADING_DIALOGUE_DASH_REGEX.replace(text, "")
            res = SENTENCE_END_INQUIT_DASH_REGEX.replace(res, "$1 ")
            res = INQUIT_QUOTE_DASH_REGEX.replace(res, "$1, ")
            res = INQUIT_VERB_DASH_REGEX.replace(res, "$1, ")
            res = INLINE_SPACED_DASH_REGEX.replace(res, "... ")
            return res
        }
    }

    // -------------------------------------------------------------------------
    // 10. Stabilizacja interpunkcji
    // -------------------------------------------------------------------------
    object ConversationalBreathAndPunctuationNormalizer {
        private val MIXED_QUESTION_EXCLAMATION_REGEX = Regex("""(?:[?!]*\?[?!]+|[?!]+\?[?!]*)""")
        private val MULTI_EXCLAMATION_REGEX = Regex("""!{2,}""")
        private val MULTI_DOTS_REGEX = Regex("""\.{2,}""")
        private val MULTI_UNICODE_ELLIPSIS_REGEX = Regex("""…{2,}""")

        fun normalize(text: String): String {
            var res = MIXED_QUESTION_EXCLAMATION_REGEX.replace(text, "?")
            res = MULTI_EXCLAMATION_REGEX.replace(res, "!")
            res = MULTI_DOTS_REGEX.replace(res, "...")
            res = MULTI_UNICODE_ELLIPSIS_REGEX.replace(res, "…")
            return res
        }
    }
}

/**
 * Generator polskich liczebników głównych i porządkowych (mianownik, dopełniacz, miejscownik,
 * formy męskie i żeńskie oraz lata).
 */
internal object PolishNumberWords {
    private val UNITS = arrayOf(
        "zero", "jeden", "dwa", "trzy", "cztery", "pięć", "sześć", "siedem", "osiem", "dziewięć",
    )
    private val TEENS = arrayOf(
        "dziesięć", "jedenaście", "dwanaście", "trzynaście", "czternaście",
        "piętnaście", "szesnaście", "siedemnaście", "osiemnaście", "dziewiętnaście",
    )
    private val TENS = arrayOf(
        "", "", "dwadzieścia", "trzydzieści", "czterdzieści",
        "pięćdziesiąt", "sześćdziesiąt", "siedemdziesiąt", "osiemdziesiąt", "dziewięćdziesiąt",
    )
    private val HUNDREDS = arrayOf(
        "", "sto", "dwieście", "trzysta", "czterysta",
        "pięćset", "sześćset", "siedemset", "osiemset", "dziewięćset",
    )

    private val ORD_UNITS_STEMS = arrayOf(
        "", "pierwsz", "drug", "trzec", "czwart", "piąt", "szóst", "siódm", "ósm", "dziewiąt",
    )
    private val ORD_TEENS_STEMS = arrayOf(
        "dziesiąt", "jedenast", "dwunast", "trzynast", "czternast",
        "piętnast", "szesnast", "siedemnast", "osiemnast", "dziewiętnast",
    )
    private val ORD_TENS_STEMS = arrayOf(
        "", "", "dwudziest", "trzydziest", "czterdziest",
        "pięćdziesiąt", "sześćdziesiąt", "siedemdziesiąt", "osiemdziesiąt", "dziewięćdziesiąt",
    )

    fun cardinalInt(n: Int): String = cardinalLong(n.toLong())

    fun cardinalLong(n: Long): String {
        if (n == 0L) return "zero"
        if (n < 0L) return "minus ${cardinalLong(-n)}"
        if (n > 999_999_999_999L) return n.toString()

        val parts = ArrayList<String>(4)
        var rem = n

        val billions = (rem / 1_000_000_000L).toInt()
        if (billions > 0) {
            parts += if (billions == 1) "miliard" else "${cardinalUnderThousand(billions)} ${pluralGroup(billions, "miliard", "miliardy", "miliardów")}"
            rem %= 1_000_000_000L
        }
        val millions = (rem / 1_000_000L).toInt()
        if (millions > 0) {
            parts += if (millions == 1) "milion" else "${cardinalUnderThousand(millions)} ${pluralGroup(millions, "milion", "miliony", "milionów")}"
            rem %= 1_000_000L
        }
        val thousands = (rem / 1_000L).toInt()
        if (thousands > 0) {
            parts += if (thousands == 1) "tysiąc" else "${cardinalUnderThousand(thousands)} ${pluralGroup(thousands, "tysiąc", "tysiące", "tysięcy")}"
            rem %= 1_000L
        }
        if (rem > 0) {
            parts += cardinalUnderThousand(rem.toInt())
        }
        return parts.joinToString(" ")
    }

    private fun cardinalUnderThousand(n: Int): String {
        val h = n / 100
        val t = (n % 100) / 10
        val u = n % 10
        val out = ArrayList<String>(3)
        if (h > 0) out += HUNDREDS[h]
        when {
            t == 1 -> out += TEENS[u]
            else -> {
                if (t > 1) out += TENS[t]
                if (u > 0) out += UNITS[u]
            }
        }
        return out.joinToString(" ")
    }

    private fun pluralGroup(n: Int, singular: String, paucal: String, plural: String): String {
        if (n == 1) return singular
        val mod10 = n % 10
        val mod100 = n % 100
        return if (mod10 in 2..4 && mod100 !in 12..14) paucal else plural
    }

    private val HUNDRED_ORDINAL_STEMS = arrayOf(
        "", "setn", "dwusetn", "trzysetn", "czterysetn",
        "pięćsetn", "sześćsetn", "siedemsetn", "osiemsetn", "dziewięćsetn",
    )

    private val GENITIVE_UNITS = arrayOf(
        "zera", "jednego", "dwóch", "trzech", "czterech", "pięciu",
        "sześciu", "siedmiu", "ośmiu", "dziewięciu",
    )
    private val GENITIVE_TEENS = arrayOf(
        "dziesięciu", "jedenastu", "dwunastu", "trzynastu", "czternastu",
        "piętnastu", "szesnastu", "siedemnastu", "osiemnastu", "dziewiętnastu",
    )
    private val GENITIVE_TENS = arrayOf(
        "", "", "dwudziestu", "trzydziestu", "czterdziestu",
        "pięćdziesięciu", "sześćdziesięciu", "siedemdziesięciu", "osiemdziesięciu", "dziewięćdziesięciu",
    )
    private val GENITIVE_HUNDREDS = arrayOf(
        "", "stu", "dwustu", "trzystu", "czterystu",
        "pięciuset", "sześciuset", "siedmiuset", "ośmiuset", "dziewięciuset",
    )

    fun cardinalFeminineUnder100(n: Int): String {
        val t = n / 10
        val u = n % 10
        val out = ArrayList<String>(2)
        if (t >= 2) out += TENS[t]
        when {
            t == 1 -> out += TEENS[u]
            u == 2 -> out += "dwie"
            u == 1 && t == 0 -> out += "jedna"
            u > 0 -> out += UNITS[u]
        }
        return out.joinToString(" ")
    }

    fun cardinalFeminineUnder1000(n: Int): String {
        val h = n / 100
        val rem = n % 100
        return when {
            h == 0 -> cardinalFeminineUnder100(rem)
            rem == 0 -> HUNDREDS[h]
            else -> "${HUNDREDS[h]} ${cardinalFeminineUnder100(rem)}"
        }
    }

    fun cardinalGenitive(n: Long): String {
        if (n == 0L) return "zera"
        if (n < 0L) return "minus ${cardinalGenitive(-n)}"
        if (n > 999_999L) return cardinalLong(n)

        val thousands = (n / 1000L).toInt()
        val rem = (n % 1000L).toInt()
        val parts = ArrayList<String>(2)
        if (thousands > 0) {
            parts += when (thousands) {
                1 -> "tysiąca"
                else -> "${cardinalGenitiveUnderThousand(thousands)} ${pluralGroup(thousands, "tysiąca", "tysięcy", "tysięcy")}"
            }
        }
        if (rem > 0) {
            parts += cardinalGenitiveUnderThousand(rem)
        }
        return parts.joinToString(" ")
    }

    fun cardinalLocative(n: Long): String {
        if (n in 0L..999L) return cardinalGenitive(n)
        if (n < 0L) return "minus ${cardinalLocative(-n)}"
        if (n > 999_999L) return cardinalLong(n)

        val thousands = (n / 1000L).toInt()
        val rem = (n % 1000L).toInt()
        val parts = ArrayList<String>(2)
        parts += when (thousands) {
            1 -> "tysiącu"
            else -> "${cardinalGenitiveUnderThousand(thousands)} tysiącach"
        }
        if (rem > 0) {
            parts += cardinalGenitiveUnderThousand(rem)
        }
        return parts.joinToString(" ")
    }

    private fun cardinalGenitiveUnderThousand(n: Int): String {
        val h = n / 100
        val t = (n % 100) / 10
        val u = n % 10
        val out = ArrayList<String>(3)
        if (h > 0) out += GENITIVE_HUNDREDS[h]
        when {
            t == 1 -> out += GENITIVE_TEENS[u]
            else -> {
                if (t > 1) out += GENITIVE_TENS[t]
                if (u > 0) {
                    out += if (u == 1 && (h > 0 || t > 1)) "jeden" else GENITIVE_UNITS[u]
                }
            }
        }
        return out.joinToString(" ")
    }

    private enum class GenderCase {
        MASC_NOM, MASC_GEN, MASC_LOC, FEM_NOM, FEM_ACC, FEM_OBL, NEUT_NOM
    }

    fun ordinalMasculineNominative(n: Int): String = ordinalUnder100(n, GenderCase.MASC_NOM)
    fun ordinalMasculineGenitive(n: Int): String = ordinalUnder100(n, GenderCase.MASC_GEN)
    fun ordinalMasculineLocative(n: Int): String = ordinalUnder100(n, GenderCase.MASC_LOC)
    fun ordinalFeminineNominative(n: Int): String = ordinalUnder100(n, GenderCase.FEM_NOM)
    fun ordinalFeminineOblique(n: Int): String = ordinalUnder100(n, GenderCase.FEM_OBL)

    fun ordinalUpTo999Masculine(n: Int): String = ordinalUpTo999(n, GenderCase.MASC_NOM)
    fun ordinalUpTo999MasculineGenitive(n: Int): String = ordinalUpTo999(n, GenderCase.MASC_GEN)
    fun ordinalUpTo999Feminine(n: Int): String = ordinalUpTo999(n, GenderCase.FEM_NOM)
    fun ordinalUpTo999FeminineAccusative(n: Int): String = ordinalUpTo999(n, GenderCase.FEM_ACC)
    fun ordinalUpTo999NeuterOrPlural(n: Int): String = ordinalUpTo999(n, GenderCase.NEUT_NOM)
    fun ordinalUpTo999MasculineLocative(n: Int): String = ordinalUpTo999(n, GenderCase.MASC_LOC)
    fun ordinalUpTo999FeminineOblique(n: Int): String = ordinalUpTo999(n, GenderCase.FEM_OBL)

    fun decadeOrdinalNominative(decade: Int): String =
        if (decade in 20..90 && decade % 10 == 0) "${ORD_TENS_STEMS[decade / 10]}e" else cardinalInt(decade)

    fun decadeOrdinalOblique(decade: Int): String =
        if (decade in 20..90 && decade % 10 == 0) "${ORD_TENS_STEMS[decade / 10]}ych" else cardinalInt(decade)

    fun yearOrdinalNominative(year: Int): String = yearOrdinal(year, GenderCase.MASC_NOM)
    fun yearOrdinalGenitive(year: Int): String = yearOrdinal(year, GenderCase.MASC_GEN)
    fun yearOrdinalLocative(year: Int): String = yearOrdinal(year, GenderCase.MASC_LOC)

    private fun ordinalUpTo999(n: Int, gc: GenderCase): String {
        if (n !in 1..999) return cardinalInt(n)
        val h = n / 100
        val rem = n % 100
        if (h == 0) return ordinalUnder100(rem, gc)
        if (rem == 0) return inflectStem(HUNDRED_ORDINAL_STEMS[h], isSoft = false, gc = gc)
        return "${HUNDREDS[h]} ${ordinalUnder100(rem, gc)}"
    }

    private fun yearOrdinal(year: Int, gc: GenderCase): String {
        if (year <= 0) return cardinalInt(year)
        val thousands = year / 1000
        val rem1000 = year % 1000
        val hundreds = rem1000 / 100
        val rem100 = rem1000 % 100

        if (rem1000 == 0) {
            val stem = when (thousands) {
                1 -> "tysięczn"
                2 -> "dwutysięczn"
                else -> "${cardinalInt(thousands)}tysięczn"
            }
            return inflectStem(stem, isSoft = false, gc = gc)
        }

        val parts = ArrayList<String>(4)
        if (thousands > 0) {
            parts += if (thousands == 1) "tysiąc" else "${cardinalInt(thousands)} ${pluralGroup(thousands, "tysiąc", "tysiące", "tysięcy")}"
        }

        if (rem100 == 0) {
            // np. 1900 -> tysiąc dziewięćsetnego
            parts += inflectStem(HUNDRED_ORDINAL_STEMS[hundreds], isSoft = false, gc = gc)
            return parts.joinToString(" ")
        }

        if (hundreds > 0) {
            parts += HUNDREDS[hundreds]
        }
        parts += ordinalUnder100(rem100, gc)
        return parts.joinToString(" ")
    }

    private fun ordinalUnder100(n: Int, gc: GenderCase): String {
        if (n == 0) return inflectStem("zerow", isSoft = false, gc = gc)
        if (n < 0 || n >= 100) return cardinalInt(n)

        val t = n / 10
        val u = n % 10
        if (t == 1) {
            return inflectStem(ORD_TEENS_STEMS[u], isSoft = false, gc = gc)
        }
        val parts = ArrayList<String>(2)
        if (t >= 2) {
            parts += inflectStem(ORD_TENS_STEMS[t], isSoft = false, gc = gc)
        }
        if (u > 0) {
            val isSoft = (u == 2 || u == 3) // drug-i/iego/im/iej, trzec-i/iego/im/iej
            parts += inflectStem(ORD_UNITS_STEMS[u], isSoft = isSoft, gc = gc)
        }
        return parts.joinToString(" ")
    }

    private fun inflectStem(stem: String, isSoft: Boolean, gc: GenderCase): String = when (gc) {
        GenderCase.MASC_NOM -> when {
            stem == "trzec" -> "trzeci"
            isSoft -> "${stem}i"
            else -> "${stem}y"
        }
        GenderCase.MASC_GEN -> when {
            stem == "trzec" -> "trzeciego"
            isSoft -> "${stem}iego"
            else -> "${stem}ego"
        }
        GenderCase.MASC_LOC -> when {
            stem == "trzec" -> "trzecim"
            isSoft -> "${stem}im"
            else -> "${stem}ym"
        }
        GenderCase.FEM_NOM -> when {
            stem == "trzec" -> "trzecia"
            else -> "${stem}a"
        }
        GenderCase.FEM_ACC -> when {
            stem == "trzec" -> "trzecią"
            else -> "${stem}ą"
        }
        GenderCase.FEM_OBL -> when {
            stem == "trzec" -> "trzeciej"
            isSoft -> "${stem}iej"
            else -> "${stem}ej"
        }
        GenderCase.NEUT_NOM -> when {
            stem == "trzec" -> "trzecie"
            isSoft -> "${stem}ie"
            else -> "${stem}e"
        }
    }
}
