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
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.text.TextUtils
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

internal data class ClassicPortraitArtSize(val width: Float, val height: Float)

internal fun classicPortraitCardWidth(stageInnerWidth: Float): Float =
    min(stageInnerWidth * 0.90f, 440f)

internal fun classicPortraitArtSize(cardWidth: Float): ClassicPortraitArtSize {
    val cqw = cardWidth / 100f
    val artWidth = cardWidth - 2f * (3f * cqw)
    return ClassicPortraitArtSize(artWidth, artWidth * 0.90f)
}

internal fun classicLandscapeCardHeight(cardWidth: Float): Float = cardWidth / 2.08f

internal data class SvgArcGeometry(
    val centerX: Float,
    val centerY: Float,
    val radius: Float,
    val startDegrees: Float,
    val sweepDegrees: Float
)

internal fun svgArcGeometry(
    startX: Float,
    startY: Float,
    endX: Float,
    endY: Float,
    radius: Float,
    sweepClockwise: Boolean
): SvgArcGeometry {
    val dx = endX - startX
    val dy = endY - startY
    val chord = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
    require(chord > 0.0001f) { "SVG arc endpoints must be different." }
    val safeRadius = max(radius, chord * 0.5f)
    val offset = kotlin.math.sqrt(max(0f, safeRadius * safeRadius - chord * chord * 0.25f))
    val midX = (startX + endX) * 0.5f
    val midY = (startY + endY) * 0.5f
    val normalX = dy / chord
    val normalY = -dx / chord

    fun candidate(centerX: Float, centerY: Float): SvgArcGeometry {
        val startAngle = Math.toDegrees(
            kotlin.math.atan2((startY - centerY).toDouble(), (startX - centerX).toDouble())
        ).toFloat()
        val endAngle = Math.toDegrees(
            kotlin.math.atan2((endY - centerY).toDouble(), (endX - centerX).toDouble())
        ).toFloat()
        val sweep = if (sweepClockwise) {
            ((endAngle - startAngle) % 360f + 360f) % 360f
        } else {
            -(((startAngle - endAngle) % 360f + 360f) % 360f)
        }
        return SvgArcGeometry(centerX, centerY, safeRadius, startAngle, sweep)
    }

    val first = candidate(midX + normalX * offset, midY + normalY * offset)
    val second = candidate(midX - normalX * offset, midY - normalY * offset)
    return if (kotlin.math.abs(first.sweepDegrees) <= kotlin.math.abs(second.sweepDegrees)) first else second
}

private fun appendSvgArc(
    path: Path,
    startX: Float,
    startY: Float,
    endX: Float,
    endY: Float,
    radius: Float,
    sweepClockwise: Boolean
) {
    val arc = svgArcGeometry(startX, startY, endX, endY, radius, sweepClockwise)
    path.arcTo(
        RectF(
            arc.centerX - arc.radius,
            arc.centerY - arc.radius,
            arc.centerX + arc.radius,
            arc.centerY + arc.radius
        ),
        arc.startDegrees,
        arc.sweepDegrees,
        false
    )
}

internal fun rippleOutAlpha(progress: Double): Float {
    val p = progress.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
    val eased = if (p <= 0.12) {
        ExactTimeline.cubicBezier(p / 0.12, 0.0, 0.0, 0.58, 1.0)
    } else {
        1.0 - ExactTimeline.cubicBezier((p - 0.12) / 0.88, 0.0, 0.0, 0.58, 1.0)
    }
    return (0.66 * eased).toFloat().coerceIn(0f, 0.66f)
}

internal fun cssBlurToSkiaRadius(cssBlur: Float, scale: Float = 1f): Float =
    max(0.1f, (0.5f * cssBlur * scale - 0.5f) / 0.57735f)

internal object TransportGlyphScale {
    fun play(morph: Float): Float = 1f - 0.35f * morph
    fun pause(morph: Float): Float = 0.65f + 0.35f * morph
}

internal object TransportGlyphTransition {
    private fun ease(progress: Double): Float =
        MotionMath.cubicBezier(progress, 0.25, 0.1, 0.25, 1.0)

    private fun reverseTail(silentTailElapsedSec: Double, durationSec: Double): Float =
        1f - ease(silentTailElapsedSec.coerceAtLeast(0.0) / durationSec)

    private fun shouldAnimate(playingSmooth: Float): Boolean =
        playingSmooth > 0.001f

    fun playOpacity(
        timeSec: Double,
        playingSmooth: Float,
        isSilentTail: Boolean,
        silentTailElapsedSec: Double = 0.0
    ): Float {
        if (!shouldAnimate(playingSmooth)) return 0f
        return if (isSilentTail) reverseTail(silentTailElapsedSec, 0.20)
        else ease(timeSec / 0.20)
    }

    fun playScale(
        timeSec: Double,
        playingSmooth: Float,
        isSilentTail: Boolean,
        silentTailElapsedSec: Double = 0.0
    ): Float {
        if (!shouldAnimate(playingSmooth)) return 0f
        return if (isSilentTail) {
            1f - ExactTimeline.cubicBezier(
                (silentTailElapsedSec / 0.26).coerceIn(0.0, 1.0),
                0.22, 1.35, 0.36, 1.0, coerceY = false
            ).toFloat()
        } else {
            ExactTimeline.cubicBezier(
                (timeSec / 0.26).coerceIn(0.0, 1.0),
                0.22, 1.35, 0.36, 1.0, coerceY = false
            ).toFloat()
        }
    }

    fun primaryFillGlow(
        timeSec: Double,
        playingSmooth: Float,
        isSilentTail: Boolean,
        silentTailElapsedSec: Double = 0.0
    ): Float {
        if (!shouldAnimate(playingSmooth)) return 0f
        return if (isSilentTail) reverseTail(silentTailElapsedSec, 0.20)
        else ease(timeSec / 0.24)
    }

    fun primaryBorder(
        timeSec: Double,
        playingSmooth: Float,
        isSilentTail: Boolean,
        silentTailElapsedSec: Double = 0.0
    ): Float {
        if (!shouldAnimate(playingSmooth)) return 0f
        return if (isSilentTail) reverseTail(silentTailElapsedSec, 0.26)
        else ease(timeSec / 0.26)
    }
}

internal fun interpolateArgb(from: Int, to: Int, fraction: Float): Int {
    val t = fraction.coerceIn(0f, 1f)
    fun channel(shift: Int): Int {
        val a = (from ushr shift) and 0xFF
        val b = (to ushr shift) and 0xFF
        return (a + (b - a) * t).toInt().coerceIn(0, 255)
    }
    // Keep this helper JVM-unit-testable: avoid android.graphics.Color static stubs.
    return (channel(24) shl 24) or
        (channel(16) shl 16) or
        (channel(8) shl 8) or
        channel(0)
}

/**
 * Single source of truth for HTML CSS geometry scaled from logical CSS pixels
 * (min(w, h) / 360f) into export/preview pixel coordinates.
 */
internal object PlayerLayout {
    data class ClassicLayout(
        val cssScale: Float,
        val shaderScale: Float,
        val portrait: Boolean,
        val cardRect: RectF,
        val cardRad: Float,
        val artRect: RectF,
        val artRad: Float,
        val volRect: RectF,
        val stageCenterX: Float,
        val stageCenterY: Float,
        val infoLeft: Float,
        val infoRight: Float,
        val contentTop: Float,
        val titleSize: Float,
        val titleLineH: Float,
        val titleRowH: Float,
        val titleRowGap: Float,
        val eqPillW: Float,
        val eqPillH: Float,
        val eqPillPadX: Float,
        val eqBarW: Float,
        val eqBarGap: Float,
        val artistTop: Float,
        val artistSize: Float,
        val artistLineH: Float,
        val seekWrapTop: Float,
        val seekWrapFlowH: Float,
        val seekTrackH: Float,
        val timeMarginTop: Float,
        val timeSize: Float,
        val timeLineH: Float,
        val transportCenterY: Float,
        val primaryRadius: Float,
        val skipRadius: Float,
        val transportGap: Float,
        val volPadX: Float,
        val volGap: Float,
        val volTrackH: Float,
        val muteBtnW: Float,
        val muteBtnH: Float,
        val volMaxBtnW: Float,
        val volMaxBtnH: Float,
        val playCenterX: Float,
        val playCenterY: Float
    )

    data class LrcLayout(
        val cssScale: Float,
        val portrait: Boolean,
        val artRect: RectF,
        val artRad: Float,
        val innerArtRect: RectF,
        val innerArtRad: Float,
        val metaRect: RectF,
        val metaRad: Float,
        val metaPadX: Float,
        val metaPadY: Float,
        val metaGap: Float,
        val titleSize: Float,
        val titleLineH: Float,
        val artistMarginTop: Float,
        val artistSize: Float,
        val artistLineH: Float,
        val eqPillW: Float,
        val eqPillH: Float,
        val eqPillPadX: Float,
        val eqBarW: Float,
        val eqBarGap: Float,
        val lyricZoneLeft: Float,
        val lyricZoneWidth: Float,
        val lyricCenterX: Float,
        val lyricCenterY: Float,
        val lyricFontPx: Float,
        val lyricLineHeight: Float,
        val portalRect: RectF,
        val portalRad: Float,
        val stageCenterX: Float,
        val stageCenterY: Float
    )

    fun cssScale(width: Int, height: Int): Float = min(width, height) / 360f

