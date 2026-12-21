package com.example.phonon

/**
 * Normalizator polskich skrótowców literowych i wyrazowych, w tym form odmienionych
 * przez przypadki z łącznikiem lub apostrofem (np. `ONZ-etu` -> `o-en-zetu`,
 * `IT-owców` -> `aj-ti-owców`, `PC-ta` -> `pe-ceta`).
 */
object AcronymNormalizer {
    private val INFLECTED_ACRONYM_REGEX = Regex("""(?<!\p{L})(iOS|[A-Z]{2,6})\s*[-'’]\s*([a-ząćęłńóśźż]{1,10})(?!\p{L})""")
    private val BARE_ACRONYM_REGEX = Regex("""(?<!\p{L})(iOS|[A-Z]{2,6})(?!\p{L})""")

    private val KNOWN_SPELLED_ACRONYMS: Map<String, String> = mapOf(
        "AI" to "ej-aj",
        "API" to "ej-pi-aj",
        "APK" to "a-pe-ka",
        "ATM" to "a-te-em",
        "BBC" to "bi-bi-si",
        "BHP" to "be-ha-pe",
        "CBA" to "ce-be-a",
        "CBŚ" to "ce-be-eś",
        "CD" to "ce-de",
        "CEO" to "si-i-o",
        "CIA" to "si-aj-ej",
        "CNN" to "si-en-en",
        "CPU" to "si-pi-ju",
        "CSS" to "si-es-es",
        "DJ" to "di-dżej",
        "DNS" to "de-en-es",
        "DSP" to "de-es-pe",
        "DVD" to "de-fał-de",
        "EU" to "e-u",
        "FBI" to "ef-bi-aj",
        "FFI" to "ef-ef-i",
        "FPS" to "ef-pe-es",
        "FTP" to "ef-te-pe",
        "GB" to "gie-be",
        "GPS" to "gie-pe-es",
        "GPU" to "dżi-pi-ju",
        "GUS" to "gus",
        "HBO" to "ejcz-bi-oł",
        "HDD" to "ejcz-di-di",
        "HD" to "ha-de",
        "HF" to "ha-ef",
        "HR" to "ejcz-ar",
        "HTML" to "ejcz-ti-em-el",
        "HTTP" to "ha-te-te-pe",
        "HTTPS" to "ha-te-te-pe-es",
        "ID" to "aj-di",
        "IOS" to "aj-o-es",
        "iOS" to "aj-o-es",
        "IP" to "aj-pi",
        "IT" to "aj-ti",
        "JNI" to "jot-en-i",
        "KRS" to "ka-er-es",
        "LCD" to "el-ce-de",
        "MB" to "em-be",
        "MMS" to "em-em-es",
        "MSZ" to "em-es-zet",
        "NASA" to "nasa",
        "NBA" to "en-bi-ej",
        "NBP" to "en-be-pe",
        "NDK" to "en-de-ka",
        "NFZ" to "en-ef-zet",
        "NHL" to "en-ejcz-el",
        "NSA" to "en-es-ej",
        "OK" to "o-kej",
        "ONZ" to "o-en-zet",
        "OS" to "o-es",
        "PC" to "pe-ce",
        "PCM" to "pe-ce-em",
        "PDF" to "pe-de-ef",
        "PKB" to "pe-ka-be",
        "PKP" to "pe-ka-pe",
        "PL" to "pe-el",
        "PR" to "pi-ar",
        "PRL" to "pe-er-el",
        "PWN" to "pe-wu-en",
        "RGB" to "er-gie-be",
        "RMF" to "er-em-ef",
        "RP" to "er-pe",
        "RTV" to "er-te-fał",
        "SAF" to "es-a-ef",
        "SDK" to "es-de-ka",
        "SMS" to "es-em-es",
        "SQL" to "es-kju-el",
        "SSD" to "es-es-di",
        "SSH" to "es-es-ha",
        "SSML" to "es-es-em-el",
        "TTS" to "te-te-es",
        "TV" to "te-fał",
        "TVN" to "te-fał-en",
        "TVP" to "te-fał-pe",
        "UE" to "u-e",
        "UFC" to "ju-ef-si",
        "UI" to "ju-aj",
        "UK" to "ju-kej",
        "URL" to "u-er-el",
        "USA" to "u-es-a",
        "USB" to "u-es-be",
        "UX" to "ju-iks",
        "VIP" to "wip",
        "VPN" to "fał-pe-en",
        "XML" to "iks-em-el",
    )

    private val NON_SPELLED_UPPERCASE = setOf(
        "STOP", "ALARM", "UWAGA", "BRAWO", "KONIEC", "START", "TEST",
        "NATO", "ZUS", "PAN", "NIP", "PESEL", "PIT", "VAT", "PIN", "SIM",
        "LED", "OLED", "RAM", "ROM", "MON", "WIFI", "WSOLA", "JSON", "GGUF",
        // Liczby rzymskie (gdy pozostały poza kontekstem gramatycznym)
        "II", "III", "IV", "VI", "VII", "VIII", "IX", "XI", "XII",
        "XIII", "XIV", "XV", "XVI", "XVII", "XVIII", "XIX", "XX",
        "XXI", "XXII", "XXIII", "XXIV", "XXV", "XXVI", "XXVII", "XXVIII", "XXIX", "XXX",
    )

