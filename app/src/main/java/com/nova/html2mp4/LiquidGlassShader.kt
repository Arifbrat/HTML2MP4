package com.nova.html2mp4

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.opengl.GLES30
import android.opengl.GLUtils
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal fun overlayBlurDownsampleFactor(blurPixels: Float): Int =
    if (blurPixels >= 12f) 2 else 1

/**
 * Offline & preview GLES3 compositor matching the supplied HTML WebGL2 shader.
 * Shares PlayerLayout coordinates with OverlayRenderer and LrcPerspectiveRenderer,
 * binds coverTex directly for uBgTex when no custom background is set, and renders
 * the frosted #16 LRC glass islands via drawLrcIslands in liquid_glass.frag.
 */
class LiquidGlassShader {
    private var sceneProgram = 0
    private var overlayProgram = 0
    private var uOverlayLoc = -1
    private var uOverlayBlurLoc = -1
    private var uOverlayBlurDirectionLoc = -1
    private var uOverlayBlurScaleLoc = -1
    private var uOverlayOutputSizeLoc = -1
    private val blurTextures = IntArray(2)
    private val blurFramebuffers = IntArray(2)
    private var blurTargetWidth = 0
    private var blurTargetHeight = 0
    private var blurDownsampleFactor = 0
    private var blurSmallWidth = 0
    private var blurSmallHeight = 0
    private var vao = 0
    private val textures = IntArray(3) // cover=0, background=1, overlay=2
    private val sceneLocations = HashMap<String, Int>()
    private var lastCover: Bitmap? = null
    private var lastCoverGen = -1
    private var coverTexW = 1f
    private var coverTexH = 1f
    private var lastBackground: Bitmap? = null
    private var overlayTextureWidth = 0
    private var overlayTextureHeight = 0
    private var lastBgGen = -1
    private var lastBgMaxEdge = 0
    private var bgTexW = 1f
    private var bgTexH = 1f
    private var cachedAdaptivePalette: AccentPalette? = null
    private var lrcRenderer: LrcPerspectiveRenderer? = null
    private var initialized = false
    private var debugBuild = false
    private var lrcZoomInitialized = false
    private var lrcZoomLastPlaying = false
    private var lrcZoomFrom = 0f
    private var lrcZoomTarget = 0f
    private var lrcZoomValue = 0f
    private var lrcZoomStartClockSec = 0.0
    private var lastAnimationClockSec = -1.0

