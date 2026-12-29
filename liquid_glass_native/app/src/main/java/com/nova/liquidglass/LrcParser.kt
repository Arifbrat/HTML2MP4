package com.nova.liquidglass

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/** LRC reader preserving the timestamp/offset behaviour of the original HTML player. */
data class LrcLine(val timeSeconds: Double, val text: String)

object LrcParser {
    private val lineTag = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")
    private val wordTag = Regex("<\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?>")
    private val metadataTag = Regex("^\\[[a-z]{1,8}:[^]]*]$", RegexOption.IGNORE_CASE)
    private val offsetTag = Regex("\\[offset:\\s*([+-]?\\d+)\\s*]", RegexOption.IGNORE_CASE)

    fun decode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val decoded = when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                String(bytes.copyOfRange(2, bytes.size), StandardCharsets.UTF_16LE)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                String(bytes.copyOfRange(2, bytes.size), StandardCharsets.UTF_16BE)
            else -> String(bytes, StandardCharsets.UTF_8).removePrefix("\uFEFF")
        }
        if ('\uFFFD' !in decoded) return decoded.removePrefix("\uFEFF")
        return runCatching {
            String(bytes, Charset.forName("windows-1254")).removePrefix("\uFEFF")
        }.getOrDefault(decoded)
    }

    fun parse(raw: String): List<LrcLine> {
        val offsetSeconds = offsetTag.find(raw)?.groupValues?.getOrNull(1)?.toLongOrNull()?.div(1000.0) ?: 0.0
        val result = ArrayList<LrcLine>()
        raw.lineSequence().forEach { row ->
            val trimmed = row.trim()
            if (trimmed.isEmpty() || metadataTag.matches(trimmed)) return@forEach

            val stamps = lineTag.findAll(row).mapNotNull { match ->
                val minute = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                val second = match.groupValues[2].toIntOrNull() ?: return@mapNotNull null
                val fractionRaw = match.groupValues.getOrElse(3) { "" }
                val fraction = if (fractionRaw.isEmpty()) 0.0 else {
                    fractionRaw.toIntOrNull()?.div(Math.pow(10.0, fractionRaw.length.toDouble())) ?: 0.0
                }
                (minute * 60.0 + second + fraction + offsetSeconds).coerceAtLeast(0.0)
            }.toList()

            val text = row.replace(lineTag, "")
                .replace(wordTag, "")
                .replace(Regex("\\s{2,}"), " ")
                .trim()
            if (text.isNotEmpty()) stamps.forEach { result += LrcLine(it, text) }
        }
        return result.sortedBy { it.timeSeconds }
    }

    fun activeIndex(lines: List<LrcLine>, seconds: Double): Int {
        var index = -1
        for (i in lines.indices) {
            if (seconds >= lines[i].timeSeconds) index = i else break
        }
        return index
    }
}
