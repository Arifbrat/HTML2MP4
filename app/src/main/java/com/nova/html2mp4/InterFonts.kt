package com.nova.html2mp4

import android.graphics.Typeface
import java.util.LinkedHashMap

/**
 * Android Chrome resolves Referans.html's system-ui fallback to the device sans-serif
 * family when the requested "Inter" family is not installed (the HTML has no @font-face).
 * The native renderer therefore uses the same Android system family and explicit CSS
 * weights, instead of loading the bundled Inter asset, for reference-video parity.
 *
 * The legacy filename is kept because scripts/validate_html.py checks this source path.
 */
internal data class AndroidSystemFontSpec(
    val family: String,
    val weight: Int
)

internal fun androidSystemFontSpec(weight: Int): AndroidSystemFontSpec {
    val safeWeight = weight.coerceIn(100, 900)
    val family = when {
        safeWeight <= 350 -> "sans-serif-light"
        safeWeight <= 450 -> "sans-serif"
        safeWeight <= 650 -> "sans-serif-medium"
        else -> "sans-serif"
    }
    return AndroidSystemFontSpec(family, safeWeight)
}

internal class ReferenceTypefaceSet internal constructor(
    createWeight: (Int) -> Typeface
) {
    val regular: Typeface by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        createWeight(400)
    }
    val medium: Typeface by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        createWeight(500)
    }
    val semiBold: Typeface by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        createWeight(600)
    }
    val bold: Typeface by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        createWeight(700)
    }
    val light: Typeface by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        createWeight(300)
    }
}

internal class ReferenceTypefaceLruCache<T : Any>(private val maxEntries: Int = 1) {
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

object ReferenceFonts {
    private val cache = ReferenceTypefaceLruCache<ReferenceTypefaceSet>(1)

    private fun createSystemTypeface(weight: Int): Typeface {
        val spec = androidSystemFontSpec(weight)
        val base = Typeface.create(spec.family, Typeface.NORMAL)
        return runCatching {
            // API 29+ numeric weight matches CSS font-weight more closely than style-only bold.
            Typeface.create(base, spec.weight, false)
        }.getOrElse {
            val style = if (spec.weight >= 650) Typeface.BOLD else Typeface.NORMAL
            Typeface.create(spec.family, style)
        }
    }

    internal fun load(): ReferenceTypefaceSet = cache.getOrPut(0) {
        ReferenceTypefaceSet(::createSystemTypeface)
    }
}
