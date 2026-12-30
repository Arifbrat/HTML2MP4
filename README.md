# HTML2MP4 — Native Offline Export Engine

HTML2MP4 is an Android application that creates music-player videos locally on the device. The rendering and encoding pipeline is native Kotlin, Android Canvas, OpenGL ES 3.0, MediaCodec and MediaMuxer. The app does not need a network connection to render or export a video.

## Features

- Import an audio track, optional LRC lyrics, cover art, and image or video background.
- Configure title, artist, clip start and duration, volume, theme, aspect ratio, resolution, intro and outro.
- Preview the composition with the native OpenGL renderer.
- Render a constant-frame-rate 60 FPS H.264 video and AAC-LC audio.
- Keep the audio/video timeline aligned and preserve a silent video tail when the selected clip is longer than the audio.
- Save completed MP4 files to **Movies/HTML2MP4**.
- Cancel an export from the app and its foreground notification.
- Run structural validation, Android Lint and the debug APK build in GitHub Actions.

## Build

Requirements: JDK 17, Android SDK for compile SDK 35, and Gradle 8.9.

```bash
python3 scripts/validate_html.py
gradle --no-daemon lintDebug
gradle --no-daemon testDebugUnitTest
gradle --no-daemon assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Release signing

The release build uses a persistent keystore when `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` are configured. Without these values, the release variant is not configured with a signing key; the CI workflow therefore publishes a debug-signed test APK on the native branch. Keep one keystore across updates intended to install over an existing release.

## Project layout

- `app/src/main/java/com/nova/html2mp4/`: Activity, renderers, timeline, media parsers, audio/video encoders and export service.
- `app/src/main/assets/shaders/`: OpenGL ES shader sources.
- `app/src/main/assets/fonts/`: bundled Inter font files and license.
- `scripts/validate_html.py`: structural and required-marker validation.
- `.github/workflows/`: CI validation, build and release publication.

## Rendering fidelity

The native renderer is being calibrated against the supplied HTML reference. The original `Referans.html` is present at the repository root and is read-only for native-engine work. Matching Chromium screenshots are not committed by default, so pixel-identical output cannot be independently verified until both renderers are captured with identical dimensions, DPR, assets and frozen timestamps. Even with those references, Android GPU, codec, font-rasterizer and color-pipeline differences may remain. A true pixel-diff acceptance run requires the original HTML and screenshots plus exported frames generated with matching dimensions, timestamps, assets and runtime conditions.

## Releases

[Open GitHub Releases](https://github.com/Arifbrat/HTML2MP4/releases)
