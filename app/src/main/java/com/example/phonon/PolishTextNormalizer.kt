package com.example.phonon

/**
 * Kompleksowy normalizator języka polskiego uruchamiany przed natywnym `ptts-ffi`.
 *
 * Moduły uruchamiane są w ściśle określonej kolejności:
 * 1. [AbbreviationExpander] — skróty redakcyjne, tytuły i liczebniki skrócone
 * 2. [RomanNumeralNormalizer] — liczby rzymskie I–XXX w kontekście gramatycznym
 * 3. [DateAndNumberNormalizer] — daty DD.MM.RRRR, lata, godziny i liczby porządkowe
 * 4. [OrdinalNumberNormalizer] — liczebniki porządkowe 1–999 w kontekście rzeczowników
 * 5. [UnitAndCurrencyNormalizer] — waluty, jednostki miary i pozostałe liczebniki
 * 6. [AcronymNormalizer] — skrótowce oraz ich odmienione formy z łącznikiem/apostrofem
 * 7. [DashAndPauseNormalizer] — myślniki dialogowe, wtrącenia i pauzy z zachowaniem dywizów
 */
object PolishTextNormalizer {
    private val MULTI_SPACE_REGEX = Regex("[ \\t\\u00A0]+")

    fun normalize(text: String): String {
        if (text.isBlank()) return text
        var result = AbbreviationExpander.normalize(text)
        result = RomanNumeralNormalizer.normalize(result)
        result = DateAndNumberNormalizer.normalize(result)
        result = OrdinalNumberNormalizer.normalize(result)
        result = UnitAndCurrencyNormalizer.normalize(result)
        result = AcronymNormalizer.normalize(result)
        result = DashAndPauseNormalizer.normalize(result)
        return MULTI_SPACE_REGEX.replace(result, " ").trim()
    }

    // -------------------------------------------------------------------------
    // 1. Skróty redakcyjne i tytuły
    // -------------------------------------------------------------------------
    object AbbreviationExpander {
        // Najpierw skróty wielokropkowe i symbol §
        private val SECTION_SIGN_REGEX = Regex("""§\s*""")
        private val M_IN_REGEX = Regex("""(?<!\p{L})m\.in\.""", RegexOption.IGNORE_CASE)

