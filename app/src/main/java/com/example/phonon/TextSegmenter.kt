package com.example.phonon

data class TextSegment(
    val text: String,
    val pauseAfterMs: Int,
    val isHeading: Boolean,
)

/**
 * Dzieli tekst wejściowy po znakach nowej linii i wykrywa tytuły/nagłówki
 * (linie bez końcowego znaku interpunkcyjnego), dopisując kropkę dla naturalnego
 * obniżenia intonacji oraz przypisując odpowiedni czas pauzy PCM.
 */
object TextSegmenter {
    const val DEFAULT_HEADING_PAUSE_MS = 550
    const val DEFAULT_PARAGRAPH_PAUSE_MS = 300

    private val LINE_SPLIT_REGEX = Regex("\\r?\\n+")
    private val SENTENCE_ENDINGS = setOf('.', '!', '?', ':', ';', '…')

    fun segment(
        rawText: String,
        headingPauseMs: Int = DEFAULT_HEADING_PAUSE_MS,
        paragraphPauseMs: Int = DEFAULT_PARAGRAPH_PAUSE_MS,
    ): List<TextSegment> {
        if (rawText.isBlank()) return emptyList()

        val endsWithNewline = rawText
            .trimEnd { it == ' ' || it == '\t' }
            .let { it.endsWith('\n') || it.endsWith('\r') }

        val lines = rawText
            .split(LINE_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (lines.isEmpty()) return emptyList()

        return lines.mapIndexed { index, line ->
            val endsWithPunctuation = line.last() in SENTENCE_ENDINGS
            val isHeading = !endsWithPunctuation
            val normalizedText = if (isHeading) "$line." else line
            val isLast = index == lines.lastIndex
            val pauseMs = when {
                isLast && !endsWithNewline -> 0
                isHeading -> headingPauseMs.coerceAtLeast(0)
                else -> paragraphPauseMs.coerceAtLeast(0)
            }
            TextSegment(
                text = normalizedText,
                pauseAfterMs = pauseMs,
                isHeading = isHeading,
            )
        }
    }

    /**
     * Generuje bufor ciszy 16-bit mono PCM (parzysta liczba zerowych bajtów)
     * dla podanej częstotliwości próbkowania [sampleRate] i czasu [pauseMs].
     */
    fun buildSilencePcm16(sampleRate: Int, pauseMs: Int): ByteArray {
        if (sampleRate <= 0 || pauseMs <= 0) return ByteArray(0)
        val byteCount = (sampleRate * 2 * (pauseMs / 1000.0)).toInt() and 0x7FFFFFFE
        return if (byteCount > 0) ByteArray(byteCount) else ByteArray(0)
    }
}
