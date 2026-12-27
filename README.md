# HTML2MP4

Android app that records a self-contained HTML page as an H.264/AAC MP4. It includes the Liquid Glass TikTok player and also supports importing a custom, self-contained HTML file.

## TikTok export profile

- Portrait export: **1080 × 1920**, H.264, **60 FPS target**, AAC-LC audio at 48 kHz stereo.
- Landscape export: **1920 × 1080**, H.264, 60 FPS target, AAC-LC audio at 48 kHz stereo.
- The video encoder is selected by trying the device's H.264 encoders at the requested 60 FPS profile. It first attempts H.264 High Profile / Level 4.2 with VBR, then retries compatible default-profile configurations. The default video bitrate is 12 Mbps; when the encoder rejects that bitrate, the app retries lower bitrates (10, 8, 6, then 4 Mbps) without silently changing the 60 FPS target.
- The app measures the average FPS and long frame intervals of the written video samples, then reports the result after saving. A successful 60 FPS encoder configuration is not a guarantee that a thermally throttled or heavily loaded phone will sustain 60 frames every second; check both the average FPS and frame-gap report after each recording.
- If no encoder accepts 1080p60, the app reports a clear error rather than quietly exporting a 50/30 FPS video as though it were 60 FPS.
- The 9:16 / 16:9 selector controls the actual MP4 canvas and synchronizes the phone orientation with the selected layout. Orientation is locked while recording to prevent a mid-video rotation from breaking the TikTok frame.

## JavaScript controls

The bundled player calls the Android bridge automatically when **Videonu Başlat** is pressed:

```javascript
AndroidRecorder.setOutputFormat("916"); // "916" or "169"
AndroidRecorder.startRecording();
AndroidRecorder.stopRecording();
```

The page receives `androidrecorderstatus` events with `detail.state` values such as `preparing`, `recording`, `stopped`, and `error`.

For custom HTML, call `AndroidRecorder.startRecording()` only after the page has completed its setup, and start the animation/audio timeline when the `recording` status event arrives. The app pauses existing HTML audio/video while Android permission dialogs are shown.

## Audio capture and privacy

- Audio is captured with Android `AudioPlaybackCaptureConfiguration`; the microphone is never selected.
- The capture configuration filters playback to HTML2MP4's own app UID so unrelated apps' audio is not mixed into the exported video.
- Android requires the `RECORD_AUDIO` runtime permission as a platform prerequisite and a fresh MediaProjection confirmation for each recording.
- The app temporarily changes its playback-capture policy while recording so Android can capture the player's audio, then restores the restrictive system-only policy when recording ends. While this temporary policy is active, other apps that have their own playback-capture permission may also be able to capture HTML2MP4's audio.
- Playback capture is subject to Android and WebView audio policies. A media source that blocks capture may produce silence; the app keeps an AAC track in the MP4 and reports the recording result.
- Android requires an ongoing foreground-service notification while recording. The notification has a **Çəkilişi bitir** action. On Android 13+, notification permission must be granted for the notification to appear in the notification drawer.

## HTML import

- The bundled Liquid Glass player is packaged at `app/src/main/assets/index.html`.
- The native start screen offers both the bundled player and a custom HTML file picker.
- Custom HTML is limited to 50 MB, and the limit is enforced while streaming the file into memory even when the file provider does not report its size.
- Each imported HTML page receives a unique local WebView origin. This prevents one imported page from reading another page's DOM storage.
- External WebView navigation and remote subresource requests are blocked. Custom projects must be self-contained (inline CSS/JavaScript and embedded media); companion asset folders and remote CDN libraries are not imported.

## Recording and file safety

- Video and audio timestamps use a shared monotonic session clock.
- The muxer buffers samples only until both encoder formats are available and enforces a memory limit.
- Encoder failures are reported as recording errors; an incomplete MP4 is not reported as successful.
- Videos are written to `Movies/HTML2MP4` using MediaStore pending-file semantics and become visible in the gallery only after successful muxer finalization.
- Startup cleanup removes only stale, unpublished HTML2MP4 MediaStore rows older than 24 hours. It does not delete app-private files or caches.
- The HTML player hides the setup dialog before capture begins, limits large media/LRC imports, pauses while hidden, caps its WebGL render loop at 60 updates per second, and refreshes background-video textures up to 1280 pixels without regenerating mipmaps on every frame.

## Build and releases

The workflow runs the HTML/JavaScript validator, Android Lint, and an APK build on every push to `main`.

To publish an installable, updatable signed Release APK, configure these GitHub Actions repository secrets:

- `ANDROID_KEYSTORE_BASE64`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

Use one persistent keystore for every version. Do not generate a new key for each build, or Android will reject in-place updates.

When the signing secrets are present, the workflow builds and publishes a signed Release APK under the repository's **Releases** section. When they are not present, the workflow publishes a debug-signed APK as a 30-day Actions artifact instead of creating an unstable, non-updatable Release. The app's `versionCode` and `versionName` are generated from the GitHub Actions run number.

[Open GitHub Releases](https://github.com/Arifbrat/HTML2MP4/releases)
