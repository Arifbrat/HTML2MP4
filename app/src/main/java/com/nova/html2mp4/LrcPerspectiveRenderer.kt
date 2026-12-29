package com.nova.html2mp4

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.LinkedHashMap
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * T07/W18 LRC renderer. Each word is a premultiplied texture on its own GLES3
 * perspective quad: the line uses a rotateX flip while words gather from Z=-260px.
 */
class LrcPerspectiveRenderer(private val context: Context) {
    private data class WordTexture(val texture: Int, val width: Float, val height: Float, val pad: Float)
    private data class PlacedWord(val text: String, val x: Float, val y: Float, val texture: WordTexture)

    private val cache = LinkedHashMap<String, WordTexture>(96, 0.75f, true)
    private var program = 0
    private var vao = 0
    private var vbo = 0
    private var initialized = false
    private var font = Typeface.DEFAULT_BOLD
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.LEFT
        isFilterBitmap = true
    }
    private val vertexData = ByteBuffer.allocateDirect(4 * 5 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val viewProjection = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val look = FloatArray(3)
    private var fontPx = 0f
    private var scale = 1f
    private var screenWidth = 1
    private var screenHeight = 1
    private var maximumWidth = 1f
    private var textCenterX = 1f
    private var textCenterY = 1f

    fun initialize() {
        if (initialized) return
        font = InterFonts.load(context).semiBold
        program = link(VERTEX_SHADER, FRAGMENT_SHADER)
        val arrays = IntArray(1)
        GLES30.glGenVertexArrays(1, arrays, 0)
        vao = arrays[0]
        val buffers = IntArray(1)
        GLES30.glGenBuffers(1, buffers, 0)
        vbo = buffers[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 4 * 5 * 4, null, GLES30.GL_DYNAMIC_DRAW)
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
        accent: Int
    ) {
        if (!initialized || !visible || lines.isEmpty()) return
        val lyricTime = clipStartSec + sequenceTimeSec
        val active = lines.indexOfLast { it.timeSec <= lyricTime }
        if (active < 0) return

        screenWidth = width
        screenHeight = height
        scale = if (formatMode == VideoFormatMode.PORTRAIT_916) width / 400f else height / 400f
        val vertical = formatMode == VideoFormatMode.PORTRAIT_916
        fontPx = (if (vertical) 34f else 29f) * scale
        maximumWidth = if (vertical) {
            width * 0.86f
        } else {
            min(width * 0.44f, fontPx * 17f * 0.60f)
        }
        textCenterX = if (vertical) width * 0.5f else width * 0.25f
        val cssHeight = height / scale
        val lyricHeight = if (vertical) (cssHeight * 0.16f).coerceIn(84f, 140f) * scale else height * 0.62f
        val stagePad = if (vertical) 36f * scale else 0f
        textCenterY = if (vertical) stagePad + lyricHeight * 0.5f else height * 0.50f

        val nextLineTime = lines.getOrNull(active + 1)?.timeSec ?: (lines[active].timeSec + 1.2)
        val lineDuration = (nextLineTime - lines[active].timeSec).coerceAtLeast(0.12)
        val currentElapsed = (lyricTime - lines[active].timeSec).coerceAtLeast(0.0)
        val enterProgress = cubicBezier((currentElapsed / 0.62).coerceIn(0.0, 1.0), 0.16, 1.0, 0.3, 1.0)
        val enterRotation = -80.0 * (1.0 - enterProgress)
        val enterY = -22.0 * scale * (1.0 - enterProgress)
        val enterAlpha = enterProgress.toFloat()

        val previous = lines.getOrNull(active - 1)
        if (previous != null && currentElapsed < 0.21) {
            val exitP = cubicBezier((currentElapsed / 0.21).coerceIn(0.0, 1.0), 0.42, 0.0, 1.0, 1.0)
            drawLine(
                previous.text, width, height, formatMode, accent,
                rotationX = 72.0 * exitP,
                translateY = 16.0 * scale * exitP,
                alpha = (1.0 - exitP).toFloat(),
                wordDuration = 1.2,
                elapsed = 2.0
            )
        }
        drawLine(
            lines[active].text, width, height, formatMode, accent,
            rotationX = enterRotation,
            translateY = enterY,
            alpha = enterAlpha,
            wordDuration = lineDuration,
            elapsed = currentElapsed
        )
    }

    private fun drawLine(
        text: String,
        width: Int,
        height: Int,
        formatMode: VideoFormatMode,
        accent: Int,
        rotationX: Double,
        translateY: Double,
        alpha: Float,
        wordDuration: Double,
        elapsed: Double
    ) {
        if (text.isBlank() || alpha <= 0.001f) return
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return
        paint.textSize = fontPx
        paint.typeface = font
        paint.color = Color.WHITE
        paint.setShadowLayer(fontPx * 0.30f, 0f, fontPx * 0.10f, Color.argb(125, Color.red(accent), Color.green(accent), Color.blue(accent)))
        val pad = max(3f, fontPx * 0.08f)
        val space = paint.measureText(" ") * 0.75f
        val textures = words.map { word -> wordTexture(word, fontPx, pad, accent) }
        val rows = ArrayList<MutableList<Int>>()
        val rowWidths = ArrayList<Float>()
        var currentRow = ArrayList<Int>()
        var currentWidth = 0f
        for (index in words.indices) {
            val wordWidth = textures[index].width
            val extra = if (currentRow.isEmpty()) wordWidth else space + wordWidth
            if (currentRow.isNotEmpty() && currentWidth + extra > maximumWidth) {
                rows += currentRow
                rowWidths += currentWidth
                currentRow = ArrayList()
                currentWidth = 0f
            }
            if (currentRow.isNotEmpty()) currentWidth += space
            currentRow += index
            currentWidth += wordWidth
        }
        if (currentRow.isNotEmpty()) {
            rows += currentRow
            rowWidths += currentWidth
        }

        val lineHeight = fontPx * 1.28f
        val topStart = textCenterY - (rows.size - 1) * lineHeight * 0.5f
        val stepMs = (wordDuration.coerceAtLeast(1.2) * 420.0 / words.size).toInt().coerceIn(24, 85)
        val cameraZ = 720f * scale
        val fovy = Math.toDegrees(2.0 * atan(height / (2.0 * cameraZ))).toFloat()
        Matrix.perspectiveM(projection, 0, fovy, width.toFloat() / height.toFloat(), 1f, 10000f * scale)
        Matrix.setLookAtM(view, 0, 0f, 0f, cameraZ, 0f, 0f, 0f, 0f, 1f, 0f)
        Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0)

        GLES30.glUseProgram(program)
        GLES30.glBindVertexArray(vao)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uTexture"), 0)
        val opacityLocation = GLES30.glGetUniformLocation(program, "uOpacity")
        val mvpLocation = GLES30.glGetUniformLocation(program, "uMvp")

        rows.forEachIndexed { rowIndex, row ->
            var x = textCenterX - rowWidths[rowIndex] * 0.5f
            val rowTop = topStart + rowIndex * lineHeight
            row.forEach { wordIndex ->
                val tex = textures[wordIndex]
                val word = words[wordIndex]
                val wordWidth = tex.width
                val wordHeight = tex.height
                val delaySec = wordIndex * stepMs / 1000.0
                val wordProgress = cubicBezier(((elapsed - delaySec) / 0.58).coerceIn(0.0, 1.0), 0.16, 1.0, 0.3, 1.0)
                val wordScale = (0.54 + 0.46 * wordProgress).toFloat()
                val z = (-260.0 * scale * (1.0 - wordProgress)).toFloat()
                val wordAlpha = alpha * wordProgress.toFloat()
                if (wordAlpha > 0.001f) {
                    val centerX = x + wordWidth * 0.5f
                    val centerYTop = rowTop + lineHeight * 0.5f
                    Matrix.setIdentityM(model, 0)
                    Matrix.translateM(model, 0, centerX, height * 0.5f - centerYTop + translateY.toFloat(), z)
                    Matrix.rotateM(model, 0, rotationX.toFloat(), 1f, 0f, 0f)
                    Matrix.scaleM(model, 0, wordWidth * 0.5f * wordScale, wordHeight * 0.5f * wordScale, 1f)
                    Matrix.multiplyMM(mvp, 0, viewProjection, 0, model, 0)
                    GLES30.glUniformMatrix4fv(mvpLocation, 1, false, mvp, 0)
                    GLES30.glUniform1f(opacityLocation, wordAlpha)
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex.texture)
                    uploadQuad()
                    GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
                }
                x += wordWidth + space
            }
        }
        GLES30.glBindVertexArray(0)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun uploadQuad() {
        vertexData.clear()
        vertexData.put(floatArrayOf(
            -1f, -1f, 0f, 0f, 1f,
             1f, -1f, 0f, 1f, 1f,
            -1f,  1f, 0f, 0f, 0f,
             1f,  1f, 0f, 1f, 0f
        ))
        vertexData.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, 4 * 5 * 4, vertexData)
    }

    private fun wordTexture(word: String, size: Float, pad: Float, accent: Int): WordTexture {
        val key = word + "|" + size.toInt() + "|" + pad.toInt()
        cache[key]?.let { return it }
        paint.textSize = size
        paint.typeface = font
        paint.color = Color.WHITE
        val metrics = paint.fontMetrics
        val width = max(1, ceil(paint.measureText(word) + pad * 2f).toInt())
        val height = max(1, ceil(metrics.descent - metrics.ascent + pad * 2f).toInt())
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.setHasAlpha(true)
        bitmap.setPremultiplied(true)
        val canvas = Canvas(bitmap)
        paint.setShadowLayer(size * 0.30f, 0f, size * 0.10f, Color.argb(125, Color.red(accent), Color.green(accent), Color.blue(accent)))
        canvas.drawText(word, pad, pad - metrics.ascent, paint)
        paint.clearShadowLayer()
        val texture = IntArray(1)
        GLES30.glGenTextures(1, texture, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        bitmap.recycle()
        val item = WordTexture(texture[0], width.toFloat(), height.toFloat(), pad)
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

    private fun cubicBezier(x: Double, x1: Double, y1: Double, x2: Double, y2: Double): Double {
        val target = x.coerceIn(0.0, 1.0)
        fun bezier(t: Double, a: Double, b: Double): Double {
            val inv = 1.0 - t
            return 3.0 * inv * inv * t * a + 3.0 * inv * t * t * b + t * t * t
        }
        var low = 0.0
        var high = 1.0
        repeat(12) {
            val mid = (low + high) * 0.5
            if (bezier(mid, x1, x2) < target) low = mid else high = mid
        }
        return bezier((low + high) * 0.5, y1, y2).coerceIn(0.0, 1.0)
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
        check(status[0] == GLES30.GL_TRUE) { "T07/W18 shader compile xətası: $log" }
        return shader
    }

    fun release() {
        if (!initialized) return
        cache.values.forEach { GLES30.glDeleteTextures(1, intArrayOf(it.texture), 0) }
        cache.clear()
        GLES30.glDeleteProgram(program)
        GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        program = 0
        vao = 0
        vbo = 0
        initialized = false
    }

    companion object {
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
                vec4 c = texture(uTexture, vTexCoord);
                outColor = vec4(c.rgb * uOpacity, c.a * uOpacity);
            }"""
    }
}
