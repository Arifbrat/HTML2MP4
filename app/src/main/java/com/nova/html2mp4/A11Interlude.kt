package com.nova.html2mp4

import kotlin.math.max

/**
 * One deliberately selected vocal interval for the A11 "Uçan Şüşə Notlar" visual.
 * LRC timestamps describe line starts, so the previous line's end is estimated from
 * its text length before the interval is allowed to begin.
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

internal fun estimateA11LyricDuration(text: String, availableSeconds: Double): Double {
    val clean = text.trim()
    val words = if (clean.isEmpty()) 0 else clean.split(Regex("\\s+")).size
    val chars = clean.count { !it.isWhitespace() }
    val estimate = (0.38 + words * 0.31 + chars * 0.026).coerceIn(1.1, 5.8)
    return minOf(estimate, max(0.0, availableSeconds * 0.82))
}

/**
 * Mirrors the A11 HTML selector:
 * - pairs only adjacent non-empty lyric lines;
 * - starts after the estimated end of the previous sung line;
 * - prefers a valid pair containing an explicit blank LRC timestamp;
 * - selects exactly one longest interval (earlier interval wins ties).
 * This calculation is shared by preview and offline MP4 export; it does not alter T07 line timing.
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
    if (spokenLines.size < 2) return null

    val markers = blankMarkers.filter { it.isFinite() && it >= 0.0 }.sorted()
    val candidates = ArrayList<A11Interlude>()
    for (index in 0 until spokenLines.lastIndex) {
        val previous = spokenLines[index]
        val next = spokenLines[index + 1]
        val available = next.timeSec - previous.timeSec
        if (!available.isFinite() || available <= 0.0) continue

        val marker = markers.firstOrNull { it > previous.timeSec && it < next.timeSec }
        val estimatedEnd = previous.timeSec + estimateA11LyricDuration(previous.text, available)
        val start = max(estimatedEnd, marker ?: estimatedEnd)
        val duration = next.timeSec - start
        if (duration >= minGapSeconds) {
            candidates += A11Interlude(
                startSec = start,
                endSec = next.timeSec,
                durationSec = duration,
                previousText = previous.text,
                nextText = next.text,
                previousTimeSec = previous.timeSec,
                nextTimeSec = next.timeSec,
                hasBlankMarker = marker != null
            )
        }
    }

    if (candidates.isEmpty()) return null
    val explicitlyMarked = candidates.filter { it.hasBlankMarker }
    val pool = if (explicitlyMarked.isNotEmpty()) explicitlyMarked else candidates
    return pool.sortedWith(
        compareByDescending<A11Interlude> { it.durationSec }.thenBy { it.startSec }
    ).firstOrNull()
}
