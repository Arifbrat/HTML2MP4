# HTML → native pixel-parity audit

**Reference:** `Referans.html` (READ-ONLY)  
**Pinned SHA-256:** `c4b5319cd07307046e9c839bb8679a48e5e18e10ce9564a1412a04b1702b911c`

## Status definitions

- **EXACT:** identical paired screenshots prove every compared pixel matches.
- **CLOSE:** native behavior exists and approximates the reference, but renderer differences remain.
- **PARTIAL:** a documented behavior or fallback difference remains.
- **MISSING:** no corresponding native implementation was found.
- **BROKEN:** a reproducible runtime/test failure exists.
- **UNVERIFIED:** implementation is present but required parity evidence is missing.

No feature is marked **EXACT** because there are currently no paired Chromium/native capture images in the repository.

## Atomic feature inventory

| # | HTML feature atom | Native implementation | Status | Evidence still required |
|---:|---|---|---|---|
| 1 | Classic Player glass shell and card geometry | `LiquidGlassShader.kt`, `liquid_glass.frag`, `OverlayRenderer.kt` | UNVERIFIED | Card bounds, corner radius, tint, blur and edge diffs |
| 2 | Cover image upload, crop and mirror | `LiquidGlassShader.kt`, `OverlayRenderer.kt` | UNVERIFIED | Same cover image and exact crop/orientation capture |
| 3 | Track title and artist text, truncation and marquee | `OverlayRenderer.kt`, `MainActivity.kt` | UNVERIFIED | Font metrics, baseline, clipping and animation phase |
| 4 | Play/pause and transport transitions | `MainActivity.kt`, `OverlayRenderer.kt` | UNVERIFIED | Timestamped ripple and glyph transition captures |
| 5 | Seek/progress/current-time/remaining-time | `MainActivity.kt`, `ExactTimeline.kt` | UNVERIFIED | Scrub, clip-start and end-boundary captures |
| 6 | Volume pill and mute state | `MainActivity.kt`, `LiquidGlassShader.kt` | UNVERIFIED | Geometry, alpha and interaction state comparison |
| 7 | Cover-derived adaptive accent palette | `MediaParsers.kt`, `LiquidGlassShader.kt` | UNVERIFIED | Same cover, color-space and palette capture |
| 8 | Static background image fit and blur | `LiquidGlassShader.kt`, `MainActivity.kt` | UNVERIFIED | Fit/crop and blur-region diffs |
| 9 | Background video frame, rotation and HDR | `BgVideoFrameReader.kt`, `HdrToneMapping.kt` | PARTIAL | Retriever fallback is 30 FPS; verify on device with rotation/HDR fixtures |
| 10 | Audio decode, PCM fold-down, 48 kHz and AAC output | `AudioTrackProcessor.kt`, `PcmDecoderStream.kt` | PARTIAL | Signal loopback, encoder priming and audio drift on hardware |
| 11 | Audio-reactive EQ and preview analysis | `PreviewAudioFeatureLoader.kt`, `AudioTrackProcessor.kt` | PARTIAL | Silent native EQ rests while HTML may use synthetic idle motion |
| 12 | Clip start, duration and exact 60 FPS timeline | `ExactTimeline.kt`, `ExportConfig.kt`, audio engine | UNVERIFIED | Boundary captures, decoded audio alignment and long-offset tests |
| 13 | I-04 intro gather/depth movement | `FxOverlayRenderer.kt`, `ExactTimeline.kt` | UNVERIFIED | Paired frame sequence across intro |
| 14 | Intro portal opening and dissolve | `FxOverlayRenderer.kt`, `LiquidGlassShader.kt` | PARTIAL | The fallback player layer now composites through a transparent FBO; verify alpha edges and classic control masks with paired captures |
| 15 | Fallback intro when I-04 is disabled | `FxOverlayRenderer.kt`, `ExactTimeline.kt` | PARTIAL | Capture the 0.85s path at every output size |
| 16 | O-06 outro rings, sparks and cursor effects | `FxOverlayRenderer.kt` | UNVERIFIED | Timed ring, spark, cursor and caustic captures |
| 17 | Outro end anchoring, handle, CTA and buttons | `ExactTimeline.kt`, `FxOverlayRenderer.kt`, `ExportConfig.kt` | PARTIAL | Short-clip intro/outro overlap and CTA timing capture |
| 18 | LRC parsing, offsets, timestamps and encodings | `MediaParsers.kt` | CLOSE | Browser/native parser fixture comparison |
| 19 | #16 perspective layout and T07 line flip/exit | `LrcPerspectiveRenderer.kt` | UNVERIFIED | Text baseline, camera, depth and transition diffs |
| 20 | W18 synthesized word depth stagger (`<mm:ss>` tags are stripped in both HTML and native) | `LrcPerspectiveRenderer.kt` | UNVERIFIED | Verify synthesized word timing and depth stagger against paired frames |
| 21 | Long-word splitting and multiline lyric wrap | `LrcPerspectiveRenderer.kt` | UNVERIFIED | Same long-word fixtures at all output sizes |
| 22 | LRC glass blur and dual text shadows | `LrcPerspectiveRenderer.kt`, `LiquidGlassShader.kt` | PARTIAL | Skia masks differ from CSS/GPU filters; inspect regions and edges |
| 23 | Fullscreen and system-bar visibility | `MainActivity.kt` | UNVERIFIED | Android window/inset capture |
| 24 | Setup modal, media pickers and settings persistence | `MainActivity.kt`, `ExportConfig.kt` | UNVERIFIED | Import, cancel, restore and repeated-selection tests |
| 25 | Preview playback and clip-start seek | `MainActivity.kt`, `PreviewAudioFeatureLoader.kt` | PARTIAL | Hardware playback and preview/export alignment |
| 26 | ID3 title/artist/cover metadata | `MediaParsers.kt` | CLOSE | MP3 tag variants and artwork orientation |
| 27 | Export cancellation and MediaStore publication | `ExportService.kt`, `OfflineExportEngine.kt` | PARTIAL | Android instrumentation for cancel and pending-row cleanup |
| 28 | H.264/AAC MP4 output and frame PTS | `OfflineExportEngine.kt`, `AudioTrackProcessor.kt` | PARTIAL | Codec/device comparison; decoded MP4 is a separate acceptance stage |

