package com.nova.html2mp4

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
class OverlayRenderer {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val white = Color.rgb(247, 251, 255)
    private val muted = Color.argb(190, 232, 240, 248)
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private val textTypeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val semiTypeface = Typeface.create("sans-serif", Typeface.BOLD)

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
        val scale = width / 360f
        val palette = if (config.themeMode == ThemeMode.ARCTIC) AccentPalette.ARCTIC else MediaParsers.extractAccent(cover) ?: AccentPalette.ARCTIC
        val accent = Color.rgb(palette.ar[0], palette.ar[1], palette.ar[2])
        val accentBright = Color.rgb(palette.br[0], palette.br[1], palette.br[2])
        val lrc = lyrics.isNotEmpty() && timeline.lyricsAllowed(timeSec)

        if (config.fxIntroEnabled && timeSec < ExactTimeline.INTRO_DUR + ExactTimeline.INTRO_DISSOLVE_DUR) {
            drawIntro(canvas, width, height, timeSec, scale, accent, accentBright, config, cover, timeline, lyrics, eq, lrc)
        } else if (config.fxOutroEnabled && timeline.isOutroFrame(timeSec)) {
            drawOutro(canvas, width, height, timeline.outroLocalTime(timeSec), scale, accent, accentBright, config, cover, lyrics, eq, lrc)
        } else {
            val fallbackAlpha = if (!config.fxIntroEnabled && timeSec < ExactTimeline.FALLBACK_INTRO_DUR) {
                smooth5(timeSec / ExactTimeline.FALLBACK_INTRO_DUR).toFloat()
            } else 1f
            val scaleIn = if (!config.fxIntroEnabled && timeSec < ExactTimeline.FALLBACK_INTRO_DUR) {
                0.94f + 0.06f * smooth5(timeSec / ExactTimeline.FALLBACK_INTRO_DUR).toFloat()
            } else 1f
            canvas.save()
            canvas.scale(scaleIn, scaleIn, width / 2f, height / 2f)
            canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (fallbackAlpha * 255).toInt())
            drawPlayer(canvas, width, height, scale, config, cover, lyrics, timeSec, timeline, eq, lrc, accent, accentBright)
            canvas.restore()
            canvas.restore()
        }
        return bitmap
    }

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
        val cardH = if (portrait) min(h * .76f, cardW * 1.28f) else cardW / 2.08f
        val left = (w - cardW) / 2f
        val top = (h - cardH) / 2f + if (portrait) -h * .018f else 0f
        val card = RectF(left, top, left + cardW, top + cardH)
        drawGlassCard(c, card, min(cardW, cardH) * if (portrait) .075f else .055f, accent)

        val inner = cardW * .032f
        val artRect = if (portrait) {
            val artW = cardW - inner * 2
            RectF(left + inner, top + inner, left + inner + artW, top + inner + artW * .90f)
        } else {
            val artW = cardW * .60f - inner * 2
            val artH = cardH - inner * 2
            RectF(left + inner, top + inner, left + inner + artW, top + inner + artH)
        }
        drawCover(c, cover, artRect, accentBright)
        val info = if (portrait) RectF(left + cardW * .068f, artRect.bottom + cardH * .055f, card.right - cardW * .068f, card.bottom - cardH * .05f)
        else RectF(artRect.right + cardW * .02f, top + cardH * .12f, card.right - cardW * .055f, card.bottom - cardH * .10f)

        val titleY = if (portrait) info.top + 32f * s else info.top + 24f * s
        drawMarqueeTitle(c, cfg.title, info.left, titleY, info.width(), if (portrait) 27f * s else 23f * s)
        p.color = muted; p.typeface = textTypeface; p.textSize = if (portrait) 14f * s else 12f * s
        c.drawText(cfg.artist, info.left, titleY + 23f * s, p)
        val eqY = titleY + 48f * s
        drawEq(c, info.right - 68f * s, eqY - 14f * s, 64f * s, 28f * s, eq, accentBright)
        val seekY = if (portrait) info.bottom - 70f * s else info.bottom - 50f * s
        drawSeek(c, info.left, seekY, info.width(), timeline.safeClipStartSec + t, timeline, s, accentBright)
        drawTransport(c, info.centerX(), seekY + 39f * s, s, accentBright, t, true)
        drawVolume(c, info.left, info.bottom - 2f * s, info.width(), cfg.volume, s, accentBright)
    }

    private fun drawLrc(
        c: Canvas, w: Int, h: Int, s: Float, cfg: ExportConfig, cover: Bitmap,
        lyrics: List<LyricLine>, t: Double, timeline: ExactTimeline, eq: EqFrame,
        accent: Int, accentBright: Int
    ) {
        val portrait = cfg.formatMode == VideoFormatMode.PORTRAIT_916
        val syncTime = timeline.lyricTimeSec(t)
        val active = lyrics.indexOfLast { it.timeSec <= syncTime }.coerceAtLeast(0)
        if (portrait) {
            val zone = RectF(w * .09f, h * .16f, w * .91f, h * .58f)
            drawLrcLine(c, lyrics.getOrNull(active - 1)?.text.orEmpty(), zone.centerX(), zone.top + 28f * s, 15f * s, Color.argb(105, 235, 245, 255))
            drawLrcLine(c, lyrics.getOrNull(active)?.text.orEmpty(), zone.centerX(), zone.centerY(), 25f * s, white)
            drawLrcLine(c, lyrics.getOrNull(active + 1)?.text.orEmpty(), zone.centerX(), zone.bottom - 12f * s, 15f * s, Color.argb(105, 235, 245, 255))
            val islandW = w * .82f
            val islandH = islandW * .30f
            val x = (w - islandW) / 2f
            val y = h * .67f
            val artRect = RectF(x, y, x + islandH, y + islandH)
            drawIsland(c, RectF(x, y, x + islandW, y + islandH), accent)
            drawCover(c, cover, RectF(artRect.left + 5f * s, artRect.top + 5f * s, artRect.right - 5f * s, artRect.bottom - 5f * s), accentBright)
            val metaX = artRect.right + 14f * s
            drawMarqueeTitle(c, cfg.title, metaX, y + islandH * .42f, x + islandW - metaX - 8f * s, 18f * s)
            p.color = muted; p.textSize = 11f * s; p.typeface = textTypeface
            c.drawText(cfg.artist, metaX, y + islandH * .62f, p)
            drawEq(c, x + islandW - 60f * s, y + islandH * .77f, 50f * s, 18f * s, eq, accentBright)
        } else {
            val lyricZone = RectF(w * .08f, h * .20f, w * .50f, h * .80f)
            drawLrcLine(c, lyrics.getOrNull(active - 1)?.text.orEmpty(), lyricZone.centerX(), lyricZone.centerY() - 74f * s, 16f * s, Color.argb(100, 235, 245, 255))
            drawLrcLine(c, lyrics.getOrNull(active)?.text.orEmpty(), lyricZone.centerX(), lyricZone.centerY(), 25f * s, white)
            drawLrcLine(c, lyrics.getOrNull(active + 1)?.text.orEmpty(), lyricZone.centerX(), lyricZone.centerY() + 74f * s, 16f * s, Color.argb(100, 235, 245, 255))
            val islandX = w * .59f
            val islandY = h * .29f
            val artSize = min(w * .23f, h * .40f)
            drawIsland(c, RectF(islandX - 12f * s, islandY - 12f * s, islandX + artSize + 12f * s, islandY + artSize + 12f * s), accent)
            drawCover(c, cover, RectF(islandX, islandY, islandX + artSize, islandY + artSize), accentBright)
            val meta = RectF(islandX - 12f * s, islandY + artSize + 22f * s, w * .93f, islandY + artSize + 114f * s)
            drawIsland(c, meta, accent)
            drawMarqueeTitle(c, cfg.title, meta.left + 14f * s, meta.top + 30f * s, meta.width() - 28f * s, 16f * s)
            p.color = muted; p.textSize = 11f * s
            c.drawText(cfg.artist, meta.left + 14f * s, meta.top + 51f * s, p)
            drawEq(c, meta.right - 64f * s, meta.top + 63f * s, 50f * s, 19f * s, eq, accentBright)
        }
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

    private fun drawMarqueeTitle(c: Canvas, title: String, x: Float, y: Float, maxWidth: Float, size: Float) {
        p.color = white; p.typeface = semiTypeface; p.textSize = size
        val clean = title.ifBlank { "Midnight Echoes" }
        val text = if (p.measureText(clean) > maxWidth) {
            var end = clean.length
            while (end > 2 && p.measureText(clean.substring(0, end) + "…") > maxWidth) end--
            clean.substring(0, end) + "…"
        } else clean
        c.save()
        c.clipRect(x, y - size * 1.2f, x + maxWidth, y + size * .4f)
        c.drawText(text, x, y, p)
        c.restore()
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

    private fun drawSeek(c: Canvas, x: Float, y: Float, width: Float, current: Double, timeline: ExactTimeline, s: Float, accent: Int) {
        val barH = 3f * s
        p.color = Color.argb(80, 220, 238, 255)
        c.drawRoundRect(x, y, x + width, y + barH, barH, barH, p)
        val progress = (current / max(.01, timeline.sequenceDurationSec)).toFloat().coerceIn(0f, 1f)
        p.color = accent
        c.drawRoundRect(x, y, x + width * progress, y + barH, barH, barH, p)
        p.color = white; p.textSize = 10f * s; p.typeface = textTypeface
        c.drawText(formatTime(timeline.safeClipStartSec + current), x, y - 8f * s, p)
        val remaining = max(0.0, timeline.trackDurationSec - (timeline.safeClipStartSec + current))
        val remainingText = if (remaining <= 0.0) "-0:00" else "-" + formatTime(remaining)
        val tw = p.measureText(remainingText)
        c.drawText(remainingText, x + width - tw, y - 8f * s, p)
    }

    private fun drawTransport(c: Canvas, cx: Float, cy: Float, s: Float, accent: Int, time: Double, playing: Boolean) {
        val radius = 19f * s
        p.color = Color.argb(45, 200, 230, 255)
        c.drawCircle(cx, cy, radius * 1.35f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f * s
        p.color = Color.argb(115, 225, 243, 255); c.drawCircle(cx, cy, radius * 1.35f, p)
        p.style = Paint.Style.FILL
        p.color = accent
        if (playing) {
            c.drawRoundRect(cx - 6f * s, cy - 8f * s, cx - 1f * s, cy + 8f * s, 2f * s, 2f * s, p)
            c.drawRoundRect(cx + 3f * s, cy - 8f * s, cx + 8f * s, cy + 8f * s, 2f * s, 2f * s, p)
        } else {
            val path = Path().apply { moveTo(cx - 5f * s, cy - 9f * s); lineTo(cx + 9f * s, cy); lineTo(cx - 5f * s, cy + 9f * s); close() }
            c.drawPath(path, p)
        }
    }

    private fun drawVolume(c: Canvas, x: Float, y: Float, width: Float, volume: Float, s: Float, accent: Int) {
        val rect = RectF(x, y - 12f * s, x + width * .42f, y + 4f * s)
        p.color = Color.argb(85, 210, 231, 255)
        c.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, p)
        p.color = accent
        val fill = RectF(rect.left, rect.top, rect.left + rect.width() * volume.coerceIn(0f, 1f), rect.bottom)
        c.drawRoundRect(fill, rect.height() / 2f, rect.height() / 2f, p)
    }

    private fun drawIntro(
        c: Canvas, w: Int, h: Int, t: Double, s: Float, accent: Int, accentBright: Int,
        cfg: ExportConfig, cover: Bitmap, timeline: ExactTimeline, lyrics: List<LyricLine>, eq: EqFrame, lrc: Boolean
    ) {
        val dissolve = if (t <= ExactTimeline.INTRO_DUR) 1f else
            (1.0 - (t - ExactTimeline.INTRO_DUR) / ExactTimeline.INTRO_DISSOLVE_DUR).toFloat().coerceIn(0f, 1f)
        c.drawColor(Color.argb((255 * dissolve).toInt(), 4, 7, 14))
        val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        glow.shader = RadialGradient(w * .22f, h * .42f, w * .72f,
            intArrayOf(Color.argb((120 * dissolve).toInt(), Color.red(accent), Color.green(accent), Color.blue(accent)), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), glow)
        glow.shader = RadialGradient(w * .78f, h * .58f, w * .64f,
            intArrayOf(Color.argb((78 * dissolve).toInt(), Color.red(accentBright), Color.green(accentBright), Color.blue(accentBright)), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), glow)
        for (i in 0 until 24) {
            val seed = i * 2.3999632
            val phase = t * (0.12 + (i % 5) * .025) + seed
            val x = w * (.5 + .43 * cos(phase)).toFloat()
            val y = h * (.5 + .43 * sin(phase * .83)).toFloat()
            val radius = (1.2f + (i % 4) * 1.4f) * s
            glow.shader = null; glow.color = Color.argb((120 * dissolve).toInt(), 210, 239, 255)
            glow.setShadowLayer(radius * 5f, 0f, 0f, accent)
            c.drawCircle(x, y, radius, glow)
            glow.clearShadowLayer()
        }
        for (i in 0 until 4) {
            val phase = ((t - ExactTimeline.INTRO_GATHER_T) / (1.42 + i * .10)).toFloat().coerceIn(0f, 1f)
            if (phase > 0f) {
                val radius = phase * min(w, h) * .62f + i * 22f * s
                glow.style = Paint.Style.STROKE
                glow.strokeWidth = (2.2f - i * .3f) * s
                glow.color = Color.argb((170 * dissolve * (1f - phase * .55f)).toInt(), Color.red(accentBright), Color.green(accentBright), Color.blue(accentBright))
                c.drawCircle(w / 2f, h / 2f, radius, glow)
            }
        }
        val open = ((t - ExactTimeline.INTRO_OPEN_T) / (ExactTimeline.INTRO_DUR - ExactTimeline.INTRO_OPEN_T)).toFloat().coerceIn(0f, 1f)
        val portalP = smoothExp(open)
        val portalW = w * (.10f + .95f * portalP)
        val portalH = h * (.06f + .68f * portalP)
        val portal = RectF(w / 2f - portalW / 2f, h / 2f - portalH / 2f, w / 2f + portalW / 2f, h / 2f + portalH / 2f)
        val layer = c.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
        glow.style = Paint.Style.FILL
        c.drawRoundRect(portal, min(portalW, portalH) * .12f, min(portalW, portalH) * .12f, clearPaint)
        c.restoreToCount(layer)
        c.save()
        c.clipRect(portal)
        drawPlayer(c, w, h, s, cfg, cover, lyrics, t, timeline, eq, lrc, accent, accentBright)
        c.restore()
    }

    private fun drawOutro(
        c: Canvas, w: Int, h: Int, t: Double, s: Float, accent: Int, accentBright: Int,
        cfg: ExportConfig, cover: Bitmap, lyrics: List<LyricLine>, eq: EqFrame, lrc: Boolean
    ) {
        val close = smooth5(t / ExactTimeline.OUTRO_CLOSE_DUR).toFloat()
        drawPlayer(c, w, h, s, cfg, cover, lyrics, t, ExactTimelineForOutro(cfg, t), eq, lrc, accent, accentBright)
        val layer = c.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
        p.shader = null; p.color = Color.argb(247, 5, 8, 15)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        val radius = (1f - close) * max(w, h) * .78f
        c.drawCircle(w / 2f, h / 2f, radius, clearPaint)
        c.restoreToCount(layer)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f * s
        p.color = Color.argb(170, Color.red(accentBright), Color.green(accentBright), Color.blue(accentBright))
        c.drawCircle(w / 2f, h / 2f, radius, p)
        p.style = Paint.Style.FILL
        val endFade = (1.0 - smooth5((t - 3.28) / .47)).toFloat().coerceIn(0f, 1f)
        val capsuleIn = smoothSpring(((t - .42) / .52).toFloat())
        val capW = if (cfg.formatMode == VideoFormatMode.PORTRAIT_916) min(w * .90f, 416f * s) else min(w * .64f, 580f * s)
        val capH = if (cfg.formatMode == VideoFormatMode.PORTRAIT_916) (capW * .175f).coerceIn(48f * s, 62f * s) else 62f * s
        val cap = RectF(w / 2f - capW / 2f, h / 2f - capH / 2f + 20f * (1f - capsuleIn), w / 2f + capW / 2f, h / 2f + capH / 2f + 20f * (1f - capsuleIn))
        p.color = Color.argb((210 * endFade).toInt(), 13, 24, 40)
        p.setShadowLayer(24f * s, 0f, 8f * s, Color.argb(150, 0, 0, 0))
        c.drawRoundRect(cap, cap.height() / 2f, cap.height() / 2f, p)
        p.clearShadowLayer()
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.4f * s
        p.color = Color.argb((140 * endFade).toInt(), 220, 242, 255)
        c.drawRoundRect(cap, cap.height() / 2f, cap.height() / 2f, p)
        p.style = Paint.Style.FILL
        val typed = ((t - .80) / max(.50, min(.98, cfg.outroHandle.length * .066))).coerceIn(0.0, 1.0)
        val chars = cfg.outroHandle.take((cfg.outroHandle.length * typed).toInt().coerceIn(0, cfg.outroHandle.length))
        p.color = Color.argb((245 * endFade).toInt(), 247, 251, 255)
        p.textSize = capH * .27f; p.typeface = mediumTypeface
        c.drawText(chars, cap.left + capH * .45f, cap.centerY() + capH * .09f, p)
        val done = t >= 2.50
        val buttonW = capW * .29f
        val btn = RectF(cap.right - buttonW - cap.height() * .12f, cap.top + cap.height() * .12f, cap.right - cap.height() * .12f, cap.bottom - cap.height() * .12f)
        p.color = if (done) Color.argb((220 * endFade).toInt(), 18, 145, 112) else Color.argb((220 * endFade).toInt(), Color.red(accent), Color.green(accent), Color.blue(accent))
        c.drawRoundRect(btn, btn.height() / 2f, btn.height() / 2f, p)
        p.color = Color.WHITE; p.textSize = capH * .20f; p.textAlign = Paint.Align.CENTER; p.typeface = mediumTypeface
        c.drawText(if (done) cfg.outroDoneBtn else cfg.outroBtn, btn.centerX(), btn.centerY() + p.textSize * .34f, p)
        p.textAlign = Paint.Align.LEFT
        if (cfg.outroCta.isNotBlank()) {
            p.color = Color.argb((210 * endFade).toInt(), 226, 238, 250)
            p.textSize = 14f * s; p.textAlign = Paint.Align.CENTER
            c.drawText(fitText(cfg.outroCta, w * .82f, p), w / 2f, cap.bottom + 34f * s, p)
            p.textAlign = Paint.Align.LEFT
        }
        if (t >= 3.30) c.drawColor(Color.argb((255 * smooth5((t - 3.30) / .45)).toInt(), 5, 8, 15))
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
