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
