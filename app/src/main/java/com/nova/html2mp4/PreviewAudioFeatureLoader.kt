package com.nova.html2mp4

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Decodes the selected local audio file to PCM on a worker thread and builds
 * the same 60 FPS Blackman/FFT feature frames used by offline export.
 *
 * Uses MediaExtractor/MediaCodec rather than Android's Visualizer API, so
 * preview does not need RECORD_AUDIO permission.
 */
internal class PreviewAudioFeatureLoader(context: Context) {
    private val appContext = context.applicationContext

    fun load(sourceUri: Uri, cancelled: () -> Boolean): List<EqFrame> {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        val analyser = AudioTrackProcessor.FrameAnalyser()
        val features = ArrayList<EqFrame>()
        var selectedTrack = -1
        var sourceRate = ExactTimeline.AUDIO_SAMPLE_RATE
        var sourceChannels = ExactTimeline.AUDIO_CHANNELS
        var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
        var inputEos = false
        var decoderEos = false
        var nextSampleFrame = 0L
        var decoderCursorUs = Long.MIN_VALUE
        val maxSamples = 3600L * ExactTimeline.AUDIO_SAMPLE_RATE
        val decoderInfo = MediaCodec.BufferInfo()

        fun checkCancelled() {
            if (cancelled() || Thread.currentThread().isInterrupted) {
                throw InterruptedException("Preview audio analysis cancelled.")
            }
        }

        fun appendReadyFrames() {
            features.addAll(analyser.drainFrames())
        }

        try {
            if (sourceUri.scheme == "file") {
                extractor.setDataSource(sourceUri.path ?: throw IllegalArgumentException("Musiqi faylının yolu tapılmadı."))
            } else {
                require(sourceUri.scheme == "content") {
                    "Dəstəklənməyən audio URI sxemi: " + sourceUri.scheme
                }
                extractor.setDataSource(appContext, sourceUri, null)
            }

            for (index in 0 until extractor.trackCount) {
                val trackFormat = extractor.getTrackFormat(index)
                if (trackFormat.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    selectedTrack = index
                    sourceRate = trackFormat.intOr(MediaFormat.KEY_SAMPLE_RATE, sourceRate).coerceAtLeast(1)
                    sourceChannels = trackFormat.intOr(MediaFormat.KEY_CHANNEL_COUNT, sourceChannels).coerceIn(1, 8)
                    break
                }
            }
            require(selectedTrack >= 0) { "Seçilən faylda audio axını tapılmadı." }
            extractor.selectTrack(selectedTrack)
            val format = extractor.getTrackFormat(selectedTrack)
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalArgumentException("Audio MIME tipi müəyyən edilmədi.")
            decoder = MediaCodec.createDecoderByType(mime)
            decoder!!.configure(format, null, null, 0)
            decoder!!.start()

            fun processPcm(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
                if (info.size <= 0) return
                val outputFormat = decoder!!.outputFormat
                sourceRate = outputFormat.intOr(MediaFormat.KEY_SAMPLE_RATE, sourceRate).coerceAtLeast(1)
                sourceChannels = outputFormat.intOr(MediaFormat.KEY_CHANNEL_COUNT, sourceChannels).coerceIn(1, 8)
                pcmEncoding = outputFormat.intOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                require(
                    pcmEncoding == AudioFormat.ENCODING_PCM_16BIT ||
                        pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT
                ) { "Audio decoder dəstəklənməyən PCM formatı qaytardı: $pcmEncoding" }

                val bytesPerSample = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                val bytesPerFrame = sourceChannels * bytesPerSample
                val framesInBuffer = info.size / bytesPerFrame
                if (framesInBuffer <= 0) return

                val bufferEndLimit = info.offset + info.size
                var startUs = info.presentationTimeUs
                if (decoderCursorUs != Long.MIN_VALUE && startUs <= decoderCursorUs) {
                    startUs = decoderCursorUs + max(1L, 1_000_000L / sourceRate)
                    Log.w("HTML2MP4", "Preview decoder PTS repeated or moved backwards; using decoded-frame cursor.")
                }
                val endUs = startUs.toDouble() +
                    framesInBuffer.toDouble() * 1_000_000.0 / sourceRate
                decoderCursorUs = endUs.toLong()
                buffer.order(ByteOrder.LITTLE_ENDIAN)

                fun channel(frame: Int, channelIndex: Int): Float {
                    val byteIndex = info.offset + frame * bytesPerFrame +
                        channelIndex.coerceIn(0, sourceChannels - 1) * bytesPerSample
                    if (byteIndex + bytesPerSample > bufferEndLimit) return 0f
                    return if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                        val value = buffer.getFloat(byteIndex)
                        if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
                    } else {
                        buffer.getShort(byteIndex).toFloat() / 32768f
                    }
                }

                fun stereo(frame: Int, right: Boolean): Float {
                    if (sourceChannels == 1) return channel(frame, 0)
                    if (sourceChannels == 2) return channel(frame, if (right) 1 else 0)
                    val front = channel(frame, if (right) 1 else 0)
                    val center = channel(frame, 2) * 0.70710678f
                    val surround = if (right) {
                        (if (sourceChannels > 5) channel(frame, 5) else 0f) +
                            (if (sourceChannels > 7) channel(frame, 7) else 0f)
                    } else {
                        (if (sourceChannels > 4) channel(frame, 4) else 0f) +
                            (if (sourceChannels > 6) channel(frame, 6) else 0f)
                    } * 0.70710678f
                    return ((front + center + surround) / 2.41421356f).coerceIn(-1f, 1f)
                }

                while (nextSampleFrame < maxSamples) {
                    checkCancelled()
                    val targetUs = nextSampleFrame.toDouble() * 1_000_000.0 /
                        ExactTimeline.AUDIO_SAMPLE_RATE
                    if (targetUs >= endUs) break
                    if (targetUs < startUs.toDouble()) {
                        analyser.accept(0f, active = false)
                    } else {
                        val sourcePosition = (targetUs - startUs.toDouble()) * sourceRate / 1_000_000.0
                        val i0 = floor(sourcePosition).toInt().coerceIn(0, framesInBuffer - 1)
                        val i1 = min(i0 + 1, framesInBuffer - 1)
                        val fraction = (sourcePosition - i0).toFloat().coerceIn(0f, 1f)
                        val left = stereo(i0, false) * (1f - fraction) + stereo(i1, false) * fraction
                        val right = stereo(i0, true) * (1f - fraction) + stereo(i1, true) * fraction
                        analyser.accept((left + right) * 0.5f, active = true)
                    }
                    nextSampleFrame++
                    if (nextSampleFrame % (ExactTimeline.AUDIO_SAMPLE_RATE / ExactTimeline.FPS) == 0L) {
                        appendReadyFrames()
                    }
                }
            }

            while (!decoderEos && nextSampleFrame < maxSamples) {
                checkCancelled()
                var didWork = false
                if (!inputEos) {
                    val inputIndex = decoder!!.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val input = decoder!!.getInputBuffer(inputIndex)
                            ?: throw IllegalStateException("Preview decoder input buffer əlçatan deyil.")
                        input.clear()
                        val size = extractor.readSampleData(input, 0)
                        if (size < 0) {
                            decoder!!.queueInputBuffer(
                                inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputEos = true
                        } else {
                            decoder!!.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                        didWork = true
                    }
                }

                while (true) {
                    val outputIndex = decoder!!.dequeueOutputBuffer(decoderInfo, 0)
                    when {
                        outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outputFormat = decoder!!.outputFormat
                            sourceRate = outputFormat.intOr(MediaFormat.KEY_SAMPLE_RATE, sourceRate).coerceAtLeast(1)
                            sourceChannels = outputFormat.intOr(MediaFormat.KEY_CHANNEL_COUNT, sourceChannels).coerceIn(1, 8)
                            pcmEncoding = outputFormat.intOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                            didWork = true
                        }
                        outputIndex >= 0 -> {
                            val output = decoder!!.getOutputBuffer(outputIndex)
                            if (output != null && decoderInfo.size > 0) processPcm(output, decoderInfo)
                            val eos = decoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            decoder!!.releaseOutputBuffer(outputIndex, false)
                            if (eos) decoderEos = true
                            didWork = true
                        }
                        else -> break
                    }
                }
                if (!didWork) Thread.sleep(2L)
            }

            appendReadyFrames()
            if (nextSampleFrame % (ExactTimeline.AUDIO_SAMPLE_RATE / ExactTimeline.FPS) != 0L) {
                features += analyser.finishFrame()
            }
            return features
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun MediaFormat.intOr(key: String, fallback: Int): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(fallback) else fallback
}
