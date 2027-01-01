package com.nova.html2mp4

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.opengl.GLES30
import android.opengl.GLUtils
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal fun lrcZoomProgressAt(timeSec: Double, availableMusicSec: Double): Float {
    val time = timeSec.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
    val musicEnd = availableMusicSec.takeIf { it.isFinite() }?.coerceAtLeast(0.0)
        ?: Double.POSITIVE_INFINITY
    fun ease(progress: Double): Float = ExactTimeline.cubicBezier(
        progress.coerceIn(0.0, 1.0), 0.2, 0.75, 0.2, 1.0
    ).toFloat()
    if (musicEnd <= 0.0) return 0f
    val zoomAtMusicEnd = ease(minOf(musicEnd / 1.1, 1.0))
    if (time < musicEnd) return if (time < 1.1) ease(time / 1.1) else 1f
    return zoomAtMusicEnd * (1f - ease((time - musicEnd) / 1.1))
}

internal fun overlayBlurDownsampleFactor(blurPixels: Float): Int =
    if (blurPixels >= 12f) 2 else 1

internal fun isUnifiedFallbackIntro(fxIntroEnabled: Boolean, timeSec: Double): Boolean =
    !fxIntroEnabled && timeSec.isFinite() &&
        timeSec >= 0.0 && timeSec < ExactTimeline.FALLBACK_INTRO_DUR

internal fun referenceBackdropDownsampleFactor(width: Int, height: Int): Int =
    if (min(width, height) >= 1080) 4 else 2

internal fun gaussianBlurSigmaInTargetPixels(
    blurCssPx: Float,
    cssScale: Float,
    downsampleFactor: Int
): Float = blurCssPx.coerceAtLeast(0f) * cssScale.coerceAtLeast(0f) /
    downsampleFactor.coerceAtLeast(1)

internal fun gaussianShadowSigmaInTargetPixels(
    shadowBlurCssPx: Float,
    cssScale: Float,
    downsampleFactor: Int
): Float = 0.5f * shadowBlurCssPx.coerceAtLeast(0f) * cssScale.coerceAtLeast(0f) /
    downsampleFactor.coerceAtLeast(1)

internal data class LrcFallbackIntroBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

internal fun lrcFallbackIntroBounds(
    artLeft: Float, artTop: Float, artRight: Float, artBottom: Float,
    metaLeft: Float, metaTop: Float, metaRight: Float, metaBottom: Float,
    lyricLeft: Float, lyricTop: Float, lyricRight: Float, lyricBottom: Float
): LrcFallbackIntroBounds = LrcFallbackIntroBounds(
    left = min(artLeft, metaLeft).coerceAtMost(lyricLeft),
    top = min(artTop, metaTop).coerceAtMost(lyricTop),
    right = max(artRight, metaRight).coerceAtLeast(lyricRight),
    bottom = max(artBottom, metaBottom).coerceAtLeast(lyricBottom)
)

internal fun backgroundTextureFlipY(isHardwareVideo: Boolean): Float =
    if (isHardwareVideo) 0f else 1f

internal fun gaussianBlurTapStep(sigmaTargetPx: Float): Float =
    min(1f, max(0.75f, 3f * sigmaTargetPx.coerceAtLeast(0f) / 144f))

/**
 * Offline & preview GLES3 compositor matching the supplied HTML WebGL2 shader.
 * Shares PlayerLayout coordinates with OverlayRenderer and LrcPerspectiveRenderer,
 * binds coverTex directly for uBgTex when no custom background is set, and renders
 * the frosted #16 LRC glass islands via drawLrcIslands in liquid_glass.frag.
 */
class LiquidGlassShader {
    private var sceneProgram = 0
    private var overlayProgram = 0
    private var controlBlurProgram = 0
    private var introCompositeProgram = 0
    private var uOverlayLoc = -1
    private var uOverlayBlurLoc = -1
    private var uOverlayBlurDirectionLoc = -1
    private var uOverlayBlurScaleLoc = -1
    private var uOverlaySigmaScaleLoc = -1
    private var uOverlayOutputSizeLoc = -1
    private var uOverlayFlipYLoc = -1
    private var uControlBlur12Loc = -1
    private var uControlBlur14Loc = -1
    private var uControlBlurSizeLoc = -1
    private var uControlEqRectLoc = -1
    private var uControlEqRadiusLoc = -1
    private var uControlSkipLeftLoc = -1
    private var uControlSkipRightLoc = -1
    private var uControlPrimaryLoc = -1
    private var uIntroSourceLoc = -1
    private var uIntroOutputSizeLoc = -1
    private var uIntroStageCenterLoc = -1
    private var uIntroStageScaleLoc = -1
    private var uIntroStageOffsetLoc = -1
    private var uIntroMaskRectLoc = -1
    private var uIntroMaskRadiusLoc = -1
    private var uIntroAlphaLoc = -1
    private val blurTextures = IntArray(2)
    private val blurFramebuffers = IntArray(2)
    private val backdropBlurTextures = IntArray(4)
    private val backdropBlurFramebuffers = IntArray(4)
    private var backdropTargetWidth = 0
    private var backdropTargetHeight = 0
    private var backdropDownsampleFactor = 0
    private var backdropSmallWidth = 0
    private var backdropSmallHeight = 0
    private val sceneTargetTexture = IntArray(1)
    private val sceneTargetFramebuffer = IntArray(1)
    private var sceneTargetWidth = 0
    private var sceneTargetHeight = 0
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