    fun computeClassic(width: Int, height: Int, formatMode: VideoFormatMode): ClassicLayout {
        val s = cssScale(width, height).coerceAtLeast(0.01f)
        val cssW = width / s
        val cssH = height / s
        val portrait = formatMode == VideoFormatMode.PORTRAIT_916

        if (portrait) {
            val stageW = min(cssW, cssH * 9f / 16f)
            val stageInnerW = stageW * 0.89f // padding: 0 5.5%
            val cardW = classicPortraitCardWidth(stageInnerW)
            val cqw = cardW / 100f

            val artMargin = 3f * cqw
            val artSize = classicPortraitArtSize(cardW)
            val artW = artSize.width
            val artH = artSize.height

            val infoPadTop = 6.2f * cqw
            val infoPadSide = 6.8f * cqw
            val infoPadBottom = 6.8f * cqw
            val titleSize = 6.2f * cqw
            val titleLineH = titleSize * 1.22f
            val titleRowGap = 3.2f * cqw
            val eqPillH = (5.6f * cqw).coerceIn(21f, 27f)
            val eqPillPadX = (2.2f * cqw).coerceIn(8f, 11f)
            val eqBarW = (0.62f * cqw).coerceIn(2.2f, 2.9f)
            val eqBarGap = (0.65f * cqw).coerceIn(2.4f, 3.5f)
            val eqPillW = eqPillPadX * 2f + eqBarW * 5f + eqBarGap * 4f + 2f
            val titleRowH = max(titleLineH, eqPillH)

            val artistMarginTop = 0.8f * cqw
            val artistSize = 3.5f * cqw
            val artistLineH = artistSize * 1.2f
            val trackHeaderMB = 5.8f * cqw

            val seekTrackH = if (cssW <= 560f) 8f else 9f
            val seekWrapFlowH = 12f // min-height 28px + margin -8px 0
            val timeMarginTop = 1.6f * cqw
            val timeSize = 2.7f * cqw
            val timeLineH = timeSize * 1.15f
            val timelineMB = 4.6f * cqw

            val primarySize = 15.5f * cqw
            val skipSize = 11f * cqw
            val transportGap = 8.6f * cqw
            val transportMB = 6.6f * cqw

            val volH = 11.8f * cqw
            val volPadX = 4.6f * cqw + 1f
            val volGap = 3.2f * cqw
            val volTrackH = if (cssW <= 560f) 7f else 8f
            val muteBtnW = 4.2f * cqw
            val muteBtnH = 4.2f * cqw
            val volMaxBtnW = 4.9f * cqw
            val volMaxBtnH = 4.2f * cqw

            val infoH = infoPadTop + titleRowH + artistMarginTop + artistLineH + trackHeaderMB +
                seekWrapFlowH + timeMarginTop + timeLineH + timelineMB +
                primarySize + transportMB + volH + infoPadBottom
            val cardH = artMargin + artH + infoH
            val cardLeft = (cssW - cardW) * 0.5f
            val cardTop = (cssH - cardH) * 0.5f - cardH * 0.04f

            val cardRad = (6.2f * cqw).coerceIn(22f, 34f)
            val artRad = (4.6f * cqw).coerceIn(16f, 26f)
            val infoLeft = cardLeft + infoPadSide
            val infoRight = cardLeft + cardW - infoPadSide
            val contentTop = cardTop + artMargin + artH + infoPadTop
            val artistTop = contentTop + titleRowH + artistMarginTop
            val seekWrapTop = artistTop + artistLineH + trackHeaderMB
            val transportCenterY = seekWrapTop + seekWrapFlowH + timeMarginTop + timeLineH + timelineMB + primarySize * 0.5f
            val volTop = transportCenterY + primarySize * 0.5f + transportMB
            val playCenterX = (infoLeft + infoRight) * 0.5f
            val shaderScale = ((cardW * s) / 480f).coerceIn(0.42f, 2.2f)

            return ClassicLayout(
                cssScale = s,
                shaderScale = shaderScale,
                portrait = true,
                cardRect = RectF(cardLeft * s, cardTop * s, (cardLeft + cardW) * s, (cardTop + cardH) * s),
                cardRad = cardRad * s,
                artRect = RectF((cardLeft + artMargin) * s, (cardTop + artMargin) * s, (cardLeft + artMargin + artW) * s, (cardTop + artMargin + artH) * s),
                artRad = artRad * s,
                volRect = RectF(infoLeft * s, volTop * s, infoRight * s, (volTop + volH) * s),
                stageCenterX = (cardLeft + cardW * 0.5f) * s,
                stageCenterY = (cardTop + cardH * 0.5f) * s,
                infoLeft = infoLeft * s,
                infoRight = infoRight * s,
                contentTop = contentTop * s,
                titleSize = titleSize * s,
                titleLineH = titleLineH * s,
                titleRowH = titleRowH * s,
                titleRowGap = titleRowGap * s,
                eqPillW = eqPillW * s,
                eqPillH = eqPillH * s,
                eqPillPadX = eqPillPadX * s,
                eqBarW = eqBarW * s,
                eqBarGap = eqBarGap * s,
                artistTop = artistTop * s,
                artistSize = artistSize * s,
                artistLineH = artistLineH * s,
                seekWrapTop = seekWrapTop * s,
                seekWrapFlowH = seekWrapFlowH * s,
                seekTrackH = seekTrackH * s,
                timeMarginTop = timeMarginTop * s,
                timeSize = timeSize * s,
                timeLineH = timeLineH * s,
                transportCenterY = transportCenterY * s,
                primaryRadius = (primarySize * 0.5f) * s,
                skipRadius = (skipSize * 0.5f) * s,
                transportGap = transportGap * s,
                volPadX = volPadX * s,
                volGap = volGap * s,
                volTrackH = volTrackH * s,
                muteBtnW = muteBtnW * s,
                muteBtnH = muteBtnH * s,
                volMaxBtnW = volMaxBtnW * s,
                volMaxBtnH = volMaxBtnH * s,
                playCenterX = playCenterX * s,
                playCenterY = transportCenterY * s
            )
        }

        // Landscape 16:9: LEFT 60% = .info, RIGHT 40% = .art-panel
        val stageW = min(cssW, cssH * 16f / 9f)
        val stageInnerW = stageW * 0.91f // padding: 0 4.5%
        val cardW = min(stageInnerW, min(1420f, (cssH - 24f) * 2.08f))
        val cardH = classicLandscapeCardHeight(cardW)
        val cqw = cardW / 100f
        val cardLeft = (cssW - cardW) * 0.5f
        val cardTop = (cssH - cardH) * 0.5f
        val cardRad = (2.75f * cqw).coerceIn(18f, 40f)

        val artMargin = 2.2f * cqw
        val colSplitX = cardLeft + cardW * 0.60f
        val artLeft = colSplitX + artMargin
        val artRight = cardLeft + cardW - artMargin
        val artTop = cardTop + artMargin
        val artBottom = cardTop + cardH - artMargin
        val artRad = (2.0f * cqw).coerceIn(12f, 30f)

        val infoPadSide = if (cssW <= 560f) 4.4f * cqw else 5.4f * cqw
        val infoLeft = cardLeft + infoPadSide
        val infoRight = colSplitX - infoPadSide

        val titleSize = 3.5f * cqw
        val titleLineH = titleSize * 1.22f
        val titleRowGap = 1.4f * cqw
        val eqPillH = (2.3f * cqw).coerceIn(19f, 27f)
        val eqPillPadX = (0.78f * cqw).coerceIn(6.5f, 10.5f)
        val eqBarW = (0.22f * cqw).coerceIn(2.1f, 2.8f)
        val eqBarGap = (0.26f * cqw).coerceIn(2.2f, 3.5f)
        val eqPillW = eqPillPadX * 2f + eqBarW * 5f + eqBarGap * 4f + 2f
        val titleRowH = max(titleLineH, eqPillH)

        val artistMarginTop = 0.35f * cqw
        val artistSize = 1.54f * cqw
        val artistLineH = artistSize * 1.2f
        val trackHeaderMB = 4.1f * cqw

        val seekTrackH = if (cssW <= 560f) 8f else 9f
        val seekWrapFlowH = 12f
        val timeMarginTop = 0.65f * cqw
        val timeSize = 1.12f * cqw
        val timeLineH = timeSize * 1.15f
        val timelineMB = 2.55f * cqw

        val primarySize = 6.4f * cqw
        val skipSize = 4.5f * cqw
        val transportGap = 4.2f * cqw
        val transportMB = 4.35f * cqw

        val volH = 5.2f * cqw
        val volPadX = 2.05f * cqw + 1f
        val volGap = 1.5f * cqw
        val volTrackH = if (cssW <= 560f) 7f else 8f
        val muteBtnW = 1.75f * cqw
        val muteBtnH = 1.75f * cqw
        val volMaxBtnW = 2.05f * cqw
        val volMaxBtnH = 1.75f * cqw

        val infoContentH = titleRowH + artistMarginTop + artistLineH + trackHeaderMB +
            seekWrapFlowH + timeMarginTop + timeLineH + timelineMB +
            primarySize + transportMB + volH
        val contentTop = cardTop + (cardH - infoContentH) * 0.5f
        val artistTop = contentTop + titleRowH + artistMarginTop
        val seekWrapTop = artistTop + artistLineH + trackHeaderMB
        val transportCenterY = seekWrapTop + seekWrapFlowH + timeMarginTop + timeLineH + timelineMB + primarySize * 0.5f
        val volTop = transportCenterY + primarySize * 0.5f + transportMB
        val playCenterX = (infoLeft + infoRight) * 0.5f
        val shaderScale = ((cardW * s) / 1100f).coerceIn(0.42f, 2.2f)

        return ClassicLayout(
            cssScale = s,
            shaderScale = shaderScale,
            portrait = false,
            cardRect = RectF(cardLeft * s, cardTop * s, (cardLeft + cardW) * s, (cardTop + cardH) * s),
            cardRad = cardRad * s,
            artRect = RectF(artLeft * s, artTop * s, artRight * s, artBottom * s),
            artRad = artRad * s,
            volRect = RectF(infoLeft * s, volTop * s, infoRight * s, (volTop + volH) * s),
            stageCenterX = width * 0.5f,
            stageCenterY = height * 0.5f,
            infoLeft = infoLeft * s,
            infoRight = infoRight * s,
            contentTop = contentTop * s,
            titleSize = titleSize * s,
            titleLineH = titleLineH * s,
            titleRowH = titleRowH * s,
            titleRowGap = titleRowGap * s,
            eqPillW = eqPillW * s,
            eqPillH = eqPillH * s,
            eqPillPadX = eqPillPadX * s,
            eqBarW = eqBarW * s,
            eqBarGap = eqBarGap * s,
            artistTop = artistTop * s,
            artistSize = artistSize * s,
            artistLineH = artistLineH * s,
            seekWrapTop = seekWrapTop * s,
            seekWrapFlowH = seekWrapFlowH * s,
            seekTrackH = seekTrackH * s,
            timeMarginTop = timeMarginTop * s,
            timeSize = timeSize * s,
            timeLineH = timeLineH * s,
            transportCenterY = transportCenterY * s,
            primaryRadius = (primarySize * 0.5f) * s,
            skipRadius = (skipSize * 0.5f) * s,
            transportGap = transportGap * s,
            volPadX = volPadX * s,
            volGap = volGap * s,
            volTrackH = volTrackH * s,
            muteBtnW = muteBtnW * s,
            muteBtnH = muteBtnH * s,
            volMaxBtnW = volMaxBtnW * s,
            volMaxBtnH = volMaxBtnH * s,
            playCenterX = playCenterX * s,
            playCenterY = transportCenterY * s
        )
    }

