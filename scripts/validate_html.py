#!/usr/bin/env python3
"""Static validation for the native offline renderer and isolated TikTok LIVE module."""
from __future__ import annotations

from pathlib import Path
import hashlib
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app" / "src" / "main"
JAVA = MAIN / "java" / "com" / "nova" / "html2mp4"
ASSETS = MAIN / "assets"
MANIFEST = MAIN / "AndroidManifest.xml"
REFERENCE_SHA256 = "c4b5319cd07307046e9c839bb8679a48e5e18e10ce9564a1412a04b1702b911c"

LIVE_FEATURE_FILES = {
    "TikTokLoginActivity.kt",
    "TikTokLiveApi.kt",
    "TikTokSessionStore.kt",
    "LiveStudioActivity.kt",
    "LiveStreamService.kt",
}
LIVE_FILE_ALLOWED_APIS = {
    "TikTokLoginActivity.kt": {"WebView"},
    "LiveStudioActivity.kt": set(),
    "LiveStreamService.kt": set(),
}

REQUIRED_FILES = (
    "MainActivity.kt",
    "ExportConfig.kt",
    "MediaParsers.kt",
    "ExactTimeline.kt",
    "AudioTrackProcessor.kt",
    "PcmDecoderStream.kt",
    "MotionMath.kt",
    "BgVideoFrameReader.kt",
    "LiquidGlassShader.kt",
    "LrcPerspectiveRenderer.kt",
    "FxOverlayRenderer.kt",
    "InterFonts.kt",
    "OverlayRenderer.kt",
    "OfflineExportEngine.kt",
    "ExportService.kt",
    "HdrToneMapping.kt",
    "PreviewAudioFeatureLoader.kt",
    "TimeFormat.kt",
)
FORBIDDEN = (
    "MediaProjection",
    "VirtualDisplay",
    "AudioPlaybackCapture",
    "RECORD_AUDIO",
    "FOREGROUND_SERVICE_MEDIA_PROJECTION",
    "WebView",
    "androidx.webkit",
)
REQUIRED_MARKERS = {
    "ExportConfig.kt": (
        "audioUri: Uri?",
        "clipStartSec: Double",
        "clipDurationSec: Double",
        "PORTRAIT_916",
        "FHD_1080",
        "outroHandle: String",
    ),
    "ExactTimeline.kt": (
        "const val FPS = 60",
        "INTRO_DUR = 2.15",
        "FALLBACK_INTRO_DUR = 0.85",
        "INTRO_DISSOLVE_DUR = 0.26",
        "OUTRO_DUR = 3.75",
        "AUDIO_FADE_OUT = 3.0",
        "frameIndex * 1_000_000_000L / FPS",
        "totalFrames.toLong()",
    ),
    "MediaParsers.kt": (
        "MAX_LRC_LINES",
        "MAX_LRC_ENTRIES",
        "MAX_LRC_LINE_CHARS",
        "MAX_LRC_TIMESTAMPS_PER_LINE",
    ),
    "AudioTrackProcessor.kt": (
        "PcmDecoderStream(",
        "decoded.resample(",
        "MediaExtractor",
        "MediaCodec",
        "AUDIO_SAMPLE_RATE",
        "drainFrames()",
        "nextOutputSampleFrame",
    ),
    "PcmDecoderStream.kt": (
        "ENCODING_PCM_FLOAT",
        "samplesForChannel",
        "advanceCursorUs",
        "foldDownStereo",
        "resample(",
    ),
    "PreviewAudioFeatureLoader.kt": (
        "PcmDecoderStream(",
        "decoded.resample(",
        "resolveSelectedMediaFile",
        "MAX_PREVIEW_CLIP_START_SEC",
    ),
    "ExportService.kt": (
        "run.cancelled.set(true)",
        "run.future?.cancel(true)",
        "run.executor.shutdownNow()",
        "sendTerminalStatus(",
        "activeRun = null",
        "isExporting = false",
        "STOP_FOREGROUND_DETACH",
        "finishRun(run)",
    ),
    "BgVideoFrameReader.kt": (
        "SurfaceTexture",
        "samplerExternalOES",
        "GL_FRAMEBUFFER",
        "MediaMetadataRetriever",
        "getTransformMatrix",
        "var working: Bitmap? = null",
        "GLES30.glDeleteProgram(programId)",
        "GLES30.glDeleteShader(vertexShader)",
        "GLES30.glDeleteShader(fragmentShader)",
    ),
    "LiquidGlassShader.kt": (
        "GL_ONE",
        "GL_ONE_MINUS_SRC_ALPHA",
        "finally {",
        "if (scaled !== argbSource && !scaled.isRecycled) scaled.recycle()",
        "if (argbSource !== source && !argbSource.isRecycled) argbSource.recycle()",
        "LrcPerspectiveRenderer",
        "liquid_glass.frag",
    ),
    "LrcPerspectiveRenderer.kt": (
        "rotateX",
        "Z=-260px",
        "-260.0 * scale",
        "perspective",
        "drawFrame",
        "Math.multiplyExact",
        "cache.maxBytes",
        "texture[0] != 0",
        "cache.get(key) === item",
        "shadowBitmap?.let { if (!it.isRecycled) it.recycle() }",
    ),
    "FxOverlayRenderer.kt": (
        "drawIntro",
        "drawOutro",
        "drawRings",
        "drawSparks",
        "drawCursor",
        "drawCaustic",
    ),
    "OfflineExportEngine.kt": (
        "eglPresentationTimeANDROID",
        "IS_PENDING",
        "validateFrameTimestamps",
        'DIRECTORY_MOVIES + "/HTML2MP4"',
        "MediaCodecInfo",
    ),
    "MainActivity.kt": (
        "Əsas ekran",
        "Fayllar",
        "Musiqi seç",
        "LRC söz faylı",
        "MP4 İxrac et",
        "installRepeatStep",
        "updateLiveSummary",
    ),
}

