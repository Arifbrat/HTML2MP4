package com.nova.liquidglass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.graphics.PixelFormat
import android.view.View
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Native GLES 3.0 port of the supplied HTML's WebGL2 smoked-glass renderer.
 * The fragment shader is kept byte-for-byte from the source HTML shader body.
 * No WebView, JavaScript engine, or HTML renderer is used by this view.
 */
class LiquidGlassGLSurface(context: Context) : GLSurfaceView(context) {
    private val glassRenderer = Renderer(context)
    private val pixelRatio = min(1f, 1.5f / resources.displayMetrics.density.coerceAtLeast(1f))
    private var fixedBufferWidth = 0
    private var fixedBufferHeight = 0

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        preserveEGLContextOnPause = true
        setZOrderOnTop(false)
        setRenderer(glassRenderer)
        renderMode = RENDERMODE_CONTINUOUSLY
        isClickable = false
        isFocusable = false
    }

    fun setCover(bitmap: Bitmap?) = glassRenderer.setCover(bitmap)
    fun setBackground(bitmap: Bitmap?) = glassRenderer.setBackground(bitmap)
    fun setAccent(color: Int) = glassRenderer.setAccent(color)
    fun setPlaying(value: Boolean) = glassRenderer.setPlaying(value)
    fun setLrcMode(value: Boolean) = glassRenderer.setLrcMode(value)
    fun setBass(value: Float) = glassRenderer.setBass(value)
    fun setPointer(x: Float, y: Float, active: Boolean) = glassRenderer.setPointer(x * pixelRatio, y * pixelRatio, active)
    fun setRipple(x: Float, y: Float, strength: Float = .85f) = glassRenderer.setRipple(x * pixelRatio, y * pixelRatio, strength)

    /** Pass bounds in this GLSurfaceView's local physical-pixel coordinates. */
    fun updateGeometry(card: Rect, cardRadius: Float, art: Rect, artRadius: Float, volume: Rect, volumeRadius: Float, vertical: Boolean) {
        glassRenderer.setGeometry(card, cardRadius, art, artRadius, volume, volumeRadius, vertical)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            val targetW = max(1, (w * pixelRatio).roundToInt())
            val targetH = max(1, (h * pixelRatio).roundToInt())
            if (targetW != fixedBufferWidth || targetH != fixedBufferHeight) {
                fixedBufferWidth = targetW
                fixedBufferHeight = targetH
                holder.setFixedSize(targetW, targetH)
            }
        }
    }

    override fun onPause() {
        super.onPause()
    }

    private class Renderer(private val context: Context) : GLSurfaceView.Renderer {
        private data class Geometry(
            val card: Rect = Rect(), val cardRadius: Float = 0f,
            val art: Rect = Rect(), val artRadius: Float = 0f,
            val volume: Rect = Rect(), val volumeRadius: Float = 0f,
            val vertical: Boolean = true
        )

        @Volatile private var geometry = Geometry()
        @Volatile private var coverBitmap: Bitmap? = null
        @Volatile private var backgroundBitmap: Bitmap? = null
        @Volatile private var accent = intArrayOf(14, 165, 233)
        @Volatile private var playing = false
        @Volatile private var bass = 0f
        @Volatile private var lrcMode = false
        @Volatile private var pointer = floatArrayOf(-1f, -1f, 0f)
        @Volatile private var ripple = floatArrayOf(0f, 0f, 0f, 0f)
        @Volatile private var rippleStartNs = 0L

        private var program = 0
        private var coverTexture = 0
        private var backgroundTexture = 0
        private var surfaceWidth = 1
        private var surfaceHeight = 1
        private var startNs = 0L
        private var lastCover: Bitmap? = null
        private var lastBackground: Bitmap? = null
        private val hasNewCover = AtomicBoolean(false)
        private val hasNewBackground = AtomicBoolean(false)
        private val uniform = HashMap<String, Int>()

        fun setCover(bitmap: Bitmap?) {
            coverBitmap = bitmap
            hasNewCover.set(true)
            if (backgroundBitmap == null) hasNewBackground.set(true)
        }

        fun setBackground(bitmap: Bitmap?) {
            backgroundBitmap = bitmap
            hasNewBackground.set(true)
        }

        fun setAccent(color: Int) {
            accent = intArrayOf(android.graphics.Color.red(color), android.graphics.Color.green(color), android.graphics.Color.blue(color))
        }

        fun setPlaying(value: Boolean) { playing = value }
        fun setLrcMode(value: Boolean) { lrcMode = value }
        fun setBass(value: Float) { bass = value.coerceIn(0f, 1f) }
        fun setPointer(x: Float, y: Float, active: Boolean) { pointer = floatArrayOf(x, surfaceHeight - y, if (active) 1f else 0f) }
        fun setRipple(x: Float, y: Float, strength: Float) {
            ripple = floatArrayOf(x, surfaceHeight - y, 0f, strength.coerceIn(0f, 1f))
            rippleStartNs = System.nanoTime()
        }

        fun setGeometry(card: Rect, cardRadius: Float, art: Rect, artRadius: Float, volume: Rect, volumeRadius: Float, vertical: Boolean) {
            geometry = Geometry(Rect(card), cardRadius, Rect(art), artRadius, Rect(volume), volumeRadius, vertical)
        }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glDisable(GLES30.GL_CULL_FACE)
            GLES30.glDisable(GLES30.GL_BLEND)
            program = linkProgram(readAsset("shaders/liquid_glass.vert"), readAsset("shaders/liquid_glass.frag"))
            coverTexture = createTexture(0)
            backgroundTexture = createTexture(1)
            val names = arrayOf(
                "uRes", "uTime", "uPointer", "uPointerActive", "uPlaying", "uBass",
                "uCoverTex", "uCoverSize", "uBgTex", "uBgSize", "uAccent", "uVertical", "uLrcMode",
                "uCardRect", "uCardRad", "uArtRect", "uArtRad", "uVolRect", "uRipple", "uScale"
            )
            names.forEach { uniform[it] = GLES30.glGetUniformLocation(program, it) }
            GLES30.glUseProgram(program)
            GLES30.glUniform1i(loc("uCoverTex"), 0)
            GLES30.glUniform1i(loc("uBgTex"), 1)
            startNs = System.nanoTime()
            hasNewCover.set(true)
            hasNewBackground.set(true)
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            surfaceWidth = max(1, width)
            surfaceHeight = max(1, height)
            GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        }

        override fun onDrawFrame(gl: GL10?) {
            if (program == 0) return
            uploadPendingTextures()
            val g = geometry
            val cover = lastCover
            val bg = lastBackground ?: cover
            GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
            GLES30.glUseProgram(program)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, coverTexture)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backgroundTexture)

            val seconds = (System.nanoTime() - startNs) / 1_000_000_000f
            val cardRect = rectUniform(g.card)
            val artRect = rectUniform(g.art)
            val volRect = rectUniform(g.volume)
            val scale = ((g.card.width().toFloat() / if (g.vertical) 480f else 1100f).coerceIn(.42f, 2.2f))
            val ptr = pointer
            val rip = ripple
            val a = accent

            GLES30.glUniform1f(loc("uTime"), seconds)
            GLES30.glUniform2f(loc("uRes"), surfaceWidth.toFloat(), surfaceHeight.toFloat())
            GLES30.glUniform2f(loc("uPointer"), ptr[0], ptr[1])
            GLES30.glUniform1f(loc("uPointerActive"), ptr[2])
            GLES30.glUniform1f(loc("uPlaying"), if (playing) 1f else 0f)
            GLES30.glUniform1f(loc("uBass"), bass)
            GLES30.glUniform2f(loc("uCoverSize"), (cover?.width ?: 1).toFloat(), (cover?.height ?: 1).toFloat())
            GLES30.glUniform2f(loc("uBgSize"), (bg?.width ?: 1).toFloat(), (bg?.height ?: 1).toFloat())
            GLES30.glUniform3f(loc("uAccent"), a[0] / 255f, a[1] / 255f, a[2] / 255f)
            GLES30.glUniform1f(loc("uVertical"), if (g.vertical) 1f else 0f)
            GLES30.glUniform1f(loc("uLrcMode"), if (lrcMode) 1f else 0f)
            GLES30.glUniform4f(loc("uCardRect"), cardRect[0], cardRect[1], cardRect[2], cardRect[3])
            GLES30.glUniform1f(loc("uCardRad"), g.cardRadius)
            GLES30.glUniform4f(loc("uArtRect"), artRect[0], artRect[1], artRect[2], artRect[3])
            GLES30.glUniform1f(loc("uArtRad"), g.artRadius)
            GLES30.glUniform4f(loc("uVolRect"), volRect[0], volRect[1], volRect[2], volRect[3])
            val rippleAge = if (rippleStartNs == 0L) -10f else ((System.nanoTime() - rippleStartNs) / 1_000_000_000f)
            GLES30.glUniform4f(loc("uRipple"), rip[0], rip[1], rippleAge, rip[3])
            GLES30.glUniform1f(loc("uScale"), scale)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        }

        private fun rectUniform(rect: Rect): FloatArray {
            if (rect.isEmpty) return floatArrayOf(surfaceWidth / 2f, surfaceHeight / 2f, 1f, 1f)
            val cx = rect.exactCenterX()
            val cy = surfaceHeight - rect.exactCenterY()
            return floatArrayOf(cx, cy, max(1f, rect.width() / 2f), max(1f, rect.height() / 2f))
        }

        private fun uploadPendingTextures() {
            if (hasNewCover.compareAndSet(true, false)) {
                val bitmap = coverBitmap
                if (bitmap != null && !bitmap.isRecycled) {
                    uploadBitmap(coverTexture, bitmap, 1024)
                    lastCover = bitmap
                }
            }
            if (hasNewBackground.compareAndSet(true, false)) {
                val bitmap = backgroundBitmap
                if (bitmap != null && !bitmap.isRecycled) {
                    uploadBitmap(backgroundTexture, bitmap, 768)
                    lastBackground = bitmap
                } else {
                    lastBackground = lastCover
                    if (lastCover != null) uploadBitmap(backgroundTexture, lastCover!!, 768)
                }
            }
        }

        private fun uploadBitmap(texture: Int, source: Bitmap, maxEdge: Int) {
            val ratio = min(1f, maxEdge.toFloat() / max(source.width, source.height).toFloat())
            val width = max(1, (source.width * ratio).roundToInt())
            val height = max(1, (source.height * ratio).roundToInt())
            val scaled = if (source.width == width && source.height == height) source
                else Bitmap.createScaledBitmap(source, width, height, true)
            val flip = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(flip)
            val matrix = Matrix().apply { setScale(1f, -1f, width / 2f, height / 2f) }
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
            canvas.drawBitmap(scaled, matrix, paint)
            GLES30.glActiveTexture(if (texture == coverTexture) GLES30.GL_TEXTURE0 else GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, flip, 0)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            flip.recycle()
            if (scaled !== source) scaled.recycle()
        }

        private fun createTexture(unit: Int): Int {
            val names = IntArray(1)
            GLES30.glGenTextures(1, names, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, names[0])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_MIRRORED_REPEAT)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_MIRRORED_REPEAT)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            val blank = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
            blank.put(byteArrayOf(8, 12, 20, -1)).position(0)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, blank)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            return names[0]
        }

        private fun readAsset(path: String): String = context.assets.open(path).bufferedReader().use { it.readText() }

        private fun compileShader(type: Int, source: String): Int {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                val error = GLES30.glGetShaderInfoLog(shader)
                GLES30.glDeleteShader(shader)
                throw IllegalStateException("GLSL compile failed: $error")
            }
            return shader
        }

        private fun linkProgram(vertex: String, fragment: String): Int {
            val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertex)
            val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragment)
            val linked = GLES30.glCreateProgram()
            GLES30.glAttachShader(linked, vs)
            GLES30.glAttachShader(linked, fs)
            GLES30.glLinkProgram(linked)
            GLES30.glDeleteShader(vs)
            GLES30.glDeleteShader(fs)
            val ok = IntArray(1)
            GLES30.glGetProgramiv(linked, GLES30.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) {
                val error = GLES30.glGetProgramInfoLog(linked)
                GLES30.glDeleteProgram(linked)
                throw IllegalStateException("GLSL link failed: $error")
            }
            return linked
        }

        private fun loc(name: String): Int = uniform[name] ?: -1
    }
}

