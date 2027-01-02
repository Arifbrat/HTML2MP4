package com.nova.html2mp4

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import android.os.SystemClock

/**
 * Shared decoder-output adapter used by preview EQ analysis and offline AAC export.
 * It owns PTS continuity, PCM format decoding, channel fold-down, resampling and
 * the eight-sample cross-buffer history.
 */
internal class PcmDecodeTimeoutGuard(
    private val totalTimeoutMs: Long,
    private val inactivityTimeoutMs: Long,
    private val startedAtMs: Long = SystemClock.elapsedRealtime()
) {
    private var lastProgressAtMs = startedAtMs

    fun markProgress(nowMs: Long = SystemClock.elapsedRealtime()) {
        lastProgressAtMs = nowMs
    }

    fun failureMessage(nowMs: Long = SystemClock.elapsedRealtime()): String? = when {
        nowMs - startedAtMs >= totalTimeoutMs ->
            "Audio decoder total processing time exceeded ${totalTimeoutMs} ms."
        nowMs - lastProgressAtMs >= inactivityTimeoutMs ->
            "Audio decoder made no progress for ${inactivityTimeoutMs} ms."
        else -> null
    }
}

internal fun shouldSkipPcmBufferBeforeClip(bufferEndUs: Double, clipStartUs: Long): Boolean =
    bufferEndUs <= clipStartUs.toDouble()

internal fun isPcmSampleActive(timestampGap: Boolean, silentTail: Boolean): Boolean =
    !timestampGap && !silentTail

internal class PcmDecoderStream(
    sampleRate: Int,
    channelCount: Int,
    pcmEncoding: Int = AudioFormat.ENCODING_PCM_16BIT
) {
    var sampleRate: Int = sampleRate.coerceAtLeast(1)
        private set
    var channelCount: Int = channelCount.coerceIn(1, 8)
        private set
    var pcmEncoding: Int = pcmEncoding
        private set

    private var decoderCursorUs = Double.NaN
    private val history = PcmSampleHistory()

    fun decode(
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        format: MediaFormat
    ): Decoded? {
        if (info.size <= 0) return null
        sampleRate = format.intOr(MediaFormat.KEY_SAMPLE_RATE, sampleRate).coerceAtLeast(1)
        channelCount = format.intOr(MediaFormat.KEY_CHANNEL_COUNT, channelCount).coerceIn(1, 8)
        pcmEncoding = format.intOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        require(
            pcmEncoding == AudioFormat.ENCODING_PCM_16BIT ||
                pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT
        ) { "Audio decoder dəstəklənməyən PCM formatı qaytardı: $pcmEncoding" }

        val bytesPerSample = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
        val bytesPerFrame = channelCount * bytesPerSample
        val frames = info.size / bytesPerFrame
        if (frames <= 0) return null

        val startUs = AudioPcmMath.adjustBufferStartUs(
            info.presentationTimeUs, decoderCursorUs, sampleRate
        )
        val endUs = startUs + frames.toDouble() * 1_000_000.0 / sampleRate
        decoderCursorUs = AudioPcmMath.advanceCursorUs(decoderCursorUs, endUs)
        buffer.order(ByteOrder.LITTLE_ENDIAN)

        return Decoded(
            buffer = buffer,
            offset = info.offset,
            size = info.size,
            frameCount = frames,
            bytesPerFrame = bytesPerFrame,
            bytesPerSample = bytesPerSample,
            sampleRate = sampleRate,
            channelCount = channelCount,
            pcmEncoding = pcmEncoding,
            startUs = startUs,
            endUs = endUs,
            history = history
        )
    }

    internal class Decoded internal constructor(
        private val buffer: ByteBuffer,
        private val offset: Int,
        private val size: Int,
        val frameCount: Int,
        private val bytesPerFrame: Int,
        private val bytesPerSample: Int,
        val sampleRate: Int,
        val channelCount: Int,
        private val pcmEncoding: Int,
        val startUs: Double,
        val endUs: Double,
        private val history: PcmSampleHistory
    ) {
        private fun readChannel(frame: Int, channel: Int): Float {
            if (frame !in 0 until frameCount) return 0f
            val index = offset + frame * bytesPerFrame +
                channel.coerceIn(0, channelCount - 1) * bytesPerSample
            if (index < offset || index + bytesPerSample > offset + size) return 0f
            return if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                val value = buffer.getFloat(index)
                if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
            } else {
                buffer.getShort(index).toFloat() / 32768f
            }
        }

        fun stereo(frame: Int, right: Boolean): Float =
            AudioPcmMath.foldDownStereo(channelCount, right) { channel ->
                readChannel(frame, channel)
            }

        fun resample(position: Double, right: Boolean): Float =
            AudioPcmMath.resample(
                position,
                frameCount,
                sampleRate,
                history.samplesForChannel(if (right) 1 else 0)
            ) { frame -> stereo(frame, right) }

        fun captureHistory() {
            history.capture(frameCount) { frame, channel ->
                stereo(frame, channel == 1)
            }
        }
    }

    private fun MediaFormat.intOr(key: String, fallback: Int): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(fallback) else fallback
}
