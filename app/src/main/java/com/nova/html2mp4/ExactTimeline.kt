package com.nova.html2mp4

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

class ExactTimeline(
    rawConfig: ExportConfig,
    rawTrackDurationSec: Double
) {
    val config: ExportConfig = rawConfig.copy(
        clipStartSec = rawConfig.clipStartSec.takeIf { it.isFinite() } ?: 0.0,
        clipDurationSec = rawConfig.clipDurationSec.takeIf { it.isFinite() } ?: 0.0
    )
    val trackDurationSec: Double = rawTrackDurationSec.takeIf { it.isFinite() } ?: 0.0
    companion object {
        const val FPS = 60
        const val INTRO_DUR = 2.15
        const val INTRO_GATHER_T = 0.74
        const val INTRO_OPEN_T = 1.24
        const val FALLBACK_INTRO_DUR = 0.85
        const val INTRO_DISSOLVE_DUR = 0.26
        const val FALLBACK_RIPPLE_START = 1.27
        const val OUTRO_DUR = 3.75
        const val OUTRO_CLOSE_DUR = 0.56
        const val AUDIO_FADE_OUT = 3.0
        const val AUDIO_SAMPLE_RATE = 48_000
        const val AUDIO_CHANNELS = 2

        fun presentationTimeNs(frameIndex: Long): Long =
            frameIndex * 1_000_000_000L / FPS

        fun cubicBezier(
            x: Double, x1: Double, y1: Double, x2: Double, y2: Double,
            coerceY: Boolean = true
        ): Double {
            val target = x.coerceIn(0.0, 1.0)
            if (target <= 0.0 || target >= 1.0) return target
            fun sample(t: Double, a: Double, b: Double): Double {
                val inv = 1.0 - t
                return 3.0 * inv * inv * t * a + 3.0 * inv * t * t * b + t * t * t
            }
            var low = 0.0
            var high = 1.0
            repeat(14) {
                val mid = (low + high) * 0.5
                if (sample(mid, x1, x2) < target) low = mid else high = mid
            }
            val value = sample((low + high) * 0.5, y1, y2)
            return if (coerceY) value.coerceIn(0.0, 1.0) else value
        }
    }

    val safeClipStartSec: Double =
        config.clipStartSec.coerceIn(0.0, if (trackDurationSec > 0.0) max(0.0, trackDurationSec - 0.1) else 0.0)

    val availableMusicSec: Double =
        max(0.0, trackDurationSec - safeClipStartSec)

    val sequenceDurationSec: Double =
        if (config.clipDurationSec > 0.0) config.clipDurationSec else availableMusicSec

    val introActiveDur: Double =
        if (config.fxIntroEnabled) INTRO_DUR else FALLBACK_INTRO_DUR

    // The HTML outro clock is anchored to the end of the sequence, even when
    // the intro is still running. The overlay itself only becomes visible after
    // the intro/fallback intro has completed.
    val outroStartAt: Double =
        if (config.fxOutroEnabled) max(0.0, sequenceDurationSec - OUTRO_DUR) else sequenceDurationSec

    val introVisualEndSec: Double =
        if (config.fxIntroEnabled) INTRO_DUR + INTRO_DISSOLVE_DUR else FALLBACK_INTRO_DUR

    val outroVisibleStartAt: Double =
        max(introVisualEndSec, outroStartAt)

    val outroActiveDurationSec: Double =
        if (config.fxOutroEnabled) max(0.0, sequenceDurationSec - outroVisibleStartAt) else 0.0

    val fadeWindowSec: Double =
        min(AUDIO_FADE_OUT, sequenceDurationSec * 0.45)

    val totalFrames: Int =
        ceil(sequenceDurationSec * FPS).toInt().coerceAtLeast(1)

    val totalAudioSamples: Long =
        totalFrames.toLong() * (AUDIO_SAMPLE_RATE / FPS).toLong()

    fun frameTimeSec(frameIndex: Int): Double =
        frameIndex.coerceAtLeast(0) / FPS.toDouble()

    fun framePresentationTimeNs(frameIndex: Int): Long =
        presentationTimeNs(frameIndex.toLong())

    fun audioGainAt(sequenceTimeSec: Double): Float {
        if (sequenceTimeSec >= sequenceDurationSec) return 0f
        val remaining = if (trackDurationSec > 0.0) {
            audioRemainingSec(sequenceTimeSec)
        } else {
            max(0.0, sequenceDurationSec - sequenceTimeSec)
        }
        if (remaining <= 0.0) return 0f
        if (fadeWindowSec <= 0.0 || remaining > fadeWindowSec) return config.volume
        return (config.volume * (remaining / max(0.05, fadeWindowSec)).coerceIn(0.0, 1.0)).toFloat()
    }

    fun isSilentTail(sequenceTimeSec: Double): Boolean =
        sequenceTimeSec >= availableMusicSec

    fun playingSmoothAt(sequenceTimeSec: Double): Float {
        val t = sequenceTimeSec.coerceAtLeast(0.0)
        return if (isSilentTail(t)) {
            val activeEnd = availableMusicSec
            val peak = if (activeEnd <= 0.0) 0.0 else 1.0 - exp(-5.0 * activeEnd)
            (peak * exp(-5.0 * (t - activeEnd))).toFloat().coerceIn(0f, 1f)
        } else {
            (1.0 - exp(-5.0 * t)).toFloat().coerceIn(0f, 1f)
        }
    }

    fun isIntroFrame(sequenceTimeSec: Double): Boolean =
        sequenceTimeSec < introActiveDur

    fun introOpacity(sequenceTimeSec: Double): Float {
        if (sequenceTimeSec <= INTRO_DUR) return 1f
        val p = ((sequenceTimeSec - INTRO_DUR) / INTRO_DISSOLVE_DUR).coerceIn(0.0, 1.0)
        // Matches CSS #fxCanvas transition: opacity .26s ease.
        return (1.0 - cubicBezier(p, 0.25, 0.1, 0.25, 1.0)).toFloat()
    }

    fun outroLocalTime(sequenceTimeSec: Double): Double =
        (sequenceTimeSec - outroStartAt).coerceIn(0.0, OUTRO_DUR)

    fun isOutroFrame(sequenceTimeSec: Double): Boolean =
        config.fxOutroEnabled && sequenceTimeSec >= outroVisibleStartAt &&
            sequenceTimeSec < sequenceDurationSec

    fun lyricsAllowed(sequenceTimeSec: Double): Boolean =
        sequenceTimeSec >= 0.0 && sequenceTimeSec < sequenceDurationSec

    fun lyricTimeSec(sequenceTimeSec: Double): Double =
        safeClipStartSec + sequenceTimeSec

    fun audioRemainingSec(sequenceTimeSec: Double): Double {
        val playable = min(sequenceDurationSec, availableMusicSec)
        return max(0.0, playable - sequenceTimeSec)
    }

}