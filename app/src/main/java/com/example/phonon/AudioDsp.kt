package com.example.phonon

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Strumieniowy procesor audio PCM realizujący niezależną regulację tempa mowy (`speechRate`)
 * metodą WSOLA oraz wysokości głosu (`pitch`) poprzez resampling liniowy i kompensację czasu.
 */
class AudioDsp(
    speechRatePercent: Int,
    pitchPercent: Int,
) {
    private val rateFactor = (speechRatePercent / 100f).coerceIn(0.25f, 4.0f)
    private val pitchFactor = (pitchPercent / 100f).coerceIn(0.25f, 4.0f)
    private val bypass = abs(rateFactor - 1f) < 0.02f && abs(pitchFactor - 1f) < 0.02f

    // Aby uzyskać docelową wysokość pitchFactor i docelowe tempo rateFactor,
    // WSOLA przyspiesza strumień o (rateFactor * pitchFactor), a następnie resampler
    // dzieli długość przez pitchFactor, co daje wypadkowe tempo rateFactor.
    private val wsolaSpeed = rateFactor * pitchFactor

    private val winSize = 1024
    private val halfWin = winSize / 2
    private val seekRadius = 256
    private val hann = FloatArray(winSize) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (winSize - 1)))).toFloat()
    }

    private var inBuf = FloatArray(0)
    private var inPos = 0.0
    private var firstFrame = true
    private val overlapTail = FloatArray(halfWin)

    // Stan resamplingu liniowego
    private var resampleBuf = FloatArray(0)
    private var resamplePos = 0.0

    fun process(chunk: FloatArray): FloatArray {
        if (chunk.isEmpty()) return FloatArray(0)
        if (bypass) return chunk

        val stretched = processWsola(chunk, flush = false)
        return resample(stretched, flush = false)
    }

    fun flush(): FloatArray {
        if (bypass) return FloatArray(0)
        val stretched = processWsola(FloatArray(0), flush = true)
        return resample(stretched, flush = true)
    }

    private fun processWsola(newSamples: FloatArray, flush: Boolean): FloatArray {
        if (newSamples.isNotEmpty()) {
            val combined = FloatArray(inBuf.size + newSamples.size)
            System.arraycopy(inBuf, 0, combined, 0, inBuf.size)
            System.arraycopy(newSamples, 0, combined, inBuf.size, newSamples.size)
            inBuf = combined
        }

        if (abs(wsolaSpeed - 1f) < 0.02f) {
            val out = inBuf
            inBuf = FloatArray(0)
            return out
        }

        val outChunks = ArrayList<FloatArray>()
        val hopIn = halfWin * wsolaSpeed.toDouble()
        val neededTail = winSize + seekRadius

        while (true) {
            val nominal = inPos.roundToInt()
            val available = inBuf.size - nominal
            if (!flush && available < neededTail) break
            if (flush && nominal >= inBuf.size) break

            val frame = FloatArray(winSize)
            val bestStart = if (firstFrame) {
                nominal.coerceIn(0, max(0, inBuf.size - 1))
            } else {
                findBestOffset(nominal)
            }

            val copyLen = min(winSize, max(0, inBuf.size - bestStart))
            for (i in 0 until copyLen) {
                frame[i] = inBuf[bestStart + i] * hann[i]
            }

            val outFrame = FloatArray(halfWin)
            if (firstFrame) {
                // Pierwsza połówka bez crossfade na początku
                for (i in 0 until min(halfWin, copyLen)) {
                    outFrame[i] = inBuf[bestStart + i]
                }
                firstFrame = false
            } else {
                for (i in 0 until halfWin) {
                    outFrame[i] = overlapTail[i] + frame[i]
                }
            }
            for (i in 0 until halfWin) {
                overlapTail[i] = frame[halfWin + i]
            }

            outChunks.add(outFrame)
            inPos += hopIn
            if (flush && inPos >= inBuf.size) {
                break
            }
        }

        // Odetnij zużyty prefiks bufora wejściowego
        val consume = max(0, (inPos.toInt() - seekRadius - halfWin))
        if (consume > 0 && consume <= inBuf.size) {
            inBuf = inBuf.copyOfRange(consume, inBuf.size)
            inPos -= consume
        } else if (flush) {
            inBuf = FloatArray(0)
            inPos = 0.0
        }

        if (flush && !firstFrame) {
            outChunks.add(overlapTail.copyOf())
        }

        val total = outChunks.sumOf { it.size }
        val result = FloatArray(total)
        var offset = 0
        for (c in outChunks) {
            System.arraycopy(c, 0, result, offset, c.size)
            offset += c.size
        }
        return result
    }

    private fun findBestOffset(nominal: Int): Int {
        val searchStart = max(0, nominal - seekRadius)
        val searchEnd = min(inBuf.size - winSize, nominal + seekRadius)
        if (searchEnd <= searchStart) {
            return nominal.coerceIn(0, max(0, inBuf.size - 1))
        }
        var bestIdx = nominal.coerceIn(searchStart, searchEnd)
        var bestCorr = Float.NEGATIVE_INFINITY
        // Krok 4 próbek przyspiesza korelację 4x bez zauważalnej utraty jakości
        for (cand in searchStart..searchEnd step 2) {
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
            val score = corr / kotlin.math.sqrt(energy)
            if (score > bestCorr) {
                bestCorr = score
                bestIdx = cand
            }
        }
        return bestIdx
    }

    private fun resample(samples: FloatArray, flush: Boolean): FloatArray {
        if (abs(pitchFactor - 1f) < 0.02f) {
            return samples
        }
        if (samples.isNotEmpty()) {
            val combined = FloatArray(resampleBuf.size + samples.size)
            System.arraycopy(resampleBuf, 0, combined, 0, resampleBuf.size)
            System.arraycopy(samples, 0, combined, resampleBuf.size, samples.size)
            resampleBuf = combined
        }

        if (resampleBuf.size < 2) {
            if (!flush) return FloatArray(0)
            val out = resampleBuf
            resampleBuf = FloatArray(0)
            return out
        }

        val step = pitchFactor.toDouble()
        val limit = if (flush) resampleBuf.size - 1.0 else resampleBuf.size - 2.0
        val estimated = max(0, ((limit - resamplePos) / step).toInt() + 2)
        val out = FloatArray(estimated)
        var count = 0
        while (resamplePos < limit && count < out.size) {
            val idx = resamplePos.toInt()
            val frac = (resamplePos - idx).toFloat()
            val s0 = resampleBuf[idx]
            val s1 = resampleBuf[min(idx + 1, resampleBuf.size - 1)]
            out[count++] = s0 + (s1 - s0) * frac
            resamplePos += step
        }

        val consumed = resamplePos.toInt().coerceIn(0, resampleBuf.size)
        if (consumed > 0) {
            resampleBuf = resampleBuf.copyOfRange(consumed, resampleBuf.size)
            resamplePos -= consumed
        }
        if (flush) {
            resampleBuf = FloatArray(0)
            resamplePos = 0.0
        }
        return if (count == out.size) out else out.copyOf(count)
    }

    companion object {
        fun floatToPcm16(pcm: FloatArray): ByteArray {
            val out = ByteArray(pcm.size * 2)
            for (i in pcm.indices) {
                val s = (pcm[i].coerceIn(-1f, 1f) * 32767f).roundToInt()
                out[2 * i] = s.toByte()
                out[2 * i + 1] = (s shr 8).toByte()
            }
            return out
        }
    }
}
