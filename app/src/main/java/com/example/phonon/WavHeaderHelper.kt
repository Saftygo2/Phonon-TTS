package com.example.phonon

/**
 * Generator standardowego 44-bajtowego nagłówka RIFF/WAV dla strumieni PCM 16-bit (Little-Endian).
 */
object WavHeaderHelper {
    const val WAV_HEADER_SIZE_BYTES = 44

    fun buildWavHeader(
        pcmDataSizeBytes: Long,
        sampleRate: Int,
        channels: Int = 1,
        bitsPerSample: Int = 16,
    ): ByteArray {
        val safeDataSize = pcmDataSizeBytes.coerceIn(0L, 0xFFFFFFFFL - 36L)
        val riffChunkSize = safeDataSize + 36L
        val byteRate = sampleRate.toLong() * channels * bitsPerSample / 8L
        val blockAlign = channels * bitsPerSample / 8

        val header = ByteArray(WAV_HEADER_SIZE_BYTES)
        // "RIFF"
        header[0] = 'R'.code.toByte()
        header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte()
        header[3] = 'F'.code.toByte()
        writeIntLe(header, 4, riffChunkSize.toInt())
        // "WAVE"
        header[8] = 'W'.code.toByte()
        header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte()
        header[11] = 'E'.code.toByte()
        // "fmt "
        header[12] = 'f'.code.toByte()
        header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte()
        header[15] = ' '.code.toByte()
        // Subchunk1Size (16 for PCM)
        writeIntLe(header, 16, 16)
        // AudioFormat (1 = PCM)
        writeShortLe(header, 20, 1)
        // NumChannels
        writeShortLe(header, 22, channels)
        // SampleRate
        writeIntLe(header, 24, sampleRate)
        // ByteRate
        writeIntLe(header, 28, byteRate.toInt())
        // BlockAlign
        writeShortLe(header, 32, blockAlign)
        // BitsPerSample
        writeShortLe(header, 34, bitsPerSample)
        // "data"
        header[36] = 'd'.code.toByte()
        header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte()
        header[39] = 'a'.code.toByte()
        writeIntLe(header, 40, safeDataSize.toInt())
        return header
    }

    private fun writeIntLe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeShortLe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}