def fail(message: str) -> None:
    print("ERROR: " + message, file=sys.stderr)
    raise SystemExit(1)

def main() -> int:
    if not MANIFEST.is_file():
        fail("AndroidManifest.xml tapılmadı.")

    for name in REQUIRED_FILES:
        path = JAVA / name
        if not path.is_file():
            fail("Tələb olunan Kotlin faylı yoxdur: " + str(path))

    if (JAVA / "RecordingService.kt").exists():
        fail("Köhnə RecordingService.kt silinməyib.")
    if (ASSETS / "index.html").exists():
        fail("Köhnə WebView HTML faylı hələ app/assets daxilindədir.")

    for required_asset in (
        ASSETS / "shaders" / "liquid_glass.frag",
        ASSETS / "fonts" / "Inter[opsz,wght].ttf",
        ASSETS / "fonts" / "OFL.txt",
    ):
        if not required_asset.is_file() or required_asset.stat().st_size < 100:
            fail("Tələb olunan resource yoxdur və ya boşdur: " + str(required_asset.relative_to(ROOT)))

    source_files = list(JAVA.glob("*.kt"))
    for path in source_files:
        source = path.read_text(encoding="utf-8")
        allowed = LIVE_FILE_ALLOWED_APIS.get(path.name, set())
        found = [token for token in FORBIDDEN if token in source and token not in allowed]
        if found:
            fail(path.relative_to(ROOT).as_posix() + " daxilində qadağan edilmiş köhnə API: " + ", ".join(found))
        if path.name in LIVE_FEATURE_FILES and not source.strip():
            fail(path.relative_to(ROOT).as_posix() + " live modulunda boş mənbə faylıdır.")
        if re.search(r"\b(TODO|FIXME|NotImplementedError)\b", source):
            fail(path.relative_to(ROOT).as_posix() + " daxilində tamamlanmamış TODO/FIXME stub var.")

    manifest = MANIFEST.read_text(encoding="utf-8")
    if "FOREGROUND_SERVICE_MEDIA_PROCESSING" not in manifest:
        fail("API 35 mediaProcessing foreground service icazəsi yoxdur.")
    if "FOREGROUND_SERVICE_DATA_SYNC" not in manifest:
        fail("API 29–34 DataSync foreground service fallback icazəsi yoxdur.")
    if 'android:name=".ExportService"' not in manifest:
        fail("ExportService manifest-də qeyd edilməyib.")
    if "android.permission.INTERNET" not in manifest:
        fail("TikTok LIVE modulu üçün INTERNET icazəsi yoxdur.")
    if "android.permission.RECORD_AUDIO" in manifest:
        fail("NOVA LIVE mikrofon icazəsi istəməməlidir.")
    if "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" in manifest or "mediaProjection" in manifest:
        fail("NOVA LIVE ekran capture foreground service istifadə etməməlidir.")
    if "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" not in manifest:
        fail("NOVA LIVE mediaPlayback foreground service icazəsi yoxdur.")
    if 'android:foregroundServiceType="mediaPlayback"' not in manifest:
        fail("LiveStreamService mediaPlayback foreground service kimi qeyd edilməyib.")
    if 'android:name=".LiveStreamService"' not in manifest:
        fail("LiveStreamService manifest-də qeyd edilməyib.")
    if 'android:name=".TikTokLoginActivity"' not in manifest:
        fail("TikTokLoginActivity manifest-də qeyd edilməyib.")
    if 'android:allowBackup="false"' not in manifest:
        fail("<application> android:allowBackup=false olmalıdır.")
    service_tag = re.search(
        r'<service\b(?=[^>]*android:name="\.ExportService")(?=[^>]*android:exported="false")[^>]*>',
        manifest,
        re.S
    )
    if service_tag is None:
        fail("ExportService android:exported=false olmalıdır.")

    for name, markers in REQUIRED_MARKERS.items():
        source = (JAVA / name).read_text(encoding="utf-8")
        missing = [marker for marker in markers if marker not in source]
        if missing:
            fail(name + " daxilində tələblər çatışmır: " + ", ".join(missing))

    reference_path = ROOT / "Referans.html"
    reference_bytes = reference_path.read_bytes()
    reference_sha256 = hashlib.sha256(reference_bytes).hexdigest()
    if reference_sha256 != REFERENCE_SHA256:
        fail(
            "Referans.html dəyişib: gözlənilən SHA-256 " + REFERENCE_SHA256 +
            ", faktiki " + reference_sha256
        )
    reference = reference_bytes.decode("utf-8")
    timeline = (JAVA / "ExactTimeline.kt").read_text(encoding="utf-8")
    timing_constants = (
        "INTRO_DUR", "FALLBACK_INTRO_DUR", "OUTRO_DUR", "OUTRO_CLOSE_DUR",
        "AUDIO_FADE_OUT", "INTRO_GATHER_T", "INTRO_OPEN_T"
    )
    for name in timing_constants:
        number = r"(-?(?:\d+(?:\.\d*)?|\.\d+))"
        html_match = re.search(r"\bconst\s+" + re.escape(name) + r"\s*=\s*" + number, reference)
        kotlin_match = re.search(r"\bconst\s+val\s+" + re.escape(name) + r"\s*=\s*" + number, timeline)
        if html_match is None or kotlin_match is None:
            fail(name + " sabiti Referans.html və ya ExactTimeline.kt daxilində tapılmadı.")
        if abs(float(html_match.group(1)) - float(kotlin_match.group(1))) > 1e-9:
            fail(name + " sabiti Referans.html ilə ExactTimeline.kt arasında fərqlənir.")

    media_parsers = (JAVA / "MediaParsers.kt").read_text(encoding="utf-8")
    vignette_stops_match = re.search(
        r"\binternal\s+fun\s+defaultCoverVignetteStopPositions\s*\(\s*\)\s*:\s*FloatArray"
        r"\s*=\s*floatArrayOf\s*\(\s*0f\s*,\s*1f\s*\)",
        media_parsers
    )
    if vignette_stops_match is None:
        fail("defaultCoverVignetteStopPositions() must return floatArrayOf(0f, 1f).")

    def integer_product_constant(source: str, name: str) -> int:
        expression = r"([0-9]+[lL]?(?:\s*\*\s*[0-9]+[lL]?)*)"
        match = re.search(
            r"\bconst\s+(?:val\s+)?" + re.escape(name) + r"\s*=\s*" + expression,
            source
        )
        if match is None:
            fail(name + " byte-limit sabiti Referans.html/Kotlin mənbəyində tapılmadı.")
        factors = [int(part.strip().rstrip("lL")) for part in match.group(1).split("*")]
        result = 1
        for factor in factors:
            result *= factor
        return result

    for name in ("MAX_LRC_BYTES", "MAX_COVER_BYTES"):
        html_value = integer_product_constant(reference, name)
        kotlin_value = integer_product_constant(media_parsers, name)
        if html_value != kotlin_value:
            fail(name + " byte-limit sabiti Referans.html ilə MediaParsers.kt arasında fərqlənir.")

    picker_source = (JAVA / "MainActivity.kt").read_text(encoding="utf-8")
    if 'audioPickerLauncher?.launch(arrayOf("audio/*"))' not in picker_source:
        fail("MainActivity.kt audio picker üçün audio/* MIME wildcard istifadə etmir.")
    if 'lrcPickerLauncher?.launch(arrayOf("*/*"))' not in picker_source:
        fail("MainActivity.kt LRC picker üçün */* MIME wildcard istifadə etmir.")

    overlay = (JAVA / "OverlayRenderer.kt").read_text(encoding="utf-8")
    if (
        "internal fun classicPortraitArtSize(cardWidth: Float)" not in overlay or
        "ClassicPortraitArtSize(artWidth, artWidth * 0.90f)" not in overlay or
        "val artSize = classicPortraitArtSize(cardW)" not in overlay
    ):
        fail("Portrait classic art height must use the CSS 1 / 0.90 aspect ratio.")
    if (
        "internal fun classicPortraitCardWidth(stageInnerWidth: Float)" not in overlay or
        "min(stageInnerWidth * 0.90f, 440f)" not in overlay or
        "val cardW = classicPortraitCardWidth(stageInnerW)" not in overlay
    ):
        fail("Portrait classic card width does not match body.frame-916 specificity.")

    inset_arc_at = overlay.find("c.drawPath(insetTopArc, p)")
    previous_icon_at = overlay.find("c.drawRoundRect(5f, 5.5f", inset_arc_at)
    previous_fill_at = overlay.rfind("p.style = Paint.Style.FILL", inset_arc_at, previous_icon_at)
    next_icon_at = overlay.find("c.drawRoundRect(17f, 5.5f", previous_icon_at)
    next_fill_at = overlay.rfind("p.style = Paint.Style.FILL", previous_icon_at, next_icon_at)
    if (
        inset_arc_at < 0 or previous_icon_at < 0 or previous_fill_at <= inset_arc_at or
        next_icon_at < 0 or next_fill_at <= previous_icon_at
    ):
        fail("Skip icon bars must explicitly restore Paint.Style.FILL after insetTopArc.")

    lrc_renderer = (JAVA / "LrcPerspectiveRenderer.kt").read_text(encoding="utf-8")
    word_layer_start = lrc_renderer.find("fun drawWordLayer(")
    word_layer_end = lrc_renderer.find(
        "\n                    // The high-cost diffuse shadow", word_layer_start + 1
    )
    word_layer_source = lrc_renderer[
        word_layer_start:word_layer_end if word_layer_end >= 0 else len(lrc_renderer)
    ]
    if word_layer_start < 0 or word_layer_end < 0 or word_layer_source.count("scaleLrcGlyphOffset(") < 2:
        fail("LRC drawWordLayer must scale both glyph offsets with scaleLrcGlyphOffset().")

    word_texture_start = lrc_renderer.find("private fun wordTexture(")
    word_texture_end = lrc_renderer.find("\n    private fun ", word_texture_start + 1)
    word_texture_source = lrc_renderer[word_texture_start:word_texture_end if word_texture_end >= 0 else len(lrc_renderer)]
    sharp_draw_at = word_texture_source.find("sharpCanvas.drawText(")
    mask_reset_at = word_texture_source.rfind("paint.maskFilter = null", 0, sharp_draw_at)
    if word_texture_start < 0 or sharp_draw_at < 0 or mask_reset_at < 0 or mask_reset_at > sharp_draw_at:
        fail("LRC sharp glyph must reset Paint.maskFilter before sharpCanvas.drawText.")

    fragment = (ASSETS / "shaders" / "liquid_glass.frag").read_text(encoding="utf-8")
    # The original page draws these CSS backdrop-filter islands as DOM.
    # The native engine emulates them in GLES so the LRC layout remains visible.
    shader_markers = (
        "blurBg",
        "fastBgSample",
        "drawLrcIslands",
        "sampleLrcArt",
        "fresnelSchlick",
        "textureLod",
        "uStageScale",
        "uStageOnlyPass",
        "uLrcEqRect",
        "eqBackdrop",
        "cardAlpha",
    )
    missing_shader = [marker for marker in shader_markers if marker not in fragment]
    if missing_shader:
        fail("Liquid Glass LRC shader tələbləri çatışmır: " + ", ".join(missing_shader))
    if "drawLrcIslands(col, px, scenePx);" not in fragment:
        fail("LRC shader funksiyası düzgün üç arqumentlə çağırılmır.")
    stage_only_markers = (
        "float insideAlpha = cardCoverage * cardAlpha;",
        "float shadowAlpha = clamp(stageShadowAmount, 0.0, 1.0) * cardAlpha * (1.0 - cardCoverage);",
        "outColor = vec4(clamp(stageCardColor, 0.0, 1.0) * insideAlpha, alpha);",
        "col = mix(col, eqBackdrop, eqMask * cardAlpha);",
    )
    missing_stage = [marker for marker in stage_only_markers if marker not in fragment]
    if missing_stage:
        fail("Stage-only alpha/edge composition markers are missing: " + ", ".join(missing_stage))

    shader_source = (JAVA / "LiquidGlassShader.kt").read_text(encoding="utf-8")
    if "264f * cssScale" not in shader_source:
        fail("Fallback intro shadow matte must retain the 264 CSS-pixel padding cap.")
    fallback_start = shader_source.find("private fun drawUnifiedFallbackIntro")
    fallback_end = shader_source.find("\n    private fun ", fallback_start + 1)
    fallback_source = shader_source[fallback_start:fallback_end if fallback_end >= 0 else len(shader_source)]
    control_blur_at = fallback_source.find("drawControlBlurMasks(")
    composite_at = fallback_source.find("uIntroAlphaLoc")
    if fallback_start < 0 or control_blur_at < 0 or composite_at < 0 or control_blur_at > composite_at:
        fail("Fallback intro control blur must be part of the offscreen stage before card alpha compositing.")

    if "drawControlBlurMasks(width, height, cssScale, classic, 1f, 0f)" not in fallback_source:
        fail("Fallback intro control blur masks must remain in unscaled stage coordinates (1f, 0f).")

    print("Native offline renderer and standalone TikTok LIVE structural validation passed.")
    print("Validated " + str(len(REQUIRED_FILES)) + " Kotlin files, shader, Inter font, and manifest.")
    print("Referans.html SHA-256 verified: " + reference_sha256)
    print("lintDebug and assembleDebug remain mandatory CI gates.")
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
