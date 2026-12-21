package com.example.phonon

/**
 * Reguły zależne od kontekstu: skróty, godziny, lata, ułamki i rodzaj gramatyczny liczebników.
 * [beforeNumbers] działa przed pozostałymi modułami liczbowymi, [afterDates] zaraz po datach.
 */
internal object PolishContextFixes {
    // --- Separatory tysięcy: "1 500 zł", "10 000" (ale nie numery telefonów "600 123 456") ---
    private val GROUPED_NUMBER = Regex("""(?<![\p{L}\d.,+])\d{1,3}(?:[ \u00A0\u202F]\d{3})+(?!\d)""")
    private val UNIT_AFTER = Regex("""^\s*(?:zł|gr(?!\p{L})|PLN|EUR|USD|€|\$|złot|euro|dolar|km|kg|m(?!\p{L})|osób|ludzi|sztuk|szt)""")

    private fun joinThousands(text: String) = GROUPED_NUMBER.replace(text) { m ->
        val groups = m.value.split(' ', '\u00A0', '\u202F')
        val isAmount = (groups.first().length <= 2 && groups.size <= 3) || "000" in groups.drop(1) ||
            UNIT_AFTER.containsMatchIn(text.substring(m.range.last + 1))
        if (isAmount) groups.joinToString("") else m.value
    }

    // --- Skróty, które rozwijamy tylko w jednoznacznym kontekście ---
    private val NUMBERED_ABBREVIATIONS = mapOf(
        "par" to "paragraf", "ust" to "ustęp", "str" to "strona",
        "art" to "artykuł", "tab" to "tabela", "rys" to "rysunek",
    )
    private val NUMBERED = Regex("""(?<!\p{L})((?i:par|ust|str|art|tab|rys))\.(?=\s*(?:\d|[IVXL]+(?!\p{L})))""")
    private val OSIEDLE = Regex("""(?<!\p{L})([Oo])s\.(?=\s+\p{Lu}(?!\p{Ll}*ec(?!\p{L})))""")
    private val OK_APPROX = Regex("""(?<!\p{L})([Oo])k\.(?=\s*[\d\p{Ll}])""")
    private val OK_WORD = Regex("""(?<!\p{L})([Oo])k\.(?=\s*(?:$|[^\s\d\p{Ll}]))""")
    private val FINAL_ETC = Regex("""(?<!\p{L})((?i:itd|itp))\.(?=\s*$|\s+[„"«]?\p{Lu})""")

    private fun keepCase(original: String, word: String) =
        if (original.first().isUpperCase()) word.replaceFirstChar { it.uppercaseChar() } else word

    private fun expandAbbreviations(text: String): String {
        var res = NUMBERED.replace(text) { keepCase(it.value, NUMBERED_ABBREVIATIONS.getValue(it.groupValues[1].lowercase())) }
        res = OSIEDLE.replace(res) { keepCase(it.value, "osiedle") }
        res = OK_APPROX.replace(res) { keepCase(it.value, "około") }
        res = OK_WORD.replace(res) { keepCase(it.value, "okej") + "." }
        return FINAL_ETC.replace(res) {
            val words = if (it.groupValues[1].lowercase() == "itd") "i tak dalej" else "i tym podobne"
            "$words."
        }
    }

    // --- "2 tys.", "5 mln": forma liczebnika zależy od liczby ---
    private val SCALE = Regex("""(?<![\p{L}\d.,])(\d{1,3})\s*(tys\.|mln\.?|mld\.?)(?!\p{L})(\s*zł\.?(?!\p{L}))?""")
    private val SCALE_FORMS = mapOf(
        "tys" to Triple("tysiąc", "tysiące", "tysięcy"),
        "mln" to Triple("milion", "miliony", "milionów"),
        "mld" to Triple("miliard", "miliardy", "miliardów"),
    )

    private fun expandScales(text: String) = SCALE.replace(text) { m ->
        val (number, unit, zloty) = m.destructured
        val n = number.toInt()
        val (one, few, many) = SCALE_FORMS.getValue(unit.trimEnd('.'))
        val phrase = when {
            n == 1 -> one
            n % 10 in 2..4 && n % 100 !in 12..14 -> "$number $few"
            else -> "$number $many"
        }
        val currency = if (zloty.isEmpty()) "" else " złotych"
        // Kropka skrótu na końcu tekstu kończy też zdanie
        val dot = if (m.value.endsWith(".") && text.substring(m.range.last + 1).isBlank()) "." else ""
        "$phrase$currency$dot"
    }

