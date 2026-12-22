package com.example.phonon

import kotlin.math.pow

enum class Emotion {
    ANGER,
    SADNESS,
    WHISPER,
    JOY,
    QUESTION,
    NEUTRAL,
}

data class ProsodyProfile(
    val emotion: Emotion = Emotion.NEUTRAL,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val volume: Float = 1.0f,
    val pauseAfterMs: Int = 0,
)

data class AnalyzedSentence(
    val text: String,
    val isDialogue: Boolean,
    val isHeading: Boolean,
    val prosody: ProsodyProfile,
)

/**
 * Szybki (< 1 ms/zdanie), w pełni lokalny analizator polskiego tekstu, dialogów,
 * emocji, tagów użytkownika (`[szept]`, `[złość]`, ...) oraz podstawowego SSML
 * (`<speak>`, `<prosody>`, `<break>`).
 */
object EmotionTextAnalyzer {
    const val DEFAULT_SENTENCE_PAUSE_MS = 0
    const val DEFAULT_EXPRESSION_INTENSITY_PERCENT = 100
    const val MIN_SEGMENT_LENGTH = 40
    const val MIN_WRAPPED_LINE_LENGTH = 40
    const val MAX_NEUTRAL_BATCH_LENGTH = 300
    const val FAST_FIRST_CHUNK_MAX_LENGTH = 90
    const val FAST_FIRST_CHUNK_SPLIT_MIN_INDEX = 50
    const val ACTION_SENTENCE_MAX_LENGTH = 35
    const val ACTION_SCENE_SPEED = 1.00f
    const val ACTION_SCENE_PAUSE_MS = 100
    const val EXCLAMATION_DIALOGUE_SPEED = 1.03f
    const val EXCLAMATION_DIALOGUE_VOLUME = 1.08f
    const val LONG_NARRATION_THRESHOLD = 150
    const val LONG_NARRATION_SPEED = 1.00f

