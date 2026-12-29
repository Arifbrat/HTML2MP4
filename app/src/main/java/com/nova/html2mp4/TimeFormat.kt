package com.nova.html2mp4

import java.util.Locale
import kotlin.math.roundToInt

internal object TimeFormat {
    fun parse(value: String): Double {
        val parts = value.trim().split(":")
        return when (parts.size) {
            3 -> {
                val hours = parts[0].toDoubleOrNull() ?: 0.0
                val minutes = parts[1].toDoubleOrNull() ?: 0.0
                val seconds = parts[2].replace(',', '.').toDoubleOrNull() ?: 0.0
                (hours * 3600.0 + minutes * 60.0 + seconds).coerceAtLeast(0.0)
            }
            2 -> {
                val minutes = parts[0].toDoubleOrNull() ?: 0.0
                val seconds = parts[1].replace(',', '.').toDoubleOrNull() ?: 0.0
                (minutes * 60.0 + seconds).coerceAtLeast(0.0)
            }
            else -> value.trim().replace(',', '.').toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
        }
    }

    fun formatCentiseconds(seconds: Double): String {
        val total = (seconds * 100.0).roundToInt().coerceAtLeast(0)
        return (total / 6000).toString() + ":" +
            String.format(Locale.US, "%02d.%02d", (total / 100) % 60, total % 100)
    }
}
