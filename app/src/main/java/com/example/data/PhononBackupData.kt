package com.example.data

import com.example.phonon.EmotionTextAnalyzer
import com.example.phonon.SamplingTemperature
import com.example.phonon.TextSegmenter

/**
 * Struktura kopii zapasowej ustawień Phonon TTS oraz własnego słownika wymowy (format JSON).
 * Nie zawiera tokena Hugging Face (`hfToken`), aby dane uwierzytelniające pozostawały
 * wyłącznie w sprzętowym Android KeyStore.
 */
data class PhononBackupData(
    val version: Int = CURRENT_VERSION,
    val exportedAtEpochMs: Long = System.currentTimeMillis(),
    val customDictionary: List<CustomPronunciationRule> = emptyList(),
    val titlePauseMs: Int = TextSegmenter.DEFAULT_HEADING_PAUSE_MS,
    val paragraphPauseMs: Int = TextSegmenter.DEFAULT_PARAGRAPH_PAUSE_MS,
    val autoProsodyEnabled: Boolean = true,
    val expressionIntensityPercent: Int = EmotionTextAnalyzer.DEFAULT_EXPRESSION_INTENSITY_PERCENT,
    val samplingTemperaturePercent: Int = SamplingTemperature.DEFAULT_PERCENT,
    val dynamicTemperatureEnabled: Boolean = false,
    val polishNormalizationEnabled: Boolean = true,
    val smartBatterySaverEnabled: Boolean = true,
    val lookaheadPrefetchEnabled: Boolean = true,
    val skipFootnotesAndSeparators: Boolean = true,
    val autoEnglishPronunciationEnabled: Boolean = true,
    val activeModelId: String = ModelCatalog.DEFAULT_MODEL_ID,
    val narratorVoice: String? = null,
    val dialogueVoice: String? = null,
    val activeVoiceByModel: Map<String, String> = emptyMap(),
    val dialogueVoiceByModel: Map<String, String> = emptyMap(),
    val testSpeechRate: Int = 100,
    val testPitch: Int = 100,
) {
    fun toJsonString(): String {
        val sb = StringBuilder(512)
        sb.append("{\n")
        appendField(sb, "app", APP_IDENTIFIER, comma = true)
        appendField(sb, "version", version, comma = true)
        appendField(sb, "exportedAtEpochMs", exportedAtEpochMs, comma = true)
        appendField(sb, "titlePauseMs", titlePauseMs, comma = true)
        appendField(sb, "paragraphPauseMs", paragraphPauseMs, comma = true)
        appendField(sb, "autoProsodyEnabled", autoProsodyEnabled, comma = true)
        appendField(sb, "expressionIntensityPercent", expressionIntensityPercent, comma = true)
        appendField(sb, "samplingTemperaturePercent", samplingTemperaturePercent, comma = true)
        appendField(sb, "dynamicTemperatureEnabled", dynamicTemperatureEnabled, comma = true)
        appendField(sb, "polishNormalizationEnabled", polishNormalizationEnabled, comma = true)
        appendField(sb, "smartBatterySaverEnabled", smartBatterySaverEnabled, comma = true)
        appendField(sb, "lookaheadPrefetchEnabled", lookaheadPrefetchEnabled, comma = true)
        appendField(sb, "skipFootnotesAndSeparators", skipFootnotesAndSeparators, comma = true)
        appendField(sb, "autoEnglishPronunciationEnabled", autoEnglishPronunciationEnabled, comma = true)
        appendField(sb, "activeModelId", activeModelId, comma = true)
        if (!narratorVoice.isNullOrBlank()) {
            appendField(sb, "narratorVoice", narratorVoice, comma = true)
        }
        if (!dialogueVoice.isNullOrBlank()) {
            appendField(sb, "dialogueVoice", dialogueVoice, comma = true)
        }
        appendField(sb, "testSpeechRate", testSpeechRate, comma = true)
        appendField(sb, "testPitch", testPitch, comma = true)
        appendStringMap(sb, "activeVoiceByModel", activeVoiceByModel, comma = true)
        appendStringMap(sb, "dialogueVoiceByModel", dialogueVoiceByModel, comma = true)
        appendDictionaryArray(sb, "customDictionary", customDictionary, comma = false)
        sb.append("}")
        return sb.toString()
    }

    companion object {
        const val CURRENT_VERSION = 1
        const val APP_IDENTIFIER = "PhononTTS"

        fun fromPreferences(prefs: AppPreferences): PhononBackupData {
            val activeModel = prefs.activeModelId.ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
            return PhononBackupData(
                version = CURRENT_VERSION,
                exportedAtEpochMs = System.currentTimeMillis(),
                customDictionary = prefs.customDictionary,
                titlePauseMs = prefs.headingPauseMs,
                paragraphPauseMs = prefs.paragraphPauseMs,
                autoProsodyEnabled = prefs.autoProsodyEnabled,
                expressionIntensityPercent = prefs.expressionIntensityPercent,
                samplingTemperaturePercent = prefs.samplingTemperaturePercent,
                dynamicTemperatureEnabled = prefs.dynamicTemperatureEnabled,
                polishNormalizationEnabled = prefs.polishNormalizationEnabled,
                smartBatterySaverEnabled = prefs.smartBatterySaverEnabled,
                lookaheadPrefetchEnabled = prefs.lookaheadPrefetchEnabled,
                skipFootnotesAndSeparators = prefs.skipFootnotesAndSeparators,
                autoEnglishPronunciationEnabled = prefs.autoEnglishPronunciationEnabled,
                activeModelId = activeModel,
                narratorVoice = prefs.activeVoiceByModel[activeModel],
                dialogueVoice = prefs.dialogueVoiceByModel[activeModel],
                activeVoiceByModel = prefs.activeVoiceByModel,
                dialogueVoiceByModel = prefs.dialogueVoiceByModel,
                testSpeechRate = prefs.testSpeechRate,
                testPitch = prefs.testPitch,
            )
        }

        @Suppress("UNCHECKED_CAST")
        fun fromJson(raw: String): PhononBackupData {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                throw IllegalArgumentException("Plik kopii zapasowej jest pusty.")
            }
            val parsed = try {
                JsonMiniParser(trimmed).parseRootObject()
            } catch (e: Exception) {
                throw IllegalArgumentException("Wybrany plik nie zawiera poprawnego formatu JSON.", e)
            }

            val knownKeys = listOf(
                "customDictionary",
                "titlePauseMs",
                "headingPauseMs",
                "paragraphPauseMs",
                "autoProsodyEnabled",
                "expressionIntensityPercent",
                "samplingTemperaturePercent",
                "dynamicTemperatureEnabled",
                "polishNormalizationEnabled",
                "narratorVoice",
                "dialogueVoice",
                "version",
            )
            if (knownKeys.none { parsed.containsKey(it) }) {
                throw IllegalArgumentException("Plik JSON nie jest poprawną kopią zapasową Phonon TTS.")
            }

            val dictList = mutableListOf<CustomPronunciationRule>()
            val seenOriginals = HashSet<String>()
            val dictRaw = parsed["customDictionary"] as? List<*>
            dictRaw?.forEach { entry ->
                val item = entry as? Map<*, *> ?: return@forEach
                val orig = (item["original"] as? String)?.trim().orEmpty()
                val phon = (item["phonetic"] as? String)?.trim().orEmpty()
                if (orig.isNotEmpty() && phon.isNotEmpty() && seenOriginals.add(orig.lowercase())) {
                    dictList += CustomPronunciationRule(original = orig, phonetic = phon)
                }
            }

            val activeVoices = parseStringMap(parsed["activeVoiceByModel"] as? Map<*, *>).toMutableMap()
            val dialogueVoices = parseStringMap(parsed["dialogueVoiceByModel"] as? Map<*, *>).toMutableMap()

            val activeModelId = (parsed["activeModelId"] as? String)
                ?.trim()
                ?.ifEmpty { ModelCatalog.DEFAULT_MODEL_ID }
                ?: ModelCatalog.DEFAULT_MODEL_ID
            val narratorVoice = (parsed["narratorVoice"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val dialogueVoice = (parsed["dialogueVoice"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            if (narratorVoice != null && activeModelId !in activeVoices) {
                activeVoices[activeModelId] = narratorVoice
            }
            if (dialogueVoice != null && activeModelId !in dialogueVoices) {
                dialogueVoices[activeModelId] = dialogueVoice
            }

            val rawTitlePause = when {
                parsed.containsKey("titlePauseMs") -> optInt(parsed["titlePauseMs"], TextSegmenter.DEFAULT_HEADING_PAUSE_MS)
                parsed.containsKey("headingPauseMs") -> optInt(parsed["headingPauseMs"], TextSegmenter.DEFAULT_HEADING_PAUSE_MS)
                else -> TextSegmenter.DEFAULT_HEADING_PAUSE_MS
            }

            return PhononBackupData(
                version = optInt(parsed["version"], CURRENT_VERSION),
                exportedAtEpochMs = optLong(parsed["exportedAtEpochMs"], System.currentTimeMillis()),
                customDictionary = dictList,
                titlePauseMs = rawTitlePause.coerceIn(0, 1500),
                paragraphPauseMs = optInt(parsed["paragraphPauseMs"], TextSegmenter.DEFAULT_PARAGRAPH_PAUSE_MS)
                    .coerceIn(0, 1000),
                autoProsodyEnabled = optBoolean(parsed["autoProsodyEnabled"], true),
                expressionIntensityPercent = optInt(
                    parsed["expressionIntensityPercent"],
                    EmotionTextAnalyzer.DEFAULT_EXPRESSION_INTENSITY_PERCENT,
                ).coerceIn(0, 150),
                samplingTemperaturePercent = SamplingTemperature.clampPercent(
                    optInt(parsed["samplingTemperaturePercent"], SamplingTemperature.DEFAULT_PERCENT),
                ),
                dynamicTemperatureEnabled = optBoolean(parsed["dynamicTemperatureEnabled"], false),
                polishNormalizationEnabled = optBoolean(parsed["polishNormalizationEnabled"], true),
                smartBatterySaverEnabled = optBoolean(parsed["smartBatterySaverEnabled"], true),
                lookaheadPrefetchEnabled = optBoolean(parsed["lookaheadPrefetchEnabled"], true),
                skipFootnotesAndSeparators = optBoolean(parsed["skipFootnotesAndSeparators"], true),
                autoEnglishPronunciationEnabled = optBoolean(parsed["autoEnglishPronunciationEnabled"], true),
                activeModelId = activeModelId,
                narratorVoice = narratorVoice,
                dialogueVoice = dialogueVoice,
                activeVoiceByModel = activeVoices,
                dialogueVoiceByModel = dialogueVoices,
                testSpeechRate = optInt(parsed["testSpeechRate"], 100).coerceIn(50, 250),
                testPitch = optInt(parsed["testPitch"], 100).coerceIn(50, 200),
            )
        }

        private fun optInt(value: Any?, default: Int): Int = when (value) {
            is Number -> value.toInt()
            is String -> value.toIntOrNull() ?: default
            else -> default
        }

        private fun optLong(value: Any?, default: Long): Long = when (value) {
            is Number -> value.toLong()
            is String -> value.toLongOrNull() ?: default
            else -> default
        }

        private fun optBoolean(value: Any?, default: Boolean): Boolean = when (value) {
            is Boolean -> value
            is String -> value.toBooleanStrictOrNull() ?: default
            else -> default
        }

        private fun parseStringMap(raw: Map<*, *>?): Map<String, String> {
            if (raw == null) return emptyMap()
            return buildMap {
                raw.forEach { (k, v) ->
                    val key = (k as? String)?.trim().orEmpty()
                    val value = (v as? String)?.trim().orEmpty()
                    if (key.isNotEmpty() && value.isNotEmpty()) {
                        put(key, value)
                    }
                }
            }
        }

        private fun appendField(sb: StringBuilder, key: String, value: Any, comma: Boolean) {
            sb.append("  ").append(quote(key)).append(": ")
            when (value) {
                is String -> sb.append(quote(value))
                is Number, is Boolean -> sb.append(value.toString())
                else -> sb.append(quote(value.toString()))
            }
            if (comma) sb.append(',')
            sb.append('\n')
        }

        private fun appendStringMap(sb: StringBuilder, key: String, map: Map<String, String>, comma: Boolean) {
            sb.append("  ").append(quote(key)).append(": {")
            val entries = map.entries.filter { it.key.isNotBlank() && it.value.isNotBlank() }
            if (entries.isNotEmpty()) {
                sb.append('\n')
                entries.forEachIndexed { idx, (k, v) ->
                    sb.append("    ").append(quote(k)).append(": ").append(quote(v))
                    if (idx < entries.lastIndex) sb.append(',')
                    sb.append('\n')
                }
                sb.append("  }")
            } else {
                sb.append('}')
            }
            if (comma) sb.append(',')
            sb.append('\n')
        }

        private fun appendDictionaryArray(
            sb: StringBuilder,
            key: String,
            rules: List<CustomPronunciationRule>,
            comma: Boolean,
        ) {
            sb.append("  ").append(quote(key)).append(": [")
            if (rules.isNotEmpty()) {
                sb.append('\n')
                rules.forEachIndexed { idx, rule ->
                    sb.append("    {\n")
                    sb.append("      \"original\": ").append(quote(rule.original)).append(",\n")
                    sb.append("      \"phonetic\": ").append(quote(rule.phonetic)).append('\n')
                    sb.append("    }")
                    if (idx < rules.lastIndex) sb.append(',')
                    sb.append('\n')
                }
                sb.append("  ]")
            } else {
                sb.append(']')
            }
            if (comma) sb.append(',')
            sb.append('\n')
        }

        private fun quote(text: String): String {
            val out = StringBuilder(text.length + 4)
            out.append('"')
            for (ch in text) {
                when (ch) {
                    '"' -> out.append("\\\"")
                    '\\' -> out.append("\\\\")
                    '\b' -> out.append("\\b")
                    '\u000C' -> out.append("\\f")
                    '\n' -> out.append("\\n")
                    '\r' -> out.append("\\r")
                    '\t' -> out.append("\\t")
                    else -> {
                        if (ch.code < 0x20) {
                            out.append(String.format("\\u%04x", ch.code))
                        } else {
                            out.append(ch)
                        }
                    }
                }
            }
            out.append('"')
            return out.toString()
        }
    }
}

private class JsonMiniParser(private val src: String) {
    private var pos = 0

    fun parseRootObject(): Map<String, Any?> {
        skipWhitespace()
        val obj = parseObject()
        skipWhitespace()
        if (pos != src.length) {
            throw IllegalArgumentException("Unexpected trailing characters at $pos")
        }
        return obj
    }

    private fun parseValue(): Any? {
        skipWhitespace()
        if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON")
        return when (src[pos]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't' -> parseLiteral("true", true)
            'f' -> parseLiteral("false", false)
            'n' -> parseLiteral("null", null)
            '-', in '0'..'9' -> parseNumber()
            else -> throw IllegalArgumentException("Unexpected char '${src[pos]}' at $pos")
        }
    }

    private fun parseObject(): Map<String, Any?> {
        expect('{')
        val map = LinkedHashMap<String, Any?>()
        skipWhitespace()
        if (peek('}')) {
            pos++
            return map
        }
        while (true) {
            skipWhitespace()
            val key = parseString()
            skipWhitespace()
            expect(':')
            val value = parseValue()
            map[key] = value
            skipWhitespace()
            if (peek('}')) {
                pos++
                return map
            }
            expect(',')
        }
    }

    private fun parseArray(): List<Any?> {
        expect('[')
        val list = ArrayList<Any?>()
        skipWhitespace()
        if (peek(']')) {
            pos++
            return list
        }
        while (true) {
            list += parseValue()
            skipWhitespace()
            if (peek(']')) {
                pos++
                return list
            }
            expect(',')
        }
    }

    private fun parseString(): String {
        expect('"')
        val sb = StringBuilder()
        while (pos < src.length) {
            val ch = src[pos++]
            when (ch) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
                    val esc = src[pos++]
                    when (esc) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > src.length) throw IllegalArgumentException("Invalid unicode escape")
                            val hex = src.substring(pos, pos + 4)
                            sb.append(hex.toInt(16).toChar())
                            pos += 4
                        }
                        else -> throw IllegalArgumentException("Invalid escape '\\$esc'")
                    }
                }
                else -> sb.append(ch)
            }
        }
        throw IllegalArgumentException("Unterminated string")
    }

    private fun parseNumber(): Number {
        val start = pos
        if (src[pos] == '-') pos++
        var isFloat = false
        while (pos < src.length) {
            val ch = src[pos]
            if (ch in '0'..'9') {
                pos++
            } else if (ch == '.' || ch == 'e' || ch == 'E' || ch == '+' || ch == '-') {
                if (ch == '-' && pos == start) {
                    pos++
                } else {
                    isFloat = true
                    pos++
                }
            } else {
                break
            }
        }
        val token = src.substring(start, pos)
        return if (isFloat) token.toDouble() else token.toLong()
    }

    private fun parseLiteral(literal: String, result: Any?): Any? {
        if (!src.startsWith(literal, pos)) {
            throw IllegalArgumentException("Expected '$literal' at $pos")
        }
        pos += literal.length
        return result
    }

    private fun skipWhitespace() {
        while (pos < src.length && src[pos].isWhitespace()) {
            pos++
        }
    }

    private fun expect(expected: Char) {
        if (pos >= src.length || src[pos] != expected) {
            throw IllegalArgumentException("Expected '$expected' at $pos")
        }
        pos++
    }

    private fun peek(ch: Char): Boolean = pos < src.length && src[pos] == ch
}
