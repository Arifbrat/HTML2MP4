package com.nova.html2mp4

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.LinkedHashMap
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal object LrcTextShadowStyle {
    const val ACCENT_GLOW_BLUR_CSS_PX = 26f
    const val ACCENT_GLOW_ALPHA = 0.20f
    const val DEPTH_BLUR_CSS_PX = 34f
    const val DEPTH_ALPHA = 0.48f
    const val DEPTH_OFFSET_Y_CSS_PX = 6f
}

internal fun lrcTransitionStartAt(
    activeLineTimeSec: Double,
    clipStartSec: Double,
    introDurationSec: Double
): Double {
    val introEnd = clipStartSec + introDurationSec.coerceAtLeast(0.0)
    return if (activeLineTimeSec > clipStartSec && activeLineTimeSec < introEnd) {
        introEnd
    } else {
        activeLineTimeSec
    }
}

/**
 * T07 (3D rotateX flip) + W18 (3D depth Z=-260px gather) LRC renderer.
 * Uses PlayerLayout for exact portrait/landscape alignment, Inter Bold 700,
 * sequential 0.21s line exit before enter, double CSS text-shadow without clipping,
 * and stage-level perspective transforms synced with the LRC glass islands.
 */
internal fun lrcBlurUsesGaussianFbo(blurPixels: Float): Boolean =
    blurPixels >= LrcPerspectiveRenderer.BLUR_FAST_PATH_THRESHOLD

internal fun shouldUsePreviousLrcLine(
    activeIndex: Int,
    activeLineTimeSec: Double,
    lyricTimeSec: Double,
    clipStartSec: Double,
    exitDurationSec: Double
): Boolean = activeIndex > 0 && activeLineTimeSec > clipStartSec &&
    lyricTimeSec - activeLineTimeSec < exitDurationSec

class LrcPerspectiveRenderer(private val context: Context) {
    private data class WordTexture(
        val texture: Int,
        val rawWidth: Float,
        val bitmapWidth: Float,
        val bitmapHeight: Float
    )

