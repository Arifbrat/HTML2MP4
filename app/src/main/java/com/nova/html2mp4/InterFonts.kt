package com.nova.html2mp4

import android.content.Context
import android.graphics.Typeface

/**
 * Bundled Inter variable face. Android's font manager resolves the variable
 * axes from the font file; the derived styles are kept as stable fallbacks
 * on vendors which expose only the default variable instance.
 */
data class InterTypefaceSet(
    val regular: Typeface,
    val medium: Typeface,
    val semiBold: Typeface,
    val bold: Typeface,
    val light: Typeface
)

object InterFonts {
    fun load(context: Context): InterTypefaceSet {
        val inter = runCatching {
            Typeface.createFromAsset(context.assets, "fonts/Inter[opsz,wght].ttf")
        }.getOrElse { Typeface.create("sans-serif", Typeface.NORMAL) }

        val regular = Typeface.create(inter, Typeface.NORMAL)
        val bold = Typeface.create(inter, Typeface.BOLD)
        val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val light = Typeface.create("sans-serif-light", Typeface.NORMAL)

        return InterTypefaceSet(
            regular = regular,
            medium = medium,
            semiBold = Typeface.create(inter, Typeface.BOLD),
            bold = bold,
            light = light
        )
    }
}