    // --- Godziny i zakresy godzin ---
    private val TIME_RANGE = Regex(
        """(?<![\p{L}\d:.,])(?:([Gg]odz\.?|[Ww]\s+godz(?:\.|inach))\s*)?(?:od\s+)?([01]?\d|2[0-4])([.:])([0-5]\d)\s*[–-]\s*([01]?\d|2[0-4])[.:]([0-5]\d)(?![\d:]|[.,]\d)""",
    )
    private val HOUR_ONLY = Regex(
        """(?<!\p{L})(?:(o|od|do|po|przed|około|koło)\s+)?godz\.?\s*([01]?\d|2[0-4])(?![\d\p{L}]|[.:,–-]\d)""",
        RegexOption.IGNORE_CASE,
    )

    private fun minutes(raw: String): String {
        val value = raw.toInt()
        return when {
            value == 0 -> ""
            value < 10 -> " zero ${PolishNumberWords.cardinalInt(value)}"
            else -> " ${PolishNumberWords.cardinalInt(value)}"
        }
    }

    private fun expandHours(text: String): String {
        val ranges = TIME_RANGE.replace(text) { m ->
            val (lead, h1, separator, m1, h2, m2) = m.destructured
            // "8.00-16.00" bez "godz." może być zakresem liczb dziesiętnych
            if (separator == "." && lead.isEmpty()) return@replace m.value
            val from = PolishNumberWords.ordinalFeminineOblique(h1.toInt()) + minutes(m1)
            val to = PolishNumberWords.ordinalFeminineOblique(h2.toInt()) + minutes(m2)
            val intro = when {
                lead.isEmpty() -> ""
                lead.startsWith("w", ignoreCase = true) -> keepCase(lead, "w godzinach") + " "
                else -> keepCase(lead, "godziny") + " "
            }
            "${intro}od $from do $to"
        }
        return HOUR_ONLY.replace(ranges) { m ->
            val prep = m.groupValues[1]
            val hour = m.groupValues[2].toInt()
            val phrase = when (prep.lowercase()) {
                "o", "po" -> "godzinie ${PolishNumberWords.ordinalFeminineOblique(hour)}"
                "od", "do", "około", "koło" -> "godziny ${PolishNumberWords.ordinalFeminineOblique(hour)}"
                "przed" -> "godziną ${PolishNumberWords.ordinalUpTo999FeminineAccusative(hour)}"
                else -> "godzina ${PolishNumberWords.ordinalFeminineNominative(hour)}"
            }
            if (prep.isEmpty()) keepCase(m.value, phrase) else "$prep $phrase"
        }
    }

    // --- Lata ---
    private val YEAR_SPAN = Regex("""(?<!\p{L})([Oo]d)\s+((?:1\d|20)\d{2})\s+do\s+((?:1\d|20)\d{2})\s*(r\.|roku(?!\p{L}))""")
    private val YEAR_NAMED = Regex("""(?<!\p{L})([Rr]ok)\s+((?:1\d|20)\d{2})(?![\d\p{L}]|[.,–-]\d|\s*(?:zł|%))""")

    private val DAY_SPAN = Regex(
        """(?<!\p{L})([Oo]d)\s+([1-9]|[12]\d|3[01])\s+do\s+([1-9]|[12]\d|3[01])\s+(stycznia|lutego|marca|kwietnia|maja|czerwca|lipca|sierpnia|września|października|listopada|grudnia)(?!\p{L})""",
    )

