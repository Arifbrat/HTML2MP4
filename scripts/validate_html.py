#!/usr/bin/env python3
"""Static validation for the bundled HTML2MP4 player and native TikTok export profile."""
from __future__ import annotations

from collections import Counter
from html.parser import HTMLParser
from pathlib import Path
import re
import subprocess
import sys
import tempfile


ROOT = Path(__file__).resolve().parents[1]
HTML = ROOT / "app" / "src" / "main" / "assets" / "index.html"
SERVICE = ROOT / "app" / "src" / "main" / "java" / "com" / "nova" / "html2mp4" / "RecordingService.kt"
ACTIVITY = ROOT / "app" / "src" / "main" / "java" / "com" / "nova" / "html2mp4" / "MainActivity.kt"
MANIFEST = ROOT / "app" / "src" / "main" / "AndroidManifest.xml"


class IdCollector(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.ids: list[str] = []
        self.file_inputs: list[dict[str, str]] = []

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        values = {key: value or "" for key, value in attrs}
        if values.get("id"):
            self.ids.append(values["id"])
        if tag.lower() == "input" and values.get("type", "").lower() == "file":
            self.file_inputs.append(values)


def require_tokens(path: Path, source: str, tokens: tuple[str, ...], label: str) -> None:
    missing = [token for token in tokens if token not in source]
    if missing:
        print(
            f"ERROR: {label} is missing required implementation markers: "
            + ", ".join(missing),
            file=sys.stderr,
        )
        raise SystemExit(1)


def main() -> int:
    for path in (HTML, SERVICE, ACTIVITY, MANIFEST):
        if not path.is_file():
            print(f"ERROR: required source file missing: {path}", file=sys.stderr)
            return 1

    source = HTML.read_text(encoding="utf-8")
    service = SERVICE.read_text(encoding="utf-8")
    activity = ACTIVITY.read_text(encoding="utf-8")
    manifest = MANIFEST.read_text(encoding="utf-8")

    parser = IdCollector()
    parser.feed(source)
    parser.close()

    duplicates = [key for key, count in Counter(parser.ids).items() if count > 1]
    if duplicates:
        print("ERROR: duplicate HTML ids: " + ", ".join(sorted(duplicates)), file=sys.stderr)
        return 1

    audio_input = next((item for item in parser.file_inputs if item.get("id") == "audioInput"), None)
    if audio_input is None or "multiple" not in audio_input:
        print("ERROR: audio input must support selecting multiple playlist tracks", file=sys.stderr)
        return 1
    lrc_input = next((item for item in parser.file_inputs if item.get("id") == "lrcInput"), None)
    if lrc_input is None or "accept" in lrc_input:
        print("ERROR: LRC input must not filter extensions through provider MIME mappings", file=sys.stderr)
        return 1

    required_ids = {
        "setupModal", "startShowBtn", "audioInput", "coverInput",
        "bgInput", "lrcInput", "formatGroup", "player", "audio",
    }
    missing = sorted(required_ids.difference(parser.ids))
    if missing:
        print("ERROR: required player elements missing: " + ", ".join(missing), file=sys.stderr)
        return 1

    require_tokens(
        HTML,
        source,
        (
            "AndroidRecorder.startRecording()",
            "AndroidRecorder.setOutputFormat(formatMode)",
            "window.addEventListener('androidrecorderstatus'",
            "androidrecorderformatchange",
            "function preparePresentationForCapture()",
            "function closeSetupOnly(autoPlayBg = true)",
            "closeSetupOnly(false)",
            "$('setupCloseBtn').addEventListener('click', () => closeSetupOnly());",
            "viewport-fit=cover",
            "const TARGET_RENDER_INTERVAL_MS = 1000 / 60;",
            "const MAX_BG_VIDEO_TEXTURE_EDGE = 256;",
            "uniform float uBgVideo;",
            "mediump vec3 ambientField",
            "artMask < 0.999",
            "MAX_CANVAS_SHORT_EDGE = 720",
            "const maxCanvasScale = MAX_CANVAS_SHORT_EDGE / Math.min(cw, ch)",
            "if (uBgVideo > 0.5) cuv.y = 1.0 - cuv.y;",
            "gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);",
            "gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);",
            "rafPerfLongGaps",
            "window.__HTML2MP4_PERF__",
            "window.HTML2MP4Native.postMessage(JSON.stringify({ action: 'perf', value: stats }))",
            ".setup.hidden{opacity:0;pointer-events:none;visibility:hidden;backdrop-filter:none;",
            ".fs-toggle.is-visible{visibility:visible;",
            "setTimeout(() => { dirtyRects = true; }, 900);",
            "const MAX_PLAYLIST_TRACKS = 20;",
            "let audioGraphAttempted = false;",
            "setCaptureStatus",
            "AudioContext",
            "const RENDER_TOLERANCE_MS = 2.5;",
            "now + RENDER_TOLERANCE_MS < nextRenderAtMs",
            "nextRenderAtMs += TARGET_RENDER_INTERVAL_MS",
            "MAX_BG_VIDEO_UPLOAD_INTERVAL_MS = 1000 / 30",
            "ambientMoteGlow(px)",
            "will-change:transform",
            "html.has-webgl .lrc-glass",
            "deUnsynchronise",
            "formatFlags & 0x01",
            "textureSource = bgVideo",
            "webglContextListenersAttached",
            "gl.generateMipmap(gl.TEXTURE_2D)",
            "bgVideo.currentTime > 0.05",
            "audio.addEventListener('error'",
            'id="captureStatus"',
            'id="lrcInput" type="file"',
        ),
        "bundled HTML player",
    )
    require_tokens(
        SERVICE,
        service,
        (
            'MediaFormat.createVideoFormat("video/avc", width, height)',
            "TARGET_FPS = 60",
            "TARGET_VIDEO_BIT_RATE = 6_000_000",
            "KEY_MAX_B_FRAMES, 0",
            "AudioTimestamp.TIMEBASE_MONOTONIC",
            "audioStartOffsetUs",
            "pendingRead > 0",
            "if (!stopping.get())",
            '"minimal"',
            "VIDEO_WIDTH = 720",
            "VIDEO_HEIGHT = 1280",
            "KEY_FRAME_RATE, TARGET_FPS",
            "MediaFormat.KEY_OPERATING_RATE, TARGET_FPS",
            "private val vsyncFrameCallback = android.view.Choreographer.FrameCallback",
            "private val frameTimelineVsyncCallback = android.view.Choreographer.VsyncCallback",
            "preferredFrameTimeline",
            "frameData.frameTimelines",
            "candidate.deadlineNanos > nowNs",
            "candidate.expectedPresentationTimeNanos + DEADLINE_TOLERANCE_NS >= targetNs",
            "DEADLINE_TOLERANCE_NS = 2_000_000L",
            "presentationTimeNs + DEADLINE_TOLERANCE_NS >= nextOutputDeadlineNs",
            "lastPresentationNs + 1_000_000L",
            "expectedPresentationTimeNanos",
            "deadlineNanos",
            "postVsyncCallback(frameTimelineVsyncCallback)",
            "postNextVsyncCallback()",
            "android.view.Choreographer.getInstance()",
            "scheduler.postFrameCallback(vsyncFrameCallback)",
            "presentationTimeNs + DEADLINE_TOLERANCE_NS >= nextOutputDeadlineNs",
            "while (nextOutputDeadlineNs <= presentationTimeNs)",
            "renderFrameAt(safePresentationNs)",
            "lastWebPerf",
            "lastEncoderProfile",
            "lastDisplayRefreshRate",
            "slowEglSwapCount",
            "info.isHardwareAccelerated",
            '"minimal-operating"',
            "READ_BLOCKING",
            "bufferSizeBytes",
            "reportedOffsetUs.coerceIn(0L, 500_000L)",
            "lifecycleLock",
            "onCapturedContentResize",
            "resizeProjectionSource",
            "fun resizeSource(width: Int, height: Int)",
            "precision highp float;",
            "audioTimestampResolved",
            "lastQueuedPtsByTrack",
            "sourceScale",
            "AVCProfileHigh",
            "AVCLevel42",
            "audio/mp4a-latm",
            "SAMPLE_RATE = 48_000",
            "AUDIO_BIT_RATE = 192_000",
            "addMatchingUsage(android.media.AudioAttributes.USAGE_UNKNOWN)",
            "addMatchingUsage(android.media.AudioAttributes.USAGE_MEDIA)",
            "addMatchingUsage(android.media.AudioAttributes.USAGE_GAME)",
            "frameCallbackThread",
            "frameCallbackHandler",
            "THREAD_PRIORITY_DISPLAY",
            "THREAD_PRIORITY_MORE_FAVORABLE",
            "eglSwapDurationTotalNs",
            "sourceLongGapCount",
            "slowEglSwapCount",
            "videoMaxFrameGapUs",
            "ProjectionCropRenderer",
            "setDefaultBufferSize(sourceWidth, sourceHeight)",
            "eglPresentationTimeANDROID",
            "displayWidth = dm.widthPixels",
            "outputAspect",
            "FRAME_INTERVAL_NS = (1_000_000_000L + OUTPUT_FPS - 1L) / OUTPUT_FPS",
            "nextOutputDeadlineNs += FRAME_INTERVAL_NS",
            "fun hasSubmittedFrame(): Boolean = hasSubmittedFrame",
            "Çəkiliş ilk ekran kadrı encoder-ə ötürülməmiş dayandırıldı",
            "fun stopRendering()",
            "left, top,",
            "sourceFramesReceived",
            "sourceFramesConsumed",
            "repeatedOutputFrames",
            "audioPeakAmplitude",
            "videoSamplesDropped",
            "audioSamplesDropped",
            "onSampleDropped",
            "ensureNotStopping()",
            "compareByDescending<EncoderCandidate> { it.hardware }",
            "eglSwapInterval(eglDisplay, 0)",
            "THREAD_PRIORITY_MORE_FAVORABLE",
            '"html2mp4-muxer-writer"',
            "ArrayBlockingQueue<WriteTask>(512)",
            "muxer.writeSampleData(track, ByteBuffer.wrap(sample.bytes), info)",
            "writerThread.join(10_000L)",
            "Muxer yazma növbəsi 16 MB limitini keçdi",
            "private fun writerLoop()",
        ),

        "native recording service",
    )
    if r"\${" in service:
        print("ERROR: Kotlin log interpolation must not be escaped as a literal string", file=sys.stderr)
        return 1

    if "postAtTime(renderFrameRunnable" in service or "scheduledFrameIndex" in service:
        print("ERROR: fixed wall-clock frame scheduling must not replace display VSync", file=sys.stderr)
        return 1
    if "KEY_REPEAT_PREVIOUS_FRAME_AFTER" in service:
        print("ERROR: encoder must not auto-repeat frames; the capture renderer owns the 60 FPS timeline", file=sys.stderr)
        return 1
    if "KEY_MAX_FPS_TO_ENCODER" in service:
        print("ERROR: avoid the optional encoder max-FPS hint; the renderer timestamps the fixed 60 FPS cadence", file=sys.stderr)
        return 1

    require_tokens(
        ACTIVITY,
        activity,
        (
            "WebViewAssetLoader",
            "WebViewCompat.addWebMessageListener",
            "FLAG_KEEP_SCREEN_ON",
            "updateKeepScreenOnState",
            "ApplicationInfo.FLAG_DEBUGGABLE",
            "(uri.port == -1 || uri.port == 443)",
            "origin.host.equals(activeHtmlHost",
            "addDocumentStartJavaScript",
            "WebViewCompat.removeWebMessageListener",
            "layoutInDisplayCutoutMode",
            "isInMultiWindowMode",
            "syncPickerRecordingState",
            "showUnseenRecordingReport",
            "private var activityResumed = false",
            "override fun onPause()",
            "if (activityResumed)",
            "Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG)",
            "ViewCompat.requestApplyInsets(root)",
            "useWideViewPort = true",
            "loadWithOverviewMode = false",
            "total > MAX_HTML_BYTES",
            "USER_GESTURE_WINDOW_MS",
            "pauseHtmlUntilRecorderReady",
            "abortPendingStart",
            "serviceStartDispatched",
            "enableAppAudioPlaybackCapture",
            "ALLOW_CAPTURE_BY_ALL",
            "lockDisplayRateForRecording",
            "restoreDisplayRateAfterRecording",
            "preferredDisplayModeId",
            "preferredRefreshRate = mode60.refreshRate",
            "setRendererPriorityPolicy",
            "RENDERER_PRIORITY_IMPORTANT",
            "RENDERER_PRIORITY_BOUND",
            'setOf("https://" + host)',
            "ACTION_OPEN_DOCUMENT",
            "MotionEvent.ACTION_UP",
            "orientationWaitAttempts",
            "(origin.port == -1 || origin.port == 443)",
        ),
        "Android activity",
    )

    if activity.count("if (activityResumed)") != 2:
        print("ERROR: both stopped and error reports must be deferred while Activity is backgrounded", file=sys.stderr)
        return 1

    resume_block = re.search(
        r"override fun onResume\(\)\s*\{([\s\S]*?)\n\s*}\s*\n\s*override fun onPause\(\)",
        activity,
    )
    if resume_block is None or "showUnseenRecordingReport()" not in resume_block.group(1):
        print("ERROR: missed reports must be checked on every Activity resume", file=sys.stderr)
        return 1

    if 'setOf("*")' in activity or 'setOf("https://" + host)' not in activity:
        print("ERROR: native WebMessageListener must be scoped to the imported HTML origin", file=sys.stderr)
        return 1
    if "addJavascriptInterface(" in activity:
        print("ERROR: insecure addJavascriptInterface bridge must not be present", file=sys.stderr)
        return 1
    if "setLayerType(View.LAYER_TYPE_HARDWARE" in activity:
        print("ERROR: WebView must not be forced into an additional hardware layer", file=sys.stderr)
        return 1
    if "installHtmlControls()" in activity:
        print("ERROR: imported HTML must not receive injected visible controls", file=sys.stderr)
        return 1
    if "marqueeTimers" in source:
        print("ERROR: marquee timer IDs must not accumulate in an unbounded list", file=sys.stderr)
        return 1
    if "will-change:height" in source or "style.height = " in source:
        print("ERROR: EQ animation must not force layout through height changes", file=sys.stderr)
        return 1
    if "marqueeTimer = 0" not in source or "bgLoadToken" not in source:
        print("ERROR: bounded marquee timer and race-safe background loader are required", file=sys.stderr)
        return 1

    require_tokens(
        MANIFEST,
        manifest,
        (
            'android.permission.INTERNET',
            'android.permission.FOREGROUND_SERVICE',
            'android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION',
            'android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|uiMode|keyboardHidden|locale|layoutDirection|fontScale|density"',
            'android:allowAudioPlaybackCapture="true"',
            'android:allowBackup="false"',
            'android:usesCleartextTraffic="false"',
            'android:exported="false"',
            'android:foregroundServiceType="mediaProjection"',
        ),
        "Android manifest",
    )

    scripts = re.findall(r"<script\b[^>]*>([\s\S]*?)</script\s*>", source, re.IGNORECASE)
    if not scripts:
        print("ERROR: no inline JavaScript found", file=sys.stderr)
        return 1

    with tempfile.TemporaryDirectory(prefix="html2mp4-check-") as temp:
        for index, code in enumerate(scripts):
            path = Path(temp) / f"inline-{index}.js"
            path.write_text(code, encoding="utf-8")
            result = subprocess.run(["node", "--check", str(path)], capture_output=True, text=True)
            if result.returncode:
                print(result.stderr or result.stdout, file=sys.stderr)
                return result.returncode

    print(
        f"OK: HTML parsed; {len(parser.ids)} unique ids; "
        f"{len(parser.file_inputs)} file inputs; {len(scripts)} JavaScript block(s) syntax-valid; "
        "native 720p60 H.264/AAC profile markers verified."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
