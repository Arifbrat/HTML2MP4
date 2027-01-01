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

internal fun breakLongLrcWord(
    word: String,
    maxWidth: Float,
    measure: (String) -> Float
): List<String> {
    if (word.isEmpty() || maxWidth <= 0f || measure(word) <= maxWidth) return listOf(word)
    val result = ArrayList<String>()
    var chunk = StringBuilder()
    var index = 0
    while (index < word.length) {
        val codePoint = word.codePointAt(index)
        val glyph = String(Character.toChars(codePoint))
        val candidate = chunk.toString() + glyph
        if (chunk.isNotEmpty() && measure(candidate) > maxWidth) {
            result += chunk.toString()
            chunk = StringBuilder(glyph)
        } else {
            chunk.append(glyph)
        }
        index += Character.charCount(codePoint)
    }
    if (chunk.isNotEmpty()) result += chunk.toString()
    return result.ifEmpty { listOf(word) }
}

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

internal fun lrcPreviousLineIndex(
    lines: List<LyricLine>,
    activeIndex: Int,
    lyricTimeSec: Double,
    clipStartSec: Double,
    introDurationSec: Double
): Int? {
    if (activeIndex <= 0 || activeIndex >= lines.size) return null
    val activeTime = lines[activeIndex].timeSec
    val previousTime = lines[activeIndex - 1].timeSec
    val introEnd = clipStartSec + introDurationSec.coerceAtLeast(0.0)
    // Lines whose timestamps fall inside the intro are never shown as the outgoing row.
    // Keep the first intro-visible row as the previous row when the first post-intro
    // lyric becomes active, so the intro row exits instead of a hidden intermediate line.
    val previousWasHiddenByIntro = previousTime > clipStartSec && previousTime < introEnd
    return if (previousWasHiddenByIntro && lyricTimeSec >= activeTime) {
        if (lines[0].timeSec <= clipStartSec) 0 else null
    } else {
        activeIndex - 1
    }
}

internal fun shouldUsePreviousLrcLine(
    activeIndex: Int,
    previousLineTimeSec: Double,
    activeLineTimeSec: Double,
    lyricTimeSec: Double,
    clipStartSec: Double,
    introDurationSec: Double,
    exitDurationSec: Double
): Boolean {
    if (
        activeIndex <= 0 ||
        activeLineTimeSec <= clipStartSec ||
        previousLineTimeSec >= activeLineTimeSec
    ) return false
    val introEnd = clipStartSec + introDurationSec.coerceAtLeast(0.0)
    val previousWasHiddenByIntro = previousLineTimeSec > clipStartSec &&
        previousLineTimeSec < introEnd && activeLineTimeSec < introEnd
    val transitionStart = lrcTransitionStartAt(
        activeLineTimeSec, clipStartSec, introDurationSec
    )
    return !previousWasHiddenByIntro && lyricTimeSec - transitionStart < exitDurationSec
}

internal data class LrcPerspectiveCamera(
    val x0: Float, val y0: Float, val outerCameraZ: Float,
    val near: Float, val far: Float,
    val left: Float, val right: Float, val bottom: Float, val top: Float
) {
    fun projectToPixel(worldX: Float, worldY: Float, worldZ: Float, width: Int, height: Int): Pair<Float, Float> {
        val viewX = worldX - x0
        val viewY = worldY - y0
        val viewZ = worldZ - outerCameraZ
        val clipW = -viewZ
        val clipX = (2f * near / (right - left)) * viewX +
            ((right + left) / (right - left)) * viewZ
        val clipY = (2f * near / (top - bottom)) * viewY +
            ((top + bottom) / (top - bottom)) * viewZ
        val ndcX = clipX / clipW
        val ndcY = clipY / clipW
        return Pair((ndcX + 1f) * width * 0.5f, height - (ndcY + 1f) * height * 0.5f)
    }
}

internal fun createLrcPerspectiveCamera(
    width: Int, height: Int, blockCenterX: Float, blockCenterY: Float,
    outerCameraZ: Float, scale: Float
): LrcPerspectiveCamera {
    val x0 = blockCenterX - width * 0.5f
    val y0 = height * 0.5f - blockCenterY
    val near = 1f
    val far = 10000f * scale
    return LrcPerspectiveCamera(
        x0, y0, outerCameraZ, near, far,
        (-width * 0.5f - x0) * near / outerCameraZ,
        (width * 0.5f - x0) * near / outerCameraZ,
        (-height * 0.5f - y0) * near / outerCameraZ,
        (height * 0.5f - y0) * near / outerCameraZ
    )
}

