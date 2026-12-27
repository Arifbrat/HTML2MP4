package com.nova.html2mp4

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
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
import android.os.Looper
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong
import android.media.AudioTimestamp
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager

class RecordingService : Service() {
    private var recorder: ScreenAudioRecorder? = null
    private val serviceMainHandler = Handler(Looper.getMainLooper())

    companion object {
        const val ACTION_START = "com.nova.html2mp4.action.START"
        const val ACTION_STOP = "com.nova.html2mp4.action.STOP"
        const val ACTION_STATUS = "com.nova.html2mp4.action.STATUS"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_FORMAT = "output_format"
        const val EXTRA_STATE = "state"
        const val EXTRA_MESSAGE = "message"
        private const val CHANNEL_ID = "html2mp4_recording_v4"
        private const val LEGACY_CHANNEL_ID = "html2mp4_recording"
        private const val NOTIFICATION_ID = 2207
        @Volatile var isRecording = false
            private set
        @Volatile var isPreparing = false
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
        if (recorder != null) {
            sendStatus("error", "Qeyd artıq aktivdir")
            return
        }
        createNotificationChannel()
        isPreparing = true
        try {
            setPlaybackCapturePolicy(true)
            val notification = buildNotification("HTML səhifəsi qeydə alınır")
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            @Suppress("DEPRECATION")
            val resultData: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                else intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
            if (resultData == null) throw IllegalArgumentException("MediaProjection icazəsi tapılmadı")

            val engine = ScreenAudioRecorder(this, resultCode, resultData,
                intent.getStringExtra(EXTRA_FORMAT) ?: "916",
                onStarted = { width, height, fps, bitRate ->
                    isPreparing = false
                    isRecording = true
                    val rateText = if (bitRate % 1_000_000 == 0) {
                        "${bitRate / 1_000_000} Mbps"
                    } else {
                        "${"%.1f".format(Locale.US, bitRate / 1_000_000.0)} Mbps"
                    }
                    val status = "Qeyd gedir — ${width}×${height}, ${fps} FPS, $rateText"
                    sendStatus("recording", status)
                    (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                        .notify(NOTIFICATION_ID, buildNotification(status))
                },
                onFinished = { uri, error, measuredFps, maxFrameGapMs, longGapCount ->
                    isRecording = false
                    isPreparing = false
                    recorder = null
                    setPlaybackCapturePolicy(false)
                    if (error == null && uri != null) {
                        val fpsText = if (measuredFps >= 59.5) {
                            "orta ${"%.2f".format(Locale.US, measuredFps)} FPS"
                        } else {
                            "orta ${"%.2f".format(Locale.US, measuredFps)} FPS — 60 FPS hədəfinə çatmadı"
                        }
                        val frameText = if (longGapCount == 0L && maxFrameGapMs <= 25.0) {
                            "kadr axını sabit"
                        } else {
                            "$longGapCount uzun kadr fasiləsi, maksimum ${"%.0f".format(Locale.US, maxFrameGapMs)} ms"
                        }
                        sendStatus("stopped", "MP4 hazırdır — $fpsText; $frameText: Movies/HTML2MP4")
                    } else {
                        sendStatus("error", error ?: "MP4 yaradılmadı")
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                })
            recorder = engine
            Thread({
                try {
                    engine.start()
                } catch (error: Exception) {
                    Log.e("HTML2MP4", "Recorder initialization failed", error)
                    engine.abortStart()
                    serviceMainHandler.post {
                        if (recorder === engine) recorder = null
                        isRecording = false
                        isPreparing = false
                        setPlaybackCapturePolicy(false)
                        val cancelled = engine.wasCancelledDuringStart()
                        val message = if (cancelled) {
                            "Çəkiliş hazırlanarkən dayandırıldı"
                        } else {
                            "Qeyd başlatmaq olmadı: " +
                                (error.localizedMessage ?: error.javaClass.simpleName)
                        }
                        sendStatus(if (cancelled) "stopped" else "error", message)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }, "html2mp4-recorder-init").start()
        } catch (error: Exception) {
            Log.e("HTML2MP4", "Start failed", error)
            recorder?.abortStart()
            recorder = null
            isRecording = false
            isPreparing = false
            setPlaybackCapturePolicy(false)
            sendStatus("error", "Qeyd başlatmaq olmadı: " + (error.localizedMessage ?: error.javaClass.simpleName))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.deleteNotificationChannel(LEGACY_CHANNEL_ID)
        val channel = NotificationChannel(CHANNEL_ID, "HTML2MP4 qeydi", NotificationManager.IMPORTANCE_DEFAULT)
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(message: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val open = PendingIntent.getActivity(this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.html2mp4_notification)
            .setContentTitle("HTML2MP4")
            .setContentText(message)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_media_pause, "Çəkilişi bitir", stopIntent)
            // Keep the stop action in the compact notification controls.
            .setStyle(MediaStyle().setShowActionsInCompactView(0))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
    }

    private fun sendStatus(state: String, message: String) {
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).apply {
            putExtra(EXTRA_STATE, state)
            putExtra(EXTRA_MESSAGE, message)
        })
    }

    private fun setPlaybackCapturePolicy(enabled: Boolean) {
        val manager = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        manager.allowedCapturePolicy = if (enabled) {
            android.media.AudioAttributes.ALLOW_CAPTURE_BY_ALL
        } else {
            android.media.AudioAttributes.ALLOW_CAPTURE_BY_SYSTEM
        }
    }

    override fun onDestroy() {
        val activeRecorder = recorder
        if (activeRecorder != null) {
            activeRecorder.requestStop()
        } else {
            isRecording = false
        }
        isPreparing = false
        isRecording = false
        try { setPlaybackCapturePolicy(false) } catch (_: Exception) {}
        super.onDestroy()
    }
}

private class ScreenAudioRecorder(
    private val context: Context,
    private val resultCode: Int,
    private val resultData: Intent,
    private val requestedFormat: String,
    private val onStarted: (Int, Int, Int, Int) -> Unit,
    private val onFinished: (Uri?, String?, Double, Double, Long) -> Unit
) {
    private val stopping = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)
    private val workerFailure = AtomicReference<Throwable?>(null)
    private val videoSamplesWritten = AtomicLong(0L)
    private val videoFirstPtsUs = AtomicLong(-1L)
    private val videoLastPtsUs = AtomicLong(-1L)
    private val videoMaxFrameGapUs = AtomicLong(0L)
    private val videoLongGapCount = AtomicLong(0L)
    private var sessionBaseUs = 0L
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureFrameRate = 0
    private var captureBitRate = 0
    private var captureDensityDpi = 0
    private var audioStartOffsetUs = 0L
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
            ensureNotStopping()
            createEncoders()
            ensureNotStopping()
            createAudioCapture()
            ensureNotStopping()
            createOutput()
            ensureNotStopping()

            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { requestStop() }
            }, mainHandler)
            sessionBaseUs = System.nanoTime() / 1_000L
            coordinator?.setSessionBaseUs(sessionBaseUs)
            display = projection?.createVirtualDisplay(
                "HTML2MP4", captureWidth, captureHeight, captureDensityDpi,
                android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                videoSurface, null, mainHandler
            ) ?: throw IllegalStateException("VirtualDisplay yaradıla bilmədi")
            ensureNotStopping()

            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("RECORD_AUDIO icazəsi artıq aktiv deyil")
            }
            try {
                val capture = playbackCapture
                    ?: throw IllegalStateException("Daxili audio capture yoxdur")
                capture.startRecording()
                val timestamp = AudioTimestamp()
                audioStartOffsetUs = if (
                    capture.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC) ==
                    android.media.AudioRecord.SUCCESS
                ) {
                    val captureStartUs = timestamp.nanoTime / 1_000L -
                        (timestamp.framePosition * 1_000_000L / SAMPLE_RATE)
                    (captureStartUs - sessionBaseUs).coerceAtLeast(0L)
                } else {
                    (System.nanoTime() / 1_000L - sessionBaseUs).coerceAtLeast(0L)
                }
            } catch (error: SecurityException) {
                throw IllegalStateException("Daxili audio capture icazəsi rədd edildi", error)
            }
            ensureNotStopping()
            workers = CountDownLatch(2)
            onStarted(captureWidth, captureHeight, captureFrameRate, captureBitRate)
            Thread({ drainVideo() }, "html2mp4-video").start()
            Thread({ encodeAudio() }, "html2mp4-audio").start()
        } catch (error: Exception) {
            abortStart()
            throw error
        }
    }

    private fun createOutput() {
        val filename = "HTML2MP4_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + ".mp4"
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
        coordinator = MuxerCoordinator(muxer!!, sessionBaseUs) { pts ->
            videoSamplesWritten.incrementAndGet()
            videoFirstPtsUs.compareAndSet(-1L, pts)
            val previousPts = videoLastPtsUs.getAndSet(pts)
            if (previousPts >= 0L && pts > previousPts) {
                val intervalUs = pts - previousPts
                if (intervalUs > videoMaxFrameGapUs.get()) {
                    videoMaxFrameGapUs.set(intervalUs)
                }
                if (intervalUs > 25_000L) {
                    videoLongGapCount.incrementAndGet()
                }
            }
        }
    }

    private fun createEncoders() {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
        captureDensityDpi = dm.densityDpi

        // TikTok preset: retain exact Full HD dimensions and 60 FPS. Only bitrate
        // and optional codec hints are varied; no silent resolution/FPS downgrade.
        val (width, height) = videoSize(requestedFormat)
        data class EncoderCandidate(
            val info: android.media.MediaCodecInfo,
            val advertisesTarget: Boolean,
            val achievableMaxFps: Double,
            val hardware: Boolean
        )

        val candidates = android.media.MediaCodecList(android.media.MediaCodecList.ALL_CODECS)
            .codecInfos
            .asSequence()
            .filter { info ->
                info.isEncoder &&
                    info.supportedTypes.any { it.equals("video/avc", ignoreCase = true) }
            }
            .map { info ->
                val caps = try {
                    info.getCapabilitiesForType("video/avc").videoCapabilities
                } catch (_: Exception) {
                    null
                }
                val advertisesTarget = try {
                    caps?.areSizeAndRateSupported(width, height, TARGET_FPS.toDouble()) == true
                } catch (_: Exception) {
                    false
                }
                val achievableMaxFps = try {
                    caps?.getAchievableFrameRatesFor(width, height)?.upper ?: 0.0
                } catch (_: Exception) {
                    0.0
                }
                EncoderCandidate(
                    info = info,
                    advertisesTarget = advertisesTarget,
                    achievableMaxFps = achievableMaxFps,
                    hardware = Build.VERSION.SDK_INT >= 29 && info.isHardwareAccelerated
                )
            }
            .sortedWith(
                compareByDescending<EncoderCandidate> { it.hardware }
                    .thenByDescending { it.advertisesTarget }
                    .thenByDescending { it.achievableMaxFps }
            )
            .toList()

        if (candidates.isEmpty()) {
            throw IllegalStateException("Cihazda H.264 video encoder tapılmadı")
        }

        val bitrateOptions = intArrayOf(
            TARGET_VIDEO_BIT_RATE,
            10_000_000,
            8_000_000,
            6_000_000,
            4_000_000,
            3_000_000
        )
        // Vendor codecs differ: try high-profile VBR/CBR, baseline CBR,
        // default profile, and finally mandatory keys only.
        val formatVariants = listOf(
            "high-vbr",
            "high-cbr",
            "baseline-cbr",
            "default-vbr",
            "default-cbr",
            "default-auto",
            "minimal"
        )

        var selectedCodec: MediaCodec? = null
        var selectedSurface: Surface? = null
        var selectedBitRate = 0
        var lastCodecError: Exception? = null
        var selectedCodecName = ""

        for (candidate in candidates) {
            if (selectedCodec != null) break
            val caps = try {
                candidate.info.getCapabilitiesForType("video/avc").videoCapabilities
            } catch (_: Exception) {
                null
            }
            val bitrates = if (caps != null) {
                bitrateOptions.map { caps.bitrateRange.clamp(it) }.distinct().sortedDescending()
            } else {
                bitrateOptions.toList()
            }

            for (bitrate in bitrates) {
                if (selectedCodec != null) break
                for (variant in formatVariants) {
                    var codec: MediaCodec? = null
                    var surface: Surface? = null
                    try {
                        codec = MediaCodec.createByCodecName(candidate.info.name)
                        val format = MediaFormat.createVideoFormat("video/avc", width, height).apply {
                            setInteger(
                                MediaFormat.KEY_COLOR_FORMAT,
                                android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                            )
                            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                            setInteger(MediaFormat.KEY_FRAME_RATE, TARGET_FPS)
                            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)

                            if (variant != "minimal") {
                                setInteger(MediaFormat.KEY_PRIORITY, 0)
                                setLong(
                                    MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER,
                                    1_000_000L / TARGET_FPS
                                )
                                if (Build.VERSION.SDK_INT >= 29) {
                                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                                }
                            }

                            when (variant) {
                                "high-vbr", "high-cbr" -> {
                                    setInteger(
                                        MediaFormat.KEY_PROFILE,
                                        android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
                                    )
                                    setInteger(
                                        MediaFormat.KEY_LEVEL,
                                        android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel42
                                    )
                                }
                                "baseline-cbr" -> {
                                    setInteger(
                                        MediaFormat.KEY_PROFILE,
                                        android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
                                    )
                                    setInteger(
                                        MediaFormat.KEY_LEVEL,
                                        android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel42
                                    )
                                }
                            }

                            when (variant) {
                                "high-vbr", "default-vbr" -> setInteger(
                                    MediaFormat.KEY_BITRATE_MODE,
                                    android.media.MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                                )
                                "high-cbr", "baseline-cbr", "default-cbr" -> setInteger(
                                    MediaFormat.KEY_BITRATE_MODE,
                                    android.media.MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                                )
                            }
                        }

                        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                        surface = codec.createInputSurface()
                        codec.start()

                        selectedCodec = codec
                        selectedSurface = surface
                        selectedBitRate = bitrate
                        selectedCodecName = candidate.info.name
                        Log.i(
                            "HTML2MP4",
                            "Selected $selectedCodecName: \${width}x\${height}, \${TARGET_FPS}fps, " +
                                "\${bitrate}bps, variant=$variant, hardware=\${candidate.hardware}, " +
                                "advertisesTarget=\${candidate.advertisesTarget}"
                        )
                        break
                    } catch (error: Exception) {
                        lastCodecError = error
                        try { surface?.release() } catch (_: Exception) {}
                        try { codec?.stop() } catch (_: Exception) {}
                        try { codec?.release() } catch (_: Exception) {}
                        Log.w(
                            "HTML2MP4",
                            "H.264 encoder rejected \${width}x\${height}@\${TARGET_FPS} at " +
                                "\${bitrate}bps (variant=$variant): \${candidate.info.name}",
                            error
                        )
                    }
                }
            }
        }

        if (selectedCodec == null || selectedSurface == null) {
            val detail = lastCodecError?.localizedMessage
                ?: lastCodecError?.javaClass?.simpleName
                ?: "Uyğun encoder konfiqurasiyası tapılmadı"
            throw IllegalStateException(
                "Cihazda 1080p 60 FPS H.264 konfiqurasiyası başladılmadı. " +
                    "Bütün hardware/software encoder-lər, 12–3 Mbps bitrate və uyğun profil " +
                    "variantları yoxlanıldı; keyfiyyət və FPS səssiz şəkildə aşağı salınmadı. " +
                    "Səbəb: $detail"
            )
        }

        videoCodec = selectedCodec
        videoSurface = selectedSurface
        captureWidth = width
        captureHeight = height
        captureFrameRate = TARGET_FPS
        captureBitRate = selectedBitRate
        Log.i(
            "HTML2MP4",
            "Final capture profile: \${captureWidth}x\${captureHeight}@\${captureFrameRate}, " +
                "\${captureBitRate}bps, encoder=$selectedCodecName"
        )

        createAudioEncoder()
    }

    private fun createAudioEncoder() {
        val format = MediaFormat.createAudioFormat("audio/mp4a-latm", SAMPLE_RATE, CHANNELS).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BIT_RATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        val candidates = android.media.MediaCodecList(android.media.MediaCodecList.ALL_CODECS)
            .codecInfos
            .filter { info ->
                info.isEncoder &&
                    info.supportedTypes.any { it.equals("audio/mp4a-latm", ignoreCase = true) }
            }
            .sortedByDescending { Build.VERSION.SDK_INT >= 29 && it.isHardwareAccelerated }

        if (candidates.isEmpty()) throw IllegalStateException("Cihazda AAC-LC audio encoder tapılmadı")
        var lastError: Exception? = null
        for (candidate in candidates) {
            var codec: MediaCodec? = null
            try {
                codec = MediaCodec.createByCodecName(candidate.name)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                audioCodec = codec
                Log.i("HTML2MP4", "Selected AAC encoder: ${candidate.name}")
                return
            } catch (error: Exception) {
                lastError = error
                try { codec?.stop() } catch (_: Exception) {}
                try { codec?.release() } catch (_: Exception) {}
                Log.w("HTML2MP4", "AAC encoder rejected configuration: ${candidate.name}", error)
            }
        }
        throw IllegalStateException(
            "AAC-LC 48 kHz stereo encoder başladılmadı: " +
                (lastError?.localizedMessage ?: lastError?.javaClass?.simpleName ?: "naməlum xəta")
        )
    }

    private fun videoSize(format: String): Pair<Int, Int> {
        // Output geometry follows the user's selected TikTok aspect ratio,
        // independently of the current physical phone orientation.
        return if (format == "169") VIDEO_HEIGHT to VIDEO_WIDTH else VIDEO_WIDTH to VIDEO_HEIGHT
    }

    private fun createAudioCapture() {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Daxili audio capture üçün RECORD_AUDIO icazəsi tələb olunur")
        }
        val p = projection ?: throw IllegalStateException("MediaProjection yoxdur")
        val config = android.media.AudioPlaybackCaptureConfiguration.Builder(p)
            // Only the player's own media output is recorded, not other apps.
            .addMatchingUid(context.applicationInfo.uid)
            .build()
        val format = android.media.AudioFormat.Builder()
            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(android.media.AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val requiredBuffer = android.media.AudioRecord.getMinBufferSize(
            SAMPLE_RATE, android.media.AudioFormat.CHANNEL_IN_STEREO,
            android.media.AudioFormat.ENCODING_PCM_16BIT
        )
        if (requiredBuffer <= 0) {
            throw IllegalStateException("AudioRecord üçün uyğun bufer ölçüsü tapılmadı: $requiredBuffer")
        }
        val min = requiredBuffer.coerceAtLeast(8192)
        playbackCapture = android.media.AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(min * 2)
            .setAudioPlaybackCaptureConfig(config)
            .build()
        if (playbackCapture?.state != android.media.AudioRecord.STATE_INITIALIZED) {
            throw IllegalStateException("Daxili audio yazısı başlatılmadı")
        }
    }

    fun wasCancelledDuringStart(): Boolean = stopping.get()

    private fun ensureNotStopping() {
        if (stopping.get()) throw IllegalStateException("Çəkiliş hazırlanarkən dayandırıldı")
    }

    fun requestStop() {
        if (!stopping.compareAndSet(false, true)) return
        try { display?.release() } catch (_: Exception) {}
        try { playbackCapture?.stop() } catch (_: Exception) {}
    }

    fun abortStart() {
        if (!finished.compareAndSet(false, true)) return
        stopping.set(true)
        releaseResources(abortMuxer = true)
        outputUri?.let { try { context.contentResolver.delete(it, null, null) } catch (_: Exception) {} }
    }

    private fun releaseCodec(codec: MediaCodec?) {
        if (codec == null) return
        try { codec.stop() } catch (_: Exception) {}
        try { codec.release() } catch (_: Exception) {}
    }

    private fun releaseResources(abortMuxer: Boolean) {
        try { display?.release() } catch (_: Exception) {}
        try { playbackCapture?.stop() } catch (_: Exception) {}
        try { playbackCapture?.release() } catch (_: Exception) {}
        releaseCodec(videoCodec)
        releaseCodec(audioCodec)
        try { videoSurface?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        if (abortMuxer) try { coordinator?.abort() } catch (_: Exception) {}
        try { descriptor?.close() } catch (_: Exception) {}
    }

    private fun drainVideo() {
        var eos = false
        var signaled = false
        var stopStartedAt = 0L
        try {
            val info = MediaCodec.BufferInfo()
            while (!eos) {
                if (stopping.get() && !signaled) {
                    try { videoCodec?.signalEndOfInputStream() }
                    catch (error: Exception) { throw IllegalStateException("Video encoder EOS siqnalı göndərilmədi", error) }
                    signaled = true
                    stopStartedAt = SystemClock.elapsedRealtime()
                }
                if (signaled && SystemClock.elapsedRealtime() - stopStartedAt > 5_000L) {
                    throw IllegalStateException("Video encoder 5 saniyə ərzində dayandırılmadı")
                }
                val codec = videoCodec ?: throw IllegalStateException("Video encoder bağlandı")
                val index = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ->
                        coordinator?.onFormat(MuxerCoordinator.VIDEO, codec.outputFormat)
                    index >= 0 -> {
                        try {
                            val buffer = codec.getOutputBuffer(index)
                            if (buffer != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                coordinator?.write(MuxerCoordinator.VIDEO, buffer, info)
                            }
                            eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        } finally {
                            codec.releaseOutputBuffer(index, false)
                        }
                    }
                }
            }
        } catch (error: Exception) {
            workerFailure.compareAndSet(null, error)
            Log.e("HTML2MP4", "Video encoder error", error)
            requestStop()
        } finally { workerDone() }
    }

    private fun encodeAudio() {
        var frames = 0L
        var pendingRead = 0
        var inputEos = false
        var outputEos = false
        val firstAudioUs = sessionBaseUs + audioStartOffsetUs
        var stopStartedAt = 0L
        val pcm = ByteArray(4 * 1024)
        val info = MediaCodec.BufferInfo()
        try {
            val capture = playbackCapture ?: throw IllegalStateException("Daxili audio capture yoxdur")
            val codec = audioCodec ?: throw IllegalStateException("Audio encoder yoxdur")
            while (!outputEos) {
                if (stopping.get() && stopStartedAt == 0L) {
                    stopStartedAt = SystemClock.elapsedRealtime()
                }
                if (stopStartedAt != 0L && SystemClock.elapsedRealtime() - stopStartedAt > 5_000L) {
                    throw IllegalStateException("Audio encoder 5 saniyə ərzində dayandırılmadı")
                }

                if (!inputEos) {
                    if (pendingRead == 0 && stopping.get()) {
                        // Flush buffered PCM before EOS, preserving the final audio tail.
                        val inputIndex = codec.dequeueInputBuffer(10_000)
                        if (inputIndex >= 0) {
                            val eosPts = firstAudioUs + (frames * 1_000_000L / SAMPLE_RATE)
                            codec.queueInputBuffer(
                                inputIndex, 0, 0, eosPts,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputEos = true
                        }
                    } else {
                        if (pendingRead == 0) {
                            val rawRead = capture.read(
                                pcm, 0, pcm.size,
                                android.media.AudioRecord.READ_NON_BLOCKING
                            )
                            if (rawRead == 0) {
                                // Keep a continuous AAC timeline while the player is silent.
                                val elapsedUs = (
                                    System.nanoTime() / 1_000L - sessionBaseUs
                                ).coerceAtLeast(0L)
                                val elapsedAfterCaptureStart = (
                                    elapsedUs - audioStartOffsetUs
                                ).coerceAtLeast(0L)
                                val targetFrames = elapsedAfterCaptureStart * SAMPLE_RATE / 1_000_000L
                                val silenceFrames = (targetFrames - frames)
                                    .coerceIn(0L, (pcm.size / (2 * CHANNELS)).toLong())
                                    .toInt()
                                if (silenceFrames > 0) {
                                    pendingRead = silenceFrames * 2 * CHANNELS
                                    java.util.Arrays.fill(pcm, 0, pendingRead, 0.toByte())
                                } else {
                                    Thread.sleep(3)
                                }
                            } else if (rawRead < 0) {
                                if (!stopping.get()) {
                                    throw IllegalStateException("AudioRecord oxuma xətası: $rawRead")
                                }
                                // A stop request can interrupt a non-blocking read; send EOS below.
                            } else {
                                // PCM16 stereo frames are four bytes each.
                                pendingRead = rawRead - (rawRead % (2 * CHANNELS))
                            }
                        }

                        if (pendingRead > 0) {
                            val inputIndex = codec.dequeueInputBuffer(10_000)
                            if (inputIndex >= 0) {
                                val input = codec.getInputBuffer(inputIndex)
                                    ?: throw IllegalStateException("Audio encoder input buffer yoxdur")
                                input.clear()
                                val accepted = minOf(pendingRead, input.remaining())
                                val aligned = accepted - (accepted % (2 * CHANNELS))
                                if (aligned > 0) {
                                    input.put(pcm, 0, aligned)
                                    val ptsUs = firstAudioUs + (frames * 1_000_000L / SAMPLE_RATE)
                                    codec.queueInputBuffer(inputIndex, 0, aligned, ptsUs, 0)
                                    frames += aligned / (2 * CHANNELS)
                                    pendingRead -= aligned
                                    if (pendingRead > 0) {
                                        System.arraycopy(pcm, aligned, pcm, 0, pendingRead)
                                    }
                                } else {
                                    codec.queueInputBuffer(
                                        inputIndex, 0, 0,
                                        firstAudioUs + (frames * 1_000_000L / SAMPLE_RATE), 0
                                    )
                                }
                            }
                        }
                    }
                }

                var outputIndex = codec.dequeueOutputBuffer(info, 0)
                while (outputIndex >= 0 || outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        coordinator?.onFormat(MuxerCoordinator.AUDIO, codec.outputFormat)
                    } else {
                        try {
                            val buffer = codec.getOutputBuffer(outputIndex)
                            if (buffer != null && info.size > 0 &&
                                (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                            ) {
                                coordinator?.write(MuxerCoordinator.AUDIO, buffer, info)
                            }
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputEos = true
                            }
                        } finally {
                            codec.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                    if (outputEos) break
                    outputIndex = codec.dequeueOutputBuffer(info, 0)
                }
            }
        } catch (error: Exception) {
            workerFailure.compareAndSet(null, error)
            Log.e("HTML2MP4", "Audio encoder error", error)
            requestStop()
        } finally {
            workerDone()
        }
    }

    private fun workerDone() {
        val latch = workers ?: return
        latch.countDown()
        if (latch.count == 0L && finished.compareAndSet(false, true)) finishRecording()
    }

    private fun finishRecording() {
        var failure: String? = workerFailure.get()?.let {
            "Qeyd zamanı encoder xətası: " + (it.localizedMessage ?: it.javaClass.simpleName)
        }
        try {
            if (failure == null) {
                coordinator?.finish()
                if (videoSamplesWritten.get() <= 0L) {
                    failure = "Video kadrı yazılmadı"
                }
            } else {
                coordinator?.abort()
            }
        } catch (error: Exception) {
            failure = "MP4 muxer xətası: " + (error.localizedMessage ?: error.javaClass.simpleName)
            Log.e("HTML2MP4", "Muxer finalization error", error)
        }
        releaseResources(abortMuxer = false)

        val uri = outputUri
        if (failure == null && uri != null) {
            try {
                val updated = context.contentResolver.update(uri, ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                    put(MediaStore.Video.Media.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                }, null, null)
                if (updated <= 0) throw IllegalStateException("MP4 faylı qalereyada aktivləşdirilmədi")
                context.contentResolver.notifyChange(uri, null)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    context.sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, uri))
                }
            } catch (error: Exception) {
                failure = "MP4 faylı qalereyada tamamlana bilmədi: " + error.localizedMessage
                try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            }
        } else if (uri != null) {
            try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
        }
        val firstPts = videoFirstPtsUs.get()
        val lastPts = videoLastPtsUs.get()
        val sampleCount = videoSamplesWritten.get()
        val measuredFps = if (sampleCount > 1L && firstPts >= 0L && lastPts > firstPts) {
            (sampleCount - 1L) * 1_000_000.0 / (lastPts - firstPts).toDouble()
        } else {
            0.0
        }
        val maxFrameGapMs = videoMaxFrameGapUs.get() / 1_000.0
        val longGapCount = videoLongGapCount.get()
        mainHandler.post {
            onFinished(if (failure == null) uri else null, failure, measuredFps, maxFrameGapMs, longGapCount)
        }
    }

    companion object {
        private const val VIDEO_WIDTH = 1080
        private const val VIDEO_HEIGHT = 1920
        private const val TARGET_FPS = 60
        private const val TARGET_VIDEO_BIT_RATE = 12_000_000
        private const val SAMPLE_RATE = 48_000
        private const val AUDIO_BIT_RATE = 192_000
        private const val CHANNELS = 2
    }
}

