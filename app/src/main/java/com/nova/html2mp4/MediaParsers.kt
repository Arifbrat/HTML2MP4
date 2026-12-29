package com.nova.html2mp4

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.BlurMaskFilter
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Typeface
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.roundToInt

data class LyricLine(val timeSec: Double, val text: String)
data class Id3Metadata(val title: String? = null, val artist: String? = null, val cover: Bitmap? = null)
data class AccentPalette(
    val ar: IntArray,
    val br: IntArray,
    val cr: IntArray,
    val vec: FloatArray
) {
    companion object {
        val ARCTIC = AccentPalette(
            intArrayOf(14, 165, 233),
            intArrayOf(156, 236, 255),
            intArrayOf(230, 249, 255),
            floatArrayOf(0.18f, 0.70f, 0.96f)
        )
    }
}

object MediaParsers {
    private const val MAX_LRC_BYTES = 2 * 1024 * 1024
    private const val MAX_ID3_BYTES = 5 * 1024 * 1024
    private val timestamp = Regex("""\[(\d{1,3}):(\d{2})([.:])(\d{1,3})]""")
    private val inlineTimestamp = Regex("""<\d{1,3}:\d{2}[.:]\d{1,3}>""")
    private val offsetTag = Regex("""\[offset:([+-]?\d+)]""", RegexOption.IGNORE_CASE)

