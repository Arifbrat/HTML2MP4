# Native/HTML frame comparison

`Referans.html` is a **read-only** source in the repository root. Capture a Chromium PNG from that page and a PNG frame from the native MP4 at the **same frozen sequence timestamp**, with identical title, artist, cover, background, lyrics, theme, intro/outro toggles, and output dimensions.

## Exact Chromium viewport and DPR

Match the CSS viewport and device scale factor to `PlayerLayout`; the resulting screenshot dimensions must equal the native output size.

| Native PNG | Chromium viewport | Device scale factor |
|---|---:|---:|
| 720x1280 | 360x640 | 2 |
| 1080x1920 | 360x640 | 3 |
| 1280x720 | 640x360 | 2 |
| 1920x1080 | 640x360 | 3 |

Use a fixed browser zoom of 100%. Chromium's `glassCanvas` caps its backing-store DPR at `MAX_DPR = 1.5`, and `fxCanvas` caps its DPR at `fxDpr <= 2`. Those canvas backing-store caps can make browser layers softer than the native Kotlin rasterization even when the outer screenshot DPR is 2 or 3.

Freeze the application timeline to an exact sequence timestamp before capturing. Do not use wall-clock time, animated CSS time, audio playback position, or a frame captured during asynchronous asset loading. Capture the same centisecond/frame timestamp for both renderers, and wait until fonts, images, video frame, and LRC layout are ready.

Install the comparison tool's only runtime dependency:

```bash
python3 -m pip install Pillow
```

Compare without resizing either frame:

```bash
python3 scripts/compare_render_frames.py reference.png native.png --expect 720x1280 --diff-out native-diff.png
```

Accepted frame sizes are 720x1280, 1080x1920, 1280x720, and 1920x1080. The script rejects mismatched sizes instead of silently scaling an image. By default it compares RGBA; pass `--ignore-alpha` only when alpha is not part of the target.

The report includes exact changed-pixel count, MAE, RMSE, maximum channel error, PSNR, and global image-level SSIM. `ssim_global` is explicitly global; it is not windowed/local SSIM. A 4x amplified difference image can be saved with `--diff-out`.

For acceptance captures, compare at least:

- Classic mode: one stable playing frame and one paused/idle frame.
- LRC mode: #16 + T07 + W18, with one lyric line and a multi-line lyric block.
- I-04: gather/open/final dissolve frames.
- O-06: opening, mid-animation, and final fade frames.
- Portrait and landscape, at both HD and FHD dimensions.

Do not interpret scores from captures taken at different timestamps or with different browser/OS font rasterizers as implementation-only differences.


## Pre-encode native framebuffer capture

For diagnosing renderer parity, prefer a PNG captured from the native GL frame **before** it is submitted to MediaCodec. An MP4-decoded frame includes H.264 quantization and YUV 4:2:0 chroma subsampling, so it is not a clean measurement of the Kotlin/OpenGL renderer.

The project does not enable a production framebuffer dump by default. For a temporary debug-only capture, add a one-shot hook on the existing export GL thread immediately after the final native frame draw and **before** `eglSwapBuffers` on the encoder EGL surface:

1. Make the encoder EGL context current and render the exact frozen sequence timestamp using the same frame inputs as the export.
2. Call `glFinish()`, then read the current framebuffer with `glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, buffer)`. Save and restore the prior `GL_PACK_ALIGNMENT`; use 1 if the row stride is not four-byte aligned.
3. Reverse the row order when writing PNG, because GL's framebuffer origin is bottom-left and PNG bitmap storage is top-left. Preserve all four channels; do not downsample, resize, color-convert, or encode through MediaCodec.
4. Dump only the requested frame(s), behind a debug/test-only flag. Keep the hook off in normal exports: readback is synchronous, can stall the GPU, and allocates a full-frame buffer.
5. Compare that PNG against Chromium captured at the identical sequence timestamp, CSS viewport/DPR and assets. Keep the ordinary MP4-vs-Chromium comparison as a separate end-to-end test; do not mix its codec error into the native renderer pixel-diff.

If the EGL surface does not expose a readable default framebuffer on a particular device/driver, render the same final pass into a temporary RGBA8 FBO, read that attachment, then continue the normal encoder-surface pass. Do not alter production shader output or `Referans.html` to obtain the capture.

## Local, edge and region analysis

The comparison JSON also reports non-overlapping local SSIM windows (64×64 by default), including the mean, minimum and coordinates of the worst window. This is a tile-level SSIM diagnostic; it is separate from the full-frame `ssim_global` score. The edge metrics compare grayscale edge maps and are supplementary diagnostics, not a substitute for exact changed-pixel counts.

For named UI regions such as title, transport controls, lyrics or blurred glass, pass a JSON file with pixel-space rectangles. Coordinates are `[x, y, width, height]`, must fit inside the original images, and images are never resized. Example `regions.json`:

```json
{
  "title": [180, 420, 360, 120],
  "lyrics": [80, 760, 560, 300],
  "controls": [120, 1040, 480, 180]
}
```

Run `python3 scripts/compare_render_frames.py reference.png native.png --regions regions.json --ssim-window 64 --diff-out frame-diff.png --json`. Every named region receives the same exact-pixel, error, global/local SSIM and edge metrics as the full frame.
