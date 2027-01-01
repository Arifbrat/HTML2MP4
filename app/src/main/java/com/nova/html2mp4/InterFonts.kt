package com.nova.html2mp4

import android.content.Context
import android.graphics.Typeface
import android.util.Log
import java.util.LinkedHashMap
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Inter variable font handles are lazy: requesting one weight does not allocate
 * the other four Typeface instances until their properties are actually used.
 */
class InterTypefaceSet internal constructor(
    createWeight: (Int, String) -> Typeface
) {
    val regular: Typeface by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        createWeight(400, "sans-serif")
    }
    val medium: Typeface by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        createWeight(500, "sans-serif-medium")
    }
    val semiBold: Typeface by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        createWeight(600, "sans-serif")
    }
    val bold: Typeface by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        createWeight(700, "sans-serif")
    }
    val light: Typeface by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        createWeight(300, "sans-serif-light")
    }
}

internal class InterFontLruCache<T : Any>(private val maxEntries: Int = 16) {
    private val entries = LinkedHashMap<Int, T>(16, 0.75f, true)

    init {
        require(maxEntries > 0)
    }

    @Synchronized
    fun getOrPut(key: Int, create: () -> T): T {
        entries[key]?.let { return it }
        val value = create()
        entries[key] = value
        while (entries.size > maxEntries) {
            val oldest = entries.entries.iterator()
            oldest.next()
            oldest.remove()
        }
        return value
    }

    @Synchronized
    fun size(): Int = entries.size
}

object InterFonts {
    private const val TAG = "HTML2MP4-InterFonts"
    private const val FONT_ASSET = "fonts/Inter[opsz,wght].ttf"
    private val cache = InterFontLruCache<InterTypefaceSet>(16)

    internal fun cacheKey(opticalSize: Float): Int {
        val finiteSize = opticalSize.takeIf { it.isFinite() } ?: 14f
        return finiteSize.coerceIn(14f, 32f).roundToInt()
    }

    fun load(context: Context, opticalSize: Float = 14f): InterTypefaceSet {
        val key = cacheKey(opticalSize)
        val appContext = context.applicationContext
        return cache.getOrPut(key) {
            val inter = runCatching {
                Typeface.createFromAsset(appContext.assets, FONT_ASSET)
            }.onFailure {
                Log.w(TAG, "Bundled Inter font could not be loaded; using system sans-serif.", it)
            }.getOrElse { Typeface.create("sans-serif", Typeface.NORMAL) }

            InterTypefaceSet { weight, fallback ->
                val settings = String.format(Locale.US, "'wght' %d, 'opsz' %d", weight, key)
                runCatching {
                    Typeface.Builder(appContext.assets, FONT_ASSET)
                        .setFontVariationSettings(settings)
                        .build()
                }.getOrElse { builderError ->
                    Log.w(TAG, "Typeface.Builder failed for bundled Inter; trying Typeface.create fallback.", builderError)
                    runCatching {
                        Typeface.create(inter, weight, false)
                    }.onFailure {
                        Log.w(TAG, "Inter weight fallback failed; using system $fallback.", it)
                    }.getOrElse {
                        Typeface.create(fallback, Typeface.NORMAL)
                    }
                }
            }
        }
    }
}