    private fun expandYears(text: String): String {
        val days = DAY_SPAN.replace(text) { m ->
            val (prep, first, second, month) = m.destructured
            "$prep ${PolishNumberWords.ordinalMasculineGenitive(first.toInt())} do " +
                "${PolishNumberWords.ordinalMasculineGenitive(second.toInt())} $month"
        }
        val spans = YEAR_SPAN.replace(days) { m ->
            val (prep, first, second, suffix) = m.destructured
            val rest = days.substring(m.range.last + 1).trimStart()
            val dot = if (suffix == "r." && (rest.isEmpty() || rest.first().isUpperCase())) "." else ""
            "$prep ${PolishNumberWords.yearOrdinalGenitive(first.toInt())} do " +
                "${PolishNumberWords.yearOrdinalGenitive(second.toInt())} roku$dot"
        }
        return YEAR_NAMED.replace(spans) { m ->
            "${m.groupValues[1]} ${PolishNumberWords.yearOrdinalNominative(m.groupValues[2].toInt())}"
        }
    }

    // --- Dekady: "w latach 70.", "lata 80.", "z lat 90.", "w latach 70. i 80." ---
    private val DECADE_RANGE_OR_PAIR = Regex(
        """(?<![\p{L}\d])(?:([Zz]|[Oo]d|[Dd]o|[Ww]|[Pp]o|[Kk]ońca|[Kk]ońcu|[Pp]oczątku|[Pp]oczątek|[Pp]ołowy|[Pp]ołowie|[Pp]rzełomu|[Pp]rzełomie|[Kk]oniec)\s+)?(lata|latach|lat)\s+([2-9]0)(\.)?(?:\s*([–-])\s*|\s+(i|oraz|lub|albo|czy|do)\s+)([2-9]0)(\.)?(?![\d\p{L}]|[.,–-]\d)""",
        RegexOption.IGNORE_CASE,
    )
    private val DECADE_SINGLE = Regex(
        """(?<![\p{L}\d])(?:([Zz]|[Oo]d|[Dd]o|[Ww]|[Pp]o|[Kk]ońca|[Kk]ońcu|[Pp]oczątku|[Pp]oczątek|[Pp]ołowy|[Pp]ołowie|[Pp]rzełomu|[Pp]rzełomie|[Kk]oniec)\s+)?(lata|latach|lat)\s+([2-9]0)(\.)?(?![\d\p{L}]|[.,–-]\d|\s*(?:zł|%|km|kg|m(?!\p{L})|lat|roku|osobnik|gatunk|osób|ludzi|minut|sekund|godzin|procent|stopni|tys|mln|mld|szt))""",
        RegexOption.IGNORE_CASE,
    )
    private val CENTURY_AFTER_DECADE = Regex("""^(?:[IVX]+\s+(?:w\.|wiek\p{L}*)|n\.e\.|p\.n\.e\.)""")

    private fun decadeWord(noun: String, decade: Int): String =
        if (noun.equals("lata", ignoreCase = true)) {
            PolishNumberWords.decadeOrdinalNominative(decade)
        } else {
            PolishNumberWords.decadeOrdinalOblique(decade)
        }

    private fun trailingDecadeDot(fullText: String, endExclusive: Int, hadDot: Boolean): String {
        if (!hadDot) return ""
        val rest = fullText.substring(endExclusive).trimStart()
        if (rest.isEmpty()) return "."
        if (rest.first().isUpperCase() && !CENTURY_AFTER_DECADE.containsMatchIn(rest)) return "."
        return ""
    }

    private fun expandDecades(text: String): String {
        val pairs = DECADE_RANGE_OR_PAIR.replace(text) { m ->
            val prep = m.groupValues[1]
            val noun = m.groupValues[2]
            val d1 = m.groupValues[3].toInt()
            val rangeSep = m.groupValues[5]
            val wordConn = m.groupValues[6]
            val d2 = m.groupValues[7].toInt()
            val hadEndDot = m.groupValues[8].isNotEmpty()
            val prefix = if (prep.isEmpty()) noun else "$prep $noun"
            val connector = if (rangeSep.isNotEmpty()) "do" else wordConn
            val dot = trailingDecadeDot(text, m.range.last + 1, hadEndDot)
            "$prefix ${decadeWord(noun, d1)} $connector ${decadeWord(noun, d2)}$dot"
        }
        return DECADE_SINGLE.replace(pairs) { m ->
            val prep = m.groupValues[1]
            val noun = m.groupValues[2]
            val d = m.groupValues[3].toInt()
            val hadDot = m.groupValues[4].isNotEmpty()
            if (noun.equals("lat", ignoreCase = true) && prep.isEmpty() && !hadDot) return@replace m.value
            val prefix = if (prep.isEmpty()) noun else "$prep $noun"
            val dot = trailingDecadeDot(pairs, m.range.last + 1, hadDot)
            "$prefix ${decadeWord(noun, d)}$dot"
        }
    }