    private val cache = LinkedHashMap<String, WordTexture>(96, 0.75f, true)
    private var currentBlurPx = 0f
    private var program = 0
    private var vao = 0
    private var vbo = 0
    private var uTextureLoc = -1
    private var uOpacityLoc = -1
    private var uBlurPxLoc = -1
    private var uMvpLoc = -1
    private var blurProgram = 0
    private var blurTextureLoc = -1
    private var blurPixelsLoc = -1
    private var blurDirectionLoc = -1
    private var blurMvpLoc = -1
    private val blurTextures = IntArray(3)
    private val blurFramebuffers = IntArray(3)
    private var blurTargetWidth = 0
    private var blurTargetHeight = 0
    private var initialized = false
    private var font: Typeface = Typeface.DEFAULT_BOLD
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.LEFT
        isFilterBitmap = true
    }

    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val viewProjection = FloatArray(16)
    private val parentModel = FloatArray(16)
    private val childModel = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)

    fun initialize() {
        if (initialized) return
        font = InterFonts.load(context, 44f).bold
        program = link(VERTEX_SHADER, FRAGMENT_SHADER)
        uTextureLoc = GLES30.glGetUniformLocation(program, "uTexture")
        uOpacityLoc = GLES30.glGetUniformLocation(program, "uOpacity")
        uBlurPxLoc = GLES30.glGetUniformLocation(program, "uBlurPixels")
        uMvpLoc = GLES30.glGetUniformLocation(program, "uMvp")
        blurProgram = link(VERTEX_SHADER, BLUR_FRAGMENT_SHADER)
        blurTextureLoc = GLES30.glGetUniformLocation(blurProgram, "uTexture")
        blurPixelsLoc = GLES30.glGetUniformLocation(blurProgram, "uBlurPixels")
        blurDirectionLoc = GLES30.glGetUniformLocation(blurProgram, "uBlurDirection")
        blurMvpLoc = GLES30.glGetUniformLocation(blurProgram, "uMvp")

        val arrays = IntArray(1)
        GLES30.glGenVertexArrays(1, arrays, 0)
        vao = arrays[0]
        val buffers = IntArray(1)
        GLES30.glGenBuffers(1, buffers, 0)
        vbo = buffers[0]

        val quad = floatArrayOf(
            -1f, -1f, 0f, 0f, 1f,
             1f, -1f, 0f, 1f, 1f,
            -1f,  1f, 0f, 0f, 0f,
             1f,  1f, 0f, 1f, 0f
        )
        val quadBuffer = ByteBuffer.allocateDirect(quad.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(quad)
                position(0)
            }

        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, quad.size * 4, quadBuffer, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 5 * 4, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 5 * 4, 3 * 4)
        GLES30.glBindVertexArray(0)
        initialized = true
    }

    fun drawFrame(
        width: Int,
        height: Int,
        sequenceTimeSec: Double,
        clipStartSec: Double,
        lines: List<LyricLine>,
        formatMode: VideoFormatMode,
        visible: Boolean,
        accent: Int,
        lyricRowCount: Int = 1,
        stageScale: Float = 1f,
        stageOffsetYCss: Float = 0f,
        cardAlpha: Float = 1f,
        instantMode: Boolean = false,
        freezeTransitions: Boolean = false,
        cardBlurPx: Float = 0f,
        introDurationSec: Double = ExactTimeline.INTRO_DUR
    ) {
        if (!initialized || !visible || lines.isEmpty() || cardAlpha <= 0.001f) return
        currentBlurPx = cardBlurPx.coerceIn(0f, 48f)
        val lyricTime = clipStartSec + if (freezeTransitions) 0.0 else sequenceTimeSec
        val active = lines.indexOfLast { it.timeSec <= lyricTime }
        if (active < 0) return

        val layout = PlayerLayout.computeLrc(width, height, formatMode, lyricRowCount)
        val scale = layout.cssScale
        val activeLine = lines[active]
        val nextLine = lines.getOrNull(active + 1)
        val lineDuration = nextLine?.let { max(1.0, it.timeSec - activeLine.timeSec) } ?: 3.6
        val transitionStart = lrcTransitionStartAt(
            activeLine.timeSec, clipStartSec, introDurationSec
        )
        val currentElapsed = (lyricTime - transitionStart).coerceAtLeast(0.0)
        val isInitialAtStart = activeLine.timeSec <= clipStartSec
        val previous = if (!instantMode && active > 0 && shouldUsePreviousLrcLine(
                active, transitionStart, lyricTime, clipStartSec, EXIT_DUR_SEC
            )
        ) lines[active - 1] else null
        val enterDelay = if (previous != null) EXIT_DUR_SEC else 0.0
        val enterElapsed = currentElapsed - enterDelay
        if (previous == null && enterElapsed < 0.0) return

        val useGaussianBlur = lrcBlurUsesGaussianFbo(currentBlurPx)
        if (useGaussianBlur) beginBlurLayer(width, height)
        try {
            // Exit previous line first for 0.21s (HTML tx-exit-flipx), then enter current line.
            if (previous != null && currentElapsed < EXIT_DUR_SEC) {
                val exitP = ExactTimeline.cubicBezier(
                    (currentElapsed / EXIT_DUR_SEC).coerceIn(0.0, 1.0),
                    0.42, 0.0, 1.0, 1.0
                )
                // CSS rotateX(+72deg) translateY(-16px) -> GL rotateX(-72deg) translateY(+16px)
                drawLine(
                    text = previous.text,
                    width = width,
                    height = height,
                    layout = layout,
                    scale = scale,
                    accent = accent,
                    glRotateX = (-72.0 * exitP).toFloat(),
                    glTranslateY = (16.0 * scale * exitP).toFloat(),
                    alpha = ((1.0 - exitP) * cardAlpha).toFloat(),
                    wordDuration = 1.2,
                    elapsed = 5.0,
                    instant = true,
                    stageScale = stageScale,
                    stageOffsetYCss = stageOffsetYCss
                )
                return
            }

            if (enterElapsed < 0.0) return
            if (isInitialAtStart || instantMode || freezeTransitions) {
                drawLine(
                    text = activeLine.text,
                    width = width,
                    height = height,
                    layout = layout,
                    scale = scale,
                    accent = accent,
                    glRotateX = 0f,
                    glTranslateY = 0f,
                    alpha = cardAlpha,
                    wordDuration = lineDuration,
                    elapsed = 5.0,
                    instant = true,
                    stageScale = stageScale,
                    stageOffsetYCss = stageOffsetYCss
                )
                return
            }

            val enterP = ExactTimeline.cubicBezier(
                (enterElapsed / ENTER_DUR_SEC).coerceIn(0.0, 1.0),
                0.16, 1.0, 0.3, 1.0
            )
            // CSS rotateX(-80deg) translateY(+22px) -> GL rotateX(+80deg) translateY(-22px)
            drawLine(
                text = activeLine.text,
                width = width,
                height = height,
                layout = layout,
                scale = scale,
                accent = accent,
                glRotateX = (80.0 * (1.0 - enterP)).toFloat(),
                glTranslateY = (-22.0 * scale * (1.0 - enterP)).toFloat(),
                alpha = (enterP * cardAlpha).toFloat(),
                wordDuration = lineDuration,
                elapsed = enterElapsed,
                instant = false,
                stageScale = stageScale,
                stageOffsetYCss = stageOffsetYCss
            )
        } finally {
            if (useGaussianBlur) finishBlurLayer(width, height)
        }
    }

    private fun drawLine(
        text: String,
        width: Int,
        height: Int,
        layout: PlayerLayout.LrcLayout,
        scale: Float,
        accent: Int,
        glRotateX: Float,
        glTranslateY: Float,
        alpha: Float,
        wordDuration: Double,
        elapsed: Double,
        instant: Boolean,
        stageScale: Float,
        stageOffsetYCss: Float
    ) {
        if (text.isBlank() || alpha <= 0.001f) return
        val words = text.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        if (words.isEmpty()) return

        val fontPx = layout.lyricFontPx
        font = InterFonts.load(context, fontPx).bold
        paint.typeface = font
        paint.textSize = fontPx
        paint.letterSpacing = LETTER_SPACING_EM
        paint.color = Color.WHITE

        val padPx = max(8, ceil(58f * scale).toInt())
        val space = paint.measureText(" ")
        val chLimit = if (layout.portrait) 16f else 17f
        val wrapMaxW = max(
            fontPx,
            min(layout.lyricZoneWidth, chLimit * paint.measureText("0")) - 2f * 0.12f * fontPx
        )

        val textures = words.map { word -> wordTexture(word, fontPx, scale, padPx, accent) }
        val rows = ArrayList<MutableList<Int>>()
        val rowWidths = ArrayList<Float>()
        var currentRow = ArrayList<Int>()
        var currentWidth = 0f
        for (i in words.indices) {
            val ww = textures[i].rawWidth
            val extra = if (currentRow.isEmpty()) ww else space + ww
            if (currentRow.isNotEmpty() && currentWidth + extra > wrapMaxW) {
                rows += currentRow
                rowWidths += currentWidth
                currentRow = ArrayList()
                currentWidth = 0f
            }
            if (currentRow.isNotEmpty()) currentWidth += space
            currentRow += i
            currentWidth += ww
        }
        if (currentRow.isNotEmpty()) {
            rows += currentRow
            rowWidths += currentWidth
        }

        val lineHeight = layout.lyricLineHeight
        val firstRowCenterY = layout.lyricCenterY - (rows.size - 1) * lineHeight * 0.5f
        val blockWidth = rowWidths.maxOrNull() ?: 0f
        val leftPadPx = 0.12f * fontPx
        val blockCenterX = if (layout.portrait) {
            layout.lyricCenterX
        } else {
            layout.lyricZoneLeft + leftPadPx + blockWidth * 0.5f
        }
        val blockCenterY = layout.lyricCenterY

        val stepMs = floor((max(wordDuration, 1.2) * 420.0) / max(words.size, 1))
            .toInt()
            .coerceIn(24, 85)

        val outerCameraZ = 920f * scale
        val outerFovy = Math.toDegrees(2.0 * atan(height / (2.0 * outerCameraZ))).toFloat()
        Matrix.perspectiveM(projection, 0, outerFovy, width.toFloat() / height.toFloat(), 1f, 10000f * scale)
        Matrix.setLookAtM(view, 0, 0f, 0f, outerCameraZ, 0f, 0f, 0f, 0f, 1f, 0f)
        Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0)

        GLES30.glUseProgram(program)
        GLES30.glBindVertexArray(vao)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glCullFace(GLES30.GL_BACK)
        GLES30.glFrontFace(GLES30.GL_CCW)
        GLES30.glUniform1i(uTextureLoc, 0)
        GLES30.glUniform1f(uBlurPxLoc, 0f)

        val stageOffsetYGl = -stageOffsetYCss * scale
        rows.forEachIndexed { rowIndex, row ->
            var cursorX = if (layout.portrait) {
                layout.lyricCenterX - rowWidths[rowIndex] * 0.5f
            } else {
                layout.lyricZoneLeft + leftPadPx
            }
            val rowCenterY = firstRowCenterY + rowIndex * lineHeight
            row.forEach { wordIndex ->
                val tex = textures[wordIndex]
                val wordProgress = if (instant) {
                    1.0
                } else {
                    val delaySec = (wordIndex * stepMs) / 1000.0
                    ExactTimeline.cubicBezier(
                        ((elapsed - delaySec) / WORD_DUR_SEC).coerceIn(0.0, 1.0),
                        0.16, 1.0, 0.3, 1.0
                    )
                }
                val wordScale = (0.54 + 0.46 * wordProgress).toFloat()
                val z = (-260.0 * scale * INNER_PERSPECTIVE_DEPTH_RATIO * (1.0 - wordProgress)).toFloat()
                val wordAlpha = alpha * wordProgress.toFloat()
                if (wordAlpha > 0.001f) {
                    val wordCenterX = cursorX + tex.rawWidth * 0.5f
                    Matrix.setIdentityM(parentModel, 0)
                    Matrix.translateM(parentModel, 0, 0f, stageOffsetYGl, 0f)
                    Matrix.scaleM(parentModel, 0, stageScale, stageScale, 1f)
                    Matrix.translateM(
                        parentModel, 0,
                        blockCenterX - width * 0.5f,
                        height * 0.5f - blockCenterY + glTranslateY,
                        0f
                    )
                    Matrix.rotateM(parentModel, 0, glRotateX, 1f, 0f, 0f)

                    Matrix.setIdentityM(childModel, 0)
                    Matrix.translateM(
                        childModel, 0,
                        wordCenterX - blockCenterX,
                        blockCenterY - rowCenterY,
                        z
                    )
                    Matrix.scaleM(
                        childModel, 0,
                        tex.bitmapWidth * 0.5f * wordScale,
                        tex.bitmapHeight * 0.5f * wordScale,
                        1f
                    )
                    // Compose both CSS transform levels in model space, then apply
                    // the camera projection exactly once. Projecting the child twice
                    // collapses its pixel-sized text geometry toward the screen center.
                    Matrix.multiplyMM(model, 0, parentModel, 0, childModel, 0)
                    Matrix.multiplyMM(mvp, 0, viewProjection, 0, model, 0)
                    GLES30.glUniformMatrix4fv(uMvpLoc, 1, false, mvp, 0)
                    GLES30.glUniform1f(uOpacityLoc, wordAlpha)
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex.texture)
                    GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
                }
                cursorX += tex.rawWidth + space
            }
        }
        GLES30.glBindVertexArray(0)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun beginBlurLayer(width: Int, height: Int) {
        ensureBlurTargets(width, height)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, blurFramebuffers[0])
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
    }

    private fun ensureBlurTargets(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (blurTextures[0] == 0) GLES30.glGenTextures(3, blurTextures, 0)
        if (blurFramebuffers[0] == 0) GLES30.glGenFramebuffers(3, blurFramebuffers, 0)
        if (blurTargetWidth == width && blurTargetHeight == height) return

        for (index in 0..2) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, blurTextures[index])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, blurFramebuffers[index])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, blurTextures[index], 0
            )
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) {
                "LRC Gaussian blur framebuffer yaradıla bilmədi."
            }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        blurTargetWidth = width
        blurTargetHeight = height
    }

    private fun drawBlurPass(
        textureId: Int,
        framebufferId: Int,
        width: Int,
        height: Int,
        directionX: Float,
        directionY: Float,
        blurPixels: Float,
        composite: Boolean
    ) {
        val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebufferId)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(blurProgram)
        GLES30.glBindVertexArray(vao)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glUniform1i(blurTextureLoc, 0)
        GLES30.glUniformMatrix4fv(blurMvpLoc, 1, false, identity, 0)
        GLES30.glUniform1f(blurPixelsLoc, blurPixels)
        GLES30.glUniform2f(blurDirectionLoc, directionX, directionY)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        if (composite) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        } else {
            GLES30.glDisable(GLES30.GL_BLEND)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun finishBlurLayer(width: Int, height: Int) {
        drawBlurPass(
            blurTextures[0], blurFramebuffers[1], width, height,
            1f, 0f, currentBlurPx, false
        )
        drawBlurPass(
            blurTextures[1], blurFramebuffers[2], width, height,
            0f, 1f, currentBlurPx, false
        )
        drawBlurPass(
            blurTextures[2], 0, width, height,
            0f, 0f, 0f, true
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glBindVertexArray(0)
        GLES30.glUseProgram(program)
    }

    private fun wordTexture(
        word: String,
        size: Float,
        scale: Float,
        padPx: Int,
        accent: Int
    ): WordTexture {
        val sizeKey = (size * 10f).toInt()
        val key = "$word|$sizeKey|$accent|$padPx"
        cache[key]?.let { return it }

        paint.typeface = font
        paint.textSize = size
        paint.letterSpacing = LETTER_SPACING_EM
        paint.color = Color.WHITE
        val metrics = paint.fontMetrics
        val rawWidth = paint.measureText(word)
        val rawHeight = ceil(metrics.descent - metrics.ascent).toInt().coerceAtLeast(1)
        val bitmapW = max(1, ceil(rawWidth).toInt() + padPx * 2)
        val bitmapH = max(1, rawHeight + padPx * 2)

        val bitmap = Bitmap.createBitmap(bitmapW, bitmapH, Bitmap.Config.ARGB_8888)
        bitmap.setHasAlpha(true)
        bitmap.setPremultiplied(true)
        val canvas = Canvas(bitmap)
        val drawX = (bitmapW - rawWidth) * 0.5f
        val drawBaseline = bitmapH * 0.5f - (metrics.ascent + metrics.descent) * 0.5f

        // Draw the blurred glyph masks at visible alpha, then one sharp white glyph pass.
        paint.color = Color.argb(
            (LrcTextShadowStyle.ACCENT_GLOW_ALPHA * 255f).roundToInt(),
            Color.red(accent), Color.green(accent), Color.blue(accent)
        )
        paint.maskFilter = BlurMaskFilter(
            cssBlurToSkiaRadius(LrcTextShadowStyle.ACCENT_GLOW_BLUR_CSS_PX, scale),
            BlurMaskFilter.Blur.NORMAL
        )
        canvas.drawText(word, drawX, drawBaseline, paint)
        paint.color = Color.argb(
            (LrcTextShadowStyle.DEPTH_ALPHA * 255f).roundToInt(), 0, 0, 0
        )
        paint.maskFilter = BlurMaskFilter(
            cssBlurToSkiaRadius(LrcTextShadowStyle.DEPTH_BLUR_CSS_PX, scale),
            BlurMaskFilter.Blur.NORMAL
        )
        canvas.drawText(
            word, drawX,
            drawBaseline + LrcTextShadowStyle.DEPTH_OFFSET_Y_CSS_PX * scale,
            paint
        )
        paint.maskFilter = null
        paint.color = Color.WHITE
        canvas.drawText(word, drawX, drawBaseline, paint)

        val texture = IntArray(1)
        GLES30.glGenTextures(1, texture, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        bitmap.recycle()

        val item = WordTexture(texture[0], rawWidth, bitmapW.toFloat(), bitmapH.toFloat())
        cache[key] = item
        if (cache.size > 384) {
            val iterator = cache.entries.iterator()
            if (iterator.hasNext()) {
                val oldest = iterator.next()
                GLES30.glDeleteTextures(1, intArrayOf(oldest.value.texture), 0)
                iterator.remove()
            }
        }
        return item
    }

    private fun link(vertex: String, fragment: String): Int {
        val vs = compile(GLES30.GL_VERTEX_SHADER, vertex)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragment)
        val result = GLES30.glCreateProgram()
        GLES30.glAttachShader(result, vs)
        GLES30.glAttachShader(result, fs)
        GLES30.glLinkProgram(result)
        val status = IntArray(1)
        GLES30.glGetProgramiv(result, GLES30.GL_LINK_STATUS, status, 0)
        val log = GLES30.glGetProgramInfoLog(result)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        check(status[0] == GLES30.GL_TRUE) { "T07/W18 shader link xətası: $log" }
        return result
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        val log = GLES30.glGetShaderInfoLog(shader)
        if (status[0] != GLES30.GL_TRUE) {
            GLES30.glDeleteShader(shader)
            throw IllegalStateException("T07/W18 shader compile xətası: $log")
        }
        return shader
    }

    fun release() {
        if (!initialized) return
        cache.values.forEach { GLES30.glDeleteTextures(1, intArrayOf(it.texture), 0) }
        cache.clear()
        GLES30.glDeleteProgram(program)
        if (blurProgram != 0) GLES30.glDeleteProgram(blurProgram)
        if (blurFramebuffers.any { it != 0 }) GLES30.glDeleteFramebuffers(3, blurFramebuffers, 0)
        if (blurTextures.any { it != 0 }) GLES30.glDeleteTextures(3, blurTextures, 0)
        blurFramebuffers.fill(0)
        blurTextures.fill(0)
        blurTargetWidth = 0
        blurTargetHeight = 0
        blurProgram = 0
        GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        program = 0
        vao = 0
        vbo = 0
        initialized = false
    }

    companion object {
        private const val EXIT_DUR_SEC = 0.21
        private const val ENTER_DUR_SEC = 0.62
        private const val WORD_DUR_SEC = 0.58
        internal const val BLUR_FAST_PATH_THRESHOLD = 0.05f
        private const val LETTER_SPACING_EM = -0.032f
        internal const val INNER_PERSPECTIVE_DEPTH_RATIO = 920.0 / 720.0
        private val WHITESPACE = Regex("\\s+")

        /** Computes active line wrap count on CPU so PlayerLayout matches HTML flexbox height. */
        fun estimateRowCount(
            context: Context,
            width: Int,
            height: Int,
            sequenceTimeSec: Double,
            clipStartSec: Double,
            lines: List<LyricLine>,
            formatMode: VideoFormatMode,
            freezeTransitions: Boolean = false,
            introDurationSec: Double = ExactTimeline.INTRO_DUR
        ): Int {
            if (lines.isEmpty()) return 1
            val lyricTime = clipStartSec + if (freezeTransitions) 0.0 else sequenceTimeSec
            val active = lines.indexOfLast { it.timeSec <= lyricTime }
            if (active < 0) return 1
            val transitionStart = lrcTransitionStartAt(
                lines[active].timeSec, clipStartSec, introDurationSec
            )
            val selectedLine = if (shouldUsePreviousLrcLine(
                    active, transitionStart, lyricTime, clipStartSec, EXIT_DUR_SEC
                )
            ) lines[active - 1] else lines[active]
            val words = selectedLine.text.trim().split(WHITESPACE).filter { it.isNotEmpty() }
            if (words.isEmpty()) return 1

            val baseLayout = PlayerLayout.computeLrc(width, height, formatMode, 1)
            val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                typeface = InterFonts.load(context, baseLayout.lyricFontPx).bold
                textSize = baseLayout.lyricFontPx
                letterSpacing = LETTER_SPACING_EM
            }
            val space = measurePaint.measureText(" ")
            val chLimit = if (baseLayout.portrait) 16f else 17f
            val wrapMaxW = max(
                baseLayout.lyricFontPx,
                min(baseLayout.lyricZoneWidth, chLimit * measurePaint.measureText("0")) -
                    2f * 0.12f * baseLayout.lyricFontPx
            )
            var rows = 1
            var currentW = 0f
            for (word in words) {
                val ww = measurePaint.measureText(word)
                val extra = if (currentW == 0f) ww else space + ww
                if (currentW > 0f && currentW + extra > wrapMaxW) {
                    rows++
                    currentW = ww
                } else {
                    currentW += extra
                }
            }
            return rows.coerceAtLeast(1)
        }

        private const val VERTEX_SHADER = """#version 300 es
            precision highp float;
            layout(location=0) in vec3 aPosition;
            layout(location=1) in vec2 aTexCoord;
            uniform mat4 uMvp;
            out vec2 vTexCoord;
            void main() {
                gl_Position = uMvp * vec4(aPosition, 1.0);
                vTexCoord = aTexCoord;
            }"""

        private const val FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            in vec2 vTexCoord;
            uniform sampler2D uTexture;
            uniform float uOpacity;
            uniform float uBlurPixels;
            out vec4 outColor;
            void main() {
                if (uBlurPixels < 0.05) {
                    vec4 sharp = texture(uTexture, vTexCoord);
                    outColor = vec4(sharp.rgb * uOpacity, sharp.a * uOpacity);
                    return;
                }
                vec4 sharp = texture(uTexture, vTexCoord);
                outColor = vec4(sharp.rgb * uOpacity, sharp.a * uOpacity);
            }"""

        private const val BLUR_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            in vec2 vTexCoord;
            uniform sampler2D uTexture;
            uniform float uBlurPixels;
            uniform vec2 uBlurDirection;
            uniform mat4 uMvp;
            out vec4 outColor;
            void main() {
                if (uBlurPixels < 0.05) {
                    outColor = texture(uTexture, vTexCoord);
                    return;
                }
                vec2 texel = 1.0 / vec2(textureSize(uTexture, 0));
                vec2 stepUv = uBlurDirection * clamp(uBlurPixels, 0.0, 48.0) * texel;
                vec4 color = texture(uTexture, vTexCoord) * 0.227027;
                color += texture(uTexture, vTexCoord + stepUv * 1.384615) * 0.316216;
                color += texture(uTexture, vTexCoord - stepUv * 1.384615) * 0.316216;
                color += texture(uTexture, vTexCoord + stepUv * 3.230769) * 0.070270;
                color += texture(uTexture, vTexCoord - stepUv * 3.230769) * 0.070270;
                outColor = color;
            }"""
    }
}