#!/usr/bin/env python3
"""Static checks for the native offline HTML2MP4 Android application."""
from __future__ import annotations

from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app" / "src" / "main"
JAVA = MAIN / "java" / "com" / "nova" / "html2mp4"
MANIFEST = MAIN / "AndroidManifest.xml"

REQUIRED_FILES = (
    "MainActivity.kt",
    "ExportConfig.kt",
    "MediaParsers.kt",
    "ExactTimeline.kt",
    "AudioTrackProcessor.kt",
    "BgVideoFrameReader.kt",
    "LiquidGlassShader.kt",
    "OverlayRenderer.kt",
    "OfflineExportEngine.kt",
    "ExportService.kt",
)
FORBIDDEN = (
    "MediaProjection",
    "VirtualDisplay",
    "AudioPlaybackCapture",
    "RECORD_AUDIO",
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
    ),
    "ExactTimeline.kt": (
        "const val FPS = 60",
        "INTRO_DUR = 2.15",
        "FALLBACK_INTRO_DUR = 0.85",
        "INTRO_DISSOLVE_DUR = 0.26",
        "OUTRO_DUR = 3.75",
        "AUDIO_FADE_OUT = 3.0",
        "frameIndex * 1_000_000_000L / FPS",
    ),
    "AudioTrackProcessor.kt": (
        "MediaExtractor",
        "MediaCodec",
        "AUDIO_SAMPLE_RATE",
        "drainFrames()",
    ),
    "OfflineExportEngine.kt": (
        "eglPresentationTimeANDROID",
        "IS_PENDING",
        "validateFrameTimestamps",
        `Environment.DIRECTORY_MOVIES + "/HTML2MP4"`,
    ),
    "MainActivity.kt": (
        "Əsas ekran",
        "Fayllar",
        "Musiqi seç",
        "LRC söz faylı",
        "MP4 İxrac et",
        'type = "*/*"',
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
            fail("Tələb olunan native fayl yoxdur: " + str(path))

    legacy = JAVA / "RecordingService.kt"
    if legacy.exists():
        fail("Köhnə RecordingService.kt silinməyib.")

    bundled_html = MAIN / "assets" / "index.html"
    if bundled_html.exists():
        fail("Köhnə WebView HTML aktiv mənbələr arasında qalıb.")

    source_files = list(JAVA.glob("*.kt")) + [MANIFEST]
    for path in source_files:
        source = path.read_text(encoding="utf-8")
        found = [token for token in FORBIDDEN if token in source]
        if found:
            fail(path.relative_to(ROOT).as_posix() + " daxilində köhnə capture/WebView tokenləri: " + ", ".join(found))

    manifest = MANIFEST.read_text(encoding="utf-8")
    if "FOREGROUND_SERVICE_MEDIA_PROCESSING" not in manifest:
        fail("API 35 mediaProcessing foreground service icazəsi yoxdur.")
    if 'android:name=".ExportService"' not in manifest:
        fail("ExportService manifest-də qeyd edilməyib.")
    if "android.permission.INTERNET" in manifest:
        fail("Tam offline tətbiqdə INTERNET icazəsi saxlanılıb.")

    for name, markers in REQUIRED_MARKERS.items():
        source = (JAVA / name).read_text(encoding="utf-8")
        missing = [marker for marker in markers if marker not in source]
        if missing:
            fail(name + " daxilində tələblər çatışmır: " + ", ".join(missing))

    print("Native project static validation passed.")
    print("Validated " + str(len(REQUIRED_FILES)) + " Kotlin source files and AndroidManifest.xml.")
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
