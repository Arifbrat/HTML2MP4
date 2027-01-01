package com.nova.html2mp4

import android.content.Context
import java.io.File
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import android.os.SystemClock
import java.io.IOException
import kotlin.math.floor
import kotlin.math.max

/**
 * Decodes the selected local audio file to PCM on a worker thread and builds
 * the same 60 FPS Blackman/FFT feature frames used by offline export.
 *
 * Uses MediaExtractor/MediaCodec rather than Android's Visualizer API, so
 * preview does not request microphone access.
 */
internal const val MAX_PREVIEW_CLIP_START_SEC = 36_000.0
internal const val MAX_PREVIEW_DURATION_SEC = 600.0

internal fun previewAnalysisMaxSamples(): Long =
    MAX_PREVIEW_DURATION_SEC.toLong() * ExactTimeline.AUDIO_SAMPLE_RATE

internal fun shouldPadPreviewAfterDecoderEos(requestedDurationSec: Double): Boolean =
    requestedDurationSec.isFinite() && requestedDurationSec > 0.0

internal fun effectivePreviewAnalysisDurationSec(
    requestedDurationSec: Double,
    trackDurationSec: Double,
    clipStartSec: Double
): Double {
    val safeStart = clipStartSec.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
    val requested = if (requestedDurationSec.isFinite() && requestedDurationSec > 0.0) {
        requestedDurationSec
    } else if (trackDurationSec.isFinite() && trackDurationSec > 0.0) {
        (trackDurationSec - safeStart).coerceAtLeast(0.0)
    } else {
        0.0
    }
    return requested.coerceIn(0.0, MAX_PREVIEW_DURATION_SEC)
}

internal class PreviewAudioFeatureLoader(context: Context) {
    private val appContext = context.applicationContext

