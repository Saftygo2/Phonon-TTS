package com.example.phonon

import java.io.InputStream

/**
 * Czysta logika importu własnych głosów (bez zależności od Androida): nazwy plików i
 * kontrola nagłówka formatu safetensors przed skopiowaniem do katalogu modelu.
 */
object VoiceFileUtils {
    const val MAX_VOICE_FILE_BYTES = 64L * 1024 * 1024
    private const val MAX_HEADER_BYTES = 4L * 1024 * 1024
    private const val MAX_NAME_LENGTH = 64
    private val UNSAFE_CHARS = Regex("""[^\p{L}\p{N}._ -]+""")

    /** Nazwa głosu z nazwy pliku; null, gdy nic sensownego nie zostaje lub to zarezerwowane "default". */
    fun sanitizeName(rawFileName: String?): String? {
        var base = rawFileName.orEmpty().substringAfterLast('/').substringAfterLast('\\').trim()
        if (base.endsWith(".safetensors", ignoreCase = true)) base = base.dropLast(".safetensors".length)
        val cleaned = UNSAFE_CHARS.replace(base, "_").trim(' ', '.', '_', '-').take(MAX_NAME_LENGTH).trim(' ', '.', '_', '-')
        if (cleaned.isBlank() || cleaned.equals("default", ignoreCase = true)) return null
        return cleaned
    }

    /**
     * Sprawdza, czy strumień wygląda jak plik safetensors: 8 bajtów długości nagłówka (little
     * endian), potem nagłówek JSON mieszczący się w pliku. Nie ładuje tensorów.
     */
    fun looksLikeSafetensors(input: InputStream, totalSize: Long): Boolean {
        if (totalSize < 10 || totalSize > MAX_VOICE_FILE_BYTES) return false
        val lenBytes = ByteArray(8)
        if (!readFully(input, lenBytes)) return false
        var headerLen = 0L
        for (i in 7 downTo 0) headerLen = (headerLen shl 8) or (lenBytes[i].toLong() and 0xFF)
        if (headerLen <= 1 || headerLen > MAX_HEADER_BYTES || 8 + headerLen > totalSize) return false
        val header = ByteArray(headerLen.toInt())
        if (!readFully(input, header)) return false
        val text = String(header, Charsets.UTF_8).trim()
        return text.startsWith("{") && text.endsWith("}") && "\"dtype\"" in text
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n < 0) return false
            read += n
        }
        return true
    }
}
