package com.nova.html2mp4

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.content.pm.PackageManager
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.text.method.DigitsKeyListener
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.UUID
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : androidx.activity.ComponentActivity() {
    private lateinit var root: LinearLayout
    private lateinit var pageHost: FrameLayout
    private lateinit var progressBox: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var progressDetail: TextView
    private var previewFrame: AspectFrameLayout? = null
    private var previewSurface: GLSurfaceView? = null
    private var previewRenderer: PreviewRenderer? = null
    private var homeScrollContent: LinearLayout? = null
    private var homePage: View? = null
    private var filesPage: View? = null
    private var reportCard: LinearLayout? = null
    private var reportText: TextView? = null
    private var reportOpenButton: Button? = null
    private var previewErrorLabel: TextView? = null
    private var liveSummary: TextView? = null
    private var startButton: Button? = null
    private var lrcStatus: TextView? = null
    private var audioLabel: TextView? = null
    private var coverLabel: TextView? = null
    private var bgLabel: TextView? = null
    private var startEdit: EditText? = null
    private var durationEdit: EditText? = null
    private var titleEdit: EditText? = null
    private var artistEdit: EditText? = null
    private var handleEdit: EditText? = null
    private var buttonEdit: EditText? = null
    private var doneButtonEdit: EditText? = null
    private var ctaEdit: EditText? = null
    private var volumeBar: SeekBar? = null
    private var seekPreview: SeekBar? = null
    private var currentPosition: TextView? = null
    private var introSwitch: Switch? = null
    private var outroSwitch: Switch? = null

    @Volatile private var audioUri: Uri? = null
    @Volatile private var coverUri: Uri? = null
    @Volatile private var bgUri: Uri? = null
    @Volatile private var lrcUri: Uri? = null
    private var bgIsVideo = false
    private var coverCleared = false
    private var selectedDuration = 30.0
    private var themeMode = ThemeMode.ARCTIC
    private var formatMode = VideoFormatMode.PORTRAIT_916
    private var resolution = ExportResolution.HD_720
    private var previewTimeSec = 0.0
    private var previewPlaying = false
    private var previewAudioComplete = false
    private var userSeekingPreview = false
    private var previewAudioPrepared = false
    private var previewRecoveryAttempts = 0
    private var previewPreparing = false
    private var previewPrepareGeneration = 0
    private var previewStartPending = false
    private var previewPlaybackConfirmedAt = 0L
    private var previewRecoveryRunnable: Runnable? = null
    private var userEditedTitle = false
    private var userEditedArtist = false
    private var applyingTrackMetadata = false
    private data class PreparedSelection(
        val id3: Id3Metadata? = null,
        val bitmap: Bitmap? = null,
        val isVideo: Boolean = false,
        val lyrics: List<LyricLine> = emptyList(),
        val musicNoteMarkers: List<Double> = emptyList()
    )
    private var previewSurfaceActive = false
    @Volatile private var isResumedState = false
    @Volatile private var previewErrorVisible = false
    private var activeTab = TAB_HOME
    private var mediaPlayer: MediaPlayer? = null
    @Volatile private var previewTrackDurationSec = 0.0
    @Volatile private var previewDurationCacheSec = Double.NaN
    @Volatile private var previewClipStartCacheSec = 0.0
    @Volatile private var previewTickConfig: ExportConfig? = null
    private var previewStartRealtime = 0L
    private var previewStartOffset = 0.0
    private var previewTrackStartOffsetSec = 0.0
    private var listenOnlyMode = false
    private var repeatStepActive = false
    private var previewSeekOverrideUntilRealtime = 0L
    private var coverBitmap: Bitmap? = null
    private var bgBitmap: Bitmap? = null
    private var lyrics: List<LyricLine> = emptyList()
    private var lrcMusicNoteMarkers: List<Double> = emptyList()
    private var latestReport = ""
    private var latestExportUri: Uri? = null
    private var receiverRegistered = false
    private var startupFailed = false
    private val handler = Handler(Looper.getMainLooper())

    private fun setPreviewErrorVisibility(visible: Boolean, message: String? = null) {
        val visibilityChanged = previewErrorVisible != visible
        if (visibilityChanged) previewErrorVisible = visible
        if (!visibilityChanged && !(visible && message != null)) return
        handler.post {
            previewErrorLabel?.let { label ->
                if (visible && message != null) label.text = message
                label.visibility = if (visible) View.VISIBLE else View.GONE
            }
        }
    }
    private val audioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private var audioFocusRequest: AudioFocusRequest? = null
    private var audioFocusHeld = false
    private var noisyReceiverRegistered = false
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        ) pausePreview()
    }
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) pausePreview()
        }
    }
    private val cleanupExecutor = Executors.newSingleThreadExecutor()
    private val mediaIoExecutor = Executors.newFixedThreadPool(2)
    private val audioAnalysisExecutor = Executors.newSingleThreadExecutor()
    private val mediaImportExecutor = ThreadPoolExecutor(
        2, 2, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(8)
    )
    private val stateSaveRunnable = Runnable { persistStateNow() }
    private var pendingAudioFeatureRequest: Triple<Uri, Double, Double>? = null
    private val audioFeatureDebounceRunnable = Runnable {
        val request = pendingAudioFeatureRequest ?: return@Runnable
        val renderer = previewRenderer ?: return@Runnable
        if (renderer.needsAudioFeatures(request.first, request.second, request.third, previewTrackDurationSec)) {
            renderer.loadAudioFeatures(request.first, request.second, request.third, previewTrackDurationSec)
        }
    }
    private var visualPickerLauncher: ActivityResultLauncher<PickVisualMediaRequest>? = null
    private var audioPickerLauncher: ActivityResultLauncher<Array<String>>? = null
    private var lrcPickerLauncher: ActivityResultLauncher<Array<String>>? = null
    private var notificationPermissionLauncher: ActivityResultLauncher<String>? = null
    private val mediaImportRepository by lazy { MediaImportRepository(this) }
    private val mediaImportLock = Any()
    private val activeRepeatCallbacks = mutableSetOf<Runnable>()
    private val mediaImportsInProgress = mutableSetOf<String>()
    private val recentMediaImports = mutableMapOf<String, Long>()
    private val mediaImportGeneration = mutableMapOf<Int, Long>()
    private var pendingVisualRequest = PICK_COVER
    private var exportVideoReleaseTimeout: Runnable? = null
    private val preferences by lazy { getSharedPreferences(PREFS_NAME, MODE_PRIVATE) }

    private val previewTick = object : Runnable {
        override fun run() {
            if (!previewPlaying) return
            val now = SystemClock.elapsedRealtime()
            if (previewStartPending && mediaPlayer?.isPlaying == true) {
                if (previewPlaybackConfirmedAt == 0L) {
                    previewPlaybackConfirmedAt = now
                } else if (now - previewPlaybackConfirmedAt >= 1500L) {
                    previewRecoveryAttempts = 0
                    previewPlaybackConfirmedAt = now
                }
            }
            val player = mediaPlayer
            val mediaPositionSec = if (now >= previewSeekOverrideUntilRealtime && player?.isPlaying == true) {
                runCatching { player.currentPosition / 1000.0 - previewTrackStartOffsetSec }.getOrNull()
            } else null
            val validMediaPositionSec = mediaPositionSec?.takeIf { it.isFinite() }?.coerceAtLeast(0.0)
            if (!userSeekingPreview) {
                if (validMediaPositionSec != null) {
                    previewTimeSec = validMediaPositionSec
                    previewStartOffset = previewTimeSec
                    previewStartRealtime = now
                } else {
                    previewTimeSec = previewStartOffset + (now - previewStartRealtime) / 1000.0
                }
            }
            val previewDuration = previewDurationCacheSec.takeIf { it.isFinite() }
                ?: computePreviewDurationSec()
            if (previewAudioPrepared && previewTrackDurationSec > 0.0) {
                val gain = if (listenOnlyMode) {
                    // Listen-only playback is independent of the export timeline's fade envelope.
                    readVolume()
                } else {
                    runCatching {
                        val tickConfig = previewTickConfig ?: buildConfig(false).also { previewTickConfig = it }
                        ExactTimeline(tickConfig, previewTrackDurationSec).audioGainAt(previewTimeSec)
                    }.getOrDefault(readVolume())
                }
                runCatching { mediaPlayer?.setVolume(gain, gain) }
            }
            updateSeekBounds(previewDuration)
            val seek = seekPreview
            if (seek != null && !userSeekingPreview) {
                seek.progress = (previewTimeSec * 100.0).toInt().coerceIn(0, seek.max)
            }
            val trackEndReached = previewTrackDurationSec > 0.0 &&
                previewClipStartCacheSec + previewTimeSec >= previewTrackDurationSec - 0.001
            if (trackEndReached) {
                runCatching { mediaPlayer?.setVolume(0f, 0f) }
                runCatching { mediaPlayer?.pause() }
                previewAudioComplete = true
                listenOnlyMode = false
                previewRenderer?.setSuppressFx(false)
            }
            currentPosition?.setText(formatTime(previewTimeSec))
            previewRenderer?.updateTime(previewTimeSec, true)
            if (previewDuration > 0.0 && previewTimeSec >= previewDuration) {
                stopPreview()
            } else {
                handler.postDelayed(this, 33L)
            }
        }
    }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.getStringExtra(ExportService.EXTRA_STATE)) {
                ExportService.STATE_PROGRESS -> {
                    val done = intent.getIntExtra(ExportService.EXTRA_COMPLETED, 0)
                    val total = intent.getIntExtra(ExportService.EXTRA_TOTAL, 0)
                    progressBar.progress = if (total > 0) done * 100 / total else 0
                    progressText.text = progressBar.progress.toString() + "%"
                    val detail = intent.getStringExtra(ExportService.EXTRA_MESSAGE) ?: ""
                    val elapsed = intent.getLongExtra(ExportService.EXTRA_ELAPSED, 0L)
                    val eta = intent.getLongExtra(ExportService.EXTRA_ETA, -1L)
                    progressDetail.text = buildString {
                        append(detail)
                        append("\nKeçən vaxt: ").append(formatDuration(elapsed))
                        append(" · Təxmini qalan: ").append(if (eta >= 0L) formatDuration(eta) else "hesablanır")
                    }
                    showProgress(true)
                }
                ExportService.STATE_CANCELLING -> progressDetail.text = "Ləğv edilir…"
                ExportService.STATE_CANCELLED -> {
                    showProgress(false)
                    cleanupSelectedMedia()
                    latestReport = "İxrac ləğv edildi."
                    updateHomeReportCard()
                    toast(latestReport)
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                ExportService.STATE_DONE -> {
                    showProgress(false)
                    cleanupSelectedMedia()
                    progressBar.progress = 100
                    latestReport = intent.getStringExtra(ExportService.EXTRA_MESSAGE) ?: "İxrac tamamlandı."
                    val uri = intent.getStringExtra(ExportService.EXTRA_URI)
                    latestExportUri = uri?.let { Uri.parse(it) }
                    if (uri != null) preferences.edit().putString("report:" + uri, latestReport).apply()
                    updateHomeReportCard()
                    preferences.edit().putString("latestReport", latestReport)
                        .putString("export_state", ExportService.STATE_DONE)
                        .apply()
                    toast("MP4 hazırdır.")
                    if (activeTab == TAB_FILES) renderFiles(forceRefresh = true)
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                ExportService.STATE_FAILED -> {
                    showProgress(false)
                    cleanupSelectedMedia()
                    latestReport = intent.getStringExtra(ExportService.EXTRA_MESSAGE) ?: "Naməlum ixrac xətası."
                    updateHomeReportCard()
                    preferences.edit().putString("latestReport", latestReport).apply()
                    toast("İxrac alınmadı: " + latestReport)
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
    }

    private inner class AspectFrameLayout(context: Context) : FrameLayout(context) {
        var aspectRatio: Float = 9f / 16f
            set(value) {
                if (field != value) {
                    field = value
                    requestLayout()
                }
            }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val widthSize = MeasureSpec.getSize(widthMeasureSpec)
            val widthMode = MeasureSpec.getMode(widthMeasureSpec)
            if (widthMode != MeasureSpec.UNSPECIFIED && widthSize > 0 && aspectRatio > 0f) {
                val targetHeight = (widthSize / aspectRatio).roundToInt().coerceAtLeast(1)
                super.onMeasure(
                    MeasureSpec.makeMeasureSpec(widthSize, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(targetHeight, MeasureSpec.EXACTLY)
                )
            } else {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
            visualPickerLauncher = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
                uri?.let { importPickedUri(it, pendingVisualRequest) }
            }
            audioPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                uri?.let { importPickedUri(it, PICK_AUDIO) }
            }
            lrcPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                uri?.let { importPickedUri(it, PICK_LRC) }
            }
            notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
            restoreState()
            cleanupSelectedMedia()
            buildShell()
            renderHome()
            if (ExportService.isExporting) {
                showProgress(true)
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher?.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } catch (error: Throwable) {
            startupFailed = true
            Log.e("HTML2MP4", "Activity startup failed", error)
            val message = buildString {
                append("Tətbiq başlanarkən xəta baş verdi.\n\n")
                append(error.javaClass.simpleName)
                error.message?.takeIf { it.isNotBlank() }?.let { append(": ").append(it) }
            }
            setContentView(ScrollView(this).apply {
                setBackgroundColor(Color.rgb(5, 8, 15))
                addView(TextView(this@MainActivity).apply {
                    text = message
                    textSize = 15f
                    setTextColor(Color.WHITE)
                    setPadding(dp(24), dp(32), dp(24), dp(24))
                })
            })
        }
    }

    override fun onResume() {
        super.onResume()
        isResumedState = true
        if (startupFailed) return
        if (activeTab == TAB_HOME) resumePreviewSurface()
        if (!receiverRegistered) {
            val filter = IntentFilter(ExportService.ACTION_STATUS)
            ContextCompat.registerReceiver(
                this,
                statusReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }
        if (restoreExportStatus()) {
            updateHomeReportCard()
            if (activeTab == TAB_FILES) renderFiles(forceRefresh = true)
        }
    }

    override fun onPause() {
        isResumedState = false
        activeRepeatCallbacks.forEach { handler.removeCallbacks(it) }
        activeRepeatCallbacks.clear()
        repeatStepActive = false
        handler.removeCallbacks(stateSaveRunnable)
        handler.removeCallbacks(audioFeatureDebounceRunnable)
        persistStateNow()
        pausePreview()
        pausePreviewSurface()
        if (receiverRegistered) {
            runCatching { unregisterReceiver(statusReceiver) }
            receiverRegistered = false
        }
        super.onPause()
    }

    override fun onDestroy() {
        exportVideoReleaseTimeout?.let { handler.removeCallbacks(it) }
        exportVideoReleaseTimeout = null
        handler.removeCallbacks(stateSaveRunnable)
        handler.removeCallbacks(audioFeatureDebounceRunnable)
        previewRecoveryRunnable?.let { handler.removeCallbacks(it) }
        previewRecoveryRunnable = null
        activeRepeatCallbacks.forEach { handler.removeCallbacks(it) }
        activeRepeatCallbacks.clear()
        stopPreview()
        disposePreviewSurface()
        mediaPlayer?.release()
        mediaPlayer = null
        // The GL thread may still own an in-flight draw after a surface pause.
        // Drop Java references and let the native bitmap storage be reclaimed by GC.
        coverBitmap = null
        bgBitmap = null
        cleanupExecutor.shutdown()
        mediaIoExecutor.shutdownNow()
        audioAnalysisExecutor.shutdownNow()
        mediaImportExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun releasePreviewGlResources(
        pauseAfterRelease: Boolean,
        releaseEvenIfResumed: Boolean = false
    ): Boolean {
        val surface = previewSurface ?: return true
        val renderer = previewRenderer ?: return true
        if (!previewSurfaceActive) return true
        val latch = java.util.concurrent.CountDownLatch(1)
        return runCatching {
            surface.queueEvent {
                val releaseRequestedWhilePaused = !isResumedState || releaseEvenIfResumed
                try {
                    if (releaseRequestedWhilePaused) renderer.releaseOnGlThread()
                } finally {
                    latch.countDown()
                    if (pauseAfterRelease && releaseRequestedWhilePaused) {
                        handler.post {
                            // Never stop the EGL thread while its queued release event is pending.
                            if (!isResumedState) {
                                runCatching { surface.onPause() }
                                if (previewSurface === surface) previewSurfaceActive = false
                            }
                        }
                    }
                }
            }
            surface.requestRender()
            if (!latch.await(75L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                Log.w("HTML2MP4", "Preview GL release was queued and will pause the EGL surface when the GL thread completes it.")
            }
            true
        }.onFailure {
            Log.w("HTML2MP4", "Could not queue preview GL resource release", it)
        }.getOrDefault(false)
    }

    private fun releasePreviewVideoReaderForExport(onComplete: (Boolean) -> Unit) {
        val surface = previewSurface
        val renderer = previewRenderer
        if (surface == null || renderer == null || !previewSurfaceActive) {
            onComplete(true)
            return
        }

        val completed = java.util.concurrent.atomic.AtomicBoolean(false)
        val timeout = Runnable {
            if (completed.compareAndSet(false, true)) {
                exportVideoReleaseTimeout = null
                Log.w("HTML2MP4", "Preview video decoder release timed out before export.")
                onComplete(false)
            }
        }
        exportVideoReleaseTimeout = timeout
        // This is an asynchronous safety bound, not a UI-thread wait. On timeout the
        // export is aborted rather than risking overlapping preview/export MediaCodecs.
        handler.postDelayed(timeout, 1_000L)

        runCatching {
            surface.queueEvent {
                val releaseResult = runCatching { renderer.releaseVideoReaderOnGlThread() }
                handler.post {
                    if (completed.compareAndSet(false, true)) {
                        handler.removeCallbacks(timeout)
                        if (exportVideoReleaseTimeout === timeout) exportVideoReleaseTimeout = null
                        releaseResult.onFailure {
                            Log.w("HTML2MP4", "Could not release preview video decoder before export", it)
                        }
                        onComplete(releaseResult.isSuccess)
                    }
                }
            }
            surface.requestRender()
        }.onFailure { error ->
            handler.removeCallbacks(timeout)
            if (completed.compareAndSet(false, true)) {
                if (exportVideoReleaseTimeout === timeout) exportVideoReleaseTimeout = null
                Log.w("HTML2MP4", "Could not queue preview video decoder release", error)
                onComplete(false)
            }
        }
    }

    private fun pausePreviewSurface() {
        val surface = previewSurface
        if (surface != null && previewSurfaceActive) {
            if (!releasePreviewGlResources(pauseAfterRelease = true)) {
                // Queueing failed, so stop the view and let EGL destroy the lost context.
                runCatching { surface.onPause() }
                previewSurfaceActive = false
            }
        }
    }

    private fun disposePreviewSurface() {
        val surface = previewSurface
        val renderer = previewRenderer
        renderer?.cancelAudioAnalysis()
        renderer?.clearExternalBitmaps()
        if (surface != null && renderer != null && previewSurfaceActive) {
            if (!releasePreviewGlResources(pauseAfterRelease = true, releaseEvenIfResumed = true)) {
                Log.w("HTML2MP4", "Preview surface disposal fell back to EGL context teardown.")
                runCatching { surface.onPause() }
                previewSurfaceActive = false
            }
        }
        previewSurfaceActive = false
        previewSurface = null
        previewRenderer = null
        homeScrollContent = null
    }

    private fun resumePreviewSurface() {
        val surface = previewSurface ?: return
        if (!previewSurfaceActive) {
            runCatching { surface.onResume() }
            previewSurfaceActive = true
        }
        // A queued GL release may have completed after onResume flipped the
        // lifecycle flag, leaving the EGL surface active but its shader gone.
        runCatching { surface.requestRender() }
    }

    private fun buildShell() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(7, 13, 24), Color.rgb(5, 8, 15), Color.rgb(8, 15, 27))
            )
            setPadding(dp(16), dp(24), dp(16), dp(12))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(
                dp(16) + bars.left,
                max(dp(12), bars.top + dp(8)),
                dp(16) + bars.right,
                max(dp(8), bars.bottom + dp(8))
            )
            insets
        }
        pageHost = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(pageHost)
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(4))
        }
        val home = pillButton("Əsas ekran") { switchTab(TAB_HOME) }
        val files = pillButton("Fayllar") { switchTab(TAB_FILES) }
        bottom.addView(home, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        bottom.addView(files, LinearLayout.LayoutParams(0, dp(48), 1f))
        root.addView(bottom)
        progressBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rounded(Color.rgb(13, 23, 41), dp(22))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
        }
        progressText = text("0%", 18, Color.WHITE)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        progressDetail = text("İxrac hazırlanır", 12, MUTED)
        val cancel = pillButton("Ləğv et") {
            startService(Intent(this, ExportService::class.java).setAction(ExportService.ACTION_CANCEL))
        }
        progressBox.addView(progressText)
        progressBox.addView(progressBar, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(10) })
        progressBox.addView(progressDetail, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        progressBox.addView(cancel, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(10) })
        setContentView(FrameLayout(this).apply {
            addView(root, FrameLayout.LayoutParams(-1, -1))
            addView(progressBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                setMargins(dp(16), 0, dp(16), dp(82))
            })
        })
    }

    private fun renderHome() {
        val existingHome = homePage
        if (existingHome != null) {
            existingHome.visibility = View.VISIBLE
            filesPage?.visibility = View.GONE
            updateHomeReportCard()
            if (isResumedState) resumePreviewSurface()
            return
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(if (progressBox.visibility == View.VISIBLE) 186 else 26))
        }
        homeScrollContent = content
        scroll.clipToPadding = false
        scroll.addView(content)
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glassSurface(dp(24), true)
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        hero.addView(text("NOVA STUDIO  ·  CREATOR", 10, ACCENT_B, true))
        hero.addView(text("Liquid Glass Studio", 25, Color.WHITE, true), margin(0, 5, 0, 2))
        hero.addView(text("Musiqini seç, görünüşü qur və yüksək keyfiyyətli MP4 ixrac et.", 12, MUTED))
        content.addView(hero, margin(0, 0, 0, 14))
        content.addView(pillButton("TikTok LIVE  ·  Yayım studiyası") {
            val liveIntent = Intent(this, LiveStudioActivity::class.java)
            audioUri?.let {
                liveIntent.putExtra(LiveStudioActivity.EXTRA_AUDIO_URI, it.toString())
                liveIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            coverUri?.let {
                liveIntent.putExtra(LiveStudioActivity.EXTRA_COVER_URI, it.toString())
                liveIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            liveIntent.putExtra(
                LiveStudioActivity.EXTRA_TITLE,
                titleEdit?.text?.toString()?.ifBlank {
                    preferences.getString("title", "Midnight Echoes") ?: "Midnight Echoes"
                } ?: (preferences.getString("title", "Midnight Echoes") ?: "Midnight Echoes")
            )
            liveIntent.putExtra(
                LiveStudioActivity.EXTRA_ARTIST,
                artistEdit?.text?.toString()?.ifBlank {
                    preferences.getString("artist", "NOVA Music") ?: "NOVA Music"
                } ?: (preferences.getString("artist", "NOVA Music") ?: "NOVA Music")
            )
            startActivity(liveIntent)
        }, margin(0, 0, 0, 14))
        buildPreview(content)
        content.addView(sectionTitle("01  ·  Musiqi və media"))

        val audioStatus = statusText(audioUri, "Musiqi seçilməyib")
        audioLabel = audioStatus
        content.addView(actionRow("Musiqi faylı", audioStatus, "MUSİQİ SEÇ") { launchPicker(PICK_AUDIO) })

        val titleField = editField("Musiqi adı", preferences.getString("title", "Midnight Echoes") ?: "Midnight Echoes")
        titleEdit = titleField
        val artistField = editField("Sənətçi adı", preferences.getString("artist", "Luna Ray") ?: "Luna Ray")
        artistEdit = artistField
        content.addView(text("Musiqi adı", 11, MUTED), margin(2, 6, 0, 0))
        content.addView(titleField)
        content.addView(text("Sənətçi adı", 11, MUTED), margin(2, 4, 0, 0))
        content.addView(artistField)

        val coverStatus = statusText(coverUri, "Albom şəkli seçilməyib")
        coverLabel = coverStatus
        content.addView(actionRow("Albom şəkli", coverStatus, "ŞƏKİL SEÇ") { launchPicker(PICK_COVER) })
        content.addView(pillButton("Albom şəklini sil  ×") {
            coverUri = null
            coverCleared = true
            coverBitmap = null
            preferences.edit().putBoolean("coverCleared", true).apply()
            previewRenderer?.setBitmaps(null, bgBitmap)
            coverLabel?.text = "Albom şəkli seçilməyib"
            updatePreviewConfig()
            saveState()
        }, margin(0, 0, 0, 8))

        val bgStatus = statusText(bgUri, "Arxa fon seçilməyib")
        bgLabel = bgStatus
        content.addView(actionRow("Arxa fon", bgStatus, "MEDİA SEÇ") { launchPicker(PICK_BACKGROUND) })
        content.addView(pillButton("Arxa fonu sil  ×") {
            bgUri = null
            bgIsVideo = false
            bgBitmap = null
            previewRenderer?.setBitmaps(coverBitmap, null)
            bgLabel?.text = "Arxa fon seçilməyib"
            updatePreviewConfig()
            saveState()
        }, margin(0, 0, 0, 8))

        val lrcField = text(
            if (lyrics.isEmpty()) "LRC söz faylı (ixtiyari) — seçilməyib"
            else "✓ " + lyrics.size + " sətir, " + lrcMusicNoteMarkers.size + " not marker oxundu — sözlü görünüş (#16) aktivdir",
            12, MUTED
        )
        lrcStatus = lrcField
        content.addView(actionRow("LRC söz faylı · İxtiyari", lrcField, "LRC SEÇ") { launchPicker(PICK_LRC) })
        content.addView(pillButton("LRC faylını sil  ×") {
            lrcUri = null
            lyrics = emptyList()
            lrcMusicNoteMarkers = emptyList()
            lrcStatus?.text = "LRC söz faylı (ixtiyari) — seçilməyib"
            updatePreviewConfig()
            saveState()
        }, margin(0, 4, 0, 10))

        content.addView(sectionTitle("02  ·  Rəng və video formatı"))
        content.addView(radioRow("Rəng seçimi", listOf("Arktik Mavi", "Albom Rəngi"), if (themeMode == ThemeMode.ARCTIC) 0 else 1) {
            themeMode = if (it == 0) ThemeMode.ARCTIC else ThemeMode.ADAPTIVE
            updatePreviewConfig()
        })
        content.addView(radioRow("Video formatı", listOf("9:16", "16:9"), if (formatMode == VideoFormatMode.PORTRAIT_916) 0 else 1) {
            formatMode = if (it == 0) VideoFormatMode.PORTRAIT_916 else VideoFormatMode.LANDSCAPE_169
            updatePreviewLayout()
            updatePreviewConfig()
        })
        content.addView(radioRow("Keyfiyyət", listOf("720p · 60 FPS", "1080p · 60 FPS"), if (resolution == ExportResolution.HD_720) 0 else 1) {
            resolution = if (it == 0) ExportResolution.HD_720 else ExportResolution.FHD_1080
            updatePreviewConfig()
        })

        content.addView(sectionTitle("03  ·  Giriş və bitiş · I-04 / O-06"))
        val handleField = editField("Səhifə adı", preferences.getString("handle", "@midnight.vibes") ?: "@midnight.vibes")
        handleEdit = handleField
        val buttonField = editField("Düymə mətni", preferences.getString("outroButton", "İzlə") ?: "İzlə")
        buttonEdit = buttonField
        val doneButtonField = editField("Basılandan sonra", preferences.getString("doneButton", "İzlənildi") ?: "İzlənildi")
        doneButtonEdit = doneButtonField
        val ctaField = editField("Alt yazı", preferences.getString("cta", "Yeni musiqilər üçün izləmədə qal") ?: "Yeni musiqilər üçün izləmədə qal")
        ctaEdit = ctaField
        content.addView(text("Səhifə adı", 11, MUTED), margin(2, 5, 0, 0))
        content.addView(handleField)
        content.addView(text("Düymə mətni", 11, MUTED), margin(2, 4, 0, 0))
        content.addView(buttonField)
        content.addView(text("Basılandan sonra", 11, MUTED), margin(2, 4, 0, 0))
        content.addView(doneButtonField)
        content.addView(text("Alt yazı", 11, MUTED), margin(2, 4, 0, 0))
        content.addView(ctaField)
        observeField(titleField) { if (!applyingTrackMetadata) userEditedTitle = true; updatePreviewConfig() }
        observeField(artistField) { if (!applyingTrackMetadata) userEditedArtist = true; updatePreviewConfig() }
        observeField(handleField) { updatePreviewConfig() }
        observeField(buttonField) { updatePreviewConfig() }
        observeField(doneButtonField) { updatePreviewConfig() }
        observeField(ctaField) { updatePreviewConfig() }

        val introToggle = Switch(this).apply {
            text = "I-04 Giriş"
            setTextColor(Color.WHITE)
            minHeight = dp(48)
            isChecked = preferences.getBoolean("intro", true)
            setOnCheckedChangeListener { _, _ -> updatePreviewConfig() }
        }
        introSwitch = introToggle
        val outroToggle = Switch(this).apply {
            text = "O-06 Bitiş"
            setTextColor(Color.WHITE)
            minHeight = dp(48)
            isChecked = preferences.getBoolean("outro", true)
            setOnCheckedChangeListener { _, _ -> updatePreviewConfig() }
        }
        outroSwitch = outroToggle
        content.addView(introToggle)
        content.addView(outroToggle)

        content.addView(sectionTitle("04  ·  Önizləmə və vaxt"))
        content.addView(text("Musiqinin başlama saniyəsini 0.01s dəqiqliklə seçin.", 12, MUTED))
        content.addView(text("Başlanğıc vaxtı", 11, MUTED), margin(2, 5, 0, 0))
        val startField = editField("Başlanğıc vaxtı (MM:SS.cc)", formatTime(readClipStart())).apply {
            setRawInputType(InputType.TYPE_CLASS_TEXT)
            keyListener = DigitsKeyListener.getInstance("0123456789:.,")
        }
        startEdit = startField
        val stepRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val minusStep = pillButton("-0.01s")
        val plusStep = pillButton("+0.01s")
        installRepeatStep(minusStep, -0.01)
        installRepeatStep(plusStep, 0.01)
        stepRow.addView(minusStep, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
        stepRow.addView(plusStep, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
        stepRow.addView(pillButton("Cari yeri götür") {
            val seconds = mediaPlayer?.currentPosition?.div(1000.0) ?: previewTimeSec
            startField.setText(formatTime(seconds))
        }, LinearLayout.LayoutParams(0, dp(48), 1.3f))
        content.addView(startField)
        content.addView(stepRow, margin(0, 8, 0, 8))
        content.addView(pillButton("Seçilən yerdən dinlə") { playSelectedPosition() }, margin(0, 0, 0, 12))

        content.addView(text("Video müddəti", 11, MUTED), margin(2, 5, 0, 0))
        val durationField = editField("Video müddəti · saniyə (0 = sona qədər)", if (selectedDuration % 1.0 == 0.0) selectedDuration.toInt().toString() else selectedDuration.toString())
        durationEdit = durationField
        content.addView(durationField)
        observeField(startField) {
            if (!repeatStepActive) updatePreviewConfig()
            updateLiveSummary()
        }
        observeField(durationField) {
            val raw = durationField.text.toString().trim()
            val parsed = raw.replace(',', '.').toDoubleOrNull()
            if (raw.isEmpty()) selectedDuration = 0.0
            else if (parsed != null && parsed.isFinite() && parsed in 0.0..3600.0) selectedDuration = parsed
            updatePreviewConfig()
            updateLiveSummary()
        }
        val presets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("15s" to 15.0, "30s" to 30.0, "60s" to 60.0, "Tam" to 0.0).forEach { item ->
            presets.addView(pillButton(item.first) {
                selectedDuration = item.second
                durationField.setText(if (item.second == 0.0) "0" else item.second.toInt().toString())
                updateLiveSummary()
                updatePreviewConfig()
            }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(5) })
        }
        content.addView(presets, margin(0, 8, 0, 10))

        val summaryView = text("", 12, MUTED)
        liveSummary = summaryView
        content.addView(summaryView, margin(0, 2, 0, 8))

        val volBar = SeekBar(this).apply {
            max = 100
            progress = (preferences.getFloat("volume", 0.72f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val volume = progress / 100f
                    runCatching { mediaPlayer?.setVolume(volume, volume) }
                    previewRenderer?.updateConfig(buildConfig(false), lyrics)
                    previewSurface?.requestRender()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) { saveState() }
            })
        }
        volumeBar = volBar
        content.addView(text("Səs səviyyəsi", 13, MUTED), margin(0, 10, 0, 0))
        content.addView(volBar)
        content.addView(pillButton("↺ Önizləməni təkrar izlə") {
            replayPreviewFromStart()
        }, margin(0, 8, 0, 12))

        val exportBtn = pillButton("MP4 İxrac et") { beginExport() }
        exportBtn.textSize = 16f
        startButton = exportBtn
        exportBtn.isEnabled = !ExportService.isExporting
        content.addView(exportBtn, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(14) })
        pageHost.addView(scroll)
        homePage = scroll
        updateHomeReportCard()
        updateLiveSummary()
        previewRenderer?.let { renderer ->
            renderer.setBitmaps(coverBitmap, bgBitmap)
            renderer.updateConfig(buildConfig(false), lyrics)
            renderer.updateTime(previewTimeSec, previewPlaying)
        }
        if (audioUri != null && mediaPlayer == null) runCatching { resetPreviewPlayer(showError = false) }
        val requestedAnalysisDuration = readDurationSec()
        if (audioUri != null && requestedAnalysisDuration.isFinite() &&
            (requestedAnalysisDuration > 0.0 || previewTrackDurationSec > readClipStart())
        ) {
            scheduleAudioFeatureLoad(audioUri!!, readClipStart(), requestedAnalysisDuration)
        }
        if (isResumedState) resumePreviewSurface()
    }

    private fun buildPreview(parent: LinearLayout) {
        val frame = AspectFrameLayout(this).apply {
            aspectRatio = if (formatMode == VideoFormatMode.PORTRAIT_916) 9f / 16f else 16f / 9f
            setBackgroundColor(Color.rgb(5, 8, 15))
        }
        previewFrame = frame

        val renderer = PreviewRenderer()
        previewRenderer = renderer

        val surface = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 0, 0)
            preserveEGLContextOnPause = false
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
        previewSurface = surface
        frame.addView(surface, FrameLayout.LayoutParams(-1, -1))

        val errLabel = text("", 12, Color.WHITE).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = rounded(Color.rgb(13, 23, 41), dp(16))
            visibility = View.GONE
        }
        previewErrorLabel = errLabel
        frame.addView(errLabel, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
            setMargins(dp(18), dp(18), dp(18), dp(18))
        })
        parent.addView(
            frame,
            LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
        )
        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val curPos = text(formatTime(previewTimeSec), 12, MUTED)
        currentPosition = curPos
        val seek = SeekBar(this).apply {
            max = (computePreviewDurationSec() * 100.0).toInt().coerceAtLeast(100)
            progress = (previewTimeSec * 100.0).toInt().coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        previewTimeSec = progress / 100.0
                        curPos.text = formatTime(previewTimeSec)
                        previewRenderer?.updateTime(previewTimeSec, previewPlaying)
                        previewSurface?.requestRender()
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    userSeekingPreview = true
                    if (listenOnlyMode) {
                        listenOnlyMode = false
                        previewRenderer?.setSuppressFx(false)
                    }
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    userSeekingPreview = false
                    if (previewPlaying) {
                        val now = SystemClock.elapsedRealtime()
                        val clipStart = snappedClipStartSec()
                        previewTrackStartOffsetSec = clipStart
                        previewStartOffset = previewTimeSec
                        previewStartRealtime = now
                        previewSeekOverrideUntilRealtime = now + 250L
                        runCatching {
                            val player = mediaPlayer
                            val requestedTrackSec = clipStart + previewTimeSec
                            player?.seekTo((requestedTrackSec * 1000.0).toLong(), MediaPlayer.SEEK_CLOSEST)
                            if (previewAudioComplete && requestedTrackSec < previewTrackDurationSec - 0.001) {
                                previewAudioComplete = false
                                player?.setVolume(readVolume(), readVolume())
                                player?.start()
                                previewStartPending = true
                                previewPlaybackConfirmedAt = 0L
                            }
                        }
                    }
                    previewSurface?.requestRender()
                }
            })
        }
        seekPreview = seek
        tools.addView(curPos)
        tools.addView(seek, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8) })
        tools.addView(pillButton("▶ / Ⅱ") { togglePreview() })
        parent.addView(tools)
    }

    private inner class PreviewRenderer : GLSurfaceView.Renderer {
        private val mediaLock = Object()
        private var audioFeatureGeneration = 0L
        private var audioFeatureFuture: Future<*>? = null
        @Volatile private var audioFeaturesUri: Uri? = null
        @Volatile private var audioFeaturesClipStartSec: Double = Double.NaN
        @Volatile private var audioFeaturesDurationSec: Double = Double.NaN
        @Volatile private var audioFeatures: List<EqFrame> = emptyList()
        private val overlays = OverlayRenderer(this@MainActivity)
        @Volatile private var config = ExportConfig()
        @Volatile private var previewLyrics: List<LyricLine> = emptyList()
        @Volatile private var previewLrcMusicNoteMarkers: List<Double> = emptyList()
        @Volatile private var timeSec = 0.0
        @Volatile private var playing = false
        private var externalCover: Bitmap? = null
        private var externalBg: Bitmap? = null
        private val pendingRecycle = ArrayList<Bitmap>()
        private var ownedFallback: Bitmap? = null
        private var accentCacheResetPending = false
        private var shader: LiquidGlassShader? = null
        private var videoReader: BgVideoFrameReader? = null
        private var videoReaderUri: Uri? = null
        private var failedVideoReaderUri: Uri? = null
        @Volatile private var fallbackBitmapLoading = false
        private var playingSmoothValue = 0f
        private var surfaceWidth = 1
        private var surfaceHeight = 1
        @Volatile private var suppressFx = false

        fun setSuppressFx(value: Boolean) { suppressFx = value }

        private fun ensureFallbackBitmap() {
            val shouldLoad = synchronized(mediaLock) {
                if (ownedFallback == null && !fallbackBitmapLoading) {
                    fallbackBitmapLoading = true
                    true
                } else false
            }
            if (!shouldLoad) return
            runCatching {
                mediaIoExecutor.execute {
                    val generated = runCatching {
                        MediaParsers.createDefaultCover(
                            512,
                            ReferenceFonts.load().light,
                            ReferenceFonts.load().regular
                        )
                    }.getOrElse {
                        Log.e("HTML2MP4", "Default preview cover generation failed", it)
                        Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                            eraseColor(Color.rgb(12, 30, 48))
                        }
                    }
                    handler.post {
                        synchronized(mediaLock) {
                            if (previewRenderer === this && !isFinishing && !isDestroyed) {
                                if (ownedFallback == null) ownedFallback = generated
                                else if (!generated.isRecycled) generated.recycle()
                            } else if (!generated.isRecycled) generated.recycle()
                        }
                        fallbackBitmapLoading = false
                        previewSurface?.requestRender()
                    }
                }
            }.onFailure {
                fallbackBitmapLoading = false
                Log.w("HTML2MP4", "Could not schedule preview fallback cover generation", it)
            }
        }

        fun needsAudioFeatures(
            uri: Uri,
            clipStartSec: Double,
            durationSec: Double,
            trackDurationSec: Double
        ): Boolean {
            val start = clipStartSec.takeIf { it.isFinite() } ?: 0.0
            val duration = effectivePreviewAnalysisDurationSec(durationSec, trackDurationSec, start)
            return audioFeaturesUri != uri ||
                kotlin.math.abs(audioFeaturesClipStartSec - start) > 0.005 ||
                !audioFeaturesDurationSec.isFinite() ||
                kotlin.math.abs(audioFeaturesDurationSec - duration) > 0.01
        }

        fun loadAudioFeatures(
            uri: Uri,
            clipStartSec: Double = 0.0,
            durationSec: Double = 3_600.0,
            trackDurationSec: Double = 0.0
        ) {
            val safeStart = clipStartSec.takeIf { it.isFinite() }?.coerceIn(0.0, MAX_PREVIEW_CLIP_START_SEC) ?: 0.0
            val safeDuration = effectivePreviewAnalysisDurationSec(durationSec, trackDurationSec, safeStart)
            if (audioFeaturesUri == uri &&
                kotlin.math.abs(audioFeaturesClipStartSec - safeStart) < 0.005 &&
                kotlin.math.abs(audioFeaturesDurationSec - safeDuration) < 0.005
            ) return
            audioFeatureGeneration++
            val generation = audioFeatureGeneration
            audioFeatureFuture?.cancel(true)
            audioFeaturesUri = uri
            audioFeaturesClipStartSec = safeStart
            audioFeaturesDurationSec = safeDuration
            audioFeatures = emptyList()
            audioFeatureFuture = audioAnalysisExecutor.submit {
                val result = runCatching {
                    PreviewAudioFeatureLoader(this@MainActivity).load(
                        uri,
                        { Thread.currentThread().isInterrupted },
                        safeStart,
                        safeDuration
                    )
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed || generation != audioFeatureGeneration ||
                        audioUri != uri || audioFeaturesUri != uri
                    ) return@runOnUiThread
                    result.onSuccess { frames ->
                        audioFeatures = frames
                        Log.i("HTML2MP4", "Preview PCM analysis ready: " + frames.size + " FFT frames.")
                    }.onFailure { error ->
                        Log.e("HTML2MP4", "Preview PCM analysis failed; EQ remains at rest level.", error)
                        audioFeatures = emptyList()
                    }
                    previewSurface?.requestRender()
                }
            }
        }

        fun cancelAudioAnalysis() {
            audioFeatureGeneration++
            audioFeatureFuture?.cancel(true)
            audioFeatureFuture = null
            audioFeaturesUri = null
            audioFeaturesClipStartSec = Double.NaN
            audioFeaturesDurationSec = Double.NaN
            audioFeatures = emptyList()
        }

        fun updateConfig(
            value: ExportConfig,
            lyricLines: List<LyricLine>,
            musicNoteMarkers: List<Double> = this@MainActivity.lrcMusicNoteMarkers
        ) {
            config = value
            previewLyrics = lyricLines
            previewLrcMusicNoteMarkers = musicNoteMarkers
        }

        fun setBitmaps(newCover: Bitmap?, newBg: Bitmap?) {
            synchronized(mediaLock) {
                val oldCover = externalCover
                val oldBg = externalBg
                if (oldCover !== newCover) accentCacheResetPending = true
                externalCover = newCover
                externalBg = newBg
                if (oldCover != null && oldCover !== newCover && oldCover !== newBg && !oldCover.isRecycled) {
                    pendingRecycle.add(oldCover)
                }
                if (oldBg != null && oldBg !== oldCover && oldBg !== newCover && oldBg !== newBg && !oldBg.isRecycled) {
                    pendingRecycle.add(oldBg)
                }
            }
        }

        fun clearExternalBitmaps() {
            // UI thread only drops references. A bitmap queued here may still be used
            // by an in-flight GL frame; recycle it from onDrawFrame/releaseOnGlThread.
            synchronized(mediaLock) {
                externalCover = null
                externalBg = null
            }
        }

        fun updateTime(time: Double, isPlaying: Boolean) {
            timeSec = time.coerceAtLeast(0.0)
            playing = isPlaying
        }

        private fun ensureVideoReader(cfg: ExportConfig) {
            val uri = if (cfg.bgIsVideo) cfg.bgUri else null
            if (uri == videoReaderUri && (videoReader != null || failedVideoReaderUri == uri)) return
            videoReader?.let { old ->
                runCatching { old.releaseGl() }
                runCatching { old.close() }
            }
            videoReader = null
            videoReaderUri = uri
            failedVideoReaderUri = null
            if (uri != null) {
                videoReader = runCatching {
                    BgVideoFrameReader(this@MainActivity, uri, 384).apply { initializeGl() }
                }.onFailure { error ->
                    failedVideoReaderUri = uri
                    Log.e("HTML2MP4", "Background video decoder initialization failed; retries are suppressed.", error)
                    runOnUiThread {
                        if (failedVideoReaderUri == uri) toast("Video fonu açıla bilmədi: " + (error.message ?: "xəta"))
                    }
                }.getOrNull()
            }
        }

        fun releaseVideoReaderOnGlThread() {
            videoReader?.let {
                runCatching { it.releaseGl() }
                runCatching { it.close() }
            }
            videoReader = null
            videoReaderUri = null
            failedVideoReaderUri = null
        }

        fun releaseOnGlThread() {
            releaseVideoReaderOnGlThread()
            runCatching { overlays.release() }
            runCatching { shader?.release() }
            shader = null
            synchronized(mediaLock) {
                ownedFallback?.takeIf { !it.isRecycled }?.recycle()
                ownedFallback = null
                pendingRecycle.forEach { if (!it.isRecycled) it.recycle() }
                pendingRecycle.clear()
            }
        }

        override fun onSurfaceCreated(gl: GL10?, eglConfig: EGLConfig?) {
            runCatching { videoReader?.close() }
            videoReader = null
            videoReaderUri = null
            failedVideoReaderUri = null
            try {
                val readyShader = LiquidGlassShader()
                readyShader.initialize(this@MainActivity)
                shader = readyShader
                ensureFallbackBitmap()
                setPreviewErrorVisibility(false)
            } catch (error: Throwable) {
                shader = null
                Log.e("HTML2MP4", "Preview OpenGL initialization failed", error)
                setPreviewErrorVisibility(
                    true,
                    "OpenGL önizləməsi başlatılmadı. İxrac funksiyası ayrıca yoxlanıla bilər.\n" +
                        (error.message ?: error.javaClass.simpleName)
                )
            }
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            surfaceWidth = max(1, width)
            surfaceHeight = max(1, height)
            GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        }

        override fun onDrawFrame(gl: GL10?) {
            try {
                var s = shader
                if (s == null) {
                    if (!isResumedState) return
                    // Recover only while resumed; a queued frame after onPause must not
                    // compile a shader just before EGL teardown.
                    s = runCatching {
                        LiquidGlassShader().also { it.initialize(this@MainActivity) }
                    }.onFailure {
                        Log.e("HTML2MP4", "Preview shader recovery failed", it)
                        setPreviewErrorVisibility(
                            true,
                            "OpenGL önizləməsi bərpa edilmədi.\n" +
                                (it.message ?: it.javaClass.simpleName)
                        )
                    }.getOrNull()
                    shader = s
                }
                if (s == null) {
                    GLES30.glClearColor(0.02f, 0.03f, 0.06f, 1f)
                    GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                    return
                }
                ensureFallbackBitmap()
                setPreviewErrorVisibility(false)
                val activeCover: Bitmap
                val activeBg: Bitmap
                synchronized(mediaLock) {
                    if (accentCacheResetPending) {
                        overlays.clearAccentCache()
                        accentCacheResetPending = false
                    }
                    val fallback = ownedFallback
                    activeCover = externalCover?.takeIf { !it.isRecycled }
                        ?: fallback?.takeIf { !it.isRecycled }
                        ?: return
                    activeBg = externalBg?.takeIf { !it.isRecycled } ?: activeCover
                }

                val savedConfig = config
                val activeLyrics = previewLyrics
                val activeMusicNoteMarkers = previewLrcMusicNoteMarkers
                val t = timeSec
                val isPlayingNow = playing
                val showLiveIdle = !isPlayingNow && t == 0.0
                val hasLrc = activeLyrics.isNotEmpty() || activeMusicNoteMarkers.isNotEmpty()
                val w = surfaceWidth
                val h = surfaceHeight
                val cfg = savedConfig.forRenderTarget(w, h)
                ensureVideoReader(cfg)
                val bgTextureId = videoReader?.let { runCatching { it.textureAt(t) }.getOrDefault(0) } ?: 0
                val bgFrame = if (bgTextureId != 0) activeBg else {
                    videoReader?.let { runCatching { it.frameAt(t) }.getOrNull() } ?: activeBg
                }

                val actualTrackDuration = previewTrackDurationSec
                val fallbackTrackDuration = cfg.clipStartSec + max(if (cfg.clipDurationSec > 0.0) cfg.clipDurationSec else 30.0, 180.0)
                val timeline = ExactTimeline(cfg, if (actualTrackDuration > 0.0) actualTrackDuration else fallbackTrackDuration)
                val activePlaying = isPlayingNow && (listenOnlyMode || !timeline.isSilentTail(t))
                val showAudioFeatures = isPlayingNow

                val eq = if (showAudioFeatures) {
                    val featureIndex = (t * ExactTimeline.FPS).toInt().coerceAtLeast(0)
                    val features = audioFeatures
                    if (audioFeaturesUri == cfg.audioUri &&
                        kotlin.math.abs(audioFeaturesClipStartSec - cfg.clipStartSec) < 0.01 &&
                        featureIndex in features.indices
                    ) {
                        features[featureIndex]
                    } else {
                        EqFrame(floatArrayOf(0.24f, 0.44f, 0.64f, 0.44f, 0.24f), 0f)
                    }
                } else {
                    EqFrame(floatArrayOf(0.24f, 0.44f, 0.64f, 0.44f, 0.24f), 0f)
                }

                val lyricRowCount = if (hasLrc) {
                    LrcPerspectiveRenderer.estimateRowCount(
                        this@MainActivity, w, h, t, timeline.safeClipStartSec,
                        activeLyrics, cfg.formatMode, activeMusicNoteMarkers
                    )
                } else 1

                val transform = if (showLiveIdle || suppressFx) {
                    StageTransform()
                } else {
                    overlays.stageTransformAt(t, cfg, timeline, hasLrc = hasLrc, width = w, height = h)
                }

                // Use the same media-timeline easing as offline export; do not smooth twice.
                playingSmoothValue = when {
                    !isPlayingNow -> 0f
                    listenOnlyMode -> 1f
                    else -> timeline.playingSmoothAt(t).toFloat()
                }

                val overlay = overlays.renderFrame(
                    width = w,
                    height = h,
                    timeSec = t,
                    config = cfg,
                    timeline = timeline,
                    cover = activeCover,
                    lyrics = activeLyrics,
                    eq = eq,
                    lyricRowCount = lyricRowCount,
                    showLiveIdle = showLiveIdle,
                    suppressFx = suppressFx,
                    playingSmooth = if (showLiveIdle) 0f else playingSmoothValue
                )

                try {
                    s.drawFrame(
                        width = w,
                        height = h,
                        timeSec = t,
                        background = bgFrame,
                        cover = activeCover,
                        overlay = overlay,
                        config = cfg,
                        features = eq,
                        playing = activePlaying,
                        hasLrc = hasLrc,
                        lrcLines = activeLyrics,
                        lrcMusicNoteMarkers = activeMusicNoteMarkers,
                        clipStartSec = timeline.safeClipStartSec,
                        availableMusicSec = timeline.availableMusicSec,
                        lyricsVisible = if (showLiveIdle) true else timeline.lyricsAllowed(t),
                        stageScale = transform.scale,
                        stageOffsetYCss = transform.offsetYCss,
                        cardAlpha = transform.alpha,
                        cardBlur = transform.blurPx,
                        playingSmooth = if (showLiveIdle) 0f else playingSmoothValue,
                        lyricRowCount = lyricRowCount,
                        backgroundTextureId = bgTextureId,
                        backgroundTextureWidth = videoReader?.textureWidth ?: 0,
                        backgroundTextureHeight = videoReader?.textureHeight ?: 0,
                    )
                } finally {
                    // A frame has stopped using its captured textures; only now may old
                    // external bitmaps be recycled. Keep anything captured by this frame.
                    val readyToRecycle = synchronized(mediaLock) {
                        pendingRecycle.filter { it !== activeCover && it !== activeBg }.also { ready ->
                            if (ready.isNotEmpty()) pendingRecycle.removeAll(ready.toSet())
                        }
                    }
                    readyToRecycle.forEach { old ->
                        if (!old.isRecycled) old.recycle()
                    }
                }
            } catch (error: Throwable) {
                Log.e("HTML2MP4", "Preview frame failed", error)
                runCatching {
                    GLES30.glClearColor(0.02f, 0.03f, 0.06f, 1f)
                    GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                }
            }
        }
    }

    private fun updateHomeReportCard() {
        val content = homeScrollContent ?: return
        if (latestReport.isBlank()) {
            reportCard?.let { card ->
                if (card.parent === content) content.removeView(card)
            }
            reportCard = null
            reportText = null
            reportOpenButton = null
            return
        }
        val card = reportCard ?: LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(13, 23, 41), dp(18))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addView(text("Son ixrac hesabatı", 15, Color.WHITE, true))
            reportText = text("", 12, MUTED)
            addView(reportText, margin(0, 7, 0, 8))
            reportOpenButton = pillButton("Videonu aç") {
                latestExportUri?.let(::openExport)
            }
            addView(reportOpenButton)
        }.also {
            reportCard = it
            content.addView(it, margin(0, 14, 0, 0))
        }
        reportText?.text = latestReport
        reportOpenButton?.visibility = if (latestExportUri != null) View.VISIBLE else View.GONE
    }

    private fun renderFiles(forceRefresh: Boolean = false) {
        val existingFiles = filesPage
        if (existingFiles != null && !forceRefresh) {
            existingFiles.visibility = View.VISIBLE
            homePage?.visibility = View.GONE
            return
        }
        if (existingFiles != null) pageHost.removeView(existingFiles)
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(26))
        }
        content.addView(text("Çəkiliş jurnalı", 24, Color.WHITE, true))
        content.addView(text("Movies/HTML2MP4 qovluğunda saxlanılan ixraclar", 12, MUTED), margin(0, 4, 0, 16))
        content.addView(
            pillButton("Daxili yaddaşı idarə et") {
                startActivity(Intent(this, InternalStorageActivity::class.java))
            },
            margin(0, 0, 0, 14)
        )
        if (latestReport.isNotBlank()) {
            val reportCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(Color.rgb(13, 23, 41), dp(20))
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            reportCard.addView(text("Son texniki hesabat", 15, Color.WHITE, true))
            reportCard.addView(text(latestReport, 12, MUTED), margin(0, 8, 0, 0))
            content.addView(reportCard, margin(0, 0, 0, 12))
        }
        val loading = text("Videolar yüklənir…", 13, MUTED)
        content.addView(loading)
        scroll.addView(content)
        pageHost.addView(scroll)
        filesPage = scroll
        homePage?.visibility = View.GONE

        mediaIoExecutor.execute {
            val rows = runCatching {
                val projection = arrayOf(
                    MediaStore.Video.Media._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE
                )
                val selection = MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.IS_PENDING + "=0"
                val result = ArrayList<Triple<Uri, String, Long>>()
                contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI, projection, selection,
                    arrayOf(Environment.DIRECTORY_MOVIES + "/HTML2MP4/"),
                    MediaStore.MediaColumns.DATE_ADDED + " DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    while (cursor.moveToNext()) {
                        val uri = Uri.withAppendedPath(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            cursor.getLong(idCol).toString()
                        )
                        result.add(
                            Triple(
                                uri,
                                cursor.getString(nameCol) ?: "HTML2MP4.mp4",
                                cursor.getLong(sizeCol)
                            )
                        )
                    }
                }
                result
            }.onFailure { Log.e("HTML2MP4", "Export history query failed", it) }.getOrDefault(emptyList())

            runOnUiThread {
                if (activeTab != TAB_FILES || filesPage !== scroll || isFinishing || isDestroyed) return@runOnUiThread
                content.removeView(loading)
                val liveReportKeys = rows.map { "report:" + it.first }.toSet()
                val staleReportKeys = preferences.all.keys.filter {
                    it.startsWith("report:") && it !in liveReportKeys
                }
                if (staleReportKeys.isNotEmpty()) {
                    preferences.edit().apply {
                        staleReportKeys.forEach { remove(it) }
                    }.apply()
                }
                if (rows.isEmpty()) content.addView(text("Hələ ixrac edilmiş video yoxdur.", 13, MUTED))
                rows.forEach { row ->
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        background = rounded(Color.rgb(13, 23, 41), dp(18))
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                    }
                    card.addView(text(row.second, 15, Color.WHITE, true))
                    card.addView(
                        text(String.format(Locale.US, "%.1f MB", row.third / 1024.0 / 1024.0), 12, MUTED),
                        margin(0, 4, 0, 8)
                    )
                    val report = preferences.getString("report:" + row.first, null)
                    if (!report.isNullOrBlank()) card.addView(text(report, 11, MUTED), margin(0, 0, 0, 8))
                    card.addView(pillButton("Videonu aç") { openExport(row.first) })
                    content.addView(card, margin(0, 0, 0, 10))
                }
                content.addView(pillButton("↻ Yenilə") { renderFiles(forceRefresh = true) }, margin(0, 12, 0, 0))
            }
        }
    }

    private fun switchTab(tab: String) {
        persistStateNow()
        activeTab = tab
        if (tab == TAB_HOME) {
            if (homePage == null) {
                renderHome()
            } else {
                homePage?.visibility = View.VISIBLE
                filesPage?.visibility = View.GONE
                if (isResumedState) resumePreviewSurface()
                updateHomeReportCard()
            }
        } else {
            stopPreview()
            pausePreviewSurface()
            if (filesPage == null) {
                renderFiles()
            } else {
                filesPage?.visibility = View.VISIBLE
                homePage?.visibility = View.GONE
            }
        }
    }

    private fun launchPicker(request: Int) {
        if (request == PICK_AUDIO) {
            audioPickerLauncher?.launch(arrayOf("audio/*"))
            return
        }
        if (request == PICK_LRC) {
            lrcPickerLauncher?.launch(arrayOf("*/*"))
            return
        }
        if (request == PICK_COVER || request == PICK_BACKGROUND) {
            pendingVisualRequest = request
            val mediaType = if (request == PICK_COVER) {
                ActivityResultContracts.PickVisualMedia.ImageOnly
            } else {
                ActivityResultContracts.PickVisualMedia.ImageAndVideo
            }
            visualPickerLauncher?.launch(PickVisualMediaRequest(mediaType))
            return
        }

    }

    private fun importPickedUri(sourceUri: Uri, requestCode: Int) {
        val importKey = "$requestCode:$sourceUri"
        val now = SystemClock.elapsedRealtime()
        val importGeneration = synchronized(mediaImportLock) {
            val previous = recentMediaImports[importKey] ?: 0L
            if (importKey in mediaImportsInProgress || now - previous < 2000L) {
                Log.w("HTML2MP4", "Duplicate media import ignored: $importKey")
                return
            }
            mediaImportsInProgress.add(importKey)
            recentMediaImports[importKey] = now
            recentMediaImports.entries.removeAll { now - it.value > 10000L }
            val nextGeneration = (mediaImportGeneration[requestCode] ?: 0L) + 1L
            mediaImportGeneration[requestCode] = nextGeneration
            nextGeneration
        }
        toast("Fayl tətbiqin yaddaşına köçürülür…")
        try {
            mediaImportExecutor.execute {
            try {
                val result = runCatching {
                    val sourceName = runCatching { mediaImportRepository.queryDisplayName(sourceUri) }
                        .getOrDefault(sourceUri.lastPathSegment ?: "media")
                    val localUri = copyPickedUriToAppStorage(sourceUri, requestCode, sourceName)
                    try {
                        val backgroundIsVideo = requestCode == PICK_BACKGROUND && isBackgroundVideoSource(localUri)
                        if (requestCode == PICK_BACKGROUND && !backgroundIsVideo) {
                            val importedFile = resolveSelectedMediaFile(this@MainActivity, localUri)
                            if (importedFile.length() > MediaParsers.MAX_COVER_BYTES) {
                                throw IOException("Arxa fon şəkli 25 MB-dan böyük ola bilməz.")
                            }
                        }
                        val prepared = when (requestCode) {
                            PICK_AUDIO -> PreparedSelection(id3 = MediaParsers.readId3(this@MainActivity, localUri))
                            PICK_COVER -> PreparedSelection(bitmap = decodePreviewBitmap(localUri, 1024))
                            PICK_BACKGROUND -> {
                                PreparedSelection(
                                    bitmap = if (backgroundIsVideo) null else decodePreviewBitmap(localUri, 768),
                                    isVideo = backgroundIsVideo
                                )
                            }
                            PICK_LRC -> MediaParsers.readLrcDocument(
                                contentResolver, localUri, File(filesDir, "selected-media")
                            ).let { document ->
                                PreparedSelection(
                                    lyrics = document.lyrics,
                                    musicNoteMarkers = document.musicNoteMarkers
                                )
                            }
                            else -> PreparedSelection()
                        }
                        Pair(localUri, sourceName) to prepared
                    } catch (error: Throwable) {
                        runCatching { resolveSelectedMediaFile(this@MainActivity, localUri).delete() }
                        throw error
                    }
                }
                runOnUiThread {
                    try {
                        val staleImport = synchronized(mediaImportLock) {
                            mediaImportGeneration[requestCode] != importGeneration
                        }
                        if (isFinishing || isDestroyed || staleImport) {
                            val imported = result.getOrNull()
                            discardPreparedSelection(imported?.first?.first, imported?.second)
                            if (staleImport) {
                                Log.i("HTML2MP4", "Superseded media import discarded: $importKey")
                            }
                            return@runOnUiThread
                        }
                        result.onSuccess { (source, prepared) ->
                            val (localUri, sourceName) = source
                            runCatching {
                                applyPickedUri(requestCode, localUri, sourceName, prepared)
                            }.onFailure {
                                Log.e("HTML2MP4", "Selected media could not be prepared", it)
                                toast(it.message ?: "Seçilmiş faylı hazırlamaq mümkün olmadı.")
                            }
                        }.onFailure {
                            Log.e("HTML2MP4", "Selected media import failed", it)
                            toast(it.message ?: "Faylı tətbiq yaddaşına köçürmək mümkün olmadı.")
                        }
                    } finally {
                        synchronized(mediaImportLock) { mediaImportsInProgress.remove(importKey) }
                    }
                }
            } catch (error: Throwable) {
                synchronized(mediaImportLock) { mediaImportsInProgress.remove(importKey) }
                Log.e("HTML2MP4", "Unexpected media import failure", error)
            }
        }
        } catch (rejected: RejectedExecutionException) {
            synchronized(mediaImportLock) { mediaImportsInProgress.remove(importKey) }
            toast("Fayl idxalı növbəsi doludur. Bir az sonra yenidən seçin.")
            Log.w("HTML2MP4", "Bounded media import queue is full.", rejected)
        }
    }

    private fun discardPreparedSelection(localUri: Uri?, prepared: PreparedSelection?) {
        localUri?.let { uri ->
            runCatching { resolveSelectedMediaFile(this@MainActivity, uri).delete() }
        }
        prepared?.bitmap?.let { bitmap ->
            if (!bitmap.isRecycled && bitmap !== coverBitmap && bitmap !== bgBitmap) {
                runCatching { bitmap.recycle() }
            }
        }
        prepared?.id3?.cover?.let { bitmap ->
            if (!bitmap.isRecycled && bitmap !== coverBitmap && bitmap !== bgBitmap &&
                bitmap !== prepared.bitmap
            ) {
                runCatching { bitmap.recycle() }
            }
        }
    }

    private fun copyPickedUriToAppStorage(sourceUri: Uri, requestCode: Int, originalName: String): Uri {
        val kind = when (requestCode) {
            PICK_AUDIO -> "audio"
            PICK_COVER -> "cover"
            PICK_BACKGROUND -> "background"
            PICK_LRC -> "lyrics"
            else -> "media"
        }
        val maxBytes = when (requestCode) {
            PICK_LRC -> 2L * 1024L * 1024L
            PICK_COVER -> MediaParsers.MAX_COVER_BYTES
            PICK_BACKGROUND, PICK_AUDIO -> 512L * 1024L * 1024L
            else -> 1024L * 1024L * 1024L
        }
        return mediaImportRepository.copyPickedUriToAppStorage(sourceUri, kind, originalName, maxBytes)
    }

    private fun applyPickedUri(
        requestCode: Int,
        uri: Uri,
        originalName: String,
        prepared: PreparedSelection
    ) {
        val previousUri = when (requestCode) {
            PICK_AUDIO -> audioUri
            PICK_COVER -> coverUri
            PICK_BACKGROUND -> bgUri
            PICK_LRC -> lrcUri
            else -> null
        }
        preferences.edit().putString("filename:" + uri, originalName).apply()
        when (requestCode) {
            PICK_AUDIO -> {
                audioUri = uri
                coverCleared = false
                preferences.edit().putBoolean("coverCleared", false).apply()
                userEditedTitle = false
                userEditedArtist = false
                previewRecoveryRunnable?.let { handler.removeCallbacks(it) }
                previewRecoveryRunnable = null
                previewRecoveryAttempts = 0
                previewStartPending = false
                previewPreparing = false
                previewPrepareGeneration++
                previewPlaybackConfirmedAt = 0L
                listenOnlyMode = false
                previewRenderer?.setSuppressFx(false)
                val id3 = prepared.id3
                val importedTitle = id3?.title?.takeIf { it.isNotBlank() }
                    ?: originalName.substringBeforeLast('.', originalName).take(100)
                val importedArtist = id3?.artist?.takeIf { it.isNotBlank() } ?: "Luna Ray"
                applyingTrackMetadata = true
                if (titleEdit != null) titleEdit?.setText(importedTitle)
                else preferences.edit().putString("title", importedTitle).apply()
                if (artistEdit != null) artistEdit?.setText(importedArtist)
                else preferences.edit().putString("artist", importedArtist).apply()
                applyingTrackMetadata = false
                if (coverUri == null) {
                    coverBitmap = id3?.cover
                    previewRenderer?.setBitmaps(coverBitmap, bgBitmap)
                } else {
                    id3?.cover?.takeIf { !it.isRecycled && it !== coverBitmap && it !== bgBitmap }?.recycle()
                }
                startEdit?.setText("0:00.00")
                if (startEdit == null) preferences.edit().putString("clipStart", "0:00.00").apply()
                audioLabel?.setText(originalName)
                resetPreviewPlayer()
                updatePreviewConfig()
            }
            PICK_COVER -> {
                val bitmap = prepared.bitmap ?: throw IOException("Albom şəkli hazırlanmadı.")
                coverCleared = false
                preferences.edit().putBoolean("coverCleared", false).apply()
                coverUri = uri
                updateCoverBitmap(bitmap)
                coverLabel?.setText(originalName)
                updatePreviewConfig()
            }
            PICK_BACKGROUND -> {
                if (!prepared.isVideo) {
                    val bitmap = prepared.bitmap ?: throw IOException("Arxa fon şəkli hazırlanmadı.")
                    bgUri = uri
                    bgIsVideo = false
                    updateBackgroundBitmap(bitmap)
                } else {
                    bgUri = uri
                    bgIsVideo = true
                    bgBitmap = null
                    previewRenderer?.setBitmaps(coverBitmap, null)
                }
                bgLabel?.setText(originalName + if (prepared.isVideo) " · video" else " · şəkil")
                updatePreviewConfig()
            }
            PICK_LRC -> {
                lrcUri = uri
                lyrics = prepared.lyrics
                lrcMusicNoteMarkers = prepared.musicNoteMarkers
                lrcStatus?.setText(
                    if (lyrics.isEmpty() && lrcMusicNoteMarkers.isEmpty()) "LRC oxunmadı və ya boşdur."
                    else "✓ " + lyrics.size + " sətir, " + lrcMusicNoteMarkers.size + " not marker oxundu — sözlü görünüş (#16) aktivdir"
                )
                updatePreviewConfig()
            }
        }
        if (previousUri != null && previousUri != uri) deleteReplacedSelectedMedia(previousUri)
        saveState()
        cleanupSelectedMedia()
    }

    private fun decodePreviewBitmap(uri: Uri, maxEdge: Int): Bitmap {
        val source = ImageDecoder.createSource(contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val ratio = min(1.0, maxEdge.toDouble() / max(info.size.width, info.size.height).coerceAtLeast(1))
            decoder.setTargetSize(
                max(1, (info.size.width * ratio).roundToInt()),
                max(1, (info.size.height * ratio).roundToInt())
            )
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
        }
    }

    private fun updateCoverBitmap(bitmap: Bitmap) {
        coverBitmap = bitmap
        previewRenderer?.let { renderer ->
            renderer.setBitmaps(coverBitmap, bgBitmap)
            renderer.updateConfig(buildConfig(false), lyrics)
        }
    }

    private fun updateBackgroundBitmap(bitmap: Bitmap) {
        bgBitmap = bitmap
        previewRenderer?.let { renderer ->
            renderer.setBitmaps(coverBitmap, bgBitmap)
            renderer.updateConfig(buildConfig(false), lyrics)
        }
    }

    private fun resetPreviewPlayer(showError: Boolean = true) {
        val resumePendingStart = previewStartPending
        stopPreview()
        previewStartPending = resumePendingStart
        previewTrackDurationSec = 0.0
        mediaPlayer?.release()
        mediaPlayer = null
        previewAudioComplete = false
        previewAudioPrepared = false
        val uri = audioUri ?: return
        if (uri.scheme == "file" && !isRestoredMediaUriValid(uri)) {
            Log.w("HTML2MP4", "Skipping restored audio preview because its file URI no longer exists: $uri")
            audioUri = null
            preferences.edit().remove("audioUri").apply()
            audioLabel?.text = "Musiqi seçilməyib"
            previewPreparing = false
            previewAudioPrepared = false
            previewTrackDurationSec = 0.0
            return
        }
        val generation = ++previewPrepareGeneration
        previewPreparing = true

        // MediaPlayer.create() may perform provider and codec I/O; keep it off the UI thread.
        mediaIoExecutor.execute {
            val created = runCatching {
                val player = MediaPlayer.create(applicationContext, uri)
                    ?: throw IOException("Musiqi faylı açıla bilmədi və ya format dəstəklənmir.")
                try {
                    player to player.duration.coerceAtLeast(0)
                } catch (error: Throwable) {
                    runCatching { player.release() }
                    throw error
                }
            }
            runOnUiThread {
                val preparedPlayer = created.getOrNull()
                val player = preparedPlayer?.first
                if (generation != previewPrepareGeneration || audioUri != uri || isFinishing || isDestroyed) {
                    runCatching { player?.release() }
                    return@runOnUiThread
                }
                previewPreparing = false
                if (player == null) {
                    val error = created.exceptionOrNull()
                    Log.e("HTML2MP4", "Audio preview initialization failed", error)
                    if (showError) toast(error?.message ?: "Musiqi önizləməsi açıla bilmədi.")
                    if (previewStartPending) schedulePreviewRecovery(uri)
                    return@runOnUiThread
                }

                mediaPlayer = player
                previewTrackDurationSec = (preparedPlayer?.second ?: 0) / 1000.0
                previewAudioPrepared = true
                previewRenderer?.updateTime(0.0, false)
                player.setVolume(readVolume(), readVolume())
                player.setOnCompletionListener {
                    previewAudioComplete = true
                    player.setVolume(0f, 0f)
                    if (previewPlaying && computePreviewDurationSec() > previewTimeSec + 0.03) {
                        return@setOnCompletionListener
                    }
                    previewStartPending = false
                    previewPlaybackConfirmedAt = 0L
                    previewPlaying = false
                    listenOnlyMode = false
                    previewRenderer?.setSuppressFx(false)
                    handler.removeCallbacks(previewTick)
                    previewTimeSec = 0.0
                    currentPosition?.setText(formatTime(0.0))
                    previewRenderer?.updateTime(0.0, false)
                    previewSurface?.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                    previewSurface?.requestRender()
                }
                player.setOnErrorListener { _, what, extra ->
                    Log.e("HTML2MP4", "Audio preview failed: what=$what extra=$extra")
                    previewStartPending = previewStartPending || previewPlaying
                    previewPlaybackConfirmedAt = 0L
                    previewPlaying = false
                    previewAudioPrepared = false
                    previewPreparing = false
                    handler.removeCallbacks(previewTick)
                    if (mediaPlayer === player) mediaPlayer = null
                    runCatching { player.release() }
                    previewSurface?.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                    previewSurface?.requestRender()
                    if (audioUri == uri) schedulePreviewRecovery(uri)
                    true
                }
                previewTimeSec = 0.0
                currentPosition?.setText(formatTime(0.0))
                updateSeekBounds(computePreviewDurationSec())
                updateLiveSummary()
                val analysisDuration = readDurationSec()
                if (analysisDuration.isFinite() && (analysisDuration > 0.0 || previewTrackDurationSec > readClipStart())) {
                    scheduleAudioFeatureLoad(uri, readClipStart(), analysisDuration)
                }
                if (previewStartPending) startPreviewPlayback()
            }
        }
    }

    private fun computePreviewDurationSec(): Double {
        val clipDuration = readDurationSec()
        val trackDuration = previewTrackDurationSec
        return if (clipDuration > 0.0) clipDuration else max(0.0, trackDuration - readClipStart())
    }

    private fun updateSeekBounds(durationSec: Double) {
        previewDurationCacheSec = durationSec
        val seek = seekPreview ?: return
        val newMax = if (durationSec > 0.0) (durationSec * 100.0).toInt().coerceAtLeast(100) else 3000
        if (seek.max != newMax) seek.max = newMax
    }

    private fun replayPreviewFromStart() {
        if (audioUri == null) {
            toast("Əvvəlcə musiqi seçin.")
            return
        }
        stopPreview()
        previewTimeSec = 0.0
        previewRenderer?.setSuppressFx(false)
        if (previewAudioComplete) resetPreviewPlayer(showError = false)
        previewAudioComplete = false
        seekPreview?.progress = 0
        currentPosition?.setText(formatTime(0.0))
        previewStartPending = true
        startPreviewPlayback()
    }

    private fun schedulePreviewRecovery(uri: Uri) {
        if (audioUri != uri || previewRecoveryRunnable != null) return
        if (previewRecoveryAttempts >= 2) {
            if (previewStartPending) {
                previewStartPending = false
                toast("Musiqi önizləməsini başlatmaq mümkün olmadı. Musiqi faylını yenidən seçin.")
            }
            return
        }

        previewRecoveryAttempts++
        Log.w("HTML2MP4", "Scheduling automatic audio preview recovery attempt $previewRecoveryAttempts")
        val recovery = object : Runnable {
            override fun run() {
                if (previewRecoveryRunnable !== this) return
                previewRecoveryRunnable = null
                if (audioUri != uri || isFinishing || isDestroyed) {
                    previewStartPending = false
                    return
                }

                resetPreviewPlayer(showError = false)
            }
        }
        previewRecoveryRunnable = recovery
        handler.postDelayed(recovery, 250L)
    }

    private fun startPreviewPlayback() {
        val uri = audioUri
        if (uri == null) {
            previewStartPending = false
            toast("Əvvəlcə musiqi seçin.")
            return
        }
        val player = mediaPlayer
        if (player == null || !previewAudioPrepared) {
            previewStartPending = true
            if (!previewPreparing) resetPreviewPlayer(showError = false)
            return
        }

        try {
            if (!player.isPlaying) {
                if (!requestPreviewAudioFocus()) {
                    previewStartPending = false
                    toast("Audio focus əldə etmək mümkün olmadı.")
                    return
                }
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                val clipStart = snappedClipStartSec()
                previewTrackStartOffsetSec = clipStart
                val requestedTrackSec = clipStart + previewTimeSec
                val requestedTrackMs = (requestedTrackSec * 1000.0).toLong().coerceAtLeast(0L)
                val knownDurationMs = (previewTrackDurationSec * 1000.0).toLong()
                if (knownDurationMs > 0L && requestedTrackSec >= previewTrackDurationSec - 0.001) {
                    previewSurface?.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    player.setVolume(0f, 0f)
                    runCatching { player.pause() }
                    previewStartPending = false
                    previewStartOffset = previewTimeSec
                    previewStartRealtime = SystemClock.elapsedRealtime()
                    previewPlaying = true
                    previewRenderer?.updateTime(previewTimeSec, true)
                    handler.removeCallbacks(previewTick)
                    handler.post(previewTick)
                    return
                }
                val startMs = if (knownDurationMs > 0L) requestedTrackMs.coerceAtMost((knownDurationMs - 2L).coerceAtLeast(0L)) else requestedTrackMs
                player.seekTo(startMs, MediaPlayer.SEEK_CLOSEST)
                previewSurface?.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                player.setVolume(readVolume(), readVolume())
                player.start()
                previewStartPending = true
                previewPlaybackConfirmedAt = 0L
                previewStartOffset = previewTimeSec
                previewStartRealtime = SystemClock.elapsedRealtime()
                previewPlaying = true
                previewRenderer?.updateTime(previewTimeSec, true)
                handler.removeCallbacks(previewTick)
                handler.post(previewTick)
            }
        } catch (error: Throwable) {
            Log.e("HTML2MP4", "Audio preview start failed; recovering automatically", error)
            previewPlaying = false
            releasePreviewAudioFocus()
            if (!ExportService.isExporting) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            previewStartPending = true
            handler.removeCallbacks(previewTick)
            schedulePreviewRecovery(uri)
        }
    }

    private fun togglePreview() {
        if (previewPlaying) {
            pausePreview()
            return
        }
        if (listenOnlyMode && previewTimeSec <= 0.001) {
            listenOnlyMode = false
            previewRenderer?.setSuppressFx(false)
        }
        val uri = audioUri
        if (uri == null) {
            toast("Əvvəlcə musiqi seçin.")
            return
        }

        val previewDuration = computePreviewDurationSec()
        if (previewAudioComplete || (previewDuration > 0.0 && previewTimeSec >= previewDuration - 0.05)) {
            previewTimeSec = 0.0
            previewStartPending = true
            seekPreview?.progress = 0
            currentPosition?.setText(formatTime(0.0))
            val preparedPlayer = mediaPlayer
            if (previewAudioPrepared && !previewAudioComplete && preparedPlayer != null) {
                runCatching {
                    preparedPlayer.pause()
                    preparedPlayer.seekTo(
                        (snappedClipStartSec() * 1000.0).toLong().coerceAtLeast(0L),
                        MediaPlayer.SEEK_CLOSEST
                    )
                }.onSuccess {
                    startPreviewPlayback()
                }.onFailure {
                    Log.w("HTML2MP4", "Prepared preview player could not restart at clip start; recreating it.", it)
                    resetPreviewPlayer(showError = false)
                }
            } else {
                resetPreviewPlayer(showError = false)
            }
            return
        }

        previewStartPending = true
        startPreviewPlayback()
    }

    private fun requestPreviewAudioFocus(): Boolean {
        if (audioFocusHeld) return true
        val granted = if (Build.VERSION.SDK_INT >= 26) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setOnAudioFocusChangeListener(audioFocusListener, handler)
                .build()
            audioFocusRequest = request
            audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        audioFocusHeld = granted
        if (granted && !noisyReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            noisyReceiverRegistered = true
        }
        return granted
    }

    private fun releasePreviewAudioFocus() {
        if (noisyReceiverRegistered) {
            runCatching { unregisterReceiver(noisyReceiver) }
            noisyReceiverRegistered = false
        }
        if (audioFocusHeld) {
            if (Build.VERSION.SDK_INT >= 26) {
                audioFocusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                runCatching { audioManager.abandonAudioFocus(audioFocusListener) }
            }
            audioFocusHeld = false
        }
    }

    private fun snappedClipStartSec(): Double {
        val raw = readClipStart().takeIf { it.isFinite() }?.coerceIn(0.0, 36_000.0) ?: 0.0
        return (raw * 100.0).roundToInt().coerceAtLeast(0) / 100.0
    }

    private fun pausePreview() {
        previewStartPending = false
        previewPlaybackConfirmedAt = 0L
        previewPlaying = false
        listenOnlyMode = false
        previewRenderer?.setSuppressFx(false)
        handler.removeCallbacks(previewTick)
        runCatching { if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause() }
        releasePreviewAudioFocus()
        if (!ExportService.isExporting) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        previewRenderer?.updateTime(previewTimeSec, false)
        previewSurface?.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        previewSurface?.requestRender()
    }

    private fun stopPreview() {
        pausePreview()
    }

    private fun playSelectedPosition() {
        if (audioUri == null) {
            toast("Əvvəlcə musiqi seçin.")
            return
        }
        previewTimeSec = 0.0
        previewAudioComplete = false
        listenOnlyMode = true
        previewRenderer?.setSuppressFx(true)
        seekPreview?.progress = 0
        currentPosition?.setText(formatTime(0.0))
        previewStartPending = true
        startPreviewPlayback()
    }

    private fun changeStart(delta: Double) {
        val next = (readClipStart() + delta).coerceAtLeast(0.0)
        startEdit?.setText(formatTime(next))
    }

    private fun buildConfig(validate: Boolean): ExportConfig {
        val config = ExportConfig(
            audioUri = audioUri,
            title = titleEdit?.text?.toString()
                ?: preferences.getString("title", "Midnight Echoes") ?: "Midnight Echoes",
            artist = artistEdit?.text?.toString()
                ?: preferences.getString("artist", "Luna Ray") ?: "Luna Ray",
            coverUri = coverUri,
            bgUri = bgUri,
            bgIsVideo = bgIsVideo,
            lrcUri = lrcUri,
            themeMode = themeMode,
            formatMode = formatMode,
            resolution = resolution,
            clipStartSec = readClipStart(),
            clipDurationSec = if (durationEdit != null) {
                val rawDuration = durationEdit!!.text.toString().trim()
                if (rawDuration.isEmpty()) 0.0
                else rawDuration.replace(',', '.').toDoubleOrNull() ?: Double.NaN
            } else selectedDuration,
            fxIntroEnabled = introSwitch?.isChecked ?: true,
            fxOutroEnabled = outroSwitch?.isChecked ?: true,
            outroHandle = handleEdit?.text?.toString()
                ?: preferences.getString("handle", "@midnight.vibes") ?: "@midnight.vibes",
            outroBtn = buttonEdit?.text?.toString()
                ?: preferences.getString("outroButton", "İzlə") ?: "İzlə",
            outroDoneBtn = doneButtonEdit?.text?.toString()
                ?: preferences.getString("doneButton", "İzlənildi") ?: "İzlənildi",
            outroCta = ctaEdit?.text?.toString()
                ?: preferences.getString("cta", "Yeni musiqilər üçün izləmədə qal") ?: "Yeni musiqilər üçün izləmədə qal",
            volume = readVolume()
        )
        return if (validate) config.validated(filesDir) else config
    }

    private fun beginExport() {
        val config = runCatching { buildConfig(true) }.getOrElse {
            toast(it.message ?: "Parametrlər düzgün deyil.")
            return
        }
        if (config.audioUri == null) {
            toast("Tam ixrac üçün əvvəlcə musiqi seçin.")
            return
        }
        if (ExportService.isExporting) {
            restoreExportStatus()
            return
        }
        stopPreview()
        persistStateNow()
        val intent = config.putInto(Intent(this, ExportService::class.java).setAction(ExportService.ACTION_START))
        // Prevent a second tap while the GL thread releases its preview decoder.
        startButton?.isEnabled = false
        releasePreviewVideoReaderForExport { released ->
            if (isFinishing || isDestroyed) return@releasePreviewVideoReaderForExport
            if (!released) {
                startButton?.isEnabled = true
                toast("Önizləmə video dekoderi təhlükəsiz bağlana bilmədi. Yenidən cəhd edin.")
                return@releasePreviewVideoReaderForExport
            }
            launchExportService(intent)
        }
    }

    private fun launchExportService(intent: Intent) {
        try {
            var alreadyRunning = false
            synchronized(ExportService.exportLock) {
                if (ExportService.isExporting) {
                    alreadyRunning = true
                } else {
                    // Keep this immediately adjacent to startForegroundService to prevent
                    // duplicate requests and avoid a second button press racing the service.
                    startButton?.isEnabled = false
                    ContextCompat.startForegroundService(this, intent)
                }
            }
            if (alreadyRunning) {
                startButton?.isEnabled = true
                restoreExportStatus()
                return
            }
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            showProgress(true)
            progressText.text = "0%"
            progressDetail.text = "İxrac başladılır…"
        } catch (t: Throwable) {
            startButton?.isEnabled = true
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            toast(t.message ?: "İxrac xidməti başladılmadı.")
        }
    }

    private fun scheduleAudioFeatureLoad(uri: Uri, clipStartSec: Double, durationSec: Double) {
        pendingAudioFeatureRequest = Triple(uri, clipStartSec, durationSec)
        handler.removeCallbacks(audioFeatureDebounceRunnable)
        handler.postDelayed(audioFeatureDebounceRunnable, 350L)
    }

    private fun restoredMediaUri(key: String): Uri? =
        preferences.getString(key, null)?.let(Uri::parse)

    private fun isRestoredMediaUriValid(uri: Uri?): Boolean {
        if (uri == null) return true
        if (!isAllowedMediaUriScheme(uri.scheme)) return false
        return when (uri.scheme) {
            "file" -> runCatching { resolveSelectedMediaFile(this, uri).isFile }.getOrDefault(false)
            // Do not perform provider IPC synchronously; async media consumers validate availability when opening the URI.
            "content" -> true
            else -> false
        }
    }

    private fun isBackgroundVideoSource(localUri: Uri): Boolean =
        mediaImportRepository.isBackgroundVideoSource(localUri)

    private fun updatePreviewConfig() {
        val parsedConfig = buildConfig(false)
        val clipTiming = sanitizeClipTiming(parsedConfig.clipStartSec, parsedConfig.clipDurationSec)
        val newClipStart = clipTiming.clipStartSec
        val clipDuration = clipTiming.clipDurationSec
        val updatedConfig = parsedConfig.copy(
            clipStartSec = newClipStart,
            clipDurationSec = clipDuration
        )
        val oldClipStart = previewClipStartCacheSec
        val clipStartChanged = kotlin.math.abs(newClipStart - oldClipStart) >= 0.005
        if (clipStartChanged) {
            val maxPreviewTime = if (previewTrackDurationSec > 0.0) {
                (previewTrackDurationSec - newClipStart).coerceAtLeast(0.0)
            } else {
                computePreviewDurationSec()
            }
            previewTimeSec = previewTimeSec.coerceIn(0.0, maxPreviewTime)
            previewAudioComplete = false
            if (previewPlaying) {
                val now = SystemClock.elapsedRealtime()
                previewTrackStartOffsetSec = newClipStart
                previewStartOffset = previewTimeSec
                previewStartRealtime = now
                previewSeekOverrideUntilRealtime = now + 250L
                runCatching {
                    mediaPlayer?.seekTo(
                        ((newClipStart + previewTimeSec) * 1000.0).toLong().coerceAtLeast(0L),
                        MediaPlayer.SEEK_CLOSEST
                    )
                }
            }
        }
        previewClipStartCacheSec = newClipStart
        previewTickConfig = updatedConfig
        previewRenderer?.updateConfig(updatedConfig, lyrics)
        if (parsedConfig.clipDurationSec.isFinite() &&
            (clipDuration > 0.0 || previewTrackDurationSec > newClipStart)
        ) {
            audioUri?.let { uri -> scheduleAudioFeatureLoad(uri, newClipStart, clipDuration) }
        }
        updateSeekBounds(computePreviewDurationSec())
        previewSurface?.requestRender()
        saveState()
    }

    private fun updatePreviewLayout() {
        previewFrame?.aspectRatio = if (formatMode == VideoFormatMode.PORTRAIT_916) 9f / 16f else 16f / 9f
    }

    private fun restoreState() {
        audioUri = restoredMediaUri("audioUri")
        if (!isRestoredMediaUriValid(audioUri)) {
            Log.w("HTML2MP4", "Ignoring stale restored audio URI.")
            audioUri = null
            preferences.edit().remove("audioUri").apply()
        }
        coverUri = restoredMediaUri("coverUri")
        coverCleared = preferences.getBoolean("coverCleared", false)
        bgUri = restoredMediaUri("bgUri")
        lrcUri = restoredMediaUri("lrcUri")
        bgIsVideo = preferences.getBoolean("bgIsVideo", false)
        selectedDuration = preferences.getFloat("duration", 30f).toDouble()
        themeMode = if (preferences.getString("theme", "ARCTIC") == "ADAPTIVE") ThemeMode.ADAPTIVE else ThemeMode.ARCTIC
        formatMode = if (preferences.getString("format", "PORTRAIT_916") == "LANDSCAPE_169") VideoFormatMode.LANDSCAPE_169 else VideoFormatMode.PORTRAIT_916
        resolution = if (preferences.getString("resolution", "HD_720") == "FHD_1080") ExportResolution.FHD_1080 else ExportResolution.HD_720
        userEditedTitle = preferences.getBoolean("userEditedTitle", false)
        userEditedArtist = preferences.getBoolean("userEditedArtist", false)
        latestReport = preferences.getString("latestReport", "") ?: ""
        latestExportUri = preferences.getString("export_uri", null)?.let { Uri.parse(it) }

        val savedAudio = audioUri
        val savedCover = coverUri
        val savedBg = bgUri
        val savedLrc = lrcUri
        val savedBgIsVideo = bgIsVideo
        mediaIoExecutor.execute {
            val safeAudio = savedAudio.takeIf { isRestoredMediaUriValid(it) }
            val safeCover = savedCover.takeIf { isRestoredMediaUriValid(it) }
            val safeBg = savedBg.takeIf { isRestoredMediaUriValid(it) }
            val safeLrc = savedLrc.takeIf { isRestoredMediaUriValid(it) }
            val restoreCoverWasCleared = preferences.getBoolean("coverCleared", false)
            val id3 = if (safeAudio != null && safeCover == null && !restoreCoverWasCleared) {
                runCatching { MediaParsers.readId3(this@MainActivity, safeAudio) }.getOrNull()
            } else null
            val restoredCover = if (safeCover != null) {
                runCatching { decodePreviewBitmap(safeCover, 1024) }.getOrNull()
            } else if (restoreCoverWasCleared) {
                null
            } else id3?.cover
            val restoredBg = if (safeBg != null && !savedBgIsVideo) {
                runCatching { decodePreviewBitmap(safeBg, 768) }.getOrNull()
            } else null
            val restoredLrcDocument = safeLrc?.let {
                runCatching {
                    MediaParsers.readLrcDocument(contentResolver, it, File(filesDir, "selected-media"))
                }.getOrDefault(LrcDocument())
            } ?: LrcDocument()
            val restoredLyrics = restoredLrcDocument.lyrics
            val restoredAudioName = safeAudio?.let {
                runCatching { mediaImportRepository.queryDisplayName(it) }.getOrDefault(it.lastPathSegment ?: "audio")
            }
            val restoredBgName = safeBg?.let {
                runCatching { mediaImportRepository.queryDisplayName(it) }.getOrDefault(it.lastPathSegment ?: "background")
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || audioUri != savedAudio || coverUri != savedCover ||
                    bgUri != savedBg || lrcUri != savedLrc
                ) {
                    restoredCover?.takeIf { it !== coverBitmap && !it.isRecycled }?.recycle()
                    restoredBg?.takeIf { it !== bgBitmap && it !== restoredCover && !it.isRecycled }?.recycle()
                    return@runOnUiThread
                }
                if (savedAudio != safeAudio) {
                    audioUri = safeAudio
                    preferences.edit().putString("audioUri", safeAudio?.toString()).apply()
                }
                if (savedCover != safeCover) {
                    coverUri = safeCover
                    preferences.edit().putString("coverUri", safeCover?.toString()).apply()
                }
                if (savedBg != safeBg) {
                    bgUri = safeBg
                    preferences.edit().putString("bgUri", safeBg?.toString()).apply()
                }
                if (savedLrc != safeLrc) {
                    lrcUri = safeLrc
                    preferences.edit().putString("lrcUri", safeLrc?.toString()).apply()
                }
                audioLabel?.text = restoredAudioName ?: "Musiqi seçilməyib"
                coverBitmap = restoredCover
                bgBitmap = restoredBg
                if (safeBg == null) {
                    bgIsVideo = false
                    preferences.edit().putBoolean("bgIsVideo", false).apply()
                } else {
                    bgIsVideo = savedBgIsVideo
                }
                lyrics = restoredLyrics
                lrcMusicNoteMarkers = restoredLrcDocument.musicNoteMarkers
                lrcStatus?.text = when {
                    safeLrc == null -> "LRC faylı seçilməyib."
                    lyrics.isEmpty() && restoredLrcDocument.musicNoteMarkers.isEmpty() -> "LRC oxunmadı və ya boşdur."
                    else -> "✓ " + lyrics.size + " sətir, " + restoredLrcDocument.musicNoteMarkers.size + " not marker oxundu — sözlü görünüş (#16) aktivdir"
                }
                previewTickConfig = buildConfig(false)
                previewClipStartCacheSec = previewTickConfig?.clipStartSec ?: 0.0
                previewRenderer?.setBitmaps(coverBitmap, bgBitmap)
                bgLabel?.text = if (safeBg == null) {
                    "Arxa fon seçilməyib"
                } else {
                    (restoredBgName ?: displayName(safeBg)) + if (savedBgIsVideo) " · video" else " · şəkil"
                }
                previewRenderer?.updateConfig(previewTickConfig ?: ExportConfig(), lyrics)
                updateSeekBounds(computePreviewDurationSec())
                if (safeAudio != null) {
                    val requestedDuration = readDurationSec()
                    if (requestedDuration.isFinite() &&
                        (requestedDuration > 0.0 || previewTrackDurationSec > readClipStart())
                    ) {
                        scheduleAudioFeatureLoad(safeAudio, readClipStart(), requestedDuration)
                    }
                }
                previewSurface?.requestRender()
            }
        }
    }

    private fun saveState() {
        handler.removeCallbacks(stateSaveRunnable)
        handler.postDelayed(stateSaveRunnable, 300L)
    }

    private fun persistStateNow() {
        val editor = preferences.edit()
            .putBoolean("userEditedTitle", userEditedTitle)
            .putBoolean("userEditedArtist", userEditedArtist)
            .putString("audioUri", audioUri?.toString())
            .putString("coverUri", coverUri?.toString())
            .putString("bgUri", bgUri?.toString())
            .putBoolean("coverCleared", coverCleared)
            .putString("lrcUri", lrcUri?.toString())
            .putBoolean("bgIsVideo", bgIsVideo)
            .putFloat(
                "duration",
                (durationEdit?.text?.toString()?.replace(',', '.')?.toFloatOrNull()
                    ?.takeIf { it.isFinite() } ?: selectedDuration.toFloat()).coerceIn(0f, 3600f)
            )
            .putString("theme", themeMode.name)
            .putString("format", formatMode.name)
            .putString("resolution", resolution.name)
            .putFloat("volume", readVolume())
        titleEdit?.let { editor.putString("title", it.text.toString()) }
        artistEdit?.let { editor.putString("artist", it.text.toString()) }
        handleEdit?.let { editor.putString("handle", it.text.toString()) }
        buttonEdit?.let { editor.putString("outroButton", it.text.toString()) }
        doneButtonEdit?.let { editor.putString("doneButton", it.text.toString()) }
        ctaEdit?.let { editor.putString("cta", it.text.toString()) }
        startEdit?.let { editor.putString("clipStart", it.text.toString()) }
        introSwitch?.let { editor.putBoolean("intro", it.isChecked) }
        outroSwitch?.let { editor.putBoolean("outro", it.isChecked) }
        editor.putString("latestReport", latestReport).apply()
    }

    private fun deleteReplacedSelectedMedia(uri: Uri) {
        if (uri.scheme != "file") return
        val path = uri.path ?: return
        val file = File(path)
        val root = File(filesDir, "selected-media")
        if (!isCanonicalFileWithinRoot(file, root)) return
        val canonicalPath = runCatching { file.canonicalPath }.getOrNull() ?: return
        cleanupExecutor.execute {
            synchronized(ExportService.exportLock) {
                if (ExportService.isExporting) return@synchronized
                val selectedUriSnapshot = listOfNotNull(audioUri, coverUri, bgUri, lrcUri)
                val stillReferenced = selectedUriSnapshot.any { active ->
                    active.scheme == "file" &&
                        active.path?.let { runCatching { File(it).canonicalPath }.getOrNull() } == canonicalPath
                }
                if (!stillReferenced && isCanonicalFileWithinRoot(file, root)) {
                    runCatching { file.delete() }
                    preferences.edit().remove("filename:" + uri).apply()
                }
            }
        }
    }

    private fun cleanupSelectedMedia() {
        val activeUris = listOfNotNull(audioUri, coverUri, bgUri, lrcUri)
        val activePaths = activeUris.filter { it.scheme == "file" }
            .mapNotNull { uri -> uri.path?.let { runCatching { File(it).canonicalPath }.getOrNull() } }
            .toSet()
        val activeUriKeys = activeUris.map { it.toString() }.toSet()
        val staleNameKeys = preferences.all.keys.filter {
            it.startsWith("filename:") && it.removePrefix("filename:") !in activeUriKeys
        }
        cleanupExecutor.execute {
            synchronized(ExportService.exportLock) {
                if (ExportService.isExporting) return@synchronized
                if (staleNameKeys.isNotEmpty()) {
                    preferences.edit().apply { staleNameKeys.forEach { remove(it) } }.apply()
                }
                val directory = File(filesDir, "selected-media")
                val oldFilesBefore = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
                directory.listFiles()?.forEach { file ->
                    val canonical = runCatching { file.canonicalPath }.getOrNull()
                    if (canonical != null && canonical !in activePaths &&
                        file.lastModified() < oldFilesBefore
                    ) runCatching { file.delete() }
                }
            }
        }
    }

    private fun installRepeatStep(button: Button, delta: Double) {
        var repeated = false
        var repeatStartedAt = 0L
        val repeat = object : Runnable {
            override fun run() {
                repeated = true
                val elapsed = SystemClock.elapsedRealtime() - repeatStartedAt
                val step = if (elapsed >= 1400L) 0.05 else 0.01
                changeStart(if (delta < 0.0) -step else step)
                handler.postDelayed(this, 65L)
            }
        }
        button.setOnClickListener {
            if (!repeated) changeStart(delta) else updatePreviewConfig()
        }
        button.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {}
            override fun onViewDetachedFromWindow(view: View) {
                handler.removeCallbacks(repeat)
                activeRepeatCallbacks.remove(repeat)
                repeatStepActive = false
                if (repeated) updatePreviewConfig()
                view.isPressed = false
            }
        })
        button.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    repeated = false
                    repeatStepActive = true
                    repeatStartedAt = SystemClock.elapsedRealtime()
                    activeRepeatCallbacks.add(repeat)
                    handler.postDelayed(repeat, 320L)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val inside = event.x >= 0f && event.x <= view.width &&
                        event.y >= 0f && event.y <= view.height
                    if (!inside) {
                        handler.removeCallbacks(repeat)
                        activeRepeatCallbacks.remove(repeat)
                        repeated = true
                        view.isPressed = false
                    }
                    false
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(repeat)
                    activeRepeatCallbacks.remove(repeat)
                    repeatStepActive = false
                    if (repeated) updatePreviewConfig()
                    view.isPressed = false
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(repeat)
                    activeRepeatCallbacks.remove(repeat)
                    repeatStepActive = false
                    if (repeated) {
                        view.performClick()
                        true
                    } else false
                }
                else -> false
            }
        }
    }

    private fun observeField(edit: EditText, changed: () -> Unit) {
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { changed() }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun readDurationSec(): Double {
        val raw = durationEdit?.text?.toString() ?: selectedDuration.toString()
        if (raw.isBlank()) return 0.0
        return raw.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..3600.0 }
            ?: Double.NaN
    }

    private fun updateLiveSummary() {
        val summary = liveSummary ?: return
        val start = readClipStart()
        val duration = readDurationSec()
        val trackDuration = previewTrackDurationSec
        if (!start.isFinite()) {
            summary.text = "Başlanğıc vaxt düzgün deyil. Saniyə ilə rəqəm daxil edin və ya 00:00 formatında yazın."
            return
        }
        if (!duration.isFinite()) {
            summary.text = "Video müddəti düzgün deyil. Saniyə ilə rəqəm daxil edin və ya sahəni boş saxlayın."
            return
        }
        val effective = if (duration > 0.0) duration else max(0.0, trackDuration - start)
        val end = start + effective
        val lineCount = lyrics.count { it.timeSec >= start - 0.05 && it.timeSec <= end }
        val shortTail = duration > 0.0 && trackDuration > 0.0 && trackDuration - start < duration
        summary.text = buildString {
            append("Musiqi hissəsi: ").append(formatTime(start)).append(" → ").append(formatTime(end))
            append("\nÜmumi müddət: ").append(formatTime(effective))
            append(" · LRC sətirləri: ").append(lineCount)
            if (shortTail) append("\nMusiqi faylı qısa olduğuna görə son hissə səssiz olacaq.")
        }
    }

    private fun restoreExportStatus(): Boolean {
        val previousReport = latestReport
        val previousUri = latestExportUri
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val state = prefs.getString("export_state", null) ?: return false
        val done = prefs.getInt("export_completed", 0)
        val total = prefs.getInt("export_total", 0)
        val message = prefs.getString("export_message", "") ?: ""
        val elapsed = prefs.getLong("export_elapsed", 0L)
        val eta = prefs.getLong("export_eta", -1L)
        when (state) {
            ExportService.STATE_PROGRESS -> {
                if (ExportService.isExporting) {
                    progressBar.progress = if (total > 0) done * 100 / total else 0
                    progressText.text = progressBar.progress.toString() + "%"
                    progressDetail.text = message + "\nKeçən vaxt: " + formatDuration(elapsed) +
                        " · Təxmini qalan: " + if (eta >= 0L) formatDuration(eta) else "hesablanır"
                    showProgress(true)
                } else {
                    showProgress(false)
                    latestReport = "Tətbiq bağlandığı üçün əvvəlki ixrac dayandırılıb."
                    preferences.edit().putString("latestReport", latestReport).putString("export_state", ExportService.STATE_FAILED).apply()
                }
            }
            ExportService.STATE_DONE -> {
                showProgress(false)
                latestReport = message
                latestExportUri = prefs.getString("export_uri", null)?.let { Uri.parse(it) }
            }
            ExportService.STATE_FAILED, ExportService.STATE_CANCELLED -> {
                showProgress(false)
                latestReport = message
                if (latestReport.isBlank()) latestReport = if (state == ExportService.STATE_CANCELLED) "İxrac ləğv edildi." else "İxrac tamamlanmadı."
            }
        }
        return previousReport != latestReport || previousUri != latestExportUri
    }

    private fun formatDuration(milliseconds: Long): String {
        val seconds = (milliseconds.coerceAtLeast(0L) / 1000L).toInt()
        return String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    }

    private fun openExport(uri: Uri) {
        if (uri.scheme != "content") {
            toast("Yalnız MediaStore content:// video ünvanı açıla bilər.")
            return
        }
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(open) }
            .onFailure { toast("Video açmaq üçün uyğun tətbiq tapılmadı.") }
    }

    private fun statusText(uri: Uri?, empty: String): TextView {
        val initial = if (uri == null) empty else displayName(uri)
        val status = text(initial, 12, MUTED)
        if (uri != null && uri != audioUri && uri != bgUri) {
            status.tag = uri
            mediaIoExecutor.execute {
                val resolved = runCatching { mediaImportRepository.queryDisplayName(uri) }.getOrDefault(initial)
                runOnUiThread {
                    if (status.tag == uri && !isFinishing && !isDestroyed) status.text = resolved
                }
            }
        }
        return status
    }

    private fun actionRow(title: String, status: TextView, actionLabel: String = "SEÇ", action: () -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = glassSurface(dp(17), false)
            setPadding(dp(14), dp(12), dp(12), dp(12))
            isClickable = true
            isFocusable = true
            foreground = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x22FFFFFF),
                null,
                rounded(Color.WHITE, dp(17))
            )
            setOnClickListener { action() }
        }
        val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        labels.addView(text(title, 14, Color.WHITE, true))
        status.textSize = 11f
        status.setTextColor(MUTED)
        labels.addView(status, margin(0, 3, 0, 0))
        box.addView(labels)
        val choose = text(actionLabel, 10, ACCENT_B, true).apply {
            background = rounded(0x2238BDF8, dp(11))
            setPadding(dp(11), dp(9), dp(11), dp(9))
            letterSpacing = 0.04f
        }
        box.addView(choose)
        return box.also { it.layoutParams = margin(0, 5, 0, 5) }
    }

    private fun radioRow(title: String, options: List<String>, selected: Int, changed: (Int) -> Unit): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(4)) }
        box.addView(text(title, 13, MUTED))
        val group = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        options.forEachIndexed { index, value ->
            val radio = RadioButton(this).apply {
                text = value
                setTextColor(Color.WHITE)
                buttonTintList = android.content.res.ColorStateList.valueOf(ACCENT_B)
                minHeight = dp(48)
                id = View.generateViewId()
                isChecked = index == selected
            }
            group.addView(radio, RadioGroup.LayoutParams(0, -2, 1f))
        }
        group.setOnCheckedChangeListener { g, id ->
            val index = (0 until g.childCount).firstOrNull { g.getChildAt(it).id == id } ?: return@setOnCheckedChangeListener
            changed(index)
        }
        box.addView(group)
        return box
    }

    private fun editField(hint: String, value: String): EditText =
        EditText(this).apply {
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(MUTED)
            minHeight = dp(48)
            val maxLength = when (hint) {
                "Musiqi adı" -> 100
                "Sənətçi adı" -> 80
                "Səhifə adı" -> 30
                "Düymə mətni" -> 16
                "Basılandan sonra" -> 18
                "Alt yazı" -> 80
                else -> 32
            }
            filters = arrayOf(InputFilter.LengthFilter(maxLength))
            inputType = when {
                hint.startsWith("Video müddəti") -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                hint.startsWith("Başlanğıc vaxtı") -> InputType.TYPE_CLASS_TEXT
                hint == "Səhifə adı" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            }
            setHint(hint)
            textSize = 14f
            setText(value)
            background = glassSurface(dp(14), false)
            setPadding(dp(14), 0, dp(14), 0)
            layoutParams = margin(0, 6, 0, 6)
        }

    private fun sectionTitle(value: String): TextView =
        text(value, 14, ACCENT_B, true).also {
            it.letterSpacing = 0.035f
            it.layoutParams = margin(2, 23, 0, 10)
        }

    private fun pillButton(value: String, action: (() -> Unit)? = null): Button =
        Button(this).apply {
            text = value
            textSize = 13f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(25, 58, 86), Color.rgb(13, 31, 51))
            ).apply {
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), 0x4438BDF8)
            }
            elevation = dp(1).toFloat()
            setPadding(dp(12), 0, dp(12), 0)
            action?.let { click -> setOnClickListener { click() } }
        }

    private fun glassSurface(radius: Int, highlighted: Boolean): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            if (highlighted) intArrayOf(0xFF132B43.toInt(), 0xFF0A1525.toInt())
            else intArrayOf(0xEE111D2D.toInt(), 0xEE0A1422.toInt())
        ).apply {
            cornerRadius = radius.toFloat()
            setStroke(dp(1), if (highlighted) 0x6656C9F5 else 0x33D8EFFF)
        }

    private fun text(value: String, size: Int, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun rounded(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = radius.toFloat() }

    private fun margin(left: Int, top: Int, right: Int, bottom: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(left), dp(top), dp(right), dp(bottom)) }

    private fun showProgress(show: Boolean) {
        progressBox.visibility = if (show) View.VISIBLE else View.GONE
        startButton?.isEnabled = !show
        homeScrollContent?.setPadding(0, dp(8), 0, dp(if (show) 186 else 26))
    }

    private fun displayName(uri: Uri): String =
        preferences.getString("filename:" + uri, null)
            ?: uri.lastPathSegment ?: uri.toString()

    private fun readClipStart(): Double {
        val field = startEdit ?: return preferences.getString("clipStart", "0:00.00")?.let { parseTime(it) } ?: 0.0
        return parseTime(field.text.toString())
    }

    private fun parseTime(value: String): Double = TimeFormat.parse(value)

    private fun formatTime(seconds: Double): String = TimeFormat.formatCentiseconds(seconds)

    private fun readVolume(): Float = volumeBar?.let { it.progress / 100f } ?: preferences.getFloat("volume", 0.72f)
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    companion object {
        private const val PREFS_NAME = "lgmp_tiktok_prefs_v2"
        private const val TAB_HOME = "home"
        private const val TAB_FILES = "files"
        private const val PICK_AUDIO = 2101
        private const val PICK_COVER = 2102
        private const val PICK_BACKGROUND = 2103
        private const val PICK_LRC = 2104
        private const val MUTED = 0xFF9BAFC7.toInt()
        private const val ACCENT_B = 0xFF9CEBFF.toInt()
    }
}