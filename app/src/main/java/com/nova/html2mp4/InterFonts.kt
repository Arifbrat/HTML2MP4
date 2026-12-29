package com.nova.html2mp4

import android.content.Context
import android.graphics.Typeface
import java.nio.ByteBuffer

/** Four Inter variable-font weights, with system typefaces as device fallbacks. */
data class InterTypefaceSet(
    val regular: Typeface,
    val medium: Typeface,
    val semiBold: Typeface,
    val bold: Typeface,
    val light: Typeface
)

object InterFonts {
    fun load(context: Context): InterTypefaceSet {
        val bytes = runCatching {
            context.assets.open("fonts/Inter[opsz,wght].ttf").use { it.readBytes() }
        }.getOrNull()

        fun variable(weight: Int, fallback: Typeface): Typeface {
            if (bytes == null) return fallback
            return runCatching {
                val buffer = ByteBuffer.allocateDirect(bytes.size)
                buffer.put(bytes)
                buffer.flip()
                Typeface.Builder(buffer)
                    .setFontVariationSettings("'wght' $weight, 'opsz' 14")
                    .build()
            }.getOrDefault(fallback)
        }

        return InterTypefaceSet(
            regular = variable(400, Typeface.create("sans-serif", Typeface.NORMAL)),
            medium = variable(500, Typeface.create("sans-serif-medium", Typeface.NORMAL)),
            semiBold = variable(600, Typeface.create("sans-serif", Typeface.BOLD)),
            bold = variable(700, Typeface.create("sans-serif", Typeface.BOLD)),
            light = variable(300, Typeface.create("sans-serif-light", Typeface.NORMAL))
        )
    }
}
