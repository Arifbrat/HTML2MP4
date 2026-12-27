# Development notes

## JavaScript bridge

    AndroidRecorder.startRecording();
    // Start or continue the HTML animation/audio timeline after "recording".
    AndroidRecorder.stopRecording();

The page receives `androidrecorderstatus` events. Internal audio uses AudioPlaybackCapture and can be silent when the audio player disallows capture. The app currently loads one self-contained HTML file; relative companion asset folders are not imported.

## Capture implementation

- The muxer uses a shared monotonic session time base for audio and video.
- The pre-muxer sample queue has a hard memory limit.
- Encoder errors propagate to the final recording result.
- A Stop action is available from the foreground notification.
- The setup panel is hidden before capture; recording remains controllable from the foreground notification.
