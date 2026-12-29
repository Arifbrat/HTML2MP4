package com.nova.html2mp4

import android.content.Context
import android.graphics.Typeface

/** Bundled Inter variable font with real weight-axis selection on API 29+. */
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

        fun weight(value: Int, fallback: String): Typeface =
            runCatching { Typeface.create(inter, value, false) }
                .getOrElse { Typeface.create(fallback, Typeface.NORMAL) }

        return InterTypefaceSet(
            regular = weight(400, "sans-serif"),
            medium = weight(500, "sans-serif-medium"),
            semiBold = weight(600, "sans-serif"),
            bold = weight(700, "sans-serif"),
            light = weight(300, "sans-serif-light")
        )
    }
}
