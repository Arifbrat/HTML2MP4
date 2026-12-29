package com.nova.html2mp4

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.opengl.GLES30
import android.opengl.GLUtils
import kotlin.math.max
import kotlin.math.min

/**
 * Offline GLES3 compositor. The background and artwork pass is the original
 * Liquid Glass WebGL2 fragment shader ported from the supplied index.html.
 */
class LiquidGlassShader {
    private var sceneProgram = 0
    private var overlayProgram = 0
    private var vao = 0
    private val textures = IntArray(3) // cover=0, background=1, overlay=2
    private val sceneLocations = HashMap<String, Int>()
    private var lastCover: Bitmap? = null
    private var lastBackground: Bitmap? = null
    private var lrcRenderer: LrcPerspectiveRenderer? = null
    private var initialized = false

    fun initialize(context: Context) {
        if (initialized) return
        val version = GLES30.glGetString(GLES30.GL_VERSION).orEmpty()
        check(version.contains("OpenGL ES 3")) { "Bu cihazda OpenGL ES 3.0 yoxdur. Native export üçün ES3 tələb olunur." }
        val fragment = context.assets.open("shaders/liquid_glass.frag").bufferedReader().use { it.readText() }
        sceneProgram = link(VERTEX_SHADER, fragment)
        lrcRenderer = LrcPerspectiveRenderer(context).apply { initialize() }
        overlayProgram = link(VERTEX_SHADER, OVERLAY_FRAGMENT_SHADER)
        val vaoIds = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoIds, 0)
        vao = vaoIds[0]
        check(vao != 0) { "OpenGL vertex array yaradıla bilmədi." }
        GLES30.glGenTextures(3, textures, 0)
        textures.forEachIndexed { index, texture ->
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_MIRRORED_REPEAT)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_MIRRORED_REPEAT)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, if (index == 2) GLES30.GL_LINEAR else GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        }
        val names = arrayOf(
            "uRes", "uTime", "uPointer", "uPointerActive", "uPlaying", "uBass",
            "uCoverTex", "uCoverSize", "uBgTex", "uBgSize", "uAccent", "uVertical", "uLrcMode",
            "uCardRect", "uCardRad", "uArtRect", "uArtRad", "uVolRect", "uRipple", "uScale",
            "uLrcArtRect", "uLrcArtRad", "uLrcMetaRect", "uLrcMetaRad", "uStageScale"
        )
        names.forEach { sceneLocations[it] = GLES30.glGetUniformLocation(sceneProgram, it) }
        GLES30.glUseProgram(sceneProgram)
        GLES30.glUniform1i(loc("uCoverTex"), 0)
        GLES30.glUniform1i(loc("uBgTex"), 1)
        initialized = true
    }

    fun drawFrame(
        width: Int,
        height: Int,
        timeSec: Double,
        background: Bitmap,
        cover: Bitmap,
        overlay: Bitmap,
        config: ExportConfig,
        features: EqFrame,
        playing: Boolean,
        hasLrc: Boolean = false,
        lrcLines: List<LyricLine> = emptyList(),
        clipStartSec: Double = 0.0,
        lyricsVisible: Boolean = true,
        stageScale: Float = 1f
    ) {
        check(initialized) { "LiquidGlassShader.initialize(context) çağırılmayıb." }
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glClearColor(0.02f, 0.03f, 0.06f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        if (lastCover !== cover) {
            uploadTexture(textures[0], cover, 1024, true)
            lastCover = cover
        }
        if (lastBackground !== background) {
            uploadTexture(textures[1], background, if (config.bgIsVideo) 384 else 768, true)
            lastBackground = background
        }

        GLES30.glUseProgram(sceneProgram)
        GLES30.glBindVertexArray(vao)
        bindSampler("uCoverTex", 0, textures[0])
        bindSampler("uBgTex", 1, textures[1])
        uniform2("uRes", width.toFloat(), height.toFloat())
        val coverRatio = min(1.0, 1024.0 / max(cover.width, cover.height))
        uniform2("uCoverSize", max(1, (cover.width * coverRatio).toInt()).toFloat(), max(1, (cover.height * coverRatio).toInt()).toFloat())
        val bgRatio = min(1.0, (if (config.bgIsVideo) 384.0 else 768.0) / max(background.width, background.height).toDouble())
        uniform2("uBgSize", max(1, (background.width * bgRatio).toInt()).toFloat(), max(1, (background.height * bgRatio).toInt()).toFloat())
        uniform1("uTime", timeSec.toFloat())
        val palette = if (config.themeMode == ThemeMode.ARCTIC) AccentPalette.ARCTIC else MediaParsers.extractAccent(cover) ?: AccentPalette.ARCTIC
        GLES30.glUniform3f(loc("uAccent"), palette.vec[0], palette.vec[1], palette.vec[2])
        uniform1("uVertical", if (config.formatMode == VideoFormatMode.PORTRAIT_916) 1f else 0f)
        uniform1("uLrcMode", if (hasLrc) 1f else 0f)
        uniform1("uPlaying", if (playing) 1f else 0f)
        uniform1("uBass", features.bassEnergy.coerceIn(0f, 1f))
        uniform1("uStageScale", stageScale.coerceIn(.4f, 1.1f))
        GLES30.glUniform2f(loc("uPointer"), width * 0.64f, height * 0.76f)
        uniform1("uPointerActive", 0f)

        val vertical = config.formatMode == VideoFormatMode.PORTRAIT_916
        val scale = if (vertical) width / 400f else height / 400f
        if (!hasLrc) {
            // Match OverlayRenderer's exact CSS cqw geometry.
            val cardW = if (vertical) min(width * 0.90f, 440f * scale) else min(width * 0.91f, height * 2.08f * 0.82f)
            val cardH = if (vertical) min(height * 0.94f, cardW * 1.87f) else cardW / 2.08f
            val cardLeft = (width - cardW) * 0.5f
            val cardTop = (height - cardH) * 0.5f - if (vertical) cardH * 0.04f else 0f
            val cardRadius = if (vertical) min(26f * scale, max(16f * scale, cardW * 0.046f))
                else min(30f * scale, max(12f * scale, cardW * 0.020f))
            GLES30.glUniform4f(
                loc("uCardRect"),
                width * 0.5f,
                height - (cardTop + cardH * 0.5f),
                cardW * 0.5f,
                cardH * 0.5f
            )
            uniform1("uCardRad", cardRadius)

            val artInset = cardW * if (vertical) 0.03f else 0.022f
            val artWidth = if (vertical) cardW - artInset * 2f else cardW * 0.60f - artInset * 2f
            val artHeight = if (vertical) artWidth / 0.90f else cardH - artInset * 2f
            val artLeft = cardLeft + artInset
            val artTop = cardTop + artInset
            GLES30.glUniform4f(
                loc("uArtRect"),
                artLeft + artWidth * 0.5f,
                height - (artTop + artHeight * 0.5f),
                artWidth * 0.5f,
                artHeight * 0.5f
            )
            val artRadius = if (vertical) min(26f * scale, max(16f * scale, cardW * 0.046f))
                else min(30f * scale, max(12f * scale, cardW * 0.020f))
            uniform1("uArtRad", artRadius)

            val infoLeft = if (vertical) cardLeft + cardW * 0.068f else artLeft + artWidth + cardW * 0.02f
            val infoWidth = if (vertical) cardW * 0.864f else (cardLeft + cardW - cardW * 0.054f) - infoLeft
            val volumeHeight = 16f * scale
            val volumeCenterYTop = cardTop + cardH - (cardW * 0.068f) - volumeHeight * 0.5f
            GLES30.glUniform4f(
                loc("uVolRect"),
                infoLeft + infoWidth * 0.5f,
                height - volumeCenterYTop,
                infoWidth * 0.5f,
                volumeHeight * 0.5f
            )
            uniform1("uScale", scale)

        } else {
            uniform1("uScale", scale)
            uniform1("uCardRad", 0f)
            uniform1("uArtRad", 0f)
            GLES30.glUniform4f(loc("uCardRect"), width * 0.5f, height * 0.5f, 1f, 1f)
            GLES30.glUniform4f(loc("uArtRect"), width * 0.5f, height * 0.5f, 1f, 1f)
            GLES30.glUniform4f(loc("uVolRect"), width * 0.5f, height * 0.5f, 1f, 1f)

            val tplWidth = if (vertical) min(width * 0.76f, 290f * scale) else {
                val cssWidth = width / scale
                min(310f, max(124f, cssWidth * 0.235f)) * scale
            }
            val gap = if (vertical) 12f * scale else max(8f, width / scale * 0.011f * scale)
            val metaHeight = 64f * scale
            val tplHeight = tplWidth + gap + metaHeight
            val artRadius = (if (vertical) 18f else 18f) * scale
            val metaRadius = (if (vertical) 15f else 15f) * scale
            val artX: Float
            val artTop: Float
            if (vertical) {
                val cssH = height / scale
                val lyricH = cssH.coerceAtLeast(1f).let { (it * 0.16f).coerceIn(84f, 140f) } * scale
                val stagePad = 36f * scale
                val stageContent = height - stagePad * 2f
                val stageGap = (cssH * 0.06f).coerceIn(28f, 48f) * scale
                val estimated = lyricH + stageGap + tplHeight
                artTop = stagePad + max(0f, (stageContent - estimated) * 0.5f) + lyricH + stageGap
                artX = width * 0.5f
            } else {
                artX = width * 0.945f - tplWidth * 0.5f
                artTop = (height - tplHeight) * 0.5f
            }
            val artCenterTop = artTop + tplWidth * 0.5f
            GLES30.glUniform4f(loc("uLrcArtRect"), artX, height - artCenterTop, tplWidth * 0.5f, tplWidth * 0.5f)
            uniform1("uLrcArtRad", artRadius)
            val metaTop = artTop + tplWidth + gap
            GLES30.glUniform4f(loc("uLrcMetaRect"), artX, height - (metaTop + metaHeight * 0.5f), tplWidth * 0.5f, metaHeight * 0.5f)
            uniform1("uLrcMetaRad", metaRadius)
        }
        val rippleAge = (timeSec % 2.1).toFloat()
        GLES30.glUniform4f(loc("uRipple"), width * 0.5f, height * 0.5f, rippleAge, if (playing && !hasLrc) 0.30f else 0f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        if (hasLrc && lrcLines.isNotEmpty()) {
            lrcRenderer?.drawFrame(
                width, height, timeSec, clipStartSec, lrcLines, config.formatMode,
                lyricsVisible, Color.rgb(palette.ar[0], palette.ar[1], palette.ar[2])
            )
        }

        uploadOverlay(textures[2], overlay)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(overlayProgram)
        GLES30.glBindVertexArray(vao)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[2])
        GLES30.glUniform1i(GLES30.glGetUniformLocation(overlayProgram, "uOverlay"), 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(0)
        check(GLES30.glGetError() == GLES30.GL_NO_ERROR) { "OpenGL frame render xətası." }
    }

    private fun uploadTexture(id: Int, source: Bitmap, maxEdge: Int, mipmap: Boolean) {
        val ratio = min(1.0, maxEdge.toDouble() / max(source.width, source.height))
        val w = max(1, (source.width * ratio).toInt())
        val h = max(1, (source.height * ratio).toInt())
        val scaled = if (w != source.width || h != source.height) Bitmap.createScaledBitmap(source, w, h, true) else source
        val matrix = Matrix().apply {
            setScale(1f, -1f)
            postTranslate(0f, h.toFloat())
        }
        val flipped = Bitmap.createBitmap(scaled, 0, 0, w, h, matrix, true)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, flipped, 0)
        if (mipmap) GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        if (flipped !== scaled) flipped.recycle()
        if (scaled !== source) scaled.recycle()
    }

    private fun uploadOverlay(id: Int, source: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, source, 0)
    }

    private fun bindSampler(name: String, unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(loc(name), unit)
    }

    private fun loc(name: String): Int = sceneLocations[name] ?: -1
    private fun uniform1(name: String, value: Float) = GLES30.glUniform1f(loc(name), value)
    private fun uniform2(name: String, x: Float, y: Float) = GLES30.glUniform2f(loc(name), x, y)

    private fun link(vertex: String, fragment: String): Int {
        val vs = compile(GLES30.GL_VERTEX_SHADER, vertex)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragment)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        val log = GLES30.glGetProgramInfoLog(program)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        check(status[0] == GLES30.GL_TRUE) { "OpenGL program link failed: $log" }
        return program
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        val log = GLES30.glGetShaderInfoLog(shader)
        check(status[0] == GLES30.GL_TRUE) { "OpenGL shader compile failed: $log" }
        return shader
    }

    fun release() {
        if (!initialized) return
        lrcRenderer?.release()
        lrcRenderer = null
        GLES30.glDeleteProgram(sceneProgram)
        GLES30.glDeleteProgram(overlayProgram)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        GLES30.glDeleteTextures(3, textures, 0)
        initialized = false
        sceneProgram = 0
        overlayProgram = 0
        vao = 0
    }

    companion object {
        private const val VERTEX_SHADER = """#version 300 es
            precision highp float;
            void main() {
                vec2 p[3] = vec2[3](vec2(-1.0,-1.0), vec2(3.0,-1.0), vec2(-1.0,3.0));
                gl_Position = vec4(p[gl_VertexID], 0.0, 1.0);
            }"""

        private const val OVERLAY_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            uniform sampler2D uOverlay;
            out vec4 outColor;
            void main() {
                vec2 uv = gl_FragCoord.xy / vec2(textureSize(uOverlay, 0));
                uv.y = 1.0 - uv.y;
                outColor = texture(uOverlay, uv);
            }"""
    }
}
