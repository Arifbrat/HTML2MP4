package com.nova.html2mp4

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.sin

data class EqFrame(
    val bars: FloatArray,
    val bassEnergy: Float
)

data class AudioEncodeResult(
    val frameFeatures: List<EqFrame>,
    val sampleFrames: Long,
    val encoderName: String,
    val sourceDecodedDurationSec: Double
)

internal class PcmSampleHistory {
    private val samples = Array(2) { FloatArray(8) }

    fun samplesForChannel(channel: Int): FloatArray = samples[channel.coerceIn(0, 1)]

    fun capture(frameCount: Int, sample: (Int, Int) -> Float) {
        if (frameCount <= 0) return
        for (channel in 0..1) {
            if (frameCount >= 8) {
                val first = frameCount - 8
                for (index in 0 until 8) samples[channel][index] = sample(first + index, channel)
            } else {
                val retained = 8 - frameCount
                System.arraycopy(samples[channel], frameCount, samples[channel], 0, retained)
                for (index in 0 until frameCount) {
                    samples[channel][retained + index] = sample(index, channel)
                }
            }
        }
    }
}

internal object AudioPcmMath {
    fun adjustBufferStartUs(ptsUs: Long, expectedFrameUs: Double, sampleRate: Int): Double {
        val pts = ptsUs.toDouble()
        if (!expectedFrameUs.isFinite()) return pts
        val halfFrameUs = 500_000.0 / sampleRate.coerceAtLeast(1)
        return if (pts < expectedFrameUs - halfFrameUs) expectedFrameUs else pts
    }

    fun advanceCursorUs(previousEndUs: Double, currentEndUs: Double): Double =
        if (previousEndUs.isFinite()) max(previousEndUs, currentEndUs) else currentEndUs

    fun foldDownDivisor(channelCount: Int, right: Boolean): Float {
        if (channelCount <= 2) return 1f
        val surround = 0.70710678f
        return when (channelCount.coerceIn(3, 8)) {
            3, 4 -> 1f + surround
            5, 6 -> 1f + surround * 2f
            7 -> 1f + surround * 2f + 0.5f
            else -> 1f + surround * 3f
        }
    }

    fun foldDownStereo(
        channelCount: Int,
        right: Boolean,
        sample: (Int) -> Float
    ): Float {
        val channels = channelCount.coerceIn(1, 8)
        if (channels == 1) return sample(0)
        if (channels == 2) return sample(if (right) 1 else 0)
        val centerWeight = 0.70710678f
        val surroundWeight = 0.70710678f
        val front = sample(if (right) 1 else 0)
        val extra = when (channels) {
            3 -> sample(2) * centerWeight
            4 -> sample(if (right) 3 else 2) * surroundWeight
            5 -> sample(2) * centerWeight + sample(if (right) 4 else 3) * surroundWeight
            6 -> sample(2) * centerWeight + sample(if (right) 5 else 4) * surroundWeight
            7 -> sample(2) * centerWeight + sample(4) * 0.5f +
                sample(if (right) 6 else 5) * surroundWeight
            else -> sample(2) * centerWeight +
                sample(if (right) 5 else 4) * surroundWeight +
                sample(if (right) 7 else 6) * surroundWeight
        }
        return (front + extra) / foldDownDivisor(channels, right)
    }

    fun cubicHermite(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val a = -0.5f * p0 + 1.5f * p1 - 1.5f * p2 + 0.5f * p3
        val b = p0 - 2.5f * p1 + 2f * p2 - 0.5f * p3
        val c = -0.5f * p0 + 0.5f * p2
        return ((a * t + b) * t + c) * t + p1
    }