    fun initialize(context: Context) {
        if (initialized) return
        try {
            debugBuild = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
            val version = GLES30.glGetString(GLES30.GL_VERSION).orEmpty()
            check(version.contains("OpenGL ES 3")) { "Bu cihazda OpenGL ES 3.0 yoxdur. Native export üçün ES3 tələb olunur." }
            val fragment = context.assets.open("shaders/liquid_glass.frag").bufferedReader().use { it.readText() }
            sceneProgram = link(VERTEX_SHADER, fragment)
            lrcRenderer = LrcPerspectiveRenderer(context)
            lrcRenderer?.initialize()
            overlayProgram = link(VERTEX_SHADER, OVERLAY_FRAGMENT_SHADER)
            uOverlayLoc = GLES30.glGetUniformLocation(overlayProgram, "uOverlay")
            uOverlayBlurLoc = GLES30.glGetUniformLocation(overlayProgram, "uBlurPixels")
            uOverlayBlurDirectionLoc = GLES30.glGetUniformLocation(overlayProgram, "uBlurDirection")
            uOverlayBlurScaleLoc = GLES30.glGetUniformLocation(overlayProgram, "uBlurScale")
            uOverlaySigmaScaleLoc = GLES30.glGetUniformLocation(overlayProgram, "uSigmaScale")
            uOverlayOutputSizeLoc = GLES30.glGetUniformLocation(overlayProgram, "uOutputSize")
            uOverlayFlipYLoc = GLES30.glGetUniformLocation(overlayProgram, "uFlipY")
            controlBlurProgram = link(VERTEX_SHADER, CONTROL_BLUR_FRAGMENT_SHADER)
            uControlBlur12Loc = GLES30.glGetUniformLocation(controlBlurProgram, "uBlur12")
            uControlBlur14Loc = GLES30.glGetUniformLocation(controlBlurProgram, "uBlur14")
            uControlBlurSizeLoc = GLES30.glGetUniformLocation(controlBlurProgram, "uOutputSize")
            uControlEqRectLoc = GLES30.glGetUniformLocation(controlBlurProgram, "uEqRect")
            uControlEqRadiusLoc = GLES30.glGetUniformLocation(controlBlurProgram, "uEqRadius")
            uControlSkipLeftLoc = GLES30.glGetUniformLocation(controlBlurProgram, "uSkipLeft")
            uControlSkipRightLoc = GLES30.glGetUniformLocation(controlBlurProgram, "uSkipRight")
            uControlPrimaryLoc = GLES30.glGetUniformLocation(controlBlurProgram, "uPrimary")
            introCompositeProgram = link(VERTEX_SHADER, INTRO_COMPOSITE_FRAGMENT_SHADER)
            uIntroSourceLoc = GLES30.glGetUniformLocation(introCompositeProgram, "uSource")
            uIntroOutputSizeLoc = GLES30.glGetUniformLocation(introCompositeProgram, "uOutputSize")
            uIntroStageCenterLoc = GLES30.glGetUniformLocation(introCompositeProgram, "uStageCenter")
            uIntroStageScaleLoc = GLES30.glGetUniformLocation(introCompositeProgram, "uStageScale")
            uIntroStageOffsetLoc = GLES30.glGetUniformLocation(introCompositeProgram, "uStageOffsetY")
            uIntroMaskRectLoc = GLES30.glGetUniformLocation(introCompositeProgram, "uMaskRect")
            uIntroMaskRadiusLoc = GLES30.glGetUniformLocation(introCompositeProgram, "uMaskRadius")
            uIntroAlphaLoc = GLES30.glGetUniformLocation(introCompositeProgram, "uAlpha")
    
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
                "uCoverTex", "uFlipCoverY", "uCoverSize", "uBgTex", "uFlipBgY", "uBgSize", "uAccent", "uVertical", "uLrcMode",
                "uCardRect", "uCardRad", "uArtRect", "uArtRad", "uVolRect", "uRipple", "uScale",
                "uCssScale", "uStageScale", "uStageCenter", "uStageOffsetY", "uCardAlpha", "uCardBlur",
                "uLrcArtRect", "uLrcArtRad", "uLrcInnerArtRect", "uLrcInnerArtRad",
                "uLrcMetaRect", "uLrcMetaRad", "uLrcZoom",
                "uBackdropBlurTex", "uBackdropBlur12Tex", "uUseBackdropBlur", "uBackdropPass",
                "uLrcEqRect", "uLrcEqRadius", "uStageOnlyPass"
            )
            sceneLocations.clear()
            names.forEach { sceneLocations[it] = GLES30.glGetUniformLocation(sceneProgram, it) }
            GLES30.glUseProgram(sceneProgram)
            GLES30.glUniform1i(loc("uCoverTex"), 0)
            GLES30.glUniform1i(loc("uBgTex"), 0)
            GLES30.glUniform1i(loc("uBackdropBlurTex"), 2)
            GLES30.glUniform1i(loc("uBackdropBlur12Tex"), 3)
            uniform1("uUseBackdropBlur", 0f)
            uniform1("uBackdropPass", 0f)
            uniform1("uFlipCoverY", 1f)
            uniform1("uFlipBgY", 1f)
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
        availableMusicSec: Double = Double.POSITIVE_INFINITY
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
                val bgMaxEdge = 768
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
        val fallbackIntro = isUnifiedFallbackIntro(config.fxIntroEnabled, timeSec)
        val renderStageScale = if (fallbackIntro) 1f else stageScale.coerceIn(0.4f, 1.15f)
        val renderStageOffset = if (fallbackIntro) 0f else stageOffsetYCss
        val renderCardAlpha = if (fallbackIntro) 1f else cardAlpha.coerceIn(0f, 1f)
        val renderCardBlur = if (fallbackIntro) 0f else cardBlur.coerceIn(0f, 10f)
        val smoothPlay = playingSmooth.coerceIn(0f, 1f)
        val lrcZoomProgress = lrcZoomProgressAt(timeSec, availableMusicSec)

        GLES30.glUseProgram(sceneProgram)
        GLES30.glBindVertexArray(vao)
        bindSceneInputTextures(useCustomBg, backgroundTextureId)
        GLES30.glUniform1i(loc("uCoverTex"), 0)
        GLES30.glUniform1i(loc("uBgTex"), if (useCustomBg) 1 else 0)
        GLES30.glUniform1i(loc("uBackdropBlurTex"), 2)
        GLES30.glUniform1i(loc("uBackdropBlur12Tex"), 3)

        uniform2("uRes", width.toFloat(), height.toFloat())
        uniform2("uCoverSize", coverTexW, coverTexH)
        uniform2("uBgSize", bgTexW, bgTexH)
        uniform1("uFlipBgY", backgroundTextureFlipY(backgroundTextureId != 0))
        uniform1("uTime", timeSec.toFloat())
        GLES30.glUniform3f(loc("uAccent"), palette.vec[0], palette.vec[1], palette.vec[2])
        uniform1("uVertical", if (config.formatMode == VideoFormatMode.PORTRAIT_916) 1f else 0f)
        uniform1("uLrcMode", if (hasLrc) 1f else 0f)
        uniform1("uPlaying", smoothPlay)
        uniform1("uBass", features.bassEnergy.coerceIn(0f, 1f))
        GLES30.glUniform2f(loc("uPointer"), width * 0.64f, height * 0.76f)
        uniform1("uPointerActive", 0f)
        uniform1("uBackdropPass", 0f)
        uniform1("uUseBackdropBlur", 0f)
        uniform1("uStageOnlyPass", 0f)

        uniform1("uCssScale", cssScale)
        uniform1("uStageScale", renderStageScale)
        uniform2("uStageCenter", stageCenterX, height - stageCenterY)
        uniform1("uStageOffsetY", -renderStageOffset * cssScale)
        uniform1("uCardAlpha", renderCardAlpha)
        uniform1("uCardBlur", renderCardBlur)

        if (classic != null) {
            uniformRectGl("uCardRect", classic.cardRect, height)
            uniform1("uCardRad", classic.cardRad)
            uniformRectGl("uArtRect", classic.artRect, height)
            uniform1("uArtRad", classic.artRad)
            uniformRectGl("uVolRect", classic.volRect, height)
            uniform1("uScale", classic.shaderScale)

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

            val innerLeft = lrc.metaRect.left + lrc.metaPadX
            val innerRight = lrc.metaRect.right - lrc.metaPadX
            val eqLeft = innerRight - lrc.eqPillW
            val eqRect = RectF(
                eqLeft,
                lrc.metaRect.centerY() - lrc.eqPillH * 0.5f,
                eqLeft + lrc.eqPillW,
                lrc.metaRect.centerY() + lrc.eqPillH * 0.5f
            )
            val transformedEqRect = transformStageRect(
                eqRect, stageCenterX, stageCenterY, renderStageScale,
                renderStageOffset * cssScale
            )
            uniformRectGl("uLrcEqRect", transformedEqRect, height)
            uniform1("uLrcEqRadius", lrc.eqPillH * 0.5f * renderStageScale)
        }

        if (hasLrc) {
            renderLrcBackdropBlur(width, height, cssScale, useCustomBg, backgroundTextureId)
        }

        if (fallbackIntro) {
            drawUnifiedFallbackIntro(
                width = width,
                height = height,
                config = config,
                timeSec = timeSec,
                clipStartSec = clipStartSec,
                lyricsVisible = lyricsVisible,
                lyricRowCount = lyricRowCount,
                instantLrc = instantLrc,
                lrcLines = lrcLines,
                palette = palette,
                overlay = overlay,
                hasLrc = hasLrc,
                classic = classic,
                lrcLayout = lrcLayout,
                stageCenterX = stageCenterX,
                stageCenterY = stageCenterY,
                stageScale = stageScale,
                stageOffsetYCss = stageOffsetYCss,
                cardAlpha = cardAlpha,
                cardBlur = cardBlur,
                cssScale = cssScale,
                useCustomBg = useCustomBg,
                backgroundTextureId = backgroundTextureId
            )
            GLES30.glBindVertexArray(0)
            if (debugBuild) check(GLES30.glGetError() == GLES30.GL_NO_ERROR) { "OpenGL fallback intro frame xətası." }
            return
        }

        if (classic != null) {
            renderClassicSceneAndControlBlur(
                width = width,
                height = height,
                cssScale = cssScale,
                layout = classic,
                stageScale = renderStageScale,
                stageOffsetYCss = renderStageOffset
            )
        } else {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, width, height)
            GLES30.glUseProgram(sceneProgram)
            GLES30.glBindVertexArray(vao)
            bindSceneInputTextures(useCustomBg, backgroundTextureId)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropBlurTextures[3])
            GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropBlurTextures[2])
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            uniform2("uRes", width.toFloat(), height.toFloat())
            uniform1("uBackdropPass", 0f)
            uniform1("uUseBackdropBlur", 1f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        }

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
                stageScale = renderStageScale,
                stageOffsetYCss = renderStageOffset,
                cardAlpha = renderCardAlpha,
                instantMode = instantLrc,
                freezeTransitions = timeSec < (if (config.fxIntroEnabled) ExactTimeline.INTRO_DUR else ExactTimeline.FALLBACK_INTRO_DUR),
                cardBlurPx = renderCardBlur * cssScale,
                introDurationSec = if (config.fxIntroEnabled) ExactTimeline.INTRO_DUR else ExactTimeline.FALLBACK_INTRO_DUR
            )
        }

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        uploadOverlay(textures[2], overlay)
        val blurPixels = (renderCardBlur * cssScale).coerceIn(0f, 48f)
        var compositeTexture = textures[2]
        if (blurPixels >= 0.05f) {
            val downsampleFactor = overlayBlurDownsampleFactor(blurPixels)
            ensureOverlayBlurTargets(overlayTextureWidth, overlayTextureHeight, downsampleFactor)
            GLES30.glDisable(GLES30.GL_BLEND)
            drawOverlayPass(
                textures[2], blurPixels, 1f, 0f, blurFramebuffers[0],
                blurSmallWidth, blurSmallHeight, 1f, flipY = true)
            drawOverlayPass(
                blurTextures[0], blurPixels, 0f, 1f, blurFramebuffers[1],
                blurSmallWidth, blurSmallHeight, 1f / downsampleFactor, flipY = true)
            compositeTexture = blurTextures[1]
        }
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        drawOverlayPass(compositeTexture, 0f, 0f, 0f, 0, width, height, 1f, flipY = true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(0)
        if (debugBuild) check(GLES30.glGetError() == GLES30.GL_NO_ERROR) { "OpenGL frame render xətası." }
    }

    private fun transformStageRect(
        rect: RectF,
        centerX: Float,
        centerY: Float,
        scale: Float,
        offsetY: Float
    ): RectF = RectF(
        centerX + (rect.left - centerX) * scale,
        centerY + (rect.top - centerY) * scale + offsetY,
        centerX + (rect.right - centerX) * scale,
        centerY + (rect.bottom - centerY) * scale + offsetY
    )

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

    private fun ensureBackdropTargets(width: Int, height: Int, downsampleFactor: Int) {
        if (width <= 0 || height <= 0) return
        if (backdropBlurTextures[0] == 0) GLES30.glGenTextures(4, backdropBlurTextures, 0)
        if (backdropBlurFramebuffers[0] == 0) GLES30.glGenFramebuffers(4, backdropBlurFramebuffers, 0)
        if (backdropTargetWidth == width && backdropTargetHeight == height &&
            backdropDownsampleFactor == downsampleFactor
        ) return

        val targetWidth = max(1, (width + downsampleFactor - 1) / downsampleFactor)
        val targetHeight = max(1, (height + downsampleFactor - 1) / downsampleFactor)
        for (index in 0..3) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropBlurTextures[index])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, targetWidth, targetHeight, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, backdropBlurFramebuffers[index])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, backdropBlurTextures[index], 0
            )
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) {
                "Backdrop Gaussian blur FBO yaradılmadı."
            }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        backdropTargetWidth = width
        backdropTargetHeight = height
        backdropDownsampleFactor = downsampleFactor
        backdropSmallWidth = targetWidth
        backdropSmallHeight = targetHeight
    }

    private fun ensureSceneTarget(width: Int, height: Int) {
        if (sceneTargetTexture[0] == 0) GLES30.glGenTextures(1, sceneTargetTexture, 0)
        if (sceneTargetFramebuffer[0] == 0) GLES30.glGenFramebuffers(1, sceneTargetFramebuffer, 0)
        if (sceneTargetWidth == width && sceneTargetHeight == height) return
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneTargetTexture[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneTargetFramebuffer[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, sceneTargetTexture[0], 0
        )
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            "Offscreen scene framebuffer yaradılmadı."
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        sceneTargetWidth = width
        sceneTargetHeight = height
    }

    private fun bindSceneInputTextures(
        useCustomBg: Boolean,
        backgroundTextureId: Int
    ) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[0])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(
            GLES30.GL_TEXTURE_2D,
            if (useCustomBg && backgroundTextureId == 0) textures[1]
            else if (useCustomBg) backgroundTextureId
            else textures[0]
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun renderLrcBackdropBlur(
        width: Int,
        height: Int,
        cssScale: Float,
        useCustomBg: Boolean,
        backgroundTextureId: Int
    ) {
        val factor = referenceBackdropDownsampleFactor(width, height)
        ensureBackdropTargets(width, height, factor)
        ensureSceneTarget(width, height)
        val blurScale = 1f / factor

        // Ambient-only 28px blur feeds the two frosted LRC islands.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneTargetFramebuffer[0])
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(sceneProgram)
        GLES30.glBindVertexArray(vao)
        bindSceneInputTextures(useCustomBg, backgroundTextureId)
        uniform2("uRes", width.toFloat(), height.toFloat())
        uniform1("uBackdropPass", 1f)
        uniform1("uStageOnlyPass", 0f)
        uniform1("uUseBackdropBlur", 0f)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        drawOverlayPass(
            sceneTargetTexture[0], 0f, 0f, 0f,
            backdropBlurFramebuffers[0], backdropSmallWidth, backdropSmallHeight,
            1f, flipY = false
        )
        drawOverlayPass(
            backdropBlurTextures[0], 28f * cssScale, 1f, 0f,
            backdropBlurFramebuffers[1], backdropSmallWidth, backdropSmallHeight,
            blurScale, flipY = true
        )
        drawOverlayPass(
            backdropBlurTextures[1], 28f * cssScale, 0f, 1f,
            backdropBlurFramebuffers[3], backdropSmallWidth, backdropSmallHeight,
            blurScale, flipY = true
        )

        // Render the real LRC islands over the ambient layer with EQ disabled, then
        // blur that composite at 12px so the EQ pill samples the metadata island too.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneTargetFramebuffer[0])
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(sceneProgram)
        GLES30.glBindVertexArray(vao)
        bindSceneInputTextures(useCustomBg, backgroundTextureId)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropBlurTextures[3])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropBlurTextures[2])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        uniform2("uRes", width.toFloat(), height.toFloat())
        uniform1("uBackdropPass", 0f)
        uniform1("uStageOnlyPass", 0f)
        uniform1("uUseBackdropBlur", 0f)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        drawOverlayPass(
            sceneTargetTexture[0], 0f, 0f, 0f,
            backdropBlurFramebuffers[0], backdropSmallWidth, backdropSmallHeight,
            1f, flipY = false
        )
        drawOverlayPass(
            backdropBlurTextures[0], 12f * cssScale, 1f, 0f,
            backdropBlurFramebuffers[1], backdropSmallWidth, backdropSmallHeight,
            blurScale, flipY = true
        )
        drawOverlayPass(
            backdropBlurTextures[1], 12f * cssScale, 0f, 1f,
            backdropBlurFramebuffers[2], backdropSmallWidth, backdropSmallHeight,
            blurScale, flipY = true
        )

        // Unit 2: ambient 28px blur. Unit 3: composited 12px LRC EQ backdrop.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(sceneProgram)
        GLES30.glBindVertexArray(vao)
        bindSceneInputTextures(useCustomBg, backgroundTextureId)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropBlurTextures[3])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropBlurTextures[2])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        uniform2("uRes", width.toFloat(), height.toFloat())
        uniform1("uBackdropPass", 0f)
        uniform1("uStageOnlyPass", 0f)
        uniform1("uUseBackdropBlur", 1f)
    }

    private fun renderClassicSceneAndControlBlur(
        width: Int,
        height: Int,
        cssScale: Float,
        layout: PlayerLayout.ClassicLayout,
        stageScale: Float,
        stageOffsetYCss: Float
    ) {
        ensureSceneTarget(width, height)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneTargetFramebuffer[0])
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(sceneProgram)
        GLES30.glBindVertexArray(vao)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        val factor = referenceBackdropDownsampleFactor(width, height)
        ensureBackdropTargets(width, height, factor)
        drawOverlayPass(
            sceneTargetTexture[0], 0f, 0f, 0f,
            backdropBlurFramebuffers[0], backdropSmallWidth, backdropSmallHeight,
            1f, flipY = false
        )
        val blurScale = 1f / factor
        drawOverlayPass(
            backdropBlurTextures[0], 12f * cssScale, 1f, 0f,
            backdropBlurFramebuffers[1], backdropSmallWidth, backdropSmallHeight,
            blurScale,
            flipY = true
        )
        drawOverlayPass(
            backdropBlurTextures[1], 12f * cssScale, 0f, 1f,
            backdropBlurFramebuffers[2], backdropSmallWidth, backdropSmallHeight,
            blurScale,
            flipY = true
        )
        drawOverlayPass(
            backdropBlurTextures[0], 14f * cssScale, 1f, 0f,
            backdropBlurFramebuffers[1], backdropSmallWidth, backdropSmallHeight,
            blurScale,
            flipY = true
        )
        drawOverlayPass(
            backdropBlurTextures[1], 14f * cssScale, 0f, 1f,
            backdropBlurFramebuffers[3], backdropSmallWidth, backdropSmallHeight,
            blurScale,
            flipY = true
        )

        drawOverlayPass(
            sceneTargetTexture[0], 0f, 0f, 0f, 0,
            width, height, 1f, flipY = false
        )
        drawControlBlurMasks(width, height, cssScale, layout, stageScale, stageOffsetYCss)
        GLES30.glUseProgram(sceneProgram)
        GLES30.glBindVertexArray(vao)
    }

    private fun drawControlBlurMasks(
        width: Int,
        height: Int,
        cssScale: Float,
        layout: PlayerLayout.ClassicLayout,
        stageScale: Float,
        stageOffsetYCss: Float
    ) {
        fun point(x: Float, y: Float): Pair<Float, Float> {
            val sx = layout.stageCenterX + (x - layout.stageCenterX) * stageScale
            val sy = layout.stageCenterY + (y - layout.stageCenterY) * stageScale +
                stageOffsetYCss * cssScale
            return Pair(sx, height - sy)
        }
        fun circle(x: Float, y: Float, radius: Float): FloatArray {
            val (cx, cy) = point(x, y)
            return floatArrayOf(cx, cy, radius * stageScale)
        }
        val eqLeft = layout.infoRight - layout.eqPillW
        val eqTop = layout.contentTop + layout.titleRowH * 0.5f - layout.eqPillH * 0.5f
        val (eqCx, eqCy) = point(eqLeft + layout.eqPillW * 0.5f, eqTop + layout.eqPillH * 0.5f)
        val eqRect = floatArrayOf(
            eqCx, eqCy, layout.eqPillW * 0.5f * stageScale, layout.eqPillH * 0.5f * stageScale
        )
        val transportOffset = layout.primaryRadius + layout.transportGap + layout.skipRadius
        val skipLeft = circle(layout.playCenterX - transportOffset, layout.transportCenterY, layout.skipRadius)
        val skipRight = circle(layout.playCenterX + transportOffset, layout.transportCenterY, layout.skipRadius)
        val primary = circle(layout.playCenterX, layout.transportCenterY, layout.primaryRadius)

        GLES30.glUseProgram(controlBlurProgram)
        GLES30.glBindVertexArray(vao)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropBlurTextures[2])
        GLES30.glUniform1i(uControlBlur12Loc, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropBlurTextures[3])
        GLES30.glUniform1i(uControlBlur14Loc, 1)
        GLES30.glUniform2f(uControlBlurSizeLoc, width.toFloat(), height.toFloat())
        GLES30.glUniform4fv(uControlEqRectLoc, 1, eqRect, 0)
        GLES30.glUniform1f(uControlEqRadiusLoc, layout.eqPillH * 0.5f * stageScale)
        GLES30.glUniform3f(uControlSkipLeftLoc, skipLeft[0], skipLeft[1], skipLeft[2])
        GLES30.glUniform3f(uControlSkipRightLoc, skipRight[0], skipRight[1], skipRight[2])
        GLES30.glUniform3f(uControlPrimaryLoc, primary[0], primary[1], primary[2])
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFuncSeparate(
            GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA,
            GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA
        )
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun renderClassicControlBlurTargets(
        width: Int,
        height: Int,
        cssScale: Float,
        useCustomBg: Boolean,
        backgroundTextureId: Int
    ) {
        val factor = referenceBackdropDownsampleFactor(width, height)
        ensureBackdropTargets(width, height, factor)
        ensureSceneTarget(width, height)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneTargetFramebuffer[0])
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(sceneProgram)
        GLES30.glBindVertexArray(vao)
        bindSceneInputTextures(useCustomBg, backgroundTextureId)
        uniform2("uRes", width.toFloat(), height.toFloat())
        uniform1("uBackdropPass", 1f)
        uniform1("uStageOnlyPass", 0f)
        uniform1("uUseBackdropBlur", 0f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        drawOverlayPass(
            sceneTargetTexture[0], 0f, 0f, 0f,
            backdropBlurFramebuffers[0], backdropSmallWidth, backdropSmallHeight,
            1f, flipY = false
        )
        val blurScale = 1f / factor
        drawOverlayPass(
            backdropBlurTextures[0], 12f * cssScale, 1f, 0f,
            backdropBlurFramebuffers[1], backdropSmallWidth, backdropSmallHeight,
            blurScale, flipY = true
        )
        drawOverlayPass(
            backdropBlurTextures[1], 12f * cssScale, 0f, 1f,
            backdropBlurFramebuffers[2], backdropSmallWidth, backdropSmallHeight,
            blurScale, flipY = true
        )
        drawOverlayPass(
            backdropBlurTextures[0], 14f * cssScale, 1f, 0f,
            backdropBlurFramebuffers[1], backdropSmallWidth, backdropSmallHeight,
            blurScale, flipY = true
        )
        drawOverlayPass(
            backdropBlurTextures[1], 14f * cssScale, 0f, 1f,
            backdropBlurFramebuffers[3], backdropSmallWidth, backdropSmallHeight,
            blurScale, flipY = true
        )
    }

    private fun drawUnifiedFallbackIntro(
        width: Int,
        height: Int,
        config: ExportConfig,
        timeSec: Double,
        clipStartSec: Double,
        lyricsVisible: Boolean,
        lyricRowCount: Int,
        instantLrc: Boolean,
        lrcLines: List<LyricLine>,
        palette: AccentPalette,
        overlay: Bitmap,
        hasLrc: Boolean,
        classic: PlayerLayout.ClassicLayout?,
        lrcLayout: PlayerLayout.LrcLayout?,
        stageCenterX: Float,
        stageCenterY: Float,
        stageScale: Float,
        stageOffsetYCss: Float,
        cardAlpha: Float,
        cardBlur: Float,
        cssScale: Float,
        useCustomBg: Boolean,
        backgroundTextureId: Int
    ) {
        // Keep ambient fixed on framebuffer 0; render only the player stage into alpha FBO.
        if (classic != null) {
            renderClassicControlBlurTargets(width, height, cssScale, useCustomBg, backgroundTextureId)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(sceneProgram)
        GLES30.glBindVertexArray(vao)
        bindSceneInputTextures(useCustomBg, backgroundTextureId)
        uniform2("uRes", width.toFloat(), height.toFloat())
        uniform1("uBackdropPass", 1f)
        uniform1("uUseBackdropBlur", 0f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        ensureSceneTarget(width, height)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneTargetFramebuffer[0])
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(sceneProgram)
        GLES30.glBindVertexArray(vao)
        uniform2("uRes", width.toFloat(), height.toFloat())
        uniform1("uBackdropPass", 0f)
        uniform1("uStageScale", 1f)
        uniform1("uStageOffsetY", 0f)
        uniform1("uCardAlpha", 1f)
        uniform1("uCardBlur", 0f)
        uniform1("uUseBackdropBlur", if (hasLrc) 1f else 0f)
        uniform1("uStageOnlyPass", 1f)
        bindSceneInputTextures(useCustomBg, backgroundTextureId)
        if (hasLrc) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropBlurTextures[3])
            GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropBlurTextures[2])
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        uniform1("uStageOnlyPass", 0f)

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
                stageScale = 1f,
                stageOffsetYCss = 0f,
                cardAlpha = 1f,
                instantMode = instantLrc,
                freezeTransitions = timeSec < ExactTimeline.FALLBACK_INTRO_DUR,
                cardBlurPx = 0f,
                introDurationSec = ExactTimeline.FALLBACK_INTRO_DUR,
                destinationFramebuffer = sceneTargetFramebuffer[0]
            )
        }

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        uploadOverlay(textures[2], overlay)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        drawOverlayPass(
            textures[2], 0f, 0f, 0f, sceneTargetFramebuffer[0], width, height, 1f, flipY = true)
        GLES30.glDisable(GLES30.GL_BLEND)

        if (classic != null) {
            // Control blur is part of the stage texture so intro blur/alpha affects it too.
            drawControlBlurMasks(width, height, cssScale, classic, stageScale, stageOffsetYCss)
        }

        val blurPixels = (cardBlur * cssScale).coerceIn(0f, 48f)
        if (blurPixels >= 0.05f) {
            val factor = referenceBackdropDownsampleFactor(width, height)
            ensureBackdropTargets(width, height, factor)
            drawOverlayPass(
                sceneTargetTexture[0], 0f, 0f, 0f,
                backdropBlurFramebuffers[0], backdropSmallWidth, backdropSmallHeight,
                1f, flipY = false
            )
            val blurScale = 1f / factor
            drawOverlayPass(
                backdropBlurTextures[0], blurPixels, 1f, 0f,
                backdropBlurFramebuffers[1], backdropSmallWidth, backdropSmallHeight,
                blurScale,
            flipY = true
        )
            drawOverlayPass(
                backdropBlurTextures[1], blurPixels, 0f, 1f,
                backdropBlurFramebuffers[0], backdropSmallWidth, backdropSmallHeight,
                blurScale,
            flipY = true
        )
        }

        val sourceRect = if (classic != null) {
            RectF(classic.cardRect)
        } else {
            val layout = lrcLayout!!
            val lyricHalfHeight = layout.lyricLineHeight * max(1, lyricRowCount) * 0.5f
            val bounds = lrcFallbackIntroBounds(
                layout.artRect.left, layout.artRect.top, layout.artRect.right, layout.artRect.bottom,
                layout.metaRect.left, layout.metaRect.top, layout.metaRect.right, layout.metaRect.bottom,
                layout.lyricZoneLeft, layout.lyricCenterY - lyricHalfHeight,
                layout.lyricZoneLeft + layout.lyricZoneWidth, layout.lyricCenterY + lyricHalfHeight
            )
            RectF(bounds.left, bounds.top, bounds.right, bounds.bottom)
        }
        // Bound the intro matte by the actual shadow reach plus three filter sigmas.
        // The cap prevents the expanded rounded matte from folding back over the live backdrop.
        val shadowSigmaCss = if (classic != null) 60f else 35f
        val shadowOffsetCss = if (classic != null) 24f else 26f
        val shadowPadPx = (shadowOffsetCss + 4f * shadowSigmaCss) * cssScale
        val padPx = (max(shadowPadPx, blurPixels * 3f) + 2f * cssScale)
            .coerceAtMost(264f * cssScale)
        sourceRect.inset(-padPx, -padPx)
        val stageCenterGlY = height - stageCenterY
        val sourceCenterGlY = height - sourceRect.centerY()
        val offsetGlY = -stageOffsetYCss * cssScale
        val maskCenterX = stageCenterX + (sourceRect.centerX() - stageCenterX) * stageScale
        val maskCenterY = stageCenterGlY + (sourceCenterGlY - stageCenterGlY) * stageScale + offsetGlY
        val maskWidth = sourceRect.width() * 0.5f * stageScale
        val maskHeight = sourceRect.height() * 0.5f * stageScale
        val baseRadius = classic?.cardRad ?: lrcLayout!!.metaRad
        val maskRadius = (baseRadius + padPx) * stageScale

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(introCompositeProgram)
        GLES30.glBindVertexArray(vao)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        val introSourceTexture = if (blurPixels < 0.05f) {
            sceneTargetTexture[0]
        } else {
            backdropBlurTextures[0]
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, introSourceTexture)
        GLES30.glUniform1i(uIntroSourceLoc, 0)
        GLES30.glUniform2f(uIntroOutputSizeLoc, width.toFloat(), height.toFloat())
        GLES30.glUniform2f(uIntroStageCenterLoc, stageCenterX, stageCenterGlY)
        GLES30.glUniform1f(uIntroStageScaleLoc, stageScale.coerceIn(0.4f, 1.15f))
        GLES30.glUniform1f(uIntroStageOffsetLoc, offsetGlY)
        GLES30.glUniform4f(uIntroMaskRectLoc, maskCenterX, maskCenterY, maskWidth, maskHeight)
        GLES30.glUniform1f(uIntroMaskRadiusLoc, maskRadius)
        GLES30.glUniform1f(uIntroAlphaLoc, cardAlpha.coerceIn(0f, 1f))
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(sceneProgram)
        GLES30.glBindVertexArray(vao)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun drawOverlayPass(
        textureId: Int,
        blurPixels: Float,
        directionX: Float,
        directionY: Float,
        framebufferId: Int,
        outputWidth: Int,
        outputHeight: Int,
        blurScale: Float,
        flipY: Boolean,
        sigmaScale: Float = 1f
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
        GLES30.glUniform1f(uOverlaySigmaScaleLoc, sigmaScale)
        GLES30.glUniform2f(uOverlayBlurDirectionLoc, directionX, directionY)
        GLES30.glUniform2f(uOverlayOutputSizeLoc, outputWidth.toFloat(), outputHeight.toFloat())
        GLES30.glUniform1f(uOverlayFlipYLoc, if (flipY) 1f else 0f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun uploadTexture(id: Int, source: Bitmap, maxEdge: Int, mipmap: Boolean): Pair<Float, Float> {
        val ratio = min(1.0, maxEdge.toDouble() / max(source.width, source.height).coerceAtLeast(1))
        val w = max(1, (source.width * ratio).roundToInt())
        val h = max(1, (source.height * ratio).roundToInt())
        val argbSource = if (source.config != Bitmap.Config.ARGB_8888) {
            source.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw IllegalArgumentException("Bitmap ARGB_8888 çevrilə bilmədi.")
        } else source
        val scaled = if (w != argbSource.width || h != argbSource.height) {
            Bitmap.createScaledBitmap(argbSource, w, h, true)
        } else argbSource
        try {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, scaled, 0)
            if (mipmap) GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            return Pair(w.toFloat(), h.toFloat())
        } finally {
            if (scaled !== argbSource && !scaled.isRecycled) scaled.recycle()
            if (argbSource !== source && !argbSource.isRecycled) argbSource.recycle()
        }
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
        val shaders = IntArray(2)
        var linkedProgram = 0
        try {
            shaders[0] = compile(GLES30.GL_VERTEX_SHADER, vertex)
            shaders[1] = compile(GLES30.GL_FRAGMENT_SHADER, fragment)
            linkedProgram = GLES30.glCreateProgram()
            check(linkedProgram != 0) { "OpenGL program allocation failed." }
            GLES30.glAttachShader(linkedProgram, shaders[0])
            GLES30.glAttachShader(linkedProgram, shaders[1])
            GLES30.glLinkProgram(linkedProgram)
            val status = IntArray(1)
            GLES30.glGetProgramiv(linkedProgram, GLES30.GL_LINK_STATUS, status, 0)
            val log = GLES30.glGetProgramInfoLog(linkedProgram)
            check(status[0] == GLES30.GL_TRUE) { "OpenGL program link failed: $log" }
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
            throw IllegalStateException("OpenGL shader compile failed: $log")
        }
        return shader
    }

    fun release() {
        lrcRenderer?.let { renderer ->
            runCatching { renderer.release() }
        }
        lrcRenderer = null
        if (sceneProgram != 0) GLES30.glDeleteProgram(sceneProgram)
        if (overlayProgram != 0) GLES30.glDeleteProgram(overlayProgram)
        if (controlBlurProgram != 0) GLES30.glDeleteProgram(controlBlurProgram)
        if (introCompositeProgram != 0) GLES30.glDeleteProgram(introCompositeProgram)
        if (vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        if (textures.any { it != 0 }) GLES30.glDeleteTextures(textures.size, textures, 0)
        textures.fill(0)
        if (blurFramebuffers.any { it != 0 }) GLES30.glDeleteFramebuffers(2, blurFramebuffers, 0)
        if (blurTextures.any { it != 0 }) GLES30.glDeleteTextures(2, blurTextures, 0)
        if (backdropBlurFramebuffers.any { it != 0 }) {
            GLES30.glDeleteFramebuffers(4, backdropBlurFramebuffers, 0)
        }
        if (backdropBlurTextures.any { it != 0 }) {
            GLES30.glDeleteTextures(4, backdropBlurTextures, 0)
        }
        if (sceneTargetFramebuffer[0] != 0) {
            GLES30.glDeleteFramebuffers(1, sceneTargetFramebuffer, 0)
        }
        if (sceneTargetTexture[0] != 0) GLES30.glDeleteTextures(1, sceneTargetTexture, 0)
        blurFramebuffers.fill(0)
        blurTextures.fill(0)
        backdropBlurFramebuffers.fill(0)
        backdropBlurTextures.fill(0)
        sceneTargetFramebuffer[0] = 0
        sceneTargetTexture[0] = 0
        blurTargetWidth = 0
        blurTargetHeight = 0
        blurDownsampleFactor = 0
        blurSmallWidth = 0
        blurSmallHeight = 0
        backdropTargetWidth = 0
        backdropTargetHeight = 0
        backdropDownsampleFactor = 0
        backdropSmallWidth = 0
        backdropSmallHeight = 0
        sceneTargetWidth = 0
        sceneTargetHeight = 0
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
        sceneProgram = 0
        overlayProgram = 0
        controlBlurProgram = 0
        introCompositeProgram = 0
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

        private const val CONTROL_BLUR_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            uniform sampler2D uBlur12;
            uniform sampler2D uBlur14;
            uniform vec2 uOutputSize;
            uniform vec4 uEqRect;
            uniform float uEqRadius;
            uniform vec3 uSkipLeft;
            uniform vec3 uSkipRight;
            uniform vec3 uPrimary;
            out vec4 outColor;
            float roundedBox(vec2 p, vec2 b, float r) {
                vec2 q = abs(p) - b + vec2(r);
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            }
            float circleMask(vec2 p, vec3 circle) {
                return 1.0 - smoothstep(-0.9, 0.9, length(p - circle.xy) - circle.z);
            }
            void main() {
                vec2 px = gl_FragCoord.xy;
                vec2 uv = px / max(uOutputSize, vec2(1.0));
                float eqD = roundedBox(px - uEqRect.xy, uEqRect.zw, uEqRadius);
                float eq = 1.0 - smoothstep(-0.9, 0.9, eqD);
                float skip = max(circleMask(px, uSkipLeft), circleMask(px, uSkipRight));
                float primary = circleMask(px, uPrimary);
                vec3 blur12 = texture(uBlur12, uv).rgb;
                vec3 blur14 = texture(uBlur14, uv).rgb;
                vec3 color = mix(blur12, blur14, primary);
                float alpha = max(max(eq, skip), primary);
                outColor = vec4(color, alpha);
            }"""
        private const val INTRO_COMPOSITE_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            uniform sampler2D uSource;
            uniform vec2 uOutputSize;
            uniform vec2 uStageCenter;
            uniform float uStageScale;
            uniform float uStageOffsetY;
            uniform vec4 uMaskRect;
            uniform float uMaskRadius;
            uniform float uAlpha;
            out vec4 outColor;
            float roundedBox(vec2 p, vec2 b, float r) {
                vec2 q = abs(p) - b + vec2(r);
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            }
            void main() {
                vec2 px = gl_FragCoord.xy;
                float scale = max(uStageScale, 0.01);
                vec2 sourcePx = uStageCenter +
                    (px - uStageCenter - vec2(0.0, uStageOffsetY)) / scale;
                vec2 uv = sourcePx / max(uOutputSize, vec2(1.0));
                float distanceToMask = roundedBox(
                    px - uMaskRect.xy, uMaskRect.zw, uMaskRadius
                );
                float mask = 1.0 - smoothstep(-1.0, 1.0, distanceToMask);
                vec4 layer = texture(uSource, uv);
                float alpha = mask * clamp(uAlpha, 0.0, 1.0) * layer.a;
                outColor = vec4(layer.rgb * mask * clamp(uAlpha, 0.0, 1.0), alpha);
            }"""
        private const val OVERLAY_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            uniform sampler2D uOverlay;
            uniform float uBlurPixels;
            uniform float uBlurScale;
            uniform float uSigmaScale;
            uniform vec2 uBlurDirection;
            uniform vec2 uOutputSize;
            uniform float uFlipY;
            out vec4 outColor;
            void main() {
                vec2 size = vec2(textureSize(uOverlay, 0));
                vec2 uv = gl_FragCoord.xy / max(uOutputSize, vec2(1.0));
                if (uFlipY > 0.5) uv.y = 1.0 - uv.y;
                if (uBlurPixels < 0.05) {
                    outColor = texture(uOverlay, uv);
                    return;
                }
                // CSS filter blur: sigma = R. Set uSigmaScale=0.5 for shadow blur.
                float sigma = max(clamp(uBlurPixels, 0.0, 96.0) *
                    uBlurScale * uSigmaScale, 0.5);
                float sampleStep = min(1.0, max(0.75, (3.0 * sigma) / 144.0));
                float radius = min(144.0, ceil(3.0 * sigma / sampleStep));
                vec4 sumColor = texture(uOverlay, uv);
                float sumWeight = 1.0;
                // Bilinear paired taps cover the 3-sigma kernel at <=1 target px.
                for (int i = 1; i <= 144; i += 2) {
                    float firstIndex = float(i);
                    if (firstIndex > radius) break;
                    float secondIndex = min(firstIndex + 1.0, radius);
                    float firstDistance = firstIndex * sampleStep;
                    float secondDistance = secondIndex * sampleStep;
                    float firstWeight = exp(-0.5 * firstDistance * firstDistance /
                        max(sigma * sigma, 1e-5));
                    float secondWeight = secondIndex > firstIndex
                        ? exp(-0.5 * secondDistance * secondDistance /
                            max(sigma * sigma, 1e-5))
                        : 0.0;
                    float pairWeight = firstWeight + secondWeight;
                    float pairedDistance = (firstDistance * firstWeight +
                        secondDistance * secondWeight) / max(pairWeight, 1e-5);
                    vec2 offset = uBlurDirection * pairedDistance / size;
                    sumColor += (texture(uOverlay, uv + offset) +
                        texture(uOverlay, uv - offset)) * pairWeight;
                    sumWeight += 2.0 * pairWeight;
                }
                outColor = sumColor / max(sumWeight, 1e-5);
            }"""
    }
}