package com.nova.html2mp4

import android.content.Context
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
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin

private const val FX_TAU = 6.283185307179586
private fun fxFrac(value: Double): Double = value - floor(value)

internal fun fxCodePointStrings(value: String): List<String> =
    value.codePoints().toArray().map { codePoint -> String(Character.toChars(codePoint)) }

internal fun fxTypingTimes(text: String): List<Double> {
    val chars = fxCodePointStrings(text)
    val weights = chars.mapIndexed { i, value ->
        val jitter = 0.78 + (((i * 37 + 13) % 11) / 11.0) * 0.44
        val charWeight = when (value) {
            " ", ".", "_", "-" -> 1.36
            "@" -> 1.15
            else -> 1.0
        }
        charWeight * jitter
    }
    val total = max(1e-4, weights.sum())
    var sum = 0.0
    val span = (chars.size * 0.066).coerceIn(0.50, 0.98)
    return weights.map { weight ->
        sum += weight
        0.80 + (sum / total) * span
    }
}

data class StageTransform(
    val scale: Float = 1f,
    val offsetYCss: Float = 0f,
    val alpha: Float = 1f,
    val blurPx: Float = 0f
)

internal fun fallbackIntroOffsetYCss(formatMode: VideoFormatMode, hasLrc: Boolean): Double =
    if (formatMode == VideoFormatMode.PORTRAIT_916 && !hasLrc) 12.0 else 10.0

internal fun fallbackIntroStageTransformAt(
    timeSec: Double,
    formatMode: VideoFormatMode,
    hasLrc: Boolean
): StageTransform {
    val progress = ExactTimeline.cubicBezier(
        timeSec / ExactTimeline.FALLBACK_INTRO_DUR, 0.18, 0.9, 0.26, 1.0
    )
    val offsetStart = fallbackIntroOffsetYCss(formatMode, hasLrc)
    return StageTransform(
        scale = (0.94 + 0.06 * progress).toFloat(),
        offsetYCss = (offsetStart * (1.0 - progress)).toFloat(),
        alpha = progress.toFloat(),
        blurPx = (10.0 * (1.0 - progress)).toFloat()
    )
}

internal fun resolveOutroStartAt(sequenceDurationSec: Double, timelineOutroStartAt: Double): Double =
    timelineOutroStartAt.takeIf {
        it.isFinite() && it >= 0.0 && it <= sequenceDurationSec
    } ?: max(0.0, sequenceDurationSec - ExactTimeline.OUTRO_DUR)

/**
 * Deterministic Android Canvas approximation of the supplied HTML I-04 and O-06 effects.
 * Uses the same logical CSS coordinate scale and reference timing/geometry. Android
 * Canvas rasterization, GPU blending, and blur kernels can still differ from Chromium,
 * so this renderer does not claim byte-for-byte or pixel-identical output.
 */