internal fun lrcShadowRasterScale(cssScale: Float, parityCaptureFullResolution: Boolean = false): Float =
    if (!parityCaptureFullResolution && cssScale >= 3f) 0.5f else 1f

internal fun lrcGaussianSigmaTargetPixels(blurPixels: Float, downsampleFactor: Int): Float =
    (blurPixels.coerceAtLeast(0f) * 0.5f / downsampleFactor.coerceAtLeast(1))
        .coerceIn(0f, 24f)

internal fun lrcGaussianSampleStepPixels(sigmaTargetPixels: Float, downsampleFactor: Int): Float =
    min(
        1f,
        max(
            0.25f,
            sigmaTargetPixels.coerceAtLeast(0f) / 16f
        )
    )

internal fun lrcGaussianTapRadius(sigmaTargetPixels: Float, sampleStepPixels: Float): Int =
    if (sigmaTargetPixels <= 0f) 0 else
        ceil(3f * sigmaTargetPixels / sampleStepPixels.coerceAtLeast(0.05f))
            .toInt().coerceIn(0, 48)

internal fun lrcGlyphTexturePaddingPx(scale: Float): Int {
    val safeScale = scale.coerceAtLeast(0.01f)
    val trueSigma = 0.5f * LrcTextShadowStyle.DEPTH_BLUR_CSS_PX * safeScale
    return max(8, ceil(3f * trueSigma + LrcTextShadowStyle.DEPTH_OFFSET_Y_CSS_PX * safeScale).toInt())
}

internal class ByteBoundedLruCache<K, V>(
    val maxBytes: Long,
    private val sizeOf: (V) -> Long
) {
    private val entries = LinkedHashMap<K, V>(96, 0.75f, true)
    var currentBytes: Long = 0L
        private set

    fun get(key: K): V? = entries[key]

    fun put(key: K, value: V): List<V> {
        val weight = sizeOf(value).coerceAtLeast(0L)
        // Do not evict valid cache entries for an item that cannot ever fit.
        // The caller owns and must release the returned oversized value.
        if (weight !in 1L..maxBytes) return listOf(value)
        val evicted = ArrayList<V>()
        entries.remove(key)?.let {
            currentBytes -= sizeOf(it).coerceAtLeast(0L)
            evicted += it
        }
        entries[key] = value
        currentBytes += weight
        val iterator = entries.entries.iterator()
        while (currentBytes > maxBytes && iterator.hasNext()) {
            val item = iterator.next()
            currentBytes -= sizeOf(item.value).coerceAtLeast(0L)
            evicted += item.value
            iterator.remove()
        }
        return evicted
    }

    fun clear(): List<V> {
        val values = entries.values.toList()
        entries.clear()
        currentBytes = 0L
        return values
    }

    val size: Int get() = entries.size
}

class LrcPerspectiveRenderer(private val context: Context) {
    private data class WordTexture(
        val shadowTexture: Int,
        val sharpTexture: Int,
        val rawWidth: Float,
        val sharpOffsetX: Float,
        val sharpOffsetY: Float,
        val shadowBitmapWidth: Float,
        val shadowBitmapHeight: Float,
        val sharpBitmapWidth: Float,
        val sharpBitmapHeight: Float,
        val byteSize: Long
    )

