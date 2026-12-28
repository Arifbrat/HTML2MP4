# HTML2MP4

HTML2MP4 opens a selected HTML file in Android System WebView and records the rendered page as an H.264/AAC MP4.

## Start screen and HTML rendering

- The start screen contains one control only: a centered **HTML faylını seç** button.
- The imported HTML is copied to a temporary app-private file and served through AndroidX WebViewAssetLoader. The full HTML file is not duplicated into a large in-memory String.
- The app uses Chromium-based Android System WebView. The page keeps its own HTML, CSS, JavaScript and viewport layout; the app does not inject visible controls or rewrite the page.
- JavaScript, DOM storage, wide viewport support, 100% text zoom, hardware acceleration and normal HTTPS subresource loading are enabled.
- External HTTPS fonts, scripts, stylesheets and images can load when the imported page references them. HTTP cleartext and HTTPS-to-HTTP mixed content remain blocked.
- A single self-contained HTML file is supported. Relative companion files in a separate folder are not imported; embed them as data URLs or use HTTPS URLs.
- Chrome and Android System WebView share Chromium technology, but their installed versions, browser profile, cookies, fonts and device settings can differ. Pixel-identical output cannot be guaranteed for every web page.
- Each imported HTML page receives a unique HTTPS origin. The native recorder message bridge accepts commands only from the imported top-level page origin. It is not exposed through `addJavascriptInterface`, and cross-origin frames are rejected.
- Starting a recording from HTML requires a recent user interaction and Android MediaProjection confirmation.

## Recording profile

- Portrait: **720 × 1280**, H.264, 60 FPS target (TikTok 9:16).
- Landscape: **1280 × 720**, H.264, 60 FPS target.
- AAC-LC audio: 48 kHz stereo, 192 kbps.
- Default video bitrate: 6 Mbps. Compatible lower bitrate configurations (5–2 Mbps) are tried if an encoder rejects the preferred bitrate.
- Encoder selection is hardware-only: software H.264 encoders are deliberately excluded to avoid CPU overload while compositing a full-screen 720p60 stream. Hardware candidates are ranked by advertised support for the exact dimensions and frame rate.
- SurfaceTexture callbacks are dispatched on a lightweight handler thread separate from the EGL rendering thread, so GPU frame rendering does not block incoming screen-frame notifications.
- The display is kept awake while the recording Activity is visible. Android 14+ captured-app resize callbacks update the VirtualDisplay and crop surface when the selected window changes dimensions.
- Oversized virtual displays are reduced, without upscaling, to even dimensions that retain at least the requested output dimensions when the physical display is large enough. The source aspect ratio is preserved, avoiding needless 1440p/4K compositor work.
- AudioRecord is drained immediately after start with blocking reads. Its ring buffer is at least four times the platform minimum (with a 4 MiB cap), and the first available PCM buffer resolves AudioTimestamp with a 500 ms sanity bound. This reduces, but cannot eliminate, the chance of audio overrun under heavy load.
- AAC track timestamps are kept strictly increasing when the encoder reports repeated or negative priming timestamps; any correction is limited to 1 microsecond per affected sample.
- A slow EGL swap now skips expired deadlines while preserving the original 60 Hz phase; the GL scheduler reuses one Runnable rather than allocating a new callback for every frame. Background video is downscaled to a 512-pixel maximum edge, mipmapped, and uploaded at no more than 30 FPS. The WebGL animation loop keeps its fractional rAF phase (instead of clipping it to a 4 ms remainder), and EQ bars use transform animation to avoid per-frame layout work.
- The shader computes the animated background mote/bokeh field once per output pixel and reuses it for refracted samples. Dynamic controls and LRC glass surfaces disable CSS backdrop blur while the WebGL scene is active to avoid extra WebView blur passes.
- The report separates encoded MP4 sample FPS from incoming SurfaceTexture callback rate, repeated output frames, callbacks not consumed by the renderer, source callback gaps, and non-monotonic samples dropped by the muxer. The source rate is the callback rate delivered to the capture SurfaceTexture; it is not a direct measurement of the panel refresh rate or proof that every callback contains a visually different frame.
- SurfaceTexture callback handling and video encoder output draining use Android display thread priority. The report measures EGL swap average/maximum duration and counts swaps taking longer than one 60 FPS frame interval, helping distinguish slow GPU/encoder submission from a low incoming capture callback rate.
- The audio report samples captured PCM peak amplitude and warns when no meaningful signal was observed. A non-silent peak is a signal check, not a full audio quality or synchronization test.
- Encoder search checks for cancellation between candidates and configurations.
- Device playback audio is captured through Android AudioPlaybackCapture from eligible media, game and unknown-usage streams across apps; the microphone is not selected. Other apps can still block capture through their own playback-capture policy, and call/notification/system sounds are not guaranteed to be capturable.
- The app enables its own playback-capture policy before creating the WebView so the HTML page's audio can be included as well.
- The WebMessageListener is registered only for the selected HTML file's unique HTTPS origin and removed when that page is discarded. External top-level links are opened outside the app, while HTTPS subresources can still load.
- Imported HTML fills the display cutout area during capture; the initial file picker continues to use safe insets. Multi-window and large-screen modes keep the current orientation rather than aborting when Android declines an orientation request.
- The picker restores its disabled/in-progress state if the Activity is recreated during a foreground recording; a terminal report missed during Activity recreation is shown once on return.
- Background videos at or below the configured texture limit upload directly from the video element; larger videos continue using a scaled canvas to retain the memory cap.
- The ID3v2.4 parser skips a frame's four-byte Data Length Indicator before reading its payload.
- The Web Audio graph is created and resumed directly from the HTML start-button click before Android permission dialogs appear; playback begins after MediaProjection is ready.
- Audio start timing polls AudioRecord timestamps briefly after the first capture frames become available, then uses the original monotonic start time as an explicit fallback.

## Recording and file safety

- Recording runs in a foreground MediaProjection service with a notification Stop action.
- Video and audio use a shared monotonic timeline.
- The muxer has a bounded pre-start sample queue and reports non-monotonic samples that it drops.
- MP4 files are created under `Movies/HTML2MP4` using MediaStore pending-file semantics. Incomplete files are not published to the gallery.
- Startup cleanup removes only stale unpublished MediaStore rows belonging to this app's output folder.
- Imported HTML is limited to 50 MB and copied to a temporary private directory using bounded streaming I/O.

## Build and releases

The GitHub Actions workflow validates the bundled HTML and JavaScript, runs Android Lint, builds the APK, and publishes the APK plus SHA-256 checksum directly to GitHub Releases.

For an installable, updatable signed Release APK, configure these repository secrets:

- `ANDROID_KEYSTORE_BASE64`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

Use one persistent keystore for every version. Without these secrets, the workflow publishes a debug-signed prerelease APK. Debug APKs signed with different temporary runner keys cannot update one another.

[Open GitHub Releases](https://github.com/Arifbrat/HTML2MP4/releases)
