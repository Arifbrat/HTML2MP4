JavaScript bridge:

    AndroidRecorder.startRecording();
    // run HTML animation/audio timeline
    AndroidRecorder.stopRecording();

The page receives `androidrecorderstatus` events. Start the timeline only after event.detail.state equals `recording` if the screen-permission dialog must not cut into the beginning. Internal audio uses AudioPlaybackCapture and can be silent when the audio player disallows capture. The app currently loads one self-contained HTML file; relative companion asset folders are not yet imported.
