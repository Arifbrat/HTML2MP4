package com.nova.html2mp4

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Software overlay renderer shared by preview and offline export.
 * Coordinates are derived from the same 9:16 / 16:9 CSS reference proportions.
 */
class OverlayRenderer(context: Context) {
    private val fonts = InterFonts.load(context)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val white = Color.rgb(247, 251, 255)
    private val muted = Color.argb(190, 232, 240, 248)
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private val marqueeMask = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val textTypeface = fonts.regular
    private val mediumTypeface = fonts.medium
    private val semiTypeface = fonts.semiBold
    private val fxRenderer = FxOverlayRenderer(fonts)

    fun renderFrame(
        width: Int,
        height: Int,
        timeSec: Double,
        config: ExportConfig,
        timeline: ExactTimeline,
        cover: Bitmap,
        lyrics: List<LyricLine>,
        eq: EqFrame
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val scale = if (config.formatMode == VideoFormatMode.PORTRAIT_916) width / 400f else height / 400f
        val palette = if (config.themeMode == ThemeMode.ARCTIC) AccentPalette.ARCTIC else MediaParsers.extractAccent(cover) ?: AccentPalette.ARCTIC
        val accent = Color.rgb(palette.ar[0], palette.ar[1], palette.ar[2])
        val accentBright = Color.rgb(palette.br[0], palette.br[1], palette.br[2])
        val lrc = lyrics.isNotEmpty()

        if (config.fxIntroEnabled && timeSec < ExactTimeline.INTRO_DUR + ExactTimeline.INTRO_DISSOLVE_DUR) {
            drawIntro(canvas, width, height, timeSec, scale, accent, accentBright, config, cover, timeline, lyrics, eq, lrc)
        } else if (config.fxOutroEnabled && timeline.isOutroFrame(timeSec)) {
            drawOutro(canvas, width, height, timeline.outroLocalTime(timeSec), scale, accent, accentBright, config, cover, lyrics, eq, lrc)
        } else {
            val fallbackProgress = if (!config.fxIntroEnabled && timeSec < ExactTimeline.FALLBACK_INTRO_DUR) {
                smooth5(timeSec / ExactTimeline.FALLBACK_INTRO_DUR).toFloat()
            } else 1f
            val fallbackAlpha = fallbackProgress
            val scaleIn = 0.94f + 0.06f * fallbackProgress
            val fallbackOffset = if (!config.fxIntroEnabled) {
                (if (config.formatMode == VideoFormatMode.PORTRAIT_916) 12f else 10f) *
                    scale * (1f - fallbackProgress)
            } else 0f
            canvas.save()
            canvas.translate(0f, fallbackOffset)
            canvas.scale(scaleIn, scaleIn, width / 2f, height / 2f)
            canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (fallbackAlpha * 255).toInt())
            drawPlayer(canvas, width, height, scale, config, cover, lyrics, timeSec, timeline, eq, lrc, accent, accentBright)
            canvas.restore()
            canvas.restore()
        }
        return bitmap
    }

    fun stageScaleAt(timeSec: Double, config: ExportConfig, timeline: ExactTimeline): Float =
        fxRenderer.stageScaleAt(timeSec, config, timeline.sequenceDurationSec)

    private fun drawPlayer(
        c: Canvas, w: Int, h: Int, s: Float, cfg: ExportConfig, cover: Bitmap,
        lyrics: List<LyricLine>, t: Double, timeline: ExactTimeline, eq: EqFrame,
        lrc: Boolean, accent: Int, accentBright: Int
    ) {
        if (lrc) drawLrc(c, w, h, s, cfg, cover, lyrics, t, timeline, eq, accent, accentBright)
        else drawClassic(c, w, h, s, cfg, cover, t, timeline, eq, accent, accentBright)
    }

    private fun drawClassic(
        c: Canvas, w: Int, h: Int, s: Float, cfg: ExportConfig, cover: Bitmap,
        t: Double, timeline: ExactTimeline, eq: EqFrame, accent: Int, accentBright: Int
    ) {
        val portrait = cfg.formatMode == VideoFormatMode.PORTRAIT_916
        val cardW = if (portrait) min(w * .90f, 440f * s) else min(w * .91f, h * 2.08f * .82f)
        val cardH = if (portrait) min(h * .94f, cardW * 1.87f) else cardW / 2.08f
        val left = (w - cardW) * .5f
        val top = (h - cardH) * .5f - if (portrait) cardH * .04f else 0f
        val card = RectF(left, top, left + cardW, top + cardH)
        val unit = cardW / 100f

        // Exact CSS art-panel geometry: 3cqw inset and 1 / 0.90 portrait aspect.
        val artInset = cardW * if (portrait) .03f else .022f
        val artRect = if (portrait) {
            val artW = cardW - artInset * 2f
            RectF(left + artInset, top + artInset, left + artInset + artW, top + artInset + artW / .90f)
        } else {
            val artW = cardW * .60f - artInset * 2f
            val artH = cardH - artInset * 2f
            RectF(left + artInset, top + artInset, left + artInset + artW, top + artInset + artH)
        }

        // CSS .info is a vertical stack. Portrait uses cqw padding; landscape
        // centers the same stack in the 40% column.
        val info = if (portrait) {
            RectF(left + cardW * .068f, artRect.bottom, card.right - cardW * .068f, card.bottom)
        } else {
            RectF(artRect.right + cardW * .02f, top, card.right - cardW * .054f, top + cardH)
        }
        val titleSize = unit * if (portrait) 6.2f else 3.5f
        val artistSize = unit * if (portrait) 3.5f else 1.54f
        val titleLine = titleSize * 1.22f
        val artistMargin = unit * if (portrait) .8f else .35f
        val artistLine = artistSize * 1.2f
        val headerMargin = unit * if (portrait) 5.8f else 4.1f
        val timeFont = unit * if (portrait) 2.7f else 1.12f
        val timeMargin = unit * if (portrait) 1.6f else .65f
        val timelineMargin = unit * if (portrait) 4.6f else 1.9f
        val transportMargin = unit * if (portrait) 6.6f else 3.1f
        val primaryRadius = if (portrait) unit * 7.75f else unit * 3.2f
        val volumeHeight = unit * if (portrait) 11.8f else 5.2f
        val topPad = if (portrait) unit * 6.2f else 0f

        val contentHeight = topPad + titleLine + artistMargin + artistLine + headerMargin +
            28f * s + timeMargin + timeFont * 1.15f + timelineMargin +
            primaryRadius * 2f + transportMargin + volumeHeight +
            if (portrait) unit * 6.8f else 0f
        val contentTop = if (portrait) info.top + topPad else info.centerY() - contentHeight * .5f
        val titleBaseline = contentTop + titleSize * .94f
        drawMarqueeTitle(
            c, cfg.title, info.left, titleBaseline, info.width(), titleSize,
            t, if (portrait) .095 else .095
        )
        p.color = muted
        p.typeface = textTypeface
        p.textSize = artistSize
        val artistBaseline = contentTop + titleLine + artistMargin + artistSize * .93f
        c.drawText(cfg.artist, info.left, artistBaseline, p)

        val eqWidth = cardW * if (portrait) .105f else .050f
        val eqHeight = unit * if (portrait) 5.6f else 2.3f
        val titleCenterY = contentTop + titleSize * .48f
        drawEq(c, info.right - eqWidth, titleCenterY - eqHeight * .5f, eqWidth, eqHeight, eq, accentBright)

        val headerEnd = contentTop + titleLine + artistMargin + artistLine + headerMargin
        val seekY = headerEnd + (28f * s - 6f * s) * .5f
        drawSeek(c, info.left, seekY, info.width(), t, timeline, s, accentBright, unit, timeFont)
        val transportCenterY = seekY + 28f * s + timeMargin + timeFont * 1.15f +
            timelineMargin + primaryRadius
        drawTransport(
            c, info.centerX(), transportCenterY, s, accentBright, t,
            !timeline.isSilentTail(t), portrait, if (cfg.fxIntroEnabled) 0.0 else 1.27,
            unit
        )
        val volumeCenterY = transportCenterY + primaryRadius + transportMargin + volumeHeight * .5f
        drawVolume(c, info.left, volumeCenterY, info.width(), cfg.volume, s, accentBright, volumeHeight)
    }

    private fun drawLrc(
        c: Canvas, w: Int, h: Int, s: Float, cfg: ExportConfig, cover: Bitmap,
        lyrics: List<LyricLine>, t: Double, timeline: ExactTimeline, eq: EqFrame,
        accent: Int, accentBright: Int
    ) {
        // T07/W18 lyric words are rendered as perspective GLES3 quads by LiquidGlassShader.
        // The two smoked-glass islands and the album tile are also part of that shader.
        val portrait = cfg.formatMode == VideoFormatMode.PORTRAIT_916
        val tplWidth = if (portrait) min(w * .76f, 290f * s)
        else min(310f, max(124f, (w / s) * .235f)) * s
        val gap = if (portrait) 12f * s else max(8f, (w / s) * .011f * s)
        val metaHeight = 64f * s
        val tplHeight = tplWidth + gap + metaHeight
        val artTop: Float
        val x: Float
        if (portrait) {
            val cssH = h / s
            val lyricH = (cssH * .16f).coerceIn(84f, 140f) * s
            val stagePad = 36f * s
            val stageContent = h - stagePad * 2f
            val stageGap = (cssH * .06f).coerceIn(28f, 48f) * s
            val estimated = lyricH + stageGap + tplHeight
            artTop = stagePad + max(0f, (stageContent - estimated) * .5f) + lyricH + stageGap
            x = (w - tplWidth) * .5f
        } else {
            artTop = (h - tplHeight) * .5f
            x = w * .945f - tplWidth
        }
        val metaTop = artTop + tplWidth + gap
        val metaLeft = x + 14f * s
        val metaWidth = tplWidth - 28f * s
        val titleY = metaTop + 29f * s
        drawMarqueeTitle(c, cfg.title, metaLeft, titleY, metaWidth, if (portrait) 18f * s else 16f * s, t, .16)
        p.color = muted
        p.textSize = if (portrait) 11f * s else 11f * s
        p.typeface = textTypeface
        c.drawText(cfg.artist, metaLeft, metaTop + 49f * s, p)
        drawEq(c, x + tplWidth - 61f * s, metaTop + 42f * s, 50f * s, 18f * s, eq, accentBright)
    }

    private fun drawGlassCard(c: Canvas, rect: RectF, radius: Float, accent: Int) {
        p.shader = null; p.style = Paint.Style.FILL
        p.color = Color.argb(45, 10, 16, 28)
        p.setShadowLayer(42f, 0f, 22f, Color.argb(170, 0, 0, 0))
        c.drawRoundRect(rect, radius, radius, p)
        p.clearShadowLayer()
        p.color = Color.argb(76, 18, 28, 44)
        c.drawRoundRect(rect, radius, radius, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = max(1f, rect.width() * .0014f)
        p.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(Color.argb(180, 245, 251, 255), Color.argb(36, Color.red(accent), Color.green(accent), Color.blue(accent)), Color.argb(64, 225, 245, 255)), null, Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, radius, radius, p)
        p.shader = null; p.style = Paint.Style.FILL
    }

    private fun drawIsland(c: Canvas, rect: RectF, accent: Int) {
        p.style = Paint.Style.FILL
        p.color = Color.argb(88, 12, 20, 34)
        p.setShadowLayer(18f, 0f, 8f, Color.argb(120, 0, 0, 0))
        c.drawRoundRect(rect, rect.height() * .16f, rect.height() * .16f, p)
        p.clearShadowLayer()
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f
        p.color = Color.argb(100, 220, 243, 255)
        c.drawRoundRect(rect, rect.height() * .16f, rect.height() * .16f, p)
        p.style = Paint.Style.FILL
    }

    private fun drawCover(c: Canvas, cover: Bitmap, rect: RectF, accent: Int) {
        val save = c.save()
        val path = Path().apply { addRoundRect(rect, rect.width() * .055f, rect.width() * .055f, Path.Direction.CW) }
        c.clipPath(path)
        val ratio = max(rect.width() / cover.width, rect.height() / cover.height)
        val bw = cover.width * ratio; val bh = cover.height * ratio
        val src = RectF((bw - rect.width()) * .5f, (bh - rect.height()) * .5f, (bw + rect.width()) * .5f, (bh + rect.height()) * .5f)
        c.drawBitmap(cover, Rect(src.left.toInt(), src.top.toInt(), src.right.toInt(), src.bottom.toInt()), rect, p)
        c.restoreToCount(save)
        p.style = Paint.Style.STROKE; p.strokeWidth = max(1f, rect.width() * .003f)
        p.color = Color.argb(110, 235, 250, 255)
        c.drawRoundRect(rect, rect.width() * .055f, rect.width() * .055f, p)
        p.style = Paint.Style.FILL
    }

    private fun drawMarqueeTitle(
        c: Canvas,
        title: String,
        x: Float,
        y: Float,
        maxWidth: Float,
        size: Float,
        timeSec: Double,
        speedFactor: Double
    ) {
        val clean = title.ifBlank { "Midnight Echoes" }
        p.color = white
        p.typeface = semiTypeface
        p.textSize = size
        p.textAlign = Paint.Align.LEFT
        val textWidth = p.measureText(clean)
        if (textWidth <= maxWidth + 2f) {
            c.drawText(clean, x, y, p)
            return
        }

        val scale = size / if (speedFactor < .12) 27f else 18f
        val cssWidth = maxWidth / scale.coerceAtLeast(.1f)
        val cssGap = (cssWidth * .032f).coerceIn(28f, 48f)
        val gap = cssGap * scale
        val distance = textWidth + gap
        val speedCss = (cssWidth * speedFactor.toFloat()).coerceIn(
            if (speedFactor < .12) 26f else 24f,
            if (speedFactor < .12) 44f else 40f
        )
        val speed = speedCss * scale
        val duration = distance / speed.coerceAtLeast(1f)
        val cycle = 6.0 + duration
        val phase = ((timeSec % cycle) + cycle) % cycle
        val offset = when {
            phase < 3.0 -> 0f
            phase < 3.0 + duration -> ((phase - 3.0) * speed).toFloat().coerceIn(0f, distance)
            else -> distance
        }
        val top = y - size * 1.22f
        val bottom = y + size * .42f
        val layer = c.saveLayer(x, top, x + maxWidth, bottom, null)
        c.clipRect(x, top, x + maxWidth, bottom)
        c.drawText(clean, x - offset, y, p)
        c.drawText(clean, x + distance - offset, y, p)

        val scrolling = phase >= 3.0 && phase < 3.0 + duration
        val leftOpaque = if (scrolling) .035f else 0f
        val maskGradient = LinearGradient(
            x, 0f, x + maxWidth, 0f,
            intArrayOf(Color.TRANSPARENT, Color.BLACK, Color.BLACK, Color.TRANSPARENT),
            floatArrayOf(0f, leftOpaque, .93f, 1f),
            Shader.TileMode.CLAMP
        )
        marqueeMask.shader = maskGradient
        c.drawRect(x, top, x + maxWidth, bottom, marqueeMask)
        marqueeMask.shader = null
        c.restoreToCount(layer)
    }

    private fun drawLrcLine(c: Canvas, text: String, x: Float, y: Float, size: Float, color: Int) {
        if (text.isBlank()) return
        p.color = color; p.textAlign = Paint.Align.CENTER; p.typeface = mediumTypeface; p.textSize = size
        val maxW = c.width * .78f
        val display = fitText(text, maxW, p)
        c.drawText(display, x, y, p)
        p.textAlign = Paint.Align.LEFT
    }

    private fun fitText(text: String, maxWidth: Float, paint: Paint): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) end--
        return text.substring(0, end) + "…"
    }

    private fun drawEq(c: Canvas, x: Float, y: Float, w: Float, h: Float, eq: EqFrame, accent: Int) {
        val barW = w / 9f
        for (i in 0 until 5) {
            val bh = max(h * .18f, h * eq.bars[i].coerceIn(.08f, 1f))
            p.color = Color.argb(85, 180, 222, 245)
            c.drawRoundRect(x + i * barW * 1.8f, y + h - bh, x + i * barW * 1.8f + barW, y + h, barW * .5f, barW * .5f, p)
            p.color = accent
            p.setShadowLayer(7f, 0f, 0f, accent)
            c.drawRoundRect(x + i * barW * 1.8f, y + h - bh, x + i * barW * 1.8f + barW, y + h, barW * .5f, barW * .5f, p)
            p.clearShadowLayer()
        }
    }

    private fun drawSeek(
        c: Canvas,
        x: Float,
        y: Float,
        width: Float,
        current: Double,
        timeline: ExactTimeline,
        s: Float,
        accent: Int,
        unit: Float,
        timeFont: Float
    ) {
        val barH = 5f * s
        p.color = Color.argb(80, 220, 238, 255)
        c.drawRoundRect(x, y, x + width, y + barH, barH, barH, p)
        val progress = (current / max(.01, timeline.sequenceDurationSec)).toFloat().coerceIn(0f, 1f)
        p.color = accent
        c.drawRoundRect(x, y, x + width * progress, y + barH, barH, barH, p)
        p.color = white
        p.textSize = timeFont
        p.typeface = textTypeface
        val textY = y + barH + unit * 1.6f + timeFont * .88f
        c.drawText(formatTime(timeline.safeClipStartSec + current), x, textY, p)
        val remaining = max(0.0, timeline.trackDurationSec - (timeline.safeClipStartSec + current))
        val remainingText = if (remaining <= 0.0) "-0:00" else "-" + formatTime(remaining)
        val tw = p.measureText(remainingText)
        c.drawText(remainingText, x + width - tw, textY, p)
    }

    private fun drawTransport(
        c: Canvas,
        cx: Float,
        cy: Float,
        s: Float,
        accent: Int,
        time: Double,
        playing: Boolean,
        portrait: Boolean,
        rippleStartSec: Double,
        unit: Float
    ) {
        val primaryRadius = if (portrait) unit * 7.75f else unit * 3.2f
        val skipRadius = if (portrait) unit * 5.5f else unit * 2.25f
        val centerOffset = if (portrait) unit * 21.85f else unit * 9.65f
        val leftX = cx - centerOffset
        val rightX = cx + centerOffset

        fun drawSkip(center: Float, next: Boolean) {
            p.style = Paint.Style.FILL
            p.color = Color.argb(14, 255, 255, 255)
            c.drawCircle(center, cy, skipRadius, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = max(1f, s)
            p.color = Color.argb(if (playing) 104 else 66, Color.red(accent), Color.green(accent), Color.blue(accent))
            c.drawCircle(center, cy, skipRadius, p)
            p.style = Paint.Style.FILL
            p.color = white
            val sign = if (next) 1f else -1f
            val barX = center + sign * skipRadius * .46f
            c.drawRoundRect(barX - 1.0f * s, cy - skipRadius * .36f, barX + 1.0f * s, cy + skipRadius * .36f, s, s, p)
            val path = Path()
            if (next) {
                path.moveTo(center - skipRadius * .46f, cy - skipRadius * .43f)
                path.lineTo(center + skipRadius * .24f, cy)
                path.lineTo(center - skipRadius * .46f, cy + skipRadius * .43f)
            } else {
                path.moveTo(center + skipRadius * .46f, cy - skipRadius * .43f)
                path.lineTo(center - skipRadius * .24f, cy)
                path.lineTo(center + skipRadius * .46f, cy + skipRadius * .43f)
            }
            path.close()
            c.drawPath(path, p)
        }

        drawSkip(leftX, false)
        drawSkip(rightX, true)

        p.style = Paint.Style.FILL
        p.color = Color.argb(if (playing) 20 else 38, 255, 255, 255)
        c.drawCircle(cx, cy, primaryRadius, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = max(1f, 1.1f * s)
        p.color = Color.argb(if (playing) 178 else 118, Color.red(accent), Color.green(accent), Color.blue(accent))
        c.drawCircle(cx, cy, primaryRadius, p)
        p.style = Paint.Style.FILL

        if (playing) {
            val rippleTime = max(0.0, time - rippleStartSec)
            for (delay in doubleArrayOf(0.0, 1.05)) {
                val phase = ((rippleTime - delay) % 2.1 + 2.1) % 2.1
                val visible = if (phase < 1.85) (1.0 - phase / 1.85).coerceIn(0.0, 1.0) else 0.0
                if (visible > .005) {
                    val progress = (phase / 1.85).coerceIn(0.0, 1.0)
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = max(.8f, 1.15f * s * (1.0 - progress).toFloat())
                    p.color = Color.argb((150 * visible).toInt(), Color.red(accent), Color.green(accent), Color.blue(accent))
                    c.drawCircle(cx, cy, primaryRadius * (1.0f + .58f * progress.toFloat()), p)
                }
            }
        }

        p.style = Paint.Style.FILL
        p.color = white
        if (playing) {
            val barW = 4.8f * s
            val barH = 15.8f * s
            c.drawRoundRect(cx - 7.2f * s, cy - barH * .5f, cx - 7.2f * s + barW, cy + barH * .5f, 2f * s, 2f * s, p)
            c.drawRoundRect(cx + 2.4f * s, cy - barH * .5f, cx + 2.4f * s + barW, cy + barH * .5f, 2f * s, 2f * s, p)
        } else {
            val path = Path().apply {
                moveTo(cx - 5.4f * s, cy - 9.4f * s)
                lineTo(cx + 9.0f * s, cy)
                lineTo(cx - 5.4f * s, cy + 9.4f * s)
                close()
            }
            c.drawPath(path, p)
        }
    }

    private fun drawVolume(
        c: Canvas,
        x: Float,
        y: Float,
        width: Float,
        volume: Float,
        s: Float,
        accent: Int,
        pillHeight: Float
    ) {
        val rect = RectF(x, y - pillHeight * .5f, x + width, y + pillHeight * .5f)
        p.color = Color.argb(52, 210, 231, 255)
        c.drawRoundRect(rect, rect.height() * .5f, rect.height() * .5f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = max(.8f, s)
        p.color = Color.argb(66, 235, 246, 255)
        c.drawRoundRect(rect, rect.height() * .5f, rect.height() * .5f, p)
        p.style = Paint.Style.FILL

        val speaker = Path().apply {
            moveTo(x + 5f * s, y - 2.7f * s)
            lineTo(x + 8f * s, y - 2.7f * s)
            lineTo(x + 11.2f * s, y - 5.1f * s)
            lineTo(x + 11.2f * s, y + 5.1f * s)
            lineTo(x + 8f * s, y + 2.7f * s)
            lineTo(x + 5f * s, y + 2.7f * s)
            close()
        }
        p.color = muted
        c.drawPath(speaker, p)
        val barLeft = x + 17f * s
        val barRight = rect.right - 24f * s
        val barTop = y - 1.5f * s
        val barBottom = y + 1.5f * s
        val groove = RectF(barLeft, barTop, max(barLeft, barRight), barBottom)
        p.color = Color.argb(90, 235, 245, 255)
        c.drawRoundRect(groove, 2f * s, 2f * s, p)
        p.color = accent
        val amount = groove.width() * volume.coerceIn(0f, 1f)
        c.drawRoundRect(RectF(groove.left, groove.top, groove.left + amount, groove.bottom), 2f * s, 2f * s, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = max(.8f, .95f * s)
        p.color = muted
        val waveX = rect.right - 13f * s
        c.drawArc(waveX - 3.6f * s, y - 4.4f * s, waveX + 3.6f * s, y + 4.4f * s, -56f, 112f, false, p)
        p.style = Paint.Style.FILL
    }

    private fun drawIntro(
        c: Canvas, w: Int, h: Int, t: Double, s: Float, accent: Int, accentBright: Int,
        cfg: ExportConfig, cover: Bitmap, timeline: ExactTimeline, lyrics: List<LyricLine>, eq: EqFrame, lrc: Boolean
    ) {
        fxRenderer.drawIntro(c, w, h, t, cfg, accent, accentBright, lrc) { stage ->
            drawPlayer(stage, w, h, s, cfg, cover, lyrics, t, timeline, eq, lrc, accent, accentBright)
        }
    }

    private fun drawOutro(
        c: Canvas, w: Int, h: Int, t: Double, s: Float, accent: Int, accentBright: Int,
        cfg: ExportConfig, cover: Bitmap, lyrics: List<LyricLine>, eq: EqFrame, lrc: Boolean
    ) {
        val timeline = ExactTimelineForOutro(cfg, t)
        fxRenderer.drawOutro(c, w, h, t, cfg, accent, accentBright) { stage ->
            drawPlayer(stage, w, h, s, cfg, cover, lyrics, t, timeline, eq, lrc, accent, accentBright)
        }
    }

    private fun ExactTimelineForOutro(cfg: ExportConfig, t: Double): ExactTimeline =
        ExactTimeline(cfg, max(0.0, cfg.clipStartSec + t + ExactTimeline.OUTRO_DUR))

    private fun formatTime(sec: Double): String {
        val whole = sec.coerceAtLeast(0.0).toInt()
        return "%d:%02d".format(whole / 60, whole % 60)
    }

    private fun smooth5(t: Double): Double {
        val x = t.coerceIn(0.0, 1.0)
        return x * x * x * (x * (x * 6.0 - 15.0) + 10.0)
    }

    private fun smoothExp(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        if (x == 0f || x == 1f) return x
        return if (x < .5f) Math.pow(2.0, (20 * x - 10).toDouble()).toFloat() * .5f
        else (2.0 - Math.pow(2.0, (-20 * x + 10).toDouble()) * .5).toFloat()
    }

    private fun smoothSpring(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        if (x == 0f || x == 1f) return x
        return (Math.pow(2.0, -9.2 * x) * sin((x * 9.2 - .75) * (2.0 * PI / 3.0)) * (1.0 - x * x) + 1.0).toFloat()
    }
}
