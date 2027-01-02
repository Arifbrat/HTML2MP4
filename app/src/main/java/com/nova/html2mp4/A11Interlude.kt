package com.nova.html2mp4

/**
 * Active interval created only by an explicit [♪] row in the selected LRC file.
 * The next sung lyric timestamp ends the note animation; no silence is guessed
 * and no interval is selected automatically by duration.
 */
internal data class A11MarkerWindow(
    val startSec: Double,
    val endSec: Double
)

internal const val A11_TRANSITION_SECONDS = 0.24

/**
 * The latest explicit music-note marker is active only while no later lyric row
 * has taken over the timeline. Blank LRC timestamp rows are deliberately not
 * accepted here, so they cannot start the animation.
 */
internal fun findActiveA11MarkerWindow(
    lines: List<LyricLine>,
    musicNoteMarkers: List<Double>,
    currentTimeSec: Double
): A11MarkerWindow? {
    if (!currentTimeSec.isFinite() || musicNoteMarkers.isEmpty()) return null

    val markerTime = musicNoteMarkers.asSequence()
        .filter { it.isFinite() && it >= 0.0 && it <= currentTimeSec }
        .maxOrNull() ?: return null

    val latestLyricTime = lines.asSequence()
        .map { it.timeSec }
        .filter { it.isFinite() && it <= currentTimeSec }
        .maxOrNull() ?: Double.NEGATIVE_INFINITY

    // A lyric at or after the marker ends its visual state.
    if (latestLyricTime >= markerTime) return null

    val nextLyricTime = lines.asSequence()
        .map { it.timeSec }
        .filter { it.isFinite() && it > markerTime }
        .minOrNull() ?: Double.POSITIVE_INFINITY

    if (currentTimeSec >= nextLyricTime) return null
    return A11MarkerWindow(markerTime, nextLyricTime)
}

/** Smooth 0..1 progress for the marker-to-notes and notes-to-lyric transitions. */
internal fun a11TransitionProgress(
    elapsedSec: Double,
    durationSec: Double = A11_TRANSITION_SECONDS
): Double {
    if (!elapsedSec.isFinite() || !durationSec.isFinite() || durationSec <= 0.0) return 0.0
    val p = (elapsedSec / durationSec).coerceIn(0.0, 1.0)
    return p * p * (3.0 - 2.0 * p)
}

/** Fade notes in after ♪ and fade them out as the next explicitly timed lyric arrives. */
internal fun a11MarkerEnvelope(
    elapsedSec: Double,
    remainingSec: Double,
    transitionSec: Double = A11_TRANSITION_SECONDS
): Double {
    if (!elapsedSec.isFinite() || elapsedSec < 0.0 ||
        !transitionSec.isFinite() || transitionSec <= 0.0
    ) return 0.0
    val fadeIn = a11TransitionProgress(elapsedSec, transitionSec)
    val fadeOut = if (remainingSec.isFinite()) {
        a11TransitionProgress(remainingSec, transitionSec)
    } else {
        1.0
    }
    return minOf(fadeIn, fadeOut).coerceIn(0.0, 1.0)
}
