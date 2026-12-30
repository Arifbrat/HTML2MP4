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