class FxOverlayRenderer(private val context: Context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val screenXfer = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    private fun setCssShadow(
        paint: Paint,
        radiusCss: Float,
        dxCss: Float,
        dyCss: Float,
        color: Int,
        cssScale: Float
    ) {
        val scale = cssScale.coerceAtLeast(0f)
        paint.setShadowLayer(
            cssBlurToSkiaRadius(radiusCss, scale),
            dxCss * scale,
            dyCss * scale,
            color
        )
    }

    private data class Particle(
        val x: Double,
        val y: Double,
        val radius: Float,
        val speed: Double,
        val phase: Double,
        val alt: Boolean
    )

    private data class Spark(
        val angle: Double,
        val speed: Float,
        val size: Float,
        val life: Double,
        val kind: Int
    )

    private data class StageBounds(
        val x: Float,
        val y: Float,
        val w: Float,
        val h: Float,
        val cx: Float,
        val cy: Float,
        val isVert: Boolean
    )

    private val motes: List<Particle> = (0 until 24).map { i ->
        Particle(
            x = fxFrac(sin(i * 19.31 + 1.7) * 43758.5),
            y = fxFrac(sin(i * 73.13 + 3.1) * 24634.6),
            radius = (0.75 + fxFrac(sin(i * 41.7 + 5.9) * 19532.1) * 1.5).toFloat(),
            speed = 0.011 + fxFrac(sin(i * 12.3) * 9912.3) * 0.02,
            phase = i * 1.9,
            alt = i % 3 == 0
        )
    }

    private val sparks: List<Spark> = (0 until 18).map { i ->
        Spark(
            angle = (i / 18.0) * FX_TAU + (fxFrac(sin(i * 11.7) * 43758.0) - 0.5) * 0.22,
            speed = (58.0 + fxFrac(sin(i * 37.9) * 24634.0) * 104.0).toFloat(),
            size = (1.4 + fxFrac(sin(i * 23.1) * 19532.0) * 2.1).toFloat(),
            life = 0.44 + fxFrac(sin(i * 17.3) * 12345.0) * 0.28,
            kind = i % 3
        )
    }

    fun stageTransformAt(
        timeSec: Double,
        config: ExportConfig,
        sequenceDurationSec: Double,
        outroStartAt: Double = max(0.0, sequenceDurationSec - ExactTimeline.OUTRO_DUR),
        hasLrc: Boolean = false
    ): StageTransform {
        if (config.fxIntroEnabled && timeSec < ExactTimeline.INTRO_DUR + ExactTimeline.INTRO_DISSOLVE_DUR) {
            return StageTransform(scale = introStageScale(timeSec))
        }
        if (!config.fxIntroEnabled && timeSec < ExactTimeline.FALLBACK_INTRO_DUR) {
            return fallbackIntroStageTransformAt(timeSec, config.formatMode, hasLrc)
        }
        val resolvedOutroStart = resolveOutroStartAt(sequenceDurationSec, outroStartAt)
        if (config.fxOutroEnabled && timeSec >= resolvedOutroStart) {
            return StageTransform(scale = outroStageScale(timeSec - resolvedOutroStart))
        }
        return StageTransform()
    }

    fun introStageScale(t: Double): Float {
        if (t >= ExactTimeline.INTRO_DUR) return 1f
        val x = inv(ExactTimeline.INTRO_OPEN_T, ExactTimeline.INTRO_DUR, t)
        return lerp(0.94, 1.0, exp5(x)).toFloat()
    }

    fun outroStageScale(localTime: Double): Float =
        lerp(1.0, 0.94, smoother(0.0, ExactTimeline.OUTRO_CLOSE_DUR, localTime)).toFloat()

    /**
     * Renders ONLY the I-04 FX overlay layer onto a clean transparent canvas.
     * Caller composites the resulting bitmap over the live scaled player with
     * opacity = ExactTimeline.introOpacity(timeSec).
     */
    fun drawIntro(
        canvas: Canvas,
        width: Int,
        height: Int,
        time: Double,
        config: ExportConfig,
        accent: Int,
        bright: Int,
        cream: Int,
        portalRectPx: RectF,
        portalRadiusPx: Float
    ) {
        val cssScale = min(width, height) / 360f
        if (cssScale <= 0f) return
        val fxW = width / cssScale
        val fxH = height / cssScale
        // During dissolve (2.15..2.41s), hold the final rendered intro frame at 2.15s.
        val t = time.coerceIn(0.0, ExactTimeline.INTRO_DUR)
        val sb = stageBounds(fxW, fxH, config.formatMode)
        val md = min(sb.w, sb.h)
        val cx = sb.cx
        val cy = sb.cy
        val energy = if (t >= ExactTimeline.INTRO_GATHER_T - 0.06) {
            exp(-max(0.0, t - ExactTimeline.INTRO_GATHER_T) * 3.8)
        } else 0.0

        canvas.save()
        canvas.scale(cssScale, cssScale)

        drawBackdrop(
            canvas, fxW, fxH, t, accent, bright,
            pulse(0.4, ExactTimeline.INTRO_GATHER_T, t) * 0.35 + energy * 0.90
        )

        val swellP = pulse(ExactTimeline.INTRO_GATHER_T - 0.14, ExactTimeline.INTRO_GATHER_T + 0.42, t)
        if (swellP > 0.01) {
            val rSw = max(8f, (md * (0.28 + (1.0 - swellP) * 0.22)).toFloat())
            fill.xfermode = screenXfer
            fill.color = Color.WHITE
            fill.shader = RadialGradient(
                cx, cy, rSw,
                intArrayOf(
                    withAlpha(accent, 0.36 * swellP),
                    withAlpha(accent, 0.36 * swellP),
                    withAlpha(bright, 0.18 * swellP),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.08f, 0.4664f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, rSw, fill)
            fill.color = Color.WHITE
            fill.shader = null
            fill.xfermode = null
        }

        val hitP = inv(0.0, ExactTimeline.INTRO_GATHER_T, t)
        if (hitP < 0.985) {
            val enterAl = smooth(0.0, 0.14, t)
            val dissolve = 1.0 - smooth(0.74, 0.98, hitP)
            drawOrbs(canvas, cx, cy, md, hitP, enterAl * dissolve, accent, bright, cream, true)
            drawOrbs(canvas, cx, cy, md, hitP, enterAl * dissolve, accent, bright, cream, false)
        }

        drawRings(canvas, fxW, fxH, cx, cy, md, t, accent, bright, cssScale)

        if (t >= ExactTimeline.INTRO_OPEN_T) {
            val op = inv(ExactTimeline.INTRO_OPEN_T, ExactTimeline.INTRO_DUR, t)
            val prCx = portalRectPx.centerX() / cssScale
            val prCy = portalRectPx.centerY() / cssScale
            val prW = portalRectPx.width() / cssScale
            val prH = portalRectPx.height() / cssScale
            val prRad = portalRadiusPx / cssScale
            val maxSc = hypot(fxW.toDouble(), fxH.toDouble()) / max(min(prW, prH).toDouble(), 1.0) * 1.28
            val sc = (expEase(op) * maxSc).toFloat()
            val pw = prW * sc
            val ph = prH * sc
            val px = prCx - pw * 0.5f
            val py = prCy - ph * 0.5f
            val prad = prRad * min(sc, 1.3f)
            if (pw > 1f && ph > 1f) {
                val rect = RectF(px, py, px + pw, py + ph)
                canvas.drawRoundRect(rect, prad, prad, clear)
                drawRim(canvas, rect, prad, 1.0 - smooth(0.58, 1.0, op), accent, bright, cssScale)
            }
        }

        canvas.restore()
    }

    private data class Capsule(
        val rect: RectF,
        val radius: Float,
        val pad: Float,
        val innerH: Float,
        val lensD: Float,
        val lensCx: Float,
        val btnW: Float,
        val btnX: Float,
        val btnCx: Float,
        val capCy: Float,
        val capSc: Float,
        val isVert: Boolean
    )

    /**
     * Renders ONLY the O-06 FX overlay layer onto a clean transparent canvas.
     * Caller composites the resulting bitmap over the live scaled player.
     */
    fun drawOutro(
        canvas: Canvas,
        width: Int,
        height: Int,
        localTime: Double,
        config: ExportConfig,
        accent: Int,
        bright: Int,
        cream: Int
    ) {
        val cssScale = min(width, height) / 360f
        if (cssScale <= 0f) return
        val fxW = width / cssScale
        val fxH = height / cssScale
        val t = localTime.coerceIn(0.0, ExactTimeline.OUTRO_DUR)
        val sb = stageBounds(fxW, fxH, config.formatMode)
        val cx = sb.cx
        val cy = sb.cy
        val closeP = smoother(0.0, ExactTimeline.OUTRO_CLOSE_DUR, t)
        val endFade = 1.0 - smoother(3.28, ExactTimeline.OUTRO_DUR, t)

        canvas.save()
        canvas.scale(cssScale, cssScale)

        drawBackdrop(canvas, fxW, fxH, t + 2.0, accent, bright, pulse(0.0, 0.60, t) * 0.40)

        if (closeP < 0.995) {
            val r = ((1.0 - closeP) * hypot(fxW.toDouble(), fxH.toDouble()) * 0.72).toFloat()
            if (r > 0.5f) {
                canvas.drawCircle(cx, cy, r, clear)
                val rimAlpha = smooth(0.05, 0.30, closeP) * (1.0 - smooth(0.88, 1.0, closeP))
                if (rimAlpha > 0.005) {
                    line.color = Color.WHITE
                    line.shader = null
                    line.style = Paint.Style.STROKE
                    line.color = withAlpha(bright, rimAlpha)
                    line.strokeWidth = 2.4f
                    setCssShadow(line, 16f, 0f, 0f, withAlpha(accent, 0.85 * rimAlpha), cssScale)
                    canvas.drawCircle(cx, cy, r, line)
                    line.clearShadowLayer()
                }
            }
        }

        val cap = buildCapsule(sb, t, config)
        drawCapsule(canvas, cap, t, config, accent, bright, cream, endFade, cssScale)
        drawRipples(canvas, cap, t, bright, endFade)
        drawSparks(canvas, cap, t, accent, bright, cssScale)
        drawCta(canvas, sb, cap, t, config.outroCta, bright, endFade, cssScale)
        drawCursor(canvas, cap, t, endFade, cssScale)

        val blk = smoother(3.30, ExactTimeline.OUTRO_DUR, t)
        if (blk > 0.002) {
            fill.color = Color.WHITE
            fill.shader = null
            fill.xfermode = null
            fill.color = withAlpha(Color.rgb(5, 8, 15), blk)
            canvas.drawRect(0f, 0f, fxW, fxH, fill)
        }

        canvas.restore()
    }

    private fun buildCapsule(sb: StageBounds, t: Double, config: ExportConfig): Capsule {
        val isVert = sb.isVert
        val ctaStr = config.outroCta.trim()
        val capIn = spring(inv(0.42, 0.94, t))
        val endFade = 1.0 - smoother(3.28, ExactTimeline.OUTRO_DUR, t)
        val clickT = 2.28
        val recoilY = if (t >= clickT && t < clickT + 0.26) {
            sin(inv(clickT, clickT + 0.26, t) * PI) * 2.6
        } else 0.0

        val capW = if (isVert) min(sb.w * 0.90f, 416f) else min(sb.w * 0.64f, 580f)
        val capH = if (isVert) (capW * 0.175f).coerceIn(48f, 62f) else 62f
        val pad = max(5f, round(capH * 0.115f))
        val innerH = capH - pad * 2f
        val lensD = innerH
        val btnW = if (isVert) (capW * 0.33f).coerceIn(88f, 134f) else 148f
        val capCy = sb.cy - (if (ctaStr.isNotEmpty()) if (isVert) 18f else 16f else 0f) +
            lerp(20.0, 0.0, capIn).toFloat() + recoilY.toFloat()
        val capX = sb.cx - capW * 0.5f
        val capY = capCy - capH * 0.5f
        val capRad = capH * 0.5f
        val capSc = (lerp(0.88, 1.0, capIn) * lerp(1.0, 0.97, 1.0 - endFade)).toFloat()
        val lensCx = capX + pad + lensD * 0.5f
        val btnX = capX + capW - pad - btnW
        val btnCx = btnX + btnW * 0.5f

        return Capsule(
            rect = RectF(capX, capY, capX + capW, capY + capH),
            radius = capRad,
            pad = pad,
            innerH = innerH,
            lensD = lensD,
            lensCx = lensCx,
            btnW = btnW,
            btnX = btnX,
            btnCx = btnCx,
            capCy = capCy,
            capSc = capSc,
            isVert = isVert
        )
    }

    private fun drawCapsule(
        canvas: Canvas,
        cap: Capsule,
        t: Double,
        config: ExportConfig,
        accent: Int,
        bright: Int,
        cream: Int,
        endFade: Double,
        cssScale: Float
    ) {
        val capAl = smooth(0.40, 0.64, t) * endFade
        if (capAl <= 0.01) return

        val handle = config.outroHandle.trim().ifEmpty { "@midnight.vibes" }
        val followLbl = config.outroBtn.trim().ifEmpty { "İzlə" }
        val doneLbl = config.outroDoneBtn.trim().ifEmpty { "İzlənildi" }
        val clickT = 2.28
        val btnTap = when {
            t >= clickT - 0.02 && t < clickT + 0.06 -> lerp(1.0, 0.88, exp3(inv(clickT - 0.02, clickT + 0.06, t)))
            t >= clickT + 0.06 && t < clickT + 0.34 -> lerp(0.88, 1.0, spring(inv(clickT + 0.06, clickT + 0.34, t)))
            else -> 1.0
        }
        val hoverP = if (t >= 2.14 && t < clickT) smooth(2.14, 2.25, t) else 0.0
        val btnMorph = smooth(clickT, clickT + 0.22, t)

        val handleCodePoints = fxCodePointStrings(handle)
        val keyTimes = fxTypingTimes(handle)
        val typedCount = keyTimes.count { t >= it }
        val done = typedCount >= handleCodePoints.size
        val lastKeyT = if (typedCount > 0) keyTimes[typedCount - 1] else 0.0
        val sinceKey = t - lastKeyT
        val typingFlash = sinceKey < 0.16 && !done
        val caretGlow = if (done) {
            if (sin((t - lastKeyT) * 6.4) > -0.15) 0.94 else 0.08
        } else {
            if (sinceKey < 0.14) 1.0 else 0.72
        }

        val r = cap.rect
        val cx = r.centerX()
        val capCy = cap.capCy
        val capW = r.width()
        val capH = r.height()
        val capRad = cap.radius

        canvas.save()
        canvas.translate(cx, capCy)
        canvas.scale(cap.capSc, cap.capSc)
        canvas.translate(-cx, -capCy)

        // Capsule aura
        fill.color = Color.WHITE
        fill.shader = RadialGradient(
            cx, capCy, capW * 0.68f,
            intArrayOf(
                withAlpha(accent, (0.24 + btnMorph * 0.12) * capAl),
                withAlpha(accent, (0.24 + btnMorph * 0.12) * capAl),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, (capH * 0.3f) / (capW * 0.68f), 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(cx - capW * 0.8f, capCy - capH * 1.4f, cx + capW * 0.8f, capCy + capH * 1.4f, fill)
        fill.color = Color.WHITE
        fill.shader = null

        // Main capsule background with shadow
        fill.color = Color.WHITE
        fill.shader = LinearGradient(
            r.left, r.top, r.right, r.bottom,
            intArrayOf(
                withAlpha(Color.rgb(26, 35, 50), 0.88 * capAl),
                withAlpha(Color.rgb(11, 16, 28), 0.90 * capAl),
                withAlpha(accent, 0.24 * capAl)
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        setCssShadow(fill, 34f, 0f, 14f, withAlpha(Color.BLACK, 0.62 * capAl), cssScale)
        canvas.drawRoundRect(r, capRad, capRad, fill)
        fill.color = Color.WHITE
        fill.shader = null
        fill.clearShadowLayer()

        // Top gloss + caustic sweep strictly clipped inside capsule
        val capClip = Path().apply { addRoundRect(r, capRad, capRad, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(capClip)
        fill.color = Color.WHITE
        fill.shader = LinearGradient(
            0f, r.top, 0f, r.top + capH * 0.45f,
            intArrayOf(withAlpha(Color.WHITE, 0.16 * capAl), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(r.left, r.top, r.right, r.top + capH * 0.45f, fill)
        fill.color = Color.WHITE
        fill.shader = null
        drawCaustic(canvas, r, capCy, t, cream, capAl)
        canvas.restore()

        // Capsule rim stroke
        line.style = Paint.Style.STROKE
        line.strokeWidth = 1.25f
        line.color = Color.WHITE
        line.shader = LinearGradient(
            r.left, r.top, r.right, r.bottom,
            intArrayOf(
                if (typingFlash) withAlpha(cream, 0.85 * capAl) else withAlpha(Color.WHITE, 0.44 * capAl),
                withAlpha(bright, (if (typingFlash) 0.65 else 0.24) * capAl),
                withAlpha(Color.WHITE, 0.18 * capAl)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(r, capRad, capRad, line)
        line.color = Color.WHITE
        line.shader = null

        // Search lens
        drawLens(canvas, cap.lensCx, capCy, cap.lensD, bright, capAl, typingFlash)

        // Typewriter handle
        val txtStartX = r.left + cap.pad + cap.lensD + if (cap.isVert) 9f else 13f
        val maxTW = (cap.btnX - if (cap.isVert) 8f else 12f) - txtStartX
        val handleStartSize = if (cap.isVert) 16f else 19f
        fill.typeface = InterFonts.load(context, handleStartSize).bold
        fill.textAlign = Paint.Align.LEFT
        var hPx = fitFont(handle, maxTW, handleStartSize, 9.2f)
        fill.textSize = hPx
        fill.typeface = InterFonts.load(context, hPx).bold
        while (fill.measureText(handle) > maxTW && hPx > 9.2f) {
            hPx = (hPx - 0.4f).coerceAtLeast(9.2f)
            fill.textSize = hPx
            fill.typeface = InterFonts.load(context, hPx).bold
        }
        val fm = fill.fontMetrics
        val textCenterOffset = -(fm.ascent + fm.descent) * 0.5f
        var runX = txtStartX
        for (i in 0 until min(typedCount, handleCodePoints.size)) {
            val ch = handleCodePoints[i]
            val cw = fill.measureText(ch)
            val pop = exp5(((t - keyTimes[i]) / 0.065).coerceIn(0.0, 1.0))
            fill.color = withAlpha(
                if (ch == "@") bright else Color.rgb(248, 252, 255),
                capAl * pop
            )
            canvas.drawText(ch, runX, capCy + textCenterOffset + lerp(4.5, 0.0, pop).toFloat() + 0.5f, fill)
            runX += cw
        }
        if (t >= 0.70) {
            val chH = hPx * 1.02f
            fill.color = withAlpha(if (typingFlash) Color.WHITE else bright, capAl * caretGlow)
            setCssShadow(
                fill, (if (typingFlash) 14f else 8f), 0f, 0f,
                withAlpha(accent, 0.95 * capAl * caretGlow), cssScale
            )
            canvas.drawRoundRect(
                runX + 2.2f, capCy - chH * 0.5f,
                runX + 4.4f, capCy + chH * 0.5f,
                1.1f, 1.1f, fill
            )
            fill.clearShadowLayer()
        }

        // Action button
        val btnScale = (btnTap * (1.0 + hoverP * 0.03)).toFloat()
        canvas.save()
        canvas.translate(cap.btnCx, capCy)
        canvas.scale(btnScale, btnScale)
        val bx0 = -cap.btnW * 0.5f
        val by0 = -cap.innerH * 0.5f
        val bRad = cap.innerH * 0.5f
        val bRect = RectF(bx0, by0, bx0 + cap.btnW, by0 + cap.innerH)

        if (btnMorph < 0.99) {
            fill.color = Color.WHITE
            fill.shader = LinearGradient(
                bRect.left, bRect.top, bRect.right, bRect.bottom,
                intArrayOf(
                    withAlpha(accent, capAl * (1.0 - btnMorph) * (0.96 + hoverP * 0.04)),
                    withAlpha(bright, capAl * (1.0 - btnMorph) * 0.96)
                ),
                null, Shader.TileMode.CLAMP
            )
            setCssShadow(
                fill, 18f, 0f, 0f,
                withAlpha(accent, capAl * (0.45 + hoverP * 0.25) * (1.0 - btnMorph)), cssScale
            )
            canvas.drawRoundRect(bRect, bRad, bRad, fill)
            fill.color = Color.WHITE
            fill.shader = null
            fill.clearShadowLayer()
        }
        if (btnMorph > 0.01) {
            fill.color = withAlpha(accent, capAl * 0.24 * btnMorph)
            canvas.drawRoundRect(bRect, bRad, bRad, fill)
            line.strokeWidth = 1.55f
            line.color = withAlpha(bright, capAl * 0.92 * btnMorph)
            setCssShadow(line, 12f, 0f, 0f, withAlpha(bright, capAl * 0.45 * btnMorph), cssScale)
            canvas.drawRoundRect(bRect, bRad, bRad, line)
            line.clearShadowLayer()
        }
        line.strokeWidth = 1f
        line.color = withAlpha(Color.WHITE, capAl * lerp(0.36, 0.16, btnMorph))
        canvas.drawRoundRect(bRect, bRad, bRad, line)

        if (btnMorph < 0.99) {
            val preTxt = "+ $followLbl"
            fill.textAlign = Paint.Align.CENTER
            val preStartSize = if (cap.isVert) 12.4f else 14f
            fill.typeface = InterFonts.load(context, preStartSize).bold
            var prePx = fitFont(preTxt, cap.btnW - 14f, preStartSize, 8.8f)
            fill.textSize = prePx
            fill.typeface = InterFonts.load(context, prePx).bold
            while (fill.measureText(preTxt) > cap.btnW - 14f && prePx > 8.8f) {
                prePx = (prePx - 0.4f).coerceAtLeast(8.8f)
                fill.textSize = prePx
                fill.typeface = InterFonts.load(context, prePx).bold
            }
            val preFm = fill.fontMetrics
            val preOffset = -(preFm.ascent + preFm.descent) * 0.5f
            fill.color = withAlpha(Color.rgb(4, 18, 27), min(1.0, capAl) * (1.0 - btnMorph))
            canvas.drawText(preTxt, 0f, preOffset + lerp(0.0, -7.0, btnMorph).toFloat() + 0.5f, fill)
        }
        if (btnMorph > 0.01) {
            val doneAlpha = min(1.0, capAl) * btnMorph
            val doneStartSize = if (cap.isVert) 11.8f else 13.5f
            fill.typeface = InterFonts.load(context, doneStartSize).bold
            var donePx = fitFont(doneLbl, cap.btnW - 26f, doneStartSize, 8.6f)
            fill.textSize = donePx
            fill.typeface = InterFonts.load(context, donePx).bold
            while (fill.measureText(doneLbl) > cap.btnW - 26f && donePx > 8.6f) {
                donePx = (donePx - 0.4f).coerceAtLeast(8.6f)
                fill.textSize = donePx
                fill.typeface = InterFonts.load(context, donePx).bold
            }
            val doneFm = fill.fontMetrics
            val doneOffset = -(doneFm.ascent + doneFm.descent) * 0.5f
            val tw = fill.measureText(doneLbl) + 16f
            val sy = lerp(7.0, 0.0, btnMorph).toFloat()
            drawCheck(
                canvas,
                -tw * 0.5f + 4.5f,
                sy,
                if (cap.isVert) 8.8f else 10.5f,
                inv(clickT + 0.03, clickT + 0.26, t),
                withAlpha(cream, doneAlpha)
            )
            fill.textAlign = Paint.Align.LEFT
            fill.color = withAlpha(Color.rgb(246, 252, 255), doneAlpha)
            canvas.drawText(doneLbl, -tw * 0.5f + 16f, sy + doneOffset + 0.5f, fill)
        }

        canvas.restore()
        canvas.restore()
    }

    private fun drawLens(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        diameter: Float,
        bright: Int,
        alpha: Double,
        typingFlash: Boolean
    ) {
        val lR = diameter * 0.5f
        fill.color = Color.WHITE
        fill.shader = null
        fill.color = withAlpha(Color.WHITE, 0.07 * alpha)
        canvas.drawCircle(cx, cy, lR, fill)
        line.strokeWidth = 1f
        line.color = withAlpha(bright, (if (typingFlash) 0.62 else 0.28) * alpha)
        canvas.drawCircle(cx, cy, lR, line)

        val icS = if (typingFlash) 1.12f else 1.0f
        val mr = lR * 0.31f
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(icS, icS)
        line.strokeWidth = max(1.8f, lR * 0.105f)
        line.color = withAlpha(bright, 0.96 * alpha)
        canvas.drawCircle(-mr * 0.25f, -mr * 0.25f, mr, line)
        canvas.drawLine(mr * 0.45f, mr * 0.45f, mr * 1.12f, mr * 1.12f, line)
        canvas.restore()
    }

    private fun drawCaustic(
        canvas: Canvas,
        rect: RectF,
        capCy: Float,
        t: Double,
        cream: Int,
        alpha: Double
    ) {
        val caustP = inv(2.60, 3.16, t)
        if (caustP <= 0.0 || caustP >= 1.0) return
        val sx = lerp(rect.left - 90.0, rect.right + 90.0, expInOut(caustP)).toFloat()
        val capH = rect.height()
        canvas.save()
        canvas.translate(sx, capCy)
        canvas.skew(-0.32f, 0f)
        fill.color = Color.WHITE
        fill.shader = LinearGradient(
            -44f, 0f, 44f, 0f,
            intArrayOf(Color.TRANSPARENT, withAlpha(cream, 0.34 * alpha), Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(-44f, -capH, 44f, capH, fill)
        fill.color = Color.WHITE
        fill.shader = null
        canvas.restore()
    }

    private fun drawRipples(canvas: Canvas, cap: Capsule, t: Double, bright: Int, endFade: Double) {
        val clickT = 2.28
        if (t < clickT) return
        val specs = arrayOf(
            doubleArrayOf(0.0, 0.54, 0.95, 2.2),
            doubleArrayOf(0.09, 0.64, 0.65, 1.5)
        )
        specs.forEach { spec ->
            val p = inv(clickT + spec[0], clickT + spec[0] + spec[1], t)
            if (p <= 0.0 || p >= 1.0) return@forEach
            val e = exp3(p).toFloat()
            val rw = cap.btnW * cap.capSc + e * 76f
            val rh = cap.innerH * cap.capSc + e * 52f
            line.color = Color.WHITE
            line.shader = null
            line.color = withAlpha(bright, (1.0 - p) * spec[2] * endFade)
            line.strokeWidth = (spec[3] * (1.0 - p * 0.65)).toFloat()
            canvas.drawRoundRect(
                cap.btnCx - rw * 0.5f, cap.capCy - rh * 0.5f,
                cap.btnCx + rw * 0.5f, cap.capCy + rh * 0.5f,
                rh * 0.5f, rh * 0.5f, line
            )
        }
    }

    private fun drawSparks(canvas: Canvas, cap: Capsule, t: Double, accent: Int, bright: Int, cssScale: Float) {
        val age = t - 2.28
        if (age <= 0.0 || age >= 0.85) return
        fill.color = Color.WHITE
        fill.shader = null
        sparks.forEach { item ->
            if (age >= item.life) return@forEach
            val u = age / item.life
            val d = exp3(u) * item.speed
            val x = cap.btnCx + cos(item.angle).toFloat() * (cap.btnW * 0.22f + d.toFloat())
            val y = cap.capCy + sin(item.angle).toFloat() * (cap.innerH * 0.34f + d.toFloat() * 0.72f) +
                (age * age * 76.0).toFloat()
            val al = (1.0 - u).pow(1.6)
            val rad = max(0.5f, item.size * (1f - u.toFloat() * 0.55f))
            val color = when (item.kind) {
                0 -> Color.WHITE
                1 -> bright
                else -> accent
            }
            fill.color = withAlpha(color, al)
            setCssShadow(fill, 7f, 0f, 0f, withAlpha(color, al * 0.75), cssScale)
            canvas.drawCircle(x, y, rad, fill)
            fill.clearShadowLayer()
        }
    }

    private fun drawCta(
        canvas: Canvas,
        sb: StageBounds,
        cap: Capsule,
        t: Double,
        text: String,
        bright: Int,
        endFade: Double,
        cssScale: Float
    ) {
        val clean = text.trim()
        if (clean.isEmpty() || t < 1.48) return
        val cIn = exp5(inv(1.48, 2.02, t))
        val cAl = smooth(1.48, 1.88, t) * endFade
        if (cAl <= 0.01) return

        val cx = sb.cx
        val maxW = min(sb.w * 0.88f, cap.rect.width() + 18f)
        fill.textAlign = Paint.Align.CENTER
        var fPx = if (sb.isVert) 13.5f else 14.5f
        var lines: List<String> = emptyList()
        fill.typeface = InterFonts.load(context, fPx).semiBold
        while (fPx >= 10.5f) {
            fill.textSize = fPx
            fill.typeface = InterFonts.load(context, fPx).semiBold
            lines = wrap(clean, maxW, fill)
            val widest = lines.maxOfOrNull { fill.measureText(it) } ?: 0f
            if (widest <= maxW) break
            fPx -= 0.6f
        }
        fPx = max(10.5f, fPx)
        fill.typeface = InterFonts.load(context, fPx).semiBold
        fill.textSize = fPx

        val baseY = cap.capCy + cap.rect.height() * 0.5f + 32f + lerp(12.0, 0.0, cIn).toFloat()
        val dw = min(cap.rect.width() * 0.34f, 112f) * cIn.toFloat()
        fill.color = Color.WHITE
        fill.shader = LinearGradient(
            cx - dw * 0.5f, baseY - 17f, cx + dw * 0.5f, baseY - 17f,
            intArrayOf(Color.TRANSPARENT, withAlpha(bright, 0.45 * cAl), Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(cx - dw * 0.5f, baseY - 17f, cx + dw * 0.5f, baseY - 15.8f, fill)
        fill.color = Color.WHITE
        fill.shader = null

        val fm = fill.fontMetrics
        val middleOffset = -(fm.ascent + fm.descent) * 0.5f
        fill.color = withAlpha(Color.rgb(234, 244, 254), 0.92 * cAl)
        setCssShadow(fill, 12f, 0f, 0f, withAlpha(Color.BLACK, 0.65 * cAl), cssScale)
        lines.forEachIndexed { idx, row ->
            canvas.drawText(row, cx, baseY + idx * (fPx * 1.42f) + middleOffset, fill)
        }
        fill.clearShadowLayer()
        fill.textAlign = Paint.Align.LEFT
    }

    private fun drawCursor(canvas: Canvas, cap: Capsule, t: Double, endFade: Double, cssScale: Float) {
        val curAl = smooth(1.86, 2.02, t) * (1.0 - smooth(2.90, 3.16, t)) * endFade
        if (curAl <= 0.01) return
        val clickT = 2.28
        val sx = cap.btnCx + 50f
        val sy = cap.capCy + 102f
        val tx = cap.btnCx + 9f
        val ty = cap.capCy + 4f
        val x: Double
        val y: Double
        if (t < 2.22) {
            val u = expInOut(inv(1.86, 2.22, t))
            val iu = 1.0 - u
            x = iu * iu * iu * sx + 3 * iu * iu * u * (sx - 14) + 3 * iu * u * u * (tx + 22) + u * u * u * tx
            y = iu * iu * iu * sy + 3 * iu * iu * u * (sy - 46) + 3 * iu * u * u * (ty + 24) + u * u * u * ty
        } else {
            val ex = expIn3(inv(2.74, 3.16, t))
            x = lerp(tx.toDouble(), tx + 44.0, ex)
            y = lerp(ty.toDouble(), ty + 58.0, ex)
        }
        val cSc = when {
            t >= clickT - 0.02 && t < clickT + 0.05 -> lerp(1.0, 0.78, exp3(inv(clickT - 0.02, clickT + 0.05, t)))
            t >= clickT + 0.05 && t < clickT + 0.18 -> lerp(0.78, 1.0, spring(inv(clickT + 0.05, clickT + 0.18, t)))
            else -> 1.0
        }.toFloat()

        canvas.save()
        canvas.translate(x.toFloat(), y.toFloat())
        canvas.scale(cSc, cSc)
        val path = Path().apply {
            moveTo(0f, 0f); lineTo(0f, 20f); lineTo(5f, 15.6f); lineTo(8.5f, 23.2f)
            lineTo(11.4f, 21.8f); lineTo(8.1f, 14.4f); lineTo(14.2f, 14.4f); close()
        }
        fill.color = Color.WHITE
        fill.shader = null
        fill.color = withAlpha(Color.rgb(248, 252, 255), curAl)
        setCssShadow(fill, 12f, 0f, 4f, withAlpha(Color.BLACK, 0.58 * curAl), cssScale)
        canvas.drawPath(path, fill)
        fill.clearShadowLayer()
        line.color = Color.WHITE
        line.shader = null
        line.color = withAlpha(Color.rgb(6, 12, 24), 0.88 * curAl)
        line.strokeWidth = 1.45f
        canvas.drawPath(path, line)
        canvas.restore()
    }

    private fun drawOrbs(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        dimension: Float,
        progress: Double,
        alpha: Double,
        accent: Int,
        bright: Int,
        cream: Int,
        back: Boolean
    ) {
        val col = if (back) accent else bright
        val r0 = if (back) 4.4 else 5.8
        val r1 = if (back) 2.0 else 2.6
        val lw = if (back) 2.5 else 3.7
        val op = if (back) 0.68 else 0.96
        val al = alpha * op
        if (al <= 0.01) return

        for (i in 0 until 6) {
            val startPhase = if (back) FX_TAU / 12.0 else 0.0
            val direction = if (back) -1.0 else 1.0
            fun point(p: Double): Pair<Float, Float> {
                val maxR = dimension * if (back) 0.50f else 0.60f
                val radius = maxR * if (p < 0.16) {
                    lerp(0.85, 1.0, exp3(p / 0.16)).toFloat()
                } else {
                    (1.0 - expIn3((p - 0.16) / 0.84)).toFloat()
                }
                val angle = (i / 6.0) * FX_TAU + startPhase + direction * expInOut(p) * if (back) 1.85 else 2.25
                return Pair(cx + cos(angle).toFloat() * radius, cy + sin(angle).toFloat() * radius)
            }

            val tailP = max(0.0, progress - (0.05 + 0.21 * sin(progress * PI)))
            val tail = point(tailP)
            val head = point(progress)
            if (progress > 0.015) {
                val path = Path()
                for (step in 0..14) {
                    val pt = point(lerp(tailP, progress, step / 14.0))
                    if (step == 0) path.moveTo(pt.first, pt.second) else path.lineTo(pt.first, pt.second)
                }
                line.color = Color.WHITE
                line.shader = LinearGradient(
                    tail.first, tail.second, head.first, head.second,
                    intArrayOf(Color.TRANSPARENT, withAlpha(accent, al * 0.42), withAlpha(col, al * 0.90)),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                line.strokeWidth = lerp(lw, lw * 0.48, progress).toFloat()
                canvas.drawPath(path, line)
                line.color = Color.WHITE
                line.shader = null
            }

            val orbR = max(0.8f, lerp(r0, r1, expIn3(progress)).toFloat())
            fill.color = Color.WHITE
            fill.shader = RadialGradient(
                head.first, head.second, orbR * 3.0f,
                intArrayOf(withAlpha(col, al * 0.55), withAlpha(accent, al * 0.16), Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(head.first, head.second, orbR * 3.0f, fill)
            fill.color = Color.WHITE
            fill.shader = null
            fill.color = withAlpha(col, al * 0.98)
            canvas.drawCircle(head.first, head.second, orbR, fill)
            fill.color = withAlpha(cream, al * if (back) 0.35 else 0.65)
            canvas.drawCircle(head.first - orbR * 0.22f, head.second - orbR * 0.22f, orbR * 0.42f, fill)
        }
    }

    private fun drawRings(
        canvas: Canvas,
        width: Float,
        height: Float,
        cx: Float,
        cy: Float,
        dimension: Float,
        t: Double,
        accent: Int,
        bright: Int,
        cssScale: Float
    ) {
        data class RingSpec(
            val delay: Double,
            val dur: Double,
            val lw: Double,
            val col: Int,
            val a: Double,
            val rot: Boolean,
            val soft: Boolean
        )
        val specs = arrayOf(
            RingSpec(-0.06, 0.98, 3.4, bright, 0.92, rot = true, soft = false),
            RingSpec(0.08, 1.02, 2.2, accent, 0.80, rot = false, soft = false),
            RingSpec(0.14, 1.12, 14.0, accent, 0.22, rot = false, soft = true),
            RingSpec(0.25, 1.08, 1.4, bright, 0.68, rot = true, soft = false)
        )
        val maxR = hypot(width.toDouble(), height.toDouble()) * 0.68
        line.xfermode = screenXfer
        specs.forEachIndexed { idx, w ->
            val p = inv(ExactTimeline.INTRO_GATHER_T + w.delay, ExactTimeline.INTRO_GATHER_T + w.delay + w.dur, t)
            if (p <= 0.0 || p >= 1.0) return@forEachIndexed
            val radius = (dimension * 0.025 + exp3(p) * maxR).toFloat()
            val alpha = (1.0 - p).pow(if (w.soft) 1.5 else 1.25) * w.a
            if (w.rot && radius > 6f) {
                val ang = t * if (idx == 0) 2.4 else -1.8
                val dx = cos(ang).toFloat() * radius
                val dy = sin(ang).toFloat() * radius
                line.color = Color.WHITE
                line.shader = LinearGradient(
                    cx + dx, cy + dy, cx - dx, cy - dy,
                    intArrayOf(withAlpha(bright, alpha), withAlpha(accent, alpha * 0.55), withAlpha(bright, alpha * 0.90)),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
            } else {
                line.color = Color.WHITE
                line.shader = null
                line.color = withAlpha(w.col, alpha)
            }
            line.strokeWidth = max(0.7f, (w.lw * (1.0 - p * 0.55)).toFloat())
            if (!w.soft) setCssShadow(line, 16f, 0f, 0f, withAlpha(accent, alpha * 0.85), cssScale)
            canvas.drawCircle(cx, cy, radius, line)
            line.clearShadowLayer()
            line.color = Color.WHITE
            line.shader = null
        }
        line.xfermode = null
    }

    private fun drawBackdrop(
        canvas: Canvas,
        width: Float,
        height: Float,
        time: Double,
        accent: Int,
        bright: Int,
        boost: Double
    ) {
        fill.color = Color.WHITE
        fill.shader = null
        fill.xfermode = null
        canvas.drawColor(Color.rgb(4, 7, 14))
        val md = max(width, height)
        val g1x = width * (0.28 + sin(time * 0.46) * 0.14).toFloat()
        val g1y = height * (0.28 + cos(time * 0.40) * 0.10).toFloat()
        fill.color = Color.WHITE
        fill.shader = RadialGradient(
            g1x, g1y, md * (0.56 + boost * 0.14).toFloat(),
            intArrayOf(withAlpha(accent, 0.28 + boost * 0.20), withAlpha(accent, 0.08), Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width, height, fill)

        val g2x = width * (0.74 + cos(time * 0.42) * 0.14).toFloat()
        val g2y = height * (0.72 + sin(time * 0.36) * 0.11).toFloat()
        fill.color = Color.WHITE
        fill.shader = RadialGradient(
            g2x, g2y, md * (0.52 + boost * 0.12).toFloat(),
            intArrayOf(withAlpha(bright, 0.18 + boost * 0.16), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width, height, fill)
        fill.color = Color.WHITE
        fill.shader = null

        motes.forEach { m ->
            val px = ((m.x + sin(time * 0.22 + m.phase) * 0.03) * width).toFloat()
            val py = ((((m.y - time * m.speed) % 1.0 + 1.0) % 1.0) * height).toFloat()
            val tw = 0.25 + 0.75 * (0.5 + 0.5 * sin(time * 2.2 + m.phase)).pow(2.0)
            fill.color = withAlpha(if (m.alt) bright else accent, 0.24 * tw)
            canvas.drawCircle(px, py, m.radius, fill)
        }

        val vigOuter = md * 0.80f
        val vigInnerStop = ((min(width, height) * 0.18f) / max(vigOuter, 1f)).coerceIn(0f, 0.9f)
        fill.color = Color.WHITE
        fill.shader = RadialGradient(
            width * 0.5f, height * 0.5f, vigOuter,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, withAlpha(Color.rgb(2, 4, 9), 0.74)),
            floatArrayOf(0f, vigInnerStop, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width, height, fill)
        fill.color = Color.WHITE
        fill.shader = null
    }

    private fun drawRim(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        alpha: Double,
        accent: Int,
        bright: Int,
        cssScale: Float
    ) {
        if (alpha <= 0.008) return
        line.style = Paint.Style.STROKE
        line.color = Color.WHITE
        line.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(withAlpha(bright, 0.90 * alpha), withAlpha(accent, 0.88 * alpha), withAlpha(bright, 0.82 * alpha)),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        line.strokeWidth = 2.1f
        setCssShadow(line, 16f, 0f, 0f, withAlpha(accent, 0.78 * alpha), cssScale)
        canvas.drawRoundRect(rect, radius, radius, line)
        line.clearShadowLayer()
        line.color = Color.WHITE
        line.shader = null
    }

    private fun drawCheck(canvas: Canvas, cx: Float, cy: Float, size: Float, progress: Double, color: Int) {
        if (progress <= 0.01) return
        val ax = cx - size * 0.45f
        val ay = cy + size * 0.04f
        val bx = cx - size * 0.12f
        val by = cy + size * 0.36f
        val dx = cx + size * 0.48f
        val dy = cy - size * 0.34f
        val path = Path().apply {
            moveTo(ax, ay)
            if (progress <= 0.42) {
                val p = progress / 0.42
                lineTo(lerp(ax.toDouble(), bx.toDouble(), p).toFloat(), lerp(ay.toDouble(), by.toDouble(), p).toFloat())
            } else {
                lineTo(bx, by)
                val p = min(1.0, (progress - 0.42) / 0.58)
                lineTo(lerp(bx.toDouble(), dx.toDouble(), p).toFloat(), lerp(by.toDouble(), dy.toDouble(), p).toFloat())
            }
        }
        line.color = Color.WHITE
        line.shader = null
        line.color = color
        line.strokeWidth = 2.1f
        canvas.drawPath(path, line)
    }

    private fun stageBounds(fxW: Float, fxH: Float, mode: VideoFormatMode): StageBounds {
        val isVert = mode == VideoFormatMode.PORTRAIT_916
        val w = if (isVert) min(fxW, fxH * 9f / 16f) else min(fxW, fxH * 16f / 9f)
        val h = if (isVert) min(fxH, fxW * 16f / 9f) else min(fxH, fxW * 9f / 16f)
        return StageBounds((fxW - w) * 0.5f, (fxH - h) * 0.5f, w, h, fxW * 0.5f, fxH * 0.5f, isVert)
    }

    private fun fitFont(text: String, maxWidth: Float, start: Float, minimum: Float): Float {
        var size = start
        fill.textSize = size
        while (size > minimum && fill.measureText(text) > maxWidth) {
            size -= 0.7f
            fill.textSize = size
        }
        return max(minimum, size)
    }

    private fun wrap(text: String, maxWidth: Float, paint: Paint): List<String> {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val rows = ArrayList<String>()
        var current = ""
        var index = 0
        while (index < words.size) {
            val w = words[index]
            val test = if (current.isEmpty()) w else "$current $w"
            if (paint.measureText(test) <= maxWidth || current.isEmpty()) {
                current = test
                index++
            } else {
                if (rows.size == 1) {
                    current += " " + words.subList(index, words.size).joinToString(" ")
                    break
                }
                rows += current
                current = w
                index++
            }
        }
        if (current.isNotEmpty()) rows += current
        return rows
    }

    private fun inv(a: Double, b: Double, t: Double) = ((t - a) / max(1e-5, b - a)).coerceIn(0.0, 1.0)
    private fun smooth(a: Double, b: Double, t: Double): Double =
        MotionMath.smoothStep(a, b, t)

    private fun smoother(a: Double, b: Double, t: Double): Double =
        MotionMath.smootherStep(a, b, t)
    private fun pulse(a: Double, b: Double, t: Double): Double {
        val x = inv(a, b, t)
        return if (x <= 0.0 || x >= 1.0) 0.0 else sin(x * PI)
    }
    private fun exp3(t: Double): Double = MotionMath.easeOutCubic(t)
    private fun exp5(t: Double): Double = MotionMath.easeOutQuint(t)
    private fun expIn3(t: Double) = MotionMath.easeInCubic(t)
    private fun expInOut(t: Double): Double = MotionMath.easeInOutCubic(t)
    private fun expEase(t: Double): Double = MotionMath.easeInOutExpo(t)
    private fun spring(t: Double): Double {
        val x = t.coerceIn(0.0, 1.0)
        if (x == 0.0 || x == 1.0) return x
        return 2.0.pow(-9.2 * x) * sin((x * 9.2 - 0.75) * (FX_TAU / 3.0)) * (1.0 - x * x) + 1.0
    }
    private fun lerp(a: Double, b: Double, t: Double) = MotionMath.lerp(a, b, t)
    private fun withAlpha(color: Int, alpha: Double) =
        Color.argb((alpha.coerceIn(0.0, 1.0) * 255.0).toInt(), Color.red(color), Color.green(color), Color.blue(color))
}