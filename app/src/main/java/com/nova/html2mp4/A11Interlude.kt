package com.nova.html2mp4

/**
 * One explicitly marked vocal-free LRC interval for the A11 "Uçan Şüşə Notlar" visual.
 * LRC line-start estimates are not reliable enough to infer when a singer stops a word,
 * so A11 is enabled only by an actual empty timestamp row.
 */
internal data class A11Interlude(
    val startSec: Double,
    val endSec: Double,
    val durationSec: Double,
    val previousText: String,
    val nextText: String,
    val previousTimeSec: Double,
    val nextTimeSec: Double,
    val hasBlankMarker: Boolean
)

internal const val A11_MIN_GAP_SECONDS = 1.8
internal const val A11_TRANSITION_SECONDS = 0.24

/**
 * Lyric word-reveal time is anchored to the next LRC timestamp, not to the
 * beginning of the preceding visual interlude.
 */
internal fun a11SynchronizedLyricElapsed(
    lyricTimeSec: Double,
    lyricStartSec: Double
): Double {
    if (!lyricTimeSec.isFinite() || !lyricStartSec.isFinite()) return 0.0
    return (lyricTimeSec - lyricStartSec).coerceAtLeast(0.0)
}

/**
 * Smooth 0..1 transition progress. Invalid values are treated as zero.
 */
internal fun a11TransitionProgress(
    elapsedSec: Double,
    durationSec: Double = A11_TRANSITION_SECONDS
): Double {
    if (!elapsedSec.isFinite() || !durationSec.isFinite() || durationSec <= 0.0) return 0.0
    val p = (elapsedSec / durationSec).coerceIn(0.0, 1.0)
    return p * p * (3.0 - 2.0 * p)
}

/**
 * Fades the note field in and out at the two edges of its explicit blank interval.
 */
internal fun a11InterludeEnvelope(
    elapsedSec: Double,
    durationSec: Double,
    transitionSec: Double = A11_TRANSITION_SECONDS
): Double {
    if (
        !elapsedSec.isFinite() || !durationSec.isFinite() ||
        !transitionSec.isFinite() || durationSec <= 0.0 || transitionSec <= 0.0
    ) return 0.0
    if (elapsedSec <= 0.0 || elapsedSec >= durationSec) return 0.0
    val fadeDuration = minOf(transitionSec, durationSec * 0.5)
    if (fadeDuration <= 0.0) return 1.0
    val fadeIn = a11TransitionProgress(elapsedSec, fadeDuration)
    val fadeOut = a11TransitionProgress(durationSec - elapsedSec, fadeDuration)
    return minOf(fadeIn, fadeOut).coerceIn(0.0, 1.0)
}

/**
 * Selects exactly one longest interval bounded by an explicit empty LRC timestamp.
 * Without an empty timestamp, no gap is inferred from lyric character/word counts:
 * long vowels, rap timing and syncopation make those estimates unsafe for hiding text.
 */
internal fun findSingleA11Interlude(
    lines: List<LyricLine>,
    blankMarkers: List<Double>,
    minGapSeconds: Double = A11_MIN_GAP_SECONDS
): A11Interlude? {
    if (!minGapSeconds.isFinite() || minGapSeconds < 0.0) return null
    val spokenLines = lines.asSequence()
        .filter { it.text.isNotBlank() && it.timeSec.isFinite() && it.timeSec >= 0.0 }
        .sortedBy { it.timeSec }
        .toList()
    if (spokenLines.size < 2 || blankMarkers.isEmpty()) return null

    val markers = blankMarkers.filter { it.isFinite() && it >= 0.0 }.sorted()
    if (markers.isEmpty()) return null

    val candidates = ArrayList<A11Interlude>()
    for (index in 0 until spokenLines.lastIndex) {
        val previous = spokenLines[index]
        val next = spokenLines[index + 1]
        if (next.timeSec <= previous.timeSec) continue

        val marker = markers.firstOrNull { it > previous.timeSec && it < next.timeSec } ?: continue
        val duration = next.timeSec - marker
        if (duration >= minGapSeconds) {
            candidates += A11Interlude(
                startSec = marker,
                endSec = next.timeSec,
                durationSec = duration,
                previousText = previous.text,
                nextText = next.text,
                previousTimeSec = previous.timeSec,
                nextTimeSec = next.timeSec,
                hasBlankMarker = true
            )
        }
    }

    return candidates.sortedWith(
        compareByDescending<A11Interlude> { it.durationSec }.thenBy { it.startSec }
    ).firstOrNull()
}
