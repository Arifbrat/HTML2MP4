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

## Font-family matching

`Referans.html` has no `@font-face`; its CSS font stack requests Roboto/system sans-serif, so Android Chrome uses its Roboto fallback. The native renderer instead loads the bundled variable `Inter[opsz,wght].ttf`. This changes glyph widths, weight, metrics, line wrapping and baselines, and can dominate text-region diffs. Do not interpret text diffs as layout-only errors until the Chromium harness loads the same bundled Inter font (without editing the read-only `Referans.html`) or the native comparison baseline is explicitly matched to Roboto. Record the exact font file and browser platform in the capture manifest/report.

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

The debug-only hook is implemented in `OfflineExportEngine.EglOutput.capturePreCodecRgbaPng()`. It is completely disabled in release builds and defaults off in debug builds. It reads the encoder EGL surface **after** the final native draw and **before** `eglSwapBuffers`, so the image is pre-H.264 and pre-YUV conversion.

Enable it only in a debuggable build by setting these keys in the app's `html2mp4_debug` SharedPreferences:

- `precodec_rgba_enabled=true`
- `precodec_scene=<scene-id>` (safe filename characters only)
- `precodec_start_frame=<first inclusive frame index>`
- `precodec_end_frame=<last inclusive frame index>`

For example, select a single frozen frame with start/end both set to its index. The hook writes one PNG per selected frame under `files/captures/precodec_rgba/`, with scene, output dimensions and frame index in each filename. The preference is ignored in production because the code checks `ApplicationInfo.FLAG_DEBUGGABLE` first.

The hook calls `glFinish()` and `glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, buffer)`, saves/restores `GL_PACK_ALIGNMENT`, converts the GL bottom-left row order to PNG top-left order, and preserves all four channels. It does not resize or pass the pixels through MediaCodec. Readback is synchronous and may stall the GPU, so only enable it for selected parity frames.

Copy the captured PNGs into the scenario/size folders expected by `scripts/parity_scenarios.json`, capture matching Chromium screenshots at the exact same sequence timestamp, then run the batch comparison below. The separate `mp4_decoded_rgba` stage measures codec/output-path error and must not be conflated with pre-codec renderer parity.

The hook first reads the encoder EGL default framebuffer. On devices where that readback fails, an optional RGBA8 FBO mirror can be enabled in the same debuggable-only preferences with `precodec_rgba_fbo_fallback=true`. The fallback copies the encoder surface into an RGBA8 texture-backed framebuffer and retries the readback; if the driver also rejects the blit, the capture fails explicitly rather than writing invalid pixels. Do not alter production shader output or `Referans.html` to obtain the capture.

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


## Inject the bundled Inter variable font into Chromium captures

Do not edit Referans.html. The Android renderer loads the exact font at app/src/main/assets/fonts/Inter[opsz,wght].ttf; inject those font bytes into the Playwright capture page before taking screenshots. A data URL avoids file:// origin restrictions and ensures the harness uses the repository's bundled font rather than the host's Roboto/system fallback.

Python Playwright example (run from the repository root):

```python
import base64
from pathlib import Path

font_path = Path("app/src/main/assets/fonts/Inter[opsz,wght].ttf")
font_b64 = base64.b64encode(font_path.read_bytes()).decode("ascii")
font_css = f"""
@font-face {{
  font-family: 'HTML2MP4 Inter';
  src: url(data:font/ttf;base64,{font_b64}) format('truetype');
  font-style: normal;
  font-weight: 100 900;
  font-display: block;
}}
html, body, body * {{
  font-family: 'HTML2MP4 Inter' !important;
  font-optical-sizing: auto;
}}
"""
page.add_style_tag(content=font_css)
page.evaluate("""async () => {
  await document.fonts.load('400 16px "HTML2MP4 Inter"');
  await document.fonts.load('700 16px "HTML2MP4 Inter"');
  await document.fonts.ready;
  if (!document.fonts.check('400 16px "HTML2MP4 Inter"')) {
    throw new Error('Bundled Inter font did not load in Chromium');
  }
}""")
```

Inject the stylesheet after navigating to the local reference page but before freezing the sequence timestamp and capturing. Wait for document.fonts.ready and all media/layout readiness checks. Keep the browser viewport and DPR table above unchanged. Record the font path and SHA-256 in the capture manifest so a later batch can prove both renderers used the same font file. This injection changes only the harness page styling; the pinned HTML file remains read-only.
