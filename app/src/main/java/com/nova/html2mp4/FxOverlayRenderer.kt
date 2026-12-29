package com.nova.html2mp4

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

private const val FX_TAU = 6.283185307179586
private fun fxFrac(value: Double): Double = value - kotlin.math.floor(value)

/**
 * Deterministic Android Canvas port of the supplied HTML I-04 and O-06 effects.
 * Particle locations are seeded once; every animated property is calculated from
 * the frame timestamp, so rendering the same timestamp always produces the same frame.
 */
class FxOverlayRenderer(private val fonts: InterTypefaceSet) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    private data class Particle(val x: Double, val y: Double, val phase: Double, val radius: Float, val speed: Double)
    private data class Spark(val angle: Double, val speed: Float, val size: Float, val life: Double, val phase: Double)

    private val motes: List<Particle> = (0 until 24).map { index ->
        Particle(
            fxFrac(sin(index * 19.31 + 1.7) * 43758.5),
            fxFrac(sin(index * 73.13 + 3.1) * 24634.6),
            index * 1.9,
            (1.0 + fxFrac(sin(index * 41.7 + 5.9) * 19532.1) * 2.2).toFloat(),
            .011 + fxFrac(sin(index * 12.3) * 9912.3) * .02
        )
    }
    private val sparks: List<Spark> = (0 until 18).map { index ->
        Spark(
            index / 18.0 * FX_TAU + (fxFrac(sin(index * 11.7) * 43758.0) - .5) * .22,
            (58.0 + fxFrac(sin(index * 37.9) * 24634.0) * 104.0).toFloat(),
            (1.4 + fxFrac(sin(index * 23.1) * 19532.1) * 2.1).toFloat(),
            .44 + fxFrac(sin(index * 17.3) * 12345.0) * .28,
            index * .37
        )
    }

    fun stageScaleAt(timeSec: Double, config: ExportConfig, sequenceDurationSec: Double): Float {
        if (config.fxIntroEnabled && timeSec < ExactTimeline.INTRO_DUR + ExactTimeline.INTRO_DISSOLVE_DUR) {
            return introStageScale(timeSec)
        }
        if (!config.fxIntroEnabled && timeSec < ExactTimeline.FALLBACK_INTRO_DUR) {
            return (.94 + .06 * exp5(inv(0.0, ExactTimeline.FALLBACK_INTRO_DUR, timeSec))).toFloat()
        }
        if (config.fxOutroEnabled) {
            val outroStart = max(0.0, sequenceDurationSec - ExactTimeline.OUTRO_DUR)
            if (timeSec >= outroStart) return outroStageScale(timeSec - outroStart)
        }
        return 1f
    }

    fun introStageScale(t: Double): Float {
        val x = inv(ExactTimeline.INTRO_OPEN_T, ExactTimeline.INTRO_DUR, t)
        return lerp(.94, 1.0, exp5(x)).toFloat()
    }

    fun outroStageScale(localTime: Double): Float {
        return lerp(1.0, .94, smoother(0.0, ExactTimeline.OUTRO_CLOSE_DUR, localTime)).toFloat()
    }

    fun drawIntro(
        canvas: Canvas,
        width: Int,
        height: Int,
        time: Double,
        config: ExportConfig,
        accent: Int,
        bright: Int,
        lrcMode: Boolean,
        drawPlayer: (Canvas) -> Unit
    ) {
        val dissolve = if (time <= ExactTimeline.INTRO_DUR) 1.0 else
            (1.0 - (time - ExactTimeline.INTRO_DUR) / ExactTimeline.INTRO_DISSOLVE_DUR).coerceIn(0.0, 1.0)
        val alpha = (dissolve * 255.0).toInt().coerceIn(0, 255)
        canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), alpha)

        val cx = width * .5f
        val cy = height * .5f
        val stageW = stageWidth(width, height, config.formatMode)
        val stageH = stageHeight(width, height, config.formatMode)
        val minStage = min(stageW, stageH)
        val gather = inv(0.0, ExactTimeline.INTRO_GATHER_T, time)
        val portal = portalRect(width, height, config, lrcMode)

        drawBackdrop(canvas, width, height, time, accent, bright, .25 + .75 * smoother(.55, .92, time))

        val atmosphere = pulse(ExactTimeline.INTRO_GATHER_T - .14, ExactTimeline.INTRO_GATHER_T + .42, time)
        if (atmosphere > .001) {
            val radius = max(8f, minStage * (.30f + (1.0 - atmosphere) * .24f).toFloat())
            fill.shader = RadialGradient(
                cx, cy, radius,
                intArrayOf(withAlpha(accent, atmosphere * .38), withAlpha(bright, atmosphere * .17), Color.TRANSPARENT),
                floatArrayOf(0f, .42f, 1f), Shader.TileMode.CLAMP
            )
            fill.xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
            canvas.drawCircle(cx, cy, radius, fill)
            fill.shader = null
            fill.xfermode = null
        }

        val orbFade = (1.0 - smoother(.72, 1.0, gather)) * smoother(0.0, .12, time)
        if (orbFade > .001) {
            drawOrbs(canvas, cx, cy, minStage, gather, orbFade, accent, bright, true)
            drawOrbs(canvas, cx, cy, minStage, gather, orbFade, accent, bright, false)
        }
        drawRings(canvas, width, height, cx, cy, minStage, time, accent, bright)

        val portalProgress = expEase(inv(ExactTimeline.INTRO_OPEN_T, ExactTimeline.INTRO_DUR, time))
        val diagonal = kotlin.math.hypot(width.toDouble(), height.toDouble())
        val base = max(1.0, min(portal.width().toDouble(), portal.height().toDouble()))
        val expansion = (portalProgress * diagonal / base * 1.28).toFloat()
        val open = RectF(
            cx - portal.width() * expansion * .5f,
            cy - portal.height() * expansion * .5f,
            cx + portal.width() * expansion * .5f,
            cy + portal.height() * expansion * .5f
        )
        val radius = portalRadius(portal, config) * max(1f, expansion)
        if (time >= ExactTimeline.INTRO_OPEN_T && open.width() > 1f && open.height() > 1f) {
            val cut = Path().apply { addRoundRect(open, radius, radius, Path.Direction.CW) }
            canvas.drawPath(cut, clear)
            canvas.save()
            canvas.clipPath(cut)
            canvas.scale(introStageScale(time), introStageScale(time), cx, cy)
            drawPlayer(canvas)
            canvas.restore()
            drawRim(canvas, open, radius, 1.0 - smoother(.58, 1.0, portalProgress), accent, bright)
        }
        canvas.restore()
    }

    fun drawOutro(
        canvas: Canvas,
        width: Int,
        height: Int,
        localTime: Double,
        config: ExportConfig,
        accent: Int,
        bright: Int,
        drawPlayer: (Canvas) -> Unit
    ) {
        val t = localTime.coerceIn(0.0, ExactTimeline.OUTRO_DUR)
        val cx = width * .5f
        val cy = height * .5f
        val close = smoother(0.0, ExactTimeline.OUTRO_CLOSE_DUR, t)
        val diagonal = kotlin.math.hypot(width.toDouble(), height.toDouble())
        val irisRadius = ((1.0 - close) * diagonal * .72).toFloat()
        drawBackdrop(canvas, width, height, t + 2.0, accent, bright, pulse(0.0, .60, t) * .45)

        canvas.save()
        if (irisRadius > 1f) {
            val iris = Path().apply { addCircle(cx, cy, irisRadius, Path.Direction.CW) }
            canvas.clipPath(iris)
            canvas.scale(outroStageScale(t), outroStageScale(t), cx, cy)
            drawPlayer(canvas)
        }
        canvas.restore()

        if (irisRadius > 1f) {
            line.color = withAlpha(bright, .78 * (1.0 - close))
            line.strokeWidth = 2.2f
            line.setShadowLayer(15f, 0f, 0f, withAlpha(accent, .78 * (1.0 - close)))
            canvas.drawCircle(cx, cy, irisRadius, line)
            line.clearShadowLayer()
        }

        val cap = capsule(width, height, config, t)
        drawCapsule(canvas, cap, t, config, accent, bright)
        drawRipples(canvas, cap, t, accent)
        drawSparks(canvas, cap, t, accent, bright)
        drawCta(canvas, cap, t, config.outroCta, bright)
        drawCursor(canvas, cap, t, accent, bright)
        val finalFade = smoother(3.30, ExactTimeline.OUTRO_DUR, t)
        if (finalFade > .001) {
            fill.color = withAlpha(Color.rgb(5, 8, 15), finalFade)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        }
    }

    private data class Capsule(
        val rect: RectF,
        val radius: Float,
        val inner: Float,
        val lens: Float,
        val buttonW: Float,
        val buttonRect: RectF,
        val scale: Float
    )

    private fun capsule(width: Int, height: Int, config: ExportConfig, t: Double): Capsule {
        val portrait = config.formatMode == VideoFormatMode.PORTRAIT_916
        val stageW = stageWidth(width, height, config.formatMode)
        val capW = if (portrait) min(stageW * .90f, 416f) else min(stageW * .64f, 580f)
        val capH = if (portrait) (capW * .175f).coerceIn(48f, 62f) else 62f
        val centerX = width * .5f
        val centerY = height * .5f - if (config.outroCta.isNotBlank()) if (portrait) 18f else 16f else 0f
        val capIn = spring(inv(.42, .94, t))
        val endFade = 1.0 - smoother(3.28, 3.75, t)
        val capScale = (lerp(.88, 1.0, capIn) * lerp(1.0, .97, 1.0 - endFade)).toFloat()
        val recoil = if (t in 2.28..2.54) sin(inv(2.28, 2.54, t) * PI) * 2.6 else 0.0
        val y = centerY + lerp(20.0, 0.0, capIn) .toFloat() + recoil.toFloat()
        val rect = RectF(centerX - capW * .5f, y - capH * .5f, centerX + capW * .5f, y + capH * .5f)
        val pad = max(5f, capH * .115f)
        val inner = capH - pad * 2f
        val buttonW = if (portrait) (capW * .33f).coerceIn(88f, 134f) else 148f
        val button = RectF(rect.right - pad - buttonW, rect.top + pad, rect.right - pad, rect.bottom - pad)
        return Capsule(rect, capH * .5f, inner, inner, buttonW, button, capScale)
    }

    private fun drawCapsule(canvas: Canvas, cap: Capsule, t: Double, config: ExportConfig, accent: Int, bright: Int) {
        val r = cap.rect
        val endFade = 1.0 - smoother(3.28, 3.75, t)
        val alpha = (endFade * smoother(.38, .64, t)).toFloat()
        if (alpha <= .005f) return
        canvas.save()
        canvas.translate(r.centerX(), r.centerY())
        canvas.scale(cap.scale, cap.scale)
        canvas.translate(-r.centerX(), -r.centerY())
        val tap = when {
            t in 2.26..2.33 -> lerp(1.0, .88, exp3(inv(2.26, 2.33, t)))
            t in 2.33..2.46 -> lerp(.88, 1.0, spring(inv(2.33, 2.46, t)))
            else -> 1.0
        }
        val click = 2.28
        val morph = smoother(click, click + .22, t)
        val schedules = typingTimes(config.outroHandle.ifBlank { "@midnight.vibes" })
        val typed = schedules.count { t >= it }
        val flash = typed > 0 && t - schedules[typed - 1] < .15 && typed < config.outroHandle.length

        canvas.save()
        canvas.scale(tap.toFloat(), tap.toFloat(), r.centerX(), r.centerY())
        fill.shader = LinearGradient(
            r.left, r.top, r.right, r.bottom,
            intArrayOf(Color.argb((225 * alpha).toInt(), 25, 36, 52), Color.argb((232 * alpha).toInt(), 10, 16, 28)),
            null, Shader.TileMode.CLAMP
        )
        fill.setShadowLayer(30f, 0f, 13f, Color.argb((160 * alpha).toInt(), 0, 0, 0))
        canvas.drawRoundRect(r, cap.radius, cap.radius, fill)
        fill.shader = null
        fill.clearShadowLayer()
        fill.shader = LinearGradient(0f, r.top, 0f, r.top + r.height() * .42f,
            intArrayOf(Color.argb((48 * alpha).toInt(), 255, 255, 255), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP)
        canvas.drawRect(r.left, r.top, r.right, r.top + r.height() * .42f, fill)
        fill.shader = null
        line.shader = LinearGradient(r.left, r.top, r.right, r.bottom,
            intArrayOf(withAlpha(bright, .54 * alpha), withAlpha(accent, .20 * alpha), withAlpha(bright, .30 * alpha)),
            null, Shader.TileMode.CLAMP)
        line.strokeWidth = 1.25f
        canvas.drawRoundRect(r, cap.radius, cap.radius, line)
        line.shader = null

        drawLens(canvas, r.left + cap.lens * .5f + r.height() * .115f, r.centerY(), cap.lens, bright, alpha, t)

        val handle = config.outroHandle.ifBlank { "@midnight.vibes" }
        fill.typeface = fonts.semiBold
        val textLeft = r.left + cap.lens + 24f
        val available = cap.buttonRect.left - textLeft - 8f
        fill.textSize = fitFont(handle, available, 18f, 10.5f)
        fill.color = withAlpha(Color.rgb(248, 251, 255), alpha.toDouble())
        fill.textAlign = Paint.Align.LEFT
        var x = textLeft
        for (index in 0 until min(typed, handle.length)) {
            val char = handle[index].toString()
            val local = exp5(inv(schedules[index], schedules[index] + .07, t))
            fill.color = withAlpha(if (char == "@") bright else Color.rgb(248, 251, 255), alpha * local)
            canvas.drawText(char, x, r.centerY() + fill.textSize * .34f, fill)
            x += fill.measureText(char)
        }
        if (t >= .70) {
            fill.color = withAlpha(bright, alpha * if (flash) 1.0 else if (sin(t * 6.2) > -.12) .94 else .12)
            fill.setShadowLayer(if (flash) 12f else 6f, 0f, 0f, withAlpha(accent, .9))
            canvas.drawRoundRect(x + 2f, r.centerY() - fill.textSize * .48f, x + 4f, r.centerY() + fill.textSize * .48f, 1f, 1f, fill)
            fill.clearShadowLayer()
        }

        val button = cap.buttonRect
        fill.shader = LinearGradient(button.left, button.top, button.right, button.bottom,
            intArrayOf(withAlpha(accent, alpha * (1.0 - morph)), withAlpha(bright, alpha * (1.0 - morph))),
            null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(button, button.height() * .5f, button.height() * .5f, fill)
        fill.shader = null
        if (morph > .001) {
            fill.color = withAlpha(accent, alpha * morph * .30)
            canvas.drawRoundRect(button, button.height() * .5f, button.height() * .5f, fill)
            line.color = withAlpha(bright, alpha * morph)
            line.strokeWidth = 1.5f
            line.setShadowLayer(10f, 0f, 0f, withAlpha(bright, alpha * morph * .45))
            canvas.drawRoundRect(button, button.height() * .5f, button.height() * .5f, line)
            line.clearShadowLayer()
        }
        fill.typeface = fonts.bold
        fill.textAlign = Paint.Align.CENTER
        if (morph < 1.0) {
            fill.textSize = fitFont(config.outroBtn, button.width() - 12f, 14f, 9f)
            fill.color = withAlpha(Color.rgb(5, 20, 30), alpha * (1.0 - morph))
            canvas.drawText("+ " + config.outroBtn, button.centerX(), button.centerY() + fill.textSize * .34f, fill)
        }
        if (morph > .001) {
            fill.textSize = fitFont(config.outroDoneBtn, button.width() - 26f, 13f, 8.5f)
            fill.color = withAlpha(Color.WHITE, alpha * morph)
            val checkWidth = 10f
            drawCheck(canvas, button.centerX() - fill.measureText(config.outroDoneBtn) * .5f - 8f,
                button.centerY(), checkWidth, inv(click + .03, click + .26, t), bright)
            canvas.drawText(config.outroDoneBtn, button.centerX() + 1f, button.centerY() + fill.textSize * .34f, fill)
        }
        canvas.restore()
        drawCaustic(canvas, r, t, accent, bright, alpha)
        canvas.restore()
    }

    private fun drawLens(canvas: Canvas, cx: Float, cy: Float, diameter: Float, bright: Int, alpha: Float, t: Double) {
        fill.color = withAlpha(Color.WHITE, alpha * .045)
        canvas.drawCircle(cx, cy, diameter * .5f, fill)
        line.color = withAlpha(bright, alpha * .30)
        line.strokeWidth = 1f
        canvas.drawCircle(cx, cy, diameter * .5f, line)
        val rad = diameter * .30f
        val pulse = 1f + .035f * sin(t * 9.0).toFloat()
        canvas.save()
        canvas.scale(pulse, pulse, cx, cy)
        line.color = withAlpha(bright, alpha * .95)
        line.strokeWidth = max(1.4f, diameter * .065f)
        canvas.drawCircle(cx - rad * .12f, cy - rad * .12f, rad, line)
        canvas.drawLine(cx + rad * .54f, cy + rad * .54f, cx + rad * 1.18f, cy + rad * 1.18f, line)
        canvas.restore()
    }

    private fun drawCaustic(canvas: Canvas, rect: RectF, t: Double, accent: Int, bright: Int, alpha: Float) {
        val progress = inv(2.60, 3.16, t)
        if (progress <= 0.0 || progress >= 1.0) return
        val center = lerp(rect.left - 90.0, rect.right + 90.0, exp3(progress)).toFloat()
        val width = 50f
        fill.shader = LinearGradient(center - width, 0f, center + width, 0f,
            intArrayOf(Color.TRANSPARENT, withAlpha(bright, alpha * .28), withAlpha(accent, alpha * .14), Color.TRANSPARENT),
            floatArrayOf(0f, .44f, .6f, 1f), Shader.TileMode.CLAMP)
        canvas.save()
        val clip = Path().apply { addRoundRect(rect, rect.height() * .5f, rect.height() * .5f, Path.Direction.CW) }
        canvas.clipPath(clip)
        canvas.skew(-.28f, 0f)
        canvas.drawRect(center - width, rect.top, center + width, rect.bottom, fill)
        canvas.restore()
        fill.shader = null
    }

    private fun drawRipples(canvas: Canvas, cap: Capsule, t: Double, accent: Int) {
        val specs = arrayOf(
            doubleArrayOf(0.0, .54, .95, 2.2),
            doubleArrayOf(.09, .64, .65, 1.5)
        )
        specs.forEach { spec ->
            val p = inv(2.28 + spec[0], 2.28 + spec[0] + spec[1], t)
            if (p <= 0.0 || p >= 1.0) return@forEach
            val e = exp3(p).toFloat()
            val rw = cap.buttonRect.width() * cap.scale + e * 76f
            val rh = cap.buttonRect.height() * cap.scale + e * 52f
            line.color = withAlpha(accent, (1.0 - p) * spec[2])
            line.strokeWidth = (spec[3] * (1.0 - p * .65)).toFloat()
            canvas.drawRoundRect(cap.buttonRect.centerX() - rw * .5f, cap.buttonRect.centerY() - rh * .5f,
                cap.buttonRect.centerX() + rw * .5f, cap.buttonRect.centerY() + rh * .5f,
                rh * .5f, rh * .5f, line)
        }
    }

    private fun drawSparks(canvas: Canvas, cap: Capsule, t: Double, accent: Int, bright: Int) {
        val age = t - 2.28
        if (age <= 0.0 || age >= .85) return
        sparks.forEach { item ->
            if (age >= item.life) return@forEach
            val p = age / item.life
            val distance = exp3(p) * item.speed
            val x = cap.buttonRect.centerX() + cos(item.angle).toFloat() * (cap.buttonRect.width() * .22f + distance.toFloat())
            val y = cap.buttonRect.centerY() + sin(item.angle).toFloat() * (cap.buttonRect.height() * .34f + distance.toFloat() * .72f) + (age * age * 76.0).toFloat()
            val color = if (item.phase.toInt() % 3 == 0) Color.WHITE else if (item.phase.toInt() % 3 == 1) bright else accent
            fill.color = withAlpha(color, (1.0 - p).pow(1.6))
            fill.setShadowLayer(7f, 0f, 0f, withAlpha(color, (1.0 - p) * .65))
            canvas.drawCircle(x, y, max(.5f, item.size * (1f - p.toFloat() * .55f)), fill)
            fill.clearShadowLayer()
        }
    }

    private fun drawCta(canvas: Canvas, cap: Capsule, t: Double, text: String, bright: Int) {
        if (text.isBlank()) return
        val alpha = smoother(1.48, 1.88, t) * (1.0 - smoother(3.28, 3.75, t))
        if (alpha <= .001) return
        fill.color = withAlpha(Color.rgb(232, 244, 255), alpha)
        fill.typeface = fonts.medium
        fill.textAlign = Paint.Align.CENTER
        fill.textSize = 13.5f
        val maxWidth = cap.rect.width() + 18f
        fill.textSize = fitFont(text, maxWidth, 13.5f, 10.5f)
        val rows = wrap(text, maxWidth, fill)
        val top = cap.rect.bottom + 31f
        val reveal = exp5(inv(1.48, 2.02, t)).toFloat()
        val barW = min(cap.rect.width() * .34f, 112f) * reveal
        line.shader = LinearGradient(cap.rect.centerX() - barW * .5f, top - 16f, cap.rect.centerX() + barW * .5f, top - 16f,
            intArrayOf(Color.TRANSPARENT, withAlpha(bright, alpha * .48), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        line.strokeWidth = 1.2f
        canvas.drawLine(cap.rect.centerX() - barW * .5f, top - 16f, cap.rect.centerX() + barW * .5f, top - 16f, line)
        line.shader = null
        rows.forEachIndexed { i, row -> canvas.drawText(row, cap.rect.centerX(), top + i * fill.textSize * 1.4f, fill) }
        fill.textAlign = Paint.Align.LEFT
    }

    private fun drawCursor(canvas: Canvas, cap: Capsule, t: Double, accent: Int, bright: Int) {
        val alpha = smoother(1.86, 2.02, t) * (1.0 - smoother(2.90, 3.16, t))
        if (alpha <= .005) return
        val startX = cap.buttonRect.centerX() + 50f
        val startY = cap.buttonRect.centerY() + 102f
        val endX = cap.buttonRect.centerX() + 8f
        val endY = cap.buttonRect.centerY() + 4f
        val x: Double
        val y: Double
        if (t < 2.22) {
            val p = expInOut(inv(1.86, 2.22, t))
            val q = 1.0 - p
            x = q.pow(3) * startX + 3*q*q*p*(startX-14) + 3*q*p*p*(endX+22) + p.pow(3)*endX
            y = q.pow(3) * startY + 3*q*q*p*(startY-46) + 3*q*p*p*(endY+24) + p.pow(3)*endY
        } else {
            val p = exp3(inv(2.74, 3.16, t))
            x = lerp(endX.toDouble(), endX + 44.0, p)
            y = lerp(endY.toDouble(), endY + 58.0, p)
        }
        val press = when {
            t in 2.26..2.33 -> lerp(1.0, .78, exp3(inv(2.26, 2.33, t)))
            t in 2.33..2.46 -> lerp(.78, 1.0, spring(inv(2.33, 2.46, t)))
            else -> 1.0
        }.toFloat()
        canvas.save()
        canvas.translate(x.toFloat(), y.toFloat())
        canvas.scale(press, press)
        val path = Path().apply {
            moveTo(0f, 0f); lineTo(0f, 20f); lineTo(5f, 15.6f); lineTo(8.5f, 23.2f)
            lineTo(11.4f, 21.8f); lineTo(8.1f, 14.4f); lineTo(14.2f, 14.4f); close()
        }
        fill.color = withAlpha(Color.WHITE, alpha)
        fill.setShadowLayer(12f, 0f, 4f, Color.argb(140, 0, 0, 0))
        canvas.drawPath(path, fill)
        fill.clearShadowLayer()
        line.color = withAlpha(Color.rgb(5, 11, 23), alpha)
        line.strokeWidth = 1.4f
        canvas.drawPath(path, line)
        canvas.restore()
    }

    private fun drawOrbs(canvas: Canvas, cx: Float, cy: Float, dimension: Float, progress: Double, alpha: Double,
                         accent: Int, bright: Int, back: Boolean) {
        for (i in 0 until 6) {
            val startPhase = if (back) FX_TAU / 12.0 else 0.0
            val direction = if (back) -1.0 else 1.0
            fun point(p: Double): Pair<Float, Float> {
                val radius = dimension * (if (back) .49f else .59f) * if (p < .16) exp3(p / .16).toFloat() else
                    (1.0 - expIn3((p - .16) / .84)).toFloat()
                val angle = i / 6.0 * FX_TAU + startPhase + direction * expInOut(p) * if (back) 1.85 else 2.25
                return Pair(cx + cos(angle).toFloat() * radius, cy + sin(angle).toFloat() * radius)
            }
            val tailP = max(0.0, progress - (.05 + .21 * sin(progress * PI)))
            val tail = point(tailP)
            val head = point(progress)
            if (progress > .015) {
                val path = Path()
                for (step in 0..14) {
                    val pt = point(lerp(tailP, progress, step / 14.0))
                    if (step == 0) path.moveTo(pt.first, pt.second) else path.lineTo(pt.first, pt.second)
                }
                line.shader = LinearGradient(tail.first, tail.second, head.first, head.second,
                    intArrayOf(Color.TRANSPARENT, withAlpha(accent, alpha * .4), withAlpha(if (back) accent else bright, alpha * .9)),
                    null, Shader.TileMode.CLAMP)
                line.strokeWidth = (if (back) 2.5f else 3.7f) * (1f - progress.toFloat() * .52f)
                canvas.drawPath(path, line)
                line.shader = null
            }
            val radius = (if (back) 4.2 else 5.6).toFloat() * (1f - progress.toFloat() * .52f)
            fill.shader = RadialGradient(head.first, head.second, radius * 3f,
                intArrayOf(withAlpha(if (back) accent else bright, alpha * .55), withAlpha(accent, alpha * .14), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP)
            canvas.drawCircle(head.first, head.second, radius * 3f, fill)
            fill.shader = null
            fill.color = withAlpha(if (back) accent else bright, alpha)
            canvas.drawCircle(head.first, head.second, max(.7f, radius), fill)
        }
    }

    private fun drawRings(canvas: Canvas, width: Int, height: Int, cx: Float, cy: Float, dimension: Float,
                          t: Double, accent: Int, bright: Int) {
        val definitions = arrayOf(
            doubleArrayOf(-.06, .98, 3.4, .92),
            doubleArrayOf(.08, 1.02, 2.2, .80),
            doubleArrayOf(.14, 1.12, 9.0, .26),
            doubleArrayOf(.25, 1.08, 1.4, .68)
        )
        val maximum = kotlin.math.hypot(width.toDouble(), height.toDouble()) * .68
        definitions.forEachIndexed { index, wave ->
            val p = inv(ExactTimeline.INTRO_GATHER_T + wave[0], ExactTimeline.INTRO_GATHER_T + wave[0] + wave[1], t)
            if (p <= 0.0 || p >= 1.0) return@forEachIndexed
            val radius = (dimension * .025 + exp3(p) * maximum).toFloat()
            val alpha = (1.0 - p).pow(1.25) * wave[3]
            line.shader = LinearGradient(cx-radius, cy-radius, cx+radius, cy+radius,
                intArrayOf(withAlpha(bright, alpha), withAlpha(accent, alpha*.55), withAlpha(bright, alpha*.9)),
                null, Shader.TileMode.CLAMP)
            line.strokeWidth = max(.7f, (wave[2] * (1.0 - p * .55)).toFloat())
            if (index != 2) line.setShadowLayer(14f, 0f, 0f, withAlpha(accent, alpha * .75))
            canvas.drawCircle(cx, cy, radius, line)
            line.clearShadowLayer()
            line.shader = null
        }
    }

    private fun drawBackdrop(canvas: Canvas, width: Int, height: Int, time: Double, accent: Int, bright: Int, boost: Double) {
        canvas.drawColor(Color.rgb(4, 7, 14))
        val diag = max(width, height).toFloat()
        fill.shader = RadialGradient(
            width * (.28 + sin(time * .46) * .14).toFloat(),
            height * (.28 + cos(time * .40) * .10).toFloat(),
            diag * (.56 + boost * .14).toFloat(),
            intArrayOf(withAlpha(accent, .25 + boost * .2), withAlpha(accent, .08), Color.TRANSPARENT),
            floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        fill.shader = RadialGradient(
            width * (.74 + cos(time * .42) * .14).toFloat(),
            height * (.72 + sin(time * .36) * .11).toFloat(),
            diag * (.52 + boost * .12).toFloat(),
            intArrayOf(withAlpha(bright, .18 + boost * .16), Color.TRANSPARENT),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        fill.shader = null
        motes.forEach { p ->
            val x = ((p.x + sin(time * .22 + p.phase) * .03) * width).toFloat()
            val y = ((((p.y - time * p.speed) % 1.0 + 1.0) % 1.0) * height).toFloat()
            val twinkle = .25 + .75 * (.5 + .5 * sin(time * 2.2 + p.phase)).pow(2.0)
            fill.color = withAlpha(if (p.radius > 2.2f) bright else accent, .24 * twinkle)
            canvas.drawCircle(x, y, p.radius, fill)
        }
        fill.shader = RadialGradient(width*.5f, height*.5f, diag*.80f,
            intArrayOf(Color.TRANSPARENT, Color.argb(185, 2, 4, 9)), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        fill.shader = null
    }

    private fun drawRim(canvas: Canvas, rect: RectF, radius: Float, alpha: Double, accent: Int, bright: Int) {
        if (alpha <= .008) return
        line.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(withAlpha(bright, .90*alpha), withAlpha(accent,.86*alpha), withAlpha(bright,.78*alpha)),
            null, Shader.TileMode.CLAMP)
        line.strokeWidth = 2.1f
        line.setShadowLayer(15f, 0f, 0f, withAlpha(accent, .7*alpha))
        canvas.drawRoundRect(rect, radius, radius, line)
        line.clearShadowLayer()
        line.shader = null
    }

    private fun drawCheck(canvas: Canvas, cx: Float, cy: Float, size: Float, progress: Double, color: Int) {
        if (progress <= .01) return
        val ax = cx - size*.45f
        val ay = cy + size*.04f
        val bx = cx - size*.12f
        val by = cy + size*.36f
        val dx = cx + size*.48f
        val dy = cy - size*.34f
        val path = Path().apply {
            moveTo(ax, ay)
            if (progress < .42) {
                val p = progress/.42
                lineTo(lerp(ax.toDouble(),bx.toDouble(),p).toFloat(), lerp(ay.toDouble(),by.toDouble(),p).toFloat())
            } else {
                lineTo(bx,by)
                val p = min(1.0,(progress-.42)/.58)
                lineTo(lerp(bx.toDouble(),dx.toDouble(),p).toFloat(), lerp(by.toDouble(),dy.toDouble(),p).toFloat())
            }
        }
        line.color = color
        line.strokeWidth = 2.2f
        canvas.drawPath(path,line)
    }

    private fun typingTimes(text: String): List<Double> {
        val weight = text.mapIndexed { i, c ->
            val jitter = .78 + (((i*37+13)%11)/11.0)*.44
            val charWeight = when(c) { ' ', '.', '_', '-' -> 1.36; '@' -> 1.15; else -> 1.0 }
            charWeight*jitter
        }
        val total = max(1e-4, weight.sum())
        var sum = 0.0
        val span = (text.length * .066).coerceIn(.50, .98)
        return weight.map { w -> sum += w; .80 + sum/total * span }
    }

    private fun portalRect(width: Int, height: Int, config: ExportConfig, lrc: Boolean): RectF {
        if (lrc) {
            val sw = stageWidth(width, height, config.formatMode)
            val sh = stageHeight(width, height, config.formatMode)
            val w = sw*.80f
            val h = sh * if (config.formatMode == VideoFormatMode.PORTRAIT_916) .58f else .64f
            return RectF(width*.5f-w*.5f,height*.5f-h*.5f,width*.5f+w*.5f,height*.5f+h*.5f)
        }
        val s = width/400f
        val w = if (config.formatMode == VideoFormatMode.PORTRAIT_916) min(width*.90f,440f*s) else min(width*.91f,height*2.08f*.82f)
        val h = if (config.formatMode == VideoFormatMode.PORTRAIT_916) min(height*.76f,w*1.28f) else w/2.08f
        val top = height*.5f-h*.5f-if(config.formatMode==VideoFormatMode.PORTRAIT_916) h*.04f else 0f
        return RectF(width*.5f-w*.5f,top,width*.5f+w*.5f,top+h)
    }

    private fun portalRadius(rect: RectF, config: ExportConfig): Float {
        val size = min(rect.width(),rect.height())
        return if(config.formatMode==VideoFormatMode.PORTRAIT_916) min(26f,max(16f,size*.046f)) else min(30f,max(12f,size*.02f))
    }

    private fun stageWidth(w:Int,h:Int,mode:VideoFormatMode):Float =
        if(mode==VideoFormatMode.PORTRAIT_916) min(w.toFloat(),h*9f/16f) else min(w.toFloat(),h*16f/9f)
    private fun stageHeight(w:Int,h:Int,mode:VideoFormatMode):Float =
        if(mode==VideoFormatMode.PORTRAIT_916) min(h.toFloat(),w*16f/9f) else min(h.toFloat(),w*9f/16f)

    private fun fitFont(text:String,maxWidth:Float,start:Float,minimum:Float):Float {
        var size=start
        fill.textSize=size
        while(size>minimum && fill.measureText(text)>maxWidth){ size-=.6f; fill.textSize=size }
        return max(minimum,size)
    }
    private fun wrap(text:String,maxWidth:Float,paint:Paint):List<String>{
        val words=text.trim().split(Regex("\\s+")).filter{it.isNotEmpty()}
        val rows=ArrayList<String>(); var current=""
        words.forEach { word ->
            val next=if(current.isEmpty()) word else current+" "+word
            if(current.isNotEmpty() && paint.measureText(next)>maxWidth){ rows+=current; current=word } else current=next
        }
        if(current.isNotEmpty()) rows+=current
        if(rows.size<=2)return rows
        return listOf(rows[0], rows.drop(1).joinToString(" ").let { fitText(it,maxWidth,paint) })
    }
    private fun fitText(text:String,width:Float,paint:Paint):String{
        var end=text.length
        while(end>1 && paint.measureText(text.substring(0,end)+"…")>width)end--
        return if(end==text.length) text else text.substring(0,end)+"…"
    }

    private fun inv(a:Double,b:Double,t:Double)=((t-a)/max(1e-5,b-a)).coerceIn(0.0,1.0)
    private fun smoother(a:Double,b:Double,t:Double):Double { val x=inv(a,b,t); return x*x*x*(x*(x*6-15)+10) }
    private fun pulse(a:Double,b:Double,t:Double):Double { val x=inv(a,b,t); return if(x<=0||x>=1) 0.0 else sin(x*PI) }
    private fun exp3(t:Double):Double=1-(1-t.coerceIn(0.0,1.0)).pow(3.0)
    private fun exp5(t:Double):Double=1-(1-t.coerceIn(0.0,1.0)).pow(5.0)
    private fun expIn3(t:Double)=t.coerceIn(0.0,1.0).pow(3.0)
    private fun expInOut(t:Double):Double {
        val x=t.coerceIn(0.0,1.0)
        return if(x<.5) 4*x*x*x else 1-(-2*x+2).pow(3.0)/2
    }
    private fun expEase(t:Double):Double {
        val x=t.coerceIn(0.0,1.0); if(x==0.0||x==1.0)return x
        return if(x<.5) 2.0.pow(20*x-10)*.5 else (2-2.0.pow(-20*x+10))*.5
    }
    private fun spring(t:Double):Double {
        val x=t.coerceIn(0.0,1.0); if(x==0.0||x==1.0)return x
        return 2.0.pow(-9.2*x)*sin((x*9.2-.75)*(2*PI/3))*(1-x*x)+1
    }
    private fun lerp(a:Double,b:Double,t:Double)=a+(b-a)*t
    private fun withAlpha(color:Int,alpha:Double)=Color.argb((alpha.coerceIn(0.0,1.0)*255).toInt(),Color.red(color),Color.green(color),Color.blue(color))

}