**Evidence rule:** code existence and unit tests are not pixel-level proof. No feature is marked `EXACT` in this matrix; no paired Chromium/native capture dataset is checked in. Do not claim pixel parity until the full 160-pair matrix is captured and compared. Do not calculate a project-wide pixel-parity percentage until the paired captures exist.

## Frozen capture matrix

The machine-readable manifest is `scripts/parity_scenarios.json`. It defines 20 scenes across four output dimensions: 80 reference/native image pairs per stage. Two stages produce 160 pairs (320 PNG files when both renderer images are counted).

| Output | Logical viewport | DPR |
|---|---:|---:|
| 720×1280 | 360×640 | 2 |
| 1080×1920 | 360×640 | 3 |
| 1280×720 | 640×360 | 2 |
| 1920×1080 | 640×360 | 3 |

Capture path:

```text
captures/{stage}/{renderer}/{scene_id}/{output_id}.png
```

Stages: `precodec_rgba`, `mp4_decoded_rgba`. Renderers: `chromium`, `native`. Capture sRGB RGBA at the exact required dimensions. Resizing is forbidden. Use the same source media, fonts, theme, volume, clip offset and lyric fixture.

Run:

```bash
python3 scripts/validate_parity_manifest.py
python3 scripts/compare_render_batch.py --stage precodec_rgba --captures-root captures --report captures/reports/precodec.json --diff-dir captures/diffs/precodec
python3 scripts/compare_render_batch.py --stage mp4_decoded_rgba --captures-root captures --report captures/reports/mp4-decoded.json --diff-dir captures/diffs/mp4-decoded
```

The batch comparator reports exact changed-pixel counts, changed-threshold pixels, MAE, RMSE, max channel error, PSNR, global/local SSIM and edge metrics. It exits with an explicit incomplete result if any capture is missing.

## Known architectural differences to verify

