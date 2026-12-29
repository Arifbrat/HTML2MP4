#!/usr/bin/env python3
"""Static validation for the native HTML2MP4 offline-renderer project."""
from __future__ import annotations

from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app" / "src" / "main"
JAVA = MAIN / "java" / "com" / "nova" / "html2mp4"
ASSETS = MAIN / "assets"
MANIFEST = MAIN / "AndroidManifest.xml"

REQUIRED_FILES = (
    "MainActivity.kt",
    "ExportConfig.kt",
    "MediaParsers.kt",
    "ExactTimeline.kt",
    "AudioTrackProcessor.kt",
    "BgVideoFrameReader.kt",
    "LiquidGlassShader.kt",
    "LrcPerspectiveRenderer.kt",
    "FxOverlayRenderer.kt",
    "InterFonts.kt",
    "OverlayRenderer.kt",
    "OfflineExportEngine.kt",
    "ExportService.kt",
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
    "AudioTrackProcessor.kt": (
        "MediaExtractor",
        "MediaCodec",
        "AUDIO_SAMPLE_RATE",
        "drainFrames()",
        "nextOutputSampleFrame",
        "ENCODING_PCM_FLOAT",
    ),
    "BgVideoFrameReader.kt": (
        "SurfaceTexture",
        "samplerExternalOES",
        "GL_FRAMEBUFFER",
        "MediaMetadataRetriever",
        "getTransformMatrix",
    ),
    "LiquidGlassShader.kt": (
        "GL_ONE",
        "GL_ONE_MINUS_SRC_ALPHA",
        "LrcPerspectiveRenderer",
        "liquid_glass.frag",
    ),
    "LrcPerspectiveRenderer.kt": (
        "rotateX",
        "Z=-260px",
        "-260.0 * scale",
        "perspective",
        "drawFrame",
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
        'type = "*/*"',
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

    source_files = list(JAVA.glob("*.kt")) + [MANIFEST]
    for path in source_files:
        source = path.read_text(encoding="utf-8")
        found = [token for token in FORBIDDEN if token in source]
        if found:
            fail(path.relative_to(ROOT).as_posix() + " daxilində qadağan edilmiş köhnə API: " + ", ".join(found))
        if re.search(r"\b(TODO|FIXME|NotImplementedError)\b", source):
            fail(path.relative_to(ROOT).as_posix() + " daxilində tamamlanmamış TODO/FIXME stub var.")

    manifest = MANIFEST.read_text(encoding="utf-8")
    if "FOREGROUND_SERVICE_MEDIA_PROCESSING" not in manifest:
        fail("API 35 mediaProcessing foreground service icazəsi yoxdur.")
    if "FOREGROUND_SERVICE_DATA_SYNC" not in manifest:
        fail("API 29–34 DataSync foreground service fallback icazəsi yoxdur.")
    if 'android:name=".ExportService"' not in manifest:
        fail("ExportService manifest-də qeyd edilməyib.")
    if "android.permission.INTERNET" in manifest:
        fail("Tam offline tətbiqdə INTERNET icazəsi saxlanılıb.")

    for name, markers in REQUIRED_MARKERS.items():
        source = (JAVA / name).read_text(encoding="utf-8")
        missing = [marker for marker in markers if marker not in source]
        if missing:
            fail(name + " daxilində tələblər çatışmır: " + ", ".join(missing))

    fragment = (ASSETS / "shaders" / "liquid_glass.frag").read_text(encoding="utf-8")
    # The source HTML keeps the LRC islands in CSS/DOM, not in FRAG_SRC.
    # Keep the GLES fragment shader aligned with that original source instead
    # of requiring native-only LRC shader additions.
    shader_markers = (
        "blurBg",
        "fastBgSample",
        "fresnelSchlick",
        "textureLod",
        "sampleArt",
        "void main()",
    )
    missing_shader = [marker for marker in shader_markers if marker not in fragment]
    if missing_shader:
        fail("HTML mənbə GLSL shader tələbləri çatışmır: " + ", ".join(missing_shader))

    non_source_shader_markers = (
        "drawLrcIslands",
        "sampleLrcArt",
        "uStageScale",
        "scenePx",
    )
    unexpected_shader = [marker for marker in non_source_shader_markers if marker in fragment]
    if unexpected_shader:
        fail("Shader daxilində orijinal HTML GLSL-də olmayan əlavələr var: " + ", ".join(unexpected_shader))

    print("Native project structural validation passed.")
    print("Validated " + str(len(REQUIRED_FILES)) + " Kotlin files, shader, Inter font, and manifest.")
    print("lintDebug and assembleDebug remain mandatory CI gates.")
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