    fun resample(
        position: Double,
        frameCount: Int,
        sourceRate: Int,
        historySamples: FloatArray? = null,
        sampleAt: (Int) -> Float
    ): Float {
        if (frameCount <= 0 || !position.isFinite()) return 0f
        fun read(index: Int): Float {
            if (index < 0) {
                val previous = historySamples ?: return sampleAt(0)
                return previous[(8 + index).coerceIn(0, 7)]
            }
            return sampleAt(index.coerceAtMost(frameCount - 1))
        }
        fun cubicAt(at: Double): Float {
            val index = floor(at).toInt()
            val fraction = (at - index).toFloat().coerceIn(0f, 1f)
            return cubicHermite(read(index - 1), read(index), read(index + 1), read(index + 2), fraction)
        }
        if (sourceRate <= ExactTimeline.AUDIO_SAMPLE_RATE) return cubicAt(position)

        // 16-tap Blackman-windowed sinc suppresses aliases when converting 96/192 kHz to 48 kHz.
        val cutoff = (
            ExactTimeline.AUDIO_SAMPLE_RATE.toDouble() * 0.5 / sourceRate * 0.94
        ).coerceIn(0.005, 0.49)
        val center = floor(position).toInt()
        var weighted = 0.0
        var weightSum = 0.0
        for (tap in -7..8) {
            val sourceIndex = center + tap
            val distance = position - sourceIndex
            val windowPosition = distance / 8.0
            if (kotlin.math.abs(windowPosition) > 1.0) continue
            val x = 2.0 * cutoff * distance
            val sinc = if (kotlin.math.abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)
            val window = 0.42 + 0.5 * cos(PI * windowPosition) +
                0.08 * cos(2.0 * PI * windowPosition)
            val weight = 2.0 * cutoff * sinc * window
            weighted += read(sourceIndex) * weight
            weightSum += weight
        }
        return if (kotlin.math.abs(weightSum) > 1e-9) {
            (weighted / weightSum).toFloat()
        } else {
            cubicAt(position)
        }
    }
}

/**
 * Decodes one selected audio stream, converts it to 48 kHz stereo PCM16, applies
 * clip slicing and the timeline gain envelope, and streams it into an AAC-LC
 * encoder. PCM is streamed in bounded chunks and analysed using Web Audio
 * AnalyserNode-equivalent Blackman window FFT scaling.
 */
private const val AUDIO_SOURCE_EOS_TIMEOUT_MS = 180_000L

internal fun shouldSeekAudioClipStart(clipStartUs: Long): Boolean = clipStartUs > 0L

