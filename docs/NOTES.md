# Native engine development notes

## Rendering pipeline

1. `MainActivity` imports user-selected media into app-private storage and prepares the preview.
2. `ExactTimeline` defines the frame, audio-sample, intro, outro, fade and silent-tail timing.
3. `AudioTrackProcessor` decodes the selected track, converts it to 48 kHz stereo PCM, computes EQ features and encodes AAC-LC. The codec output format is passed to `MediaMuxer` unchanged; on API 30+ optional `encoder-delay` and `encoder-padding` frame counts are logged when reported. The engine does not hard-code a universal priming trim because AAC delay is encoder-specific; negative encoder PTS values alone are rebased to zero.
4. `BgVideoFrameReader` supplies background frames when a video background is selected.
5. `OverlayRenderer`, `LrcPerspectiveRenderer` and `FxOverlayRenderer` render the UI layers.
6. `LiquidGlassShader` composites the scene with OpenGL ES 3.0.
7. `OfflineExportEngine` encodes H.264 frames, muxes the audio/video streams and publishes the MP4 through MediaStore.
8. `ExportService` owns the foreground export lifecycle and reports progress/cancellation to the Activity.

## Important invariants

- Keep `scripts/validate_html.py` required markers and the shader call `drawLrcIslands(col, px, scenePx);` intact.
- The app is offline-first: do not add a network permission or remote dependency to the rendering path.
- Do not introduce capture APIs or embedded browser components into the Kotlin source or manifest.
- Keep the export service private to the application.
- Use monotonic presentation timestamps for both muxed tracks.
- Release MediaCodec, MediaExtractor, MediaMuxer, EGL, Surface, Bitmap and retriever resources on every success and failure path.
- Keep progress reporting bounded; do not notify the system for every encoded frame.
- Use bounded streaming copies for imported media and delete partial files when validation fails.

## Validation

Run all required validation gates before considering a change complete:

```bash
python3 scripts/validate_html.py
python3 -m unittest discover -s scripts/tests
gradle --no-daemon lintDebug
gradle --no-daemon testDebugUnitTest
gradle --no-daemon assembleDebug
```

For visual acceptance, render reference and native frames at the same resolution and timeline positions, then compare image diffs. Record remaining GPU, font-rasterization, codec and color-pipeline differences rather than claiming universal pixel identity.

Fallback intro (0–0.85s): when the FX intro is disabled, the native renderer keeps the selected image/video background binding, computes the LRC intro bounds from the artwork, metadata island and visible lyric zone (rather than the oversized portal rectangle), and composites the blurred overlay using the card blur radius.

- When `fxIntroEnabled` is false (the 0–0.85 s fallback intro), the live ambient field remains on framebuffer 0 while the player-only scene is rendered into a transparent RGBA FBO. The LRC text and Canvas overlay are composited into that layer, blurred as one player layer, and blended back with premultiplied alpha. Classic control masks are drawn into the offscreen `sceneTargetFramebuffer[0]` by `drawControlBlurMasks(width, height, cssScale, classic, 1f, 0f)` before the player layer is composited, so fallback intro alpha and blur affect the controls too. During the 0–0.85s fallback, however, the dedicated 12px/14px control-blur targets are generated from the ambient-only backdrop rather than the card-composited scene, leaving a subtle ambient-only difference. This path is still **UNVERIFIED** until paired Chromium/native captures quantify edge, alpha and blur differences.

## Intentional HTML/native differences and platform limits

- The HTML preview caps the WebGL canvas backing store at `MAX_DPR = 1.5` and the FX canvas at `fxDpr <= 2`. Native export renders GLES/Canvas layers at the selected output resolution; this is intentionally sharper at FHD, not a defect to emulate by downscaling the whole frame.
- When audio is effectively silent, native EQ bars settle toward the rest levels rather than generating the HTML preview's synthetic sine-wave idle dance. This avoids suggesting musical activity when decoded PCM contains no energy.
- Native timeline logic keeps the outro start clock anchored to `max(0, sequenceDuration - OUTRO_DUR)`, while delaying visibility until the complete intro dissolve has finished (2.41s for full intro, 0.85s for fallback). This prevents the short-clip outro from appearing over the intro dissolve; the outro local time remains end-anchored.
- Offline background-video decoding uses a 768px maximum source edge before the GLES blur/composite stage. This reduces blurred-source texture/FBO memory and sampling cost without downscaling the final output or UI layers.
- H.264 export uses the encoder's YUV 4:2:0 conversion and quantization. RGB Canvas/WebGL screenshots therefore cannot be expected to match the compressed decoded frame byte-for-byte, especially around thin text, saturated edges and gradients.
- AAC encoder delay/padding is encoder-specific. API 30+ delay/padding keys are logged when exposed; the codec output format is passed through unchanged. Android `MediaMuxer` does not expose general edit-list (`elst`) control for trimming arbitrary priming samples, so the export does not invent a fixed trim value.
- Chromium CSS filters, Skia blur masks and GLES sampling kernels are different implementations. Gaussian approximations can be calibrated against paired screenshots, but they are not guaranteed to rasterize identical edge pixels across Android GPU drivers and Chromium.


## Audio clip timing and preview EQ tail

- For MP3 (audio/mpeg) clips whose start is greater than zero, the native exporter deliberately decodes from the beginning and trims PCM using decoded presentation timestamps. MP3 Xing/VBRI seek tables can map a requested seek to a nearby but inaccurate time even when the extractor reports a plausible sync point; decoding from zero avoids depending on that table. Other audio formats retain the bounded sync seek with a 500 ms preroll and a 2 s landed-timestamp sanity check, falling back to the beginning when the seek is invalid or too far from the requested start. This prioritizes timing accuracy over MP3 export speed for non-zero clip starts.
- When clipDurationSec is zero and container metadata also reports zero duration, export cannot safely size its video timeline before encoding. It therefore fails with an explicit request for a clip duration rather than guessing. With a positive explicit clip duration, timestamped decode and silence padding produce that exact timeline duration; decoder-measured duration reconciliation remains active for unknown/incorrect metadata.
- Preview EQ analysis pads early decoder EOS with zero-energy samples through the requested analysis duration. Its trailing frames therefore settle to the same rest/silent-tail behaviour as offline export instead of ending early or leaving an incomplete feature list.