    // --- Ułamki zwykłe, tylko przed nazwą miary (żeby nie zepsuć adresów "5/7") ---
    private val FRACTION = Regex(
        """(?<![\p{L}\d/.,])([1-9])/([2-9]|10)(?=\s+(?:szklank|łyżk|łyżeczk|kostk|litr|kilogram|kg|l(?!\p{L})|godzin|sekund|minut|roku|porcj|opakowan|puszk|tabletk))""",
    )
    private val DENOMINATORS = arrayOf("drug", "trzec", "czwart", "piąt", "szóst", "siódm", "ósm", "dziewiąt", "dziesiąt")

    private fun expandFractions(text: String) = FRACTION.replace(text) { m ->
        val top = m.groupValues[1].toInt()
        val bottom = m.groupValues[2].toInt()
        if (top >= bottom) return@replace m.value
        if (top == 1 && bottom == 2) return@replace "pół"
        val stem = DENOMINATORS[bottom - 2]
        val ending = when {
            top == 1 -> if (bottom == 3) "ia" else "a"
            top <= 4 -> if (bottom <= 3) "ie" else "e"
            else -> if (bottom <= 3) "ich" else "ych"
        }
        val numerator = when (top) {
            1 -> "jedna"
            2 -> "dwie"
            else -> PolishNumberWords.cardinalInt(top)
        }
        "$numerator $stem$ending"
    }

    // --- Rodzaj i przypadek liczebników głównych ---
    private val FEMININE_SINGULAR = setOf(
        "książka", "osoba", "godzina", "minuta", "sekunda", "strona", "córka", "kobieta", "dziewczyna",
        "siostra", "doba", "noc", "sztuka", "szklanka", "łyżka", "łyżeczka", "tabletka", "rzecz",
        "sprawa", "firma", "szkoła", "złotówka", "butelka", "paczka", "kartka", "lekcja", "opcja", "wersja",
    )
    private val FEMININE_ACCUSATIVE = setOf(
        "książkę", "osobę", "godzinę", "minutę", "sekundę", "stronę", "córkę", "kobietę", "dziewczynę",
        "siostrę", "dobę", "sztukę", "szklankę", "łyżkę", "łyżeczkę", "tabletkę", "sprawę", "firmę",
        "szkołę", "złotówkę", "butelkę", "paczkę", "kartkę", "lekcję", "opcję", "wersję",
    )
    // Bez "miejsce" i "piętro": "1 miejsce" to zwykle "pierwsze miejsce"
    private val NEUTER_SINGULAR = setOf("dziecko", "okno", "jajko", "jabłko", "piwo", "auto", "pytanie", "zdanie", "słowo")
    private val FEMININE_PLURAL = setOf(
        "książki", "osoby", "godziny", "minuty", "sekundy", "strony", "córki", "kobiety", "dziewczyny",
        "siostry", "doby", "noce", "sztuki", "szklanki", "łyżki", "łyżeczki", "tabletki", "rzeczy",
        "sprawy", "firmy", "szkoły", "złotówki", "butelki", "paczki", "puszki", "kartki", "kromki",
        "lekcje", "opcje", "wersje", "części", "ulice",
    )

    private val ONE = Regex("""(?<![\p{L}\d.,/:–-])1\s+(\p{Ll}+)""")
    private val ENDS_IN_TWO = Regex("""(?<![\p{L}\d.,/:–-])(\d*2)(?=\s+(?:\p{Ll}+e\s+)?(\p{Ll}+))""")
    private val CHILDREN = Regex("""(?<!(?:od|do|dla|bez|u)\s)(?<![\p{L}\d.,/:–-])([2-5])(?=\s+dzieci(?!\p{L}))""")
    private val INSTRUMENTAL = Regex("""(?<![\p{L}\d.,/:–-])([2-4])(?=\s+(?:\p{Ll}+mi\s+)?\p{Ll}+(?:ami|dźmi|ećmi)(?!\p{L}))""")