class AudioTrackProcessor(
    private val context: Context,
    private val timeline: ExactTimeline,
    private val cancelled: () -> Boolean,
    private val onProgress: (Long, Long) -> Unit = { _, _ -> }
) {
    fun encodeToAac(sourceUri: Uri, output: File): AudioEncodeResult {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var audioTrackIndex = -1
        val features = ArrayList<EqFrame>(timeline.totalFrames)
        var samplesQueued = 0L
        var nextOutputSampleFrame = 0L
        var decoderEos = false
        var inputEos = false
        var encoderEos = false
        var sourceRate = ExactTimeline.AUDIO_SAMPLE_RATE
        var sourceChannels = ExactTimeline.AUDIO_CHANNELS
        var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
        var selectedTrack = -1
        val analyser = FrameAnalyser()
        val pcmHistory = PcmSampleHistory()
        val chunkPcm = ShortArray(PCM_CHUNK_FRAMES * ExactTimeline.AUDIO_CHANNELS)

        try {
            if (sourceUri.scheme == "file") {
                val selectedRoot = File(context.filesDir, "selected-media")
                val selectedFile = File(sourceUri.path ?: throw IllegalArgumentException("Musiqi faylının yolu tapılmadı."))
                require(isCanonicalFileWithinRoot(selectedFile, selectedRoot)) {
                    "file:// audio URI-si yalnız tətbiqin selected-media qovluğundakı mövcud fayla aid ola bilər."
                }
                extractor.setDataSource(selectedFile.absolutePath)
            } else {
                extractor.setDataSource(context, sourceUri, null)
            }
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    selectedTrack = i
                    sourceRate = format.intOr(MediaFormat.KEY_SAMPLE_RATE, ExactTimeline.AUDIO_SAMPLE_RATE)
                    sourceChannels = format.intOr(MediaFormat.KEY_CHANNEL_COUNT, ExactTimeline.AUDIO_CHANNELS).coerceIn(1, 8)
                    break
                }
            }
            require(selectedTrack >= 0) { "Seçilən faylda audio axını tapılmadı." }
            extractor.selectTrack(selectedTrack)
            val sourceFormat = extractor.getTrackFormat(selectedTrack)
            val mime = sourceFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalArgumentException("Audio MIME tipi müəyyən edilmədi.")
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(sourceFormat, null, null, 0)
            decoder.start()

            val encoderFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                ExactTimeline.AUDIO_SAMPLE_RATE,
                ExactTimeline.AUDIO_CHANNELS
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32 * 1024)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val decoderInfo = MediaCodec.BufferInfo()
            val encoderInfo = MediaCodec.BufferInfo()
            val decodeEntireSourceForDuration = timeline.config.clipDurationSec <= 0.0
            val decoderEosDeadline = SystemClock.elapsedRealtime() + AUDIO_SOURCE_EOS_TIMEOUT_MS
            var lastEncodedAudioPts = -1L
            var primingOffsetUs = 0L
            var primingOffsetSet = false
            var decoderCursorUs = Double.NaN
            var sourceDecodedEndUs = 0.0
            val clipStartUs = (timeline.safeClipStartSec * 1_000_000.0).toLong()
            if (shouldSeekAudioClipStart(clipStartUs)) {
                try {
                    extractor.seekTo(
                        max(0L, clipStartUs - 500_000L),
                        MediaExtractor.SEEK_TO_PREVIOUS_SYNC
                    )
                    if (extractor.sampleTime > clipStartUs) {
                        Log.w(
                            "HTML2MP4",
                            "Audio seek landed after clip start; decoding from the beginning to protect VBR timing."
                        )
                        extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    }
                } catch (seekError: RuntimeException) {
                    Log.w(
                        "HTML2MP4",
                        "Audio seek to clip start failed; retrying from the beginning to preserve clip timing.",
                        seekError
                    )
                    try {
                        extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    } catch (rewindError: RuntimeException) {
                        seekError.addSuppressed(rewindError)
                        throw IOException(
                            "Audio source could not be rewound safely for the selected clip.",
                            seekError
                        )
                    }
                }
            }

            fun drainEncoder(endOfStream: Boolean) {
                val codec = encoder ?: return
                var idlePasses = 0
                while (true) {
                    if (cancelled()) throw CancellationException("İxrac ləğv edildi.")
                    val index = codec.dequeueOutputBuffer(encoderInfo, if (endOfStream) 10_000 else 0)
                    when {
                        index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream || ++idlePasses > 8) return
                        }
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            check(!muxerStarted) { "AAC encoder format changed more than once." }
                            val outputFormat = codec.outputFormat
                            val encoderDelayFrames = if (
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                                outputFormat.containsKey(MediaFormat.KEY_ENCODER_DELAY)
                            ) outputFormat.getInteger(MediaFormat.KEY_ENCODER_DELAY) else null
                            val encoderPaddingFrames = if (
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                                outputFormat.containsKey(MediaFormat.KEY_ENCODER_PADDING)
                            ) outputFormat.getInteger(MediaFormat.KEY_ENCODER_PADDING) else null
                            Log.i(
                                "HTML2MP4",
                                "AAC encoder priming metadata: delay=" + (encoderDelayFrames ?: "not reported") +
                                    " frames, padding=" + (encoderPaddingFrames ?: "not reported") +
                                    " frames; muxer receives the original output format."
                            )
                            // Preserve codec-specific delay/padding metadata; do not assume a fixed 1024-frame priming value.
                            audioTrackIndex = muxer!!.addTrack(outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        index >= 0 -> {
                            val encoded = codec.getOutputBuffer(index)
                            val isConfig = encoderInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                            if (encoded != null && encoderInfo.size > 0 && !isConfig) {
                                check(muxerStarted && audioTrackIndex >= 0) { "AAC muxer track is not ready." }
                                encoded.position(encoderInfo.offset)
                                encoded.limit(encoderInfo.offset + encoderInfo.size)
                                if (!primingOffsetSet) {
                                    primingOffsetUs = if (encoderInfo.presentationTimeUs < 0L) {
                                        -encoderInfo.presentationTimeUs
                                    } else 0L
                                    primingOffsetSet = true
                                }
                                val adjustedPts = encoderInfo.presentationTimeUs + primingOffsetUs
                                val pts = if (adjustedPts <= lastEncodedAudioPts) {
                                    lastEncodedAudioPts + 1L
                                } else adjustedPts.coerceAtLeast(0L)
                                lastEncodedAudioPts = pts
                                val info = MediaCodec.BufferInfo().apply {
                                    set(0, encoderInfo.size, pts, encoderInfo.flags)
                                }
                                muxer!!.writeSampleData(audioTrackIndex, encoded, info)
                            }
                            val eos = encoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            codec.releaseOutputBuffer(index, false)
                            if (eos) {
                                encoderEos = true
                                return
                            }
                        }
                        else -> return
                    }
                }
            }

            fun queuePcm(pcm: ShortArray, count: Int) {
                var sampleOffset = 0
                while (sampleOffset < count) {
                    if (cancelled()) throw CancellationException("İxrac ləğv edildi.")
                    val codec = encoder!!
                    val inputDeadline = SystemClock.elapsedRealtime() + 30_000L
                    var inputIndex = -1
                    while (inputIndex < 0) {
                        if (cancelled()) throw CancellationException("İxrac ləğv edildi.")
                        inputIndex = codec.dequeueInputBuffer(10_000)
                        if (inputIndex < 0) {
                            if (SystemClock.elapsedRealtime() >= inputDeadline) {
                                throw IOException("AAC encoder 30 saniyə ərzində giriş buffer-i vermədi.")
                            }
                            drainEncoder(false)
                        }
                    }
                    val input = codec.getInputBuffer(inputIndex)
                        ?: throw IllegalStateException("AAC encoder input buffer əlçatan deyil.")
                    input.clear()
                    val capacitySamples = (input.remaining() / 2) and -2
                    val remainingSamples = count - sampleOffset
                    val requestedSamples = min(capacitySamples, remainingSamples)
                    val copySamples = if (requestedSamples < remainingSamples) requestedSamples and -2 else requestedSamples
                    val byteCount = copySamples * 2
                    input.order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until copySamples) input.putShort(pcm[sampleOffset + i])
                    val frames = copySamples / ExactTimeline.AUDIO_CHANNELS
                    val pts = samplesQueued * 1_000_000L / ExactTimeline.AUDIO_SAMPLE_RATE
                    codec.queueInputBuffer(inputIndex, 0, byteCount, pts, 0)
                    samplesQueued += frames
                    sampleOffset += copySamples
                    drainEncoder(false)
                }
            }

            fun processDecodedBuffer(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
                if (cancelled()) throw CancellationException("İxrac ləğv edildi.")
                if (info.size <= 0) return
                val fmt = decoder!!.outputFormat
                sourceRate = fmt.intOr(MediaFormat.KEY_SAMPLE_RATE, sourceRate).coerceAtLeast(1)
                sourceChannels = fmt.intOr(MediaFormat.KEY_CHANNEL_COUNT, sourceChannels).coerceIn(1, 8)
                pcmEncoding = fmt.intOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                require(pcmEncoding == AudioFormat.ENCODING_PCM_16BIT || pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                    "Audio decoder dəstəklənməyən PCM formatı qaytardı: $pcmEncoding"
                }
                val bytesPerSample = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                val bytesPerFrame = sourceChannels * bytesPerSample
                val framesInBuffer = info.size / bytesPerFrame
                if (framesInBuffer <= 0) return

                val bufferEndLimit = info.offset + info.size
                val bufferStartUs = AudioPcmMath.adjustBufferStartUs(
                    info.presentationTimeUs, decoderCursorUs, sourceRate
                )
                val bufferEndUs = bufferStartUs + framesInBuffer.toDouble() * 1_000_000.0 / sourceRate
                if (decoderCursorUs.isFinite() && bufferStartUs == decoderCursorUs &&
                    info.presentationTimeUs.toDouble() < decoderCursorUs - 500_000.0 / sourceRate
                ) {
                    Log.w("HTML2MP4", "Audio decoder PTS overlaps the expected cursor by more than half a source frame; clamped without adding a frame.")
                }
                decoderCursorUs = AudioPcmMath.advanceCursorUs(decoderCursorUs, bufferEndUs)
                sourceDecodedEndUs = max(sourceDecodedEndUs, bufferEndUs)

                buffer.order(ByteOrder.LITTLE_ENDIAN)
                var written = 0

                fun readChannel(frame: Int, channel: Int): Float {
                    val base = info.offset + frame * bytesPerFrame
                    val byteIndex = base + channel.coerceIn(0, sourceChannels - 1) * bytesPerSample
                    if (byteIndex + bytesPerSample > bufferEndLimit) return 0f
                    return if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                        val value = buffer.getFloat(byteIndex)
                        if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
                    } else {
                        buffer.getShort(byteIndex).toFloat() / 32768f
                    }
                }

                fun readStereo(frame: Int, right: Boolean): Float =
                    AudioPcmMath.foldDownStereo(sourceChannels, right) { channel ->
                        readChannel(frame, channel)
                    }

                if (shouldSkipPcmBufferBeforeClip(bufferEndUs, clipStartUs)) {
                    pcmHistory.capture(framesInBuffer) { frame, channel ->
                        readStereo(frame, channel == 1)
                    }
                    return
                }

                fun flushChunk() {
                    if (written > 0) {
                        queuePcm(chunkPcm, written)
                        features.addAll(analyser.drainFrames())
                        onProgress(samplesQueued, timeline.totalAudioSamples)
                        written = 0
                    }
                }

                // Use absolute output sample timestamps so fractional resampling phase
                // carries cleanly across decoder buffers without rounding drift.
                while (nextOutputSampleFrame < timeline.totalAudioSamples) {
                    val sequenceTimeUs = nextOutputSampleFrame.toDouble() * 1_000_000.0 / ExactTimeline.AUDIO_SAMPLE_RATE
                    val sourceTimeUs = clipStartUs.toDouble() + sequenceTimeUs
                    if (sourceTimeUs >= bufferEndUs) break

                    if (sourceTimeUs < bufferStartUs.toDouble()) {
                        // Timestamp gaps are digital silence and are not active audio.
                        chunkPcm[written++] = 0
                        chunkPcm[written++] = 0
                        analyser.accept(
                            0f,
                            active = isPcmSampleActive(timestampGap = true, silentTail = false)
                        )
                    } else {
                        val sourcePosition = (sourceTimeUs - bufferStartUs) * sourceRate / 1_000_000.0
                        val sequenceTime = nextOutputSampleFrame.toDouble() / ExactTimeline.AUDIO_SAMPLE_RATE
                        val gain = timeline.audioGainAt(sequenceTime)
                        var mono = 0f
                        for (channel in 0..1) {
                            val raw = AudioPcmMath.resample(
                                sourcePosition, framesInBuffer, sourceRate,
                                pcmHistory.samplesForChannel(channel)
                            ) { frame -> readStereo(frame, channel == 1) }.coerceIn(-1f, 1f)
                            mono += raw
                            val value = (raw * gain).coerceIn(-1f, 1f)
                            chunkPcm[written++] = (value * 32767f).roundToInt().toShort()
                        }
                        analyser.accept(mono * 0.5f, active = isPcmSampleActive(timestampGap = false, silentTail = timeline.isSilentTail(sequenceTime)))
                    }
                    nextOutputSampleFrame++
                    if (written >= chunkPcm.size) flushChunk()
                }
                flushChunk()
                pcmHistory.capture(framesInBuffer) { frame, channel ->
                    readStereo(frame, channel == 1)
                }
            }

            val inputBufferTimeoutUs = 10_000L
            while (!decoderEos) {
                if (cancelled()) throw CancellationException("İxrac ləğv edildi.")
                if (decodeEntireSourceForDuration &&
                    SystemClock.elapsedRealtime() >= decoderEosDeadline
                ) {
                    throw IOException("Audio decoder EOS-a 180 saniyə ərzində çatmadı; VBR müddəti etibarlı ölçülmədi.")
                }
                var didWork = false
                val inputIndex = if (!inputEos) {
                    decoder!!.dequeueInputBuffer(inputBufferTimeoutUs)
                } else MediaCodec.INFO_TRY_AGAIN_LATER
                if (inputIndex >= 0) {
                    val input = decoder.getInputBuffer(inputIndex)
                        ?: throw IllegalStateException("Audio decoder input buffer əlçatan deyil.")
                    input.clear()
                    val size = extractor.readSampleData(input, 0)
                    if (size < 0) {
                        inputEos = true
                        decoder.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    } else {
                        decoder.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                        extractor.advance()
                    }
                    didWork = true
                }

                while (true) {
                    val outputIndex = decoder.dequeueOutputBuffer(decoderInfo, 0)
                    when {
                        outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFormat = decoder.outputFormat
                            sourceRate = outFormat.intOr(MediaFormat.KEY_SAMPLE_RATE, sourceRate)
                            sourceChannels = outFormat.intOr(MediaFormat.KEY_CHANNEL_COUNT, sourceChannels)
                            pcmEncoding = outFormat.intOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                            didWork = true
                        }
                        outputIndex >= 0 -> {
                            val out = decoder.getOutputBuffer(outputIndex)
                            if (out != null && decoderInfo.size > 0) processDecodedBuffer(out, decoderInfo)
                            val eos = decoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            decoder.releaseOutputBuffer(outputIndex, false)
                            if (eos) decoderEos = true
                            didWork = true
                        }
                        else -> break
                    }
                }
                drainEncoder(false)
                if (!didWork) Thread.sleep(2)
                // When duration is explicitly user-selected, stop once its PCM is ready.
                // Otherwise keep decoding through EOS so the actual VBR track tail is measured.
                if (!decodeEntireSourceForDuration && samplesQueued >= timeline.totalAudioSamples) {
                    decoderEos = true
                }
            }

            // When the clip outlasts the audio file, keep timeline duration stable with digital silence.
            while (samplesQueued < timeline.totalAudioSamples) {
                if (cancelled()) throw CancellationException("İxrac ləğv edildi.")
                val countFrames = min(PCM_CHUNK_FRAMES.toLong(), timeline.totalAudioSamples - samplesQueued).toInt()
                val sampleCount = countFrames * ExactTimeline.AUDIO_CHANNELS
                java.util.Arrays.fill(chunkPcm, 0, sampleCount, 0.toShort())
                repeat(countFrames) { analyser.accept(0f, active = isPcmSampleActive(timestampGap = true, silentTail = false)) }
                queuePcm(chunkPcm, sampleCount)
                features.addAll(analyser.drainFrames())
                onProgress(samplesQueued, timeline.totalAudioSamples)
            }

            while (features.size < timeline.totalFrames) features += analyser.finishFrame()

            var eosIndex = -1
            val inputEosDeadline = SystemClock.elapsedRealtime() + 30_000L
            while (eosIndex < 0 && SystemClock.elapsedRealtime() < inputEosDeadline) {
                if (cancelled()) throw CancellationException("İxrac ləğv edildi.")
                eosIndex = encoder!!.dequeueInputBuffer(10_000)
                if (eosIndex < 0) drainEncoder(false)
            }
            check(eosIndex >= 0) { "AAC encoder EOS input buffer timeout." }
            val eosPts = samplesQueued * 1_000_000L / ExactTimeline.AUDIO_SAMPLE_RATE
            encoder!!.queueInputBuffer(eosIndex, 0, 0, eosPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            val eosDeadline = SystemClock.elapsedRealtime() + 30_000L
            while (!encoderEos && SystemClock.elapsedRealtime() < eosDeadline) {
                drainEncoder(true)
            }
            check(encoderEos) { "AAC encoder EOS vermədi." }
            check(muxerStarted) { "AAC encoder audio track yaratmadı." }
            muxer.stop()
            muxerStarted = false
            return AudioEncodeResult(
                frameFeatures = features.take(timeline.totalFrames),
                sampleFrames = samplesQueued,
                encoderName = encoder.name,
                sourceDecodedDurationSec = sourceDecodedEndUs / 1_000_000.0
            )
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    internal class FrameAnalyser {
        private val ring = FloatArray(256)
        // Web Audio API AnalyserNode Blackman window (alpha = 0.16, N = 256).
        private val window = FloatArray(256) { i ->
            (0.42 - 0.5 * cos(2.0 * PI * i / 256.0) + 0.08 * cos(4.0 * PI * i / 256.0)).toFloat()
        }
        private val real = FloatArray(256)
        private val imag = FloatArray(256)
        private val smoothedSpectrum = FloatArray(128)
        private val restLevels = floatArrayOf(0.24f, 0.44f, 0.64f, 0.44f, 0.24f)
        private val levels = floatArrayOf(0.24f, 0.44f, 0.64f, 0.44f, 0.24f)
        private val average = floatArrayOf(0.25f, 0.28f, 0.35f, 0.30f, 0.18f)
        private val peaks = floatArrayOf(0.55f, 0.60f, 0.72f, 0.62f, 0.45f)
        private var bass = 0f
        private var ringPosition = 0
        private var samplesInVideoFrame = 0
        private var frameAudioActive = false
        private val pendingFrames = ArrayList<EqFrame>()
        private val ranges = arrayOf(
            intArrayOf(18, 30), intArrayOf(6, 14), intArrayOf(1, 4),
            intArrayOf(4, 9), intArrayOf(32, 56)
        )
        private val gains = floatArrayOf(1.55f, 1.15f, 0.96f, 1.08f, 2.05f)

        fun accept(sample: Float, active: Boolean) {
            ring[ringPosition] = sample
            frameAudioActive = frameAudioActive || active
            ringPosition = (ringPosition + 1) and 255
            samplesInVideoFrame++
            if (samplesInVideoFrame >= ExactTimeline.AUDIO_SAMPLE_RATE / ExactTimeline.FPS) {
                pendingFrames.add(finishFrame())
                samplesInVideoFrame = 0
            }
        }

        fun drainFrames(): List<EqFrame> {
            if (pendingFrames.isEmpty()) return emptyList()
            val result = pendingFrames.toList()
            pendingFrames.clear()
            return result
        }

        fun finishFrame(): EqFrame {
            val dt = 1f / ExactTimeline.FPS
            if (!frameAudioActive) {
                for (i in levels.indices) {
                    levels[i] += (restLevels[i] - levels[i]) * (dt * 7f).coerceIn(0f, 1f)
                }
                bass += (0f - bass) * (dt * 6f).coerceIn(0f, 1f)
                frameAudioActive = false
                return EqFrame(levels.copyOf(), bass)
            }

            for (i in 0 until 256) {
                real[i] = ring[(ringPosition + i) and 255] * window[i]
                imag[i] = 0f
            }
            fft(real, imag)
            val frequency = IntArray(128)
            for (i in frequency.indices) {
                // Web Audio AnalyserNode normalizes FFT magnitude by fftSize (256).
                val magnitude = sqrt(real[i] * real[i] + imag[i] * imag[i]) / 256f
                smoothedSpectrum[i] = magnitude * 0.55f + smoothedSpectrum[i] * 0.45f
                val db = 20.0 * log10(max(smoothedSpectrum[i], 1e-8f).toDouble())
                frequency[i] = (((db + 100.0) / 70.0) * 255.0).toInt().coerceIn(0, 255)
            }

            var sumRaw = 0f
            val raw = FloatArray(5)
            for (i in 0 until 5) {
                var sum = 0f
                for (bin in ranges[i][0]..ranges[i][1]) sum += frequency[bin] / 255f
                val mean = sum / (ranges[i][1] - ranges[i][0] + 1)
                raw[i] = (mean * gains[i]).coerceIn(0f, 1f)
                sumRaw += mean
            }
            for (i in 0 until 5) {
                val target: Float
                if (sumRaw > 0.008f) {
                    average[i] += (raw[i] - average[i]) * (dt * 0.9f).coerceIn(0f, 1f)
                    peaks[i] = max(raw[i], peaks[i] + (max(raw[i], 0.28f) - peaks[i]) * (dt * 0.35f).coerceIn(0f, 1f))
                    val relative = ((raw[i] - average[i] * 0.62f) /
                        max(peaks[i] - average[i] * 0.50f, 0.14f)).coerceIn(0f, 1f)
                    val absolute = raw[i].pow(2.1f)
                    target = (0.14f + (relative * 0.68f + absolute * 0.32f).pow(1.18f) * 0.86f).coerceIn(0.14f, 1f)
                } else {
                    target = restLevels[i]
                }
                val rate = if (target > levels[i]) (dt * 28f).coerceIn(0f, 1f) else (dt * 10f).coerceIn(0f, 1f)
                levels[i] += (target - levels[i]) * rate
            }
            val bassTarget = if (sumRaw > 0.008f) {
                ((raw[2] - average[2] * 0.55f) /
                    max(peaks[2] - average[2] * 0.45f, 0.15f)).coerceIn(0f, 1f)
            } else {
                0f
            }
            bass += (bassTarget - bass) * (dt * 11f).coerceIn(0f, 1f)
            frameAudioActive = false
            return EqFrame(levels.copyOf(), bass)
        }

        private fun fft(re: FloatArray, im: FloatArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            var len = 2
            while (len <= n) {
                val angle = -2.0 * PI / len
                val wLenR = cos(angle).toFloat()
                val wLenI = sin(angle).toFloat()
                var base = 0
                while (base < n) {
                    var wr = 1f
                    var wi = 0f
                    for (k in 0 until len / 2) {
                        val uR = re[base + k]
                        val uI = im[base + k]
                        val vR = re[base + k + len / 2] * wr - im[base + k + len / 2] * wi
                        val vI = re[base + k + len / 2] * wi + im[base + k + len / 2] * wr
                        re[base + k] = uR + vR
                        im[base + k] = uI + vI
                        re[base + k + len / 2] = uR - vR
                        im[base + k + len / 2] = uI - vI
                        val nextWr = wr * wLenR - wi * wLenI
                        wi = wr * wLenI + wi * wLenR
                        wr = nextWr
                    }
                    base += len
                }
                len = len shl 1
            }
        }
    }

    private fun MediaFormat.intOr(key: String, fallback: Int): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(fallback) else fallback

    companion object {
        private const val PCM_CHUNK_FRAMES = 4096
    }
}