package com.example.phonon

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Stabilny procesor audio PCM 16-bit mono w czystym Kotlinie (WSOLA / Sonic).
 *
 * Tryb „Zero-Allocation”:
 * - Gdy `speed` mieści się w `0.99f..1.01f`, `volume` w `0.99f..1.01f`, a filtr ciepła jest nieaktywny
 *   ([Emotion.WHISPER] / [Emotion.SADNESS] wyłączone), omija WSOLA i wszelkie alokacje tablic pośrednich,
 *   przekazując dane bezpośrednio dalej.
 * - W pozostałych przypadkach reużywa wstępnie zaalokowanych buforów roboczych przypisanych do bieżącego
 *   wątku roboczego ([ThreadLocal]), eliminując tworzenie tablic `FloatArray` / `ShortArray` dla każdego segmentu.
 */
class SonicAudioProcessor(
    val sampleRate: Int = 24000,
    speed: Float = 1.0f,
    @Suppress("UNUSED_PARAMETER") pitch: Float = 1.0f,
    volume: Float = 1.0f,
    val emotion: Emotion = Emotion.NEUTRAL,
) {
    val speedFactor: Float = speed.coerceIn(0.25f, 4.0f)
    val pitchFactor: Float = 1.0f
    val volumeFactor: Float = volume.coerceIn(0.0f, 2.5f)
    val warmthFilterEnabled: Boolean = emotion == Emotion.WHISPER || emotion == Emotion.SADNESS

    private val skipWsola: Boolean = speedFactor in 0.99f..1.01f
    private val skipVolume: Boolean = volumeFactor in 0.99f..1.01f
    val isZeroAllocationBypass: Boolean = skipWsola && skipVolume && !warmthFilterEnabled

    private val winSize: Int = ((sampleRate * 0.040f).toInt() and 0x7FFFFFFE).coerceIn(256, 2048)
    private val halfWin: Int = winSize / 2
    private val seekRadius: Int = (winSize / 4).coerceAtLeast(64)
    private val fadeSamples: Int = (sampleRate * 0.005f).roundToInt().coerceAtLeast(1)

    // Reużywalne bufory wątku roboczego — brak alokacji na segment
    private val scratch: ThreadScratch = THREAD_SCRATCH.get()!!

    private var inLen = 0
    private var inPos = 0.0
    private var firstFrame = true
    private var lastBestStart = -1
    private var wsolaOutLen = 0
    private var finalFloatLen = 0
    private var fadeInPos = 0
    private var totalStreamSamples = 0L
    private var fadeTailLen = 0
    private var prevWarmthSample = 0f

    init {
        if (!isZeroAllocationBypass) {
            scratch.prepareFor(winSize, halfWin, fadeSamples)
        }
        reset()
    }

    fun reset() {
        inLen = 0
        inPos = 0.0
        firstFrame = true
        lastBestStart = -1
        wsolaOutLen = 0
        finalFloatLen = 0
        fadeInPos = 0
        totalStreamSamples = 0L
        fadeTailLen = 0
        prevWarmthSample = 0f
        if (!isZeroAllocationBypass) {
            scratch.overlapTail.fill(0f, 0, min(halfWin, scratch.overlapTail.size))
            scratch.fadeTailBuf.fill(0f, 0, min(fadeSamples, scratch.fadeTailBuf.size))
        }
    }

    /**
     * Przetwarza porcję próbek [FloatArray] w zakresie `[-1f, 1f]`.
     * W trybie „Zero-Allocation” dla pełnego bufora zwraca wejściowy [chunk] bez kopiowania.
     */
    fun processFloat(chunk: FloatArray, length: Int = chunk.size): FloatArray {
        if (length <= 0) return EMPTY_FLOAT
        if (isZeroAllocationBypass) {
            return if (length == chunk.size) chunk else chunk.copyOf(length)
        }
        processStreamingInternal(chunk, length, flush = false)
        if (finalFloatLen == 0) return EMPTY_FLOAT
        val out = FloatArray(finalFloatLen)
        System.arraycopy(scratch.finalFloatBuf, 0, out, 0, finalFloatLen)
        return out
    }

    fun flushFloat(): FloatArray {
        if (isZeroAllocationBypass) return EMPTY_FLOAT
        processStreamingInternal(EMPTY_FLOAT, 0, flush = true)
        if (finalFloatLen == 0) return EMPTY_FLOAT
        val out = FloatArray(finalFloatLen)
        System.arraycopy(scratch.finalFloatBuf, 0, out, 0, finalFloatLen)
        return out
    }

    /**
     * Przetwarza próbkę [FloatArray] w trybie strumieniowym i przekazuje bajty PCM16 (little-endian, mono)
     * korzystając z prealokowanego bufora [ThreadScratch.pcmByteScratch].
     */
    fun processFloatToPcm16(
        chunk: FloatArray,
        length: Int = chunk.size,
        onBytes: (bytes: ByteArray, byteCount: Int) -> Boolean,
    ): Boolean {
        if (length <= 0) return true
        if (isZeroAllocationBypass) {
            val byteCount = encodeDirectFloatToPcm16Bytes(chunk, length)
            return onBytes(scratch.pcmByteScratch, byteCount)
        }
        processStreamingInternal(chunk, length, flush = false)
        if (finalFloatLen <= 0) return true
        val byteCount = encodeInternalFloatToPcm16Bytes(finalFloatLen)
        return onBytes(scratch.pcmByteScratch, byteCount)
    }

    fun flushToPcm16(
        onBytes: (bytes: ByteArray, byteCount: Int) -> Boolean,
    ): Boolean {
        if (isZeroAllocationBypass) return true
        processStreamingInternal(EMPTY_FLOAT, 0, flush = true)
        if (finalFloatLen <= 0) return true
        val byteCount = encodeInternalFloatToPcm16Bytes(finalFloatLen)
        return onBytes(scratch.pcmByteScratch, byteCount)
    }

    /**
     * Przetwarza cały bufor [ShortArray] (PCM 16-bit mono) z jednorazowym flush.
     * W trybie „Zero-Allocation” dla pełnego bufora zwraca wejściowy [samples] bez alokacji.
     */
    fun processShortBuffer(samples: ShortArray, length: Int = samples.size): ShortArray {
        if (length <= 0) return EMPTY_SHORT
        if (isZeroAllocationBypass) {
            return if (length == samples.size) samples else samples.copyOf(length)
        }

        if (skipWsola) {
            val out = ShortArray(length)
            val vol = volumeFactor
            val applyEdgeFade = length >= fadeSamples * 4
            var prev = 0f
            for (i in 0 until length) {
                var sample = samples[i] * vol
                if (warmthFilterEnabled) {
                    sample = 0.85f * sample + 0.15f * prev
                    prev = sample
                }
                if (applyEdgeFade) {
                    if (i < fadeSamples) {
                        sample *= (i.toFloat() / fadeSamples)
                    } else if (i >= length - fadeSamples) {
                        sample *= ((length - 1 - i).toFloat() / fadeSamples)
                    }
                }
                out[i] = sample.roundToInt().coerceIn(-32768, 32767).toShort()
            }
            return out
        }

        scratch.ensureFloatInScratch(length)
        val srcFloat = scratch.pcmShortScratchToFloatBuf
        for (i in 0 until length) {
            srcFloat[i] = samples[i] / 32768f
        }

        reset()
        runWsola(srcFloat, length, flush = true)
        val total = wsolaOutLen
        if (total <= 0) return EMPTY_SHORT

        val applyEdgeFade = total >= fadeSamples * 2
        val fadeLen = min(fadeSamples, total)
        val vol = volumeFactor
        val wsolaOut = scratch.wsolaOutBuf
        val out = ShortArray(total)
        var prev = 0f
        for (i in 0 until total) {
            var v = if (skipVolume) wsolaOut[i] else wsolaOut[i] * vol
            if (warmthFilterEnabled) {
                v = 0.85f * v + 0.15f * prev
                prev = v
            }
            if (applyEdgeFade) {
                if (i < fadeLen) {
                    v *= (i.toFloat() / fadeLen)
                }
                if (i >= total - fadeLen) {
                    v *= ((total - 1 - i).toFloat() / fadeLen)
                }
            }
            out[i] = (v * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun encodeDirectFloatToPcm16Bytes(src: FloatArray, sampleCount: Int): Int {
        val neededBytes = sampleCount * 2
        scratch.ensurePcmByteCapacity(neededBytes)
        val dst = scratch.pcmByteScratch
        var j = 0
        for (i in 0 until sampleCount) {
            val s = (src[i] * 32767f).roundToInt().coerceIn(-32768, 32767)
            dst[j++] = s.toByte()
            dst[j++] = (s shr 8).toByte()
        }
        return neededBytes
    }

    private fun encodeInternalFloatToPcm16Bytes(sampleCount: Int): Int {
        val neededBytes = sampleCount * 2
        scratch.ensurePcmByteCapacity(neededBytes)
        val dst = scratch.pcmByteScratch
        val src = scratch.finalFloatBuf
        var j = 0
        for (i in 0 until sampleCount) {
            val s = (src[i] * 32767f).roundToInt().coerceIn(-32768, 32767)
            dst[j++] = s.toByte()
            dst[j++] = (s shr 8).toByte()
        }
        return neededBytes
    }

    private fun processStreamingInternal(chunk: FloatArray, length: Int, flush: Boolean) {
        finalFloatLen = 0
        if (isZeroAllocationBypass) {
            if (length > 0) {
                scratch.ensureFinalFloatCapacity(length)
                System.arraycopy(chunk, 0, scratch.finalFloatBuf, 0, length)
                finalFloatLen = length
            }
            return
        }

        // 1. Etap WSOLA (lub bezpośrednie przekazanie przy speed w 0.99..1.01)
        val stageSrc: FloatArray
        val stageLen: Int
        if (skipWsola) {
            stageSrc = chunk
            stageLen = length
        } else {
            runWsola(chunk, length, flush)
            stageSrc = scratch.wsolaOutBuf
            stageLen = wsolaOutLen
        }

        if (stageLen > 0) {
            scratch.ensureFinalFloatCapacity(stageLen)
            val finalBuf = scratch.finalFloatBuf
            if (skipVolume) {
                System.arraycopy(stageSrc, 0, finalBuf, 0, stageLen)
            } else {
                val vol = volumeFactor
                for (i in 0 until stageLen) {
                    finalBuf[i] = (stageSrc[i] * vol).coerceIn(-1f, 1f)
                }
            }
            // Ciepły filtr dolnoprzepustowy IIR dla profilów WHISPER i SADNESS (łagodzenie sybilantów)
            if (warmthFilterEnabled) {
                var prev = prevWarmthSample
                for (i in 0 until stageLen) {
                    val filtered = 0.85f * finalBuf[i] + 0.15f * prev
                    finalBuf[i] = filtered
                    prev = filtered
                }
                prevWarmthSample = prev
            }
            // Liniowy fade-in na samym początku fragmentu (5 ms = 120 próbek przy 24 kHz)
            var i = 0
            while (i < stageLen && fadeInPos < fadeSamples) {
                finalBuf[i] *= (fadeInPos.toFloat() / fadeSamples)
                fadeInPos++
                i++
            }
            totalStreamSamples += stageLen
        }

        val finalBuf = scratch.finalFloatBuf
        val fadeTailBuf = scratch.fadeTailBuf

        // 2. Utrzymuj bufor ogonowy o długości fadeSamples (5 ms), aby wykonać czysty fade-out na flush
        if (!flush) {
            val combined = fadeTailLen + stageLen
            if (combined <= fadeSamples) {
                if (stageLen > 0) {
                    System.arraycopy(finalBuf, 0, fadeTailBuf, fadeTailLen, stageLen)
                    fadeTailLen += stageLen
                }
                finalFloatLen = 0
                return
            }

            val emitCount = combined - fadeSamples
            scratch.ensureEmitScratchCapacity(emitCount)
            val emit = scratch.emitScratch
            val fromOldTail = min(emitCount, fadeTailLen)
            if (fromOldTail > 0) {
                System.arraycopy(fadeTailBuf, 0, emit, 0, fromOldTail)
            }
            val fromNew = emitCount - fromOldTail
            if (fromNew > 0) {
                System.arraycopy(finalBuf, 0, emit, fromOldTail, fromNew)
            }

            // Odtwórz nowy bufor ogonowy dokładnie ostatnich `fadeSamples` próbek
            val remOld = fadeTailLen - fromOldTail
            if (remOld > 0) {
                System.arraycopy(fadeTailBuf, fromOldTail, fadeTailBuf, 0, remOld)
            }
            val remNew = stageLen - fromNew
            if (remNew > 0) {
                System.arraycopy(finalBuf, fromNew, fadeTailBuf, remOld, remNew)
            }
            fadeTailLen = remOld + remNew

            scratch.ensureFinalFloatCapacity(emitCount)
            System.arraycopy(emit, 0, scratch.finalFloatBuf, 0, emitCount)
            finalFloatLen = emitCount
        } else {
            val total = fadeTailLen + stageLen
            if (total <= 0) {
                finalFloatLen = 0
                return
            }
            scratch.ensureEmitScratchCapacity(total)
            val emit = scratch.emitScratch
            if (fadeTailLen > 0) {
                System.arraycopy(fadeTailBuf, 0, emit, 0, fadeTailLen)
            }
            if (stageLen > 0) {
                System.arraycopy(finalBuf, 0, emit, fadeTailLen, stageLen)
            }
            fadeTailLen = 0

            // Liniowy fade-out (5 ms = 120 próbek przy 24 kHz) na końcu wygenerowanego fragmentu
            if (totalStreamSamples >= fadeSamples * 2L) {
                val fadeLen = min(fadeSamples, total)
                val startIdx = total - fadeLen
                for (j in 0 until fadeLen) {
                    emit[startIdx + j] *= ((fadeLen - 1 - j).toFloat() / fadeLen)
                }
            }

            scratch.ensureFinalFloatCapacity(total)
            System.arraycopy(emit, 0, scratch.finalFloatBuf, 0, total)
            finalFloatLen = total
        }
    }

    private fun runWsola(chunk: FloatArray, length: Int, flush: Boolean) {
        wsolaOutLen = 0
        if (length > 0) {
            scratch.ensureInCapacity(inLen + length)
            System.arraycopy(chunk, 0, scratch.inBuf, inLen, length)
            inLen += length
        }

        val hopIn = halfWin * speedFactor.toDouble()
        val neededTail = winSize + seekRadius
        val inBuf = scratch.inBuf
        val frameScratch = scratch.frameScratch
        val hann = scratch.hann
        val overlapTail = scratch.overlapTail

        while (true) {
            val nominal = inPos.roundToInt()
            val available = inLen - nominal
            // Przetwarzamy wyłącznie pełne okna o długości winSize, aby uniknąć zniekształceń przez zero-padding
            if (!flush && available < neededTail) break
            if (flush && nominal + winSize > inLen) break

            val bestStart = if (firstFrame) {
                nominal.coerceIn(0, max(0, inLen - winSize))
            } else {
                findBestOffset(nominal)
            }

            for (i in 0 until winSize) {
                frameScratch[i] = inBuf[bestStart + i] * hann[i]
            }

            scratch.ensureWsolaOutCapacity(wsolaOutLen + halfWin)
            val wsolaOut = scratch.wsolaOutBuf
            val outOffset = wsolaOutLen
            if (firstFrame) {
                for (i in 0 until halfWin) {
                    wsolaOut[outOffset + i] = inBuf[bestStart + i]
                }
                firstFrame = false
            } else {
                for (i in 0 until halfWin) {
                    wsolaOut[outOffset + i] = overlapTail[i] + frameScratch[i]
                }
            }
            for (i in 0 until halfWin) {
                overlapTail[i] = frameScratch[halfWin + i]
            }

            lastBestStart = bestStart
            wsolaOutLen += halfWin
            inPos += hopIn
        }

        if (!flush) {
            val safeConsume = minOf(
                max(0, inPos.toInt() - seekRadius - halfWin),
                if (lastBestStart >= 0) lastBestStart else Int.MAX_VALUE,
            )
            if (safeConsume > 0 && safeConsume <= inLen) {
                val remaining = inLen - safeConsume
                if (remaining > 0) {
                    System.arraycopy(inBuf, safeConsume, inBuf, 0, remaining)
                }
                inLen = remaining
                inPos -= safeConsume
                if (lastBestStart >= 0) {
                    lastBestStart -= safeConsume
                }
            }
        } else {
            // Na flush bezstratnie dopisujemy wszystkie pozostałe próbki z bufora wejściowego (brak ucinania końcówek)
            if (firstFrame) {
                if (inLen > 0) {
                    scratch.ensureWsolaOutCapacity(wsolaOutLen + inLen)
                    System.arraycopy(inBuf, 0, scratch.wsolaOutBuf, wsolaOutLen, inLen)
                    wsolaOutLen += inLen
                }
            } else if (lastBestStart >= 0) {
                val tailStart = (lastBestStart + halfWin).coerceIn(0, inLen)
                val crossLen = min(halfWin, inLen - tailStart)
                val extraLen = max(0, inLen - (tailStart + crossLen))
                scratch.ensureWsolaOutCapacity(wsolaOutLen + crossLen + extraLen)
                val wsolaOut = scratch.wsolaOutBuf
                for (i in 0 until crossLen) {
                    wsolaOut[wsolaOutLen + i] = overlapTail[i] + inBuf[tailStart + i] * hann[i]
                }
                wsolaOutLen += crossLen
                if (extraLen > 0) {
                    System.arraycopy(inBuf, tailStart + crossLen, wsolaOut, wsolaOutLen, extraLen)
                    wsolaOutLen += extraLen
                }
            }
            inLen = 0
            inPos = 0.0
            firstFrame = true
            lastBestStart = -1
            overlapTail.fill(0f, 0, min(halfWin, overlapTail.size))
        }
    }

    private fun findBestOffset(nominal: Int): Int {
        val searchStart = max(0, nominal - seekRadius)
        val searchEnd = min(inLen - winSize, nominal + seekRadius)
        if (searchEnd <= searchStart) {
            return nominal.coerceIn(0, max(0, inLen - winSize))
        }
        val inBuf = scratch.inBuf
        val overlapTail = scratch.overlapTail
        val hann = scratch.hann
        var bestIdx = nominal.coerceIn(searchStart, searchEnd)
        var bestCorr = Float.NEGATIVE_INFINITY
        var cand = searchStart
        while (cand <= searchEnd) {
            var corr = 0f
            var energy = 1e-6f
            var i = 0
            while (i < halfWin) {
                val a = overlapTail[i]
                val b = inBuf[cand + i] * hann[i]
                corr += a * b
                energy += b * b
                i += 4
            }
            val score = corr / sqrt(energy)
            if (score > bestCorr) {
                bestCorr = score
                bestIdx = cand
            }
            cand += 2
        }
        return bestIdx
    }

    private class ThreadScratch {
        var cachedWinSize = 0
        var hann = FloatArray(0)
        var frameScratch = FloatArray(0)
        var overlapTail = FloatArray(0)
        var fadeTailBuf = FloatArray(0)

        var inBuf = FloatArray(8192)
        var wsolaOutBuf = FloatArray(8192)
        var finalFloatBuf = FloatArray(8192)
        var emitScratch = FloatArray(8192)
        var pcmByteScratch = ByteArray(16384)
        var pcmShortScratchToFloatBuf = FloatArray(0)

        fun prepareFor(winSize: Int, halfWin: Int, fadeSamples: Int) {
            if (cachedWinSize != winSize) {
                cachedWinSize = winSize
                hann = FloatArray(winSize) { i ->
                    (0.5 * (1.0 - cos(2.0 * PI * i / (winSize - 1)))).toFloat()
                }
            }
            if (frameScratch.size < winSize) {
                frameScratch = FloatArray(winSize)
            }
            if (overlapTail.size < halfWin) {
                overlapTail = FloatArray(halfWin)
            }
            if (fadeTailBuf.size < fadeSamples) {
                fadeTailBuf = FloatArray(fadeSamples)
            }
        }

        fun ensurePcmByteCapacity(neededBytes: Int) {
            if (pcmByteScratch.size < neededBytes) {
                pcmByteScratch = ByteArray(max(neededBytes, pcmByteScratch.size * 2))
            }
        }

        fun ensureFloatInScratch(needed: Int) {
            if (pcmShortScratchToFloatBuf.size < needed) {
                pcmShortScratchToFloatBuf = FloatArray(max(needed, pcmShortScratchToFloatBuf.size * 2))
            }
        }

        fun ensureInCapacity(needed: Int) {
            if (inBuf.size < needed) {
                inBuf = inBuf.copyOf(max(needed, inBuf.size * 2))
            }
        }

        fun ensureWsolaOutCapacity(needed: Int) {
            if (wsolaOutBuf.size < needed) {
                wsolaOutBuf = wsolaOutBuf.copyOf(max(needed, wsolaOutBuf.size * 2))
            }
        }

        fun ensureFinalFloatCapacity(needed: Int) {
            if (finalFloatBuf.size < needed) {
                finalFloatBuf = finalFloatBuf.copyOf(max(needed, finalFloatBuf.size * 2))
            }
        }

        fun ensureEmitScratchCapacity(needed: Int) {
            if (emitScratch.size < needed) {
                emitScratch = emitScratch.copyOf(max(needed, emitScratch.size * 2))
            }
        }
    }

    companion object {
        private val EMPTY_FLOAT = FloatArray(0)
        private val EMPTY_SHORT = ShortArray(0)
        private val THREAD_SCRATCH = ThreadLocal.withInitial { ThreadScratch() }

        /**
         * Przetwarza tablicę próbek PCM 16-bit mono [ShortArray] w jednym wywołaniu.
         */
        fun process(
            samples: ShortArray,
            sampleRate: Int,
            speed: Float = 1.0f,
            pitch: Float = 1.0f,
            volume: Float = 1.0f,
            emotion: Emotion = Emotion.NEUTRAL,
        ): ShortArray = SonicAudioProcessor(
            sampleRate = sampleRate,
            speed = speed,
            pitch = pitch,
            volume = volume,
            emotion = emotion,
        ).processShortBuffer(samples)

        /**
         * Przetwarza tablicę próbek zmiennoprzecinkowych [FloatArray] w jednym wywołaniu.
         */
        fun process(
            samples: FloatArray,
            sampleRate: Int,
            speed: Float = 1.0f,
            pitch: Float = 1.0f,
            volume: Float = 1.0f,
            emotion: Emotion = Emotion.NEUTRAL,
        ): FloatArray {
            if (samples.isEmpty()) return EMPTY_FLOAT
            val processor = SonicAudioProcessor(
                sampleRate = sampleRate,
                speed = speed,
                pitch = pitch,
                volume = volume,
                emotion = emotion,
            )
            val head = processor.processFloat(samples)
            val tail = processor.flushFloat()
            if (tail.isEmpty()) return head
            if (head.isEmpty()) return tail
            val out = FloatArray(head.size + tail.size)
            System.arraycopy(head, 0, out, 0, head.size)
            System.arraycopy(tail, 0, out, head.size, tail.size)
            return out
        }

        fun floatToPcm16(pcm: FloatArray, volume: Float = 1.0f): ByteArray {
            val out = ByteArray(pcm.size * 2)
            val vol = volume.coerceIn(0f, 2.5f)
            for (i in pcm.indices) {
                val s = (pcm[i] * vol * 32767f).roundToInt().coerceIn(-32768, 32767)
                out[2 * i] = s.toByte()
                out[2 * i + 1] = (s shr 8).toByte()
            }
            return out
        }
    }
}
