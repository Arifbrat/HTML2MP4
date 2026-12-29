package com.nova.html2mp4

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max

/**
 * OpenGL ES 3.0 compositor for the native export path.
 * The scene shader uses the player's 13-sample background blur, chromatic refraction,
 * six ambient motes, vignette, smoked rounded-glass panel, cover tile, and ripple.
 * Overlay bitmaps are already premultiplied by Android and are composited with ONE /
 * ONE_MINUS_SRC_ALPHA to avoid dark fringes.
 */
class LiquidGlassShader {
    private var sceneProgram = 0
    private var overlayProgram = 0
    private var vao = 0
    private val textures = IntArray(3)
    private val sceneLocations = HashMap<String, Int>()
    private var lastCover: Bitmap? = null
    private var lastBackground: Bitmap? = null
    private var initialized = false

    fun initialize() {
        if (initialized) return
        sceneProgram = link(VERTEX_SHADER, SCENE_FRAGMENT_SHADER)
        overlayProgram = link(VERTEX_SHADER, OVERLAY_FRAGMENT_SHADER)
        val vaoIds = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoIds, 0)
        vao = vaoIds[0]
        GLES30.glGenTextures(3, textures, 0)
        textures.forEachIndexed { index, texture ->
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_MIRRORED_REPEAT)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_MIRRORED_REPEAT)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, if (index == 2) GLES30.GL_LINEAR else GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        }
        val names = arrayOf(
            "uRes", "uTime", "uBgTex", "uCoverTex", "uBgSize", "uCoverSize",
            "uAccent", "uVertical", "uLrcMode", "uPlaying", "uBass", "uCardRect",
            "uCardRad", "uArtRect", "uArtRad", "uVolume", "uRipple"
        )
        names.forEach { sceneLocations[it] = GLES30.glGetUniformLocation(sceneProgram, it) }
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
        playing: Boolean
    ) {
        check(initialized) { "LiquidGlassShader.initialize() must be called first." }
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glClearColor(0.02f, 0.03f, 0.06f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        if (lastBackground !== background) {
            uploadTexture(textures[0], background, 768, true)
            lastBackground = background
        }
        if (lastCover !== cover) {
            uploadTexture(textures[1], cover, 1024, true)
            lastCover = cover
        }

        GLES30.glUseProgram(sceneProgram)
        GLES30.glBindVertexArray(vao)
        bindSampler(sceneProgram, "uBgTex", 0, textures[0])
        bindSampler(sceneProgram, "uCoverTex", 1, textures[1])
        uniform2("uRes", width.toFloat(), height.toFloat())
        uniform2("uBgSize", background.width.toFloat(), background.height.toFloat())
        uniform2("uCoverSize", cover.width.toFloat(), cover.height.toFloat())
        uniform1("uTime", timeSec.toFloat())
        val palette = if (config.themeMode == ThemeMode.ARCTIC) AccentPalette.ARCTIC else MediaParsers.extractAccent(cover) ?: AccentPalette.ARCTIC
        GLES30.glUniform3f(loc("uAccent"), palette.vec[0], palette.vec[1], palette.vec[2])
        uniform1("uVertical", if (config.formatMode == VideoFormatMode.PORTRAIT_916) 1f else 0f)
        uniform1("uLrcMode", 0f)
        uniform1("uPlaying", if (playing) 1f else 0f)
        uniform1("uBass", features.bassEnergy)
        val cardW = if (config.formatMode == VideoFormatMode.PORTRAIT_916) width * 0.80f else width * 0.86f
        val cardH = if (config.formatMode == VideoFormatMode.PORTRAIT_916) height * 0.52f else height * 0.72f
        GLES30.glUniform4f(loc("uCardRect"), width * 0.5f, height * 0.5f, cardW * 0.5f, cardH * 0.5f)
        uniform1("uCardRad", minOf(cardW, cardH) * 0.075f)
        val artSize = minOf(cardW * if (config.formatMode == VideoFormatMode.PORTRAIT_916) 0.84f else 0.40f, cardH * 0.72f)
        val artX = if (config.formatMode == VideoFormatMode.PORTRAIT_916) width * .5f else width * .31f
        val artY = if (config.formatMode == VideoFormatMode.PORTRAIT_916) height * .60f else height * .50f
        GLES30.glUniform4f(loc("uArtRect"), artX, artY, artSize * .5f, artSize * .5f)
        uniform1("uArtRad", artSize * .10f)
        uniform1("uVolume", config.volume)
        GLES30.glUniform4f(loc("uRipple"), width * .5f, height * .5f, (timeSec % 2.1).toFloat(), if (playing) 0.65f else 0f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        uploadTexture(textures[2], overlay, max(width, height), false)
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
    }

    private fun uploadTexture(id: Int, source: Bitmap, maxEdge: Int, mipmap: Boolean) {
        val ratio = minOf(1.0, maxEdge.toDouble() / max(source.width, source.height))
        val w = max(1, (source.width * ratio).toInt())
        val h = max(1, (source.height * ratio).toInt())
        val bitmap = if (w != source.width || h != source.height) Bitmap.createScaledBitmap(source, w, h, true) else source
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
        // Android Bitmap rows are top-first; the fragment shader flips Y once.
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        if (mipmap) GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        if (bitmap !== source) bitmap.recycle()
    }

    private fun bindSampler(program: Int, name: String, unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, name), unit)
    }

    private fun loc(name: String) = sceneLocations[name] ?: -1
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

        private const val SCENE_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            out vec4 outColor;
            uniform vec2 uRes;
            uniform vec2 uBgSize;
            uniform vec2 uCoverSize;
            uniform float uTime;
            uniform float uVertical;
            uniform float uLrcMode;
            uniform float uPlaying;
            uniform float uBass;
            uniform float uCardRad;
            uniform float uArtRad;
            uniform float uVolume;
            uniform vec3 uAccent;
            uniform vec4 uCardRect;
            uniform vec4 uArtRect;
            uniform vec4 uRipple;
            uniform sampler2D uBgTex;
            uniform sampler2D uCoverTex;

            float hash12(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }
            float sdRoundBox(vec2 p, vec2 b, float r) {
                vec2 q = abs(p) - b + r;
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
            }
            vec3 blur13(vec2 uv, float lod) {
                vec3 c = textureLod(uBgTex, uv, lod).rgb * 0.16;
                const vec2 taps[12] = vec2[12](
                    vec2(.440,.000), vec2(-.415,.376), vec2(.056,-.660),
                    vec2(.484,.576), vec2(-.818,-.146), vec2(.720,-.542),
                    vec2(-.220,.930), vec2(-.620,-.785), vec2(.996,.088),
                    vec2(-.910,.414), vec2(.258,.966), vec2(.360,-.933)
                );
                for (int i=0;i<12;i++) {
                    float w = i < 6 ? .09 : .05;
                    float s = i < 6 ? .62 : 1.0;
                    c += textureLod(uBgTex, uv + taps[i] * .016 * s, lod).rgb * w;
                }
                return c;
            }
            vec2 coverUv(vec2 uv, vec2 boxSize, vec2 texSize) {
                float ba = boxSize.x / max(boxSize.y, 1.0);
                float ta = texSize.x / max(texSize.y, 1.0);
                vec2 scale = ba > ta ? vec2(1.0, ta / ba) : vec2(ba / ta, 1.0);
                return (uv - .5) * scale / 1.08 + .5;
            }
            vec3 smoked(vec3 c) {
                float l = dot(c, vec3(.299,.587,.114));
                return mix(vec3(l), c, 1.32) * .72 + vec3(.035,.045,.06);
            }
            void main() {
                vec2 px = gl_FragCoord.xy;
                vec2 uv = px / max(uRes, vec2(1.0));
                uv.y = 1.0 - uv.y;
                vec2 drift = vec2(sin(uTime*.09), cos(uTime*.07)) * .011;
                vec2 bgUv = coverUv(uv + drift, uRes, uBgSize);
                vec3 col = blur13(bgUv, 3.35);
                for (int i=0;i<6;i++) {
                    float fi = float(i);
                    vec2 center = vec2(
                        sin(uTime*(.09+fi*.017)+fi*2.13)*.46*(uRes.x/max(uRes.y,1.0)),
                        fract(fi*.193+uTime*(.014+fi*.004))*1.26-.63
                    );
                    vec2 bp = (uv-.5)*vec2(uRes.x/max(uRes.y,1.0),1.0);
                    float rad = .036 + mod(fi*.021,.044);
                    float glow = exp(-pow(length(bp-center)/rad,2.0));
                    col += mix(uAccent,vec3(.95,.98,1.0),.35)*glow*(.035+.02*sin(uTime*.8+fi*1.7));
                }
                vec2 p = px-uCardRect.xy;
                float d = sdRoundBox(p,uCardRect.zw,uCardRad);
                float mask = 1.0-smoothstep(-1.0,1.0,d);
                float shadow = exp(-max(d,0.0)/max(uCardRad*1.8,1.0));
                col *= 1.0-shadow*.18;
                vec2 refractDir = normalize(vec2(p.x*.2,p.y*.3)+vec2(.01,.04));
                vec3 refracted = blur13(bgUv + refractDir*.012, 2.7);
                vec3 glass = smoked(refracted);
                float edge = exp(-abs(d)/2.0);
                glass += vec3(.88,.96,1.0)*edge*.28 + uAccent*edge*.14;
                float rippleAge = uRipple.z;
                float rippleDist = length(px-uRipple.xy);
                float ripple = exp(-pow((rippleDist-rippleAge*360.0)/34.0,2.0))*exp(-rippleAge*2.0)*uRipple.w;
                glass += uAccent*ripple*.32;
                col = mix(col,glass,mask*.94);
                vec2 artP=px-uArtRect.xy;
                float artD=sdRoundBox(artP,uArtRect.zw,uArtRad);
                float artMask=1.0-smoothstep(-1.0,1.0,artD);
                vec2 artUv=coverUv(uv,uArtRect.zw*2.0,uCoverSize);
                vec3 art=texture(uCoverTex,artUv).rgb;
                float artEdge=exp(-abs(artD)/2.5);
                art += vec3(.93,.98,1.0)*artEdge*.24;
                art += uAccent*uBass*.08*uPlaying;
                col=mix(col,art,artMask);
                float vignette=smoothstep(.34,1.30,length((uv-.5)/vec2(max(uRes.x/uRes.y*.72,.55),.92)));
                col*=mix(1.0,.34,vignette);
                float n1=hash12(px+fract(uTime)*17.0);
                float n2=hash12(px*1.37+fract(uTime)*31.0);
                col+=(n1-n2)*(2.2/255.0);
                outColor=vec4(clamp(col,0.0,1.0),1.0);
            }"""
    }
}