    private val GENITIVE_PREPOSITION = Regex("""(?<!\p{L})(?i:od|do|z|ze|bez|podczas|około)\s+$""")

    // "3 synów" -> "trzech synów", "21 synów" -> "dwudziestu jeden synów"
    private val MASC_PERSONAL_GENITIVE = Regex(
        """(?<![\p{L}\d.,/:–-])([1-9]\d{0,2})(?=\s+(?:\p{Ll}+[yi]ch\s+){0,3}(?:synów|mężczyzn|chłopców|chłopaków|facetów|panów|braci|ludzi|gości|uczniów|studentów|nauczycieli|pracowników|klientów|mieszkańców|turystów|pasażerów|kierowców|lekarzy|żołnierzy|policjantów|strażaków|agentów|świadków|graczy|zawodników|napastników|bandytów|posłów|ministrów|dyrektorów)(?!\p{L}))""",
    )

    private fun agreeMasculinePersonal(text: String) = MASC_PERSONAL_GENITIVE.replace(text) { m ->
        val n = m.groupValues[1].toInt()
        if (n == 1) m.value else PolishNumberWords.cardinalGenitive(n.toLong())
    }

    private fun agreeGender(text: String): String {
        var res = ONE.replace(text) { m ->
            val noun = m.groupValues[1]
            val one = when (noun) {
                in FEMININE_SINGULAR -> "jedna"
                in FEMININE_ACCUSATIVE -> "jedną"
                in NEUTER_SINGULAR -> "jedno"
                else -> return@replace m.value
            }
            "$one $noun"
        }
        res = INSTRUMENTAL.replace(res) {
            when (it.value) {
                "2" -> "dwoma"
                "3" -> "trzema"
                else -> "czterema"
            }
        }
        res = CHILDREN.replace(res) { listOf("dwoje", "troje", "czworo", "pięcioro")[it.value.toInt() - 2] }
        val source = res
        return ENDS_IN_TWO.replace(source) { m ->
            // "z 2 strony", "od 2 minuty" obsługuje moduł liczebników porządkowych
            if (GENITIVE_PREPOSITION.containsMatchIn(source.substring(0, m.range.first))) return@replace m.value
            val n = m.groupValues[1].toLongOrNull() ?: return@replace m.value
            if (n % 100 == 12L || m.groupValues[2] !in FEMININE_PLURAL) return@replace m.value
            PolishNumberWords.cardinalLong(n).removeSuffix("dwa") + "dwie"
        }
    }

    fun beforeNumbers(text: String): String {
        var res = joinThousands(text)
        res = expandScales(res)
        res = expandAbbreviations(res)
        res = expandHours(res)
        res = expandYears(res)
        res = expandDecades(res)
        res = expandFractions(res)
        return agreeMasculinePersonal(agreeGender(res))
    }