    fun readLrc(resolver: ContentResolver, uri: Uri): List<LyricLine> {
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                require(total <= MAX_LRC_BYTES) { "LRC faylı 2 MB limitini keçir." }
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        } ?: throw IllegalArgumentException("LRC faylı oxunmadı.")
        return parseLrc(bytes)
    }

    fun parseLrc(bytes: ByteArray): List<LyricLine> {
        require(bytes.size <= MAX_LRC_BYTES) { "LRC faylı 2 MB limitini keçir." }
        val text = decodeText(bytes)
        val offsetMs = offsetTag.findAll(text).lastOrNull()?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val result = ArrayList<LyricLine>()
        for (rawLine in text.lineSequence()) {
            val stamps = timestamp.findAll(rawLine).toList()
            if (stamps.isEmpty()) continue
            val lyric = inlineTimestamp.replace(
                timestamp.replace(rawLine, ""),
                ""
            ).replace(Regex("""\[[a-zA-Z][^]]*]"""), "").trim()
            if (lyric.isEmpty()) continue
            for (match in stamps) {
                val minutes = match.groupValues[1].toLongOrNull() ?: continue
                val seconds = match.groupValues[2].toLongOrNull() ?: continue
                val fraction = match.groupValues[4].toLongOrNull() ?: 0L
                val fractionSec = when {
                    match.groupValues[3] == ":" -> fraction / 1000.0
                    match.groupValues[4].length == 1 -> fraction / 10.0
                    match.groupValues[4].length == 2 -> fraction / 100.0
                    else -> fraction / 1000.0
                }
                val time = (minutes * 60.0) + seconds + fractionSec + offsetMs / 1000.0
                if (time >= 0.0) result += LyricLine(time, lyric)
            }
        }
        return result.sortedBy { it.timeSec }
    }

    private fun decodeText(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        }
        val utf8 = String(bytes, StandardCharsets.UTF_8)
        if ('\uFFFD' in utf8) {
            return runCatching { String(bytes, Charset.forName("windows-1254")) }.getOrDefault(utf8)
        }
        return utf8.removePrefix("\uFEFF")
    }

    fun readId3(context: Context, uri: Uri): Id3Metadata {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (total < MAX_ID3_BYTES) {
                val n = input.read(buffer, 0, min(buffer.size, MAX_ID3_BYTES - total))
                if (n < 0) break
                out.write(buffer, 0, n)
                total += n
            }
            out.toByteArray()
        } ?: return Id3Metadata()
        return parseId3(bytes)
    }

    fun parseId3(bytes: ByteArray): Id3Metadata {
        if (bytes.size < 10 || bytes[0] != 'I'.code.toByte() ||
            bytes[1] != 'D'.code.toByte() || bytes[2] != '3'.code.toByte()
        ) return Id3Metadata()
        val major = bytes[3].toInt() and 0xFF
        if (major !in 3..4) return Id3Metadata()
        val tagFlags = bytes[5].toInt() and 0xFF
        var tagSize = synchsafeInt(bytes, 6)
        tagSize = tagSize.coerceAtMost(bytes.size - 10)
        var body = bytes.copyOfRange(10, 10 + tagSize)
        if (major == 3 && tagFlags and 0x80 != 0) body = deUnsynchronise(body)

        var p = 0
        var title: String? = null
        var artist: String? = null
        var cover: Bitmap? = null
        while (p + 10 <= body.size) {
            val id = String(body, p, 4, StandardCharsets.ISO_8859_1)
            if (id.all { it == '\u0000' }) break
            val rawSize = if (major == 4) synchsafeInt(body, p + 4) else int32(body, p + 4)
            if (rawSize <= 0 || rawSize > body.size - p - 10) break
            val frameFlags = ((body[p + 8].toInt() and 0xFF) shl 8) or (body[p + 9].toInt() and 0xFF)
            var frame = body.copyOfRange(p + 10, p + 10 + rawSize)
            p += 10 + rawSize
            if (major == 4 && frameFlags and 0x0002 != 0) frame = deUnsynchronise(frame)
            if (major == 4 && frameFlags and 0x0001 != 0 && frame.size >= 4) {
                frame = frame.copyOfRange(4, frame.size)
            }
            when (id) {
                "TIT2" -> if (title.isNullOrBlank() && frame.isNotEmpty()) title = decodeId3Text(frame)
                "TPE1" -> if (artist.isNullOrBlank() && frame.isNotEmpty()) artist = decodeId3Text(frame)
                "APIC" -> if (cover == null) cover = parseApic(frame)
            }
        }
        return Id3Metadata(title?.takeIf { it.isNotBlank() }, artist?.takeIf { it.isNotBlank() }, cover)
    }

    private fun parseApic(frame: ByteArray): Bitmap? {
        if (frame.size < 5) return null
        val encoding = frame[0].toInt() and 0xFF
        var p = 1
        while (p < frame.size && frame[p] != 0.toByte()) p++
        var mime = String(frame, 1, (p - 1).coerceAtLeast(0), StandardCharsets.ISO_8859_1).lowercase()
        p = (p + 1).coerceAtMost(frame.size)
        if (p >= frame.size) return null
        p++ // picture type
        if (encoding == 1 || encoding == 2) {
            while (p + 1 < frame.size && !(frame[p] == 0.toByte() && frame[p + 1] == 0.toByte())) p += 2
            p = (p + 2).coerceAtMost(frame.size)
        } else {
            while (p < frame.size && frame[p] != 0.toByte()) p++
            p = (p + 1).coerceAtMost(frame.size)
        }
        if (p >= frame.size) return null
        val imageBytes = frame.copyOfRange(p, frame.size)
        if (!mime.startsWith("image/")) {
            mime = when {
                imageBytes.size >= 2 && imageBytes[0] == 0xFF.toByte() && imageBytes[1] == 0xD8.toByte() -> "image/jpeg"
                imageBytes.size >= 2 && imageBytes[0] == 0x89.toByte() && imageBytes[1] == 0x50.toByte() -> "image/png"
                imageBytes.size >= 2 && imageBytes[0] == 0x52.toByte() && imageBytes[1] == 0x49.toByte() -> "image/webp"
                else -> ""
            }
        }
        if (!mime.startsWith("image/") || imageBytes.size < 64) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > 1024) sample *= 2
        return BitmapFactory.decodeByteArray(
            imageBytes,
            0,
            imageBytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        )
    }

    private fun decodeId3Text(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val encoding = data[0].toInt() and 0xFF
        val payload = data.copyOfRange(1, data.size)
        val charset = when (encoding) {
            0 -> StandardCharsets.ISO_8859_1
            1 -> if (payload.size >= 2 && payload[0] == 0xFE.toByte() && payload[1] == 0xFF.toByte()) StandardCharsets.UTF_16BE else StandardCharsets.UTF_16LE
            2 -> StandardCharsets.UTF_16BE
            3 -> StandardCharsets.UTF_8
            else -> StandardCharsets.ISO_8859_1
        }
        return String(payload, charset).trim('\u0000', ' ', '\n', '\r')
    }

    private fun deUnsynchronise(source: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(source.size)
        var i = 0
        while (i < source.size) {
            val b = source[i]
            out.write(b.toInt())
            if (b == 0xFF.toByte() && i + 1 < source.size && source[i + 1] == 0.toByte()) i++
            i++
        }
        return out.toByteArray()
    }

    private fun synchsafeInt(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0x7F) shl 21) or
            ((data[offset + 1].toInt() and 0x7F) shl 14) or
            ((data[offset + 2].toInt() and 0x7F) shl 7) or
            (data[offset + 3].toInt() and 0x7F)

    private fun int32(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 24) or
            ((data[offset + 1].toInt() and 0xFF) shl 16) or
            ((data[offset + 2].toInt() and 0xFF) shl 8) or
            (data[offset + 3].toInt() and 0xFF)

    fun extractAccent(bitmap: Bitmap): AccentPalette? {
        val sample = Bitmap.createScaledBitmap(bitmap, 48, 48, true)
        val bins = Array(12) { HueBin() }
        for (y in 0 until 48) for (x in 0 until 48) {
            val pixel = sample.getPixel(x, y)
            val (h, s, l) = rgbToHsl(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
            if (l < 0.14 || l > 0.90 || s < 0.16) continue
            val weight = s * (1.0 - abs(l - 0.52) * 1.6)
            val index = floor(h / 30.0).toInt().coerceIn(0, 11)
            val radians = h * PI / 180.0
            bins[index].weight += weight
            bins[index].sin += sin(radians) * weight
            bins[index].cos += cos(radians) * weight
            bins[index].sat += s * weight
        }
        if (sample !== bitmap) sample.recycle()
        val best = bins.maxByOrNull { it.weight } ?: return null
        if (best.weight < 1.2) return null
        val hue = (atan2(best.sin, best.cos) * 180.0 / PI + 360.0) % 360.0
        val sat = (best.sat / best.weight).coerceIn(0.65, 0.92)
        val ar = hslToRgb(hue, sat, 0.54)
        val br = hslToRgb(hue + 18.0, min(0.95, sat + 0.05), 0.78)
        val cr = hslToRgb(hue + 12.0, min(0.88, sat), 0.92)
        return AccentPalette(
            ar, br, cr,
            floatArrayOf(
                (br[0] * 0.75f + ar[0] * 0.25f) / 255f,
                (br[1] * 0.75f + ar[1] * 0.25f) / 255f,
                (br[2] * 0.75f + ar[2] * 0.25f) / 255f
            )
        )
    }

    private data class HueBin(var weight: Double = 0.0, var sin: Double = 0.0, var cos: Double = 0.0, var sat: Double = 0.0)

    private fun rgbToHsl(red: Int, green: Int, blue: Int): Triple<Double, Double, Double> {
        val r = red / 255.0; val g = green / 255.0; val b = blue / 255.0
        val hi = max(r, max(g, b)); val lo = min(r, min(g, b))
        val light = (hi + lo) * 0.5
        if (hi == lo) return Triple(0.0, 0.0, light)
        val d = hi - lo
        val saturation = if (light > 0.5) d / (2.0 - hi - lo) else d / (hi + lo)
        val hue = when (hi) {
            r -> (g - b) / d + if (g < b) 6.0 else 0.0
            g -> (b - r) / d + 2.0
            else -> (r - g) / d + 4.0
        } / 6.0
        return Triple(hue * 360.0, saturation, light)
    }

    private fun hslToRgb(hue: Double, saturation: Double, light: Double): IntArray {
        val h = ((hue % 360.0) + 360.0) % 360.0 / 360.0
        val q = if (light < 0.5) light * (1 + saturation) else light + saturation - light * saturation
        val p = 2 * light - q
        fun channel(t0: Double): Int {
            var t = t0
            if (t < 0) t += 1.0
            if (t > 1) t -= 1.0
            val value = when {
                t < 1.0 / 6.0 -> p + (q - p) * 6.0 * t
                t < 1.0 / 2.0 -> q
                t < 2.0 / 3.0 -> p + (q - p) * (2.0 / 3.0 - t) * 6.0
                else -> p
            }
            return (value * 255.0).roundToInt().coerceIn(0, 255)
        }
        return intArrayOf(channel(h + 1.0 / 3.0), channel(h), channel(h - 1.0 / 3.0))
    }

    fun createDefaultCover(
        size: Int = 1024,
        lightTypeface: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL),
        regularTypeface: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    ): Bitmap {
        val edge = 1024
        val bitmap = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val screenPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        }
        val base = LinearGradient(
            0f, 0f, edge.toFloat(), edge.toFloat(),
            intArrayOf(Color.rgb(4, 26, 32), Color.rgb(9, 43, 53), Color.rgb(20, 23, 36), Color.rgb(6, 10, 22)),
            floatArrayOf(0f, .32f, .62f, 1f), Shader.TileMode.CLAMP
        )
        paint.shader = base
        canvas.drawRect(0f, 0f, edge.toFloat(), edge.toFloat(), paint)

        // Approximate the HTML two-circle radial gradient with a broad field plus
        // a smaller offset core, preserving its teal focus and falloff.
        paint.shader = RadialGradient(
            edge * .18f, edge * .46f, edge * .48f,
            intArrayOf(Color.argb(0, 64, 218, 214), Color.argb(173, 64, 218, 214), Color.argb(87, 18, 118, 136), Color.argb(0, 6, 20, 28)),
            floatArrayOf(0f, .12f, .45f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, edge.toFloat(), edge.toFloat(), paint)
        paint.shader = RadialGradient(
            edge * .56f, edge * .50f, edge * .40f,
            intArrayOf(Color.argb(0, 244, 158, 108), Color.argb(158, 244, 158, 108), Color.argb(82, 198, 98, 84), Color.argb(0, 18, 12, 26)),
            floatArrayOf(0f, .12f, .40f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, edge.toFloat(), edge.toFloat(), paint)
        paint.shader = RadialGradient(
            edge * .84f, edge * .28f, edge * .42f,
            intArrayOf(Color.argb(0, 104, 96, 192), Color.argb(112, 104, 96, 192), Color.argb(56, 46, 56, 128), Color.argb(0, 6, 10, 22)),
            floatArrayOf(0f, .06f, .55f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, edge.toFloat(), edge.toFloat(), paint)
        paint.shader = null

        var seed = 4207L
        fun random(): Double {
            seed = (seed * 16807L) % 2147483647L
            return (seed - 1L).toDouble() / 2147483646.0
        }
        fun rand(): Float = random().toFloat()
        fun rgba(alpha: Double, red: Int, green: Int, blue: Int): Int =
            Color.argb((alpha.coerceIn(0.0, 1.0) * 255.0).roundToInt(), red, green, blue)

        canvas.save()
        repeat(36) { index ->
            val isLeft = index < 22
            val x = if (isLeft) rand() * edge * .44f else edge * .44f + rand() * edge * .52f
            val y = edge * .08f + rand() * edge * .84f
            val radius = 20f + rand() * 74f
            val color = if (isLeft) {
                if (index % 3 == 0) intArrayOf(148, 252, 244) else intArrayOf(42, 196, 204)
            } else {
                when (index % 3) {
                    0 -> intArrayOf(244, 162, 118)
                    1 -> intArrayOf(182, 112, 188)
                    else -> intArrayOf(78, 108, 210)
                }
            }
            val alpha = .07 + random() * .22
            val ink = paintColor(color)
            screenPaint.shader = RadialGradient(
                x, y, radius,
                intArrayOf(
                    rgba(alpha, Color.red(ink), Color.green(ink), Color.blue(ink)),
                    rgba(alpha, Color.red(ink), Color.green(ink), Color.blue(ink)),
                    rgba(alpha * .4, Color.red(ink), Color.green(ink), Color.blue(ink)),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, .08f, .68f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(x, y, radius, screenPaint)
        }

        val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            maskFilter = BlurMaskFilter(1.1f, BlurMaskFilter.Blur.NORMAL)
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.BUTT
        }
        repeat(120) {
            val x = rand() * edge
            val y = rand() * edge
            val len = 18f + rand() * 82f
            val alpha = if (x < edge * .44f) .06 + random() * .14 else .03 + random() * .08
            rainPaint.color = if (x < edge * .44f) rgba(alpha, 176, 248, 248) else rgba(alpha, 235, 212, 204)
            rainPaint.strokeWidth = .8f + rand() * 1.4f
            val dx = (rand() - .5f) * 3.5f
            canvas.drawLine(x, y, x + dx, y + len, rainPaint)
        }
        rainPaint.maskFilter = null

        val dropPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        repeat(170) {
            val x = rand() * edge
            val y = rand() * edge
            val radius = 1.2f + rand() * 4.2f
            val alpha = .08 + random() * .34
            dropPaint.color = if (x < edge * .46f) rgba(alpha, 202, 254, 252) else rgba(alpha * .7, 248, 220, 206)
            canvas.drawOval(
                x - radius * .82f, y - radius * 1.15f,
                x + radius * .82f, y + radius * 1.15f, dropPaint
            )
        }
        canvas.restore()

        paint.shader = RadialGradient(
            edge * .50f, edge * .50f, edge * .76f,
            intArrayOf(Color.TRANSPARENT, Color.argb(184, 2, 5, 12)),
            floatArrayOf(.18f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, edge.toFloat(), edge.toFloat(), paint)
        paint.shader = null
        paint.color = Color.argb(235, 245, 250, 255)
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = 44f
        paint.typeface = lightTypeface
        paint.setShadowLayer(18f, 0f, 0f, Color.argb(115, 0, 0, 0))
        drawSpacedText(canvas, paint, "MIDNIGHT", edge * .815f, 19f, edge * .5f)
        paint.color = Color.argb(214, 232, 240, 248)
        paint.textSize = 24f
        paint.typeface = regularTypeface
        drawSpacedText(canvas, paint, "ECHOES", edge * .870f, 14f, edge * .5f)
        paint.clearShadowLayer()

        val pixels = IntArray(edge * edge)
        bitmap.getPixels(pixels, 0, edge, 0, 0, edge, edge)
        for (i in pixels.indices) {
            val pixel = pixels[i]
            val noise = ((random() - .5) * 10.0).roundToInt()
            pixels[i] = Color.argb(
                Color.alpha(pixel),
                (Color.red(pixel) + noise).coerceIn(0, 255),
                (Color.green(pixel) + noise).coerceIn(0, 255),
                (Color.blue(pixel) + noise).coerceIn(0, 255)
            )
        }
        bitmap.setPixels(pixels, 0, edge, 0, 0, edge, edge)
        if (size == edge) return bitmap
        val scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    private fun paintColor(rgb: IntArray): Int = Color.rgb(rgb[0], rgb[1], rgb[2])

    private fun drawSpacedText(canvas: Canvas, paint: Paint, text: String, y: Float, gap: Float, centerX: Float) {
        val widths = text.map { paint.measureText(it.toString()) }
        val total = widths.sum() + gap * (text.length - 1)
        var x = centerX - total * .5f
        val metrics = paint.fontMetrics
        val centeredBaseline = y - (metrics.ascent + metrics.descent) * .5f
        text.forEachIndexed { index, char ->
            val width = widths[index]
            canvas.drawText(char.toString(), x + width * .5f, centeredBaseline, paint)
            x += width + gap
        }
    }
}
