package com.nova.html2mp4

import android.content.Context
import android.graphics.Typeface

/** Inter variable-font faces, frozen at the four UI weights used by the original HTML. */
data class InterTypefaceSet(
    val regular: Typeface,
    val medium: Typeface,
    val semiBold: Typeface,
    val bold: Typeface,
    val light: Typeface
)

object InterFonts {
    fun load(context: Context): InterTypefaceSet {
        fun face(weight: Int, fallback: Typeface): Typeface = runCatching {
            context.assets.open("fonts/Inter[opsz,wght].ttf").use { stream ->
                Typeface.Builder(stream)
                    .setFontVariationSettings("'wght' $weight, 'opsz' 14")
                    .build()
            }
        }.getOrDefault(fallback)

        return InterTypefaceSet(
            regular = face(400, Typeface.create("sans-serif", Typeface.NORMAL)),
            medium = face(500, Typeface.create("sans-serif-medium", Typeface.NORMAL)),
            semiBold = face(600, Typeface.create("sans-serif", Typeface.BOLD)),
            bold = face(700, Typeface.create("sans-serif", Typeface.BOLD)),
            light = face(300, Typeface.create("sans-serif-light", Typeface.NORMAL))
        )
    }
}