    // --- Dopełniacz samodzielnych liczebników (po MathAndRangeNormalizer, przed standalone) ---
    private val GENITIVE_PREPS_STANDALONE = setOf(
        "poniżej", "powyżej", "blisko", "spośród", "wśród", "bez", "podczas",
        "od", "do", "z", "ze", "około", "oprócz", "prócz", "według", "mimo",
    )
    private val GENITIVE_GOVERNING_NOUNS = setOf(
        "analiza", "analizy", "analizę", "analizie",
        "badanie", "badania", "badań", "badaniu",
        "próba", "próby", "próbę", "próbie",
        "próbka", "próbki", "próbkę", "próbce",
        "przegląd", "przeglądzie", "porównanie", "porównania", "porównaniu",
        "ocena", "oceny", "ocenę", "ocenie",
        "pomiar", "pomiarze", "zestawienie", "zestawienia", "zestawieniu",
        "liczba", "liczby", "liczbę", "liczbie",
        "zbiór", "zbioru", "zbiorze", "spis", "spisie", "katalog", "katalogu",
        "opis", "opisie", "obserwacja", "obserwacji", "obserwację",
        "utrata", "utraty", "utratę", "utracie", "śmierć", "śmierci",
        "populacja", "populacji", "populację", "kolonia", "kolonii", "kolonię",
        "stado", "stada", "stadzie", "grupa", "grupy", "grupę", "grupie",
        "seria", "serii", "serię",
    )
    private val GENITIVE_STANDALONE_CONTEXT = Regex(
        """(?<![\p{L}\d])(?:((?:z|ze|od|do)\s+(?:około|ponad|prawie|przeszło|blisko|niemal|co\s+najmniej|najwyżej|maksymalnie|minimalnie))|(\p{L}+))\s+(\d{1,6})(?![\p{L}\d]|[.,]\d|-\p{L}|\s*[–-]\s*\d)""",
        RegexOption.IGNORE_CASE,
    )
    private val OKOLO_SINGLE_TIME_NOUN = Regex("""^\s+(?:minut|sekund|godzin|dni|lat)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val NEXT_LOWER_WORD = Regex("""^\s+(\p{Ll}+)""")
    // Rzeczownik w dopełniaczu liczby mnogiej po "Analiza 141 ...", w odróżnieniu od orzeczenia
    // po numerze jak w "Próbka 2 brzmi", "Liczba 15 wzrosła", "Seria 3 była udana".
    private val GENITIVE_PLURAL_ENDINGS = listOf(
        "ów", "ych", "ich", "ek", "ań", "eń", "yń", "ń", "ości", "ści", "ców", "ników", "arzy", "iów",
    )
    private val GENITIVE_PLURAL_IRREGULAR = setOf(
        "osób", "ludzi", "dni", "lat", "razy", "sztuk", "par", "minut", "sekund", "godzin", "złotych",
        "tygodni", "miesięcy", "dzieci", "oczu", "uszu", "koni", "gości", "ptaków", "zwierząt", "kobiet",
        "mężczyzn", "pacjentów", "przypadków", "próbek", "osobników", "gatunków",
        "firm", "stron", "miast", "miejsc", "drzew", "szkół", "klas", "gier", "aut",
    )
    private fun nextWordLooksLikeCountedNoun(after: String): Boolean {
        val w = NEXT_LOWER_WORD.find(after)?.groupValues?.get(1) ?: return false
        if (w in GENITIVE_PLURAL_IRREGULAR) return true
        return w.length >= 4 && GENITIVE_PLURAL_ENDINGS.any { w.endsWith(it) }
    }

    // Miejscownik po przyimku: "po 10 latach", "w 5 minutach", "po 1000 latach" (liczebnik >= 2).
    private val LOCATIVE_PLURAL_CONTEXT = Regex(
        """(?<![\p{L}\d])([Pp]o|[Ww]e?|[Nn]a|[Pp]rzy|[Oo])\s+(\d{1,6})\s+(\p{L}+(?:ach|ech))(?![\p{L}\d])""",
    )

    // Złożenia liczba+przymiotnik: "192-rdzeniowy" -> "stodziewięćdziesięciodwurdzeniowy", "12-letni" -> "dwunastoletni".
    private val NUMBER_ADJECTIVE_COMPOUND = Regex(
        """(?<![\p{L}\d.,-])(?:([Zz])\s+)?(?<![\p{L}\d.,-])(\d{1,3})-((?:letni|miesięczn|tygodniow|dniow|godzinn|minutow|sekundow|rdzeniow|wątkow|procentow|kilometrow|metrow|centymetrow|litrow|osobow|stronicow|calow|pikselow|megapikselow|bitow|kanałow|strunow|drzwiow|miejscow|pokojow|piętrow|poziomow|etapow|punktow|gwiazdkow|latk)\p{L}*)(?![\p{L}\d])""",
        RegexOption.IGNORE_CASE,
    )
    private val COMBINING_UNITS = listOf("", "jedno", "dwu", "trzy", "cztero", "pięcio", "sześcio", "siedmio", "ośmio", "dziewięcio")
    private val COMBINING_TEENS = listOf(
        "dziesięcio", "jedenasto", "dwunasto", "trzynasto", "czternasto", "piętnasto", "szesnasto",
        "siedemnasto", "osiemnasto", "dziewiętnasto",
    )
    private val COMBINING_TENS = listOf(
        "", "", "dwudziesto", "trzydziesto", "czterdziesto", "pięćdziesięcio", "sześćdziesięcio",
        "siedemdziesięcio", "osiemdziesięcio", "dziewięćdziesięcio",
    )
    private val COMBINING_HUNDREDS = listOf(
        "", "sto", "dwustu", "trzystu", "czterystu", "pięćset", "sześćset", "siedemset", "osiemset", "dziewięćset",
    )

    internal fun combiningForm(n: Int): String? {
        if (n !in 0..999) return null
        if (n == 0) return "zero"
        val h = n / 100
        val rem = n % 100
        val tail = when {
            rem == 0 -> ""
            rem < 10 -> COMBINING_UNITS[rem]
            rem < 20 -> COMBINING_TEENS[rem - 10]
            else -> COMBINING_TENS[rem / 10] + COMBINING_UNITS[rem % 10]
        }
        // "stuletni", ale "stodwudziestoletni"
        val hundreds = if (h == 1 && tail.isEmpty()) "stu" else COMBINING_HUNDREDS[h]
        return hundreds + tail
    }

    private fun numberAdjectiveCompounds(text: String): String =
        NUMBER_ADJECTIVE_COMPOUND.replace(text) { m ->
            val form = combiningForm(m.groupValues[2].toInt()) ?: return@replace m.value
            // "z stodziewięćdziesięcio..." / "z stuletnim" jest trudne do wymówienia: "ze st...".
            // Nie rozszerzamy na "siedmio-", "sześcio-" czy "szesnasto-".
            val prefix = when {
                m.groupValues[1].isEmpty() -> ""
                form.startsWith("st") -> "${m.groupValues[1]}e "
                else -> "${m.groupValues[1]} "
            }
            // "1-letni" -> "jednoletni"; "10-letni" -> "dziesięcioletni"; 100 -> "stuletni"
            prefix + form + m.groupValues[3]
        }

    fun beforeStandaloneNumbers(text: String): String = beforeStandaloneNumbersCore(numberAdjectiveCompounds(text))

    private fun beforeStandaloneNumbersCore(text: String): String =
        genitiveStandalone(
            LOCATIVE_PLURAL_CONTEXT.replace(text) { m ->
                val n = m.groupValues[2].toLongOrNull()
                if (n == null || n < 2L) m.value
                else "${m.groupValues[1]} ${PolishNumberWords.cardinalLocative(n)} ${m.groupValues[3]}"
            },
        )

    private fun genitiveStandalone(text: String): String = GENITIVE_STANDALONE_CONTEXT.replace(text) { m ->
        val compound = m.groupValues[1]
        val singleWord = m.groupValues[2]
        val rawNum = m.groupValues[3]
        val n = rawNum.toLongOrNull() ?: return@replace m.value
        val after = text.substring(m.range.last + 1)

        if (compound.isNotEmpty()) {
            return@replace "$compound ${PolishNumberWords.cardinalGenitive(n)}"
        }
        val lower = singleWord.lowercase()
        when {
            lower == "około" -> {
                if (n < 10L && OKOLO_SINGLE_TIME_NOUN.containsMatchIn(after)) return@replace m.value
                "$singleWord ${PolishNumberWords.cardinalGenitive(n)}"
            }
            lower in GENITIVE_PREPS_STANDALONE -> "$singleWord ${PolishNumberWords.cardinalGenitive(n)}"
            lower in GENITIVE_GOVERNING_NOUNS && n >= 2L && nextWordLooksLikeCountedNoun(after) ->
                "$singleWord ${PolishNumberWords.cardinalGenitive(n)}"
            else -> m.value
        }
    }

    // --- Godziny bez przyimka oraz wyniki i proporcje ---
    private val BARE_TIME = Regex("""(?<![\p{L}\d:.,])([01]?\d|2[0-3]):([0-5]\d)(?![\d:\p{L}]|[.,]\d)""")
    private val SCORE = Regex("""(?<![\p{L}\d:.,])(\d{1,3}):(\d{1,3})(?![\d:\p{L}]|[.,]\d)""")

    fun afterDates(text: String): String {
        val times = BARE_TIME.replace(text) {
            PolishNumberWords.ordinalFeminineNominative(it.groupValues[1].toInt()) + minutes(it.groupValues[2])
        }
        return SCORE.replace(times) {
            "${PolishNumberWords.cardinalInt(it.groupValues[1].toInt())} do " +
                PolishNumberWords.cardinalGenitive(it.groupValues[2].toLong())
        }
    }
}