    private val cache = ByteBoundedLruCache<String, WordTexture>(24L * 1024L * 1024L) { it.byteSize }
    private var currentBlurPx = 0f
    private var program = 0
    private var vao = 0
    private var vbo = 0
    private var uTextureLoc = -1
    private var uOpacityLoc = -1
    private var uMvpLoc = -1
    private var blurProgram = 0
    private var blurTextureLoc = -1
    private var blurPixelsLoc = -1
    private var blurDirectionLoc = -1
    private var blurStepLoc = -1
    private val blurTextures = IntArray(4)
    private val blurFramebuffers = IntArray(4)
    private var blurTargetWidth = 0
    private var blurTargetHeight = 0
    private var blurDownsampleFactor = 0
    private var blurSmallWidth = 0
    private var blurSmallHeight = 0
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
        try {
            font = InterFonts.load(context, 44f).bold
            program = link(VERTEX_SHADER, FRAGMENT_SHADER)
            uTextureLoc = GLES30.glGetUniformLocation(program, "uTexture")
            uOpacityLoc = GLES30.glGetUniformLocation(program, "uOpacity")
            uMvpLoc = GLES30.glGetUniformLocation(program, "uMvp")
            blurProgram = link(BLUR_VERTEX_SHADER, BLUR_FRAGMENT_SHADER)
            blurTextureLoc = GLES30.glGetUniformLocation(blurProgram, "uTexture")
            blurPixelsLoc = GLES30.glGetUniformLocation(blurProgram, "uBlurPixels")
            blurDirectionLoc = GLES30.glGetUniformLocation(blurProgram, "uBlurDirection")
            blurStepLoc = GLES30.glGetUniformLocation(blurProgram, "uSampleStepPixels")
    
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
        } catch (error: Throwable) {
            runCatching { release() }.onFailure { cleanupError ->
                error.addSuppressed(cleanupError)
            }
            throw error
        }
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
        introDurationSec: Double = ExactTimeline.INTRO_DUR,
        destinationFramebuffer: Int = 0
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
        val previousIndex = lrcPreviousLineIndex(lines, active, lyricTime, clipStartSec, introDurationSec)
        val previousLine = previousIndex?.let(lines::getOrNull)
        val previous = if (!instantMode && previousLine != null && shouldUsePreviousLrcLine(
                active, previousLine.timeSec, activeLine.timeSec, lyricTime, clipStartSec,
                introDurationSec, EXIT_DUR_SEC
            )
        ) previousLine else null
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
            if (useGaussianBlur) finishBlurLayer(width, height, destinationFramebuffer)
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
        val sourceWords = text.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        if (sourceWords.isEmpty()) return

        val fontPx = layout.lyricFontPx
        font = InterFonts.load(context, fontPx / layout.cssScale).bold
        paint.typeface = font
        paint.textSize = fontPx
        paint.letterSpacing = LETTER_SPACING_EM
        paint.color = Color.WHITE

        val padPx = lrcGlyphTexturePaddingPx(scale)
        val space = paint.measureText(" ")
        val chLimit = if (layout.portrait) 16f else 17f
        val wrapMaxW = max(
            fontPx,
            min(layout.lyricZoneWidth, chLimit * paint.measureText("0")) - 2f * 0.12f * fontPx
        )
        val words = sourceWords.flatMap { word ->
            breakLongLrcWord(word, wrapMaxW) { paint.measureText(it) }
        }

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
        val camera = createLrcPerspectiveCamera(width, height, blockCenterX, blockCenterY, outerCameraZ, scale)
        Matrix.frustumM(
            projection, 0, camera.left, camera.right, camera.bottom, camera.top, camera.near, camera.far
        )
        Matrix.setLookAtM(
            view, 0, camera.x0, camera.y0, camera.outerCameraZ,
            camera.x0, camera.y0, 0f, 0f, 1f, 0f
        )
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

                    fun drawWordLayer(
                        textureId: Int,
                        bitmapWidth: Float,
                        bitmapHeight: Float,
                        offsetX: Float = 0f,
                        offsetY: Float = 0f
                    ) {
                        Matrix.setIdentityM(childModel, 0)
                        Matrix.translateM(
                            childModel, 0,
                            wordCenterX - blockCenterX + offsetX,
                            blockCenterY - rowCenterY + offsetY,
                            z
                        )
                        Matrix.scaleM(
                            childModel, 0,
                            bitmapWidth * 0.5f * wordScale,
                            bitmapHeight * 0.5f * wordScale,
                            1f
                        )
                        // Compose both CSS transform levels in model space, then apply
                        // the camera projection exactly once.
                        Matrix.multiplyMM(model, 0, parentModel, 0, childModel, 0)
                        Matrix.multiplyMM(mvp, 0, viewProjection, 0, model, 0)
                        GLES30.glUniformMatrix4fv(uMvpLoc, 1, false, mvp, 0)
                        GLES30.glUniform1f(uOpacityLoc, wordAlpha)
                        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
                        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
                    }
                    // The high-cost diffuse shadow is a reusable half-resolution layer;
                    // the glyph itself remains full resolution for crisp CSS-like text.
                    drawWordLayer(
                        tex.shadowTexture, tex.shadowBitmapWidth, tex.shadowBitmapHeight
                    )
                    drawWordLayer(
                        tex.sharpTexture, tex.sharpBitmapWidth, tex.sharpBitmapHeight,
                        tex.sharpOffsetX, tex.sharpOffsetY
                    )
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
        if (blurTextures[0] == 0) GLES30.glGenTextures(4, blurTextures, 0)
        if (blurFramebuffers[0] == 0) GLES30.glGenFramebuffers(4, blurFramebuffers, 0)
        val downsampleFactor = if (currentBlurPx >= 8f) 4 else 2
        if (blurTargetWidth == width && blurTargetHeight == height &&
            blurDownsampleFactor == downsampleFactor
        ) return

