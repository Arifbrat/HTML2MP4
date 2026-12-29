package com.nova.html2mp4

import android.content.Context
import android.graphics.Typeface
import java.nio.ByteBuffer

/** Inter variable font, exposed at the exact CSS weights used by the supplied player. */
data class InterTypefaceSet(
    val regular: Typeface,
    val medium: Typeface,
    val semiBold: Typeface,
    val bold: Typeface,
    val light: Typeface
)

object InterFonts {
    fun load(context: Context): InterTypefaceSet {
        val variable = runCatching {
            val bytes = context.assets.open("fonts/Inter[opsz,wght].ttf").use { it.readBytes() }
            val buffer = ByteBuffer.allocateDirect(bytes.size)
            buffer.put(bytes)
            buffer.flip()
            buffer.asReadOnlyBuffer()
        }.getOrNull()

        fun face(weight: Int, fallback: Typeface): Typeface {
            if (variable == null) return fallback
            return runCatching {
                Typeface.Builder(variable.asReadOnlyBuffer())
                    .setWeight(weight)
                    .setItalic(false)
                    .build()
            }.getOrDefault(fallback)
        }

        return InterTypefaceSet(
            regular = face(400, Typeface.create("sans-serif", Typeface.NORMAL)),
            medium = face(500, Typeface.create("sans-serif-medium", Typeface.NORMAL)),
            semiBold = face(600, Typeface.create("sans-serif", Typeface.BOLD)),
            bold = face(700, Typeface.create("sans-serif", Typeface.BOLD)),
            light = face(300, Typeface.create("sans-serif-light", Typeface.NORMAL))
        )
    }
}
