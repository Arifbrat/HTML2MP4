package com.nova.html2mp4

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

data class ExactTimeline(
    val config: ExportConfig,
    val trackDurationSec: Double
) {
    companion object {
        const val FPS = 60
        const val FRAME_DURATION_NS = 1_000_000_000L / FPS
        const val INTRO_DUR = 2.15
        const val INTRO_GATHER_T = 0.74
        const val INTRO_OPEN_T = 1.24
        const val FALLBACK_INTRO_DUR = 0.85
        const val INTRO_DISSOLVE_DUR = 0.26
        const val OUTRO_DUR = 3.75
        const val OUTRO_CLOSE_DUR = 0.56
        const val AUDIO_FADE_OUT = 3.0
        const val AUDIO_SAMPLE_RATE = 48_000
        const val AUDIO_CHANNELS = 2

        fun presentationTimeNs(frameIndex: Long): Long =
            frameIndex * 1_000_000_000L / FPS
    }

    val safeClipStartSec: Double =
        config.clipStartSec.coerceIn(0.0, if (trackDurationSec > 0.0) max(0.0, trackDurationSec - 0.001) else 0.0)

    val availableMusicSec: Double =
        max(0.0, trackDurationSec - safeClipStartSec)

    val sequenceDurationSec: Double =
        if (config.clipDurationSec > 0.0) config.clipDurationSec else availableMusicSec

    val introActiveDur: Double =
        if (config.fxIntroEnabled) INTRO_DUR else FALLBACK_INTRO_DUR

    val outroStartAt: Double =
        if (config.fxOutroEnabled) max(0.0, sequenceDurationSec - OUTRO_DUR) else sequenceDurationSec

    val fadeWindowSec: Double =
        min(AUDIO_FADE_OUT, sequenceDurationSec * 0.45)

    val totalFrames: Int =
        ceil(sequenceDurationSec * FPS).toInt().coerceAtLeast(1)

    val totalAudioSamples: Long =
        ceil(sequenceDurationSec * AUDIO_SAMPLE_RATE).toLong().coerceAtLeast(1L)

    fun frameTimeSec(frameIndex: Int): Double =
        frameIndex.coerceAtLeast(0) / FPS.toDouble()

    fun framePresentationTimeNs(frameIndex: Int): Long =
        presentationTimeNs(frameIndex.toLong())

    fun audioPresentationTimeUs(samplesWritten: Long): Long =
        samplesWritten * 1_000_000L / AUDIO_SAMPLE_RATE

    fun audioGainAt(sequenceTimeSec: Double): Float {
        val remaining = sequenceDurationSec - sequenceTimeSec
        if (remaining <= 0.0) return 0f
        if (fadeWindowSec <= 0.0 || remaining > fadeWindowSec) return config.volume
        return (config.volume * (remaining / max(0.05, fadeWindowSec)).coerceIn(0.0, 1.0)).toFloat()
    }

    fun isSilentTail(sequenceTimeSec: Double): Boolean =
        sequenceTimeSec >= availableMusicSec

    fun isIntroFrame(sequenceTimeSec: Double): Boolean =
        sequenceTimeSec < introActiveDur

    fun introOpacity(sequenceTimeSec: Double): Float {
        if (config.fxIntroEnabled) {
            if (sequenceTimeSec <= INTRO_DUR) return 1f
            return (1.0 - ((sequenceTimeSec - INTRO_DUR) / INTRO_DISSOLVE_DUR)).coerceIn(0.0, 1.0).toFloat()
        }
        val x = (sequenceTimeSec / FALLBACK_INTRO_DUR).coerceIn(0.0, 1.0)
        val eased = 1.0 - Math.pow(1.0 - x, 5.0)
        return eased.toFloat()
    }

    fun outroLocalTime(sequenceTimeSec: Double): Double =
        (sequenceTimeSec - outroStartAt).coerceIn(0.0, OUTRO_DUR)

    fun isOutroFrame(sequenceTimeSec: Double): Boolean =
        config.fxOutroEnabled && sequenceTimeSec >= outroStartAt && sequenceTimeSec < sequenceDurationSec

    fun lyricsAllowed(sequenceTimeSec: Double): Boolean =
        sequenceTimeSec >= introActiveDur &&
            (!config.fxOutroEnabled || sequenceTimeSec < outroStartAt) &&
            sequenceTimeSec < sequenceDurationSec

    fun lyricTimeSec(sequenceTimeSec: Double): Double =
        safeClipStartSec + sequenceTimeSec

    fun audioRemainingSec(sequenceTimeSec: Double): Double {
        val playable = min(sequenceDurationSec, availableMusicSec)
        return max(0.0, playable - sequenceTimeSec)
    }

    fun audioGainAtSample(sampleIndex: Long): Float =
        audioGainAt(sampleIndex.toDouble() / AUDIO_SAMPLE_RATE)
}
