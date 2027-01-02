package com.nova.html2mp4

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.lang.ref.WeakReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal fun defaultCoverVignetteGeometry(edge: Int): FloatArray {
    val size = edge.coerceAtLeast(1).toFloat()
    return floatArrayOf(size * 0.50f, size * 0.44f, size * 0.14f, size * 0.50f, size * 0.50f, size * 0.76f)
}

internal fun defaultCoverVignetteStopPositions(): FloatArray = floatArrayOf(0f, 1f)

internal fun applyDefaultCoverFilmGrain(pixels: IntArray, nextRandom: () -> Double) {
    for (index in pixels.indices) {
        val pixel = pixels[index]
        val noise = ((nextRandom() - 0.5) * 10.0).roundToInt()
        val red = (((pixel shr 16) and 0xFF) + noise).coerceIn(0, 255)
        val green = (((pixel shr 8) and 0xFF) + noise).coerceIn(0, 255)
        val blue = ((pixel and 0xFF) + noise).coerceIn(0, 255)
        pixels[index] = (pixel and -0x1000000) or (red shl 16) or (green shl 8) or blue
    }
}

fun openMediaInputStream(
    resolver: ContentResolver,
    uri: Uri,
    selectedMediaRoot: File? = null
): InputStream? {
    return when (uri.scheme) {
        "file" -> {
            val root = selectedMediaRoot
                ?: throw IllegalArgumentException("file:// media URI üçün selected-media kökü tələb olunur.")
            FileInputStream(resolveSelectedMediaFile(uri, root))
        }
        "content" -> resolver.openInputStream(uri)
        else -> throw IllegalArgumentException("Dəstəklənməyən media URI sxemi: ${uri.scheme}")
    }
}

internal fun isVideoMagicBytes(header: ByteArray): Boolean {
    val ftypBoxSize = if (header.size >= 4) {
        ((header[0].toLong() and 0xFF) shl 24) or ((header[1].toLong() and 0xFF) shl 16) or
            ((header[2].toLong() and 0xFF) shl 8) or (header[3].toLong() and 0xFF)
    } else 0L
    val hasFtyp = header.size >= 16 && ftypBoxSize >= 16L &&
        header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
        header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
    val ftypEnd = min(ftypBoxSize, header.size.toLong()).toInt()
    val imageBrands = setOf(
        "avif", "avis", "heic", "heix", "hevc", "hevx", "mif1", "msf1", "heif"
    )
    val videoBrands = setOf(
        "isom", "iso2", "iso3", "iso4", "iso5", "iso6", "mp41", "mp42",
        "avc1", "M4V ", "qt  ", "3gp4", "3gp5", "3gp6", "3g2a", "3g2b",
        "dash", "MSNV", "M4VP", "F4V ", "mp71", "cmfc", "cmfs"
    )
    val mp4 = if (hasFtyp) {
        fun brandAt(offset: Int): String =
            String(header, offset, 4, StandardCharsets.US_ASCII)
        val majorBrand = brandAt(8)
        val brands = buildList {
            add(majorBrand)
            var offset = 16
            while (offset + 4 <= ftypEnd) {
                add(brandAt(offset))
                offset += 4
            }
        }
        val containsImageBrand = brands.any { it in imageBrands }
        val containsVideoBrand = brands.any { it in videoBrands }
        !containsImageBrand && containsVideoBrand
    } else false
    val ebml = header.size >= 4 &&
        (header[0].toInt() and 0xFF) == 0x1A &&
        (header[1].toInt() and 0xFF) == 0x45 &&
        (header[2].toInt() and 0xFF) == 0xDF &&
        (header[3].toInt() and 0xFF) == 0xA3
    val avi = header.size >= 12 &&
        header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
        header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
        header[8] == 'A'.code.toByte() && header[9] == 'V'.code.toByte() &&
        header[10] == 'I'.code.toByte() && header[11] == ' '.code.toByte()
    return mp4 || ebml || avi
}