    fun load(
        sourceUri: Uri,
        cancelled: () -> Boolean,
        clipStartSec: Double = 0.0,
        durationSec: Double = MAX_PREVIEW_DURATION_SEC
    ): List<EqFrame> {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        val analyser = AudioTrackProcessor.FrameAnalyser()
        val features = ArrayList<EqFrame>()
        var selectedTrack = -1
        var sourceRate = ExactTimeline.AUDIO_SAMPLE_RATE
        var sourceChannels = ExactTimeline.AUDIO_CHANNELS
        var inputEos = false
        var decoderEos = false
        var nextSampleFrame = 0L
        val clipStartUs = (clipStartSec.takeIf { it.isFinite() }?.coerceIn(0.0, MAX_PREVIEW_CLIP_START_SEC) ?: 0.0)
            .times(1_000_000.0).toLong()
        val analysisDurationSec = durationSec.takeIf { it.isFinite() && it > 0.0 }
            ?.coerceAtMost(MAX_PREVIEW_DURATION_SEC) ?: 0.0
        val maxSamples = if (analysisDurationSec > 0.0) {
            (analysisDurationSec * ExactTimeline.AUDIO_SAMPLE_RATE).toLong()
                .coerceIn(1L, previewAnalysisMaxSamples())
        } else previewAnalysisMaxSamples()
        val decoderInfo = MediaCodec.BufferInfo()
        val decodeGuard = PcmDecodeTimeoutGuard(totalTimeoutMs = 180_000L, inactivityTimeoutMs = 60_000L)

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
                extractor.setDataSource(resolveSelectedMediaFile(appContext, sourceUri).absolutePath)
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
            val pcmStream = PcmDecoderStream(sourceRate, sourceChannels)
            val format = extractor.getTrackFormat(selectedTrack)
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalArgumentException("Audio MIME tipi müəyyən edilmədi.")
            val decodePolicy = resolveAudioDecodePolicy(analysisDurationSec, mime)
            if (clipStartUs > 0L && !decodePolicy.skipInitialSeek) {
                extractor.seekTo(max(0L, clipStartUs - 500_000L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                if (shouldRewindAudioSeek(clipStartUs, extractor.sampleTime)) {
                    Log.w("HTML2MP4", "Preview audio seek skipped the requested clip start; decoding from zero.")
                    extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                }
            } else if (clipStartUs > 0L) {
                Log.i("HTML2MP4", "Preview MP3 clip starts after zero: decoding from source start for VBR timestamp accuracy.")
            }
            decoder = MediaCodec.createDecoderByType(mime)
            decoder!!.configure(format, null, null, 0)
            decoder!!.start()

            fun processPcm(buffer: java.nio.ByteBuffer, info: MediaCodec.BufferInfo) {
                if (info.size <= 0) return
                val decoded = pcmStream.decode(buffer, info, decoder!!.outputFormat) ?: return
                val startUs = decoded.startUs
                val endUs = decoded.endUs
                if (shouldSkipPcmBufferBeforeClip(endUs, clipStartUs)) {
                    decoded.captureHistory()
                    return
                }

                while (nextSampleFrame < maxSamples) {
                    checkCancelled()
                    val targetUs = clipStartUs.toDouble() + nextSampleFrame.toDouble() *
                        1_000_000.0 / ExactTimeline.AUDIO_SAMPLE_RATE
                    if (targetUs >= endUs) break
                    if (targetUs < startUs) {
                        analyser.accept(0f, active = isPcmSampleActive(timestampGap = true, silentTail = false))
                    } else {
                        val sourcePosition = (targetUs - startUs) * decoded.sampleRate / 1_000_000.0
                        val left = decoded.resample(sourcePosition, right = false)
                        val right = decoded.resample(sourcePosition, right = true)
                        analyser.accept((left + right) * 0.5f, active = isPcmSampleActive(timestampGap = false, silentTail = false))
                    }
                    nextSampleFrame++
                    if (nextSampleFrame % (ExactTimeline.AUDIO_SAMPLE_RATE / ExactTimeline.FPS) == 0L) {
                        appendReadyFrames()
                    }
                }
                decoded.captureHistory()
            }

            while (!decoderEos && nextSampleFrame < maxSamples) {
                checkCancelled()
                decodeGuard.failureMessage()?.let { throw IOException(it) }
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
                            decoder!!.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                            extractor.advance()
                        }
                        decodeGuard.markProgress()
                        didWork = true
                    }
                }

                while (true) {
                    val outputIndex = decoder!!.dequeueOutputBuffer(decoderInfo, 0)
                    when {
                        outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            // PcmDecoderStream reads the latest decoder output format per buffer.
                            decodeGuard.markProgress()
                            didWork = true
                        }
                        outputIndex >= 0 -> {
                            val output = decoder!!.getOutputBuffer(outputIndex)
                            if (output != null && decoderInfo.size > 0) processPcm(output, decoderInfo)
                            val eos = decoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            decoder!!.releaseOutputBuffer(outputIndex, false)
                            if (eos) decoderEos = true
                            decodeGuard.markProgress()
                            didWork = true
                        }
                        else -> break
                    }
                }
                if (!didWork) Thread.sleep(2L)
            }

            // Match export's silent-tail behaviour: continue EQ analysis with zero
            // PCM until the full requested preview duration has been represented.
            if (shouldPadPreviewAfterDecoderEos(analysisDurationSec)) {
                while (nextSampleFrame < maxSamples) {
                    checkCancelled()
                    analyser.accept(0f, active = false)
                    nextSampleFrame++
                    if (nextSampleFrame % (ExactTimeline.AUDIO_SAMPLE_RATE / ExactTimeline.FPS) == 0L) {
                        appendReadyFrames()
                    }
                }
            }
            appendReadyFrames()
            if (nextSampleFrame >= previewAnalysisMaxSamples()) {
                Log.i("HTML2MP4", "Preview EQ analysis reached its 10-minute sample ceiling to keep memory bounded.")
            }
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