/** Calculate GL-space rectangles from native View layout, never by guessing CSS dp. */
fun LiquidGlassGLSurface.syncFromViews(
    card: View?, art: View?, volume: View?, vertical: Boolean, density: Float
) {
    if (card == null || art == null || volume == null || width <= 0 || height <= 0) return
    val rootLoc = IntArray(2)
    val cardLoc = IntArray(2)
    val artLoc = IntArray(2)
    val volLoc = IntArray(2)
    getLocationOnScreen(rootLoc)
    card.getLocationOnScreen(cardLoc)
    art.getLocationOnScreen(artLoc)
    volume.getLocationOnScreen(volLoc)
    val scale = min(1f, 1.5f / density.coerceAtLeast(1f))
    val cardLeft = ((cardLoc[0] - rootLoc[0]) * scale).roundToInt()
    val cardTop = ((cardLoc[1] - rootLoc[1]) * scale).roundToInt()
    val artLeft = ((artLoc[0] - rootLoc[0]) * scale).roundToInt()
    val artTop = ((artLoc[1] - rootLoc[1]) * scale).roundToInt()
    val volLeft = ((volLoc[0] - rootLoc[0]) * scale).roundToInt()
    val volTop = ((volLoc[1] - rootLoc[1]) * scale).roundToInt()
    val cardRect = Rect(cardLeft, cardTop, cardLeft + (card.width * scale).roundToInt(), cardTop + (card.height * scale).roundToInt())
    val artRect = Rect(artLeft, artTop, artLeft + (art.width * scale).roundToInt(), artTop + (art.height * scale).roundToInt())
    val volRect = Rect(volLeft, volTop, volLeft + (volume.width * scale).roundToInt(), volTop + (volume.height * scale).roundToInt())
    val cardCqw = card.width * if (vertical) .062f else .0275f
    val artCqw = card.width * if (vertical) .046f else .020f
    val cardRadPx = if (vertical) cardCqw.coerceIn(22f * density, 34f * density)
        else cardCqw.coerceIn(18f * density, 40f * density)
    val artRadPx = if (vertical) artCqw.coerceIn(16f * density, 26f * density)
        else artCqw.coerceIn(12f * density, 30f * density)
    val cardRad = cardRadPx * scale
    val artRad = artRadPx * scale
    val volRad = volRect.height() / 2f
    updateGeometry(cardRect, cardRad, artRect, artRad, volRect, volRad, vertical)
}
