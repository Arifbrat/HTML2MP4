# HTML2MP4

Android app that renders a self-contained HTML page and records the screen plus eligible internal playback audio into one MP4.

## JavaScript controls

```javascript
AndroidRecorder.startRecording();
// Start or continue the HTML animation/audio timeline after the "recording" status event.
AndroidRecorder.stopRecording();
```

The page receives `androidrecorderstatus` events with `detail.state` values such as `recording`, `stopped`, and `error`.

## Get the APK

Every successful push to `main` and every manual workflow run builds an APK and publishes it directly in the repository's **Releases** section. No Actions artifacts are uploaded or used.

[Open GitHub Releases](https://github.com/Arifbrat/HTML2MP4/releases)

## Recording details

- Video is encoded as H.264 and audio as AAC in an MP4 container.
- Video and audio timestamps use a shared monotonic session clock to preserve their relative start times.
- The muxer buffers samples only until both encoder formats are available and enforces a memory limit.
- Encoder failures are reported as recording errors; an incomplete MP4 is not reported as successful.
- Audio uses Android `AudioPlaybackCaptureConfiguration`; the microphone input source is not selected and ambient microphone audio is not recorded.
- Android requires the `RECORD_AUDIO` runtime permission as a platform prerequisite for playback capture. The app requests it automatically when recording first needs audio; Android displays its own permission prompt.
- Android requires user approval for each MediaProjection session and an ongoing foreground-service notification while recording. The notification includes a Stop action.
- Internal playback audio is subject to Android playback-capture policies. Some apps may block audio capture.
- The orientation switch changes between portrait and landscape while idle; it is hidden while recording.
- The current version supports a self-contained HTML file (inline CSS/JS and embedded media). Importing folders of companion assets is a later enhancement.
- The app blocks external WebView navigation and remote subresource loads because the current import flow is designed for self-contained HTML.

## Build

The workflow currently publishes the debug variant. A properly signed release build requires a persistent signing key; do not generate a new key for each build because that would prevent seamless app updates.