        // Skróty z obowiązkową kropką (dopasowanie niezależne od wielkości liter)
        private val DOTTED_ABBREVIATIONS: List<Pair<Regex, String>> = listOf(
            Regex("""(?<!\p{L})np\.""", RegexOption.IGNORE_CASE) to "na przykład",
            Regex("""(?<!\p{L})itd\.""", RegexOption.IGNORE_CASE) to "i tak dalej",
            Regex("""(?<!\p{L})itp\.""", RegexOption.IGNORE_CASE) to "i tym podobne",
            Regex("""(?<!\p{L})tzn\.""", RegexOption.IGNORE_CASE) to "to znaczy",
            Regex("""(?<!\p{L})tj\.""", RegexOption.IGNORE_CASE) to "to jest",
            Regex("""(?<!\p{L})cz\.""", RegexOption.IGNORE_CASE) to "część",
            Regex("""(?<!\p{L})rozdz\.""", RegexOption.IGNORE_CASE) to "rozdział",
            Regex("""(?<!\p{L})str\.""", RegexOption.IGNORE_CASE) to "strona",
            Regex("""(?<!\p{L})rys\.""", RegexOption.IGNORE_CASE) to "rysunek",
            Regex("""(?<!\p{L})tab\.""", RegexOption.IGNORE_CASE) to "tabela",
            Regex("""(?<!\p{L})art\.""", RegexOption.IGNORE_CASE) to "artykuł",
            Regex("""(?<!\p{L})ust\.""", RegexOption.IGNORE_CASE) to "ustęp",
            Regex("""(?<!\p{L})par\.""", RegexOption.IGNORE_CASE) to "paragraf",
            Regex("""(?<!\p{L})ok\.""", RegexOption.IGNORE_CASE) to "około",
            Regex("""(?<!\p{L})ul\.""", RegexOption.IGNORE_CASE) to "ulica",
            Regex("""(?<!\p{L})al\.""", RegexOption.IGNORE_CASE) to "aleja",
            Regex("""(?<!\p{L})pl\.""", RegexOption.IGNORE_CASE) to "plac",
            Regex("""(?<!\p{L})os\.""", RegexOption.IGNORE_CASE) to "osiedle",
            Regex("""(?<!\p{L})prof\.""", RegexOption.IGNORE_CASE) to "profesor",
            Regex("""(?<!\p{L})inż\.""", RegexOption.IGNORE_CASE) to "inżynier",
            Regex("""(?<!\p{L})św\.""", RegexOption.IGNORE_CASE) to "święty",
            Regex("""(?<!\p{L})gen\.""", RegexOption.IGNORE_CASE) to "generał",
            Regex("""(?<!\p{L})kpt\.""", RegexOption.IGNORE_CASE) to "kapitan",
            Regex("""(?<!\p{L})tys\.""", RegexOption.IGNORE_CASE) to "tysięcy",
        )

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
            res = M_IN_REGEX.replace(res) { match ->
                preserveLeadingCapital(match.value, "między innymi")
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
            return res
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
    // 2. Liczby rzymskie (I..XXX)
    // -------------------------------------------------------------------------
    object RomanNumeralNormalizer {
        private val ROMAN_AFTER_MASC_NOUN = Regex(
            """(?<!\p{L})(Rozdział|Tom|Akt|Wiek|Punkt|Numer)\s+([IVX]{1,6})(?!\p{L})""",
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
            """(?<!\p{L})(Część|Księga|Klasa|Liga)\s+([IVX]{1,6})(?!\p{L})""",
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
                val noun = match.groupValues[1]
                val roman = match.groupValues[2]
                val n = parseRoman(roman) ?: return@replace match.value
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
                val noun = match.groupValues[1]
                val roman = match.groupValues[2]
                val n = parseRoman(roman) ?: return@replace match.value
                "$noun ${PolishNumberWords.ordinalFeminineNominative(n)}"
            }

            return res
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
        // DD.MM.RRRR (opcjonalnie " r." lub " roku")
        private val DATE_REGEX = Regex(
            """(?<!\d)(0?[1-9]|[12]\d|3[01])\.(0?[1-9]|1[0-2])\.(\d{4})(?:\s*(?:r\.|roku))?(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        // Rok z "r." lub "roku", z opcjonalnym przyimkiem "w/we/o/po/na/od/do/z"
        private val YEAR_REGEX = Regex(
            """(?:(?<=\s)|^)(?:(w|we|po|o|na|przy|od|do|z|ze)\s+)?(\d{4})\s*(?:r\.|roku)(?!\p{L})""",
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

        private val MONTHS_GENITIVE = arrayOf(
            "", "stycznia", "lutego", "marca", "kwietnia", "maja", "czerwca",
            "lipca", "sierpnia", "września", "października", "listopada", "grudnia",
        )

        fun normalize(text: String): String {
            var res = DATE_REGEX.replace(text) { match ->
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
                val hourWord = if (useOblique) {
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

            return res
        }

        private fun isAtSentenceEnd(fullText: String, nextIndex: Int): Boolean {
            var idx = nextIndex
            while (idx < fullText.length && fullText[idx].isWhitespace()) idx++
            if (idx >= fullText.length) return false
            val next = fullText[idx]
            return next.isUpperCase() || next in charArrayOf('—', '–', '„', '"')
        }
    }

    // -------------------------------------------------------------------------
    // 4. Liczebniki porządkowe (1–999) w kontekście rzeczowników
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
            """(?<![\p{L}\d.])(?:(na|przez|za)\s+)?([1-9][0-9]{0,2})\.?\s+([\p{L}]+)(?!\p{L})""",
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
        )

        private val FEMININE_OBLIQUE_NOUNS = setOf(
            "rocznicy", "minucie", "sekundzie", "godzinie", "klasie", "lidze",
            "rundzie", "turze", "połowie", "ćwiartce", "strefie", "nagrodzie",
            "lokacie", "zmianie", "próbie", "gwiazdce", "stronie",
        )

        private val LABEL_NOUNS_BEFORE_CARDINAL: Set<String> =
            MASCULINE_NOUNS + FEMININE_NOUNS + NEUTER_OR_PLURAL_NOUNS + setOf(
                "tabela", "rysunek", "artykuł", "ustęp", "paragraf",
                "dział", "załącznik", "wykres", "schemat",
            )

        fun normalize(text: String): String = ORDINAL_NOUN_REGEX.replace(text) { match ->
            val prep = match.groupValues[1]
            if (prep.isEmpty() && isPrecededByLabelNoun(text, match.range.first)) {
                return@replace match.value
            }
            val number = match.groupValues[2].toIntOrNull() ?: return@replace match.value
            if (number !in 1..999) return@replace match.value

            val noun = match.groupValues[3]
            val nounLower = noun.lowercase()
            val gender = resolveGender(nounLower, prep.lowercase()) ?: return@replace match.value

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

        private fun resolveGender(nounLower: String, prepLower: String): OrdinalGender? = when (nounLower) {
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
            else -> null
        }
    }

    // -------------------------------------------------------------------------
    // 4. Waluty, jednostki miary, symbole po liczbach i pozostałe liczebniki
    // -------------------------------------------------------------------------
    object UnitAndCurrencyNormalizer {
        private val SCALED_CURRENCY_ZL_REGEX = Regex(
            """(?<!\p{L})(tysięcy|milionów|miliardów)\s+zł\.?(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )
        private val CURRENCY_ZL_REGEX = Regex(
            """(-?\d+(?:[.,]\d+)?)\s*zł\.?(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )
        private val CURRENCY_GR_REGEX = Regex(
            """(-?\d+(?:[.,]\d+)?)\s*gr\.?(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )
        private val PERCENT_REGEX = Regex("""(-?\d+(?:[.,]\d+)?)\s*%""")
        private val CELSIUS_REGEX = Regex("""(-?\d+(?:[.,]\d+)?)\s*(?:°\s*C|℃)(?!\p{L})""", RegexOption.IGNORE_CASE)
        private val UNIT_REGEX = Regex(
            """(-?\d+(?:[.,]\d+)?)\s*(km/h|km|cm|mm|kg|mg|GB|MB|ms|m)(?!\p{L})""",
        )
        private val STANDALONE_NUMBER_REGEX = Regex("""(?<![\p{L}\d])-?\d+(?:[.,]\d+)?(?![\p{L}\d])""")

        fun normalize(text: String): String {
            var res = SCALED_CURRENCY_ZL_REGEX.replace(text) { match ->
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
                formatNumberWithUnit(rawNum, unit)
            }
            res = STANDALONE_NUMBER_REGEX.replace(res) { match ->
                formatNumberOrDecimal(match.value)
            }
            return res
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

        private fun formatNumberWithUnit(rawNum: String, unit: String): String {
            val isDecimal = '.' in rawNum || ',' in rawNum
            val n = if (!isDecimal) rawNum.toLongOrNull() ?: 0L else 0L
            val numWord = formatNumberOrDecimal(rawNum)

            val unitWord = when (unit) {
                "km/h" -> if (isDecimal) "kilometra na godzinę" else pluralize(n, "kilometr na godzinę", "kilometry na godzinę", "kilometrów na godzinę")
                "km" -> if (isDecimal) "kilometra" else pluralize(n, "kilometr", "kilometry", "kilometrów")
                "m" -> if (isDecimal) "metra" else pluralize(n, "metr", "metry", "metrów")
                "cm" -> if (isDecimal) "centymetra" else pluralize(n, "centymetr", "centymetry", "centymetrów")
                "mm" -> if (isDecimal) "milimetra" else pluralize(n, "milimetr", "milimetry", "milimetrów")
                "kg" -> if (isDecimal) "kilograma" else pluralize(n, "kilogram", "kilogramy", "kilogramów")
                "mg" -> if (isDecimal) "miligrama" else pluralize(n, "miligram", "miligramy", "miligramów")
                "GB" -> if (isDecimal) "gigabajta" else pluralize(n, "gigabajt", "gigabajty", "gigabajtów")
                "MB" -> if (isDecimal) "megabajta" else pluralize(n, "megabajt", "megabajty", "megabajtów")
                "ms" -> if (isDecimal) "milisekundy" else pluralize(n, "milisekunda", "milisekundy", "milisekund")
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

        private fun pluralize(n: Long, singular: String, paucal: String, genitivePlural: String): String {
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
    // 6. Myślniki dialogowe, wtrącenia i pauzy (z zachowaniem dywizów wewnątrzwyrazowych)
    // -------------------------------------------------------------------------
    object DashAndPauseNormalizer {
        private val LEADING_DIALOGUE_DASH_REGEX = Regex("""^\s*[—–-]\s*""")
        private val SENTENCE_END_INQUIT_DASH_REGEX = Regex("""([!?.…])\s+[—–-]\s+""")
        private val INLINE_SPACED_DASH_REGEX = Regex("""\s+[—–-]\s+""")

        fun normalize(text: String): String {
            var res = LEADING_DIALOGUE_DASH_REGEX.replace(text, "")
            res = SENTENCE_END_INQUIT_DASH_REGEX.replace(res, "$1 ")
            res = INLINE_SPACED_DASH_REGEX.replace(res, "... ")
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

    private enum class GenderCase {
        MASC_NOM, MASC_GEN, MASC_LOC, FEM_NOM, FEM_ACC, FEM_OBL, NEUT_NOM
    }

    fun ordinalMasculineNominative(n: Int): String = ordinalUnder100(n, GenderCase.MASC_NOM)
    fun ordinalMasculineGenitive(n: Int): String = ordinalUnder100(n, GenderCase.MASC_GEN)
    fun ordinalMasculineLocative(n: Int): String = ordinalUnder100(n, GenderCase.MASC_LOC)
    fun ordinalFeminineNominative(n: Int): String = ordinalUnder100(n, GenderCase.FEM_NOM)
    fun ordinalFeminineOblique(n: Int): String = ordinalUnder100(n, GenderCase.FEM_OBL)

    fun ordinalUpTo999Masculine(n: Int): String = ordinalUpTo999(n, GenderCase.MASC_NOM)
    fun ordinalUpTo999Feminine(n: Int): String = ordinalUpTo999(n, GenderCase.FEM_NOM)
    fun ordinalUpTo999FeminineAccusative(n: Int): String = ordinalUpTo999(n, GenderCase.FEM_ACC)
    fun ordinalUpTo999NeuterOrPlural(n: Int): String = ordinalUpTo999(n, GenderCase.NEUT_NOM)
    fun ordinalUpTo999MasculineLocative(n: Int): String = ordinalUpTo999(n, GenderCase.MASC_LOC)
    fun ordinalUpTo999FeminineOblique(n: Int): String = ordinalUpTo999(n, GenderCase.FEM_OBL)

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