private class MuxerCoordinator(
    private val muxer: MediaMuxer,
    @Volatile private var sessionBaseUs: Long,
    private val onVideoSampleWritten: (Long) -> Unit
) {
    private data class Sample(val type: Int, val bytes: ByteArray, val pts: Long, val flags: Int)
    private var videoTrack = -1
    private var audioTrack = -1
    private var started = false
    private var completed = false
    private val waiting = ArrayList<Sample>()
    private var waitingBytes = 0L
    private val lastPtsByTrack = HashMap<Int, Long>()
    private val maxWaitingBytes = 24L * 1024L * 1024L

    @Synchronized fun setSessionBaseUs(value: Long) {
        sessionBaseUs = value
    }

    @Synchronized fun onFormat(type: Int, format: MediaFormat) {
        if (completed) return
        if (type == VIDEO && videoTrack < 0) videoTrack = muxer.addTrack(format)
        if (type == AUDIO && audioTrack < 0) audioTrack = muxer.addTrack(format)
        if (!started && videoTrack >= 0 && audioTrack >= 0) {
            muxer.start()
            started = true
            waiting.sortedBy { it.pts }.forEach { writeSample(it) }
            waiting.clear()
            waitingBytes = 0L
        }
    }

    @Synchronized fun write(type: Int, source: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (completed || info.size <= 0) return
        val relativePts = (info.presentationTimeUs - sessionBaseUs).coerceAtLeast(0L)
        if (!started) {
            if (waitingBytes + info.size > maxWaitingBytes) {
                throw IllegalStateException("Encoder formatı gecikir: gözləmə buferi 24 MB limitini keçdi")
            }
            val copy = source.duplicate()
            copy.position(info.offset)
            copy.limit(info.offset + info.size)
            val bytes = ByteArray(info.size)
            copy.get(bytes)
            waiting.add(Sample(type, bytes, relativePts, info.flags))
            waitingBytes += info.size
            return
        }
        writeDirect(type, source, info, relativePts)
    }

    private fun writeSample(sample: Sample) {
        val track = if (sample.type == VIDEO) videoTrack else audioTrack
        if (track < 0) return
        val previous = lastPtsByTrack[sample.type]
        if (previous != null && sample.pts <= previous) return
        val info = MediaCodec.BufferInfo().apply {
            set(0, sample.bytes.size, sample.pts, sample.flags)
        }
        muxer.writeSampleData(track, ByteBuffer.wrap(sample.bytes), info)
        lastPtsByTrack[sample.type] = sample.pts
        if (sample.type == VIDEO) onVideoSampleWritten(sample.pts)
    }

    private fun writeDirect(type: Int, source: ByteBuffer, sourceInfo: MediaCodec.BufferInfo, pts: Long) {
        val track = if (type == VIDEO) videoTrack else audioTrack
        if (track < 0) return
        val previous = lastPtsByTrack[type]
        if (previous != null && pts <= previous) return
        val buffer = source.duplicate()
        buffer.position(sourceInfo.offset)
        buffer.limit(sourceInfo.offset + sourceInfo.size)
        val info = MediaCodec.BufferInfo().apply {
            set(0, sourceInfo.size, pts, sourceInfo.flags)
        }
        muxer.writeSampleData(track, buffer, info)
        lastPtsByTrack[type] = pts
        if (type == VIDEO) onVideoSampleWritten(pts)
    }

    @Synchronized fun finish() {
        if (completed) return
        completed = true
        try {
            if (!started) throw IllegalStateException("Video/audio encoder formatı alınmadı")
            if (lastPtsByTrack[VIDEO] == null) throw IllegalStateException("Video kadrı yazılmadı")
            if (lastPtsByTrack[AUDIO] == null) throw IllegalStateException("Audio nümunəsi yazılmadı")
            muxer.stop()
        } finally { muxer.release() }
    }

    @Synchronized fun abort() {
        if (completed) return
        completed = true
        waiting.clear()
        waitingBytes = 0L
        muxer.release()
    }

    companion object {
        const val VIDEO = 1
        const val AUDIO = 2
    }
}
