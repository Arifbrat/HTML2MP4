package com.nova.html2mp4

import java.util.Locale
import kotlin.math.roundToLong

internal object TimeFormat {
    fun parse(value: String): Double {
        val trimmed = value.trim()
        if (trimmed.startsWith("-")) return Double.NaN
        val parts = trimmed.split(":")
        val parsed = when (parts.size) {
            1 -> parts[0].replace(',', '.').toDoubleOrNull()
            2 -> {
                val minutes = parts[0].toDoubleOrNull() ?: return Double.NaN
                val seconds = parts[1].replace(',', '.').toDoubleOrNull() ?: return Double.NaN
                if (minutes < 0.0 || seconds !in 0.0..59.999999) return Double.NaN
                minutes * 60.0 + seconds
            }
            3 -> {
                val hours = parts[0].toDoubleOrNull() ?: return Double.NaN
                val minutes = parts[1].toDoubleOrNull() ?: return Double.NaN
                val seconds = parts[2].replace(',', '.').toDoubleOrNull() ?: return Double.NaN
                if (hours < 0.0 || minutes !in 0.0..59.0 || seconds !in 0.0..59.999999) {
                    return Double.NaN
                }
                hours * 3600.0 + minutes * 60.0 + seconds
            }
            else -> return Double.NaN
        } ?: return Double.NaN
        return parsed.takeIf { it.isFinite() && it >= 0.0 } ?: Double.NaN
    }

    fun formatCentiseconds(seconds: Double): String {
        val safe = seconds.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        val total = (safe * 100.0).roundToLong().coerceAtLeast(0L)
        val hours = total / 360_000L
        val minutes = (total / 6_000L) % 60L
        val wholeSeconds = (total / 100L) % 60L
        val centiseconds = total % 100L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d.%02d", hours, minutes, wholeSeconds, centiseconds)
        } else {
            String.format(Locale.US, "%d:%02d.%02d", total / 6_000L, wholeSeconds, centiseconds)
        }
    }
}