    fun initialize(context: Context) {
        if (initialized) return
        debugBuild = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        val version = GLES30.glGetString(GLES30.GL_VERSION).orEmpty()
        check(version.contains("OpenGL ES 3")) { "Bu cihazda OpenGL ES 3.0 yoxdur. Native export üçün ES3 tələb olunur." }
        val fragment = context.assets.open("shaders/liquid_glass.frag").bufferedReader().use { it.readText() }
        sceneProgram = link(VERTEX_SHADER, fragment)
        lrcRenderer = LrcPerspectiveRenderer(context).apply { initialize() }
        overlayProgram = link(VERTEX_SHADER, OVERLAY_FRAGMENT_SHADER)
        uOverlayLoc = GLES30.glGetUniformLocation(overlayProgram, "uOverlay")
        uOverlayBlurLoc = GLES30.glGetUniformLocation(overlayProgram, "uBlurPixels")
        uOverlayBlurDirectionLoc = GLES30.glGetUniformLocation(overlayProgram, "uBlurDirection")
        uOverlayBlurScaleLoc = GLES30.glGetUniformLocation(overlayProgram, "uBlurScale")
        uOverlayOutputSizeLoc = GLES30.glGetUniformLocation(overlayProgram, "uOutputSize")

        val vaoIds = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoIds, 0)
        vao = vaoIds[0]
        check(vao != 0) { "OpenGL vertex array yaradıla bilmədi." }
        GLES30.glGenTextures(3, textures, 0)
        textures.forEachIndexed { index, texture ->
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            val wrap = if (index == 2) GLES30.GL_CLAMP_TO_EDGE else GLES30.GL_MIRRORED_REPEAT
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, wrap)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, wrap)
            GLES30.glTexParameteri(
                GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_MIN_FILTER,
                if (index == 2) GLES30.GL_LINEAR else GLES30.GL_LINEAR_MIPMAP_LINEAR
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        }

        val names = arrayOf(
            "uRes", "uTime", "uPointer", "uPointerActive", "uPlaying", "uBass",
            "uCoverTex", "uCoverSize", "uBgTex", "uBgSize", "uAccent", "uVertical", "uLrcMode",
            "uCardRect", "uCardRad", "uArtRect", "uArtRad", "uVolRect", "uRipple", "uScale",
            "uCssScale", "uStageScale", "uStageCenter", "uStageOffsetY", "uCardAlpha", "uCardBlur",
            "uLrcArtRect", "uLrcArtRad", "uLrcInnerArtRect", "uLrcInnerArtRad",
            "uLrcMetaRect", "uLrcMetaRad", "uLrcZoom"
        )
        sceneLocations.clear()
        names.forEach { sceneLocations[it] = GLES30.glGetUniformLocation(sceneProgram, it) }
        GLES30.glUseProgram(sceneProgram)
        GLES30.glUniform1i(loc("uCoverTex"), 0)
        GLES30.glUniform1i(loc("uBgTex"), 0)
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
        stageScale: Float = 1f,
        stageOffsetYCss: Float = 0f,
        cardAlpha: Float = 1f,
        cardBlur: Float = 0f,
        playingSmooth: Float = if (playing) 1f else 0f,
        lyricRowCount: Int = 1,
        instantLrc: Boolean = false,
        backgroundTextureId: Int = 0,
        backgroundTextureWidth: Int = 0,
        backgroundTextureHeight: Int = 0,
        animationClockSec: Double = timeSec
    ) {
        check(initialized) { "LiquidGlassShader.initialize(context) çağırılmayıb." }
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glClearColor(0.02f, 0.03f, 0.06f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        val coverGen = cover.generationId
        if (lastCover !== cover || lastCoverGen != coverGen) {
            val dims = uploadTexture(textures[0], cover, 1024, true)
            coverTexW = dims.first
            coverTexH = dims.second
            lastCover = cover
            lastCoverGen = coverGen
            cachedAdaptivePalette = null
        }

        val useCustomBg = backgroundTextureId != 0 || background !== cover
        if (useCustomBg) {
            if (backgroundTextureId != 0) {
                bgTexW = backgroundTextureWidth.coerceAtLeast(1).toFloat()
                bgTexH = backgroundTextureHeight.coerceAtLeast(1).toFloat()
            } else {
                val bgMaxEdge = if (config.bgIsVideo) max(width, height).coerceIn(384, 2048) else 768
                val bgGen = background.generationId
                if (lastBackground !== background || lastBgGen != bgGen || lastBgMaxEdge != bgMaxEdge) {
                    val dims = uploadTexture(textures[1], background, bgMaxEdge, true)
                    bgTexW = dims.first
                    bgTexH = dims.second
                    lastBackground = background
                    lastBgGen = bgGen
                    lastBgMaxEdge = bgMaxEdge
                }
            }
        }

        val palette = if (config.themeMode == ThemeMode.ARCTIC) {
            AccentPalette.ARCTIC
        } else {
            cachedAdaptivePalette ?: (MediaParsers.extractAccent(cover) ?: AccentPalette.ARCTIC)
                .also { cachedAdaptivePalette = it }
        }

        val classic = if (!hasLrc) PlayerLayout.computeClassic(width, height, config.formatMode) else null
        val lrcLayout = if (hasLrc) PlayerLayout.computeLrc(width, height, config.formatMode, lyricRowCount) else null
        val cssScale = classic?.cssScale ?: lrcLayout!!.cssScale
        val stageCenterX = classic?.stageCenterX ?: lrcLayout!!.stageCenterX
        val stageCenterY = classic?.stageCenterY ?: lrcLayout!!.stageCenterY
        val animationClockReversed = lrcZoomInitialized && animationClockSec < lastAnimationClockSec
        val smoothPlay = if (animationClockReversed && !playing) 0f else playingSmooth.coerceIn(0f, 1f)
        if (!lrcZoomInitialized || animationClockReversed) {
            lrcZoomInitialized = true
            lrcZoomLastPlaying = playing
            val reversePlaying = animationClockReversed && playing
            lrcZoomFrom = if (reversePlaying) 1f else 0f
            lrcZoomTarget = if (playing) 1f else 0f
            lrcZoomValue = if (reversePlaying) 1f else 0f
            lrcZoomStartClockSec = animationClockSec
        } else if (playing != lrcZoomLastPlaying) {
            lrcZoomLastPlaying = playing
            lrcZoomFrom = lrcZoomValue
            lrcZoomTarget = if (playing) 1f else 0f
            lrcZoomStartClockSec = animationClockSec
        }
        val zoomProgress = ((animationClockSec - lrcZoomStartClockSec) / 1.1).coerceIn(0.0, 1.0)
        val zoomEase = ExactTimeline.cubicBezier(zoomProgress, 0.2, 0.75, 0.2, 1.0).toFloat()
        lrcZoomValue = lrcZoomFrom + (lrcZoomTarget - lrcZoomFrom) * zoomEase
        lastAnimationClockSec = animationClockSec
        val lrcZoomProgress = lrcZoomValue

        GLES30.glUseProgram(sceneProgram)
        GLES30.glBindVertexArray(vao)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[0])
        GLES30.glUniform1i(loc("uCoverTex"), 0)

        if (useCustomBg) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(
                GLES30.GL_TEXTURE_2D,
                if (backgroundTextureId != 0) backgroundTextureId else textures[1]
            )
            GLES30.glUniform1i(loc("uBgTex"), 1)
            uniform2("uBgSize", bgTexW, bgTexH)
        } else {
            GLES30.glUniform1i(loc("uBgTex"), 0)
            uniform2("uBgSize", coverTexW, coverTexH)
        }

        uniform2("uRes", width.toFloat(), height.toFloat())
        uniform2("uCoverSize", coverTexW, coverTexH)
        uniform1("uTime", timeSec.toFloat())
        GLES30.glUniform3f(loc("uAccent"), palette.vec[0], palette.vec[1], palette.vec[2])
        uniform1("uVertical", if (config.formatMode == VideoFormatMode.PORTRAIT_916) 1f else 0f)
        uniform1("uLrcMode", if (hasLrc) 1f else 0f)
        uniform1("uPlaying", smoothPlay)
        uniform1("uBass", features.bassEnergy.coerceIn(0f, 1f))
        GLES30.glUniform2f(loc("uPointer"), width * 0.64f, height * 0.76f)
        uniform1("uPointerActive", 0f)

        uniform1("uCssScale", cssScale)
        uniform1("uStageScale", stageScale.coerceIn(0.4f, 1.15f))
        uniform2("uStageCenter", stageCenterX, height - stageCenterY)
        uniform1("uStageOffsetY", -stageOffsetYCss * cssScale)
        uniform1("uCardAlpha", cardAlpha.coerceIn(0f, 1f))
        uniform1("uCardBlur", cardBlur.coerceIn(0f, 10f))

        if (classic != null) {
            uniformRectGl("uCardRect", classic.cardRect, height)
            uniform1("uCardRad", classic.cardRad)
            uniformRectGl("uArtRect", classic.artRect, height)
            uniform1("uArtRad", classic.artRad)
            uniformRectGl("uVolRect", classic.volRect, height)
            uniform1("uScale", classic.shaderScale)

            // HTML fires one water ripple centered on the play button only when I-04 is disabled.
            val rAge = (timeSec - ExactTimeline.FALLBACK_RIPPLE_START).toFloat()
            val fireRipple = !config.fxIntroEnabled && playing && rAge in 0f..2.2f
            GLES30.glUniform4f(
                loc("uRipple"),
                classic.playCenterX,
                height - classic.playCenterY,
                if (fireRipple) rAge else 0f,
                if (fireRipple) 0.95f else 0f
            )

            GLES30.glUniform4f(loc("uLrcArtRect"), width * 0.5f, height * 0.5f, 1f, 1f)
            uniform1("uLrcArtRad", 0f)
            GLES30.glUniform4f(loc("uLrcInnerArtRect"), width * 0.5f, height * 0.5f, 1f, 1f)
            uniform1("uLrcInnerArtRad", 0f)
            GLES30.glUniform4f(loc("uLrcMetaRect"), width * 0.5f, height * 0.5f, 1f, 1f)
            uniform1("uLrcMetaRad", 0f)
            uniform1("uLrcZoom", 1.01f)
        } else {
            val lrc = lrcLayout!!
            uniform1("uScale", cssScale)
            GLES30.glUniform4f(loc("uCardRect"), width * 0.5f, height * 0.5f, 1f, 1f)
            uniform1("uCardRad", 0f)
            GLES30.glUniform4f(loc("uArtRect"), width * 0.5f, height * 0.5f, 1f, 1f)
            uniform1("uArtRad", 0f)
            GLES30.glUniform4f(loc("uVolRect"), width * 0.5f, height * 0.5f, 1f, 1f)
            GLES30.glUniform4f(loc("uRipple"), width * 0.5f, height * 0.5f, 0f, 0f)

            uniformRectGl("uLrcArtRect", lrc.artRect, height)
            uniform1("uLrcArtRad", lrc.artRad)
            uniformRectGl("uLrcInnerArtRect", lrc.innerArtRect, height)
            uniform1("uLrcInnerArtRad", lrc.innerArtRad)
            uniformRectGl("uLrcMetaRect", lrc.metaRect, height)
            uniform1("uLrcMetaRad", lrc.metaRad)
            uniform1("uLrcZoom", 1.01f + lrcZoomProgress * 0.035f)
        }

        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        if (hasLrc && lrcLines.isNotEmpty()) {
            lrcRenderer?.drawFrame(
                width = width,
                height = height,
                sequenceTimeSec = timeSec,
                clipStartSec = clipStartSec,
                lines = lrcLines,
                formatMode = config.formatMode,
                visible = lyricsVisible,
                accent = Color.rgb(palette.ar[0], palette.ar[1], palette.ar[2]),
                lyricRowCount = lyricRowCount,
                stageScale = stageScale,
                stageOffsetYCss = stageOffsetYCss,
                cardAlpha = cardAlpha,
                instantMode = instantLrc,
                freezeTransitions = timeSec < (if (config.fxIntroEnabled) ExactTimeline.INTRO_DUR else ExactTimeline.FALLBACK_INTRO_DUR),
                cardBlurPx = cardBlur * cssScale,
                introDurationSec = if (config.fxIntroEnabled) ExactTimeline.INTRO_DUR else ExactTimeline.FALLBACK_INTRO_DUR
            )
        }

        uploadOverlay(textures[2], overlay)
        val blurPixels = (cardBlur * cssScale).coerceIn(0f, 48f)
        var compositeTexture = textures[2]
        if (blurPixels >= 0.05f) {
            val downsampleFactor = overlayBlurDownsampleFactor(blurPixels)
            ensureOverlayBlurTargets(overlayTextureWidth, overlayTextureHeight, downsampleFactor)
            GLES30.glDisable(GLES30.GL_BLEND)
            drawOverlayPass(
                textures[2], blurPixels, 1f, 0f, blurFramebuffers[0],
                blurSmallWidth, blurSmallHeight, 1f
            )
            drawOverlayPass(
                blurTextures[0], blurPixels, 0f, 1f, blurFramebuffers[1],
                blurSmallWidth, blurSmallHeight, 1f / downsampleFactor
            )
            compositeTexture = blurTextures[1]
        }
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        drawOverlayPass(compositeTexture, 0f, 0f, 0f, 0, width, height, 1f)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(0)
        if (debugBuild) check(GLES30.glGetError() == GLES30.GL_NO_ERROR) { "OpenGL frame render xətası." }
    }

    private fun ensureOverlayBlurTargets(width: Int, height: Int, downsampleFactor: Int) {
        if (width <= 0 || height <= 0) return
        if (blurTextures[0] == 0) GLES30.glGenTextures(2, blurTextures, 0)
        if (blurFramebuffers[0] == 0) GLES30.glGenFramebuffers(2, blurFramebuffers, 0)
        if (blurTargetWidth == width && blurTargetHeight == height &&
            blurDownsampleFactor == downsampleFactor
        ) return
        val targetWidth = max(1, (width + downsampleFactor - 1) / downsampleFactor)
        val targetHeight = max(1, (height + downsampleFactor - 1) / downsampleFactor)

        for (index in 0..1) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, blurTextures[index])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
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
                "Overlay Gaussian blur framebuffer yaradıla bilmədi."
            }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        blurTargetWidth = width
        blurTargetHeight = height
        blurDownsampleFactor = downsampleFactor
        blurSmallWidth = targetWidth
        blurSmallHeight = targetHeight
    }

    private fun drawOverlayPass(
        textureId: Int,
        blurPixels: Float,
        directionX: Float,
        directionY: Float,
        framebufferId: Int,
        outputWidth: Int,
        outputHeight: Int,
        blurScale: Float
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebufferId)
        GLES30.glViewport(0, 0, outputWidth, outputHeight)
        GLES30.glUseProgram(overlayProgram)
        GLES30.glBindVertexArray(vao)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glUniform1i(uOverlayLoc, 0)
        GLES30.glUniform1f(uOverlayBlurLoc, blurPixels)
        GLES30.glUniform1f(uOverlayBlurScaleLoc, blurScale)
        GLES30.glUniform2f(uOverlayBlurDirectionLoc, directionX, directionY)
        GLES30.glUniform2f(uOverlayOutputSizeLoc, outputWidth.toFloat(), outputHeight.toFloat())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun uploadTexture(id: Int, source: Bitmap, maxEdge: Int, mipmap: Boolean): Pair<Float, Float> {
        val ratio = min(1.0, maxEdge.toDouble() / max(source.width, source.height).coerceAtLeast(1))
        val w = max(1, (source.width * ratio).roundToInt())
        val h = max(1, (source.height * ratio).roundToInt())
        val scaled = if (w != source.width || h != source.height) {
            Bitmap.createScaledBitmap(source, w, h, true)
        } else source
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
        return Pair(w.toFloat(), h.toFloat())
    }

    private fun uploadOverlay(id: Int, source: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        if (overlayTextureWidth != source.width || overlayTextureHeight != source.height) {
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, source, 0)
            overlayTextureWidth = source.width
            overlayTextureHeight = source.height
        } else {
            GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, source)
        }
    }

    private fun uniformRectGl(name: String, rect: RectF, screenHeight: Int) {
        val location = loc(name)
        if (location >= 0) {
            GLES30.glUniform4f(
                location,
                rect.centerX(),
                screenHeight - rect.centerY(),
                rect.width() * 0.5f,
                rect.height() * 0.5f
            )
        }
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
        if (status[0] != GLES30.GL_TRUE) {
            GLES30.glDeleteShader(shader)
            throw IllegalStateException("OpenGL shader compile failed: $log")
        }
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
        if (blurFramebuffers.any { it != 0 }) GLES30.glDeleteFramebuffers(2, blurFramebuffers, 0)
        if (blurTextures.any { it != 0 }) GLES30.glDeleteTextures(2, blurTextures, 0)
        blurFramebuffers.fill(0)
        blurTextures.fill(0)
        blurTargetWidth = 0
        blurTargetHeight = 0
        blurDownsampleFactor = 0
        blurSmallWidth = 0
        blurSmallHeight = 0
        sceneLocations.clear()
        lastCover = null
        lastCoverGen = -1
        lastBackground = null
        overlayTextureWidth = 0
        overlayTextureHeight = 0
        lastBgGen = -1
        lastBgMaxEdge = 0
        cachedAdaptivePalette = null
        initialized = false
        lrcZoomInitialized = false
        lrcZoomLastPlaying = false
        lrcZoomValue = 0f
        lastAnimationClockSec = -1.0
        sceneProgram = 0
        overlayProgram = 0
        uOverlayLoc = -1
        uOverlayBlurLoc = -1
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
            uniform float uBlurPixels;
            uniform float uBlurScale;
            uniform vec2 uBlurDirection;
            uniform vec2 uOutputSize;
            out vec4 outColor;
            void main() {
                vec2 size = vec2(textureSize(uOverlay, 0));
                vec2 uv = gl_FragCoord.xy / max(uOutputSize, vec2(1.0));
                uv.y = 1.0 - uv.y;
                if (uBlurPixels < 0.05) {
                    outColor = texture(uOverlay, uv);
                    return;
                }
                // Broad blur is half-resolution; adjacent taps stay within 2.5 source pixels.
                float sigma = max(clamp(uBlurPixels, 0.0, 48.0) * 0.5 * uBlurScale, 0.5);
                float sampleStep = uBlurPixels >= 12.0 ? min(sigma * 0.5, 2.5) : sigma * 0.5;
                vec4 color = vec4(0.0);
                float totalWeight = 0.0;
                for (int i = -12; i <= 12; i++) {
                    if (uBlurPixels < 12.0 && abs(i) > 6) continue;
                    float offsetPx = float(i) * sampleStep;
                    float weight = exp(-0.5 * offsetPx * offsetPx / (sigma * sigma));
                    vec2 sampleUv = uv + uBlurDirection * offsetPx / size;
                    color += texture(uOverlay, sampleUv) * weight;
                    totalWeight += weight;
                }
                outColor = color / max(totalWeight, 1e-5);
            }"""
    }
}