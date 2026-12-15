package com.example.phonon

/**
 * Decyduje, czy czytanie przerwane przez system (rozmowa, nawigacja, inne audio) wolno wznowić
 * automatycznie. Czysta logika bez zależności od Androida.
 */
class InterruptionPolicy {
    private var resumeOnGain = false

    /** Chwilowa utrata focusu. Zwraca true, jeśli trzeba wstrzymać czytanie. */
    fun onTransientLoss(isPaused: Boolean): Boolean {
        if (isPaused) return false
        resumeOnGain = true
        return true
    }

    /** Odzyskanie focusu. Zwraca true tylko po przerwie, którą sami wywołaliśmy. */
    fun onGain(): Boolean = resumeOnGain.also { resumeOnGain = false }

    /** Ręczna pauza/wznowienie, trwała utrata focusu lub odłączenie słuchawek. */
    fun cancelAutoResume() {
        resumeOnGain = false
    }
}
