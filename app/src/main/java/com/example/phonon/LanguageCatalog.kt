package com.example.phonon

import java.util.Locale

/**
 * Pełny katalog 15 języków obsługiwanych przez Gradium Phonon TTS wraz z mapowaniem
 * ISO 639-1 <-> ISO 639-2/T wymaganym przez Android TextToSpeechService.
 */
object LanguageCatalog {
    data class LanguageInfo(
        val iso1: String,
        val iso3T: String,
        val defaultCountryIso3: String,
        val polishName: String,
        val nativeName: String,
        val sampleText: String,
    )

    val ALL: List<LanguageInfo> = listOf(
        LanguageInfo(
            iso1 = "pl",
            iso3T = "pol",
            defaultCountryIso3 = "POL",
            polishName = "Polski",
            nativeName = "Polski",
            sampleText = "To jest przykład syntezy mowy w języku polskim. Zażółć gęślą jaźń!",
        ),
        LanguageInfo(
            iso1 = "en",
            iso3T = "eng",
            defaultCountryIso3 = "USA",
            polishName = "Angielski",
            nativeName = "English",
            sampleText = "This is an example of speech synthesis in English.",
        ),
        LanguageInfo(
            iso1 = "de",
            iso3T = "deu",
            defaultCountryIso3 = "DEU",
            polishName = "Niemiecki",
            nativeName = "Deutsch",
            sampleText = "Dies ist ein Beispiel für Sprachsynthese auf Deutsch.",
        ),
        LanguageInfo(
            iso1 = "fr",
            iso3T = "fra",
            defaultCountryIso3 = "FRA",
            polishName = "Francuski",
            nativeName = "Français",
            sampleText = "Ceci est un exemple de synthèse vocale en français.",
        ),
        LanguageInfo(
            iso1 = "es",
            iso3T = "spa",
            defaultCountryIso3 = "ESP",
            polishName = "Hiszpański",
            nativeName = "Español",
            sampleText = "Este es un ejemplo de síntesis de voz en español.",
        ),
        LanguageInfo(
            iso1 = "pt",
            iso3T = "por",
            defaultCountryIso3 = "PRT",
            polishName = "Portugalski",
            nativeName = "Português",
            sampleText = "Este é um exemplo de síntese de voz em português.",
        ),
        LanguageInfo(
            iso1 = "it",
            iso3T = "ita",
            defaultCountryIso3 = "ITA",
            polishName = "Włoski",
            nativeName = "Italiano",
            sampleText = "Questo è un esempio di sintesi vocale in italiano.",
        ),
        LanguageInfo(
            iso1 = "nl",
            iso3T = "nld",
            defaultCountryIso3 = "NLD",
            polishName = "Niderlandzki",
            nativeName = "Nederlands",
            sampleText = "Dit is een voorbeeld van spraaksynthese in het Nederlands.",
        ),
        LanguageInfo(
            iso1 = "sv",
            iso3T = "swe",
            defaultCountryIso3 = "SWE",
            polishName = "Szwedzki",
            nativeName = "Svenska",
            sampleText = "Detta är ett exempel på talsyntes på svenska.",
        ),
        LanguageInfo(
            iso1 = "no",
            iso3T = "nor",
            defaultCountryIso3 = "NOR",
            polishName = "Norweski",
            nativeName = "Norsk",
            sampleText = "Dette er et eksempel på talesyntese på norsk.",
        ),
        LanguageInfo(
            iso1 = "fi",
            iso3T = "fin",
            defaultCountryIso3 = "FIN",
            polishName = "Fiński",
            nativeName = "Suomi",
            sampleText = "Tämä on esimerkki puhesynteesistä suomeksi.",
        ),
        LanguageInfo(
            iso1 = "ar",
            iso3T = "ara",
            defaultCountryIso3 = "SAU",
            polishName = "Arabski",
            nativeName = "العربية",
            sampleText = "هذا مثال على تركيب الكلام باللغة العربية.",
        ),
        LanguageInfo(
            iso1 = "hi",
            iso3T = "hin",
            defaultCountryIso3 = "IND",
            polishName = "Hindi",
            nativeName = "हिन्दी",
            sampleText = "यह हिंदी में वाक् संश्लेषण का एक उदाहरण है।",
        ),
        LanguageInfo(
            iso1 = "ja",
            iso3T = "jpn",
            defaultCountryIso3 = "JPN",
            polishName = "Japoński",
            nativeName = "日本語",
            sampleText = "これは日本語の音声合成の例です。",
        ),
        LanguageInfo(
            iso1 = "ko",
            iso3T = "kor",
            defaultCountryIso3 = "KOR",
            polishName = "Koreański",
            nativeName = "한국어",
            sampleText = "이것은 한국어 음성 합성의 예입니다.",
        ),
    )

    val SUPPORTED_CODES: List<String> = ALL.map { it.iso1 }

    private val byIso1 = ALL.associateBy { it.iso1 }
    private val byIso3T = ALL.associateBy { it.iso3T }

    /** Dodatkowe kody ISO 639-2/B i warianty używane historycznie przez Androida. */
    private val legacyAliases = mapOf(
        "fre" to "fr",
        "ger" to "de",
        "dut" to "nl",
        "nob" to "no",
        "nno" to "no",
    )

    fun toIso1(language: String?): String? {
        if (language.isNullOrBlank()) return null
        val normalized = language.trim().lowercase(Locale.ROOT)
        val primary = normalized.substringBefore('-').substringBefore('_')

        byIso1[primary]?.let { return it.iso1 }
        byIso3T[primary]?.let { return it.iso1 }
        legacyAliases[primary]?.let { return it }

        val iso3FromLocale = try {
            Locale.forLanguageTag(normalized.replace('_', '-')).isO3Language.lowercase(Locale.ROOT)
        } catch (_: Exception) {
            ""
        }
        return byIso3T[iso3FromLocale]?.iso1 ?: legacyAliases[iso3FromLocale]
    }

    fun toIso3T(iso1: String): String =
        byIso1[iso1.lowercase(Locale.ROOT)]?.iso3T
            ?: Locale.forLanguageTag(iso1).isO3Language

    fun info(codeOrIso3: String?): LanguageInfo? = toIso1(codeOrIso3)?.let { byIso1[it] }

    fun displayName(iso1: String): String =
        byIso1[iso1]?.let { "${it.polishName} (${it.iso1})" } ?: iso1

    fun sampleFor(language: String?): String? = info(language)?.sampleText

    fun iso3ListForSettings(iso1Codes: List<String>): ArrayList<String> {
        val out = LinkedHashSet<String>()
        for (code in iso1Codes) {
            val info = byIso1[code]
            val iso3 = info?.iso3T ?: runCatching { Locale.forLanguageTag(code).isO3Language }.getOrNull()
            if (iso3.isNullOrBlank()) continue
            out += iso3
            info?.defaultCountryIso3?.let { out += "$iso3-$it" }
            for (locale in Locale.getAvailableLocales()) {
                if (locale.language != code || locale.variant.isNotEmpty()) continue
                val country = try {
                    locale.isO3Country
                } catch (_: Exception) {
                    ""
                }
                if (country.isNotEmpty()) out += "$iso3-$country"
            }
        }
        return ArrayList(out)
    }
}
