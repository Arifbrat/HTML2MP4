package com.nova.html2mp4

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import androidx.core.app.NotificationCompat
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

class RecordingService : Service() {
    private var recorder: ScreenAudioRecorder? = null

    companion object {
        const val ACTION_START = "com.nova.html2mp4.action.START"
        const val ACTION_STOP = "com.nova.html2mp4.action.STOP"
        const val ACTION_STATUS = "com.nova.html2mp4.action.STATUS"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_STATE = "state"
        const val EXTRA_MESSAGE = "message"
        private const val CHANNEL_ID = "html2mp4_recording"
        private const val NOTIFICATION_ID = 2207
        @Volatile var isRecording = false
            private set
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> beginRecording(intent)
            ACTION_STOP -> {
                recorder?.requestStop()
                if (recorder == null) stopSelf(startId)
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun beginRecording(intent: Intent) {
        if (recorder != null) return
        createNotificationChannel()
        try {
            val notification = buildNotification("HTML səhifəsi qeydə alınır")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else startForeground(NOTIFICATION_ID, notification)

            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            @Suppress("DEPRECATION")
            val resultData: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                else intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
            if (resultData == null) throw IllegalArgumentException("MediaProjection icazəsi tapılmadı")

            val engine = ScreenAudioRecorder(this, resultCode, resultData,
                onStarted = {
                    isRecording = true
                    sendStatus("recording", "Qeyd gedir")
                    (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                        .notify(NOTIFICATION_ID, buildNotification("HTML görüntüsü və daxili audio qeydə alınır"))
                },
                onFinished = { uri, error ->
                    isRecording = false
                    recorder = null
                    if (error == null && uri != null) sendStatus("stopped", "MP4 hazırdır: Movies/HTML2MP4")
                    else sendStatus("error", error ?: "MP4 yaradılmadı")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                })
            recorder = engine
            engine.start()
        } catch (error: Exception) {
            Log.e("HTML2MP4", "Start failed", error)
            recorder?.abortStart()
            recorder = null
            isRecording = false
            sendStatus("error", "Qeyd başlatmaq olmadı: " + (error.localizedMessage ?: error.javaClass.simpleName))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "HTML2MP4 recording", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("HTML2MP4")
            .setContentText(message)
            .setContentIntent(open)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun sendStatus(state: String, message: String) {
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).apply {
            putExtra(EXTRA_STATE, state)
            putExtra(EXTRA_MESSAGE, message)
        })
    }

    override fun onDestroy() {
        recorder?.requestStop()
        recorder = null
        isRecording = false
        super.onDestroy()
    }
}

private class ScreenAudioRecorder(
    private val context: Context,
    private val resultCode: Int,
    private val resultData: Intent,
    private val onStarted: () -> Unit,
    private val onFinished: (Uri?, String?) -> Unit
) {
    private val stopping = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)
    private val mainHandler = Handler(context.mainLooper)
    private var projection: MediaProjection? = null
    private var display: android.hardware.display.VirtualDisplay? = null
    private var videoCodec: MediaCodec? = null
    private var audioCodec: MediaCodec? = null
    private var playbackCapture: android.media.AudioRecord? = null
    private var videoSurface: Surface? = null
    private var outputUri: Uri? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var muxer: MediaMuxer? = null
    private var coordinator: MuxerCoordinator? = null
    private var workers: CountDownLatch? = null

    fun start() {
        try {
            val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, resultData)
                ?: throw IllegalStateException("MediaProjection sessiyası alınmadı")
            createOutput()
            createEncoders()
            createAudioCapture()

            val dm = context.resources.displayMetrics
            val scale = minOf(1f, 1920f / maxOf(dm.widthPixels, dm.heightPixels).toFloat())
            val width = ((dm.widthPixels * scale).toInt() / 2) * 2
            val height = ((dm.heightPixels * scale).toInt() / 2) * 2
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { requestStop() }
            }, mainHandler)
            display = projection?.createVirtualDisplay(
                "HTML2MP4", width, height, dm.densityDpi,
                android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                videoSurface, null, mainHandler
            ) ?: throw IllegalStateException("VirtualDisplay yaradıla bilmədi")

            playbackCapture?.startRecording()
            workers = CountDownLatch(2)
            onStarted()
            Thread({ drainVideo() }, "html2mp4-video").start()
            Thread({ encodeAudio() }, "html2mp4-audio").start()
        } catch (error: Exception) {
            abortStart()
            throw error
        }
    }

    private fun createOutput() {
        val filename = "HTML2MP4_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, filename)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_MOVIES + "/HTML2MP4")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        outputUri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MP4 üçün fayl yaradıla bilmədi")
        descriptor = context.contentResolver.openFileDescriptor(outputUri!!, "rw")
            ?: throw IllegalStateException("MP4 faylı açıla bilmədi")
        muxer = MediaMuxer(descriptor!!.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        coordinator = MuxerCoordinator(muxer!!)
    }

    private fun createEncoders() {
        val dm = context.resources.displayMetrics
        val scale = minOf(1f, 1920f / maxOf(dm.widthPixels, dm.heightPixels).toFloat())
        val width = ((dm.widthPixels * scale).toInt() / 2) * 2
        val height = ((dm.heightPixels * scale).toInt() / 2) * 2
        val vf = MediaFormat.createVideoFormat("video/avc", width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        videoCodec = MediaCodec.createEncoderByType("video/avc")
        videoCodec!!.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        videoSurface = videoCodec!!.createInputSurface()
        videoCodec!!.start()

        val af = MediaFormat.createAudioFormat("audio/mp4a-latm", SAMPLE_RATE, CHANNELS).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        audioCodec = MediaCodec.createEncoderByType("audio/mp4a-latm")
        audioCodec!!.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        audioCodec!!.start()
    }

    private fun createAudioCapture() {
        val p = projection ?: throw IllegalStateException("MediaProjection yoxdur")
        val config = android.media.AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(android.media.AudioAttributes.USAGE_GAME)
            .addMatchingUsage(android.media.AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = android.media.AudioFormat.Builder()
            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(android.media.AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val min = android.media.AudioRecord.getMinBufferSize(
            SAMPLE_RATE, android.media.AudioFormat.CHANNEL_IN_STEREO,
            android.media.AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(8192)
        // AudioPlaybackCaptureConfiguration is the only source here; no microphone source is selected.
        playbackCapture = android.media.AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(min * 2)
            .setAudioPlaybackCaptureConfig(config)
            .build()
        if (playbackCapture?.state != android.media.AudioRecord.STATE_INITIALIZED) {
            throw IllegalStateException("Daxili audio yazısı başlatılmadı")
        }
    }

    fun requestStop() {
        if (!stopping.compareAndSet(false, true)) return
        try { display?.release() } catch (_: Exception) {}
        try { playbackCapture?.stop() } catch (_: Exception) {}
    }

    fun abortStart() {
        if (!finished.compareAndSet(false, true)) return
        stopping.set(true)
        try { display?.release() } catch (_: Exception) {}
        try { playbackCapture?.stop(); playbackCapture?.release() } catch (_: Exception) {}
        try { videoCodec?.stop(); videoCodec?.release() } catch (_: Exception) {}
        try { audioCodec?.stop(); audioCodec?.release() } catch (_: Exception) {}
        try { videoSurface?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { coordinator?.abort() } catch (_: Exception) {}
        try { descriptor?.close() } catch (_: Exception) {}
        outputUri?.let { try { context.contentResolver.delete(it, null, null) } catch (_: Exception) {} }
    }

    private fun drainVideo() {
        var eos = false
        var signaled = false
        try {
            val info = MediaCodec.BufferInfo()
            while (!eos) {
                if (stopping.get() && !signaled) {
                    try { videoCodec?.signalEndOfInputStream() } catch (_: Exception) {}
                    signaled = true
                }
                val codec = videoCodec ?: break
                val index = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ->
                        coordinator?.onFormat(MuxerCoordinator.VIDEO, codec.outputFormat)
                    index >= 0 -> {
                        val buffer = codec.getOutputBuffer(index)
                        if (buffer != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            coordinator?.write(MuxerCoordinator.VIDEO, buffer, info)
                        }
                        eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(index, false)
                    }
                }
            }
        } catch (error: Exception) {
            Log.e("HTML2MP4", "Video encoder error", error)
        } finally { workerDone() }
    }

    private fun encodeAudio() {
        var frames = 0L
        var inputEos = false
        var outputEos = false
        val pcm = ByteArray(16 * 1024)
        val info = MediaCodec.BufferInfo()
        try {
            val capture = playbackCapture ?: throw IllegalStateException("Daxili audio capture yoxdur")
            val codec = audioCodec ?: throw IllegalStateException("Audio encoder yoxdur")
            while (!outputEos) {
                if (!stopping.get() && !inputEos) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val input = codec.getInputBuffer(inputIndex) ?: continue
                        input.clear()
                        val read = try { capture.read(pcm, 0, minOf(pcm.size, input.remaining()), android.media.AudioRecord.READ_BLOCKING) }
                            catch (_: Exception) { 0 }
                        if (read > 0) {
                            input.put(pcm, 0, read)
                            val frameCount = read / (2 * CHANNELS)
                            val pts = frames * 1_000_000L / SAMPLE_RATE
                            frames += frameCount
                            codec.queueInputBuffer(inputIndex, 0, read, pts, 0)
                        } else codec.queueInputBuffer(inputIndex, 0, 0, frames * 1_000_000L / SAMPLE_RATE, 0)
                    }
                } else if (!inputEos) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        codec.queueInputBuffer(inputIndex, 0, 0, frames * 1_000_000L / SAMPLE_RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEos = true
                    }
                }
                val outputIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ->
                        coordinator?.onFormat(MuxerCoordinator.AUDIO, codec.outputFormat)
                    outputIndex >= 0 -> {
                        val buffer = codec.getOutputBuffer(outputIndex)
                        if (buffer != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            coordinator?.write(MuxerCoordinator.AUDIO, buffer, info)
                        }
                        outputEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
        } catch (error: Exception) {
            Log.e("HTML2MP4", "Audio encoder error", error)
        } finally { workerDone() }
    }

    private fun workerDone() {
        val latch = workers ?: return
        latch.countDown()
        if (latch.count == 0L && finished.compareAndSet(false, true)) finishRecording()
    }

    private fun finishRecording() {
        var failure: String? = null
        try { coordinator?.finish() }
        catch (error: Exception) {
            failure = "MP4 muxer xətası: " + (error.localizedMessage ?: error.javaClass.simpleName)
            Log.e("HTML2MP4", "Muxer finalization error", error)
        }
        try { playbackCapture?.release() } catch (_: Exception) {}
        try { videoCodec?.stop(); videoCodec?.release() } catch (_: Exception) {}
        try { audioCodec?.stop(); audioCodec?.release() } catch (_: Exception) {}
        try { videoSurface?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { descriptor?.close() } catch (_: Exception) {}

        val uri = outputUri
        if (failure == null && uri != null) {
            try {
                context.contentResolver.update(uri, ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }, null, null)
            } catch (error: Exception) {
                failure = "MP4 faylı qalereyada tamamlana bilmədi: " + error.localizedMessage
            }
        } else if (uri != null) {
            try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
        }
        mainHandler.post { onFinished(if (failure == null) uri else null, failure) }
    }

    companion object {
        private const val SAMPLE_RATE = 44_100
        private const val CHANNELS = 2
    }
}

private class MuxerCoordinator(private val muxer: MediaMuxer) {
    private data class Sample(val type: Int, val bytes: ByteArray, val pts: Long, val flags: Int)
    private var videoTrack = -1
    private var audioTrack = -1
    private var started = false
    private var completed = false
    private val waiting = ArrayList<Sample>()

    // Surface-input video PTS can be based on the device's monotonic clock (time since boot).
    // Each track is rebased to its first encoded sample so the MP4 starts near 00:00:00.
    private val firstPtsByTrack = HashMap<Int, Long>()

    @Synchronized fun onFormat(type: Int, format: MediaFormat) {
        if (completed) return
        if (type == VIDEO && videoTrack < 0) videoTrack = muxer.addTrack(format)
        if (type == AUDIO && audioTrack < 0) audioTrack = muxer.addTrack(format)
        if (!started && videoTrack >= 0 && audioTrack >= 0) {
            muxer.start()
            started = true
            waiting.forEach { writeSample(it) }
            waiting.clear()
        }
    }

    @Synchronized fun write(type: Int, source: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (completed || info.size <= 0) return
        val copy = source.duplicate()
        copy.position(info.offset)
        copy.limit(info.offset + info.size)
        val bytes = ByteArray(info.size)
        copy.get(bytes)
        val sample = Sample(type, bytes, info.presentationTimeUs, info.flags)
        if (!started) waiting.add(sample) else writeSample(sample)
    }

    private fun writeSample(sample: Sample) {
        val track = if (sample.type == VIDEO) videoTrack else audioTrack
        if (track < 0) return
        val basePts = firstPtsByTrack.getOrPut(sample.type) { sample.pts }
        val relativePts = (sample.pts - basePts).coerceAtLeast(0L)
        val info = MediaCodec.BufferInfo().apply {
            set(0, sample.bytes.size, relativePts, sample.flags)
        }
        muxer.writeSampleData(track, ByteBuffer.wrap(sample.bytes), info)
    }

    @Synchronized fun finish() {
        if (completed) return
        completed = true
        try {
            if (!started) throw IllegalStateException("Video/audio encoder formatı alınmadı")
            muxer.stop()
        } finally { muxer.release() }
    }

    @Synchronized fun abort() {
        if (completed) return
        completed = true
        waiting.clear()
        muxer.release()
    }

    companion object {
        const val VIDEO = 1
        const val AUDIO = 2
    }
}