    fun computeLrc(
        width: Int,
        height: Int,
        formatMode: VideoFormatMode,
        lyricRowCount: Int = 1
    ): LrcLayout {
        val s = cssScale(width, height).coerceAtLeast(0.01f)
        val cssW = width / s
        val cssH = height / s
        val portrait = formatMode == VideoFormatMode.PORTRAIT_916

        val artOuterRad = (cssW * 0.024f).coerceIn(18f, 28f)
        val artPad = (cssW * 0.006f).coerceIn(5f, 8f)
        val artInnerRad = (cssW * 0.019f).coerceIn(13f, 21f)
        val metaRad = (cssW * 0.019f).coerceIn(15f, 22f)
        val metaPadY = (cssW * 0.011f).coerceIn(9f, 14f)
        val metaPadX = (cssW * 0.013f).coerceIn(11f, 16f)
        val metaGap = 10f
        val eqPillH = 22f
        val eqPillPadX = 8f
        val eqBarW = (cssW * 0.0022f).coerceIn(2.1f, 2.8f)
        val eqBarGap = (cssW * 0.0026f).coerceIn(2.2f, 3.5f)
        val eqPillW = eqPillPadX * 2f + eqBarW * 5f + eqBarGap * 4f + 2f

        if (portrait) {
            val stageW = min(cssW, cssH * 9f / 16f)
            val stageH = min(cssH, cssW * 16f / 9f)
            val stagePadX = stageW * 0.07f
            val stagePadY = 36f
            val stageGap = (cssH * 0.06f).coerceIn(28f, 48f)
            val innerW = stageW - stagePadX * 2f
            val tplW = min(innerW * 0.76f, 290f)
            val tplGap = 12f
            val titleSize = 16f
            val titleLineH = titleSize * 1.22f
            val artistSize = 12.5f
            val artistLineH = artistSize * 1.22f
            val artistMarginTop = 2f
            val metaH = (metaPadY + 1f) * 2f + max(titleLineH + artistMarginTop + artistLineH, eqPillH)
            val fontPx = (cssW * 0.061f).coerceIn(23f, 34f)
            val lineHeight = fontPx * 1.25f
            val minLyricH = (cssH * 0.16f).coerceIn(84f, 140f)
            val lyricZoneH = max(minLyricH, max(1, lyricRowCount) * lineHeight + 0.28f * fontPx)
            val tplH = tplW + tplGap + metaH
            val totalH = lyricZoneH + stageGap + tplH
            val topY = (cssH - stageH) * 0.5f + stagePadY + ((stageH - stagePadY * 2f) - totalH) * 0.5f
            val artLeft = (cssW - tplW) * 0.5f
            val artTop = topY + lyricZoneH + stageGap
            val metaTop = artTop + tplW + tplGap
            val portalW = stageW * 0.80f
            val portalH = stageH * 0.58f

            return LrcLayout(
                cssScale = s,
                portrait = true,
                artRect = RectF(artLeft * s, artTop * s, (artLeft + tplW) * s, (artTop + tplW) * s),
                artRad = artOuterRad * s,
                innerArtRect = RectF(
                    (artLeft + artPad + 1f) * s, (artTop + artPad + 1f) * s,
                    (artLeft + tplW - artPad - 1f) * s, (artTop + tplW - artPad - 1f) * s
                ),
                innerArtRad = artInnerRad * s,
                metaRect = RectF(artLeft * s, metaTop * s, (artLeft + tplW) * s, (metaTop + metaH) * s),
                metaRad = metaRad * s,
                metaPadX = (metaPadX + 1f) * s,
                metaPadY = (metaPadY + 1f) * s,
                metaGap = metaGap * s,
                titleSize = titleSize * s,
                titleLineH = titleLineH * s,
                artistMarginTop = artistMarginTop * s,
                artistSize = artistSize * s,
                artistLineH = artistLineH * s,
                eqPillW = eqPillW * s,
                eqPillH = eqPillH * s,
                eqPillPadX = eqPillPadX * s,
                eqBarW = eqBarW * s,
                eqBarGap = eqBarGap * s,
                lyricZoneLeft = ((cssW - innerW) * 0.5f) * s,
                lyricZoneWidth = innerW * s,
                lyricCenterX = width * 0.5f,
                lyricCenterY = (topY + lyricZoneH * 0.5f) * s,
                lyricFontPx = fontPx * s,
                lyricLineHeight = lineHeight * s,
                portalRect = RectF(
                    (cssW * 0.5f - portalW * 0.5f) * s,
                    (cssH * 0.5f - portalH * 0.5f) * s,
                    (cssW * 0.5f + portalW * 0.5f) * s,
                    (cssH * 0.5f + portalH * 0.5f) * s
                ),
                portalRad = 28f * s,
                stageCenterX = width * 0.5f,
                stageCenterY = height * 0.5f
            )
        }

        // Landscape 16:9
        val stageW = min(cssW, cssH * 16f / 9f)
        val stageH = min(cssH, cssW * 9f / 16f)
        val stageLeft = (cssW - stageW) * 0.5f
        val stagePadX = stageW * 0.055f
        val stageGap = (cssW * 0.05f).coerceIn(22f, 76f)
        val innerW = stageW - stagePadX * 2f
        val tplW = (cssW * 0.235f).coerceIn(124f, 310f)
        val tplGap = (cssW * 0.011f).coerceIn(8f, 13f)
        val titleSize = (cssW * 0.013f).coerceIn(11f, 16.5f)
        val titleLineH = titleSize * 1.22f
        val artistSize = (cssW * 0.010f).coerceIn(9f, 12.5f)
        val artistLineH = artistSize * 1.22f
        val artistMarginTop = 2f
        val metaH = (metaPadY + 1f) * 2f + max(titleLineH + artistMarginTop + artistLineH, eqPillH)
        val tplH = tplW + tplGap + metaH
        val artLeft = stageLeft + stageW - stagePadX - tplW
        val artTop = (cssH - tplH) * 0.5f
        val metaTop = artTop + tplW + tplGap
        val fontPx = (cssW * 0.041f).coerceIn(18f, 58f)
        val lineHeight = fontPx * 1.25f
        val lyricZoneLeft = stageLeft + stagePadX
        val lyricZoneWidth = max(40f, innerW - tplW - stageGap)
        val portalW = stageW * 0.80f
        val portalH = stageH * 0.64f

        return LrcLayout(
            cssScale = s,
            portrait = false,
            artRect = RectF(artLeft * s, artTop * s, (artLeft + tplW) * s, (artTop + tplW) * s),
            artRad = artOuterRad * s,
            innerArtRect = RectF(
                (artLeft + artPad + 1f) * s, (artTop + artPad + 1f) * s,
                (artLeft + tplW - artPad - 1f) * s, (artTop + tplW - artPad - 1f) * s
            ),
            innerArtRad = artInnerRad * s,
            metaRect = RectF(artLeft * s, metaTop * s, (artLeft + tplW) * s, (metaTop + metaH) * s),
            metaRad = metaRad * s,
            metaPadX = (metaPadX + 1f) * s,
            metaPadY = (metaPadY + 1f) * s,
            metaGap = metaGap * s,
            titleSize = titleSize * s,
            titleLineH = titleLineH * s,
            artistMarginTop = artistMarginTop * s,
            artistSize = artistSize * s,
            artistLineH = artistLineH * s,
            eqPillW = eqPillW * s,
            eqPillH = eqPillH * s,
            eqPillPadX = eqPillPadX * s,
            eqBarW = eqBarW * s,
            eqBarGap = eqBarGap * s,
            lyricZoneLeft = lyricZoneLeft * s,
            lyricZoneWidth = lyricZoneWidth * s,
            lyricCenterX = (lyricZoneLeft + lyricZoneWidth * 0.5f) * s,
            lyricCenterY = height * 0.5f,
            lyricFontPx = fontPx * s,
            lyricLineHeight = lineHeight * s,
            portalRect = RectF(
                (cssW * 0.5f - portalW * 0.5f) * s,
                (cssH * 0.5f - portalH * 0.5f) * s,
                (cssW * 0.5f + portalW * 0.5f) * s,
                (cssH * 0.5f + portalH * 0.5f) * s
            ),
            portalRad = 28f * s,
            stageCenterX = width * 0.5f,
            stageCenterY = height * 0.5f
        )
    }
}