- HTML limits WebGL backing-store DPR to 1.5 and FX canvas DPR to 2; native export renders at the selected output resolution.
- Font baseline calibration (video-parity branch): `Referans.html` has no `@font-face` or remote font import; its declared stack starts with `Inter` but falls through to Android `ui-sans-serif`/`system-ui`/Roboto when Inter is not installed. The uploaded Android 17 comparison videos show native title/artist glyph runs visibly wider/heavier than the HTML samples. The dedicated `video-parity-calibration-2027-01-01` branch switches native renderer call sites to Android system sans-serif with explicit CSS-like weights and keeps `Referans.html` unchanged. This is a hypothesis-backed calibration from four lossy MP4 samples, not a 1:1 proof: verify the exact device font build, widths, baselines and text-region diffs with same-device Chromium/native PNG pairs before accepting it. Do not inject bundled Inter into Chromium for this baseline; run Chromium on the same Android build or inject the exact Roboto files pulled from that device into a desktop harness and record their hashes.
- Render-target aspect guard (video-parity branch): preview, native overlay and GLES scene now derive the rendering mode from actual framebuffer width/height. This prevents stale format state from drawing a portrait composition into a landscape surface (or vice versa); square surfaces retain the selected mode. The guard is unit-tested in both directions. It does not change the source CSS or the actual card proportions.
- Classic fallback intro control blur (0–0.85 s): the control-mask coordinates are intentionally generated with the unscaled stage transform (`stageScale=1`, `stageOffsetY=0`) because `sceneTargetFramebuffer[0]` is composited in unscaled stage coordinates and the intro composite applies the stage transform later. The blur textures are still rendered from the ambient-only scene before the card-composited stage is available; this subtle source difference from steady-state/card-composited blur remains PARTIAL pending paired captures.
- Silent native EQ settles toward rest levels; HTML can use synthetic idle activity.
- Native fallback intro now composites card, control blur and shadow into a premultiplied offscreen stage before applying intro alpha/blur; pixel-level parity is still UNVERIFIED pending paired captures.
- Native outro clock is end-anchored while visibility waits until intro dissolve completes.
- Native background video uses a bounded source texture and can fall back to MediaMetadataRetriever at 30 FPS.
- Chromium CSS filters, Android Skia blur and GLES kernels need not rasterize identical edge pixels.
- H.264 YUV420 conversion/quantization and AAC priming make decoded MP4 comparison distinct from pre-codec RGBA comparison.

## Current validation boundary

The fix-branch workflow covers source/structure validation, capture-manifest validation, Python image utility unit tests, Kotlin lint, Kotlin unit tests and a debug APK assemble. It does not supply an Android device, browser capture, GPU timing, memory profiling, 60 FPS proof, audio/video drift measurement or a real export-cancellation runtime test. These require actual device and Chromium runs and remain explicitly unverified.


## Uploaded video diagnostic (2027-01-01)

Four user-supplied MP4s were inspected as a preliminary diagnostic, not as the frozen acceptance dataset: landscape `Html.mp4` (HTML) vs `Kotlin.mp4` (native), portrait `Htmll.mp4` (HTML) vs `Kotlinn.mp4` (native). All sampled comparisons kept the original 1280x720 or 720x1280 frame dimensions; no resizing was used. The clips are not synchronized frozen captures and have different frame counts, durations and audio start PTS, so their scores must not be treated as project parity scores.

| Orientation | Time (s) | SSIM (sampled MP4 frame) | MAE (8-bit RGB) | Pixels with any channel delta > 8 |
|---|---:|---:|---:|---:|
| Landscape | 2.5 | 0.74274 | 21.99 | 72.3% |
| Landscape | 5.0 | 0.72136 | 24.38 | 72.1% |
| Landscape | 10.0 | 0.72008 | 24.10 | 70.5% |
| Landscape | 16.0 | 0.71171 | 24.32 | 71.8% |
| Landscape | 24.0 | 0.70650 | 24.54 | 71.8% |
| Landscape | 28.5 | 0.88511 | 8.63 | 34.3% |
| Portrait | 2.5 | 0.84486 | 13.90 | 58.2% |
| Portrait | 5.0 | 0.84270 | 13.92 | 57.6% |
| Portrait | 10.0 | 0.84695 | 13.28 | 52.8% |
| Portrait | 16.0 | 0.84268 | 13.45 | 55.3% |
| Portrait | 24.0 | 0.84300 | 13.46 | 54.6% |
| Portrait | 28.5 | 0.91458 | 6.76 | 31.8% |

Metadata inspection recorded Kotlin videos as 60/1 CFR (1800 frames, 30 seconds) and HTML videos with lower average rates (~58.68 fps landscape, ~58.88 fps portrait) and ~30.4167 seconds duration. The differing audio stream starts (HTML ~98.292 ms landscape and ~78.708 ms portrait; native starts at 0 ms) also mean these are not timestamp-identical source pairs. These are sampled compressed-MP4 diagnostics only; do not use them to mark any feature EXACT or derive a pixel-parity percentage.