        for (index in 0..3) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, blurTextures[index])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            val targetWidth = if (index == 0) width else max(1, (width + downsampleFactor - 1) / downsampleFactor)
            val targetHeight = if (index == 0) height else max(1, (height + downsampleFactor - 1) / downsampleFactor)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, targetWidth, targetHeight, 0,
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
        blurDownsampleFactor = downsampleFactor
        blurSmallWidth = max(1, (width + downsampleFactor - 1) / downsampleFactor)
        blurSmallHeight = max(1, (height + downsampleFactor - 1) / downsampleFactor)
    }

    private fun drawBlurPass(
        textureId: Int,
        framebufferId: Int,
        width: Int,
        height: Int,
        directionX: Float,
        directionY: Float,
        sigmaPixels: Float,
        sampleStepPixels: Float,
        composite: Boolean
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebufferId)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(blurProgram)
        GLES30.glBindVertexArray(vao)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glUniform1i(blurTextureLoc, 0)
        GLES30.glUniform1f(blurPixelsLoc, sigmaPixels.coerceIn(0f, 24f))
        GLES30.glUniform1f(blurStepLoc, sampleStepPixels.coerceIn(0f, 1.5f))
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

    private fun finishBlurLayer(width: Int, height: Int, destinationFramebuffer: Int) {
        val downsampleFactor = blurDownsampleFactor.coerceAtLeast(2)
        // Pass 1 is a pure GL_LINEAR bilinear downsample. It applies no blur,
        // preventing high-frequency glyph edges from aliasing before Gaussian filtering.
        drawBlurPass(
            blurTextures[0], blurFramebuffers[1], blurSmallWidth, blurSmallHeight,
            0f, 0f, 0f, 0f, false
        )

        val sigmaTargetPixels = lrcGaussianSigmaTargetPixels(currentBlurPx, downsampleFactor)
        val sampleStepPixels = lrcGaussianSampleStepPixels(sigmaTargetPixels, downsampleFactor)
        // Passes 2 and 3 are separable Gaussian H/V, with at least the complete 3-sigma radius.
        drawBlurPass(
            blurTextures[1], blurFramebuffers[2], blurSmallWidth, blurSmallHeight,
            1f, 0f, sigmaTargetPixels, sampleStepPixels, false
        )
        drawBlurPass(
            blurTextures[2], blurFramebuffers[3], blurSmallWidth, blurSmallHeight,
            0f, 1f, sigmaTargetPixels, sampleStepPixels, false
        )
        drawBlurPass(
            blurTextures[3], destinationFramebuffer, width, height,
            0f, 0f, 0f, 0f, true
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, destinationFramebuffer)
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
        val shadowRasterScale = lrcShadowRasterScale(scale)
        val key = "$word|$sizeKey|$accent|$padPx|${shadowRasterScale.toBits()}"
        cache.get(key)?.let { return it }

        paint.typeface = font
        paint.textSize = size
        paint.letterSpacing = LETTER_SPACING_EM
        paint.color = Color.WHITE
        val metrics = paint.fontMetrics
        val rawWidth = paint.measureText(word)
        val rawHeight = ceil(metrics.descent - metrics.ascent).toInt().coerceAtLeast(1)
        val shadowWidth = max(1, ceil(rawWidth).toInt() + padPx * 2)
        val shadowHeight = max(1, rawHeight + padPx * 2)
        val glyphBounds = android.graphics.Rect()
        paint.getTextBounds(word, 0, word.length, glyphBounds)
        val sharpPad = ceil(4f * scale).toInt().coerceAtLeast(1)
        val glyphLeft = min(0f, glyphBounds.left.toFloat())
        val glyphRight = max(rawWidth, glyphBounds.right.toFloat())
        val glyphTop = min(metrics.ascent, glyphBounds.top.toFloat())
        val glyphBottom = max(metrics.descent, glyphBounds.bottom.toFloat())
        val sharpWidth = max(1, ceil(glyphRight - glyphLeft).toInt()) + sharpPad * 2
        val sharpHeight = max(1, ceil(glyphBottom - glyphTop).toInt()) + sharpPad * 2
        // Rasterize the broad accent/depth shadows at a bounded linear resolution.
        val shadowBitmapWidth = max(1, ceil(shadowWidth * shadowRasterScale).toInt())
        val shadowBitmapHeight = max(1, ceil(shadowHeight * shadowRasterScale).toInt())
        val estimatedTextureBytes = Math.addExact(
            Math.multiplyExact(Math.multiplyExact(shadowBitmapWidth.toLong(), shadowBitmapHeight.toLong()), 4L),
            Math.multiplyExact(Math.multiplyExact(sharpWidth.toLong(), sharpHeight.toLong()), 4L)
        )
        require(estimatedTextureBytes in 1L..cache.maxBytes) {
            "LRC glyph texture exceeds the 24 MiB GPU cache budget after word wrapping."
        }

        fun uploadGlyphLayer(bitmap: Bitmap): Int {
            val texture = IntArray(1)
            try {
                GLES30.glGenTextures(1, texture, 0)
                check(texture[0] != 0) { "LRC glyph texture allocation failed." }
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
                return texture[0]
            } catch (error: Throwable) {
                if (texture[0] != 0) runCatching { GLES30.glDeleteTextures(1, texture, 0) }
                throw error
            }
        }

        var shadowBitmap: Bitmap? = null
        var sharpBitmap: Bitmap? = null
        var shadowTexture = 0
        var sharpTexture = 0
        try {
            val shadow = Bitmap.createBitmap(
                shadowBitmapWidth, shadowBitmapHeight, Bitmap.Config.ARGB_8888
            )
            shadowBitmap = shadow
            shadow.setHasAlpha(true)
            shadow.setPremultiplied(true)
            val shadowCanvas = Canvas(shadow)
            shadowCanvas.scale(shadowRasterScale, shadowRasterScale)
            val shadowDrawX = (shadowWidth - rawWidth) * 0.5f
            val shadowBaseline = shadowHeight * 0.5f - (metrics.ascent + metrics.descent) * 0.5f

            paint.maskFilter = null
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(
                (LrcTextShadowStyle.ACCENT_GLOW_ALPHA * 255f).roundToInt(),
                Color.red(accent), Color.green(accent), Color.blue(accent)
            )
            paint.maskFilter = BlurMaskFilter(
                cssBlurToSkiaRadius(LrcTextShadowStyle.ACCENT_GLOW_BLUR_CSS_PX, scale),
                BlurMaskFilter.Blur.NORMAL
            )
            shadowCanvas.drawText(word, shadowDrawX, shadowBaseline, paint)
            paint.color = Color.argb(
                (LrcTextShadowStyle.DEPTH_ALPHA * 255f).roundToInt(), 0, 0, 0
            )
            paint.maskFilter = BlurMaskFilter(
                cssBlurToSkiaRadius(LrcTextShadowStyle.DEPTH_BLUR_CSS_PX, scale),
                BlurMaskFilter.Blur.NORMAL
            )
            shadowCanvas.drawText(
                word, shadowDrawX,
                shadowBaseline + LrcTextShadowStyle.DEPTH_OFFSET_Y_CSS_PX * scale,
                paint
            )

            // Keep the white glyph at native output resolution with only a tiny safety pad.
            val sharp = Bitmap.createBitmap(sharpWidth, sharpHeight, Bitmap.Config.ARGB_8888)
            sharpBitmap = sharp
            sharp.setHasAlpha(true)
            sharp.setPremultiplied(true)
            val sharpCanvas = Canvas(sharp)
            paint.maskFilter = null
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            val sharpDrawX = sharpPad.toFloat() - glyphLeft
            val sharpBaseline = sharpPad.toFloat() - glyphTop
            sharpCanvas.drawText(word, sharpDrawX, sharpBaseline, paint)

            shadowTexture = uploadGlyphLayer(shadow)
            sharpTexture = uploadGlyphLayer(sharp)
        } catch (error: Throwable) {
            if (shadowTexture != 0) runCatching { GLES30.glDeleteTextures(1, intArrayOf(shadowTexture), 0) }
            if (sharpTexture != 0) runCatching { GLES30.glDeleteTextures(1, intArrayOf(sharpTexture), 0) }
            throw error
        } finally {
            paint.maskFilter = null
            paint.style = Paint.Style.FILL
            shadowBitmap?.let { if (!it.isRecycled) it.recycle() }
            sharpBitmap?.let { if (!it.isRecycled) it.recycle() }
        }

        val item = WordTexture(
            shadowTexture = shadowTexture,
            sharpTexture = sharpTexture,
            rawWidth = rawWidth,
            sharpOffsetX = (glyphLeft + glyphRight - rawWidth) * 0.5f,
            sharpOffsetY = (metrics.ascent + metrics.descent - glyphTop - glyphBottom) * 0.5f,
            shadowBitmapWidth = shadowWidth.toFloat(),
            shadowBitmapHeight = shadowHeight.toFloat(),
            sharpBitmapWidth = sharpWidth.toFloat(),
            sharpBitmapHeight = sharpHeight.toFloat(),
            byteSize = estimatedTextureBytes
        )
        val evicted = try {
            cache.put(key, item)
        } catch (error: Throwable) {
            GLES30.glDeleteTextures(2, intArrayOf(shadowTexture, sharpTexture), 0)
            throw error
        }
        // The byte preflight guarantees this new glyph remains cached; only older
        // entries can be evicted. Never return texture handles deleted by the cache.
        check(cache.get(key) === item) { "New LRC glyph was not retained by its bounded cache." }
        evicted.forEach { old ->
            GLES30.glDeleteTextures(2, intArrayOf(old.shadowTexture, old.sharpTexture), 0)
        }
        return item
    }

    private fun link(vertex: String, fragment: String): Int {
        val shaders = IntArray(2)
        var linkedProgram = 0
        try {
            shaders[0] = compile(GLES30.GL_VERTEX_SHADER, vertex)
            shaders[1] = compile(GLES30.GL_FRAGMENT_SHADER, fragment)
            linkedProgram = GLES30.glCreateProgram()
            check(linkedProgram != 0) { "T07/W18 shader program ayırmaq mümkün olmadı." }
            GLES30.glAttachShader(linkedProgram, shaders[0])
            GLES30.glAttachShader(linkedProgram, shaders[1])
            GLES30.glLinkProgram(linkedProgram)
            val status = IntArray(1)
            GLES30.glGetProgramiv(linkedProgram, GLES30.GL_LINK_STATUS, status, 0)
            val log = GLES30.glGetProgramInfoLog(linkedProgram)
            check(status[0] == GLES30.GL_TRUE) { "T07/W18 shader link xətası: $log" }
            return linkedProgram
        } catch (error: Throwable) {
            if (linkedProgram != 0) runCatching { GLES30.glDeleteProgram(linkedProgram) }
            throw error
        } finally {
            shaders.filter { it != 0 }.forEach { shader ->
                runCatching { GLES30.glDeleteShader(shader) }
            }
        }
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
        cache.clear().forEach {
            GLES30.glDeleteTextures(2, intArrayOf(it.shadowTexture, it.sharpTexture), 0)
        }
        if (program != 0) GLES30.glDeleteProgram(program)
        if (blurProgram != 0) GLES30.glDeleteProgram(blurProgram)
        if (blurFramebuffers.any { it != 0 }) GLES30.glDeleteFramebuffers(blurFramebuffers.size, blurFramebuffers, 0)
        if (blurTextures.any { it != 0 }) GLES30.glDeleteTextures(blurTextures.size, blurTextures, 0)
        blurFramebuffers.fill(0)
        blurTextures.fill(0)
        blurTargetWidth = 0
        blurTargetHeight = 0
        blurDownsampleFactor = 0
        blurSmallWidth = 0
        blurSmallHeight = 0
        blurProgram = 0
        if (vbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        if (vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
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
            val previousIndex = lrcPreviousLineIndex(lines, active, lyricTime, clipStartSec, introDurationSec)
            val previousLine = previousIndex?.let(lines::getOrNull)
            val selectedLine = if (previousLine != null && shouldUsePreviousLrcLine(
                    active, previousLine.timeSec, lines[active].timeSec, lyricTime, clipStartSec,
                    introDurationSec, EXIT_DUR_SEC
                )
            ) previousLine else lines[active]
            val sourceWords = selectedLine.text.trim().split(WHITESPACE).filter { it.isNotEmpty() }
            if (sourceWords.isEmpty()) return 1

            val baseLayout = PlayerLayout.computeLrc(width, height, formatMode, 1)
            val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                typeface = InterFonts.load(context, baseLayout.lyricFontPx / baseLayout.cssScale).bold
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
            val words = sourceWords.flatMap { word ->
                breakLongLrcWord(word, wrapMaxW) { measurePaint.measureText(it) }
            }
            var rows = 1
            var currentW = 0f
            for (word in words) {
                val wordWidth = measurePaint.measureText(word)
                val extra = if (currentW == 0f) wordWidth else space + wordWidth
                if (currentW > 0f && currentW + extra > wrapMaxW) {
                    rows++
                    currentW = wordWidth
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
            out vec4 outColor;
            void main() {
                vec4 sampleColor = texture(uTexture, vTexCoord);
                outColor = vec4(sampleColor.rgb * uOpacity, sampleColor.a * uOpacity);
            }"""

        private const val BLUR_VERTEX_SHADER = """#version 300 es
            precision highp float;
            layout(location=0) in vec3 aPosition;
            layout(location=1) in vec2 aTexCoord;
            out vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition, 1.0);
                // FBO sampling uses an independent V-flipped UV mapping.
                vTexCoord = vec2(aTexCoord.x, 1.0 - aTexCoord.y);
            }"""

        private const val BLUR_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            in vec2 vTexCoord;
            uniform sampler2D uTexture;
            uniform float uBlurPixels;
            uniform float uSampleStepPixels;
            uniform vec2 uBlurDirection;
            out vec4 outColor;
            void main() {
                if (uBlurPixels < 0.05 || uSampleStepPixels < 0.05) {
                    outColor = texture(uTexture, vTexCoord);
                    return;
                }
                vec2 texel = 1.0 / vec2(textureSize(uTexture, 0));
                float radius = min(48.0, ceil(3.0 * uBlurPixels / uSampleStepPixels));
                vec4 sumColor = texture(uTexture, vTexCoord);
                float sumWeight = 1.0;
                // Pair adjacent Gaussian taps into one bilinear sample on each side.
                // This keeps the 3-sigma footprint while reducing 97 texture reads to at most 49.
                for (int i = 1; i <= 48; i += 2) {
                    float firstIndex = float(i);
                    if (firstIndex > radius) break;
                    float secondIndex = min(firstIndex + 1.0, radius);
                    float firstDistance = firstIndex * uSampleStepPixels;
                    float secondDistance = secondIndex * uSampleStepPixels;
                    float firstWeight = exp(-0.5 * firstDistance * firstDistance /
                        max(uBlurPixels * uBlurPixels, 1e-4));
                    float secondWeight = secondIndex > firstIndex
                        ? exp(-0.5 * secondDistance * secondDistance /
                            max(uBlurPixels * uBlurPixels, 1e-4))
                        : 0.0;
                    float pairWeight = firstWeight + secondWeight;
                    float pairedDistance = (firstDistance * firstWeight +
                        secondDistance * secondWeight) / max(pairWeight, 1e-5);
                    vec2 offsetUv = uBlurDirection * pairedDistance * texel;
                    sumColor += (texture(uTexture, vTexCoord + offsetUv) +
                        texture(uTexture, vTexCoord - offsetUv)) * pairWeight;
                    sumWeight += 2.0 * pairWeight;
                }
                outColor = sumColor / max(sumWeight, 1e-5);
            }"""
    }
}