/**
 * Software overlay renderer shared by preview and offline export.
 * All geometry comes from PlayerLayout; FX layers are rendered onto an isolated
 * transparent bitmap and composited over the live player exactly like HTML #fxCanvas.
 */
class OverlayRenderer(context: Context) {
    private val appContext = context.applicationContext
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val marqueeMask = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val fxBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fxRenderer = FxOverlayRenderer(appContext)
    private var fxBitmap: Bitmap? = null
    private var fxCanvas: Canvas? = null
    private var introDissolveBitmap: Bitmap? = null
    private data class IntroDissolveCacheKey(
        val config: ExportConfig,
        val width: Int,
        val height: Int,
        val accent: Int,
        val accentBright: Int,
        val accentCream: Int,
        val portalLeft: Float,
        val portalTop: Float,
        val portalRight: Float,
        val portalBottom: Float,
        val portalRadius: Float
    )
    private var introDissolveCacheKey: IntroDissolveCacheKey? = null
    private var overlayBitmap: Bitmap? = null
    private var overlayCanvas: Canvas? = null
    private var accentCacheCover: Bitmap? = null
    private var accentCacheGeneration = 0
    private var accentCachePalette: AccentPalette? = null

    fun renderFrame(
        width: Int,
        height: Int,
        timeSec: Double,
        config: ExportConfig,
        timeline: ExactTimeline,
        cover: Bitmap,
        lyrics: List<LyricLine>,
        eq: EqFrame,
        lyricRowCount: Int = 1,
        showLiveIdle: Boolean = false,
        suppressFx: Boolean = false,
        playingSmooth: Float? = null
    ): Bitmap {
        val frameConfig = config.forRenderTarget(width, height)
        val bitmap = obtainOverlayBitmap(width, height)
        val canvas = overlayCanvas ?: Canvas(bitmap).also { overlayCanvas = it }
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val palette = if (frameConfig.themeMode == ThemeMode.ARCTIC) {
            AccentPalette.ARCTIC
        } else {
            val generation = cover.generationId
            if (accentCacheCover !== cover || accentCacheGeneration != generation) {
                accentCacheCover = cover
                accentCacheGeneration = generation
                accentCachePalette = MediaParsers.extractAccent(cover)
            }
            accentCachePalette ?: AccentPalette.ARCTIC
        }
        val accent = Color.rgb(palette.ar[0], palette.ar[1], palette.ar[2])
        val accentBright = Color.rgb(palette.br[0], palette.br[1], palette.br[2])
        val accentCream = Color.rgb(palette.cr[0], palette.cr[1], palette.cr[2])
        val lrc = lyrics.isNotEmpty()
        val playbackProgress = if (showLiveIdle) 0f else (
            playingSmooth ?: timeline.playingSmoothAt(timeSec).toFloat()
        ).coerceIn(0f, 1f)
        val isSilentTail = timeline.isSilentTail(timeSec)
        val isPlaying = playbackProgress > 0.001f
        val silentTailElapsedSec = if (isSilentTail) max(0.0, timeSec - timeline.availableMusicSec) else 0.0
        val playMorphOpacity = TransportGlyphTransition.playOpacity(
            timeSec, playbackProgress, isSilentTail, silentTailElapsedSec
        )
        val playMorphScale = TransportGlyphTransition.playScale(
            timeSec, playbackProgress, isSilentTail, silentTailElapsedSec
        )
        val primaryFillGlow = TransportGlyphTransition.primaryFillGlow(
            timeSec, playbackProgress, isSilentTail, silentTailElapsedSec
        )
        val primaryBorder = TransportGlyphTransition.primaryBorder(
            timeSec, playbackProgress, isSilentTail, silentTailElapsedSec
        )

        val unifiedFallbackIntro = isUnifiedFallbackIntro(frameConfig.fxIntroEnabled, timeSec)
        val transform = if (showLiveIdle || suppressFx || unifiedFallbackIntro) {
            StageTransform()
        } else {
            fxRenderer.stageTransformAt(timeSec, frameConfig, timeline.sequenceDurationSec, timeline.outroStartAt, hasLrc = lrc)
        }

        val classicLayout = if (!lrc) PlayerLayout.computeClassic(width, height, frameConfig.formatMode) else null
        val lrcLayout = if (lrc) PlayerLayout.computeLrc(width, height, frameConfig.formatMode, lyricRowCount) else null
        val pivotX = classicLayout?.stageCenterX ?: lrcLayout!!.stageCenterX
        val pivotY = classicLayout?.stageCenterY ?: lrcLayout!!.stageCenterY
        val cssScale = classicLayout?.cssScale ?: lrcLayout!!.cssScale

        if (transform.alpha > 0.001f) {
            val savedLayer = if (transform.alpha < 0.999f) {
                canvas.saveLayerAlpha(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    (transform.alpha.coerceIn(0f, 1f) * 255f).toInt()
                )
            } else {
                canvas.save()
            }
            canvas.translate(pivotX, pivotY + transform.offsetYCss * cssScale)
            canvas.scale(transform.scale, transform.scale)
            canvas.translate(-pivotX, -pivotY)
            if (lrc) {
                drawLrc(
                    canvas, lrcLayout!!, frameConfig, timeSec, eq, isPlaying,
                    primaryFillGlow, accent, accentBright
                )
            } else {
                drawClassic(
                    canvas, classicLayout!!, frameConfig, timeSec, timeline, eq, isPlaying,
                    playMorphOpacity, playMorphScale, primaryFillGlow, primaryBorder,
                    accent, accentBright, accentCream
                )
            }
            canvas.restoreToCount(savedLayer)
        }

        if (timeSec >= ExactTimeline.INTRO_DUR + ExactTimeline.INTRO_DISSOLVE_DUR) {
            introDissolveBitmap?.recycle()
            introDissolveBitmap = null
            introDissolveCacheKey = null
        }

        if (!showLiveIdle && !suppressFx) {
            if (frameConfig.fxIntroEnabled && timeSec < ExactTimeline.INTRO_DUR + ExactTimeline.INTRO_DISSOLVE_DUR) {
                val fx = obtainFxBitmap(width, height)
                fx.eraseColor(Color.TRANSPARENT)
                val basePortalRect = classicLayout?.cardRect ?: lrcLayout!!.portalRect
                val basePortalRad = classicLayout?.cardRad ?: lrcLayout!!.portalRad
                val portalScale = if (lrc) 1f else transform.scale
                val portalOffsetY = if (lrc) 0f else transform.offsetYCss * cssScale
                val portalRect = RectF(
                    pivotX + (basePortalRect.left - pivotX) * portalScale,
                    pivotY + portalOffsetY + (basePortalRect.top - pivotY) * portalScale,
                    pivotX + (basePortalRect.right - pivotX) * portalScale,
                    pivotY + portalOffsetY + (basePortalRect.bottom - pivotY) * portalScale
                )
                val portalRad = basePortalRad * portalScale
                val cacheKey = IntroDissolveCacheKey(
                    config = frameConfig,
                    width = width,
                    height = height,
                    accent = accent,
                    accentBright = accentBright,
                    accentCream = accentCream,
                    portalLeft = portalRect.left,
                    portalTop = portalRect.top,
                    portalRight = portalRect.right,
                    portalBottom = portalRect.bottom,
                    portalRadius = portalRad
                )
                if (timeSec >= ExactTimeline.INTRO_DUR) {
                    if (introDissolveBitmap == null || introDissolveCacheKey != cacheKey) {
                        introDissolveBitmap?.recycle()
                        fx.eraseColor(Color.TRANSPARENT)
                        fxRenderer.drawIntro(
                            (fxCanvas ?: Canvas(fx).also { fxCanvas = it }),
                            width, height, ExactTimeline.INTRO_DUR, frameConfig,
                            accent, accentBright, accentCream, portalRect, portalRad
                        )
                        introDissolveBitmap = Bitmap.createBitmap(fx)
                        introDissolveCacheKey = cacheKey
                    }
                    val dissolve = timeline.introOpacity(timeSec)
                    fxBitmapPaint.alpha = (dissolve.coerceIn(0f, 1f) * 255f).toInt()
                    introDissolveBitmap?.let { canvas.drawBitmap(it, 0f, 0f, fxBitmapPaint) }
                    fxBitmapPaint.alpha = 255
                } else {
                    fx.eraseColor(Color.TRANSPARENT)
                    fxRenderer.drawIntro(
                        (fxCanvas ?: Canvas(fx).also { fxCanvas = it }),
                        width, height, timeSec, frameConfig,
                        accent, accentBright, accentCream, portalRect, portalRad
                    )
                    val dissolve = timeline.introOpacity(timeSec)
                    fxBitmapPaint.alpha = (dissolve.coerceIn(0f, 1f) * 255f).toInt()
                    canvas.drawBitmap(fx, 0f, 0f, fxBitmapPaint)
                    fxBitmapPaint.alpha = 255
                }
            } else if (frameConfig.fxOutroEnabled && timeline.isOutroFrame(timeSec)) {
                val fx = obtainFxBitmap(width, height)
                fx.eraseColor(Color.TRANSPARENT)
                fxRenderer.drawOutro(
                    (fxCanvas ?: Canvas(fx).also { fxCanvas = it }), width, height, timeline.outroLocalTime(timeSec), frameConfig,
                    accent, accentBright, accentCream
                )
                fxBitmapPaint.alpha = 255
                canvas.drawBitmap(fx, 0f, 0f, fxBitmapPaint)
            }
        }
        return bitmap
    }

