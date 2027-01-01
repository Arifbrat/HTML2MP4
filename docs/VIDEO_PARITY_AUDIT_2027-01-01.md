# HTML/native video diagnostic — 2027-01-01

## Inputs

This note records a preliminary diagnostic of four user-supplied compressed MP4s:

| Layout | HTML sample | Native sample | Frame size |
|---|---|---|---:|
| Landscape 16:9 | `Html.mp4` | `Kotlin.mp4` | 1280x720 |
| Portrait 9:16 | `Htmll.mp4` | `Kotlinn.mp4` | 720x1280 |

The source clips are not the frozen parity corpus. They were made in separate recording/export sessions, have different durations/frame counts and different audio stream start PTS. Comparisons below sample each file at the listed media timestamp, preserve the original frame dimensions, and never resize. Because the source timelines are not proven to represent the identical CSS sequence state, the metrics are diagnostic only.

## Container/stream observations

| Stream | HTML landscape | Native landscape | HTML portrait | Native portrait |
|---|---:|---:|---:|---:|
| Nominal frame rate | 60/1 | 60/1 | 60/1 | 60/1 |
| Average frame rate | 4284/73 (~58.685) | 60/1 | 21492/365 (~58.882) | 60/1 |
| Frames | 1785 | 1800 | 1791 | 1800 |
| Duration | ~30.4167 s | 30.0000 s | ~30.4167 s | 30.0000 s |
| AAC start PTS | ~98.292 ms | 0 ms | ~78.708 ms | 0 ms |

The HTML sample files exhibit capture cadence variation relative to 60 fps. The native files are 60/1 CFR in the inspected metadata. The audio PTS difference is a stream/container fact, not proof of audible A/V sync error; hardware loopback/sync verification remains required.

## Same-size sampled frame comparison

The following are six sampled compressed-MP4 frame comparisons per orientation. Both sides retain the original dimensions (landscape 1280x720; portrait 720x1280). SSIM is frame-global. MAE is mean absolute 8-bit RGB channel error. The final column counts pixels where at least one RGB channel differs by more than 8.

| Orientation | Video timestamp | SSIM | MAE | Pixels with any channel delta > 8 |
|---|---:|---:|---:|---:|
| Landscape | 2.5 s | 0.74274 | 21.99 | 72.3% |
| Landscape | 5.0 s | 0.72136 | 24.38 | 72.1% |
| Landscape | 10.0 s | 0.72008 | 24.10 | 70.5% |
| Landscape | 16.0 s | 0.71171 | 24.32 | 71.8% |
| Landscape | 24.0 s | 0.70650 | 24.54 | 71.8% |
| Landscape | 28.5 s | 0.88511 | 8.63 | 34.3% |
| Portrait | 2.5 s | 0.84486 | 13.90 | 58.2% |
| Portrait | 5.0 s | 0.84270 | 13.92 | 57.6% |
| Portrait | 10.0 s | 0.84695 | 13.28 | 52.8% |
| Portrait | 16.0 s | 0.84268 | 13.45 | 55.3% |
| Portrait | 24.0 s | 0.84300 | 13.46 | 54.6% |
| Portrait | 28.5 s | 0.91458 | 6.76 | 31.8% |

These scores are not the official 20-scene parity report and cannot be averaged into a project-wide parity percentage.

## Visual observations and code response

1. In the sampled portrait player title, a thresholded text mask measured about 199 px wide in the HTML sample and 216 px in native (+8.5%). The artist mask measured about 140 px and 150 px (+7.1%). This is consistent with the visibly wider/heavier native text.
2. The landscape title mask at 2.5 s occupied approximately x=99..556 in HTML and x=79..463 in native. This may include differences in text metrics, CSS viewport/layout state, and animation phase. It is not sufficient evidence to change the card/art-panel geometry.
3. The same HTML CSS font stack is declared in the read-only reference: `Inter, ui-sans-serif, system-ui, -apple-system, Roboto, ...`. There is no `@font-face` or remote font import in `Referans.html`. On Android where Inter is not installed, Android Chrome uses the system sans-serif/Roboto fallback.
4. The native renderer previously loaded the bundled variable Inter asset for title, artist, lyric and FX text. This branch switches those call sites to Android system sans-serif families with explicit numeric CSS-like weights. The source HTML is not changed.
5. No landscape geometry, shader blur, shadow kernel, intro timing, audio origin, or mux timestamp was adjusted from these clips because their browser viewport/zoom, sequence freeze state, and capture phase are not guaranteed to be identical.

## Remaining acceptance work

- Confirm the target Android build actually resolves the CSS `Inter` name to system-ui/Roboto; if it resolves to an installed Inter face, revisit the native baseline.
- Re-export test videos after this font-provider change and compare title/artist glyph widths and baselines.
- Run all six repository validation gates on this branch.
- On the same Android device/OS, capture 20 scenes × 4 output dimensions for both `precodec_rgba` and `mp4_decoded_rgba`, with exact frozen sequence timestamps, font baseline and media fixtures.
- Run `scripts/compare_render_batch.py` for both stages. Never resize frames.
- Only change layout/shader parameters when the paired PNG heatmaps and worst local-SSIM windows identify a specific region and direction of error.

## Read-only/offline constraints

- `Referans.html` remains read-only; pinned SHA-256: `c4b5319cd07307046e9c839bb8679a48e5e18e10ce9564a1412a04b1702b911c`.
- This branch adds no internet permission, WebView, MediaProjection, virtual-display or capture API.
- No feature is promoted to `EXACT` based on this video audit. 1:1 pixel parity remains unverified until the frozen 160-pair PNG capture batch has been measured.