    private val LINE_SPLIT_REGEX = Regex("\\r?\\n+")
    private val MULTI_SPACE_REGEX = Regex("[ \\t\\u00A0]+")
    private val CONJUNCTION_SPLIT_REGEX = Regex(
        """\s+(?=(?:i|oraz|a|ale|lecz|lub|albo|czy|że|bo|gdyż|ponieważ|więc|jednak|kiedy|gdy|który|która|które|którzy|gdzie|zanim)\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val COMPOUND_CONJ_BEFORE_ZE = setOf(
        "mimo", "pomimo", "chyba", "dlatego", "jako", "bardziej",
        "zważywszy", "szczególnie", "zwłaszcza", "tak", "tyle",
    )
    private val COMPOUND_CONJ_BEFORE_GDY = setOf("podczas", "nawet")
    private val COMPOUND_CONJ_COMMA_OPENERS = setOf(
        "mimo", "pomimo", "chyba", "dlatego", "podczas", "jako",
    )
    private const val FAST_FIRST_CHUNK_COMMA_LOOKBACK = 15
    private val SENTENCE_ENDINGS = setOf('.', '!', '?', ':', ';', '…')
    private val DIALOGUE_DASHES = setOf('—', '–', '-')
    private val QUOTE_OPENERS = setOf('„', '"', '«')
    private val QUOTE_CLOSERS = setOf('”', '"', '»')
    private val ORNAMENTAL_SEPARATOR_REGEX = Regex("""^\s*(?:[-—–*=~•][ \t]*){3,}\s*$""")
    private val NON_LETTER_SPLIT_REGEX = Regex("[^\\p{L}]+")

    // Polskie skróty zakończone kropką, które nie powinny kończyć zdania
    private val POLISH_ABBREVIATIONS = setOf(
        "np.", "itd.", "itp.", "dr.", "prof.", "mgr.", "inż.", "ul.", "al.", "pl.",
        "os.", "r.", "w.", "tzn.", "tj.", "ok.", "m.in.", "min.", "pkt.", "ust.",
        "art.", "poz.", "nr.", "str.", "s.", "red.", "wyd.", "zm.", "ur.", "godz.",
        "tys.", "mln.", "mld.", "ww.", "jw.", "zob.", "por.", "cd.", "cdn.", "ps.",
        "tab.", "rys.", "fot.", "ok.", "św.", "gen.", "płk.", "kpt.", "ks.", "bp.",
    )

    // Jawne tagi użytkownika w nawiasach kwadratowych
    private val BRACKET_TAG_REGEX = Regex(
        """\[(złość|zlosc|gniew|krzyk|smutek|refleksja|żal|zal|szept|cicho|tajemnica|radość|radosc|entuzjazm|pytanie|zdziwienie|spokojnie|neutralnie|normalnie)]""",
        RegexOption.IGNORE_CASE,
    )

    // Tagi SSML
    private val SSML_PARAGRAPH_END_REGEX = Regex("""</p\s*>|<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val SSML_PARAGRAPH_START_REGEX = Regex("""<p(?:\s+[^>]*)?>""", RegexOption.IGNORE_CASE)
    private val SSML_SENTENCE_TAG_REGEX = Regex("""</?s(?:\s+[^>]*)?>""", RegexOption.IGNORE_CASE)
    private val SSML_SPEAK_TAG_REGEX = Regex("""</?speak(?:\s+[^>]*)?>""", RegexOption.IGNORE_CASE)
    private val SSML_BREAK_REGEX = Regex("""<break\b([^>]*)/?>""", RegexOption.IGNORE_CASE)
    private val SSML_PROSODY_OPEN_REGEX = Regex("""<prosody\b([^>]*)>""", RegexOption.IGNORE_CASE)
    private val SSML_PROSODY_CLOSE_REGEX = Regex("""</prosody\s*>""", RegexOption.IGNORE_CASE)
    private val ANY_XML_TAG_REGEX = Regex("""</?[a-zA-Z][a-zA-Z0-9:-]*(?:\s+[^>]*)?/?>""")
    private val XML_ATTR_REGEX = Regex("""([a-zA-Z0-9_-]+)\s*=\s*["']([^"']*)["']""")

    private const val MARK_BREAK_PREFIX = "\uE001"
    private const val MARK_PROSODY_PREFIX = "\uE002"
    private const val MARK_END = "\uE003"
    private val INTERNAL_MARKER_REGEX = Regex("""[\uE001\uE002][^\uE003]*\uE003""")

    private val SPECIFIC_SADNESS_INQUIT_PHRASES = arrayOf(
        "szepnęła ze łzami", "szepnął ze łzami", "mruknął ponuro", "mruknęła ponuro",
        "zmęczonym głosem", "z rezygnacją",
    )

    private val ANGER_KEYWORDS = arrayOf(
        "krzyknął", "krzyknęła", "krzyczał", "krzyczała",
        "warknął", "warknęła", "syknął", "syknęła",
        "ryknął", "ryknęła", "wrzasnął", "wrzasnęła", "wrzeszczał",
        "wybuchnął", "wybuchnęła", "rzucił ostro", "rzuciła ostro",
        "wściekle", "wściekł", "wściekła", "rozwściecz",
        "gniewnie", "stanowczo",
        "nienawidz", "cholera",
    )

    // Słowa dwuznaczne ("dość dobry", "uwaga" jako rzeczownik): gniew tylko z wykrzyknikiem.
    private val ANGER_WITH_BANG_KEYWORDS = arrayOf(
        "natychmiast", "przestań", "dość", "alarm", "uwaga", "stój", "uciekaj", "pomocy",
        "wynocha", "wynoś się", "zamknij się", "ostro",
    )

    // Krótkie, pozytywne okrzyki: "Hej!", "Dzięki!", "Super!" to radość, nie złość.
    private val POSITIVE_EXCLAMATION_KEYWORDS = arrayOf(
        "super", "fajnie", "ekstra", "gratulacj", "dziękuj", "dzięki", "cześć", "hej", "witaj", "witam",
        "dzień dobry", "dobry wieczór", "udało się", "zgoda", "juhu", "jupi", "yes",
    )

    private val NEGATORS = setOf("nie", "bez", "ani", "nigdy")

    private val WHISPER_KEYWORDS = arrayOf(
        "szepnął", "szepnęła", "wyszeptał", "wyszeptała", "szeptał", "szeptała",
        "szepcz", "szeptem", "po cichu", "półgłosem", "cichutko", "sekret", "tajemnic", "w tajemnicy",
    )

    private val JOY_KEYWORDS = arrayOf(
        "zaśmiał", "zaśmiała", "roześmiał się", "roześmiała się", "roześmiał", "roześmiała",
        "zachichotał", "zachichotała", "uśmiechnął się szeroko", "uśmiechnęła się szeroko",
        "uśmiechnął", "uśmiechnęła", "zawołał radośnie", "zawołała radośnie",
        "z entuzjazmem", "wesoło", "żartobliwie",
        "wspaniale", "świetnie", "cudownie", "brawo", "sukces", "radość", "radośnie", "kocham", "hura",
    )

    private val SADNESS_KEYWORDS = arrayOf(
        "westchnął", "westchnęła", "wyszlochał", "wyszlochała",
        "mruknął ponuro", "mruknęła ponuro", "szepnęła ze łzami", "szepnął ze łzami",
        "jęknął", "jęknęła", "płakał", "płakała", "szlocha",
        "cicho", "smutno", "ponuro", "z rezygnacją", "zmęczonym głosem",
        "smutek", "żal", "niestety", "cisza", "samotn",
        "stracił", "straciła", "umarł", "umarła", "pożegnani", "łza", "łzy",
    )

    // Kompletne słowa (szczególnie krótkie przysłówki), które nie powinny dopasowywać innych rdzeni (np. "ostro" != "ostrożnie")
    private val EXACT_WORD_BOUNDARY_KEYWORDS = setOf(
        "ostro", "cicho", "smutno", "żal", "hej", "super", "yes", "dość", "stój", "ponuro", "wesoło", "gniewnie",
        "wściekle", "stanowczo", "szeptem", "półgłosem", "żartobliwie",
    )

    fun baseProfileFor(emotion: Emotion): ProsodyProfile = when (emotion) {
        Emotion.ANGER -> ProsodyProfile(
            emotion = Emotion.ANGER,
            speed = 1.04f,
            pitch = 1.00f,
            volume = 1.12f,
            pauseAfterMs = 0,
        )
        Emotion.SADNESS -> ProsodyProfile(
            emotion = Emotion.SADNESS,
            speed = 0.95f,
            pitch = 1.00f,
            volume = 0.92f,
            pauseAfterMs = 0,
        )
        Emotion.WHISPER -> ProsodyProfile(
            emotion = Emotion.WHISPER,
            speed = 0.97f,
            pitch = 1.00f,
            volume = 0.70f,
            pauseAfterMs = 0,
        )
        Emotion.JOY -> ProsodyProfile(
            emotion = Emotion.JOY,
            speed = 1.03f,
            pitch = 1.00f,
            volume = 1.08f,
            pauseAfterMs = 0,
        )
        Emotion.QUESTION -> ProsodyProfile(
            emotion = Emotion.QUESTION,
            speed = 1.03f,
            pitch = 1.00f,
            volume = 1.00f,
            pauseAfterMs = 0,
        )
        Emotion.NEUTRAL -> ProsodyProfile(
            emotion = Emotion.NEUTRAL,
            speed = 1.00f,
            pitch = 1.00f,
            volume = 1.00f,
            pauseAfterMs = DEFAULT_SENTENCE_PAUSE_MS,
        )
    }

    private data class ParagraphSegment(
        val sentence: AnalyzedSentence,
        val explicitBreakMs: Int?,
        val isActionPaced: Boolean = false,
        val hasExplicitSsmlRate: Boolean = false,
        val isVeryLastWithoutNewline: Boolean = false,
        val preventMergeWithNext: Boolean = false,
        val preventMergeWithPrevious: Boolean = false,
    )

    fun analyze(
        rawText: String,
        headingPauseMs: Int = TextSegmenter.DEFAULT_HEADING_PAUSE_MS,
        paragraphPauseMs: Int = TextSegmenter.DEFAULT_PARAGRAPH_PAUSE_MS,
        autoProsodyEnabled: Boolean = true,
        expressionIntensityPercent: Int = DEFAULT_EXPRESSION_INTENSITY_PERCENT,
        batchNeutralSentences: Boolean = true,
        skipFootnotesAndSeparators: Boolean = true,
    ): List<AnalyzedSentence> {
        if (rawText.isBlank()) return emptyList()

        val endsWithNewline = rawText
            .trimEnd { it == ' ' || it == '\t' }
            .let { it.endsWith('\n') || it.endsWith('\r') || it.endsWith("</p>", ignoreCase = true) }

        val prepared = joinWrappedLines(preprocessSsmlToInternalMarkers(rawText))
        val rawParagraphs = prepared
            .split(LINE_SPLIT_REGEX)
            .map { it.trim() }
            .filter { stripAllMarkersAndTags(it).isNotBlank() }

        if (rawParagraphs.isEmpty()) return emptyList()

        val intensity = if (autoProsodyEnabled) {
            (expressionIntensityPercent.coerceIn(0, 150) / 100f)
        } else {
            0f
        }

        val output = ArrayList<AnalyzedSentence>(rawParagraphs.size * 2)
        var previousParagraphWasHeading = false

        for (pIndex in rawParagraphs.indices) {
            val paragraph = rawParagraphs[pIndex]
            val isLastParagraph = pIndex == rawParagraphs.lastIndex

            val visibleParagraph = stripAllMarkersAndTags(paragraph).trim()
            if (visibleParagraph.isEmpty()) continue

            if (skipFootnotesAndSeparators && ORNAMENTAL_SEPARATOR_REGEX.matches(visibleParagraph)) {
                if (output.isNotEmpty() && !isLastParagraph && paragraphPauseMs > 0) {
                    val last = output.last()
                    if (last.prosody.pauseAfterMs < paragraphPauseMs) {
                        output[output.lastIndex] = last.copy(
                            prosody = last.prosody.copy(pauseAfterMs = paragraphPauseMs),
                        )
                    }
                }
                continue
            }

            val visibleWithoutTrailingQuotes = visibleParagraph.trimEnd { it in QUOTE_CLOSERS || it == ')' || it == ']' }
            val endsWithPunctuation = visibleWithoutTrailingQuotes.isNotEmpty() &&
                visibleWithoutTrailingQuotes.last() in SENTENCE_ENDINGS
            val isHeading = !endsWithPunctuation
            val isFastFirstChunkParagraph = !isHeading && (pIndex == 0 || previousParagraphWasHeading)
            val startsWithDialogueDash = visibleParagraph.first() in DIALOGUE_DASHES
            // Cudzysłów na początku to dialog tylko wtedy, gdy obejmuje (prawie) cały akapit
            // albo kończy się interpunkcją wypowiedzi przed komentarzem narratora.
            // Tytuł w cudzysłowie otwierający zwykłe zdanie narracji ("„Frisco King” to serial...")
            // oraz nagłówki czyta narrator.
            val startsWithDialogueQuote = !isHeading &&
                visibleParagraph.first() in QUOTE_OPENERS &&
                quoteSpansParagraph(visibleParagraph)

            // Pojedynczą linię dialogową zaczynającą się od myślnika traktujemy jako jeden spójny segment.
            val rawSentences = if (isHeading || startsWithDialogueDash) {
                listOf(paragraph)
            } else {
                splitParagraphIntoSentences(paragraph)
            }

            // Śledzimy wyłącznie kontekst dialogu myślnikowego wewnątrz akapitu; śródzdaniowe cudzysłowy pozostają głosem narratora.
            var activeDashDialogue = false
            val paragraphItems = ArrayList<ParagraphSegment>(rawSentences.size)

            for (sIndex in rawSentences.indices) {
                val rawSentence = rawSentences[sIndex]
                val isLastSentenceInParagraph = sIndex == rawSentences.lastIndex
                val isVeryLastSentence = isLastParagraph && isLastSentenceInParagraph

                val extracted = extractSentenceDirectives(rawSentence)
                var spoken = extracted.cleanText
                if (spoken.isEmpty()) continue

                if (isHeading && isLastSentenceInParagraph) {
                    val spokenTrimmed = spoken.trimEnd { it in QUOTE_CLOSERS || it == ')' || it == ']' }
                    if (spokenTrimmed.isEmpty() || spokenTrimmed.last() !in SENTENCE_ENDINGS) {
                        spoken = "$spoken."
                    }
                }

                val firstVisible = spoken.first()
                val startsWithDialogueDashInSentence = firstVisible in DIALOGUE_DASHES
                val isDialogue = startsWithDialogueDash ||
                    startsWithDialogueQuote ||
                    startsWithDialogueDashInSentence ||
                    activeDashDialogue

                if (startsWithDialogueDashInSentence) {
                    activeDashDialogue = !containsClosingInquit(spoken)
                } else if (activeDashDialogue && containsClosingInquit(spoken)) {
                    activeDashDialogue = false
                }

                val emotion = if (autoProsodyEnabled) {
                    extracted.explicitEmotion ?: classifyEmotion(spoken)
                } else {
                    Emotion.NEUTRAL
                }

                val base = baseProfileFor(emotion)
                val isUnmarkedExclamatoryDialogue = extracted.explicitEmotion == null &&
                    emotion == Emotion.NEUTRAL &&
                    isDialogue &&
                    '!' in spoken
                val targetSpeedBase = when {
                    isUnmarkedExclamatoryDialogue -> EXCLAMATION_DIALOGUE_SPEED
                    !isDialogue &&
                        !(isHeading && isLastSentenceInParagraph) &&
                        emotion == Emotion.NEUTRAL &&
                        spoken.length > LONG_NARRATION_THRESHOLD -> LONG_NARRATION_SPEED
                    else -> base.speed
                }
                val targetVolumeBase = if (isUnmarkedExclamatoryDialogue) {
                    EXCLAMATION_DIALOGUE_VOLUME
                } else {
                    base.volume
                }
                val scaledSpeed = (1.0f + (targetSpeedBase - 1.0f) * intensity).coerceIn(0.90f, 1.08f)
                val scaledPitch = 1.00f
                val scaledVolume = (1.0f + (targetVolumeBase - 1.0f) * intensity).coerceIn(0.70f, 1.12f)

                val finalSpeed = (scaledSpeed * extracted.ssmlRateMultiplier).coerceIn(0.60f, 1.60f)
                val finalPitch = (scaledPitch * extracted.ssmlPitchMultiplier).coerceIn(0.75f, 1.35f)
                val finalVolume = (scaledVolume * extracted.ssmlVolumeMultiplier).coerceIn(0.10f, 1.50f)

                val isVeryLastWithoutNewline = isVeryLastSentence && !endsWithNewline
                // Pauza PCM wyłącznie po tytule, na końcu całego akapitu lub po pełnej linii dialogowej (nigdy śródzdaniowo).
                val basePauseMs = when {
                    isVeryLastWithoutNewline -> 0
                    isHeading && isLastSentenceInParagraph -> headingPauseMs.coerceAtLeast(0)
                    isLastSentenceInParagraph -> paragraphPauseMs.coerceAtLeast(0)
                    else -> 0
                }

                val finalPauseMs = extracted.ssmlBreakMs ?: basePauseMs

                val prosody = ProsodyProfile(
                    emotion = emotion,
                    speed = finalSpeed,
                    pitch = finalPitch,
                    volume = finalVolume,
                    pauseAfterMs = finalPauseMs,
                )

                val isFirstChunkCandidate = isFastFirstChunkParagraph && sIndex == 0
                val splitFastChunks = if (isFirstChunkCandidate && spoken.length > FAST_FIRST_CHUNK_MAX_LENGTH) {
                    splitLongFirstChunkAtClause(spoken, FAST_FIRST_CHUNK_SPLIT_MIN_INDEX)
                } else {
                    null
                }

                if (splitFastChunks != null) {
                    val (firstClause, remainingClause) = splitFastChunks
                    paragraphItems += ParagraphSegment(
                        sentence = AnalyzedSentence(
                            text = firstClause,
                            isDialogue = isDialogue,
                            isHeading = false,
                            prosody = prosody.copy(pauseAfterMs = 0),
                        ),
                        explicitBreakMs = null,
                        hasExplicitSsmlRate = extracted.ssmlRateMultiplier != 1.0f,
                        isVeryLastWithoutNewline = false,
                        preventMergeWithNext = true,
                    )
                    paragraphItems += ParagraphSegment(
                        sentence = AnalyzedSentence(
                            text = remainingClause,
                            isDialogue = isDialogue,
                            isHeading = false,
                            prosody = prosody,
                        ),
                        explicitBreakMs = extracted.ssmlBreakMs,
                        hasExplicitSsmlRate = extracted.ssmlRateMultiplier != 1.0f,
                        isVeryLastWithoutNewline = isVeryLastWithoutNewline,
                        preventMergeWithPrevious = true,
                    )
                } else {
                    val lockFastFirst = isFirstChunkCandidate && spoken.length >= MIN_SEGMENT_LENGTH
                    paragraphItems += ParagraphSegment(
                        sentence = AnalyzedSentence(
                            text = spoken,
                            isDialogue = isDialogue,
                            isHeading = isHeading && isLastSentenceInParagraph,
                            prosody = prosody,
                        ),
                        explicitBreakMs = extracted.ssmlBreakMs,
                        hasExplicitSsmlRate = extracted.ssmlRateMultiplier != 1.0f,
                        isVeryLastWithoutNewline = isVeryLastWithoutNewline,
                        preventMergeWithNext = lockFastFirst,
                    )
                }
            }

            if (paragraphItems.size > 1) {
                applyDynamicActionPacing(paragraphItems, autoProsodyEnabled, intensity)
                mergeShortSameVoiceSegments(paragraphItems)
                if (batchNeutralSentences) {
                    val batchStart = if (isFastFirstChunkParagraph) 1 else 0
                    mergeNeutralSentenceBatches(paragraphItems, startIndex = batchStart)
                }
            }
            for (item in paragraphItems) {
                output += item.sentence
            }
            previousParagraphWasHeading = isHeading
        }

        return output
    }

    private fun applyDynamicActionPacing(
        items: MutableList<ParagraphSegment>,
        autoProsodyEnabled: Boolean,
        intensity: Float,
    ) {
        val actionSpeed = (1.0f + (ACTION_SCENE_SPEED - 1.0f) * intensity).coerceIn(0.90f, 1.08f)
        var i = 0
        while (i < items.size) {
            if (!isShortActionCandidate(items[i])) {
                i++
                continue
            }
            var runEnd = i + 1
            while (runEnd < items.size && isShortActionCandidate(items[runEnd])) {
                runEnd++
            }
            if (runEnd - i >= 2) {
                for (k in i until runEnd) {
                    val seg = items[k]
                    val nextSpeed = if (autoProsodyEnabled && !seg.hasExplicitSsmlRate) {
                        maxOf(seg.sentence.prosody.speed, actionSpeed)
                    } else {
                        seg.sentence.prosody.speed
                    }
                    val nextPause = if (seg.isVeryLastWithoutNewline) {
                        0
                    } else if (autoProsodyEnabled) {
                        ACTION_SCENE_PAUSE_MS
                    } else {
                        seg.sentence.prosody.pauseAfterMs
                    }
                    items[k] = seg.copy(
                        sentence = seg.sentence.copy(
                            prosody = seg.sentence.prosody.copy(
                                speed = nextSpeed,
                                pauseAfterMs = nextPause,
                            ),
                        ),
                        isActionPaced = true,
                    )
                }
            }
            i = runEnd
        }
    }

    private fun isShortActionCandidate(segment: ParagraphSegment): Boolean =
        !segment.sentence.isHeading &&
            segment.explicitBreakMs == null &&
            segment.sentence.text.length < ACTION_SENTENCE_MAX_LENGTH

    private fun mergeShortSameVoiceSegments(items: MutableList<ParagraphSegment>) {
        while (items.size > 1) {
            var mergedAny = false
            for (i in items.indices) {
                if (items[i].isActionPaced) continue
                if (items[i].sentence.text.length >= MIN_SEGMENT_LENGTH) continue

                val canMergeForward = i < items.lastIndex &&
                    !items[i].preventMergeWithNext &&
                    !items[i + 1].preventMergeWithPrevious &&
                    !items[i + 1].isActionPaced &&
                    items[i].explicitBreakMs == null &&
                    items[i].sentence.isDialogue == items[i + 1].sentence.isDialogue

                val canMergeBackward = i > 0 &&
                    !items[i].preventMergeWithPrevious &&
                    !items[i - 1].preventMergeWithNext &&
                    !items[i - 1].isActionPaced &&
                    items[i - 1].explicitBreakMs == null &&
                    items[i - 1].sentence.isDialogue == items[i].sentence.isDialogue

                if (canMergeForward) {
                    val combined = mergePair(items[i], items[i + 1])
                    items[i] = combined
                    items.removeAt(i + 1)
                    mergedAny = true
                    break
                } else if (canMergeBackward) {
                    val combined = mergePair(items[i - 1], items[i])
                    items[i - 1] = combined
                    items.removeAt(i)
                    mergedAny = true
                    break
                }
            }
            if (!mergedAny) break
        }
    }

    private fun mergePair(first: ParagraphSegment, second: ParagraphSegment): ParagraphSegment {
        val a = first.sentence
        val b = second.sentence
        val dominant = if (emotionPriority(a.prosody.emotion) >= emotionPriority(b.prosody.emotion)) a else b
        return ParagraphSegment(
            sentence = AnalyzedSentence(
                text = "${a.text} ${b.text}",
                isDialogue = b.isDialogue,
                isHeading = b.isHeading,
                prosody = dominant.prosody.copy(pauseAfterMs = b.prosody.pauseAfterMs),
            ),
            explicitBreakMs = second.explicitBreakMs,
            preventMergeWithNext = second.preventMergeWithNext,
            preventMergeWithPrevious = first.preventMergeWithPrevious,
        )
    }

    /**
     * Dzieli bardzo długie pierwsze zdanie (> 90 znaków) po tytule lub na starcie tekstu
     * na pierwszym przecinku lub spójniku po przekroczeniu 50 znaków, aby pierwszy fragment
     * wygenerował się natychmiast w kolejce Lookahead Prefetch.
     */
    private fun splitLongFirstChunkAtClause(text: String, minIndex: Int): Pair<String, String>? {
        if (text.length <= minIndex) return null

        val commaSplitPos = findClauseCommaSplit(text, minIndex)
        val conjSplitPos = CONJUNCTION_SPLIT_REGEX.findAll(text, startIndex = minIndex)
            .map { it.range.first }
            .firstOrNull { pos ->
                !isInsideCompoundConjunction(text, pos) &&
                    text.substring(pos).trim().any { it.isLetterOrDigit() }
            }

        val chosenSplitPos = listOfNotNull(commaSplitPos, conjSplitPos).minOrNull()
            ?: findClauseCommaSplit(text, (minIndex - FAST_FIRST_CHUNK_COMMA_LOOKBACK).coerceAtLeast(30), maxIndex = minIndex)
            ?: return null
        val first = text.substring(0, chosenSplitPos).trim()
        val second = text.substring(chosenSplitPos).trim()
        if (first.isEmpty() || second.isEmpty()) return null
        return first to second
    }

    private fun findClauseCommaSplit(text: String, startIndex: Int, maxIndex: Int = text.length): Int? {
        var idx = startIndex
        val limit = minOf(maxIndex, text.length)
        while (idx < limit) {
            if (text[idx] == ',') {
                val tail = text.substring(idx + 1).trim()
                if (tail.any { it.isLetterOrDigit() } && !isCommaInsideCompoundConjunction(text, idx)) {
                    return idx + 1
                }
            }
            idx++
        }
        return null
    }

    private fun wordBeforeIndex(text: String, index: Int): String {
        var end = index
        while (end > 0 && (text[end - 1].isWhitespace() || text[end - 1] == ',')) end--
        var start = end
        while (start > 0 && text[start - 1].isLetter()) start--
        return text.substring(start, end).lowercase()
    }

    private fun wordAfterIndex(text: String, index: Int): String {
        var start = index
        while (start < text.length && (text[start].isWhitespace() || text[start] == ',')) start++
        var end = start
        while (end < text.length && text[end].isLetter()) end++
        return text.substring(start, end).lowercase()
    }

    private fun isInsideCompoundConjunction(text: String, splitPos: Int): Boolean {
        val before = wordBeforeIndex(text, splitPos)
        val after = wordAfterIndex(text, splitPos)
        return when (after) {
            "że", "iż" -> before in COMPOUND_CONJ_BEFORE_ZE
            "gdy", "kiedy" -> before in COMPOUND_CONJ_BEFORE_GDY
            else -> false
        }
    }

    private fun isCommaInsideCompoundConjunction(text: String, commaIdx: Int): Boolean {
        val before = wordBeforeIndex(text, commaIdx)
        val after = wordAfterIndex(text, commaIdx + 1)
        return before in COMPOUND_CONJ_COMMA_OPENERS && after in setOf("że", "iż", "gdy", "kiedy")
    }

    /**
     * Inteligentne łączenie kolejnych neutralnych zdań w ramach tego samego akapitu
     * (ten sam głos, identyczne tempo i parametry prosodii, brak jawnych pauz) w bloki
     * do [MAX_NEUTRAL_BATCH_LENGTH] (300) znaków, ograniczając wybudzenia CPU i zużycie baterii.
     */
    private fun mergeNeutralSentenceBatches(
        items: MutableList<ParagraphSegment>,
        startIndex: Int = 0,
    ) {
        var i = startIndex
        while (i < items.lastIndex) {
            val first = items[i]
            val second = items[i + 1]
            val a = first.sentence
            val b = second.sentence
            val canBatch = !first.preventMergeWithNext &&
                !second.preventMergeWithPrevious &&
                !first.isActionPaced &&
                !second.isActionPaced &&
                !a.isHeading &&
                !b.isHeading &&
                first.explicitBreakMs == null &&
                a.prosody.pauseAfterMs == 0 &&
                a.prosody.emotion == Emotion.NEUTRAL &&
                b.prosody.emotion == Emotion.NEUTRAL &&
                a.isDialogue == b.isDialogue &&
                kotlin.math.abs(a.prosody.speed - b.prosody.speed) < 0.001f &&
                kotlin.math.abs(a.prosody.pitch - b.prosody.pitch) < 0.001f &&
                kotlin.math.abs(a.prosody.volume - b.prosody.volume) < 0.001f &&
                (a.text.length + 1 + b.text.length) <= MAX_NEUTRAL_BATCH_LENGTH

            if (canBatch) {
                items[i] = mergePair(first, second)
                items.removeAt(i + 1)
            } else {
                i++
            }
        }
    }

    private fun emotionPriority(emotion: Emotion): Int = when (emotion) {
        Emotion.ANGER -> 5
        Emotion.SADNESS -> 4
        Emotion.WHISPER -> 3
        Emotion.JOY -> 2
        Emotion.QUESTION -> 1
        Emotion.NEUTRAL -> 0
    }

    /**
     * Skleja wiersze złamane w środku zdania (PDF, e-booki). Łączy tylko długie wiersze lub
     * zakończone przecinkiem, gdy następny zaczyna się małą literą, więc krótkie listy zostają.
     */
    private fun joinWrappedLines(text: String): String {
        val out = ArrayList<String>()
        var previousLineLength = 0
        for (raw in text.split('\n')) {
            val line = raw.trim()
            val previous = out.lastOrNull().orEmpty()
            val wrapped = previous.isNotEmpty() &&
                line.firstOrNull()?.isLowerCase() == true &&
                (previousLineLength >= MIN_WRAPPED_LINE_LENGTH || previous.endsWith(',')) &&
                previous.trimEnd { it in QUOTE_CLOSERS || it == ')' }.lastOrNull() !in SENTENCE_ENDINGS
            if (wrapped) {
                val hyphenated = previous.length > 1 && previous.last() == '-' && previous[previous.length - 2].isLetter()
                out[out.lastIndex] = if (hyphenated) previous.dropLast(1) + line else "$previous $line"
            } else {
                out += line
            }
            previousLineLength = line.length
        }
        return out.joinToString("\n")
    }

    private fun preprocessSsmlToInternalMarkers(input: String): String {
        var text = SSML_SPEAK_TAG_REGEX.replace(input, "")
        text = SSML_PARAGRAPH_START_REGEX.replace(text, "")
        text = SSML_PARAGRAPH_END_REGEX.replace(text, "\n")
        text = SSML_SENTENCE_TAG_REGEX.replace(text, " ")

        text = SSML_BREAK_REGEX.replace(text) { match ->
            val attrs = parseAttributes(match.groupValues[1])
            val ms = parseBreakMs(attrs["time"], attrs["strength"])
            "$MARK_BREAK_PREFIX$ms$MARK_END"
        }

        text = SSML_PROSODY_OPEN_REGEX.replace(text) { match ->
            val attrs = parseAttributes(match.groupValues[1])
            val rate = parseSsmlRate(attrs["rate"])
            val pitch = parseSsmlPitch(attrs["pitch"])
            val volume = parseSsmlVolume(attrs["volume"])
            "$MARK_PROSODY_PREFIX$rate,$pitch,$volume$MARK_END"
        }
        text = SSML_PROSODY_CLOSE_REGEX.replace(text, "")

        // Usuń pozostałe nieobsługiwane znaczniki SSML/XML (<emphasis>, <say-as>, itp.)
        text = ANY_XML_TAG_REGEX.replace(text, "")
        return text
    }

    private fun stripAllMarkersAndTags(text: String): String {
        var cleaned = INTERNAL_MARKER_REGEX.replace(text, "")
        cleaned = BRACKET_TAG_REGEX.replace(cleaned, "")
        cleaned = ANY_XML_TAG_REGEX.replace(cleaned, "")
        return MULTI_SPACE_REGEX.replace(cleaned, " ").trim()
    }

    private data class SentenceDirectives(
        val cleanText: String,
        val explicitEmotion: Emotion?,
        val ssmlBreakMs: Int?,
        val ssmlRateMultiplier: Float,
        val ssmlPitchMultiplier: Float,
        val ssmlVolumeMultiplier: Float,
    )

    private fun extractSentenceDirectives(rawSentence: String): SentenceDirectives {
        var explicitEmotion: Emotion? = null
        var breakMs: Int? = null
        var rateMult = 1.0f
        var pitchMult = 1.0f
        var volumeMult = 1.0f

        var working = BRACKET_TAG_REGEX.replace(rawSentence) { match ->
            explicitEmotion = mapBracketTagToEmotion(match.groupValues[1])
            " "
        }

        working = INTERNAL_MARKER_REGEX.replace(working) { match ->
            val token = match.value
            when {
                token.startsWith(MARK_BREAK_PREFIX) -> {
                    val ms = token.removePrefix(MARK_BREAK_PREFIX).removeSuffix(MARK_END).toIntOrNull()
                    if (ms != null) breakMs = ms
                }
                token.startsWith(MARK_PROSODY_PREFIX) -> {
                    val parts = token.removePrefix(MARK_PROSODY_PREFIX).removeSuffix(MARK_END).split(',')
                    if (parts.size == 3) {
                        rateMult *= parts[0].toFloatOrNull() ?: 1.0f
                        pitchMult *= parts[1].toFloatOrNull() ?: 1.0f
                        volumeMult *= parts[2].toFloatOrNull() ?: 1.0f
                    }
                }
            }
            " "
        }

        val normalized = MULTI_SPACE_REGEX.replace(working, " ").trim()
        return SentenceDirectives(
            cleanText = normalized,
            explicitEmotion = explicitEmotion,
            ssmlBreakMs = breakMs,
            ssmlRateMultiplier = rateMult,
            ssmlPitchMultiplier = pitchMult,
            ssmlVolumeMultiplier = volumeMult,
        )
    }

    private fun splitParagraphIntoSentences(paragraph: String): List<String> {
        val result = ArrayList<String>()
        val len = paragraph.length
        var start = 0
        var i = 0

        while (i < len) {
            val ch = paragraph[i]

            // Rozdziel na znaczniku <break>, jeśli po nim jest jeszcze tekst
            if (ch == '\uE001') {
                val endMarker = paragraph.indexOf(MARK_END, i)
                if (endMarker != -1) {
                    val afterMarker = endMarker + 1
                    val nextVisibleIdx = skipSpaces(paragraph, afterMarker)
                    if (nextVisibleIdx < len && start < afterMarker) {
                        val segment = paragraph.substring(start, afterMarker).trim()
                        if (stripAllMarkersAndTags(segment).isNotEmpty()) {
                            result += segment
                        }
                        start = nextVisibleIdx
                        i = nextVisibleIdx
                        continue
                    }
                    i = afterMarker
                    continue
                }
            }

            if (ch == '.' || ch == '!' || ch == '?' || ch == '…') {
                var endIdx = i
                // Wchłoń serię znaków interpunkcyjnych (np. "...", "?!", "!!") oraz zamykające cudzysłowy
                while (endIdx + 1 < len && paragraph[endIdx + 1] in charArrayOf('.', '!', '?', '…', '”', '"', '»', ')', ']')) {
                    endIdx++
                }
                // Wchłoń ewentualny znacznik <break> stojący po końcu zdania (także po spacji)
                val maybeBreakIdx = skipSpaces(paragraph, endIdx + 1)
                if (maybeBreakIdx < len && paragraph[maybeBreakIdx] == '\uE001') {
                    val mEnd = paragraph.indexOf(MARK_END, maybeBreakIdx)
                    if (mEnd != -1) endIdx = mEnd
                }

                val isEllipsis = (i < endIdx && paragraph[i] == '.' && paragraph[i + 1] == '.') || ch == '…'
                val nextVisibleIdx = skipSpaces(paragraph, endIdx + 1)

                if (nextVisibleIdx < len && shouldSplitSentence(paragraph, i, endIdx, nextVisibleIdx, isEllipsis)) {
                    if (!isInsideShortClosedInlineQuote(paragraph, start, i)) {
                        val segment = paragraph.substring(start, endIdx + 1).trim()
                        if (stripAllMarkersAndTags(segment).isNotEmpty()) {
                            result += segment
                        }
                        start = nextVisibleIdx
                        i = nextVisibleIdx
                        continue
                    }
                }
                i = endIdx + 1
                continue
            }
            i++
        }

        if (start < len) {
            val tail = paragraph.substring(start).trim()
            if (stripAllMarkersAndTags(tail).isNotEmpty()) {
                result += tail
            }
        }
        return result
    }

    private fun isInsideShortClosedInlineQuote(
        paragraph: String,
        segmentStart: Int,
        punctIdx: Int,
    ): Boolean {
        val openersBefore = paragraph.substring(segmentStart, punctIdx).count { it in setOf('„', '«') }
        val closersBefore = paragraph.substring(segmentStart, punctIdx).count { it in setOf('”', '»') }
        val asciiQuotesBefore = paragraph.substring(segmentStart, punctIdx).count { it == '"' }
        val inPolishOrGuillemet = openersBefore > closersBefore
        val inAsciiQuote = asciiQuotesBefore % 2 == 1
        if (!inPolishOrGuillemet && !inAsciiQuote) return false

        val expectedCloseChars = if (inPolishOrGuillemet) charArrayOf('”', '»') else charArrayOf('"')
        val searchLimit = minOf(paragraph.length, punctIdx + 200)
        val closeIdx = paragraph.indexOfAny(expectedCloseChars, startIndex = punctIdx + 1)
        return closeIdx in (punctIdx + 1) until searchLimit
    }

    private fun shouldSplitSentence(
        text: String,
        punctStart: Int,
        punctEnd: Int,
        nextVisibleIdx: Int,
        isEllipsis: Boolean,
    ): Boolean {
        // Wymagaj białego znaku pomiędzy końcem zdania a początkiem następnego (lub znacznika <break>)
        val hasBreakBetween = text.substring(punctStart, punctEnd + 1).contains(MARK_BREAK_PREFIX)
        if (!hasBreakBetween && punctEnd + 1 == nextVisibleIdx) return false

        val punctChar = text[punctStart]
        val nextChar = text[nextVisibleIdx]

        // Nie dziel, jeśli po interpunkcji (np. po zamykającym cudzysłowie) następuje przecinek lub średnik
        if (nextChar == ',' || nextChar == ';') return false

        // Nie dziel liczb dziesiętnych (np. 3.14) ani adresów/skrótów bez spacji
        if (punctChar == '.' && !isEllipsis) {
            if (punctStart > 0 && text[punctStart - 1].isDigit() && nextChar.isDigit()) return false

            // Wyciągnij słowo kończące się kropką
            var wordStart = punctStart - 1
            while (wordStart >= 0 && (text[wordStart].isLetterOrDigit() || text[wordStart] == '.')) {
                wordStart--
            }
            val token = text.substring(wordStart + 1, punctStart + 1).lowercase()
            if (token in POLISH_ABBREVIATIONS) return false

            // Pojedynczy inicjał wielką literą (np. "J. Kowalski")
            if (token.length == 2 && text[wordStart + 1].isUpperCase() && token[1] == '.') return false
        }

        // Nie dziel przed polskim inquitem dialogowym typu "— krzyknął strażnik" / "— szepnęła cicho"
        if (nextChar in DIALOGUE_DASHES) {
            val afterDashIdx = skipSpaces(text, nextVisibleIdx + 1)
            if (afterDashIdx < text.length && text[afterDashIdx].isLowerCase()) {
                return false
            }
        }

        // Nie dziel, jeśli po zamykającym cudzysłowie ("„...!”", "„...?”", "„....”") zdanie kontynuuje po małej literze
        val closedWithQuote = (punctStart..punctEnd).any { text[it] in QUOTE_CLOSERS }
        if (closedWithQuote && nextChar.isLowerCase()) {
            return false
        }

        // Przy wielokropku nie dziel przed słowem pisanym małą literą (kontynuacja myśli)
        if (isEllipsis && nextChar.isLowerCase()) {
            return false
        }

        if (nextChar in QUOTE_OPENERS) {
            var afterQuoteIdx = skipSpaces(text, nextVisibleIdx + 1)
            while (afterQuoteIdx < text.length && text[afterQuoteIdx] in QUOTE_OPENERS) {
                afterQuoteIdx = skipSpaces(text, afterQuoteIdx + 1)
            }
            return afterQuoteIdx < text.length &&
                (text[afterQuoteIdx].isUpperCase() || text[afterQuoteIdx].isDigit())
        }

        // Podziel jeśli kolejne zdanie zaczyna się wielką literą, myślnikiem dialogowym, cyfrą lub tagiem
        return nextChar.isUpperCase() ||
            nextChar in DIALOGUE_DASHES ||
            nextChar == '[' ||
            nextChar == '\uE002' ||
            nextChar.isDigit()
    }

    private fun skipSpaces(text: String, fromIndex: Int): Int {
        var idx = fromIndex
        while (idx < text.length && text[idx].isWhitespace()) {
            idx++
        }
        return idx
    }

    private fun containsClosingInquit(sentence: String): Boolean {
        // Sprawdź wzorzec typu "— krzyknął..." w środku/końcu zdania
        val idx = sentence.indexOfAny(charArrayOf('—', '–'), startIndex = 1)
        if (idx < 0) return false
        val after = skipSpaces(sentence, idx + 1)
        return after < sentence.length && sentence[after].isLowerCase()
    }

    private fun extractInquitPart(sentence: String): String? {
        var searchFrom = sentence.length - 1
        while (searchFrom > 0) {
            val idx = sentence.lastIndexOfAny(charArrayOf('—', '–', '-'), startIndex = searchFrom)
            if (idx <= 0) return null
            val ch = sentence[idx]
            val separatedBefore = ch != '-' || sentence[idx - 1].isWhitespace()
            val after = skipSpaces(sentence, idx + 1)
            val separatedAfter = ch != '-' || (after > idx + 1 && after < sentence.length)
            if (separatedBefore && separatedAfter && after < sentence.length && sentence[after].isLowerCase()) {
                return sentence.substring(after)
            }
            searchFrom = idx - 1
        }
        return null
    }

    fun classifyEmotion(sentence: String): Emotion {
        // 1. Najpierw sprawdź inquit na końcu linii dialogowej (po myślniku), aby opis stanu bohatera sterował całą wypowiedzią
        val inquitPart = extractInquitPart(sentence)
        if (inquitPart != null) {
            classifyByKeywords(inquitPart.lowercase(), hasBang = '!' in sentence)?.let { return it }
        }

        // 2. Słowa kluczowe w całym zdaniu (mają pierwszeństwo nad samą interpunkcją)
        val lower = sentence.lowercase()
        val hasBang = '!' in sentence
        classifyByKeywords(lower, hasBang)?.let { return it }

        // 3. Reguły interpunkcyjne i wielkie litery
        val trimmed = sentence.trimEnd { it == ' ' || it == '”' || it == '"' || it == ')' }
        if (trimmed.endsWith("?!") || trimmed.endsWith("!?") || trimmed.endsWith('?')) {
            return Emotion.QUESTION
        }
        if (hasBang) {
            // Pojedynczy wykrzyknik bywa radością, zwykłym podkreśleniem albo gniewem; gniew
            // zakładamy tylko przy mocnych sygnałach (!!, słowo wielkimi literami).
            if ("!!" in sentence || hasAllCapsWord(sentence)) return Emotion.ANGER
            if (POSITIVE_EXCLAMATION_KEYWORDS.any { containsWordStem(lower, it) }) return Emotion.JOY
            return Emotion.NEUTRAL
        }
        // Skróty (NASA, USB) nie są krzykiem: potrzeba co najmniej dwóch słów wielkimi literami.
        if (countAllCapsWords(sentence) >= 2) return Emotion.ANGER
        // Wielokropek kończący dłuższą narrację nastraja melancholijnie; krótkie "Hmm..." i
        // dialogi to zwykłe zawahanie, model sam zwalnia na "...".
        val endsWithEllipsis = trimmed.endsWith("...") || trimmed.endsWith('…')
        val startsAsDialogue = trimmed.firstOrNull()?.let { it in "—–-„\"«" } == true
        if (endsWithEllipsis && !startsAsDialogue && trimmed.split(' ').size >= 5) return Emotion.SADNESS
        return Emotion.NEUTRAL
    }

    /**
     * Czy cudzysłów otwierający akapit zamyka się dopiero na jego końcu albo kończy wypowiedź
     * znakiem interpunkcyjnym przed komentarzem narratora ("„Chodź tu!” — rzekł.")?
     * Używa pierwszego domknięcia powiązanego z otwarciem, żeby kolejny cytat na końcu zdania
     * narracji ("„Frisco King” to serial o „rodzinie”.") nie zamieniał całego akapitu w dialog.
     */
    internal fun quoteSpansParagraph(paragraph: String): Boolean {
        val text = paragraph.trim()
        if (text.isEmpty() || text.first() !in QUOTE_OPENERS) return false
        val closeIdx = text.indices.firstOrNull { i -> i > 0 && text[i] in QUOTE_CLOSERS }
            ?: return true // niedomknięty cudzysłów (np. dialog wieloakapitowy) traktujemy jak dialog
        val tail = text.substring(closeIdx + 1).trim()
        if (tail.isEmpty() || tail.all { it in SENTENCE_ENDINGS || it == ')' || it == ']' }) return true
        // Cytat z komentarzem narratora: wypowiedź kończy się znakiem interpunkcyjnym ("„Chodź tu!” — rzekł"),
        // w przeciwieństwie do tytułu ("„Frisco King” — znany schemat" albo "„Frisco King” to serial o „rodzinie”.").
        val inner = text.substring(1, closeIdx).trimEnd()
        return inner.lastOrNull()?.let { it in SENTENCE_ENDINGS || it == ',' } == true
    }

    private fun classifyByKeywords(lower: String, hasBang: Boolean): Emotion? {
        if (SPECIFIC_SADNESS_INQUIT_PHRASES.any { containsWordStem(lower, it) }) return Emotion.SADNESS
        if (ANGER_KEYWORDS.any { containsWordStem(lower, it) }) return Emotion.ANGER
        if (hasBang && ANGER_WITH_BANG_KEYWORDS.any { containsWordStem(lower, it) }) return Emotion.ANGER
        if (WHISPER_KEYWORDS.any { containsWordStem(lower, it) }) return Emotion.WHISPER
        if (JOY_KEYWORDS.any { containsWordStem(lower, it) }) return Emotion.JOY
        if (SADNESS_KEYWORDS.any { containsWordStem(lower, it) }) return Emotion.SADNESS
        return null
    }

    private fun containsWordStem(lowerText: String, stem: String): Boolean {
        val requireTrailingBoundary = stem in EXACT_WORD_BOUNDARY_KEYWORDS
        var from = 0
        while (true) {
            val idx = lowerText.indexOf(stem, from)
            if (idx < 0) return false
            val beforeOk = idx == 0 || !lowerText[idx - 1].isLetter()
            if (beforeOk && precedingWord(lowerText, idx) in NEGATORS) {
                from = idx + 1
                continue
            }
            val endIdx = idx + stem.length
            val afterOk = !requireTrailingBoundary || endIdx >= lowerText.length || !lowerText[endIdx].isLetter()
            if (beforeOk && afterOk) return true
            from = idx + 1
        }
    }

    /** Słowo tuż przed pozycją [idx] ("nie kocham" -> "nie"), albo null. */
    private fun precedingWord(text: String, idx: Int): String? {
        var end = idx
        while (end > 0 && text[end - 1] == ' ') end--
        var start = end
        while (start > 0 && text[start - 1].isLetter()) start--
        return if (start < end) text.substring(start, end) else null
    }

    private fun countAllCapsWords(sentence: String): Int =
        sentence.split(NON_LETTER_SPLIT_REGEX).count { w -> w.length >= 4 && w.all { it.isUpperCase() } }

    private fun hasAllCapsWord(sentence: String): Boolean {
        var len = 0
        var i = 0
        while (i <= sentence.length) {
            val ch = if (i < sentence.length) sentence[i] else ' '
            if (ch.isLetter()) {
                len = if (ch.isUpperCase() && len >= 0) len + 1 else -1
            } else {
                if (len >= 4) return true
                len = 0
            }
            i++
        }
        return false
    }

    private fun mapBracketTagToEmotion(tag: String): Emotion = when (tag.lowercase()) {
        "złość", "zlosc", "gniew", "krzyk" -> Emotion.ANGER
        "smutek", "refleksja", "żal", "zal" -> Emotion.SADNESS
        "szept", "cicho", "tajemnica" -> Emotion.WHISPER
        "radość", "radosc", "entuzjazm" -> Emotion.JOY
        "pytanie", "zdziwienie" -> Emotion.QUESTION
        else -> Emotion.NEUTRAL
    }

    private fun parseAttributes(rawAttrs: String): Map<String, String> {
        if (rawAttrs.isBlank()) return emptyMap()
        val map = HashMap<String, String>(4)
        for (match in XML_ATTR_REGEX.findAll(rawAttrs)) {
            map[match.groupValues[1].lowercase()] = match.groupValues[2].trim()
        }
        return map
    }

    private fun parseBreakMs(time: String?, strength: String?): Int {
        if (!time.isNullOrBlank()) {
            val t = time.lowercase().trim()
            return when {
                t.endsWith("ms") -> t.removeSuffix("ms").toDoubleOrNull()?.toInt()?.coerceIn(0, 5000) ?: 350
                t.endsWith("s") -> ((t.removeSuffix("s").toDoubleOrNull() ?: 0.35) * 1000).toInt().coerceIn(0, 5000)
                else -> t.toIntOrNull()?.coerceIn(0, 5000) ?: 350
            }
        }
        return when (strength?.lowercase()) {
            "none" -> 0
            "x-weak" -> 100
            "weak" -> 200
            "medium" -> 350
            "strong" -> 600
            "x-strong" -> 900
            else -> 350
        }
    }

    private fun parseSsmlRate(raw: String?): Float {
        if (raw.isNullOrBlank()) return 1.0f
        val v = raw.lowercase().trim()
        return when (v) {
            "x-slow" -> 0.75f
            "slow" -> 0.88f
            "medium" -> 1.0f
            "fast" -> 1.12f
            "x-fast" -> 1.25f
            else -> if (v.endsWith("%")) {
                val pct = v.removeSuffix("%").toFloatOrNull() ?: 100f
                val factor = if (v.startsWith("+") || v.startsWith("-")) 1f + pct / 100f else pct / 100f
                factor.coerceIn(0.5f, 2.0f)
            } else {
                v.toFloatOrNull()?.coerceIn(0.5f, 2.0f) ?: 1.0f
            }
        }
    }

    private fun parseSsmlPitch(raw: String?): Float {
        if (raw.isNullOrBlank()) return 1.0f
        val v = raw.lowercase().trim()
        return when (v) {
            "x-low" -> 0.85f
            "low" -> 0.92f
            "medium" -> 1.0f
            "high" -> 1.08f
            "x-high" -> 1.16f
            else -> when {
                v.endsWith("st") -> {
                    val semi = v.removeSuffix("st").toDoubleOrNull() ?: 0.0
                    2.0.pow(semi / 12.0).toFloat().coerceIn(0.5f, 1.8f)
                }
                v.endsWith("%") -> {
                    val pct = v.removeSuffix("%").toFloatOrNull() ?: 0f
                    val factor = if (v.startsWith("+") || v.startsWith("-")) 1f + pct / 100f else pct / 100f
                    factor.coerceIn(0.5f, 1.8f)
                }
                else -> v.toFloatOrNull()?.coerceIn(0.5f, 1.8f) ?: 1.0f
            }
        }
    }

    private fun parseSsmlVolume(raw: String?): Float {
        if (raw.isNullOrBlank()) return 1.0f
        val v = raw.lowercase().trim()
        return when (v) {
            "silent" -> 0.0f
            "x-soft" -> 0.45f
            "soft" -> 0.65f
            "medium" -> 1.0f
            "loud" -> 1.18f
            "x-loud" -> 1.32f
            else -> when {
                v.endsWith("db") -> {
                    val db = v.removeSuffix("db").toDoubleOrNull() ?: 0.0
                    10.0.pow(db / 20.0).toFloat().coerceIn(0.1f, 2.0f)
                }
                v.endsWith("%") -> {
                    val pct = v.removeSuffix("%").toFloatOrNull() ?: 100f
                    val factor = if (v.startsWith("+") || v.startsWith("-")) 1f + pct / 100f else pct / 100f
                    factor.coerceIn(0.1f, 2.0f)
                }
                else -> v.toFloatOrNull()?.coerceIn(0.1f, 2.0f) ?: 1.0f
            }
        }
    }
}
