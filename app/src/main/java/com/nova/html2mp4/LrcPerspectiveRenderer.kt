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
        lines.indexOfLast { it.timeSec <= clipStartSec }.takeIf { it >= 0 }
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

internal fun scaleLrcGlyphOffset(offset: Float, wordScale: Float): Float =
    offset * wordScale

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
    private var program = 0
    private var vao = 0
    private var vbo = 0
    private var uTextureLoc = -1
    private var uOpacityLoc = -1
    private var uMvpLoc = -1
    private var uTintLoc = -1
    private var a11SingleTexture = 0
    private var a11DoubleTexture = 0
    private var cachedA11Lines: List<LyricLine>? = null
    private var cachedA11Markers: List<Double>? = null
    private var cachedA11Gap: A11Interlude? = null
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
            font = ReferenceFonts.load().bold
            program = link(VERTEX_SHADER, FRAGMENT_SHADER)
            uTextureLoc = GLES30.glGetUniformLocation(program, "uTexture")
            uOpacityLoc = GLES30.glGetUniformLocation(program, "uOpacity")
            uMvpLoc = GLES30.glGetUniformLocation(program, "uMvp")
            uTintLoc = GLES30.glGetUniformLocation(program, "uTint")
    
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
            a11SingleTexture = createA11NoteTexture(double = false)
            a11DoubleTexture = createA11NoteTexture(double = true)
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
        blankMarkers: List<Double> = emptyList(),
        bassEnergy: Float = 0f,
        formatMode: VideoFormatMode,
        visible: Boolean,
        accent: Int,
        lyricRowCount: Int = 1,
        stageScale: Float = 1f,
        stageOffsetYCss: Float = 0f,
        cardAlpha: Float = 1f,
        instantMode: Boolean = false,
        freezeTransitions: Boolean = false,
        introDurationSec: Double = ExactTimeline.INTRO_DUR,
    ) {
        if (!initialized || !visible || lines.isEmpty() || cardAlpha <= 0.001f) return
        val lyricTime = clipStartSec + if (freezeTransitions) 0.0 else sequenceTimeSec
        val layout = PlayerLayout.computeLrc(width, height, formatMode, lyricRowCount)
        val a11Gap = selectedA11Interlude(lines, blankMarkers)
        if (a11Gap != null && lyricTime >= a11Gap.startSec && lyricTime < a11Gap.endSec) {
            val elapsedInGap = lyricTime - a11Gap.startSec
            val remainingInGap = a11Gap.endSec - lyricTime
            val noteEnvelope = a11InterludeEnvelope(elapsedInGap, a11Gap.durationSec)
            val fadeOutPrevious = a11TransitionProgress(elapsedInGap)
            val nextLineIndex = lines.indexOfFirst {
                it.timeSec == a11Gap.nextTimeSec && it.text == a11Gap.nextText
            }
            val nextLineDuration = if (nextLineIndex >= 0) {
                lines.getOrNull(nextLineIndex + 1)?.let {
                    (it.timeSec - a11Gap.endSec).coerceAtLeast(1.0)
                } ?: 3.6
            } else {
                3.6
            }

            // The explicitly empty LRC row marks the previous lyric's end.
            // Fade it away while the note field fades in instead of hard-cutting it.
            if (elapsedInGap < A11_TRANSITION_SECONDS) {
                drawLine(
                    text = a11Gap.previousText,
                    width = width,
                    height = height,
                    layout = layout,
                    scale = layout.cssScale,
                    accent = accent,
                    glRotateX = 0f,
                    glTranslateY = 0f,
                    alpha = ((1.0 - fadeOutPrevious) * cardAlpha).toFloat(),
                    wordDuration = 1.2,
                    elapsed = 5.0,
                    instant = true,
                    stageScale = stageScale,
                    stageOffsetYCss = stageOffsetYCss
                )
            }

            drawA11Notes(
                width = width,
                height = height,
                elapsedSec = elapsedInGap,
                layout = layout,
                accent = accent,
                bassEnergy = bassEnergy,
                stageScale = stageScale,
                stageOffsetYCss = stageOffsetYCss,
                cardAlpha = (cardAlpha * noteEnvelope).toFloat()
            )

            // Start the next lyric just before its LRC timestamp. The same elapsed
            // value is continued by the normal lyric path after the gap, avoiding a
            // second entrance animation or a 0.21s reappearance of the old line.
            val nextEntryElapsed = A11_TRANSITION_SECONDS - remainingInGap.coerceAtMost(A11_TRANSITION_SECONDS)
            if (
                nextLineIndex >= 0 && lyricTime >= a11Gap.endSec - A11_TRANSITION_SECONDS &&
                !instantMode && !freezeTransitions
            ) {
                val enterProgress = ExactTimeline.cubicBezier(
                    (nextEntryElapsed / ENTER_DUR_SEC).coerceIn(0.0, 1.0),
                    0.16, 1.0, 0.3, 1.0
                )
                drawLine(
                    text = a11Gap.nextText,
                    width = width,
                    height = height,
                    layout = layout,
                    scale = layout.cssScale,
                    accent = accent,
                    glRotateX = (80.0 * (1.0 - enterProgress)).toFloat(),
                    glTranslateY = (-22.0 * layout.cssScale * (1.0 - enterProgress)).toFloat(),
                    alpha = (enterProgress * cardAlpha).toFloat(),
                    wordDuration = nextLineDuration,
                    elapsed = nextEntryElapsed,
                    instant = false,
                    stageScale = stageScale,
                    stageOffsetYCss = stageOffsetYCss
                )
            }
            return
        }
        val active = lines.indexOfLast { it.timeSec <= lyricTime }
        if (active < 0) return
        val scale = layout.cssScale
        val activeLine = lines[active]
        val nextLine = lines.getOrNull(active + 1)
        val lineDuration = nextLine?.let { max(1.0, it.timeSec - activeLine.timeSec) } ?: 3.6
        val isA11ReturnLine = a11Gap != null &&
            activeLine.timeSec == a11Gap.endSec && activeLine.text == a11Gap.nextText
        val regularTransitionStart = lrcTransitionStartAt(
            activeLine.timeSec, clipStartSec, introDurationSec
        )
        val transitionStart = if (isA11ReturnLine) {
            maxOf(regularTransitionStart, a11Gap!!.endSec - A11_TRANSITION_SECONDS)
        } else {
            regularTransitionStart
        }
        val currentElapsed = (lyricTime - transitionStart).coerceAtLeast(0.0)
        val isInitialAtStart = activeLine.timeSec <= clipStartSec
        val previousIndex = lrcPreviousLineIndex(lines, active, lyricTime, clipStartSec, introDurationSec)
        val previousLine = previousIndex?.let(lines::getOrNull)
        // The old lyric has already exited into A11. Never resurrect it after the
        // note animation; the incoming line continues the pre-end transition instead.
        val previous = if (!instantMode && !isA11ReturnLine && previousLine != null &&
            shouldUsePreviousLrcLine(
                active, previousLine.timeSec, activeLine.timeSec, lyricTime, clipStartSec,
                introDurationSec, EXIT_DUR_SEC
            )
        ) previousLine else null
        val enterDelay = if (previous != null) EXIT_DUR_SEC else 0.0
        val enterElapsed = currentElapsed - enterDelay
        if (previous == null && enterElapsed < 0.0) return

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
        font = ReferenceFonts.load().bold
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
        GLES30.glUniform4f(uTintLoc, 1f, 1f, 1f, 1f)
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
                            wordCenterX - blockCenterX + scaleLrcGlyphOffset(offsetX, wordScale),
                            blockCenterY - rowCenterY + scaleLrcGlyphOffset(offsetY, wordScale),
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

    private fun selectedA11Interlude(
        lines: List<LyricLine>,
        blankMarkers: List<Double>
    ): A11Interlude? {
        if (cachedA11Lines !== lines || cachedA11Markers !== blankMarkers) {
            cachedA11Lines = lines
            cachedA11Markers = blankMarkers
            cachedA11Gap = findSingleA11Interlude(lines, blankMarkers)
        }
        return cachedA11Gap
    }

    private data class A11NoteSpec(
        val ox: Float,
        val speed: Double,
        val phase: Double,
        val size: Float,
        val double: Boolean
    )

    private fun drawA11Notes(
        width: Int,
        height: Int,
        elapsedSec: Double,
        layout: PlayerLayout.LrcLayout,
        accent: Int,
        bassEnergy: Float,
        stageScale: Float,
        stageOffsetYCss: Float,
        cardAlpha: Float
    ) {
        if (a11SingleTexture == 0 || a11DoubleTexture == 0) return
        val specs = A11_NOTES
        val unit = max(8f, min(width, height) * 0.11f)
        Matrix.orthoM(projection, 0, 0f, width.toFloat(), height.toFloat(), 0f, -10f, 10f)
        Matrix.setIdentityM(view, 0)
        Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0)

        GLES30.glUseProgram(program)
        GLES30.glBindVertexArray(vao)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glUniform1i(uTextureLoc, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

        val centerX = width * 0.5f
        val centerY = height * 0.5f
        val safeBass = bassEnergy.coerceIn(0f, 1f)
        val bright = floatArrayOf(
            ((Color.red(accent) + (255 - Color.red(accent)) * 0.72f) / 255f),
            ((Color.green(accent) + (255 - Color.green(accent)) * 0.72f) / 255f),
            ((Color.blue(accent) + (255 - Color.blue(accent)) * 0.72f) / 255f)
        )

        specs.forEachIndexed { index, note ->
            val phase = ((elapsedSec * note.speed + note.phase) % 1.0 + 1.0) % 1.0
            val alpha = (kotlin.math.sin(phase * Math.PI) * 0.92 * cardAlpha).toFloat()
            if (alpha <= 0.001f) return@forEachIndexed

            var x = centerX + note.ox * width +
                (kotlin.math.sin(phase * (Math.PI * 2.0) + note.phase * 6.0) * unit * 0.65).toFloat()
            var y = centerY + height * 0.34f - phase.toFloat() * height * 0.68f
            val size = unit * note.size * (0.9f + safeBass * 0.14f)
            val rotation = kotlin.math.sin(elapsedSec * 1.8 + note.phase * 5.0) * 0.14 * (180.0 / Math.PI)

            x = centerX + (x - centerX) * stageScale
            y = centerY + (y - centerY) * stageScale + stageOffsetYCss * layout.cssScale * stageScale
            val spriteWidth = size * 1.55f
            val spriteHeight = size * 1.86f
            val drawCenterY = y - size * 0.25f

            Matrix.setIdentityM(model, 0)
            Matrix.translateM(model, 0, x, drawCenterY, 0f)
            Matrix.rotateM(model, 0, rotation.toFloat(), 0f, 0f, 1f)
            // A11 note bitmaps are authored in Android's top-down Canvas space.
            // Flip only these sprites on Y so their stems point upward in GL output.
            Matrix.scaleM(model, 0, spriteWidth * 0.5f, -spriteHeight * 0.5f, 1f)
            Matrix.multiplyMM(mvp, 0, viewProjection, 0, model, 0)

            val tintMix = when (index % 3) {
                0 -> 0.0f
                1 -> 0.22f
                else -> 0.10f
            }
            GLES30.glUniform4f(
                uTintLoc,
                bright[0] * (1f - tintMix) + tintMix,
                bright[1] * (1f - tintMix) + tintMix,
                bright[2] * (1f - tintMix) + tintMix,
                1f
            )
            GLES30.glUniformMatrix4fv(uMvpLoc, 1, false, mvp, 0)
            GLES30.glUniform1f(uOpacityLoc, alpha)
            GLES30.glBindTexture(
                GLES30.GL_TEXTURE_2D,
                if (note.double) a11DoubleTexture else a11SingleTexture
            )
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }

        GLES30.glBindVertexArray(0)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUniform4f(uTintLoc, 1f, 1f, 1f, 1f)
    }

    private fun createA11NoteTexture(double: Boolean): Int {
        val bitmap = Bitmap.createBitmap(128, 160, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 12f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            maskFilter = BlurMaskFilter(9f, BlurMaskFilter.Blur.NORMAL)
            alpha = 95
        }
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val stemGlow = Paint(glow).apply { style = Paint.Style.STROKE; strokeWidth = 13f }
        val stem = Paint(rim).apply { strokeWidth = 6f }
        val path = android.graphics.Path()

        fun head(cx: Float, cy: Float, rx: Float, ry: Float) {
            canvas.save()
            canvas.rotate(-20f, cx, cy)
            canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, glow.apply { style = Paint.Style.FILL; maskFilter = BlurMaskFilter(8f, BlurMaskFilter.Blur.NORMAL) })
            canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, body.apply { style = Paint.Style.FILL })
            canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, rim.apply { style = Paint.Style.STROKE; strokeWidth = 2.4f })
            canvas.restore()
        }

        if (!double) {
            head(42f, 119f, 33f, 21f)
            path.moveTo(65f, 116f)
            path.lineTo(65f, 26f)
            path.quadTo(112f, 36f, 96f, 78f)
            canvas.drawPath(path, stemGlow)
            canvas.drawPath(path, stem)
        } else {
            head(28f, 119f, 25f, 17f)
            head(83f, 106f, 25f, 17f)
            path.moveTo(48f, 116f)
            path.lineTo(48f, 29f)
            path.lineTo(104f, 17f)
            path.lineTo(104f, 101f)
            canvas.drawPath(path, stemGlow)
            canvas.drawPath(path, stem)
            val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 2f
                strokeCap = Paint.Cap.ROUND
                alpha = 190
            }
            canvas.drawLine(51f, 34f, 100f, 23f, shine)
        }

        val texture = IntArray(1)
        try {
            GLES30.glGenTextures(1, texture, 0)
            check(texture[0] != 0) { "A11 not teksturası yaradıla bilmədi." }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            return texture[0]
        } catch (error: Throwable) {
            if (texture[0] != 0) runCatching { GLES30.glDeleteTextures(1, texture, 0) }
            throw error
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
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
        if (a11SingleTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(a11SingleTexture), 0)
        if (a11DoubleTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(a11DoubleTexture), 0)
        a11SingleTexture = 0
        a11DoubleTexture = 0
        cachedA11Lines = null
        cachedA11Markers = null
        cachedA11Gap = null
        if (program != 0) GLES30.glDeleteProgram(program)
        if (vbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        if (vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        program = 0
        vao = 0
        vbo = 0
        initialized = false
    }

    companion object {
        private val A11_NOTES = listOf(
            A11NoteSpec(-0.24f, 0.28, 0.10, 1.00f, false),
            A11NoteSpec(0.02f, 0.22, 0.42, 1.18f, true),
            A11NoteSpec(0.25f, 0.26, 0.72, 0.92f, false),
            A11NoteSpec(-0.11f, 0.24, 0.85, 0.82f, false),
            A11NoteSpec(0.14f, 0.30, 0.24, 0.88f, true)
        )
        private const val EXIT_DUR_SEC = 0.21
        private const val ENTER_DUR_SEC = 0.62
        private const val WORD_DUR_SEC = 0.58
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
                typeface = ReferenceFonts.load().bold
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
            uniform vec4 uTint;
            out vec4 outColor;
            void main() {
                vec4 sampleColor = texture(uTexture, vTexCoord);
                float alpha = sampleColor.a * uOpacity * uTint.a;
                outColor = vec4(sampleColor.rgb * uTint.rgb * uOpacity * uTint.a, alpha);
            }"""


    }
}