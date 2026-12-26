# HTML2MP4

Android app that renders a self-contained HTML page and records its screen plus eligible internal playback audio into one MP4. HTML controls the recording through AndroidRecorder.startRecording() and AndroidRecorder.stopRecording().

## Build
Pushes to main and manual workflow dispatch build a debug APK. The APK is uploaded as the HTML2MP4-debug artifact in GitHub Actions.

## Notes
Android requires user approval for each MediaProjection session and an ongoing foreground-service notification while recording. Internal playback audio is subject to Android playback-capture policies. The first version supports self-contained HTML (inline CSS/JS and embedded media); importing companion folders is a later step.
