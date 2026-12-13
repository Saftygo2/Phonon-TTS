package com.example.phonon

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Lekki procesor audio PCM 16-bit mono w czystym Kotlinie (WSOLA / Sonic).
 *
 * Umożliwia niezależne rozciąganie czasowe ([speed]), zmianę wysokości tonu ([pitch])
 * bez efektu „wiewiórki” oraz regulację głośności ([volume]) z zabezpieczeniem przed
 * przesterowaniem w zakresie [-32768, 32767].
 *
 * Wszystkie bufory robocze są prealokowane i wielokrotnie używane bez tworzenia zbędnych
 * tablic w pętli przetwarzania ramek audio.
 */
class SonicAudioProcessor(
    val sampleRate: Int = 24000,
    speed: Float = 1.0f,
    pitch: Float = 1.0f,
    volume: Float = 1.0f,
) {
    val speedFactor: Float = speed.coerceIn(0.25f, 4.0f)
    val pitchFactor: Float = pitch.coerceIn(0.25f, 4.0f)
    val volumeFactor: Float = volume.coerceIn(0.0f, 2.5f)

    private val skipTimeScale: Boolean = abs(speedFactor - 1.0f) < EPSILON && abs(pitchFactor - 1.0f) < EPSILON
    private val wsolaRate: Float = (speedFactor / pitchFactor).coerceIn(0.25f, 4.0f)
    private val skipWsola: Boolean = skipTimeScale || abs(wsolaRate - 1.0f) < EPSILON
    private val skipResample: Boolean = skipTimeScale || abs(pitchFactor - 1.0f) < EPSILON
    private val skipVolume: Boolean = abs(volumeFactor - 1.0f) < 0.005f

    private val winSize: Int = ((sampleRate * 0.040f).toInt() and 0x7FFFFFFE).coerceIn(256, 2048)
    private val halfWin: Int = winSize / 2
    private val seekRadius: Int = (winSize / 4).coerceAtLeast(64)

    private val hann = FloatArray(winSize) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (winSize - 1)))).toFloat()
    }
    private val frameScratch = FloatArray(winSize)
    private val overlapTail = FloatArray(halfWin)

    // Prealokowane bufory pierścieniowe/liniowe z leniwym powiększaniem pojemności
    private var inBuf = FloatArray(max(winSize * 4, 8192))
    private var inLen = 0
    private var inPos = 0.0
    private var firstFrame = true

    private var wsolaOutBuf = FloatArray(max(winSize * 4, 8192))
    private var wsolaOutLen = 0

    private var resampleBuf = FloatArray(max(winSize * 4, 8192))
    private var resampleLen = 0
    private var resamplePos = 0.0

    private var finalFloatBuf = FloatArray(max(winSize * 4, 8192))
    private var finalFloatLen = 0

    private var pcmByteScratch = ByteArray(max(winSize * 8, 16384))
    private var pcmShortScratch = ShortArray(max(winSize * 4, 8192))

    fun reset() {
        inLen = 0
        inPos = 0.0
        firstFrame = true
        overlapTail.fill(0f)
        wsolaOutLen = 0
        resampleLen = 0
        resamplePos = 0.0
        finalFloatLen = 0
    }

    /**
     * Przetwarza porcję próbek [FloatArray] (zakres [-1f, 1f]) i zwraca liczbę
     * wyprodukowanych próbek gotowych w wewnętrznym buforze [outFloatBuffer] lub
     * konwertuje bezpośrednio do PCM16.
     */
    fun processFloat(chunk: FloatArray, length: Int = chunk.size): FloatArray {
        if (length <= 0) return EMPTY_FLOAT
        processInternal(chunk, length, flush = false)
        if (finalFloatLen == 0) return EMPTY_FLOAT
        val out = FloatArray(finalFloatLen)
        System.arraycopy(finalFloatBuf, 0, out, 0, finalFloatLen)
        return out
    }

    fun flushFloat(): FloatArray {
        if (skipTimeScale) return EMPTY_FLOAT
        processInternal(EMPTY_FLOAT, 0, flush = true)
        if (finalFloatLen == 0) return EMPTY_FLOAT
        val out = FloatArray(finalFloatLen)
        System.arraycopy(finalFloatBuf, 0, out, 0, finalFloatLen)
        return out
    }

    /**
     * Przetwarza próbkę [FloatArray] w trybie strumieniowym i przekazuje bajty PCM16
     * (little-endian, mono) bez zbędnych alokacji w pętli WSOLA.
     */
    fun processFloatToPcm16(
        chunk: FloatArray,
        length: Int = chunk.size,
        onBytes: (bytes: ByteArray, byteCount: Int) -> Boolean,
    ): Boolean {
        if (length <= 0) return true
        val produced = processFloatIntoInternal(chunk, length, flush = false)
        if (produced <= 0) return true
        val byteCount = encodeInternalFloatToPcm16Bytes(produced)
        return onBytes(pcmByteScratchInternal(), byteCount)
    }

    fun flushToPcm16(
        onBytes: (bytes: ByteArray, byteCount: Int) -> Boolean,
    ): Boolean {
        if (skipTimeScale) return true
        val produced = processFloatIntoInternal(EMPTY_FLOAT, 0, flush = true)
        if (produced <= 0) return true
        val byteCount = encodeInternalFloatToPcm16Bytes(produced)
        return onBytes(pcmByteScratchInternal(), byteCount)
    }

    /**
     * Przetwarza cały bufor [ShortArray] (PCM 16-bit mono) z jednorazowym flush
     * i zwraca nowy [ShortArray] z uwzględnieniem [speedFactor], [pitchFactor] oraz [volumeFactor].
     */
    fun processShortBuffer(samples: ShortArray, length: Int = samples.size): ShortArray {
        if (length <= 0) return EMPTY_SHORT
        if (skipTimeScale && skipVolume) {
            return if (length == samples.size) samples.copyOf() else samples.copyOf(length)
        }
        if (skipTimeScale) {
            val out = ShortArray(length)
            val vol = volumeFactor
            for (i in 0 until length) {
                out[i] = (samples[i] * vol).roundToInt().coerceIn(-32768, 32767).toShort()
            }
            return out
        }

        ensureFloatInScratch(length)
        val srcFloat = pcmShortScratchToFloatBuf
        for (i in 0 until length) {
            srcFloat[i] = samples[i] / 32768f
        }

        reset()
        processInternal(srcFloat, length, flush = false)
        val firstCount = finalFloatLen
        ensureShortCapacity(firstCount)
        writeFloatToShort(finalFloatBuf, firstCount, pcmShortScratch, 0)

        processInternal(EMPTY_FLOAT, 0, flush = true)
        val tailCount = finalFloatLen
        val total = firstCount + tailCount
        val out = ShortArray(total)
        if (firstCount > 0) {
            System.arraycopy(pcmShortScratch, 0, out, 0, firstCount)
        }
        if (tailCount > 0) {
            writeFloatToShort(finalFloatBuf, tailCount, out, firstCount)
        }
        return out
    }

    @PublishedApi
    internal fun processFloatIntoInternal(chunk: FloatArray, length: Int, flush: Boolean): Int {
        processInternal(chunk, length, flush)
        return finalFloatLen
    }

    @PublishedApi
    internal fun encodeInternalFloatToPcm16Bytes(sampleCount: Int): Int {
        val neededBytes = sampleCount * 2
        if (pcmByteScratch.size < neededBytes) {
            pcmByteScratch = ByteArray(neededBytes)
        }
        val dst = pcmByteScratch
        val src = finalFloatBuf
        val vol = volumeFactor
        val applyVol = !skipVolume
        var j = 0
        for (i in 0 until sampleCount) {
            val scaled = if (applyVol) src[i] * vol else src[i]
            val s = (scaled * 32767f).roundToInt().coerceIn(-32768, 32767)
            dst[j++] = s.toByte()
            dst[j++] = (s shr 8).toByte()
        }
        return neededBytes
    }

    @PublishedApi
    internal fun pcmByteScratchInternal(): ByteArray = pcmByteScratch

    private fun writeFloatToShort(src: FloatArray, count: Int, dst: ShortArray, dstOffset: Int) {
        val vol = volumeFactor
        val applyVol = !skipVolume
        for (i in 0 until count) {
            val scaled = if (applyVol) src[i] * vol else src[i]
            dst[dstOffset + i] = (scaled * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private fun processInternal(chunk: FloatArray, length: Int, flush: Boolean) {
        finalFloatLen = 0

        if (skipTimeScale) {
            if (length <= 0) return
            ensureFinalFloatCapacity(length)
            if (skipVolume) {
                System.arraycopy(chunk, 0, finalFloatBuf, 0, length)
            } else {
                val vol = volumeFactor
                for (i in 0 until length) {
                    finalFloatBuf[i] = (chunk[i] * vol).coerceIn(-1f, 1f)
                }
            }
            finalFloatLen = length
            return
        }

        // 1. Etap WSOLA
        val wsolaSrc: FloatArray
        val wsolaLen: Int
        if (skipWsola) {
            wsolaSrc = chunk
            wsolaLen = length
        } else {
            runWsola(chunk, length, flush)
            wsolaSrc = wsolaOutBuf
            wsolaLen = wsolaOutLen
        }

        // 2. Etap Resampling (pitch)
        if (skipResample) {
            if (wsolaLen > 0) {
                ensureFinalFloatCapacity(wsolaLen)
                if (skipVolume) {
                    System.arraycopy(wsolaSrc, 0, finalFloatBuf, 0, wsolaLen)
                } else {
                    val vol = volumeFactor
                    for (i in 0 until wsolaLen) {
                        finalFloatBuf[i] = (wsolaSrc[i] * vol).coerceIn(-1f, 1f)
                    }
                }
                finalFloatLen = wsolaLen
            }
        } else {
            runResample(wsolaSrc, wsolaLen, flush)
            if (!skipVolume && finalFloatLen > 0) {
                val vol = volumeFactor
                for (i in 0 until finalFloatLen) {
                    finalFloatBuf[i] = (finalFloatBuf[i] * vol).coerceIn(-1f, 1f)
                }
            }
        }
    }

    private fun runWsola(chunk: FloatArray, length: Int, flush: Boolean) {
        wsolaOutLen = 0
        if (length > 0) {
            ensureInCapacity(inLen + length)
            System.arraycopy(chunk, 0, inBuf, inLen, length)
            inLen += length
        }

        val hopIn = halfWin * wsolaRate.toDouble()
        val neededTail = winSize + seekRadius

        while (true) {
            val nominal = inPos.roundToInt()
            val available = inLen - nominal
            if (!flush && available < neededTail) break
            if (flush && nominal >= inLen) break

            val bestStart = if (firstFrame) {
                nominal.coerceIn(0, max(0, inLen - 1))
            } else {
                findBestOffset(nominal)
            }

            val copyLen = min(winSize, max(0, inLen - bestStart))
            for (i in 0 until copyLen) {
                frameScratch[i] = inBuf[bestStart + i] * hann[i]
            }
            if (copyLen < winSize) {
                frameScratch.fill(0f, copyLen, winSize)
            }

            ensureWsolaOutCapacity(wsolaOutLen + halfWin)
            val outOffset = wsolaOutLen
            if (firstFrame) {
                val directLen = min(halfWin, copyLen)
                for (i in 0 until directLen) {
                    wsolaOutBuf[outOffset + i] = inBuf[bestStart + i]
                }
                if (directLen < halfWin) {
                    wsolaOutBuf.fill(0f, outOffset + directLen, outOffset + halfWin)
                }
                firstFrame = false
            } else {
                for (i in 0 until halfWin) {
                    wsolaOutBuf[outOffset + i] = overlapTail[i] + frameScratch[i]
                }
            }
            for (i in 0 until halfWin) {
                overlapTail[i] = frameScratch[halfWin + i]
            }

            wsolaOutLen += halfWin
            inPos += hopIn
            if (flush && inPos >= inLen) break
        }

        val consume = max(0, inPos.toInt() - seekRadius - halfWin)
        if (consume > 0 && consume <= inLen) {
            val remaining = inLen - consume
            if (remaining > 0) {
                System.arraycopy(inBuf, consume, inBuf, 0, remaining)
            }
            inLen = remaining
            inPos -= consume
        } else if (flush) {
            inLen = 0
            inPos = 0.0
        }

        if (flush && !firstFrame) {
            ensureWsolaOutCapacity(wsolaOutLen + halfWin)
            System.arraycopy(overlapTail, 0, wsolaOutBuf, wsolaOutLen, halfWin)
            wsolaOutLen += halfWin
        }
        if (flush) {
            inLen = 0
            inPos = 0.0
            firstFrame = true
        }
    }

    private fun findBestOffset(nominal: Int): Int {
        val searchStart = max(0, nominal - seekRadius)
        val searchEnd = min(inLen - winSize, nominal + seekRadius)
        if (searchEnd <= searchStart) {
            return nominal.coerceIn(0, max(0, inLen - 1))
        }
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

    private fun runResample(samples: FloatArray, length: Int, flush: Boolean) {
        if (length > 0) {
            ensureResampleCapacity(resampleLen + length)
            System.arraycopy(samples, 0, resampleBuf, resampleLen, length)
            resampleLen += length
        }

        if (resampleLen < 2) {
            if (!flush) return
            if (resampleLen > 0) {
                ensureFinalFloatCapacity(resampleLen)
                System.arraycopy(resampleBuf, 0, finalFloatBuf, 0, resampleLen)
                finalFloatLen = resampleLen
            }
            resampleLen = 0
            resamplePos = 0.0
            return
        }

        val step = pitchFactor.toDouble()
        val limit = if (flush) resampleLen - 1.0 else resampleLen - 2.0
        val estimated = max(0, ((limit - resamplePos) / step).toInt() + 2)
        ensureFinalFloatCapacity(estimated)

        var count = 0
        while (resamplePos < limit && count < finalFloatBuf.size) {
            val idx = resamplePos.toInt()
            val frac = (resamplePos - idx).toFloat()
            val s0 = resampleBuf[idx]
            val s1 = resampleBuf[min(idx + 1, resampleLen - 1)]
            finalFloatBuf[count++] = s0 + (s1 - s0) * frac
            resamplePos += step
        }
        finalFloatLen = count

        val consumed = resamplePos.toInt().coerceIn(0, resampleLen)
        if (consumed > 0) {
            val remaining = resampleLen - consumed
            if (remaining > 0) {
                System.arraycopy(resampleBuf, consumed, resampleBuf, 0, remaining)
            }
            resampleLen = remaining
            resamplePos -= consumed
        }
        if (flush) {
            resampleLen = 0
            resamplePos = 0.0
        }
    }

    private var pcmShortScratchToFloatBuf = FloatArray(0)

    private fun ensureFloatInScratch(needed: Int) {
        if (pcmShortScratchToFloatBuf.size < needed) {
            pcmShortScratchToFloatBuf = FloatArray(max(needed, pcmShortScratchToFloatBuf.size * 2))
        }
    }

    private fun ensureShortCapacity(needed: Int) {
        if (pcmShortScratch.size < needed) {
            pcmShortScratch = ShortArray(max(needed, pcmShortScratch.size * 2))
        }
    }

    private fun ensureInCapacity(needed: Int) {
        if (inBuf.size < needed) {
            val newSize = max(needed, inBuf.size * 2)
            inBuf = inBuf.copyOf(newSize)
        }
    }

    private fun ensureWsolaOutCapacity(needed: Int) {
        if (wsolaOutBuf.size < needed) {
            wsolaOutBuf = wsolaOutBuf.copyOf(max(needed, wsolaOutBuf.size * 2))
        }
    }

    private fun ensureResampleCapacity(needed: Int) {
        if (resampleBuf.size < needed) {
            resampleBuf = resampleBuf.copyOf(max(needed, resampleBuf.size * 2))
        }
    }

    private fun ensureFinalFloatCapacity(needed: Int) {
        if (finalFloatBuf.size < needed) {
            finalFloatBuf = finalFloatBuf.copyOf(max(needed, finalFloatBuf.size * 2))
        }
    }

    companion object {
        private const val EPSILON = 0.015f
        private val EMPTY_FLOAT = FloatArray(0)
        private val EMPTY_SHORT = ShortArray(0)

        /**
         * Przetwarza tablicę próbek PCM 16-bit mono [ShortArray] w jednym wywołaniu.
         */
        fun process(
            samples: ShortArray,
            sampleRate: Int,
            speed: Float = 1.0f,
            pitch: Float = 1.0f,
            volume: Float = 1.0f,
        ): ShortArray = SonicAudioProcessor(
            sampleRate = sampleRate,
            speed = speed,
            pitch = pitch,
            volume = volume,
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
        ): FloatArray {
            if (samples.isEmpty()) return EMPTY_FLOAT
            val processor = SonicAudioProcessor(
                sampleRate = sampleRate,
                speed = speed,
                pitch = pitch,
                volume = volume,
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
