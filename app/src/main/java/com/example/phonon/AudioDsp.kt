package com.example.phonon

/**
 * Zgodny wstecznie wrapper strumieniowy delegujący do [SonicAudioProcessor].
 */
class AudioDsp(
    speechRatePercent: Int,
    pitchPercent: Int,
    sampleRate: Int = PhononEngineManager.DEFAULT_SAMPLE_RATE,
    volumeMultiplier: Float = 1.0f,
) {
    private val processor = SonicAudioProcessor(
        sampleRate = sampleRate,
        speed = speechRatePercent / 100f,
        pitch = pitchPercent / 100f,
        volume = volumeMultiplier,
    )

    fun process(chunk: FloatArray): FloatArray = processor.processFloat(chunk)

    fun flush(): FloatArray = processor.flushFloat()

    companion object {
        fun floatToPcm16(pcm: FloatArray): ByteArray = SonicAudioProcessor.floatToPcm16(pcm)
    }
}
