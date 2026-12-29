package com.nova.html2mp4

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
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
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger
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
        private const val CHANNEL_ID = "html2mp4_recording_v5"
        private const val LEGACY_CHANNEL_ID = "html2mp4_recording"
        private const val NOTIFICATION_ID = 2207
        @Volatile var isRecording = false
            private set
        @Volatile var isPreparing = false
            private set
        @Volatile var lastWebPerf: String = ""
        @Volatile var lastEncoderProfile: String = ""
        @Volatile var lastDisplayRefreshRate: Float = 0f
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
        if (recorder != null || isPreparing || isRecording) {
            Log.w("HTML2MP4", "Duplicate START command ignored")
            return
        }
        createNotificationChannel()
        isPreparing = true
        lastWebPerf = ""
        lastEncoderProfile = ""
        lastDisplayRefreshRate = 0f
        sendStatus("preparing", "Qeyd sistemi hazırlanır")
        try {
            val notification = buildNotification("HTML səhifəsi qeydə alınır")
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            if (resultCode != Activity.RESULT_OK) {
                throw IllegalArgumentException("MediaProjection icazə nəticəsi etibarlı deyil")
            }
            @Suppress("DEPRECATION")
            val resultData: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                else intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
            if (resultData == null) throw IllegalArgumentException("MediaProjection icazəsi tapılmadı")

            val requestedFormat = intent.getStringExtra(EXTRA_FORMAT) ?: "916"
            var recordingStartedAt = 0L
            val engineReference = AtomicReference<ScreenAudioRecorder?>(null)
            val engine = ScreenAudioRecorder(this, resultCode, resultData,
                requestedFormat,
                onStarted = onStarted@{ width, height, fps, bitRate ->
                    val activeEngine = engineReference.get() ?: return@onStarted
                    if (activeEngine.wasCancelledDuringStart() || recorder !== activeEngine) {
                        return@onStarted
                    }
                    isPreparing = false
                    isRecording = true
                    recordingStartedAt = System.currentTimeMillis()
                    val rateText = if (bitRate % 1_000_000 == 0) {
                        "${bitRate / 1_000_000} Mbps"
                    } else {
                        "${"%.1f".format(Locale.US, bitRate / 1_000_000.0)} Mbps"
                    }
                    val status = "Qeyd gedir — ${width}×${height}, ${fps} FPS, $rateText"
                    sendStatus("recording", status)
                    (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                        .notify(NOTIFICATION_ID, buildNotification(status, recordingStartedAt))
                },
                onFinished = { uri, error, measuredFps, maxFrameGapMs, longGapCount,
                               sourceFps, repeatedOutputFrames, unconsumedSourceFrames,
                               videoDropped, audioDropped, audioPeakAmplitude,
                               renderFps, averageEglSwapMs, maxEglSwapMs, slowEglSwapCount,
                               sourceLongGaps, maxSourceGapMs ->
                    isRecording = false
                    isPreparing = false
                    recorder = null
                    if (error == null && uri != null) {
                        val fpsText = if (measuredFps >= 59.5) {
                            "MP4 axını orta ${"%.2f".format(Locale.US, measuredFps)} FPS"
                        } else {
                            "MP4 axını orta ${"%.2f".format(Locale.US, measuredFps)} FPS — 60 FPS hədəfinə çatmadı"
                        }
                        val sourceText = if (sourceFps > 0.0) {
                            "SurfaceTexture giriş callback-ləri orta ${"%.1f".format(Locale.US, sourceFps)}/s"
                        } else {
                            "SurfaceTexture giriş callback statistikası ölçülmədi"
                        }
                        val sourceGapText = if (sourceLongGaps > 0L) {
                            "$sourceLongGaps giriş fasiləsi >25 ms, maksimum ${"%.0f".format(Locale.US, maxSourceGapMs)} ms"
                        } else {
                            "giriş callback fasilələri 25 ms-dən aşağıdır"
                        }
                        val pipelineText = if (renderFps > 0.0) {
                            "EGL çıxışı ${"%.1f".format(Locale.US, renderFps)} FPS, swap orta/maks ${"%.2f".format(Locale.US, averageEglSwapMs)}/${"%.1f".format(Locale.US, maxEglSwapMs)} ms, $slowEglSwapCount swap 16.7 ms-ni keçdi"
                        } else {
                            "EGL swap statistikası ölçülmədi"
                        }
                        val gapText = if (longGapCount == 0L && maxFrameGapMs <= 25.0) {
                            "uzun fasilə yoxdur"
                        } else {
                            "$longGapCount uzun fasilə, maksimum ${"%.0f".format(Locale.US, maxFrameGapMs)} ms"
                        }
                        val audioText = if (audioPeakAmplitude >= 128) {
                            "audio siqnalı aşkarlandı"
                        } else {
                            "audio siqnalı aşkarlanmadı"
                        }
                        val dropText = buildList {
                            if (repeatedOutputFrames > 0L) add("$repeatedOutputFrames təkrarlanan çıxış kadrı")
                            if (unconsumedSourceFrames > 0L) add("$unconsumedSourceFrames qəbul olunmuş, emal olunmamış ekran kadrı")
                            if (videoDropped > 0L || audioDropped > 0L) {
                                add("muxer atdı: video $videoDropped, audio $audioDropped")
                            }
                        }.joinToString("; ")
                        val diagnosticsText = listOfNotNull(
                            lastWebPerf.takeIf { it.isNotBlank() },
                            lastEncoderProfile.takeIf { it.isNotBlank() },
                            if (lastDisplayRefreshRate > 0f) String.format(Locale.US, "ekran %.2f Hz", lastDisplayRefreshRate) else null
                        ).joinToString("; ")
                        val report = listOfNotNull(
                            fpsText, sourceText, sourceGapText, pipelineText, gapText, audioText,
                            diagnosticsText.takeIf { it.isNotBlank() },
                            dropText.takeIf { it.isNotBlank() }
                        ).joinToString("; ")
                        appendRecordingHistory("success", report, uri, recordingStartedAt, requestedFormat)
                        sendStatus("stopped", "MP4 hazırdır — $report; Movies/HTML2MP4")
                    } else {
                        val failure = error ?: "MP4 yaradılmadı"
                        appendRecordingHistory("error", failure, null, recordingStartedAt, requestedFormat)
                        sendStatus("error", failure)
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                })
            engineReference.set(engine)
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
                        val cancelled = engine.wasCancelledDuringStart()
                        val message = if (cancelled) {
                            "Çəkiliş hazırlanarkən dayandırıldı"
                        } else {
                            "Qeyd başlatmaq olmadı: " +
                                (error.localizedMessage ?: error.javaClass.simpleName)
                        }
                        if (!cancelled) {
                            appendRecordingHistory("error", message, null, 0L, requestedFormat)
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
            val message = "Qeyd başlatmaq olmadı: " + (error.localizedMessage ?: error.javaClass.simpleName)
            appendRecordingHistory("error", message, null, 0L, intent.getStringExtra(EXTRA_FORMAT) ?: "916")
            sendStatus("error", message)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.deleteNotificationChannel(LEGACY_CHANNEL_ID)
        manager.deleteNotificationChannel("html2mp4_recording_v4")
        val channel = NotificationChannel(
            CHANNEL_ID,
            "HTML2MP4 · Creator Studio",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Ekran çəkilişinin vəziyyəti və idarəetməsi"
            enableVibration(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(message: String, startedAtMillis: Long = 0L): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val open = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.html2mp4_notification)
            .setContentTitle("HTML2MP4  ·  Ekran qeydi")
            .setContentText(message)
            .setSubText("CREATOR STUDIO")
            .setContentIntent(open)
            .setColor(0xFF7187F6.toInt())
            .setColorized(true)
            .setWhen(if (startedAtMillis > 0L) startedAtMillis else System.currentTimeMillis())
            .setShowWhen(true)
            .setUsesChronometer(startedAtMillis > 0L)
            .addAction(android.R.drawable.ic_media_pause, "Çəkilişi bitir", stopIntent)
            .setStyle(MediaStyle().setShowActionsInCompactView(0))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun appendRecordingHistory(
        state: String,
        message: String,
        uri: Uri?,
        startedAtMillis: Long,
        format: String
    ) {
        try {
            val now = System.currentTimeMillis()
            val started = if (startedAtMillis > 0L) startedAtMillis else now
            val fileName = uri?.let { outputName(it) } ?: "HTML2MP4 qeyd"
            val preferences = getSharedPreferences("html2mp4_history", Context.MODE_PRIVATE)
            val old = try {
                JSONArray(preferences.getString("items", "[]") ?: "[]")
            } catch (_: Exception) {
                JSONArray()
            }
            val updated = JSONArray()
            updated.put(JSONObject()
                .put("timestamp", now)
                .put("startedAt", started)
                .put("durationMs", (now - started).coerceAtLeast(0L))
                .put("state", state)
                .put("message", message)
                .put("uri", uri?.toString() ?: "")
                .put("fileName", fileName)
                .put("format", if (format == "169") "169" else "916"))
            for (index in 0 until minOf(old.length(), 99)) {
                old.optJSONObject(index)?.let { updated.put(it) }
            }
            preferences.edit().putString("items", updated.toString()).apply()
        } catch (error: Exception) {
            Log.w("HTML2MP4", "Recording history could not be saved", error)
        }
    }

    private fun outputName(uri: Uri): String {
        return try {
            contentResolver.query(
                uri,
                arrayOf(MediaStore.Video.Media.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: "HTML2MP4 video"
        } catch (_: Exception) {
            "HTML2MP4 video"
        }
    }

    private fun sendStatus(state: String, message: String) {
        getSharedPreferences("html2mp4_status", Context.MODE_PRIVATE).edit()
            .putString("last_state", state)
            .putString("last_message", message)
            .putBoolean("report_pending", state == "stopped" || state == "error")
            .apply()
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).apply {
            putExtra(EXTRA_STATE, state)
            putExtra(EXTRA_MESSAGE, message)
        })
    }

    override fun onDestroy() {
        val activeRecorder = recorder
        if (activeRecorder != null) {
            // Do not announce completion while codec workers are still draining.
            activeRecorder.requestStop()
        } else {
            isPreparing = false
            isRecording = false
        }
        super.onDestroy()
    }
}

private class ScreenAudioRecorder(
    private val context: Context,
    private val resultCode: Int,
    private val resultData: Intent,
    private val requestedFormat: String,
    private val onStarted: (Int, Int, Int, Int) -> Unit,
    private val onFinished: (Uri?, String?, Double, Double, Long, Double, Long, Long, Long, Long, Int,
        Double, Double, Double, Long, Long, Double) -> Unit
) {
    private val stopping = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)
    private val lifecycleLock = Any()
    private val projectionResizeLock = Any()
    @Volatile private var pendingCapturedSize: Pair<Int, Int>? = null
    private val workerFailure = AtomicReference<Throwable?>(null)
    private val videoSamplesWritten = AtomicLong(0L)
    private val videoFirstPtsUs = AtomicLong(-1L)
    private val videoLastPtsUs = AtomicLong(-1L)
    private val videoMaxFrameGapUs = AtomicLong(0L)
    private val videoLongGapCount = AtomicLong(0L)
    private val videoSamplesDropped = AtomicLong(0L)
    private val audioSamplesDropped = AtomicLong(0L)
    private val audioPeakAmplitude = AtomicInteger(0)
    private var sessionBaseUs = 0L
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureFrameRate = 0
    private var captureBitRate = 0
    private var captureDensityDpi = 0
    @Volatile private var projectionWidth = 0
    @Volatile private var projectionHeight = 0
    @Volatile private var projectionRenderer: ProjectionCropRenderer? = null
    private var audioStartOffsetUs = 0L
    private val mainHandler = Handler(context.mainLooper)
    @Volatile private var projection: MediaProjection? = null
    @Volatile private var display: android.hardware.display.VirtualDisplay? = null
    @Volatile private var videoCodec: MediaCodec? = null
    @Volatile private var audioCodec: MediaCodec? = null
    @Volatile private var playbackCapture: android.media.AudioRecord? = null
    @Volatile private var videoSurface: Surface? = null
    @Volatile private var outputUri: Uri? = null
    @Volatile private var descriptor: ParcelFileDescriptor? = null
    @Volatile private var muxer: MediaMuxer? = null
    @Volatile private var coordinator: MuxerCoordinator? = null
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

                override fun onCapturedContentResize(width: Int, height: Int) {
                    if (Build.VERSION.SDK_INT >= 34) {
                        resizeProjectionSource(width, height)
                    }
                }
            }, mainHandler)
            sessionBaseUs = System.nanoTime() / 1_000L
            coordinator?.setSessionBaseUs(sessionBaseUs)
            val cropRenderer = ProjectionCropRenderer(
                encoderSurface = videoSurface ?: throw IllegalStateException("Video encoder səthi yoxdur"),
                sourceWidth = projectionWidth,
                sourceHeight = projectionHeight,
                outputWidth = captureWidth,
                outputHeight = captureHeight,
                sessionBaseUs = sessionBaseUs,
                onFailure = { error ->
                    workerFailure.compareAndSet(null, error)
                    requestStop()
                }
            )
            projectionRenderer = cropRenderer
            val projectionSurface = cropRenderer.start()
            display = projection?.createVirtualDisplay(
                "HTML2MP4", projectionWidth, projectionHeight, captureDensityDpi,
                android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                projectionSurface, null, mainHandler
            ) ?: throw IllegalStateException("VirtualDisplay yaradıla bilmədi")
            pendingCapturedSize?.let { pending ->
                resizeProjectionSource(pending.first, pending.second)
            }
            ensureNotStopping()

            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("RECORD_AUDIO icazəsi artıq aktiv deyil")
            }
            try {
                val capture = playbackCapture
                    ?: throw IllegalStateException("Daxili audio capture yoxdur")
                // Start the PCM reader immediately after AudioRecord so its small
                // ring buffer is drained while the MediaProjection pipeline settles.
                val audioRecordStartNs = System.nanoTime()
                capture.startRecording()
                audioStartOffsetUs = (audioRecordStartNs / 1_000L - sessionBaseUs).coerceAtLeast(0L)
            } catch (error: SecurityException) {
                throw IllegalStateException("Daxili audio capture icazəsi rədd edildi", error)
            }
            ensureNotStopping()
            workers = CountDownLatch(2)
            Thread({ drainVideo() }, "html2mp4-video").start()
            Thread({ encodeAudio() }, "html2mp4-audio").start()
            // Publish RECORDING only while the stop request has not won the lifecycle race.
            notifyStartedIfActive()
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
        coordinator = MuxerCoordinator(
            muxer!!,
            sessionBaseUs,
            onVideoSampleWritten = { pts ->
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
            },
            onSampleDropped = { type ->
                if (type == MuxerCoordinator.VIDEO) videoSamplesDropped.incrementAndGet()
                else if (type == MuxerCoordinator.AUDIO) audioSamplesDropped.incrementAndGet()
            }
        )
    }

    private fun createEncoders() {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
        captureDensityDpi = dm.densityDpi
        RecordingService.lastDisplayRefreshRate = try {
            (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.refreshRate
        } catch (_: Exception) { 0f }

        // Keep the virtual display's aspect ratio but avoid rendering pixels that
        // the 720p output will discard. Never upscale the source display.
        val (width, height) = videoSize(requestedFormat)
        val displayWidth = dm.widthPixels.coerceAtLeast(2)
        val displayHeight = dm.heightPixels.coerceAtLeast(2)
        val sourceScale = maxOf(
            width.toDouble() / displayWidth.toDouble(),
            height.toDouble() / displayHeight.toDouble()
        ).coerceAtMost(1.0)
        projectionWidth = ((displayWidth * sourceScale + 0.5).toInt().coerceAtLeast(2)).let {
            it + (it % 2)
        }
        projectionHeight = ((displayHeight * sourceScale + 0.5).toInt().coerceAtLeast(2)).let {
            it + (it % 2)
        }
        Log.i("HTML2MP4", "VirtualDisplay source: ${projectionWidth}x${projectionHeight} from ${displayWidth}x${displayHeight}")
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
                    info.isHardwareAccelerated &&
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
            throw IllegalStateException("Cihazda aparat H.264 video encoder tapılmadı")
        }

        val bitrateOptions = intArrayOf(
            TARGET_VIDEO_BIT_RATE,
            5_000_000,
            4_000_000,
            3_000_000,
            2_500_000,
            2_000_000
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
            "minimal-operating",
            "minimal"
        )

        var selectedCodec: MediaCodec? = null
        var selectedSurface: Surface? = null
        var selectedBitRate = 0
        var lastCodecError: Exception? = null
        var selectedCodecName = ""
        var selectedFormatVariant = ""

        for (candidate in candidates) {
            ensureNotStopping()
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
                ensureNotStopping()
                if (selectedCodec != null) break
                for (variant in formatVariants) {
                    ensureNotStopping()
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
                                // Keep the target processing rate in the last fallback
                                // that still supports this optional encoder hint.
                                setInteger(MediaFormat.KEY_OPERATING_RATE, TARGET_FPS)
                            }
                            if (variant != "minimal" && variant != "minimal-operating") {
                                setInteger(MediaFormat.KEY_PRIORITY, 0)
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
                        selectedFormatVariant = variant
                        RecordingService.lastEncoderProfile = String.format(
                            Locale.US, "encoder %s, %s, %.1f Mbps",
                            candidate.info.name, variant, bitrate / 1_000_000.0
                        )
                        Log.i(
                            "HTML2MP4",
                            "Selected $selectedCodecName: ${width}x${height}, ${TARGET_FPS}fps, " +
                                "${bitrate}bps, variant=$variant, hardware=${candidate.hardware}, " +
                                "advertisesTarget=${candidate.advertisesTarget}"
                        )
                        break
                    } catch (error: Exception) {
                        lastCodecError = error
                        try { surface?.release() } catch (_: Exception) {}
                        try { codec?.stop() } catch (_: Exception) {}
                        try { codec?.release() } catch (_: Exception) {}
                        Log.w(
                            "HTML2MP4",
                            "H.264 encoder rejected ${width}x${height}@${TARGET_FPS} at " +
                                "${bitrate}bps (variant=$variant): ${candidate.info.name}",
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
                "Cihazda 720p60 H.264 konfiqurasiyası başladılmadı. " +
                    "Aparat H.264 encoder-ləri, 6–2 Mbps bitrate və uyğun profil " +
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
            "Final capture profile: ${captureWidth}x${captureHeight}@${captureFrameRate}, " +
                "${captureBitRate}bps, encoder=$selectedCodecName"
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
            ensureNotStopping()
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

    private fun scaledProjectionSize(sourceWidth: Int, sourceHeight: Int): Pair<Int, Int> {
        val safeWidth = sourceWidth.coerceAtLeast(2)
        val safeHeight = sourceHeight.coerceAtLeast(2)
        val scale = maxOf(
            captureWidth.toDouble() / safeWidth.toDouble(),
            captureHeight.toDouble() / safeHeight.toDouble()
        ).coerceAtMost(1.0)
        fun evenDimension(value: Double): Int {
            val rounded = (value + 0.5).toInt().coerceAtLeast(2)
            return rounded + (rounded % 2)
        }
        return evenDimension(safeWidth * scale) to evenDimension(safeHeight * scale)
    }

    private fun resizeProjectionSource(sourceWidth: Int, sourceHeight: Int) {
        if (sourceWidth < 2 || sourceHeight < 2 || stopping.get()) return
        synchronized(projectionResizeLock) {
            if (stopping.get()) return
            val targetDisplay = display
            val renderer = projectionRenderer
            if (targetDisplay == null || renderer == null) {
                pendingCapturedSize = sourceWidth to sourceHeight
                return
            }
            pendingCapturedSize = null
            val (newWidth, newHeight) = scaledProjectionSize(sourceWidth, sourceHeight)
            if (newWidth == projectionWidth && newHeight == projectionHeight) return
            projectionWidth = newWidth
            projectionHeight = newHeight
            renderer.resizeSource(newWidth, newHeight)
            try {
                targetDisplay.resize(newWidth, newHeight, captureDensityDpi)
                Log.i("HTML2MP4", "Captured content resized to ${newWidth}x${newHeight}")
            } catch (error: Exception) {
                val failure = IllegalStateException("VirtualDisplay ölçüsü dəyişdirilə bilmədi", error)
                Log.e("HTML2MP4", "VirtualDisplay resize failed", error)
                workerFailure.compareAndSet(null, failure)
                requestStop()
            }
        }
    }

    private fun createAudioCapture() {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Daxili audio capture üçün RECORD_AUDIO icazəsi tələb olunur")
        }
        val p = projection ?: throw IllegalStateException("MediaProjection yoxdur")
        val config = android.media.AudioPlaybackCaptureConfiguration.Builder(p)
            // Capture eligible media/game playback from any app on the recorded display.
            // Android still enforces each source app's playback-capture policy.
            .addMatchingUsage(android.media.AudioAttributes.USAGE_UNKNOWN)
            .addMatchingUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(android.media.AudioAttributes.USAGE_GAME)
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
        val bufferSizeBytes = (min.toLong() * 4L)
            .coerceAtMost(4L * 1024L * 1024L)
            .coerceAtLeast(min.toLong())
            .toInt()
        playbackCapture = android.media.AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSizeBytes)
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

    private fun notifyStartedIfActive() {
        synchronized(lifecycleLock) {
            if (stopping.get()) return
            onStarted(captureWidth, captureHeight, captureFrameRate, captureBitRate)
        }
    }

    fun requestStop() {
        synchronized(lifecycleLock) {
            if (!stopping.compareAndSet(false, true)) return
            projectionRenderer?.stopRendering()
            try { display?.release() } catch (_: Exception) {}
            try { playbackCapture?.stop() } catch (_: Exception) {}
        }
    }

    fun abortStart() {
        val shouldAbort = synchronized(lifecycleLock) {
            if (!finished.compareAndSet(false, true)) {
                false
            } else {
                stopping.set(true)
                true
            }
        }
        if (!shouldAbort) return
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
        try { projectionRenderer?.release() } catch (_: Exception) {}
        projectionRenderer = null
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
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_MORE_FAVORABLE)
        } catch (_: Exception) { }
        var eos = false
        var signaled = false
        var stopStartedAt = 0L
        try {
            val info = MediaCodec.BufferInfo()
            while (!eos) {
                if (stopping.get() && !signaled) {
                    if (projectionRenderer?.hasSubmittedFrame() != true) {
                        throw IllegalStateException("Çəkiliş ilk ekran kadrı encoder-ə ötürülməmiş dayandırıldı")
                    }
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
        var firstAudioUs = sessionBaseUs + audioStartOffsetUs
        var audioTimestampResolved = false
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
                                android.media.AudioRecord.READ_BLOCKING
                            )
                            if (rawRead == 0) {
                                // A blocking read normally returns captured PCM, including silence.
                                // Never synthesize time-based zeroes: queued real PCM may still arrive.
                                Thread.sleep(2L)
                            } else if (rawRead < 0) {
                                if (!stopping.get()) {
                                    throw IllegalStateException("AudioRecord oxuma xətası: $rawRead")
                                }
                                // stop() interrupts a blocking read; the next loop queues encoder EOS.
                            } else {
                                if (!audioTimestampResolved) {
                                    audioTimestampResolved = true
                                    val timestamp = AudioTimestamp()
                                    if (capture.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC) ==
                                        android.media.AudioRecord.SUCCESS && timestamp.framePosition > 0L
                                    ) {
                                        val captureStartUs = timestamp.nanoTime / 1_000L -
                                            (timestamp.framePosition * 1_000_000L / SAMPLE_RATE)
                                        val reportedOffsetUs = captureStartUs - sessionBaseUs
                                        val safeOffsetUs = reportedOffsetUs.coerceIn(0L, 500_000L)
                                        if (reportedOffsetUs != safeOffsetUs) {
                                            Log.w(
                                                "HTML2MP4",
                                                "AudioTimestamp start offset outside sanity window: ${reportedOffsetUs}us"
                                            )
                                        }
                                        firstAudioUs = sessionBaseUs + safeOffsetUs
                                    } else {
                                        Log.w("HTML2MP4", "AudioTimestamp ilk PCM buferində hazır deyil; start vaxtı istifadə olunur")
                                    }
                                }
                                // Track peak PCM16 amplitude to identify an unexpectedly silent capture.
                                var sampleOffset = 0
                                var peak = 0
                                while (sampleOffset + 1 < rawRead) {
                                    val raw = (pcm[sampleOffset].toInt() and 0xff) or
                                        (pcm[sampleOffset + 1].toInt() shl 8)
                                    val amplitude = kotlin.math.abs(raw.toShort().toInt())
                                    if (amplitude > peak) peak = amplitude
                                    sampleOffset += 2
                                }
                                while (true) {
                                    val previousPeak = audioPeakAmplitude.get()
                                    if (peak <= previousPeak || audioPeakAmplitude.compareAndSet(previousPeak, peak)) break
                                }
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
        val renderStats = projectionRenderer?.snapshot() ?: ProjectionCropRenderer.Stats()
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
            onFinished(
                if (failure == null) uri else null, failure, measuredFps, maxFrameGapMs,
                longGapCount, renderStats.sourceFps, renderStats.repeatedOutputFrames,
                renderStats.unconsumedSourceFrames, videoSamplesDropped.get(),
                audioSamplesDropped.get(), audioPeakAmplitude.get(),
                renderStats.renderFps, renderStats.averageEglSwapMs, renderStats.maxEglSwapMs,
                renderStats.slowEglSwapCount, renderStats.sourceLongGaps, renderStats.maxSourceGapMs
            )
        }
    }

    companion object {
        private const val VIDEO_WIDTH = 720
        private const val VIDEO_HEIGHT = 1280
        private const val TARGET_FPS = 60
        private const val TARGET_VIDEO_BIT_RATE = 6_000_000
        private const val SAMPLE_RATE = 48_000
        private const val AUDIO_BIT_RATE = 192_000
        private const val CHANNELS = 2
    }
}


/**
 * Captures the phone's full display into a SurfaceTexture, then center-crops it
 * on the GPU to the exact TikTok output aspect ratio before feeding the H.264
 * encoder. The HTML stage is already centered at 9:16 / 16:9 on tall/wide
 * displays, so this removes the unused outer screen margins instead of
 * shrinking the whole phone screen into the MP4.
 */
@SuppressLint("NewApi")
private class ProjectionCropRenderer(
    private val encoderSurface: Surface,
    private var sourceWidth: Int,
    private var sourceHeight: Int,
    private val outputWidth: Int,
    private val outputHeight: Int,
    private val sessionBaseUs: Long,
    private val onFailure: (Exception) -> Unit
) {
    companion object {
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val OUTPUT_FPS = 60L
        private const val FRAME_INTERVAL_NS = (1_000_000_000L + OUTPUT_FPS - 1L) / OUTPUT_FPS
        private const val DEADLINE_TOLERANCE_NS = 2_000_000L
        private const val FRAME_INTERVAL_MS_NUMERATOR = 1_000L
        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTextureMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uTextureMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """
        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            uniform samplerExternalOES uTexture;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """
        private val VERTICES = floatArrayOf(
            -1f, -1f,
             1f, -1f,
            -1f,  1f,
             1f,  1f
        )
    }

    private val glThread = android.os.HandlerThread("html2mp4-crop-gl").apply { start() }
    private val glHandler = android.os.Handler(glThread.looper)
    // Android 13+ exposes the compositor's FrameTimeline. Use its expected
    // presentation time/deadline (the same scheduling model used by advanced
    // screen recorders); retain the FrameCallback path for Android 10–12.
    private val vsyncFrameCallback = android.view.Choreographer.FrameCallback { frameTimeNanos ->
        onVsyncFrame(frameTimeNanos, frameTimeNanos, Long.MAX_VALUE)
    }
    private val frameTimelineVsyncCallback = android.view.Choreographer.VsyncCallback { frameData ->
        val nowNs = System.nanoTime()
        val targetNs = nextOutputDeadlineNs
        // FrameData can expose several compositor-approved presentation choices.
        // Pick the earliest one that meets our 60 FPS deadline and is still feasible.
        val timeline = frameData.frameTimelines
            .filter { candidate ->
                candidate.deadlineNanos > nowNs &&
                    (targetNs == 0L || candidate.expectedPresentationTimeNanos + DEADLINE_TOLERANCE_NS >= targetNs)
            }
            .minByOrNull { it.expectedPresentationTimeNanos }
            ?: frameData.preferredFrameTimeline
        onVsyncFrame(
            frameData.frameTimeNanos,
            timeline.expectedPresentationTimeNanos,
            timeline.deadlineNanos
        )
    }
    // Keep SurfaceTexture callbacks flowing while the GL thread renders/swaps 720p frames.
    // SurfaceTexture notifications are tiny, latency-sensitive callbacks.
    // Give only this callback thread display priority; EGL and encoder drains
    // retain their balanced scheduling so they do not starve WebView rendering.
    private val frameCallbackThread = android.os.HandlerThread(
        "html2mp4-frame-callback",
        android.os.Process.THREAD_PRIORITY_DISPLAY
    ).apply { start() }
    private val frameCallbackHandler = android.os.Handler(frameCallbackThread.looper)
    private val released = AtomicBoolean(false)
    private val renderFailed = AtomicBoolean(false)
    private val sourceFramesReceived = AtomicLong(0L)
    private val sourceFramesConsumed = AtomicLong(0L)
    private val repeatedOutputFrames = AtomicLong(0L)
    private val firstSourceCallbackNs = AtomicLong(0L)
    private val lastSourceCallbackNs = AtomicLong(0L)
    private val sourceLongGapCount = AtomicLong(0L)
    private val sourceMaxGapNs = AtomicLong(0L)
    private val outputFramesSubmitted = AtomicLong(0L)
    private val firstOutputFrameNs = AtomicLong(0L)
    private val lastOutputFrameNs = AtomicLong(0L)
    private val eglSwapDurationTotalNs = AtomicLong(0L)
    private val eglSwapDurationMaxNs = AtomicLong(0L)
    private val slowEglSwapCount = AtomicLong(0L)

    data class Stats(
        val sourceFps: Double = 0.0,
        val repeatedOutputFrames: Long = 0L,
        val unconsumedSourceFrames: Long = 0L,
        val renderFps: Double = 0.0,
        val averageEglSwapMs: Double = 0.0,
        val maxEglSwapMs: Double = 0.0,
        val slowEglSwapCount: Long = 0L,
        val sourceLongGaps: Long = 0L,
        val maxSourceGapMs: Double = 0.0
    )

    fun snapshot(): Stats {
        val received = sourceFramesReceived.get()
        val consumed = sourceFramesConsumed.get()
        val first = firstSourceCallbackNs.get()
        val last = lastSourceCallbackNs.get()
        val fps = if (received > 1L && first > 0L && last > first) {
            (received - 1L) * 1_000_000_000.0 / (last - first).toDouble()
        } else 0.0
        val outputCount = outputFramesSubmitted.get()
        val outputFirst = firstOutputFrameNs.get()
        val outputLast = lastOutputFrameNs.get()
        val renderFps = if (outputCount > 1L && outputFirst > 0L && outputLast > outputFirst) {
            (outputCount - 1L) * 1_000_000_000.0 / (outputLast - outputFirst).toDouble()
        } else 0.0
        val averageSwapMs = if (outputCount > 0L) {
            eglSwapDurationTotalNs.get() / outputCount.toDouble() / 1_000_000.0
        } else 0.0
        return Stats(
            sourceFps = fps,
            repeatedOutputFrames = repeatedOutputFrames.get(),
            unconsumedSourceFrames = (received - consumed).coerceAtLeast(0L),
            renderFps = renderFps,
            averageEglSwapMs = averageSwapMs,
            maxEglSwapMs = eglSwapDurationMaxNs.get() / 1_000_000.0,
            slowEglSwapCount = slowEglSwapCount.get(),
            sourceLongGaps = sourceLongGapCount.get(),
            maxSourceGapMs = sourceMaxGapNs.get() / 1_000_000.0
        )
    }

    private var eglDisplay: android.opengl.EGLDisplay = android.opengl.EGL14.EGL_NO_DISPLAY
    private var eglContext: android.opengl.EGLContext = android.opengl.EGL14.EGL_NO_CONTEXT
    private var eglWindowSurface: android.opengl.EGLSurface = android.opengl.EGL14.EGL_NO_SURFACE
    private var surfaceTexture: android.graphics.SurfaceTexture? = null
    private var projectionSurface: Surface? = null
    private var textureId = 0
    private var programId = 0
    private var positionLocation = -1
    private var texCoordLocation = -1
    private var textureLocation = -1
    private var textureMatrixLocation = -1
    private var choreographer: android.view.Choreographer? = null
    private val frameLoopStarted = AtomicBoolean(false)
    private var nextOutputDeadlineNs = 0L
    private var lastPresentationNs = 0L
    private var hasRenderedFrame = false
    @Volatile private var hasSubmittedFrame = false
    @Volatile private var renderingStopped = false
    private val frameAvailable = AtomicBoolean(false)
    private val textureMatrix = FloatArray(16)
    private lateinit var vertexBuffer: java.nio.FloatBuffer
    private lateinit var textureBuffer: java.nio.FloatBuffer

    fun start(): Surface {
        val ready = CountDownLatch(1)
        val startupError = AtomicReference<Exception?>(null)
        if (!glHandler.post {
                try {
                    initializeGl()
                } catch (error: Exception) {
                    startupError.set(error)
                } finally {
                    ready.countDown()
                }
            }) {
            throw IllegalStateException("GPU kadr emalı başladılmadı")
        }
        if (!ready.await(8, java.util.concurrent.TimeUnit.SECONDS)) {
            release()
            throw IllegalStateException("GPU kadr emalı 8 saniyə ərzində hazırlanmadı")
        }
        startupError.get()?.let {
            release()
            throw IllegalStateException("Tam ekran kadrı hazırlana bilmədi: " + (it.localizedMessage ?: it.javaClass.simpleName), it)
        }
        return projectionSurface ?: run {
            release()
            throw IllegalStateException("GPU capture səthi yaradılmadı")
        }
    }

    private fun initializeGl() {
        try {
            // Keep EGL responsive but leave scheduling room for the WebView renderer.
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_MORE_FAVORABLE)
        } catch (_: Exception) { }
        // Choreographer must be created on this GL HandlerThread's Looper.
        // This makes encoder submissions follow display VSync instead of a wall-clock timer.
        choreographer = android.view.Choreographer.getInstance()
        require(sourceWidth > 0 && sourceHeight > 0 && outputWidth > 0 && outputHeight > 0) {
            "Ekran ölçüləri düzgün deyil"
        }

        eglDisplay = android.opengl.EGL14.eglGetDisplay(android.opengl.EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == android.opengl.EGL14.EGL_NO_DISPLAY) {
            throw IllegalStateException("EGL display açıla bilmədi")
        }
        val major = IntArray(1)
        val minor = IntArray(1)
        if (!android.opengl.EGL14.eglInitialize(eglDisplay, major, 0, minor, 0)) {
            throw IllegalStateException("EGL başladılmadı: " + eglError())
        }

        val configAttributes = intArrayOf(
            android.opengl.EGL14.EGL_RED_SIZE, 8,
            android.opengl.EGL14.EGL_GREEN_SIZE, 8,
            android.opengl.EGL14.EGL_BLUE_SIZE, 8,
            android.opengl.EGL14.EGL_ALPHA_SIZE, 0,
            android.opengl.EGL14.EGL_RENDERABLE_TYPE, android.opengl.EGL14.EGL_OPENGL_ES2_BIT,
            android.opengl.EGL14.EGL_SURFACE_TYPE, android.opengl.EGL14.EGL_WINDOW_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            android.opengl.EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val configCount = IntArray(1)
        if (!android.opengl.EGL14.eglChooseConfig(
                eglDisplay, configAttributes, 0, configs, 0, configs.size, configCount, 0
            ) || configCount[0] <= 0
        ) {
            throw IllegalStateException("Encoder üçün EGL konfiqurasiyası tapılmadı: " + eglError())
        }
        val config = configs[0] ?: throw IllegalStateException("EGL konfiqurasiyası boşdur")

        eglContext = android.opengl.EGL14.eglCreateContext(
            eglDisplay,
            config,
            android.opengl.EGL14.EGL_NO_CONTEXT,
            intArrayOf(android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, android.opengl.EGL14.EGL_NONE),
            0
        )
        if (eglContext == android.opengl.EGL14.EGL_NO_CONTEXT) {
            throw IllegalStateException("EGL OpenGL ES 2 konteksti yaradıla bilmədi: " + eglError())
        }

        eglWindowSurface = android.opengl.EGL14.eglCreateWindowSurface(
            eglDisplay, config, encoderSurface, intArrayOf(android.opengl.EGL14.EGL_NONE), 0
        )
        if (eglWindowSurface == android.opengl.EGL14.EGL_NO_SURFACE) {
            throw IllegalStateException("Encoder EGL səthi yaradıla bilmədi: " + eglError())
        }
        if (!android.opengl.EGL14.eglMakeCurrent(eglDisplay, eglWindowSurface, eglWindowSurface, eglContext)) {
            throw IllegalStateException("EGL səthi aktivləşdirilmədi: " + eglError())
        }
        // Choreographer handles display VSync. Keep the encoder input-surface swap
        // non-blocking so it does not wait for a second, unrelated VSync.
        if (!android.opengl.EGL14.eglSwapInterval(eglDisplay, 0)) {
            Log.w("HTML2MP4", "EGL swap interval 0 qəbul edilmədi; sürücü standart rejimdə qalacaq: " + eglError())
        }
        android.opengl.GLES20.glDisable(android.opengl.GLES20.GL_BLEND)
        android.opengl.GLES20.glDisable(android.opengl.GLES20.GL_DEPTH_TEST)
        android.opengl.GLES20.glDisable(android.opengl.GLES20.GL_SCISSOR_TEST)

        val ids = IntArray(1)
        android.opengl.GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
        if (textureId == 0) throw IllegalStateException("Xarici GPU teksturası yaradılmadı")
        android.opengl.GLES20.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        android.opengl.GLES20.glTexParameteri(
            android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            android.opengl.GLES20.GL_TEXTURE_MIN_FILTER,
            android.opengl.GLES20.GL_LINEAR
        )
        android.opengl.GLES20.glTexParameteri(
            android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            android.opengl.GLES20.GL_TEXTURE_MAG_FILTER,
            android.opengl.GLES20.GL_LINEAR
        )
        android.opengl.GLES20.glTexParameteri(
            android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            android.opengl.GLES20.GL_TEXTURE_WRAP_S,
            android.opengl.GLES20.GL_CLAMP_TO_EDGE
        )
        android.opengl.GLES20.glTexParameteri(
            android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            android.opengl.GLES20.GL_TEXTURE_WRAP_T,
            android.opengl.GLES20.GL_CLAMP_TO_EDGE
        )

        programId = createProgram()
        positionLocation = android.opengl.GLES20.glGetAttribLocation(programId, "aPosition")
        texCoordLocation = android.opengl.GLES20.glGetAttribLocation(programId, "aTexCoord")
        textureLocation = android.opengl.GLES20.glGetUniformLocation(programId, "uTexture")
        textureMatrixLocation = android.opengl.GLES20.glGetUniformLocation(programId, "uTextureMatrix")
        if (positionLocation < 0 || texCoordLocation < 0 || textureLocation < 0 || textureMatrixLocation < 0) {
            throw IllegalStateException("GPU shader girişləri tapılmadı")
        }

        vertexBuffer = floatBuffer(VERTICES)
        textureBuffer = floatBuffer(createCenterCropTextureCoords())
        android.opengl.GLES20.glViewport(0, 0, outputWidth, outputHeight)
        android.opengl.GLES20.glUseProgram(programId)
        android.opengl.GLES20.glUniform1i(textureLocation, 0)
        // Attribute state is constant; configure it once, not on every frame.
        vertexBuffer.position(0)
        android.opengl.GLES20.glEnableVertexAttribArray(positionLocation)
        android.opengl.GLES20.glVertexAttribPointer(
            positionLocation, 2, android.opengl.GLES20.GL_FLOAT, false, 0, vertexBuffer
        )
        textureBuffer.position(0)
        android.opengl.GLES20.glEnableVertexAttribArray(texCoordLocation)
        android.opengl.GLES20.glVertexAttribPointer(
            texCoordLocation, 2, android.opengl.GLES20.GL_FLOAT, false, 0, textureBuffer
        )

        val texture = android.graphics.SurfaceTexture(textureId)
        texture.setDefaultBufferSize(sourceWidth, sourceHeight)
        texture.setOnFrameAvailableListener({ _ ->
            if (!released.get() && !renderingStopped) {
                val callbackNs = System.nanoTime()
                sourceFramesReceived.incrementAndGet()
                firstSourceCallbackNs.compareAndSet(0L, callbackNs)
                val previousCallbackNs = lastSourceCallbackNs.getAndSet(callbackNs)
                if (previousCallbackNs > 0L && callbackNs > previousCallbackNs) {
                    val callbackGapNs = callbackNs - previousCallbackNs
                    while (true) {
                        val previousMax = sourceMaxGapNs.get()
                        if (callbackGapNs <= previousMax || sourceMaxGapNs.compareAndSet(previousMax, callbackGapNs)) break
                    }
                    if (callbackGapNs > 25_000_000L) sourceLongGapCount.incrementAndGet()
                }
                frameAvailable.set(true)
                if (frameLoopStarted.compareAndSet(false, true)) {
                    // The callback thread only signals input. All EGL work and VSync
                    // scheduling remain serialized on the GL thread.
                    if (!glHandler.post {
                            if (!released.get() && !renderingStopped) {
                                nextOutputDeadlineNs = 0L
                                postNextVsyncCallback()
                            }
                        }
                    ) {
                        frameLoopStarted.set(false)
                    }
                }
            }
        }, frameCallbackHandler)
        surfaceTexture = texture
        projectionSurface = Surface(texture)
    }

    fun resizeSource(width: Int, height: Int) {
        if (width < 2 || height < 2 || released.get()) return
        glHandler.post {
            if (released.get()) return@post
            sourceWidth = width
            sourceHeight = height
            surfaceTexture?.setDefaultBufferSize(width, height)
            if (::textureBuffer.isInitialized && texCoordLocation >= 0) {
                textureBuffer.clear()
                textureBuffer.put(createCenterCropTextureCoords())
                textureBuffer.position(0)
                android.opengl.GLES20.glVertexAttribPointer(
                    texCoordLocation, 2, android.opengl.GLES20.GL_FLOAT, false, 0, textureBuffer
                )
            }
        }
    }

    private fun createCenterCropTextureCoords(): FloatArray {
        val sourceAspect = sourceWidth.toDouble() / sourceHeight.toDouble()
        val outputAspect = outputWidth.toDouble() / outputHeight.toDouble()
        var left = 0f
        var right = 1f
        var top = 0f
        var bottom = 1f

        if (sourceAspect < outputAspect) {
            val visibleHeight = (sourceAspect / outputAspect).toFloat().coerceIn(0f, 1f)
            val margin = (1f - visibleHeight) * 0.5f
            top = margin
            bottom = 1f - margin
        } else if (sourceAspect > outputAspect) {
            val visibleWidth = (outputAspect / sourceAspect).toFloat().coerceIn(0f, 1f)
            val margin = (1f - visibleWidth) * 0.5f
            left = margin
            right = 1f - margin
        }
        return floatArrayOf(
            left, top,
            right, top,
            left, bottom,
            right, bottom
        )
    }

    private fun floatBuffer(values: FloatArray): java.nio.FloatBuffer {
        return java.nio.ByteBuffer.allocateDirect(values.size * 4)
            .order(java.nio.ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(values)
                position(0)
            }
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = android.opengl.GLES20.glCreateShader(type)
        if (shader == 0) throw IllegalStateException("GPU shader yaradılmadı")
        android.opengl.GLES20.glShaderSource(shader, source)
        android.opengl.GLES20.glCompileShader(shader)
        val status = IntArray(1)
        android.opengl.GLES20.glGetShaderiv(shader, android.opengl.GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = android.opengl.GLES20.glGetShaderInfoLog(shader)
            android.opengl.GLES20.glDeleteShader(shader)
            throw IllegalStateException("GPU shader xətası: $log")
        }
        return shader
    }

    private fun createProgram(): Int {
        val vertex = compileShader(android.opengl.GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fragment = compileShader(android.opengl.GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        val program = android.opengl.GLES20.glCreateProgram()
        if (program == 0) throw IllegalStateException("GPU proqramı yaradılmadı")
        android.opengl.GLES20.glAttachShader(program, vertex)
        android.opengl.GLES20.glAttachShader(program, fragment)
        android.opengl.GLES20.glLinkProgram(program)
        android.opengl.GLES20.glDeleteShader(vertex)
        android.opengl.GLES20.glDeleteShader(fragment)
        val status = IntArray(1)
        android.opengl.GLES20.glGetProgramiv(program, android.opengl.GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = android.opengl.GLES20.glGetProgramInfoLog(program)
            android.opengl.GLES20.glDeleteProgram(program)
            throw IllegalStateException("GPU proqramı birləşdirilmədi: $log")
        }
        return program
    }

    /**
     * FrameTimeline is the compositor's authoritative presentation schedule.
     * On Android 13+ use its expected presentation timestamp and deadline instead
     * of guessing from callback arrival time. This keeps 60 FPS encoder PTS aligned
     * with SurfaceFlinger and avoids submitting against an already-missed VSync.
     * Android 10–12 use the compatible FrameCallback fallback.
     */
    private fun postNextVsyncCallback() {
        val scheduler = choreographer ?: return
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            scheduler.postVsyncCallback(frameTimelineVsyncCallback)
        } else {
            scheduler.postFrameCallback(vsyncFrameCallback)
        }
    }

    private fun onVsyncFrame(
        frameTimeNanos: Long,
        expectedPresentationTimeNanos: Long,
        deadlineNanos: Long
    ) {
        if (released.get() || renderingStopped || renderFailed.get()) return
        try {
            val presentationTimeNs = expectedPresentationTimeNanos
                .takeIf { it > 0L } ?: frameTimeNanos
            if (nextOutputDeadlineNs == 0L) {
                nextOutputDeadlineNs = presentationTimeNs
            }
            if (presentationTimeNs + DEADLINE_TOLERANCE_NS >= nextOutputDeadlineNs) {
                // Use the selected timeline unless its deadline has passed. Keep EGL
                // timestamps strictly increasing even if a callback arrives late.
                val safePresentationNs = if (lastPresentationNs > 0L) {
                    maxOf(presentationTimeNs, lastPresentationNs + 1_000_000L)
                } else {
                    presentationTimeNs
                }
                renderFrameAt(safePresentationNs)
                nextOutputDeadlineNs += FRAME_INTERVAL_NS

                // Skip expired output slots; never burst several frames into codec.
                while (nextOutputDeadlineNs <= presentationTimeNs) {
                    nextOutputDeadlineNs += FRAME_INTERVAL_NS
                }
            }
        } catch (error: Exception) {
            if (renderFailed.compareAndSet(false, true)) {
                Log.e("HTML2MP4", "FrameTimeline projection rendering failed", error)
                onFailure(IllegalStateException("Ekran görüntüsü FrameTimeline ilə sinxron emal edilə bilmədi", error))
            }
        } finally {
            if (!released.get() && !renderingStopped && !renderFailed.get()) {
                postNextVsyncCallback()
            }
        }
    }

    private fun renderFrameAt(presentationNs: Long) {
        val texture = surfaceTexture ?: return
        val hasNewSourceFrame = frameAvailable.getAndSet(false)
        if (hasNewSourceFrame) {
            texture.updateTexImage()
            texture.getTransformMatrix(textureMatrix)
            sourceFramesConsumed.incrementAndGet()
            hasRenderedFrame = true
        } else if (hasRenderedFrame) {
            repeatedOutputFrames.incrementAndGet()
        }
        if (!hasRenderedFrame) return

        android.opengl.GLES20.glViewport(0, 0, outputWidth, outputHeight)
        android.opengl.GLES20.glActiveTexture(android.opengl.GLES20.GL_TEXTURE0)
        android.opengl.GLES20.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        android.opengl.GLES20.glUniformMatrix4fv(textureMatrixLocation, 1, false, textureMatrix, 0)
        android.opengl.GLES20.glDrawArrays(android.opengl.GLES20.GL_TRIANGLE_STRIP, 0, 4)

        if (!android.opengl.EGLExt.eglPresentationTimeANDROID(
                eglDisplay, eglWindowSurface, presentationNs
            )
        ) {
            throw IllegalStateException("GPU kadr vaxtı encoder-ə ötürülmədi: " + eglError())
        }

        val swapStartedNs = System.nanoTime()
        if (!android.opengl.EGL14.eglSwapBuffers(eglDisplay, eglWindowSurface)) {
            throw IllegalStateException("GPU kadrı encoder-ə göndərilmədi: " + eglError())
        }
        val swapDurationNs = (System.nanoTime() - swapStartedNs).coerceAtLeast(0L)
        outputFramesSubmitted.incrementAndGet()
        firstOutputFrameNs.compareAndSet(0L, swapStartedNs)
        lastOutputFrameNs.set(System.nanoTime())
        eglSwapDurationTotalNs.addAndGet(swapDurationNs)
        while (true) {
            val previousMax = eglSwapDurationMaxNs.get()
            if (swapDurationNs <= previousMax || eglSwapDurationMaxNs.compareAndSet(previousMax, swapDurationNs)) break
        }
        if (swapDurationNs > FRAME_INTERVAL_NS) slowEglSwapCount.incrementAndGet()
        hasSubmittedFrame = true
        lastPresentationNs = presentationNs
    }

    fun hasSubmittedFrame(): Boolean = hasSubmittedFrame

    fun stopRendering() {
        renderingStopped = true
        glHandler.post {
            try {
                choreographer?.removeFrameCallback(vsyncFrameCallback)
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    choreographer?.removeVsyncCallback(frameTimelineVsyncCallback)
                }
            } catch (_: Exception) {}
        }
    }

    private fun eglError(): String =
        "0x" + Integer.toHexString(android.opengl.EGL14.eglGetError())

    fun release() {
        if (!released.compareAndSet(false, true)) return
        val cleaned = CountDownLatch(1)
        if (glHandler.post {
                try {
                    try {
                        choreographer?.removeFrameCallback(vsyncFrameCallback)
                        if (android.os.Build.VERSION.SDK_INT >= 33) {
                            choreographer?.removeVsyncCallback(frameTimelineVsyncCallback)
                        }
                    } catch (_: Exception) {}
                    choreographer = null
                    surfaceTexture?.setOnFrameAvailableListener(null)
                    try { projectionSurface?.release() } catch (_: Exception) {}
                    projectionSurface = null
                    try { surfaceTexture?.release() } catch (_: Exception) {}
                    surfaceTexture = null

                    if (textureId != 0) {
                        try { android.opengl.GLES20.glDeleteTextures(1, intArrayOf(textureId), 0) } catch (_: Exception) {}
                        textureId = 0
                    }
                    if (programId != 0) {
                        try { android.opengl.GLES20.glDeleteProgram(programId) } catch (_: Exception) {}
                        programId = 0
                    }
                    if (eglDisplay != android.opengl.EGL14.EGL_NO_DISPLAY) {
                        try {
                            android.opengl.EGL14.eglMakeCurrent(
                                eglDisplay,
                                android.opengl.EGL14.EGL_NO_SURFACE,
                                android.opengl.EGL14.EGL_NO_SURFACE,
                                android.opengl.EGL14.EGL_NO_CONTEXT
                            )
                        } catch (_: Exception) {}
                        if (eglWindowSurface != android.opengl.EGL14.EGL_NO_SURFACE) {
                            try { android.opengl.EGL14.eglDestroySurface(eglDisplay, eglWindowSurface) } catch (_: Exception) {}
                            eglWindowSurface = android.opengl.EGL14.EGL_NO_SURFACE
                        }
                        if (eglContext != android.opengl.EGL14.EGL_NO_CONTEXT) {
                            try { android.opengl.EGL14.eglDestroyContext(eglDisplay, eglContext) } catch (_: Exception) {}
                            eglContext = android.opengl.EGL14.EGL_NO_CONTEXT
                        }
                        try { android.opengl.EGL14.eglTerminate(eglDisplay) } catch (_: Exception) {}
                        eglDisplay = android.opengl.EGL14.EGL_NO_DISPLAY
                    }
                } finally {
                    cleaned.countDown()
                }
            }) {
            cleaned.await(3, java.util.concurrent.TimeUnit.SECONDS)
        }
        glThread.quitSafely()
        if (Thread.currentThread() !== glThread) {
            try { glThread.join(1_000L) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        frameCallbackThread.quitSafely()
        if (Thread.currentThread() !== frameCallbackThread) {
            try { frameCallbackThread.join(1_000L) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
    }
}


private class MuxerCoordinator(
    private val muxer: MediaMuxer,
    @Volatile private var sessionBaseUs: Long,
    private val onVideoSampleWritten: (Long) -> Unit,
    private val onSampleDropped: (Int) -> Unit
) {
    private data class Sample(val type: Int, val bytes: ByteArray, val pts: Long, val flags: Int)
    private data class WriteTask(val sample: Sample?)

    private var videoTrack = -1
    private var audioTrack = -1
    private var started = false
    private var completed = false
    private val waiting = ArrayList<Sample>()
    private var waitingBytes = 0L
    private val lastQueuedPtsByTrack = HashMap<Int, Long>()
    private val lastWrittenPtsByTrack = HashMap<Int, Long>()

    // Codec drain threads must never perform filesystem/muxer I/O. A dedicated
    // writer drains copied access units while MediaCodec output buffers are
    // released immediately, preventing muxer latency from backing up EGL swap.
    private val writeQueue = java.util.concurrent.ArrayBlockingQueue<WriteTask>(512)
    private val queuedBytes = AtomicLong(0L)
    private val writerFailure = AtomicReference<Throwable?>(null)
    private val writerThread = Thread({ writerLoop() }, "html2mp4-muxer-writer").apply {
        start()
    }

    @Synchronized fun setSessionBaseUs(value: Long) {
        sessionBaseUs = value
    }

    @Synchronized fun onFormat(type: Int, format: MediaFormat) {
        checkWriter()
        if (completed) return
        if (type == VIDEO && videoTrack < 0) videoTrack = muxer.addTrack(format)
        if (type == AUDIO && audioTrack < 0) audioTrack = muxer.addTrack(format)
        if (!started && videoTrack >= 0 && audioTrack >= 0) {
            muxer.start()
            started = true
            waiting.sortedBy { it.pts }.forEach { enqueue(it) }
            waiting.clear()
            waitingBytes = 0L
        }
    }

    @Synchronized fun write(type: Int, source: ByteBuffer, info: MediaCodec.BufferInfo) {
        checkWriter()
        if (completed || info.size <= 0) return
        val relativePts = (info.presentationTimeUs - sessionBaseUs).coerceAtLeast(0L)
        val previousQueuedPts = lastQueuedPtsByTrack[type]
        if (previousQueuedPts != null && relativePts <= previousQueuedPts) {
            if (type == AUDIO) {
                // Preserve strictly monotonic AAC timestamps without stalling video.
                val adjusted = previousQueuedPts + 1L
                lastQueuedPtsByTrack[type] = adjusted
                enqueueFromBuffer(type, source, info, adjusted)
            } else {
                onSampleDropped(type)
            }
            return
        }
        lastQueuedPtsByTrack[type] = relativePts
        enqueueFromBuffer(type, source, info, relativePts)
    }

    private fun enqueueFromBuffer(type: Int, source: ByteBuffer, info: MediaCodec.BufferInfo, pts: Long) {
        val copy = source.duplicate()
        copy.position(info.offset)
        copy.limit(info.offset + info.size)
        val bytes = ByteArray(info.size)
        copy.get(bytes)
        val sample = Sample(type, bytes, pts, info.flags)
        if (!started) {
            if (waitingBytes + bytes.size > MAX_QUEUED_BYTES) {
                throw IllegalStateException("Encoder formatı gecikir: ilkin gözləmə buferi 16 MB limitini keçdi")
            }
            waiting.add(sample)
            waitingBytes += bytes.size
        } else {
            enqueue(sample)
        }
    }

    private fun enqueue(sample: Sample) {
        checkWriter()
        val total = queuedBytes.addAndGet(sample.bytes.size.toLong())
        if (total > MAX_QUEUED_BYTES) {
            queuedBytes.addAndGet(-sample.bytes.size.toLong())
            throw IllegalStateException("Muxer yazma növbəsi 16 MB limitini keçdi; yaddaşın ləngiməsi aşkarlandı")
        }
        if (!writeQueue.offer(WriteTask(sample))) {
            queuedBytes.addAndGet(-sample.bytes.size.toLong())
            throw IllegalStateException("Muxer yazma növbəsi doldu; MP4 yazma sürəti encoder-dən geri qalır")
        }
    }

    private fun writerLoop() {
        try {
            while (true) {
                val task = writeQueue.take()
                val sample = task.sample ?: break
                try {
                    writeSample(sample)
                } finally {
                    queuedBytes.addAndGet(-sample.bytes.size.toLong())
                }
            }
        } catch (error: Throwable) {
            writerFailure.compareAndSet(null, error)
            writeQueue.clear()
            queuedBytes.set(0L)
            Log.e("HTML2MP4", "Dedicated muxer writer failed", error)
        }
    }

    private fun writeSample(sample: Sample) {
        val track = if (sample.type == VIDEO) videoTrack else audioTrack
        if (track < 0) throw IllegalStateException("Muxer track hazır deyil")
        val previous = lastWrittenPtsByTrack[sample.type]
        if (previous != null && sample.pts <= previous) {
            onSampleDropped(sample.type)
            return
        }
        val info = MediaCodec.BufferInfo().apply {
            set(0, sample.bytes.size, sample.pts, sample.flags)
        }
        muxer.writeSampleData(track, ByteBuffer.wrap(sample.bytes), info)
        lastWrittenPtsByTrack[sample.type] = sample.pts
        if (sample.type == VIDEO) onVideoSampleWritten(sample.pts)
    }

    private fun checkWriter() {
        writerFailure.get()?.let {
            throw IllegalStateException("MP4 yazma axını dayandı", it)
        }
    }

    @Synchronized fun finish() {
        if (completed) return
        completed = true
        checkWriter()
        if (!started) {
            muxer.release()
            throw IllegalStateException("Video/audio encoder formatı alınmadı")
        }
        if (waiting.isNotEmpty()) {
            waiting.sortedBy { it.pts }.forEach { enqueue(it) }
            waiting.clear()
            waitingBytes = 0L
        }
        if (lastWrittenPtsByTrack[VIDEO] == null && writeQueue.isEmpty()) {
            // The writer may still be processing a queued first video frame;
            // the definitive empty-track check happens after it joins below.
        }
        if (!writeQueue.offer(WriteTask(null))) {
            throw IllegalStateException("Muxer bağlanarkən sonlandırma siqnalı növbəyə əlavə edilmədi")
        }
        writerThread.join(10_000L)
        if (writerThread.isAlive) {
            throw IllegalStateException("MP4 yazma axını 10 saniyə ərzində tamamlanmadı")
        }
        checkWriter()
        if (lastWrittenPtsByTrack[VIDEO] == null) {
            muxer.release()
            throw IllegalStateException("Video kadrı yazılmadı")
        }
        if (lastWrittenPtsByTrack[AUDIO] == null) {
            muxer.release()
            throw IllegalStateException("Audio nümunəsi yazılmadı")
        }
        try {
            muxer.stop()
        } finally {
            muxer.release()
        }
    }

    @Synchronized fun abort() {
        if (completed) return
        completed = true
        waiting.clear()
        waitingBytes = 0L
        writeQueue.clear()
        queuedBytes.set(0L)
        writeQueue.offer(WriteTask(null))
        try { writerThread.join(1_500L) } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        muxer.release()
    }

    companion object {
        const val VIDEO = 1
        const val AUDIO = 2
        private const val MAX_QUEUED_BYTES = 16L * 1024L * 1024L
    }
}