    fun stageTransformAt(
        timeSec: Double,
        config: ExportConfig,
        timeline: ExactTimeline,
        hasLrc: Boolean = false,
        width: Int? = null,
        height: Int? = null
    ): StageTransform {
        val frameConfig = if (width != null && height != null) {
            config.forRenderTarget(width, height)
        } else config
        return fxRenderer.stageTransformAt(
            timeSec, frameConfig, timeline.sequenceDurationSec, timeline.outroStartAt, hasLrc
        )
    }

    fun clearAccentCache() {
        accentCacheCover = null
        accentCacheGeneration = 0
        accentCachePalette = null
    }

    fun release() {
        fxBitmap?.recycle()
        fxBitmap = null
        fxCanvas = null
        introDissolveBitmap?.recycle()
        introDissolveBitmap = null
        introDissolveCacheKey = null
        overlayBitmap?.recycle()
        overlayBitmap = null
        overlayCanvas = null
        clearAccentCache()
    }

    private fun obtainOverlayBitmap(width: Int, height: Int): Bitmap {
        val current = overlayBitmap
        if (current != null && !current.isRecycled && current.width == width && current.height == height) {
            return current
        }
        current?.recycle()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            overlayBitmap = it
            overlayCanvas = Canvas(it)
        }
    }

    private fun obtainFxBitmap(width: Int, height: Int): Bitmap {
        val current = fxBitmap
        if (current != null && !current.isRecycled && current.width == width && current.height == height) {
            return current
        }
        current?.recycle()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            fxBitmap = it
            fxCanvas = Canvas(it)
        }
    }

    private fun drawClassic(
        c: Canvas,
        layout: PlayerLayout.ClassicLayout,
        cfg: ExportConfig,
        t: Double,
        timeline: ExactTimeline,
        eq: EqFrame,
        playing: Boolean,
        playMorphOpacity: Float,
        playMorphScale: Float,
        primaryFillGlow: Float,
        primaryBorder: Float,
        accent: Int,
        accentBright: Int,
        accentCream: Int
    ) {
        val s = layout.cssScale
        val infoWidth = layout.infoRight - layout.infoLeft

        // Title marquee (strictly bounded before EQ pill)
        val eqLeft = layout.infoRight - layout.eqPillW
        val titleMaxW = max(10f, eqLeft - layout.titleRowGap - layout.infoLeft)
        val titleCenterY = layout.contentTop + layout.titleRowH * 0.5f
        drawMarqueeTitle(
            c = c,
            title = cfg.title,
            x = layout.infoLeft,
            centerY = titleCenterY,
            maxWidth = titleMaxW,
            size = layout.titleSize,
            cssScale = s,
            timeSec = t,
            isLrc = false,
            letterSpacing = -0.035f,
            withShadow = true,
            gapBaseCss = layout.cardRect.width() / s
        )

        // EQ pill centered vertically on title row
        val eqTop = titleCenterY - layout.eqPillH * 0.5f
        drawEqPill(
            c, eqLeft, eqTop,
            layout.eqPillW, layout.eqPillH, layout.eqBarW, layout.eqBarGap,
            s, eq, playing, primaryFillGlow, accent, accentBright
        )

        // Artist name (Inter Medium 500, -0.015em, ellipsized)
        textPaint.reset()
        textPaint.isAntiAlias = true
        textPaint.isSubpixelText = true
        textPaint.textSize = layout.artistSize
        textPaint.typeface = ReferenceFonts.load().medium
        textPaint.letterSpacing = -0.015f
        textPaint.color = Color.argb(209, 236, 242, 248) // rgba(236,242,248,.82)
        val artistDisplay = TextUtils.ellipsize(cfg.artist, textPaint, infoWidth, TextUtils.TruncateAt.END).toString()
        val artistFm = textPaint.fontMetrics
        val artistBaseline = (layout.artistTop + layout.artistLineH * 0.5f) - (artistFm.ascent + artistFm.descent) * 0.5f
        c.drawText(artistDisplay, layout.infoLeft, artistBaseline, textPaint)
        textPaint.letterSpacing = 0f

        // Recessed glass groove seekbar + tabular timestamps
        val seekCenterY = layout.seekWrapTop + layout.seekWrapFlowH * 0.5f
        drawSeek(
            c = c,
            x = layout.infoLeft,
            centerY = seekCenterY,
            width = infoWidth,
            trackHeight = layout.seekTrackH,
            wrapBottom = layout.seekWrapTop + layout.seekWrapFlowH,
            current = t,
            timeline = timeline,
            s = s,
            accent = accent,
            accentBright = accentBright,
            timeMarginTop = layout.timeMarginTop,
            timeSize = layout.timeSize,
            timeLineH = layout.timeLineH
        )

        // Symmetric 3-button transport row
        drawTransport(
            c = c,
            cx = layout.playCenterX,
            cy = layout.transportCenterY,
            primaryRadius = layout.primaryRadius,
            skipRadius = layout.skipRadius,
            gap = layout.transportGap,
            s = s,
            accent = accent,
            accentBright = accentBright,
            bassEnergy = eq.bassEnergy,
            time = t,
            playMorphOpacity = playMorphOpacity,
            playMorphScale = playMorphScale,
            primaryFillGlow = primaryFillGlow,
            primaryBorder = primaryBorder,
        )

        // Volume pill controls (glass pill body itself is rendered by liquid_glass.frag)
        drawVolume(
            c = c,
            rect = layout.volRect,
            padX = layout.volPadX,
            gap = layout.volGap,
            trackHeight = layout.volTrackH,
            muteW = layout.muteBtnW,
            muteH = layout.muteBtnH,
            maxW = layout.volMaxBtnW,
            maxH = layout.volMaxBtnH,
            volume = cfg.volume,
            s = s,
            accentBright = accentBright,
            accentCream = accentCream
        )
    }

    private fun drawLrc(
        c: Canvas,
        layout: PlayerLayout.LrcLayout,
        cfg: ExportConfig,
        t: Double,
        eq: EqFrame,
        playing: Boolean,
        primaryFillGlow: Float,
        accent: Int,
        accentBright: Int
    ) {
        val s = layout.cssScale
        val innerLeft = layout.metaRect.left + layout.metaPadX
        val innerRight = layout.metaRect.right - layout.metaPadX
        val eqLeft = innerRight - layout.eqPillW
        val textMaxW = max(10f, eqLeft - layout.metaGap - innerLeft)

        val textBlockH = layout.titleLineH + layout.artistMarginTop + layout.artistLineH
        val metaCenterY = layout.metaRect.centerY()
        val titleTop = metaCenterY - textBlockH * 0.5f
        val titleCenterY = titleTop + layout.titleLineH * 0.5f

        drawMarqueeTitle(
            c = c,
            title = cfg.title,
            x = innerLeft,
            centerY = titleCenterY,
            maxWidth = textMaxW,
            size = layout.titleSize,
            cssScale = s,
            timeSec = t,
            isLrc = true,
            letterSpacing = -0.025f,
            withShadow = false,
            gapBaseCss = c.width.toFloat() / s
        )

        textPaint.reset()
        textPaint.isAntiAlias = true
        textPaint.isSubpixelText = true
        textPaint.textSize = layout.artistSize
        textPaint.typeface = ReferenceFonts.load().regular
        textPaint.color = Color.argb(189, 232, 240, 248) // var(--muted) rgba(232,240,248,.74)
        val artistDisplay = TextUtils.ellipsize(cfg.artist, textPaint, textMaxW, TextUtils.TruncateAt.END).toString()
        val artistFm = textPaint.fontMetrics
        val artistCenterY = titleTop + layout.titleLineH + layout.artistMarginTop + layout.artistLineH * 0.5f
        val artistBaseline = artistCenterY - (artistFm.ascent + artistFm.descent) * 0.5f
        c.drawText(artistDisplay, innerLeft, artistBaseline, textPaint)

        drawEqPill(
            c, eqLeft, metaCenterY - layout.eqPillH * 0.5f,
            layout.eqPillW, layout.eqPillH, layout.eqBarW, layout.eqBarGap,
            s, eq, playing, primaryFillGlow, accent, accentBright
        )
    }

    private fun drawMarqueeTitle(
        c: Canvas,
        title: String,
        x: Float,
        centerY: Float,
        maxWidth: Float,
        size: Float,
        cssScale: Float,
        timeSec: Double,
        isLrc: Boolean,
        letterSpacing: Float,
        withShadow: Boolean,
        gapBaseCss: Float
    ) {
        val clean = title.trim().ifEmpty { "Midnight Echoes" }
        p.reset()
        p.isAntiAlias = true
        p.isSubpixelText = true
        p.color = Color.WHITE
        p.textSize = size
        p.typeface = ReferenceFonts.load().bold
        p.letterSpacing = letterSpacing
        p.textAlign = Paint.Align.LEFT
        if (withShadow) {
            p.setShadowLayer(cssBlurToSkiaRadius(18f, cssScale), 0f, 2f * cssScale, Color.argb(82, 0, 0, 0))
        }
        val fm = p.fontMetrics
        val baseline = centerY - (fm.ascent + fm.descent) * 0.5f
        val textWidth = p.measureText(clean)
        if (textWidth <= maxWidth + 2f * cssScale) {
            c.drawText(clean, x, baseline, p)
            p.clearShadowLayer()
            p.letterSpacing = 0f
            return
        }

        val cssMaxW = maxWidth / max(cssScale, 0.01f)
        val gapCss = if (isLrc) (gapBaseCss * 0.04f).coerceIn(24f, 42f) else (gapBaseCss * 0.032f).coerceIn(28f, 48f)
        val gap = gapCss * cssScale
        val dist = textWidth + gap
        val speedCss = if (isLrc) (cssMaxW * 0.16f).coerceIn(24f, 40f) else (cssMaxW * 0.095f).coerceIn(26f, 44f)
        val speed = speedCss * cssScale
        val dur = dist / max(speed, 1f)
        val cycle = 6.0 + dur
        val phase = ((timeSec % cycle) + cycle) % cycle
        val offset = when {
            phase < 3.0 -> 0f
            phase < 3.0 + dur -> ((phase - 3.0) * speed).toFloat().coerceIn(0f, dist)
            else -> dist
        }
        val scrolling = phase >= 3.12 && phase < 3.0 + dur
        val layerTop = baseline + fm.ascent - 27f * cssScale
        val layerBottom = baseline + fm.descent + 27f * cssScale
        val clipLeft = x - 2f * cssScale
        val clipRight = x + maxWidth
        val layer = c.saveLayer(clipLeft, layerTop, clipRight, layerBottom, null)
        c.clipRect(clipLeft, layerTop, clipRight, layerBottom)
        c.drawText(clean, x - offset, baseline, p)
        c.drawText(clean, x + dist - offset, baseline, p)
        p.clearShadowLayer()
        p.letterSpacing = 0f

        val leftStop = if (scrolling) (if (isLrc) 0.05f else 0.035f) else 0f
        val rightStop = if (isLrc) 0.91f else 0.93f
        marqueeMask.color = Color.WHITE
        marqueeMask.shader = if (scrolling) {
            LinearGradient(
                clipLeft, 0f, clipRight, 0f,
                intArrayOf(Color.TRANSPARENT, Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                floatArrayOf(0f, leftStop, rightStop, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            LinearGradient(
                clipLeft, 0f, clipRight, 0f,
                intArrayOf(Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                floatArrayOf(0f, rightStop, 1f),
                Shader.TileMode.CLAMP
            )
        }
        c.drawRect(x - 2f * cssScale, layerTop, x + maxWidth, layerBottom, marqueeMask)
        marqueeMask.color = Color.WHITE
        marqueeMask.shader = null
        c.restoreToCount(layer)
    }

    private fun drawEqPill(
        c: Canvas,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        barW: Float,
        barGap: Float,
        s: Float,
        eq: EqFrame,
        playing: Boolean,
        primaryFillGlow: Float,
        accent: Int,
        accentBright: Int
    ) {
        val rect = RectF(x, y, x + w, y + h)
        val radius = h * 0.5f

        val glowProgress = primaryFillGlow.coerceIn(0f, 1f)
        if (glowProgress > 0.001f) {
            val shapePath = Path().apply {
                addRoundRect(rect, radius, radius, Path.Direction.CW)
            }
            c.save()
            c.clipOutPath(shapePath)
            p.reset()
            p.isAntiAlias = true
            p.style = Paint.Style.FILL
            p.color = Color.WHITE
            p.setShadowLayer(
                cssBlurToSkiaRadius(15f, s), 0f, 0f,
                withAlpha(accent, (0.28f * glowProgress).toDouble())
            )
            c.drawRoundRect(rect, radius, radius, p)
            p.clearShadowLayer()
            c.restore()
        }

        p.reset()
        p.isAntiAlias = true
        p.style = Paint.Style.FILL
        p.color = Color.argb(12, 255, 255, 255) // rgba(255,255,255,.045)
        c.drawRoundRect(rect, radius, radius, p)

        // Hairline glass border
        p.style = Paint.Style.STROKE
        p.strokeWidth = max(0.8f, s)
        val borderIdle = Color.argb(66, 255, 255, 255)
        val borderActive = withAlpha(accentBright, 0.46)
        p.color = interpolateArgb(borderIdle, borderActive, glowProgress)
        val borderInset = p.strokeWidth * 0.5f
        val borderRect = RectF(rect).apply { inset(borderInset, borderInset) }
        val innerRadius = max(0f, radius - borderInset)
        c.drawRoundRect(borderRect, innerRadius, innerRadius, p)

        // A one-CSS-pixel specular strip clipped strictly to the inner border.
        val highlightPath = Path().apply {
            addRoundRect(borderRect, innerRadius, innerRadius, Path.Direction.CW)
        }
        c.save()
        c.clipPath(highlightPath)
        p.style = Paint.Style.FILL
        p.color = Color.WHITE
        p.shader = LinearGradient(
            0f, rect.top, 0f, rect.top + 2.5f * s,
            intArrayOf(Color.argb(if (playing) 71 else 66, 255, 255, 255), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        c.drawRect(rect.left, rect.top, rect.right, rect.top + 2.5f * s, p)
        p.color = Color.WHITE
        p.shader = null
        c.restore()

        // 5 symmetrical vertically centered bars with vertical gradient
        val innerH = (h - 2f * s) * 0.66f
        val cy = y + h * 0.5f
        val totalBarsW = barW * 5f + barGap * 4f
        var bx = x + (w - totalBarsW) * 0.5f
        for (i in 0 until 5) {
            val level = eq.bars.getOrElse(i) { 0.24f }.coerceIn(0.08f, 1f)
            val bh = max(2f * s, innerH * level)
            val barRect = RectF(bx, cy - bh * 0.5f, bx + barW, cy + bh * 0.5f)
            p.color = Color.WHITE
            p.shader = LinearGradient(
                0f, barRect.top, 0f, barRect.bottom,
                intArrayOf(accentBright, accent),
                null,
                Shader.TileMode.CLAMP
            )
            p.setShadowLayer(cssBlurToSkiaRadius(7f, s), 0f, 0f, withAlpha(accent, 0.52))
            c.drawRoundRect(barRect, barW * 0.5f, barW * 0.5f, p)
            p.clearShadowLayer()
            p.color = Color.WHITE
            p.shader = null
            bx += barW + barGap
        }
    }

    private fun drawSeek(
        c: Canvas,
        x: Float,
        centerY: Float,
        width: Float,
        trackHeight: Float,
        wrapBottom: Float,
        current: Double,
        timeline: ExactTimeline,
        s: Float,
        accent: Int,
        accentBright: Int,
        timeMarginTop: Float,
        timeSize: Float,
        timeLineH: Float
    ) {
        val top = centerY - trackHeight * 0.5f
        val trackRect = RectF(x, top, x + width, top + trackHeight)
        val radius = trackHeight * 0.5f

        val ratio = if (timeline.trackDurationSec > 0.0) {
            ((timeline.safeClipStartSec + current) / timeline.trackDurationSec).toFloat().coerceIn(0f, 1f)
        } else {
            (current / max(0.01, timeline.sequenceDurationSec)).toFloat().coerceIn(0f, 1f)
        }

        drawRecessedGroove(
            c, trackRect, radius, ratio, s,
            accent, accentBright, withAlpha(accent, 0.34), cssBlurToSkiaRadius(10f, s)
        )

        // Timestamps with tabular numerals
        p.reset()
        p.isAntiAlias = true
        p.isSubpixelText = true
        p.textSize = timeSize
        p.typeface = ReferenceFonts.load().regular
        p.fontFeatureSettings = "tnum"
        p.color = Color.argb(204, 232, 238, 246) // rgba(232,238,246,.80)
        val fm = p.fontMetrics
        val baseline = (wrapBottom + timeMarginTop + timeLineH * 0.5f) - (fm.ascent + fm.descent) * 0.5f

        p.textAlign = Paint.Align.LEFT
        c.drawText(formatTime(timeline.safeClipStartSec + current), x, baseline, p)

        val remaining = max(0.0, timeline.trackDurationSec - (timeline.safeClipStartSec + current))
        val remainingText = if (remaining <= 0.0) "-0:00" else "-" + formatTime(remaining)
        p.textAlign = Paint.Align.RIGHT
        c.drawText(remainingText, x + width, baseline, p)
        p.textAlign = Paint.Align.LEFT
        p.fontFeatureSettings = null
    }

    private fun drawRecessedGroove(
        c: Canvas,
        trackRect: RectF,
        radius: Float,
        ratio: Float,
        s: Float,
        startColor: Int,
        endColor: Int,
        glowColor: Int,
        glowRadius: Float
    ) {
        // Subtle 1px bottom outer lip highlight: 0 1px 0 rgba(255,255,255,.06)
        p.reset()
        p.isAntiAlias = true
        p.style = Paint.Style.FILL
        p.color = Color.argb(15, 255, 255, 255)
        c.drawRoundRect(
            trackRect.left, trackRect.top + s,
            trackRect.right, trackRect.bottom + s,
            radius, radius, p
        )

        // Groove background rgba(0,0,0,.46)
        p.color = Color.argb(117, 0, 0, 0)
        c.drawRoundRect(trackRect, radius, radius, p)

        // Clip inner shadow & fill inside groove
        val clip = Path().apply { addRoundRect(trackRect, radius, radius, Path.Direction.CW) }
        c.save()
        c.clipPath(clip)

        // Inset top shadow rgba(0,0,0,.68)
        p.color = Color.WHITE
        p.shader = LinearGradient(
            0f, trackRect.top, 0f, trackRect.top + max(3f * s, trackRect.height() * 0.55f),
            intArrayOf(Color.argb(173, 0, 0, 0), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        c.drawRect(trackRect, p)
        p.color = Color.WHITE
        p.shader = null

        // Clipped rounded inset stroke keeps the shadow wrapped around groove ends.
        p.style = Paint.Style.STROKE
        p.color = Color.BLACK
        p.strokeWidth = max(4f * s, 3f)
        p.setShadowLayer(
            cssBlurToSkiaRadius(4f, s), 0f, 1.5f * s, Color.argb(173, 0, 0, 0)
        )
        // Keep the opaque stroke outside the groove. The clip admits only its soft
        // blurred edge, matching the CSS inset shadow without a solid black inner ring.
        val strokeHalf = p.strokeWidth * 0.5f
        val outsideStrokeRect = RectF(trackRect).apply { inset(-strokeHalf, -strokeHalf) }
        c.drawRoundRect(
            outsideStrokeRect, radius + strokeHalf, radius + strokeHalf, p
        )
        p.clearShadowLayer()
        p.style = Paint.Style.FILL

        val pad = 2.5f * s
        val innerLeft = trackRect.left + pad
        val innerTop = trackRect.top + pad
        val innerRight = trackRect.right - pad
        val innerBottom = trackRect.bottom - pad
        val innerW = max(0f, innerRight - innerLeft)
        val innerH = max(1f, innerBottom - innerTop)
        val fillW = innerW * ratio.coerceIn(0f, 1f)
        if (fillW > 0.5f) {
            val fillRect = RectF(innerLeft, innerTop, innerLeft + fillW, innerBottom)
            val fillRad = min(innerH * 0.5f, fillW * 0.5f)
            p.color = Color.WHITE
            p.shader = LinearGradient(
                fillRect.left, 0f, fillRect.right, 0f,
                intArrayOf(startColor, endColor),
                null,
                Shader.TileMode.CLAMP
            )
            p.setShadowLayer(glowRadius, 0f, 0f, glowColor)
            c.drawRoundRect(fillRect, fillRad, fillRad, p)
            p.clearShadowLayer()
            p.color = Color.WHITE
            p.shader = null
        }
        c.restore()

        // Groove border 1px solid rgba(255,255,255,.13)
        p.style = Paint.Style.STROKE
        p.strokeWidth = max(0.8f, s)
        p.color = Color.argb(33, 255, 255, 255)
        val borderInset = p.strokeWidth * 0.5f
        val borderRect = RectF(trackRect).apply { inset(borderInset, borderInset) }
        c.drawRoundRect(borderRect, max(0f, radius - borderInset), max(0f, radius - borderInset), p)
        p.style = Paint.Style.FILL
    }

    private fun drawTransport(
        c: Canvas,
        cx: Float,
        cy: Float,
        primaryRadius: Float,
        skipRadius: Float,
        gap: Float,
        s: Float,
        accent: Int,
        accentBright: Int,
        bassEnergy: Float,
        time: Double,
        playMorphOpacity: Float,
        playMorphScale: Float,
        primaryFillGlow: Float,
        primaryBorder: Float
    ) {
        val centerOffset = primaryRadius + gap + skipRadius
        val leftX = cx - centerOffset
        val rightX = cx + centerOffset
        val beat = bassEnergy.coerceIn(0f, 1f)
        val playingMix = primaryBorder.coerceIn(0f, 1f)
        val primaryFillMix = primaryFillGlow.coerceIn(0f, 1f)

        fun drawSkip(center: Float, next: Boolean) {
            p.reset()
            p.isAntiAlias = true
            p.style = Paint.Style.FILL
            p.color = Color.argb(10, 255, 255, 255) // rgba(255,255,255,.04)
            c.drawCircle(center, cy, skipRadius, p)

            p.style = Paint.Style.STROKE
            p.strokeWidth = max(0.8f, s)
            p.color = interpolateArgb(
                Color.argb(66, 255, 255, 255),
                withAlpha(accentBright, 0.38),
                playingMix
            )
            c.drawCircle(center, cy, max(0f, skipRadius - p.strokeWidth * 0.5f), p)

            // CSS top inset is a clipped one-pixel strip, not a second full rim.
            val insetRadius = max(1f, skipRadius - p.strokeWidth)
            val highlightPath = Path().apply {
                addCircle(center, cy, insetRadius, Path.Direction.CW)
            }
            c.save()
            c.clipPath(highlightPath)
            val insetTopArc = Path().apply {
                arcTo(RectF(center - insetRadius, cy - insetRadius, center + insetRadius, cy + insetRadius), 180f, 180f, false)
            }
            p.style = Paint.Style.STROKE
            p.strokeWidth = max(0.8f, s)
            p.color = Color.WHITE
            p.shader = LinearGradient(
                0f, cy - insetRadius, 0f, cy + insetRadius * 0.12f,
                intArrayOf(Color.argb(66, 255, 255, 255), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
            c.drawPath(insetTopArc, p)
            p.color = Color.WHITE
            p.shader = null
            c.restore()

            p.style = Paint.Style.FILL
            // Exact HTML SVG skip icon (45% of button diameter, viewBox 24x24)
            val iconSize = skipRadius * 2f * 0.45f
            val u = iconSize / 24f
            p.color = Color.argb(240, 246, 251, 255)
            c.save()
            c.translate(center - iconSize * 0.5f, cy - iconSize * 0.5f)
            c.scale(u, u)
            if (!next) {
                p.style = Paint.Style.FILL
                c.drawRoundRect(5f, 5.5f, 7f, 18.5f, 1f, 1f, p)
                val tri = Path().apply {
                    moveTo(18.2f, 6.1f)
                    appendSvgArc(this, 18.2f, 6.1f, 19.7f, 6.95f, 1f, sweepClockwise = true)
                    lineTo(19.7f, 17.05f)
                    appendSvgArc(this, 19.7f, 17.05f, 18.2f, 17.9f, 1f, sweepClockwise = true)
                    lineTo(9.8f, 12.85f)
                    appendSvgArc(this, 9.8f, 12.85f, 9.8f, 11.15f, 1f, sweepClockwise = true)
                    close()
                }
                c.drawPath(tri, p)
            } else {
                p.style = Paint.Style.FILL
                c.drawRoundRect(17f, 5.5f, 19f, 18.5f, 1f, 1f, p)
                val tri = Path().apply {
                    moveTo(5.8f, 6.1f)
                    appendSvgArc(this, 5.8f, 6.1f, 4.3f, 6.95f, 1f, sweepClockwise = false)
                    lineTo(4.3f, 17.05f)
                    appendSvgArc(this, 4.3f, 17.05f, 5.8f, 17.9f, 1f, sweepClockwise = false)
                    lineTo(14.2f, 12.85f)
                    appendSvgArc(this, 14.2f, 12.85f, 14.2f, 11.15f, 1f, sweepClockwise = false)
                    close()
                }
                c.drawPath(tri, p)
            }
            c.restore()
        }

        drawSkip(leftX, false)
        drawSkip(rightX, true)

        // CSS box-shadow is rendered with an opaque source paint and clipped to the exterior.
        if (primaryFillMix > 0.001f) {
            val shapePath = Path().apply {
                addCircle(cx, cy, primaryRadius, Path.Direction.CW)
            }
            c.save()
            c.clipOutPath(shapePath)
            p.reset()
            p.isAntiAlias = true
            p.style = Paint.Style.FILL
            p.color = Color.WHITE
            val glowAlpha = (0.22f + beat * 0.28f) * primaryFillMix
            p.setShadowLayer(
                cssBlurToSkiaRadius(20f + beat * 20f, s),
                0f, 0f, withAlpha(accent, glowAlpha.toDouble())
            )
            c.drawCircle(cx, cy, primaryRadius, p)
            p.clearShadowLayer()
            c.restore()
        }

        p.reset()
        p.isAntiAlias = true
        p.style = Paint.Style.FILL
        p.color = interpolateArgb(
            Color.argb(12, 255, 255, 255),
            withAlpha(accent, 0.07),
            primaryFillMix
        )
        c.drawCircle(cx, cy, primaryRadius, p)

        p.style = Paint.Style.STROKE
        p.strokeWidth = max(0.8f, s)
        p.color = interpolateArgb(
            Color.argb(74, 255, 255, 255),
            withAlpha(accentBright, 0.64),
            playingMix
        )
        c.drawCircle(cx, cy, max(0f, primaryRadius - p.strokeWidth * 0.5f), p)

        // CSS top inset is clipped inside the button's border, independently of its rim.
        val primaryInsetPath = Path().apply {
            addCircle(cx, cy, max(1f, primaryRadius - p.strokeWidth), Path.Direction.CW)
        }
        c.save()
        c.clipPath(primaryInsetPath)
        val primaryInsetRadius = max(1f, primaryRadius - p.strokeWidth)
        val primaryInsetArc = Path().apply {
            arcTo(RectF(cx - primaryInsetRadius, cy - primaryInsetRadius, cx + primaryInsetRadius, cy + primaryInsetRadius), 180f, 180f, false)
        }
        p.style = Paint.Style.STROKE
        p.strokeWidth = max(0.8f, s)
        p.color = Color.WHITE
        p.shader = LinearGradient(
            0f, cy - primaryInsetRadius, 0f, cy + primaryInsetRadius * 0.12f,
            intArrayOf(Color.argb((77f + 10f * playingMix).toInt(), 255, 255, 255), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        c.drawPath(primaryInsetArc, p)
        p.color = Color.WHITE
        p.shader = null
        c.restore()
        p.style = Paint.Style.STROKE

        // Staggered 2.1s ease-out rippleOut rings
        if (primaryFillMix > 0.001f) {
            val rippleTime = time
            for (delay in doubleArrayOf(0.0, 1.05)) {
                if (rippleTime < delay) continue
                val local = ((rippleTime - delay) % 2.1 + 2.1) % 2.1
                val progress = local / 2.1
                val eased = ExactTimeline.cubicBezier(progress, 0.0, 0.0, 0.58, 1.0)
                val alphaFactor = rippleOutAlpha(progress).toDouble()
                val finalAlpha = alphaFactor * 0.64 * primaryFillMix
                if (finalAlpha > 0.004) {
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = max(0.8f, 1.2f * s)
                    p.color = withAlpha(accentBright, finalAlpha)
                    c.drawCircle(cx, cy, (primaryRadius + s) * (1f + 0.58f * eased.toFloat()), p)
                }
            }
        }

        // Morph the play and pause SVG shapes with opacity and scale.
        val iconSize = primaryRadius * 2f * 0.42f
        val playAlpha = (1f - playMorphOpacity).coerceIn(0f, 1f)
        val pauseAlpha = playMorphOpacity.coerceIn(0f, 1f)
        val morph = playMorphScale
        fun drawPlayGlyph(alpha: Float) {
            if (alpha <= 0.001f) return
            val scale = TransportGlyphScale.play(morph)
            val u = iconSize * scale / 24f
            p.style = Paint.Style.FILL
            p.color = Color.argb((alpha * 255f).toInt(), 246, 251, 255)
            c.save()
            c.translate(cx - iconSize * scale * 0.5f, cy - iconSize * scale * 0.5f)
            c.scale(u, u)
            val playPath = Path().apply {
                moveTo(8.9f, 6.3f)
                cubicTo(8.9f, 5.3f, 10.0f, 4.7f, 10.8f, 5.3f)
                lineTo(19.4f, 11.0f)
                cubicTo(20.1f, 11.5f, 20.1f, 12.5f, 19.4f, 13.0f)
                lineTo(10.8f, 18.7f)
                cubicTo(10.0f, 19.3f, 8.9f, 18.7f, 8.9f, 17.7f)
                close()
            }
            c.drawPath(playPath, p)
            c.restore()
        }
        fun drawPauseGlyph(alpha: Float) {
            if (alpha <= 0.001f) return
            val scale = TransportGlyphScale.pause(morph)
            val u = iconSize * scale / 24f
            p.style = Paint.Style.FILL
            p.color = Color.argb((alpha * 255f).toInt(), 242, 251, 255)
            c.save()
            c.translate(cx - iconSize * scale * 0.5f, cy - iconSize * scale * 0.5f)
            c.scale(u, u)
            c.drawRoundRect(7.6f, 5.8f, 10.7f, 18.2f, 1.5f, 1.5f, p)
            c.drawRoundRect(13.3f, 5.8f, 16.4f, 18.2f, 1.5f, 1.5f, p)
            c.restore()
        }
        drawPlayGlyph(playAlpha)
        drawPauseGlyph(pauseAlpha)
    }

    private fun drawVolume(
        c: Canvas,
        rect: RectF,
        padX: Float,
        gap: Float,
        trackHeight: Float,
        muteW: Float,
        muteH: Float,
        maxW: Float,
        maxH: Float,
        volume: Float,
        s: Float,
        accentBright: Int,
        accentCream: Int
    ) {
        val v = volume.coerceIn(0f, 1f)
        val muted = v <= 0.0001f
        val cy = rect.centerY()
        val iconColor = Color.argb(230, 240, 245, 250) // rgba(240,245,250,.90)
        val iconAlpha = if (muted) 0.42 else 1.0

        // Left mute speaker SVG (viewBox 24x24)
        val muteLeft = rect.left + padX
        c.save()
        c.translate(muteLeft, cy - muteH * 0.5f)
        c.scale(muteW / 24f, muteH / 24f)
        p.reset()
        p.isAntiAlias = true
        p.style = Paint.Style.FILL
        p.color = withAlpha(iconColor, iconAlpha)
        val muteSpeaker = Path().apply {
            moveTo(15f, 5f)
            lineTo(10.5f, 9f)
            lineTo(7.5f, 9f)
            lineTo(7.5f, 15f)
            lineTo(10.5f, 15f)
            lineTo(15f, 19f)
            close()
        }
        c.drawPath(muteSpeaker, p)
        if (muted) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2.1f
            p.strokeCap = Paint.Cap.ROUND
            c.drawLine(5.5f, 5.5f, 18.5f, 18.5f, p)
        }
        c.restore()

        // Right max-volume speaker + 3 waves SVG (viewBox 28x24)
        val maxLeft = rect.right - padX - maxW
        c.save()
        c.translate(maxLeft, cy - maxH * 0.5f)
        c.scale(maxW / 28f, maxH / 24f)
        p.reset()
        p.isAntiAlias = true
        p.style = Paint.Style.FILL
        p.color = withAlpha(iconColor, iconAlpha)
        val rightSpeaker = Path().apply {
            moveTo(3f, 10.5f)
            lineTo(3f, 13.5f)
            cubicTo(3f, 14.3284f, 3.67157f, 15f, 4.5f, 15f)
            lineTo(7f, 15f)
            lineTo(11.5f, 18.5f)
            lineTo(11.5f, 5.5f)
            lineTo(7f, 9f)
            lineTo(4.5f, 9f)
            cubicTo(3.67157f, 9f, 3f, 9.67157f, 3f, 10.5f)
            close()
        }
        c.drawPath(rightSpeaker, p)

        p.style = Paint.Style.STROKE
        p.strokeWidth = 2f
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND

        val w1 = Path().apply {
            moveTo(14.5f, 9.5f)
            cubicTo(15.1f, 10.2f, 15.5f, 11.1f, 15.5f, 12f)
            cubicTo(15.5f, 12.9f, 15.1f, 13.8f, 14.5f, 14.5f)
        }
        p.color = withAlpha(iconColor, iconAlpha * if (v > 0f) 1.0 else 0.26)
        c.drawPath(w1, p)

        val w2 = Path().apply {
            moveTo(17.5f, 7.5f)
            cubicTo(18.7f, 8.7f, 19.5f, 10.3f, 19.5f, 12f)
            cubicTo(19.5f, 13.7f, 18.7f, 15.3f, 17.5f, 16.5f)
        }
        p.color = withAlpha(iconColor, iconAlpha * if (v >= 0.33f) 1.0 else 0.26)
        c.drawPath(w2, p)

        val w3 = Path().apply {
            moveTo(20.5f, 5.5f)
            cubicTo(22.3f, 7.1f, 23.5f, 9.4f, 23.5f, 12f)
            cubicTo(23.5f, 14.6f, 22.3f, 16.9f, 20.5f, 18.5f)
        }
        p.color = withAlpha(iconColor, iconAlpha * if (v >= 0.66f) 1.0 else 0.26)
        c.drawPath(w3, p)
        c.restore()

        // Recessed groove volume slider
        val trackLeft = muteLeft + muteW + gap
        val trackRight = max(trackLeft, maxLeft - gap)
        val trackRect = RectF(trackLeft, cy - trackHeight * 0.5f, trackRight, cy + trackHeight * 0.5f)
        drawRecessedGroove(
            c, trackRect, trackHeight * 0.5f, v, s,
            accentBright, accentCream, withAlpha(accentBright, 0.28), cssBlurToSkiaRadius(9f, s)
        )
    }

    private fun formatTime(sec: Double): String {
        val whole = sec.coerceAtLeast(0.0).toLong()
        val hours = whole / 3600L
        val minutes = (whole / 60L) % 60L
        val seconds = whole % 60L
        return if (hours > 0L) String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        else String.format(Locale.US, "%d:%02d", whole / 60L, seconds)
    }

    private fun withAlpha(color: Int, alpha: Double): Int =
        Color.argb((alpha.coerceIn(0.0, 1.0) * 255.0).toInt(), Color.red(color), Color.green(color), Color.blue(color))
}