# TikTok LIVE Companion

TikTok LIVE Companion is an independent Android companion app for preparing and managing a TikTok LIVE music stream. It is not an official TikTok product and is not affiliated with TikTok or ByteDance.

## TikTok LIVE features

- Sign in to a TikTok account inside the app and keep the session encrypted on the device.
- Prepare a TikTok LIVE room and publish a standalone generated scene over the room's RTMP stream.
- Play user-selected local audio files as the stream's audio source; the phone microphone and screen capture are not used.
- Manage the live music queue, playback, seeking and next/previous tracks.
- Accept `!play` requests from TikTok LIVE chat against tracks already added to the local queue.
- Show available LIVE events and stream status in the companion interface.

## Build

Requirements: JDK 17, Android SDK for compile SDK 35, and Gradle 8.9.

```bash
python3 scripts/validate_html.py
gradle --no-daemon lintDebug
gradle --no-daemon testDebugUnitTest
gradle --no-daemon assembleDebug
```

The Android application ID is `com.nova.tiktoklivecompanion`. The internal Kotlin source namespace remains `com.nova.html2mp4` to avoid an unnecessary source-package migration.

## Important notes

- TikTok LIVE room creation and RTMP publishing depend on account eligibility and TikTok-side availability.
- `!play` requests can select only tracks the user has imported into the app; this build does not download music from YouTube or Spotify.
- Use only audio that you have permission to stream.
- A successful CI build does not replace testing on a physical Android device.

## Releases

[Open GitHub Releases](https://github.com/Arifbrat/HTML2MP4/releases)
