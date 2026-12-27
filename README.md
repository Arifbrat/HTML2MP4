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

- Portrait: **1080 × 1920**, H.264, 60 FPS target.
- Landscape: **1920 × 1080**, H.264, 60 FPS target.
- AAC-LC audio: 48 kHz stereo, 192 kbps.
- Default video bitrate: 12 Mbps. Compatible lower bitrate configurations are tried if an encoder rejects the preferred bitrate.
- Encoder selection prioritizes advertised support for the requested size and frame rate before hardware acceleration.
- SurfaceTexture callbacks are dispatched on a lightweight handler thread separate from the EGL rendering thread, so GPU frame rendering does not block incoming screen-frame notifications.
- The report separates encoded MP4 sample FPS from incoming SurfaceTexture callback rate, repeated output frames, callbacks not consumed by the renderer, and non-monotonic samples dropped by the muxer. A configured 60 FPS encoder is not proof that the display produced 60 unique frames per second.
- The audio report samples captured PCM peak amplitude and warns when no meaningful signal was observed. A non-silent peak is a signal check, not a full audio quality or synchronization test.
- Encoder search checks for cancellation between candidates and configurations.
- Device playback audio is captured through Android AudioPlaybackCapture from eligible media, game and unknown-usage streams across apps; the microphone is not selected. Other apps can still block capture through their own playback-capture policy, and call/notification/system sounds are not guaranteed to be capturable.
- The app enables its own playback-capture policy before creating the WebView so the HTML page's audio can be included as well.
- The app pauses HTML audio/video while permission dialogs are open and restores playback if recording is cancelled or fails.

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
