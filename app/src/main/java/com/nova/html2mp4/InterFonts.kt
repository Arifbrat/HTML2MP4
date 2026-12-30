package com.nova.html2mp4

import android.content.Context
import android.graphics.Typeface
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Bundled Inter variable font with explicit weight and optical-size axes.
 * Chromium's font-optical-sizing:auto changes opsz with the rendered CSS size;
 * each native renderer requests the logical size it primarily draws.
 */
data class InterTypefaceSet(
    val regular: Typeface,
    val medium: Typeface,
    val semiBold: Typeface,
    val bold: Typeface,
    val light: Typeface
)

internal fun <T : Any> cachedInterFontSet(
    cache: ConcurrentHashMap<Int, T>,
    key: Int,
    create: (Int) -> T
): T = cache.computeIfAbsent(key) { roundedKey -> create(roundedKey) }

object InterFonts {
    private const val FONT_ASSET = "fonts/Inter[opsz,wght].ttf"

    private val cache = ConcurrentHashMap<Int, InterTypefaceSet>()

    internal fun cacheKey(opticalSize: Float): Int =
        (opticalSize.coerceIn(6f, 72f) * 10f).roundToInt()

    fun load(context: Context, opticalSize: Float = 14f): InterTypefaceSet {
        val key = cacheKey(opticalSize)
        return cachedInterFontSet(cache, key) { roundedKey ->
            val opsz = roundedKey / 10f
            val inter = runCatching {
                Typeface.createFromAsset(context.applicationContext.assets, FONT_ASSET)
            }.getOrElse { Typeface.create("sans-serif", Typeface.NORMAL) }

            fun weight(value: Int, fallback: String): Typeface {
                val settings = String.format(Locale.US, "\"wght\" %d, \"opsz\" %.1f", value, opsz)
                return runCatching {
                    Typeface.Builder(context.applicationContext.assets, FONT_ASSET)
                        .setFontVariationSettings(settings)
                        .build()
                }.recoverCatching {
                    Typeface.create(inter, value, false)
                }.getOrElse {
                    Typeface.create(fallback, Typeface.NORMAL)
                }
            }

            InterTypefaceSet(
                regular = weight(400, "sans-serif"),
                medium = weight(500, "sans-serif-medium"),
                semiBold = weight(600, "sans-serif"),
                bold = weight(700, "sans-serif"),
                light = weight(300, "sans-serif-light")
            )
        }
    }
}
