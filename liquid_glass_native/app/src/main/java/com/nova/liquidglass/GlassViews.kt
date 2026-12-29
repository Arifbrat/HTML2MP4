package com.nova.liquidglass

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class LiquidGlassDrawable(
    private val accent: Int = Color.rgb(14, 165, 233),
    private val radiusPx: Float = 28f
) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boundsF = RectF()

    override fun draw(canvas: Canvas) {
        boundsF.set(bounds)
        val r = radiusPx
        fill.shader = LinearGradient(
            boundsF.left, boundsF.top, boundsF.right, boundsF.bottom,
            intArrayOf(Color.argb(222, 22, 31, 45), Color.argb(205, 8, 13, 23), withAlpha(accent, 54)),
            floatArrayOf(0f, .58f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(boundsF, r, r, fill)
        fill.shader = null

        val gloss = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, boundsF.top, 0f, boundsF.top + boundsF.height() * .42f,
                intArrayOf(Color.argb(42, 255, 255, 255), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        }
        canvas.save()
        val clip = android.graphics.Path().apply {
            addRoundRect(boundsF, r, r, android.graphics.Path.Direction.CW)
        }
        canvas.clipPath(clip)
        canvas.drawRect(boundsF.left, boundsF.top, boundsF.right, boundsF.top + boundsF.height() * .42f, gloss)
        canvas.restore()

        rim.color = Color.argb(104, 255, 255, 255)
        canvas.drawRoundRect(boundsF, r, r, rim)
        line.color = Color.argb(45, 190, 232, 255)
        line.strokeWidth = 1f
        canvas.drawLine(boundsF.left + r, boundsF.top + 1f, boundsF.right - r, boundsF.top + 1f, line)
    }

    override fun setAlpha(alpha: Int) { fill.alpha = alpha; rim.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { fill.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

    companion object {
        fun withAlpha(color: Int, alpha: Int): Int = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }
}

class EqualizerBarsView(context: android.content.Context) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    var playing: Boolean = false
        set(value) { field = value; invalidate() }
    var accent: Int = Color.rgb(156, 236, 255)
        set(value) { field = value; invalidate() }
    private var phase = 0f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val count = 5
        val gap = width * .09f
        val barW = (width - gap * (count - 1)) / count
        val mid = height / 2f
        p.color = accent
        for (i in 0 until count) {
            val hFactor = if (playing) .24f + .68f * (0.5f + 0.5f * sin(phase + i * 1.15f)) else floatArrayOf(.25f, .42f, .62f, .42f, .25f)[i]
            val h = max(3f, height * hFactor)
            val x = i * (barW + gap)
            canvas.drawRoundRect(x, mid - h / 2, x + barW, mid + h / 2, barW, barW, p)
        }
        if (playing) {
            phase += .18f
            postInvalidateOnAnimation()
        }
    }
}

/** Native Canvas replacement for the original intro/outro FX canvas. */
class SequenceOverlayView(context: android.content.Context) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    var phaseName: String = "idle"
        private set
    var progress: Float = 0f
        private set
    var handle: String = "@midnight.vibes"
    var followText: String = "İzlə"
    var doneText: String = "İzlənildi"
    var ctaText: String = "Yeni musiqilər üçün izləmədə qal"
    var accent: Int = Color.rgb(14, 165, 233)

    fun update(phase: String, value: Float) {
        phaseName = phase
        progress = value.coerceIn(0f, 1f)
        visibility = if (phase == "intro" || phase == "outro") VISIBLE else GONE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (phaseName == "idle") return
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val a = progress.coerceIn(0f, 1f)

        p.shader = RadialGradient(cx, cy, max(w, h) * .78f,
            intArrayOf(withAlpha(accent, 90), Color.argb(150, 4, 8, 18), Color.argb(245, 5, 8, 15)),
            floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, p)
        p.shader = null

        if (phaseName == "intro") {
            val count = 26
            for (i in 0 until count) {
                val seed = i * 2.39996
                val angle = seed + a * 3.7
                val radius = max(w, h) * (.46f * (1f - smooth(.08f, .82f, a)))
                val orbit = ((i % 5) + 1) / 6f
                val x = cx + cos(angle).toFloat() * radius * orbit
                val y = cy + sin(angle).toFloat() * radius * orbit
                val dot = (2.0 + (i % 4)).toFloat() * resources.displayMetrics.density
                p.color = if (i % 3 == 0) Color.WHITE else accent
                p.alpha = (210 * (1f - smooth(.72f, 1f, a))).toInt().coerceIn(0, 255)
                p.setShadowLayer(12f, 0f, 0f, accent)
                canvas.drawCircle(x, y, dot, p)
                p.clearShadowLayer()
            }
            val reveal = smooth(.42f, .86f, a)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.8f * resources.displayMetrics.density
            p.color = withAlpha(Color.WHITE, (150 * reveal).toInt())
            val ringR = min(w, h) * (.14f + .20f * reveal)
            canvas.drawCircle(cx, cy, ringR, p)
            p.style = Paint.Style.FILL
            p.textAlign = Paint.Align.CENTER
            p.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            p.textSize = 17f * resources.displayMetrics.scaledDensity
            p.color = Color.WHITE
            p.alpha = (255 * smooth(.62f, .96f, a)).toInt()
            canvas.drawText("LIQUID GLASS", cx, cy + min(w, h) * .26f, p)
            return
        }

        // O-06 closing capsule with typewriter handle, follow-to-followed morph and CTA.
        val appear = smooth(.04f, .26f, a)
        val fade = 1f - smooth(.88f, 1f, a)
        val capW = min(w * .88f, 430f * resources.displayMetrics.density)
        val capH = max(50f, min(64f, capW * .17f))
        val capY = cy - if (ctaText.isBlank()) 0f else 18f * resources.displayMetrics.density
        rect.set(cx - capW / 2, capY - capH / 2, cx + capW / 2, capY + capH / 2)
        p.alpha = (245 * appear * fade).toInt()
        p.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(Color.argb(235, 25, 36, 54), withAlpha(accent, 92)), null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, capH / 2, capH / 2, p)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.3f * resources.displayMetrics.density
        p.color = withAlpha(Color.WHITE, (155 * appear * fade).toInt())
        canvas.drawRoundRect(rect, capH / 2, capH / 2, p)
        p.style = Paint.Style.FILL

        val typeProgress = smooth(.10f, .65f, a)
        val charCount = (handle.length * typeProgress).toInt().coerceIn(0, handle.length)
        p.textAlign = Paint.Align.LEFT
        p.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
        p.textSize = min(18f * resources.displayMetrics.scaledDensity, capH * .31f)
        p.color = Color.WHITE
        p.alpha = (255 * appear * fade).toInt()
        val left = rect.left + capH * 1.08f
        canvas.drawText(handle.take(charCount), left, capY + p.textSize * .36f, p)

        val btnW = min(capW * .33f, 138f * resources.displayMetrics.density)
        val btnH = capH - 10f * resources.displayMetrics.density
        val morph = smooth(.61f, .72f, a)
        rect.set(cx + capW / 2 - btnW - 6f, capY - btnH / 2, cx + capW / 2 - 6f, capY + btnH / 2)
        p.color = if (morph < .5f) accent else withAlpha(accent, 160)
        p.alpha = (255 * appear * fade).toInt()
        canvas.drawRoundRect(rect, btnH / 2, btnH / 2, p)
        p.textAlign = Paint.Align.CENTER
        p.textSize = min(14f * resources.displayMetrics.scaledDensity, btnH * .34f)
        p.color = if (morph < .5f) Color.rgb(4, 18, 27) else Color.WHITE
        canvas.drawText(if (morph < .5f) "+ $followText" else "✓ $doneText", rect.centerX(), rect.centerY() + p.textSize * .35f, p)

        if (ctaText.isNotBlank() && a > .40f) {
            p.textAlign = Paint.Align.CENTER
            p.textSize = 13.5f * resources.displayMetrics.scaledDensity
            p.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
            p.color = Color.WHITE
            p.alpha = (220 * smooth(.40f, .55f, a) * fade).toInt()
            val maxWidth = w * .86f
            val lines = wrapText(ctaText, p, maxWidth)
            lines.take(2).forEachIndexed { index, line ->
                canvas.drawText(line, cx, capY + capH * .5f + (28f + index * 19f) * resources.displayMetrics.density, p)
            }
        }
    }

    private fun wrapText(value: String, paint: Paint, maxWidth: Float): List<String> {
        val result = ArrayList<String>()
        var current = ""
        value.split(Regex("\\s+")).forEach { word ->
            val test = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(test) <= maxWidth || current.isEmpty()) current = test
            else { result += current; current = word }
        }
        if (current.isNotEmpty()) result += current
        return result
    }

    private fun smooth(start: Float, end: Float, value: Float): Float {
        val x = ((value - start) / (end - start)).coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
}
