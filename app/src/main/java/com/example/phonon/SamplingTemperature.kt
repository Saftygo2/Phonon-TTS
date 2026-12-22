package com.example.phonon

import java.util.Locale

/**
 * Sterowanie temperaturą próbkowania (`ptts_set_temperature`) natywnego silnika Phonon TTS.
 *
 * Wartości przechowywane są jako procenty (`0..100`, co odpowiada `0.00..1.00`), aby uniknąć
 * błędów zaokrągleń zmiennoprzecinkowych w suwaku, DataStore oraz kopii zapasowej JSON.
 * Domyślna temperatura silnika `xn-ptts` (`SynthBuilder`) wynosi `0.30` (`30%`), a tryb
 * konwersacyjny `s2s` w `xn-ptts` używa `0.80` (`80%`).
 */
object SamplingTemperature {
    const val MIN_PERCENT = 0
    const val DEFAULT_PERCENT = 30
    const val MAX_PERCENT = 100
    const val STEP_PERCENT = 5

    fun clampPercent(percent: Int): Int = percent.coerceIn(MIN_PERCENT, MAX_PERCENT)

    fun snapPercent(percent: Int): Int =
        (((percent + STEP_PERCENT / 2) / STEP_PERCENT) * STEP_PERCENT).coerceIn(MIN_PERCENT, MAX_PERCENT)

    fun percentToFloat(percent: Int): Float = clampPercent(percent) / 100f

    fun format(percent: Int): String {
        val value = percentToFloat(percent)
        return String.format(Locale.US, "%.2f", value)
    }

    /**
     * Wyznacza efektywną temperaturę dla pojedynczego segmentu.
     * Gdy [dynamicEnabled] lub [autoProsodyEnabled] jest wyłączone, zwraca dokładnie wartość bazową.
     */
    fun resolve(
        baseTemperaturePercent: Int,
        dynamicEnabled: Boolean,
        autoProsodyEnabled: Boolean,
        expressionIntensityPercent: Int,
        emotion: Emotion,
        isDialogue: Boolean,
        hasExclamation: Boolean = false,
    ): Float {
        val base = percentToFloat(baseTemperaturePercent)
        if (!dynamicEnabled || !autoProsodyEnabled) return base

        val intensity = expressionIntensityPercent.coerceIn(0, 150) / 100f
        val emotionDelta = when (emotion) {
            Emotion.JOY -> 0.20f
            Emotion.ANGER -> 0.20f
            Emotion.QUESTION -> 0.15f
            Emotion.SADNESS -> 0.05f
            Emotion.WHISPER -> -0.05f
            Emotion.NEUTRAL -> 0.00f
        }
        val dialogueDelta = if (isDialogue) 0.10f else 0.00f
        val exclamationDelta = if (hasExclamation && emotion == Emotion.NEUTRAL) {
            if (isDialogue) 0.15f else 0.05f
        } else {
            0.00f
        }
        val raw = base + (emotionDelta + dialogueDelta + exclamationDelta) * intensity
        return raw.coerceIn(0.0f, MAX_PERCENT / 100f)
    }
}
