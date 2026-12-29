# Screenshot comparison test

This test compares the original HTML output with the native Kotlin/OpenGL ES screen. It does not resize, crop, register, align or otherwise modify the images before comparison.

## Android device capture

Use the **same Android phone** for both captures. Set the same orientation, display resolution/density, status/navigation bar state, media assets, format and animation position.

1. Launch the original HTML version, show the required state, then capture it:

   `bash test/visual-parity/capture_android.sh html`

2. Launch the native Kotlin app, recreate the exact same state, then capture it:

   `bash test/visual-parity/capture_android.sh kotlin`

3. Compare with strict zero tolerance:

   `python test/visual-parity/compare_screenshots.py test/visual-parity/results/html.png test/visual-parity/results/kotlin.png --tolerance 0 --out-dir test/visual-parity/results/diff`

The only strict pass is `strict_pixel_match: true` and `different_pixels: 0`. The process returns exit code 0 only for exact RGBA equality. Different image dimensions return exit code 2. Any differing pixel returns exit code 1.

## HTML desktop reference capture

`capture_reference.py` can generate a quick Chromium baseline using Playwright. It is **not** a substitute for the same-device Android reference screenshot. See the parent project README.

## Included reference files

- `liquid_glass_reference.html`: source HTML used as the visual reference.
- `results/html-player.png`: Chromium baseline for the player state (1081 × 2401).
- `results/html-settings.png`: Chromium baseline for the settings state (1080 × 1920).
- JSON files record reference viewport details.

The native Kotlin screenshot is intentionally not included: no target Android device or Android emulator was available in the build environment, so a real native capture could not be fabricated.
