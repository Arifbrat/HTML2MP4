package com.nova.html2mp4

import android.content.Context
import android.graphics.Typeface

/** Bundled Inter variable font with platform-safe weight fallbacks. */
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

        return InterTypefaceSet(
            regular = Typeface.create(inter, Typeface.NORMAL),
            medium = Typeface.create("sans-serif-medium", Typeface.NORMAL),
            semiBold = Typeface.create(inter, Typeface.BOLD),
            bold = Typeface.create(inter, Typeface.BOLD),
            light = Typeface.create("sans-serif-light", Typeface.NORMAL)
        )
    }
}