    // Skrótowce czytane jak zwykłe wyrazy — zapis małą literą zapobiega literowaniu ich przez model TTS.
    private val SPOKEN_AS_WORD_LOWERCASE = mapOf(
        "RAM" to "ram",
        "ROM" to "rom",
        "LED" to "led",
        "OLED" to "oled",
        "PIN" to "pin",
        "SIM" to "sim",
        "NATO" to "nato",
        "ZUS" to "zus",
        "NIP" to "nip",
        "PESEL" to "pesel",
        "PIT" to "pit",
        "MON" to "mon",
    )

    private val VOWELS = setOf('A', 'E', 'I', 'O', 'U', 'Y')

    private val POLISH_LETTER_NAMES = mapOf(
        'A' to "a", 'B' to "be", 'C' to "ce", 'D' to "de", 'E' to "e",
        'F' to "ef", 'G' to "gie", 'H' to "ha", 'I' to "i", 'J' to "jot",
        'K' to "ka", 'L' to "el", 'M' to "em", 'N' to "en", 'O' to "o",
        'P' to "pe", 'Q' to "ku", 'R' to "er", 'S' to "es", 'T' to "te",
        'U' to "u", 'V' to "fał", 'W' to "wu", 'X' to "iks", 'Y' to "igrek",
        'Z' to "zet",
    )

    // Końcówki fleksyjne łączone bez myślnika ze spółgłoskowymi nazwami liter (np. es-em-esa, pe-de-efy)
    private val DIRECT_CASE_SUFFIXES = setOf(
        "a", "u", "y", "i", "e", "em", "ie", "om", "ach", "ami", "ów", "owi",
    )

    // Końcówki po "PC" -> "pe-ceta", "pe-cetem", "pe-cecie"
    private val PC_SUFFIX_MAP = mapOf(
        "ta" to "ta",
        "tu" to "tu",
        "tem" to "tem",
        "ty" to "ty",
        "tów" to "tów",
        "towi" to "towi",
        "cie" to "cie",
    )

    fun normalize(text: String): String {
        if (text.isEmpty()) return text

        // 1. Najpierw formy odmienione z myślnikiem/apostrofem (np. ONZ-etu, IT-owców, PC-ta)
        var result = INFLECTED_ACRONYM_REGEX.replace(text) { match ->
            val acronym = match.groupValues[1]
            val suffix = match.groupValues[2]
            expandInflected(acronym, suffix)
        }

        // 2. Następnie samodzielne skrótowce wielkimi literami
        result = BARE_ACRONYM_REGEX.replace(result) { match ->
            val token = match.groupValues[1]
            expandBareOrKeep(token)
        }

        return result
    }

    private fun expandBareOrKeep(token: String): String {
        SPOKEN_AS_WORD_LOWERCASE[token]?.let { return it }
        if (token in NON_SPELLED_UPPERCASE) return token
        KNOWN_SPELLED_ACRONYMS[token]?.let { return it }

        // Nie rozbijaj słów z samogłoskami (np. krzyczane słowa w wersalikach typu "POMOCY", "UCIECZKA"),
        // chyba że skrótowiec nie ma samogłosek (np. "KRS", "PKS", "BHP", "RTV")
        val hasVowel = token.any { it in VOWELS }
        if (hasVowel) return token

        return spellOut(token)
    }

    private fun expandInflected(acronym: String, rawSuffix: String): String {
        val suffix = rawSuffix.lowercase()
        val base = KNOWN_SPELLED_ACRONYMS[acronym] ?: spellOut(acronym)
        val lastChar = acronym.last()

        // Wzorzec: ONZ-etu -> o-en-zetu, NFZ-ecie -> en-ef-zecie
        if (lastChar == 'Z' && base.endsWith("zet") && suffix.startsWith("e")) {
            val stemPrefix = base.removeSuffix("zet")
            val mergedEnding = when (suffix) {
                "ecie" -> "zecie"
                else -> "z$suffix"
            }
            return "$stemPrefix$mergedEnding"
        }

        // Wzorzec: PC-ta -> pe-ceta, PC-tem -> pe-cetem
        if (lastChar == 'C' && base.endsWith("ce") && suffix in PC_SUFFIX_MAP) {
            return "$base$suffix"
        }

        // Wzorzec: IT-owców -> aj-ti-owców, PKP-owski -> pe-ka-pe-owski
        if (suffix.startsWith("ow") || suffix.startsWith("sk") || suffix.startsWith("iz") || suffix.length >= 4) {
            return "$base-$suffix"
        }

        // Wzorzec: TTS-a -> te-te-esa, PDF-y -> pe-de-efy, SMS-em -> es-em-esem
        val baseLast = base.lastOrNull()
        val endsWithConsonant = baseLast != null && baseLast !in setOf('a', 'e', 'i', 'o', 'u', 'y', 'ó', 'ą', 'ę')
        return if (endsWithConsonant && suffix in DIRECT_CASE_SUFFIXES) {
            "$base$suffix"
        } else {
            "$base-$suffix"
        }
    }

    private fun spellOut(acronym: String): String {
        val sb = StringBuilder(acronym.length * 4)
        for (i in acronym.indices) {
            if (i > 0) sb.append('-')
            sb.append(POLISH_LETTER_NAMES[acronym[i]] ?: acronym[i].lowercaseChar().toString())
        }
        return sb.toString()
    }
}
