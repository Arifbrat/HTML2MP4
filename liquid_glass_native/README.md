# Liquid Glass Music Player — Native Kotlin / OpenGL ES

This is a native Android implementation of the supplied Liquid Glass Music Player. The app runtime does **not** create a WebView, execute JavaScript, load an HTML file, or use a browser engine.

## Native rendering path

- `LiquidGlassGLSurface.kt` is an Android `GLSurfaceView` using OpenGL ES 3.0.
- `app/src/main/assets/shaders/liquid_glass.vert` and `liquid_glass.frag` are the original WebGL2 shader sources extracted from the supplied HTML. The fragment shader asset was verified byte-for-byte against the HTML `FRAG_SRC` string (SHA-256 `a2f5ad4176f98def3f45e5c5f5c9db3c8ee13f941c13f2fc39c1637b7108927a`).
- The native GL surface intentionally uses the same 1.5 maximum drawing-buffer pixel ratio as the HTML renderer and leaves the Android compositor to scale that buffer to the physical display size. The setup panel is shown on first launch, matching the HTML document’s initial visible state.
- Card, album-art and volume-pill rectangles are taken from the laid-out Android Views and mapped into the GL drawing-buffer coordinate space. They are not hard-coded screenshot coordinates.
- Album/background textures use the same 1024-pixel/768-pixel maximum edge limits, mipmaps, mirrored-repeat wrapping and linear filters used by the HTML renderer.
- Kotlin Views draw interactive text, buttons, lyrics and settings. Android `MediaPlayer` handles audio. `LrcParser.kt` parses timed lyric lines.

## Features

- 9:16 / 16:9 player layout.
- Local audio, album art, still-image background and LRC file pickers through Android's Storage Access Framework.
- Arctic blue and album-derived accent modes.
- Playback, pause, seek, previous/next placeholders, volume and mute.
- LRC display, I-04 intro and O-06 outro sequence controls.
- Clip start time with centisecond precision and 15/30/60/full-duration presets.
- Full-screen immersive mode.

## Strict visual comparison

The `test/visual-parity/` directory contains the original HTML reference, HTML baseline screenshot, Android screenshot capture instructions and a PNG comparator. The comparator defaults to zero tolerance and refuses to resize or crop either image.

For a meaningful device test, capture the HTML reference and this native app on the **same Android phone**, at the same screen resolution, display density, orientation, fullscreen mode, media state and animation timestamp. Compare with `--tolerance 0`. Only `strict_pixel_match: true` and `different_pixels: 0` is a strict pass.

## Important verification status

The shader source was verified byte-for-byte and the LRC parser was exercised with timed-line and offset samples. This environment does not include Android SDK / Gradle / an Android emulator or the target phone, so an APK build, native device screenshot, GPU driver validation and HTML-versus-native pixel-diff run have **not** been completed here.

A byte-identical shader source is only one part of a 1:1 screenshot. Android TextView/Paint glyph rasterization, widget drawing, blur and composition, selected fonts, image decoding, texture upload, color management, SurfaceFlinger scaling, and animation timing can still differ from Chromium. Therefore this source is a native GLES port and a testable implementation, not a claim that the final device screenshot already has zero differing pixels.

## Build

Open this directory as an Android Gradle project in Android Studio (or run `gradle :app:assembleDebug` with Android SDK platform 35 and JDK 17 installed).

- Application ID: `com.nova.liquidglass`
- Min SDK: 24
- Target SDK: 35
- Compile SDK: 35
- GLES requirement: OpenGL ES 3.0

No WebView dependency is declared by this project.
