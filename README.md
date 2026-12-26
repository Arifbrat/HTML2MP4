# HTML2MP4

Android app that renders an HTML page and records its screen plus eligible internal playback audio into one MP4. HTML controls recording through:

```javascript
AndroidRecorder.startRecording();
// Start or continue the HTML animation/audio timeline here.
AndroidRecorder.stopRecording();
```

## Get the APK

Every successful push to `main` and every manual workflow run builds a debug APK and publishes it directly in the repository's **Releases** section. No Actions artifacts are uploaded or used.

[Open GitHub Releases](https://github.com/Arifbrat/HTML2MP4/releases)

## Recording details

- Video is encoded as H.264 and audio as AAC in an MP4 container.
- The video and audio timestamps are rebased to each track's first sample so the file duration starts at zero rather than the device's uptime.
- Audio uses Android `AudioPlaybackCaptureConfiguration`; the microphone input source is not selected and ambient microphone audio is not recorded.
- Android still requires the `RECORD_AUDIO` permission as a platform prerequisite for playback capture. The app explains this before showing the Android permission prompt.
- Android requires user approval for each MediaProjection session and an ongoing foreground-service notification while recording.
- Internal playback audio is subject to Android playback-capture policies. Some apps may block audio capture.
- The current version supports a self-contained HTML file (inline CSS/JS and embedded media). Importing folders of companion assets is a later enhancement.