data class LyricLine(val timeSec: Double, val text: String)
internal data class LrcDocument(
    val lyrics: List<LyricLine> = emptyList(),
    val blankMarkers: List<Double> = emptyList(),
    val musicNoteMarkers: List<Double> = emptyList()
)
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
    private var accentBitmapRef = WeakReference<Bitmap>(null)
    private var accentPaletteCache: AccentPalette? = null
    private var accentCacheComputed = false

    internal const val MAX_LRC_BYTES = 2 * 1024 * 1024
    internal const val MAX_COVER_BYTES = 25L * 1024L * 1024L
    private const val MAX_LRC_LINES = 50_000
    private const val MAX_LRC_ENTRIES = 20_000
    private const val MAX_LRC_LINE_CHARS = 4_096
    private const val MAX_LRC_TIMESTAMPS_PER_LINE = 100
    private const val MAX_ID3_BYTES = 5 * 1024 * 1024
    private val timestamp = Regex("""\[(\d{1,3}):(\d{2})(?:([.:,])(\d{1,3}))?]""")
    private val inlineTimestamp = Regex("""<\d{1,3}:\d{2}(?:[.:,]\d{1,3})?>""")
    private val metaTag = Regex("""^\[[a-z]{1,8}:[^\]]*]$""", RegexOption.IGNORE_CASE)
    private val offsetTag = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val multiSpace = Regex("""\s{2,}""")
    // Only the exact ♪ row is an explicit request to show the native note animation.
    private const val INSTRUMENTAL_MARKER = "♪"

    fun readLrc(resolver: ContentResolver, uri: Uri, selectedMediaRoot: File? = null): List<LyricLine> =
        readLrcDocument(resolver, uri, selectedMediaRoot).lyrics

    internal fun readLrcDocument(
        resolver: ContentResolver,
        uri: Uri,
        selectedMediaRoot: File? = null
    ): LrcDocument {
        val bytes = openMediaInputStream(resolver, uri, selectedMediaRoot)?.use { input ->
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
        return parseLrcDocument(bytes)
    }

    fun parseLrc(bytes: ByteArray): List<LyricLine> = parseLrcDocument(bytes).lyrics

    internal fun parseLrcDocument(bytes: ByteArray): LrcDocument {
        require(bytes.size <= MAX_LRC_BYTES) { "LRC faylı 2 MB limitini keçir." }
        val text = decodeText(bytes)
        val offsetMs = offsetTag.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val result = ArrayList<LyricLine>()
        val blankMarkers = ArrayList<Double>() // Preserve empty LRC timestamp rows; they never trigger animation.\n        val musicNoteMarkers = ArrayList<Double>()
        var lineCount = 0
        for (rawLine in text.lineSequence()) {
            lineCount++
            require(lineCount <= MAX_LRC_LINES) {
                "LRC faylında sətir sayı $MAX_LRC_LINES limitini keçir."
            }
            require(rawLine.length <= MAX_LRC_LINE_CHARS) {
                "LRC faylında bir sətrin uzunluğu $MAX_LRC_LINE_CHARS simvol limitini keçir."
            }
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || metaTag.matches(trimmed)) continue
            val stamps = timestamp.findAll(rawLine)
                .take(MAX_LRC_TIMESTAMPS_PER_LINE + 1)
                .toList()
            require(stamps.size <= MAX_LRC_TIMESTAMPS_PER_LINE) {
                "LRC faylında bir sətir üçün timestamp sayı $MAX_LRC_TIMESTAMPS_PER_LINE limitini keçir."
            }
            if (stamps.isEmpty()) continue
            val lyric = multiSpace.replace(
                inlineTimestamp.replace(timestamp.replace(rawLine, ""), ""),
                " "
            ).trim()
            // Rows such as [01:51.940]♪ are vocal-free markers, not lyric text.
            val isInstrumentalMarker = lyric == INSTRUMENTAL_MARKER
            when {
                lyric.isEmpty() -> require(blankMarkers.size <= MAX_LRC_ENTRIES - stamps.size) {
                    "LRC faylında boş timestamp sayı $MAX_LRC_ENTRIES limitini keçir."
                }
                isInstrumentalMarker -> require(musicNoteMarkers.size <= MAX_LRC_ENTRIES - stamps.size) {
                    "LRC faylında musiqi marker sayı $MAX_LRC_ENTRIES limitini keçir."
                }
                else -> require(result.size <= MAX_LRC_ENTRIES - stamps.size) {
                    "LRC faylında lyric entry sayı $MAX_LRC_ENTRIES limitini keçir."
                }
            }
            for (match in stamps) {
                val minutes = match.groupValues[1].toLongOrNull() ?: continue
                val seconds = match.groupValues[2].toLongOrNull() ?: continue
                val fracStr = match.groupValues[4]
                val fractionSec = if (fracStr.isEmpty()) 0.0 else {
                    (fracStr.toLongOrNull() ?: 0L) / 10.0.pow(fracStr.length)
                }
                val time = max(0.0, (minutes * 60.0) + seconds + fractionSec + offsetMs / 1000.0)
                when {
                    lyric.isEmpty() -> blankMarkers += time
                    isInstrumentalMarker -> musicNoteMarkers += time
                    else -> result += LyricLine(time, lyric)
                }
            }
        }
        return LrcDocument(
            lyrics = result.sortedBy { it.timeSec },
            blankMarkers = blankMarkers.sorted(),
            musicNoteMarkers = musicNoteMarkers.sorted()
        )
    }

    private fun decodeText(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE).removePrefix("\uFEFF")
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE).removePrefix("\uFEFF")
        }
        val utf8 = String(bytes, StandardCharsets.UTF_8).removePrefix("\uFEFF")
        if ('\uFFFD' in utf8) {
            return runCatching { String(bytes, Charset.forName("windows-1254")).removePrefix("\uFEFF") }.getOrDefault(utf8)
        }
        return utf8
    }

    fun readId3(context: Context, uri: Uri): Id3Metadata {
        val bytes = openMediaInputStream(context.contentResolver, uri, File(context.filesDir, "selected-media"))?.use { input ->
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
        if (tagFlags and 0x40 != 0) {
            if (p + 4 > body.size) return Id3Metadata()
            val ext = if (major == 4) synchsafeInt(body, p) else int32(body, p)
            val step = if (major == 4) ext else ext + 4
            if (step < 0 || p + step > body.size) return Id3Metadata()
            p += step
        }

        var title: String? = null
        var artist: String? = null
        var cover: Bitmap? = null
        while (p + 10 <= body.size) {
            if (body[p] == 0.toByte()) break
            val id = String(body, p, 4, StandardCharsets.ISO_8859_1)
            val rawSize = if (major == 4) synchsafeInt(body, p + 4) else int32(body, p + 4)
            if (rawSize <= 0 || rawSize > body.size - p - 10) break
            val frameFlags = ((body[p + 8].toInt() and 0xFF) shl 8) or (body[p + 9].toInt() and 0xFF)
            var frame = body.copyOfRange(p + 10, p + 10 + rawSize)
            p += 10 + rawSize
            if (major == 3 && frameFlags and 0x00C0 != 0) continue
            if (major == 4 && frameFlags and 0x000C != 0) continue
            if (major == 4 && frameFlags and 0x0002 != 0) {
                frame = deUnsynchronise(frame)
            } else if (major == 4 && tagFlags and 0x80 != 0) {
                frame = deUnsynchronise(frame)
            }
            if (major == 4 && frameFlags and 0x0001 != 0) {
                if (frame.size < 4) continue
                frame = frame.copyOfRange(4, frame.size)
            }
            when (id) {
                "TIT2" -> if (title.isNullOrBlank() && frame.size > 1) title = decodeId3Text(frame)
                "TPE1" -> if (artist.isNullOrBlank() && frame.size > 1) artist = decodeId3Text(frame)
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
        var mime = String(frame, 1, (p - 1).coerceAtLeast(0), StandardCharsets.ISO_8859_1).trim().lowercase()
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
        return runCatching {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(imageBytes))
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                val ratio = min(1.0, 1024.0 / max(info.size.width, info.size.height).coerceAtLeast(1))
                decoder.setTargetSize(
                    max(1, (info.size.width * ratio).roundToInt()),
                    max(1, (info.size.height * ratio).roundToInt())
                )
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
            }
        }.getOrNull()
    }

    private fun decodeId3Text(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val encoding = data[0].toInt() and 0xFF
        var payload = data.copyOfRange(1, data.size)
        val charset = when (encoding) {
            0 -> StandardCharsets.ISO_8859_1
            1 -> {
                val isBe = payload.size >= 2 && payload[0] == 0xFE.toByte() && payload[1] == 0xFF.toByte()
                val hasBom = isBe || (payload.size >= 2 && payload[0] == 0xFF.toByte() && payload[1] == 0xFE.toByte())
                if (hasBom) payload = payload.copyOfRange(2, payload.size)
                if (isBe) StandardCharsets.UTF_16BE else StandardCharsets.UTF_16LE
            }
            2 -> {
                if (payload.size >= 2 && payload[0] == 0xFE.toByte() && payload[1] == 0xFF.toByte()) {
                    payload = payload.copyOfRange(2, payload.size)
                }
                StandardCharsets.UTF_16BE
            }
            3 -> StandardCharsets.UTF_8
            else -> StandardCharsets.ISO_8859_1
        }
        return String(payload, charset).replace("\u0000", "").trim()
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

    @Synchronized
    fun extractAccent(bitmap: Bitmap): AccentPalette? {
        if (accentCacheComputed && accentBitmapRef.get() === bitmap) {
            return accentPaletteCache
        }
        val sample = Bitmap.createScaledBitmap(bitmap, 48, 48, true)
        val palette = try {
            val pixels = IntArray(48 * 48)
            sample.getPixels(pixels, 0, 48, 0, 0, 48, 48)
            extractAccentFromPixels(pixels)
        } finally {
            if (sample !== bitmap && !sample.isRecycled) sample.recycle()
        }
        accentBitmapRef = WeakReference(bitmap)
        accentPaletteCache = palette
        accentCacheComputed = true
        return palette
    }

    internal fun extractAccentFromPixels(pixels: IntArray): AccentPalette? {
        require(pixels.size == 48 * 48) { "Accent palette requires a 48x48 sampled pixel buffer." }
        val bins = Array(12) { HueBin() }
        for (pixel in pixels) {
            val red = (pixel ushr 16) and 0xFF
            val green = (pixel ushr 8) and 0xFF
            val blue = pixel and 0xFF
            val (h, saturation, lightness) = rgbToHsl(red, green, blue)
            if (lightness < 0.14 || lightness > 0.90 || saturation < 0.16) continue
            val weight = saturation * (1.0 - abs(lightness - 0.52) * 1.6)
            val index = floor(h / 30.0).toInt().coerceIn(0, 11)
            val radians = h * PI / 180.0
            bins[index].weight += weight
            bins[index].sin += sin(radians) * weight
            bins[index].cos += cos(radians) * weight
            bins[index].sat += saturation * weight
        }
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

    private data class GradStop(val pos: Float, val pr: Float, val pg: Float, val pb: Float, val a: Float)

    private fun stop(pos: Float, r: Int, g: Int, b: Int, a: Float): GradStop =
        GradStop(pos, (r / 255f) * a, (g / 255f) * a, (b / 255f) * a, a)

    /** Exact HTML Canvas 2D two-circle radial gradient (circle 0 inside circle 1) with premultiplied SRC_OVER. */
    private fun blendTwoCircleRadial(
        pixels: IntArray,
        size: Int,
        x0: Double,
        y0: Double,
        r0: Double,
        x1: Double,
        y1: Double,
        r1: Double,
        stops: Array<GradStop>
    ) {
        val dx = x1 - x0
        val dy = y1 - y0
        val dr = r1 - r0
        val a = dx * dx + dy * dy - dr * dr
        if (a >= -1e-6) return
        val invA = 1.0 / a
        for (y in 0 until size) {
            val oy = y + 0.5 - y0
            val oy2 = oy * oy
            val rowOffset = y * size
            for (x in 0 until size) {
                val ox = x + 0.5 - x0
                val b = -(ox * dx + oy * dy + r0 * dr)
                val c = ox * ox + oy2 - r0 * r0
                val disc = b * b - a * c
                val rawT = if (disc <= 0.0) 0.0 else (-b - sqrt(disc)) * invA
                val t = rawT.coerceIn(0.0, 1.0).toFloat()

                var pr = stops[stops.lastIndex].pr
                var pg = stops[stops.lastIndex].pg
                var pb = stops[stops.lastIndex].pb
                var sa = stops[stops.lastIndex].a
                if (t <= stops[0].pos) {
                    pr = stops[0].pr; pg = stops[0].pg; pb = stops[0].pb; sa = stops[0].a
                } else {
                    for (i in 0 until stops.lastIndex) {
                        val s0 = stops[i]
                        val s1 = stops[i + 1]
                        if (t <= s1.pos) {
                            val u = (t - s0.pos) / max(1e-6f, s1.pos - s0.pos)
                            pr = s0.pr + (s1.pr - s0.pr) * u
                            pg = s0.pg + (s1.pg - s0.pg) * u
                            pb = s0.pb + (s1.pb - s0.pb) * u
                            sa = s0.a + (s1.a - s0.a) * u
                            break
                        }
                    }
                }
                if (sa <= 0.0005f) continue
                val dst = pixels[rowOffset + x]
                val invSa = 1f - sa
                val r = ((pr * 255f) + ((dst shr 16) and 0xFF) * invSa).roundToInt().coerceIn(0, 255)
                val g = ((pg * 255f) + ((dst shr 8) and 0xFF) * invSa).roundToInt().coerceIn(0, 255)
                val bl = ((pb * 255f) + (dst and 0xFF) * invSa).roundToInt().coerceIn(0, 255)
                pixels[rowOffset + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
            }
        }
    }

    fun createDefaultCover(
        size: Int = 1024,
        lightTypeface: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL),
        regularTypeface: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    ): Bitmap {
        val edge = size.coerceIn(256, 1024)
        val k = edge / 1024f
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
        paint.shader = null

        val pixels = IntArray(edge * edge)
        bitmap.getPixels(pixels, 0, edge, 0, 0, edge, edge)
        // Exact HTML two-circle radial glows (zero center hole)
        blendTwoCircleRadial(
            pixels, edge,
            edge * 0.14, edge * 0.44, 18.0 * k,
            edge * 0.18, edge * 0.46, edge * 0.48,
            arrayOf(
                stop(0.0f, 64, 218, 214, 0.68f),
                stop(0.45f, 18, 118, 136, 0.34f),
                stop(1.0f, 6, 20, 28, 0.0f)
            )
        )
        blendTwoCircleRadial(
            pixels, edge,
            edge * 0.56, edge * 0.52, 20.0 * k,
            edge * 0.56, edge * 0.50, edge * 0.40,
            arrayOf(
                stop(0.0f, 244, 158, 108, 0.62f),
                stop(0.40f, 198, 98, 84, 0.32f),
                stop(1.0f, 18, 12, 26, 0.0f)
            )
        )
        blendTwoCircleRadial(
            pixels, edge,
            edge * 0.86, edge * 0.24, 12.0 * k,
            edge * 0.84, edge * 0.28, edge * 0.42,
            arrayOf(
                stop(0.0f, 104, 96, 192, 0.44f),
                stop(0.55f, 46, 56, 128, 0.22f),
                stop(1.0f, 6, 10, 22, 0.0f)
            )
        )
        bitmap.setPixels(pixels, 0, edge, 0, 0, edge, edge)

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
            val radius = (20f + rand() * 74f) * k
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
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
            maskFilter = BlurMaskFilter(max(0.1f, (0.5f * 2.2f * k - 0.5f) / 0.57735f), BlurMaskFilter.Blur.NORMAL)
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.BUTT
        }
        repeat(120) {
            val x = rand() * edge
            val y = rand() * edge
            val len = (18f + rand() * 82f) * k
            val alpha = if (x < edge * .44f) .06 + random() * .14 else .03 + random() * .08
            rainPaint.color = if (x < edge * .44f) rgba(alpha, 176, 248, 248) else rgba(alpha, 235, 212, 204)
            rainPaint.strokeWidth = (.8f + rand() * 1.4f) * k
            val dx = (rand() - .5f) * 3.5f * k
            canvas.drawLine(x, y, x + dx, y + len, rainPaint)
        }
        rainPaint.maskFilter = null

        val dropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        }
        repeat(170) {
            val x = rand() * edge
            val y = rand() * edge
            val radius = (1.2f + rand() * 4.2f) * k
            val alpha = .08 + random() * .34
            dropPaint.color = if (x < edge * .46f) rgba(alpha, 202, 254, 252) else rgba(alpha * .7, 248, 220, 206)
            canvas.drawOval(
                x - radius * .82f, y - radius * 1.15f,
                x + radius * .82f, y + radius * 1.15f, dropPaint
            )
        }
        canvas.restore()

        // HTML two-circle vignette: inner focus at 50% x / 44% y, outer radius 76%.
        val vignettePixels = IntArray(edge * edge)
        bitmap.getPixels(vignettePixels, 0, edge, 0, 0, edge, edge)
        val vignette = defaultCoverVignetteGeometry(edge)
        val vignetteStops = defaultCoverVignetteStopPositions()
        blendTwoCircleRadial(
            vignettePixels, edge,
            vignette[0].toDouble(), vignette[1].toDouble(), vignette[2].toDouble(),
            vignette[3].toDouble(), vignette[4].toDouble(), vignette[5].toDouble(),
            arrayOf(
                stop(vignetteStops[0], 2, 5, 12, 0f),
                stop(vignetteStops[1], 2, 5, 12, 184f / 255f)
            )
        )
        bitmap.setPixels(vignettePixels, 0, edge, 0, 0, edge, edge)

        paint.color = Color.argb(235, 245, 250, 255)
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = 44f * k
        paint.typeface = lightTypeface
        val titleShadowRadius = cssBlurToSkiaRadius(18f, k)
        paint.setShadowLayer(titleShadowRadius, 0f, 0f, Color.argb(115, 0, 0, 0))
        drawSpacedText(canvas, paint, "MIDNIGHT", edge * .815f, 19f * k, edge * .5f)
        paint.color = Color.argb(214, 232, 240, 248)
        paint.textSize = 24f * k
        paint.typeface = regularTypeface
        drawSpacedText(canvas, paint, "ECHOES", edge * .870f, 14f * k, edge * .5f)
        paint.clearShadowLayer()

        val finalPixels = IntArray(edge * edge)
        bitmap.getPixels(finalPixels, 0, edge, 0, 0, edge, edge)
        applyDefaultCoverFilmGrain(finalPixels) { random() }
        bitmap.setPixels(finalPixels, 0, edge, 0, 0, edge, edge)

        return bitmap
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