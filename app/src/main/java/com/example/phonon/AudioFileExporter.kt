package com.example.phonon

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream

/**
 * Lekki eksporter strumieniowy PCM 16-bit mono -> `.m4a` (AAC-LC 96 kbps) wykorzystujący
 * wbudowany sprzętowy enkoder Androida [MediaCodec] oraz kontener MP4 z [MediaMuxer].
 */
object AudioFileExporter {
    const val AAC_MIME_TYPE = MediaFormat.MIMETYPE_AUDIO_AAC
    const val DEFAULT_AAC_BITRATE_BPS = 96_000
    const val MONO_CHANNEL_COUNT = 1
    const val EXPORT_MIME_TYPE = "audio/mp4"
    const val DEFAULT_EXPORT_FILE_NAME = "phonon-tts-audio.m4a"

    fun computePresentationTimeUs(sampleOffset: Long, sampleRate: Int): Long =
        (sampleOffset * 1_000_000L) / sampleRate.coerceAtLeast(1)

    fun alignedSliceLength(remainingBytes: Int, bufferCapacity: Int): Int {
        val evenCapacity = bufferCapacity and 1.inv()
        return minOf(remainingBytes, evenCapacity).coerceAtLeast(0)
    }

    fun createAacMediaFormat(
        sampleRate: Int,
        bitrateBps: Int = DEFAULT_AAC_BITRATE_BPS,
        channelCount: Int = MONO_CHANNEL_COUNT,
    ): MediaFormat = MediaFormat.createAudioFormat(AAC_MIME_TYPE, sampleRate, channelCount).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32 * 1024)
    }

    fun copyFileToStream(sourceFile: File, openOutputStream: () -> OutputStream) {
        openOutputStream().use { out ->
            BufferedInputStream(FileInputStream(sourceFile), 16384).use { input ->
                val buffer = ByteArray(16384)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                }
            }
            out.flush()
        }
    }

    class M4aStreamEncoder(
        outputFile: File,
        private val sampleRate: Int,
        bitrateBps: Int = DEFAULT_AAC_BITRATE_BPS,
        channelCount: Int = MONO_CHANNEL_COUNT,
    ) : AutoCloseable {
        private val codec: MediaCodec = MediaCodec.createEncoderByType(AAC_MIME_TYPE)
        private val muxer: MediaMuxer
        private val bufferInfo = MediaCodec.BufferInfo()

        private var trackIndex = -1
        private var muxerStarted = false
        private var totalSamplesFed = 0L
        private var eosQueued = false
        private var finished = false
        private var closed = false

        init {
            val format = createAacMediaFormat(sampleRate, bitrateBps, channelCount)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }

        fun writePcm16(pcmBytes: ByteArray, length: Int = pcmBytes.size) {
            if (closed || finished || length <= 0) return
            val evenTotal = length and 1.inv()
            var offset = 0
            while (offset < evenTotal) {
                drainOutput(endOfStream = false, timeoutUs = 0L)
                val inputIndex = codec.dequeueInputBuffer(10_000L)
                if (inputIndex >= 0) {
                    val inputBuffer = codec.getInputBuffer(inputIndex)
                        ?: throw IllegalStateException("Brak bufora wejściowego MediaCodec.")
                    inputBuffer.clear()
                    val sliceLen = alignedSliceLength(evenTotal - offset, inputBuffer.remaining())
                    if (sliceLen <= 0) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0L, 0)
                        drainOutput(endOfStream = false, timeoutUs = 5_000L)
                        continue
                    }
                    inputBuffer.put(pcmBytes, offset, sliceLen)
                    val ptsUs = computePresentationTimeUs(totalSamplesFed, sampleRate)
                    codec.queueInputBuffer(inputIndex, 0, sliceLen, ptsUs, 0)
                    totalSamplesFed += sliceLen / 2L
                    offset += sliceLen
                } else {
                    drainOutput(endOfStream = false, timeoutUs = 5_000L)
                }
            }
        }

        fun finish() {
            if (closed || finished) return
            finished = true

            if (totalSamplesFed == 0L) {
                // Zapisz 20 ms ciszy, aby kontener MP4 miał poprawną ścieżkę audio nawet dla pustej syntezy
                val minSilence = ByteArray(((sampleRate / 50).coerceAtLeast(1)) * 2)
                var offset = 0
                while (offset < minSilence.size) {
                    drainOutput(endOfStream = false, timeoutUs = 0L)
                    val idx = codec.dequeueInputBuffer(10_000L)
                    if (idx >= 0) {
                        val buf = codec.getInputBuffer(idx)!!
                        buf.clear()
                        val sliceLen = alignedSliceLength(minSilence.size - offset, buf.remaining())
                        buf.put(minSilence, offset, sliceLen)
                        val ptsUs = computePresentationTimeUs(totalSamplesFed, sampleRate)
                        codec.queueInputBuffer(idx, 0, sliceLen, ptsUs, 0)
                        totalSamplesFed += sliceLen / 2L
                        offset += sliceLen
                    }
                }
            }

            if (!eosQueued) {
                var attempts = 0
                while (!eosQueued && attempts < 100) {
                    val inputIndex = codec.dequeueInputBuffer(10_000L)
                    if (inputIndex >= 0) {
                        val ptsUs = computePresentationTimeUs(totalSamplesFed, sampleRate)
                        codec.queueInputBuffer(inputIndex, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        eosQueued = true
                    } else {
                        drainOutput(endOfStream = false, timeoutUs = 5_000L)
                        attempts++
                    }
                }
            }

            drainOutput(endOfStream = true, timeoutUs = 10_000L)
        }

        private fun drainOutput(endOfStream: Boolean, timeoutUs: Long) {
            var tryAgainCount = 0
            while (true) {
                val outputIndex = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
                when {
                    outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!endOfStream) break
                        tryAgainCount++
                        if (tryAgainCount >= 50) break
                    }

                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }

                    outputIndex >= 0 -> {
                        tryAgainCount = 0
                        val outBuffer = codec.getOutputBuffer(outputIndex)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            bufferInfo.size = 0
                        }
                        if (bufferInfo.size > 0 && muxerStarted && outBuffer != null) {
                            outBuffer.position(bufferInfo.offset)
                            outBuffer.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(trackIndex, outBuffer, bufferInfo)
                        }
                        val sawEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                        if (sawEos) break
                    }
                }
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) {
                runCatching { muxer.stop() }
            }
            runCatching { muxer.release() }
        }
    }
}
