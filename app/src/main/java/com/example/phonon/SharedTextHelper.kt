package com.example.phonon

/**
 * Narzędzie pomocnicze do wyodrębniania tekstu udostępnianego przez systemowe menu
 * Androida (`ACTION_SEND`) z obsługą tytułu strony/artykułu (`EXTRA_SUBJECT`).
 */
object SharedTextHelper {
    fun extractSharedText(subject: String?, text: String?): String? {
        val cleanText = text?.trim().orEmpty()
        val cleanSubject = subject?.trim().orEmpty()
        if (cleanText.isEmpty()) {
            return cleanSubject.takeIf { it.isNotEmpty() }
        }
        if (cleanSubject.isEmpty()) {
            return cleanText
        }
        if (cleanText.startsWith(cleanSubject, ignoreCase = true) ||
            cleanText.contains(cleanSubject, ignoreCase = true)
        ) {
            return cleanText
        }
        return "$cleanSubject\n$cleanText"
    }
}
