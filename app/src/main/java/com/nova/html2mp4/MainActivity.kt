package com.nova.html2mp4

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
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
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Locale
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var pageHost: FrameLayout
    private lateinit var previewFrame: AspectFrameLayout
    private lateinit var previewSurface: GLSurfaceView
    private lateinit var previewRenderer: PreviewRenderer
    private lateinit var previewErrorLabel: TextView
    private lateinit var progressBox: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var progressDetail: TextView
    private lateinit var liveSummary: TextView
    private lateinit var startButton: Button
    private lateinit var lrcStatus: TextView
    private lateinit var audioLabel: TextView
    private lateinit var coverLabel: TextView
    private lateinit var bgLabel: TextView
    private lateinit var startEdit: EditText
    private lateinit var durationEdit: EditText
    private lateinit var titleEdit: EditText
    private lateinit var artistEdit: EditText
    private lateinit var handleEdit: EditText
    private lateinit var buttonEdit: EditText
    private lateinit var doneButtonEdit: EditText
    private lateinit var ctaEdit: EditText
    private lateinit var volumeBar: SeekBar
    private lateinit var seekPreview: SeekBar
    private lateinit var currentPosition: TextView
    private lateinit var introSwitch: Switch
    private lateinit var outroSwitch: Switch

    private var audioUri: Uri? = null
    private var coverUri: Uri? = null
    private var bgUri: Uri? = null
    private var lrcUri: Uri? = null
    private var bgIsVideo = false
    private var selectedDuration = 30.0
    private var themeMode = ThemeMode.ARCTIC
    private var formatMode = VideoFormatMode.PORTRAIT_916
    private var resolution = ExportResolution.HD_720
    private var previewTimeSec = 0.0
    private var previewPlaying = false
    private var previewAudioComplete = false
    private var previewSurfaceActive = false
    private var isResumedState = false
    private var activeTab = TAB_HOME
    private var mediaPlayer: MediaPlayer? = null
    private var previewStartRealtime = 0L
    private var previewStartOffset = 0.0
    private var coverBitmap: Bitmap? = null
    private var bgBitmap: Bitmap? = null
    private var lyrics: List<LyricLine> = emptyList()
    private var latestReport = ""
    private var latestExportUri: Uri? = null
    private var receiverRegistered = false
    private var startupFailed = false
    private val handler = Handler(Looper.getMainLooper())
    private val preferences by lazy { getSharedPreferences(PREFS_NAME, MODE_PRIVATE) }

    private val previewTick = object : Runnable {
        override fun run() {
            if (!previewPlaying) return
            previewTimeSec = previewStartOffset + (SystemClock.elapsedRealtime() - previewStartRealtime) / 1000.0
            val previewDuration = computePreviewDurationSec()
            updateSeekBounds(previewDuration)
            seekPreview.progress = (previewTimeSec * 100.0).toInt().coerceIn(0, seekPreview.max)
            currentPosition.text = formatTime(previewTimeSec)
            if (::previewRenderer.isInitialized) {
                previewRenderer.updateTime(previewTimeSec, true)
            }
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
                    latestReport = "İxrac ləğv edildi."
                    toast(latestReport)
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                ExportService.STATE_DONE -> {
                    showProgress(false)
                    progressBar.progress = 100
                    latestReport = intent.getStringExtra(ExportService.EXTRA_MESSAGE) ?: "İxrac tamamlandı."
                    val uri = intent.getStringExtra(ExportService.EXTRA_URI)
                    latestExportUri = uri?.let(Uri::parse)
                    if (uri != null) preferences.edit().putString("report:" + uri, latestReport).apply()
                    preferences.edit().putString("latestReport", latestReport)
                        .putString("latestExportUri", uri)
                        .putString("export_state", ExportService.STATE_DONE)
                        .apply()
                    toast("MP4 hazırdır.")
                    if (activeTab == TAB_FILES) renderFiles() else renderHome()
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                ExportService.STATE_FAILED -> {
                    showProgress(false)
                    latestReport = intent.getStringExtra(ExportService.EXTRA_MESSAGE) ?: "Naməlum ixrac xətası."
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
            window.statusBarColor = Color.rgb(5, 8, 15)
            window.navigationBarColor = Color.rgb(5, 8, 15)
            restoreState()
            buildShell()
            renderHome()
            if (ExportService.isExporting) showProgress(true)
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
        restoreExportStatus()
    }

    override fun onPause() {
        isResumedState = false
        pausePreviewSurface()
        if (receiverRegistered) {
            runCatching { unregisterReceiver(statusReceiver) }
            receiverRegistered = false
        }
        super.onPause()
    }

    override fun onDestroy() {
        stopPreview()
        pausePreviewSurface()
        mediaPlayer?.release()
        mediaPlayer = null
        val c = coverBitmap
        val b = bgBitmap
        coverBitmap = null
        bgBitmap = null
        if (::previewRenderer.isInitialized) {
            previewRenderer.clearExternalBitmaps()
        }
        b?.takeIf { it !== c && !it.isRecycled }?.recycle()
        c?.takeIf { !it.isRecycled }?.recycle()
        super.onDestroy()
    }

    private fun pausePreviewSurface() {
        if (::previewSurface.isInitialized && previewSurfaceActive) {
            runCatching { previewSurface.queueEvent { previewRenderer.releaseOnGlThread() } }
            runCatching { previewSurface.onPause() }
            previewSurfaceActive = false
        }
    }

    private fun resumePreviewSurface() {
        if (::previewSurface.isInitialized && !previewSurfaceActive) {
            runCatching { previewSurface.onResume() }
            previewSurfaceActive = true
        }
    }

    private fun buildShell() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(5, 8, 15))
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
        pausePreviewSurface()
        pageHost.removeAllViews()
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(26))
        }
        scroll.addView(content)
        content.addView(text("HTML2MP4", 26, Color.WHITE, true))
        content.addView(text("Liquid Glass · Offline Export", 13, MUTED), margin(0, 2, 0, 14))
        buildPreview(content)
        content.addView(sectionTitle("Musiqi və media"))
        audioLabel = statusText(audioUri, "Musiqi seçilməyib")
        content.addView(actionRow("Musiqi seç", audioLabel) { launchPicker(PICK_AUDIO) })
        titleEdit = editField("Musiqi adı", preferences.getString("title", "Midnight Echoes") ?: "Midnight Echoes")
        artistEdit = editField("Sənətçi adı", preferences.getString("artist", "Luna Ray") ?: "Luna Ray")
        content.addView(titleEdit)
        content.addView(artistEdit)
        coverLabel = statusText(coverUri, "Albom şəkli seçilməyib")
        content.addView(actionRow("Albom şəkli · Şəkil seç", coverLabel) { launchPicker(PICK_COVER) })
        bgLabel = statusText(bgUri, "Arxa fon seçilməyib")
        content.addView(actionRow("Arxa fon · Şəkil / video", bgLabel) { launchPicker(PICK_BACKGROUND) })
        lrcStatus = text(
            if (lyrics.isEmpty()) "LRC söz faylı (ixtiyari) — seçilməyib"
            else "✓ " + lyrics.size + " sətir oxundu — sözlü görünüş (#16) aktivdir",
            12, MUTED
        )
        content.addView(actionRow("LRC söz faylı · Fayl seç", lrcStatus) { launchPicker(PICK_LRC) })
        content.addView(pillButton("LRC faylını sil  ×") {
            lrcUri = null
            lyrics = emptyList()
            saveState()
            renderHome()
        }, margin(0, 4, 0, 10))

        content.addView(sectionTitle("Rəng və video formatı"))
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

        content.addView(sectionTitle("Giriş və bitiş · I-04 / O-06"))
        handleEdit = editField("Səhifə adı", preferences.getString("handle", "@midnight.vibes") ?: "@midnight.vibes")
        buttonEdit = editField("Düymə mətni", preferences.getString("outroButton", "İzlə") ?: "İzlə")
        doneButtonEdit = editField("Basılandan sonra", preferences.getString("doneButton", "İzlənildi") ?: "İzlənildi")
        ctaEdit = editField("Alt yazı", preferences.getString("cta", "Yeni musiqilər üçün izləmədə qal") ?: "Yeni musiqilər üçün izləmədə qal")
        content.addView(handleEdit)
        content.addView(buttonEdit)
        content.addView(doneButtonEdit)
        content.addView(ctaEdit)
        observeField(titleEdit) { updatePreviewConfig() }
        observeField(artistEdit) { updatePreviewConfig() }
        observeField(handleEdit) { updatePreviewConfig() }
        observeField(buttonEdit) { updatePreviewConfig() }
        observeField(doneButtonEdit) { updatePreviewConfig() }
        observeField(ctaEdit) { updatePreviewConfig() }
        introSwitch = Switch(this).apply {
            text = "I-04 Giriş"
            setTextColor(Color.WHITE)
            isChecked = preferences.getBoolean("intro", true)
            setOnCheckedChangeListener { _, _ -> updatePreviewConfig() }
        }
        outroSwitch = Switch(this).apply {
            text = "O-06 Bitiş"
            setTextColor(Color.WHITE)
            isChecked = preferences.getBoolean("outro", true)
            setOnCheckedChangeListener { _, _ -> updatePreviewConfig() }
        }
        content.addView(introSwitch)
        content.addView(outroSwitch)

        content.addView(sectionTitle("Önizləmə və vaxt"))
        content.addView(text("Musiqinin başlama saniyəsini 0.01s dəqiqliklə seçin.", 12, MUTED))
        startEdit = editField("Başlanğıc vaxtı (MM:SS.cc)", formatTimeCentiseconds(readClipStart()))
        val stepRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val minusStep = pillButton("-0.01s") { changeStart(-0.01); updatePreviewConfig() }
        val plusStep = pillButton("+0.01s") { changeStart(0.01); updatePreviewConfig() }
        installRepeatStep(minusStep, -0.01)
        installRepeatStep(plusStep, 0.01)
        stepRow.addView(minusStep, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) })
        stepRow.addView(plusStep, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) })
        stepRow.addView(pillButton("Cari yeri götür") {
            val seconds = mediaPlayer?.currentPosition?.div(1000.0) ?: previewTimeSec
            startEdit.setText(formatTimeCentiseconds(seconds))
        }, LinearLayout.LayoutParams(0, dp(42), 1.3f))
        content.addView(startEdit)
        content.addView(stepRow, margin(0, 8, 0, 8))
        content.addView(pillButton("Seçilən yerdən dinlə") { playSelectedPosition() }, margin(0, 0, 0, 12))
        durationEdit = editField("Video müddəti · saniyə (0 = sona qədər)", selectedDuration.toInt().toString())
        content.addView(durationEdit)
        observeField(startEdit) { updatePreviewConfig(); updateLiveSummary() }
        observeField(durationEdit) { updatePreviewConfig(); updateLiveSummary() }
        val presets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("15s" to 15.0, "30s" to 30.0, "60s" to 60.0, "Tam" to 0.0).forEach { item ->
            presets.addView(pillButton(item.first) {
                selectedDuration = item.second
                durationEdit.setText(if (item.second == 0.0) "0" else item.second.toInt().toString())
                updateLiveSummary()
                updatePreviewConfig()
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(5) })
        }
        content.addView(presets, margin(0, 8, 0, 10))
        liveSummary = text("", 12, MUTED)
        content.addView(liveSummary, margin(0, 2, 0, 8))
        volumeBar = SeekBar(this).apply {
            max = 100
            progress = (preferences.getFloat("volume", 0.72f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val volume = progress / 100f
                    runCatching { mediaPlayer?.setVolume(volume, volume) }
                    if (::previewRenderer.isInitialized) {
                        previewRenderer.updateConfig(buildConfig(false), lyrics)
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) { saveState() }
            })
        }
        content.addView(text("Səs səviyyəsi", 13, MUTED), margin(0, 10, 0, 0))
        content.addView(volumeBar)
        content.addView(pillButton("↺ Önizləməni təkrar izlə") {
            replayPreviewFromStart()
        }, margin(0, 8, 0, 12))
        startButton = pillButton("MP4 İxrac et") { beginExport() }
        startButton.textSize = 16f
        content.addView(startButton, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(14) })
        if (latestReport.isNotBlank()) {
            val reportCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(Color.rgb(13, 23, 41), dp(18))
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            reportCard.addView(text("Son ixrac hesabatı", 15, Color.WHITE, true))
            reportCard.addView(text(latestReport, 12, MUTED), margin(0, 7, 0, 8))
            latestExportUri?.let { uri ->
                reportCard.addView(pillButton("Videonu aç") { openExport(uri) })
            }
            content.addView(reportCard, margin(0, 14, 0, 0))
        }
        pageHost.addView(scroll)
        updateLiveSummary()
        previewRenderer.setBitmaps(coverBitmap, bgBitmap)
        previewRenderer.updateConfig(buildConfig(false), lyrics)
        previewRenderer.updateTime(previewTimeSec, previewPlaying)
        if (audioUri != null && mediaPlayer == null) runCatching { resetPreviewPlayer() }
        if (isResumedState) resumePreviewSurface()
    }

    private fun buildPreview(parent: LinearLayout) {
        previewFrame = AspectFrameLayout(this).apply {
            aspectRatio = if (formatMode == VideoFormatMode.PORTRAIT_916) 9f / 16f else 16f / 9f
            setBackgroundColor(Color.rgb(5, 8, 15))
        }
        previewSurface = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 0, 0)
            preserveEGLContextOnPause = false
            previewRenderer = PreviewRenderer()
            setRenderer(previewRenderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        previewFrame.addView(previewSurface, FrameLayout.LayoutParams(-1, -1))
        previewErrorLabel = text("", 12, Color.WHITE).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = rounded(Color.rgb(13, 23, 41), dp(16))
            visibility = View.GONE
        }
        previewFrame.addView(previewErrorLabel, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
            setMargins(dp(18), dp(18), dp(18), dp(18))
        })
        parent.addView(
            previewFrame,
            LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
        )
        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        currentPosition = text(formatTime(previewTimeSec), 12, MUTED)
        seekPreview = SeekBar(this).apply {
            max = (computePreviewDurationSec() * 100.0).toInt().coerceAtLeast(100)
            progress = (previewTimeSec * 100.0).toInt().coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        previewTimeSec = progress / 100.0
                        currentPosition.text = formatTime(previewTimeSec)
                        if (::previewRenderer.isInitialized) {
                            previewRenderer.updateTime(previewTimeSec, previewPlaying)
                        }
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    if (previewPlaying) {
                        previewStartOffset = previewTimeSec
                        previewStartRealtime = SystemClock.elapsedRealtime()
                        runCatching {
                            mediaPlayer?.seekTo(((readClipStart() + previewTimeSec) * 1000.0).toInt())
                        }
                    }
                }
            })
        }
        tools.addView(currentPosition)
        tools.addView(seekPreview, LinearLayout.LayoutParams(0, dp(36), 1f).apply { marginStart = dp(8) })
        tools.addView(pillButton("▶ / Ⅱ") { togglePreview() })
        parent.addView(tools)
    }

    private inner class PreviewRenderer : GLSurfaceView.Renderer {
        private val mediaLock = Object()
        private val fonts = InterFonts.load(this@MainActivity)
        private val overlays = OverlayRenderer(this@MainActivity)
        @Volatile private var config = ExportConfig()
        @Volatile private var previewLyrics: List<LyricLine> = emptyList()
        @Volatile private var timeSec = 0.0
        @Volatile private var playing = false
        private var externalCover: Bitmap? = null
        private var externalBg: Bitmap? = null
        private val pendingRecycle = ArrayList<Bitmap>()
        private var ownedFallback: Bitmap? = null
        private var shader: LiquidGlassShader? = null
        private var videoReader: BgVideoFrameReader? = null
        private var videoReaderUri: Uri? = null
        private var surfaceWidth = 1
        private var surfaceHeight = 1

        fun updateConfig(value: ExportConfig, lyricLines: List<LyricLine>) {
            config = value
            previewLyrics = lyricLines
        }

        fun setBitmaps(newCover: Bitmap?, newBg: Bitmap?) {
            synchronized(mediaLock) {
                val oldCover = externalCover
                val oldBg = externalBg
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
            synchronized(mediaLock) {
                externalCover = null
                externalBg = null
                pendingRecycle.clear()
            }
        }

        fun updateTime(time: Double, isPlaying: Boolean) {
            timeSec = time.coerceAtLeast(0.0)
            playing = isPlaying
        }

        private fun ensureVideoReader(cfg: ExportConfig) {
            val uri = if (cfg.bgIsVideo) cfg.bgUri else null
            if (uri == videoReaderUri && videoReader != null) return
            videoReader?.let { old ->
                runCatching { old.releaseGl() }
                runCatching { old.close() }
            }
            videoReader = null
            videoReaderUri = uri
            if (uri != null) {
                videoReader = runCatching {
                    BgVideoFrameReader(this@MainActivity, uri, 384).apply { initializeGl() }
                }.onFailure { error ->
                    runOnUiThread { toast("Video fonu açıla bilmədi: " + (error.message ?: "xəta")) }
                }.getOrNull()
            }
        }

        fun releaseOnGlThread() {
            videoReader?.let {
                runCatching { it.releaseGl() }
                runCatching { it.close() }
            }
            videoReader = null
            videoReaderUri = null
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
            try {
                val readyShader = LiquidGlassShader()
                readyShader.initialize(this@MainActivity)
                shader = readyShader
                synchronized(mediaLock) {
                    if (ownedFallback == null || ownedFallback!!.isRecycled) {
                        ownedFallback = runCatching {
                            MediaParsers.createDefaultCover(512, fonts.light, fonts.regular)
                        }.getOrElse {
                            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                                eraseColor(Color.rgb(12, 30, 48))
                            }
                        }
                    }
                }
                runOnUiThread {
                    if (::previewErrorLabel.isInitialized) previewErrorLabel.visibility = View.GONE
                }
            } catch (error: Throwable) {
                shader = null
                Log.e("HTML2MP4", "Preview OpenGL initialization failed", error)
                runOnUiThread {
                    if (::previewErrorLabel.isInitialized) {
                        previewErrorLabel.text = "OpenGL önizləməsi başlatılmadı. İxrac funksiyası ayrıca yoxlanıla bilər.\n" +
                            (error.message ?: error.javaClass.simpleName)
                        previewErrorLabel.visibility = View.VISIBLE
                    }
                }
            }
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            surfaceWidth = max(1, width)
            surfaceHeight = max(1, height)
            GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        }

        override fun onDrawFrame(gl: GL10?) {
            try {
                val s = shader ?: run {
                    GLES30.glClearColor(0.02f, 0.03f, 0.06f, 1f)
                    GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                    return
                }
                val activeCover: Bitmap
                val activeBg: Bitmap
                val toRecycle: List<Bitmap>
                synchronized(mediaLock) {
                    toRecycle = if (pendingRecycle.isNotEmpty()) {
                        pendingRecycle.toList().also { pendingRecycle.clear() }
                    } else emptyList()
                    val fallback = ownedFallback
                    activeCover = externalCover?.takeIf { !it.isRecycled }
                        ?: fallback?.takeIf { !it.isRecycled }
                        ?: return
                    activeBg = externalBg?.takeIf { !it.isRecycled } ?: activeCover
                }

                val cfg = config
                val activeLyrics = previewLyrics
                val t = timeSec
                val isPlayingNow = playing
                val showLiveIdle = !isPlayingNow && t == 0.0
                val hasLrc = activeLyrics.isNotEmpty()
                ensureVideoReader(cfg)
                val bgFrame = videoReader?.let { runCatching { it.frameAt(t) }.getOrNull() } ?: activeBg
                val w = surfaceWidth
                val h = surfaceHeight

                val actualTrackDuration = mediaPlayer?.let { runCatching { it.duration / 1000.0 }.getOrDefault(0.0) } ?: 0.0
                val fallbackTrackDuration = cfg.clipStartSec + max(if (cfg.clipDurationSec > 0.0) cfg.clipDurationSec else 30.0, 180.0)
                val timeline = ExactTimeline(cfg, if (actualTrackDuration > 0.0) actualTrackDuration else fallbackTrackDuration)
                val activePlaying = isPlayingNow && !timeline.isSilentTail(t)

                val eq = if (activePlaying) {
                    val bars = FloatArray(5) { i ->
                        val w1 = sin(t * 5.2 + i * 1.45)
                        val w2 = sin(t * 8.4 + i * 2.6)
                        (0.46 + 0.30 * w1 + 0.18 * w2).toFloat().coerceIn(0.16f, 0.96f)
                    }
                    val bass = (0.4 + 0.4 * sin(t * 4.5)).toFloat().coerceIn(0f, 1f)
                    EqFrame(bars, bass)
                } else {
                    EqFrame(floatArrayOf(0.24f, 0.44f, 0.64f, 0.44f, 0.24f), 0f)
                }

                val lyricRowCount = if (hasLrc) {
                    LrcPerspectiveRenderer.estimateRowCount(
                        w, h, t, timeline.safeClipStartSec, activeLyrics, cfg.formatMode, fonts.bold
                    )
                } else 1

                val transform = if (showLiveIdle) {
                    StageTransform()
                } else {
                    overlays.stageTransformAt(t, cfg, timeline)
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
                    showLiveIdle = showLiveIdle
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
                        clipStartSec = timeline.safeClipStartSec,
                        lyricsVisible = if (showLiveIdle) true else timeline.lyricsAllowed(t),
                        stageScale = transform.scale,
                        stageOffsetYCss = transform.offsetYCss,
                        cardAlpha = transform.alpha,
                        cardBlur = transform.blurPx,
                        playingSmooth = if (showLiveIdle) 0f else timeline.playingSmoothAt(t),
                        lyricRowCount = lyricRowCount,
                        instantLrc = showLiveIdle
                    )
                } finally {
                    overlay.recycle()
                }
                toRecycle.forEach { old ->
                    if (old !== activeCover && old !== activeBg && !old.isRecycled) old.recycle()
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

    private fun renderFiles() {
        pausePreviewSurface()
        pageHost.removeAllViews()
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(26))
        }
        content.addView(text("Çəkiliş jurnalı", 24, Color.WHITE, true))
        content.addView(text("Movies/HTML2MP4 qovluğunda saxlanılan ixraclar", 12, MUTED), margin(0, 4, 0, 16))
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
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.SIZE
        )
        val selection = MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.IS_PENDING + "=0"
        val rows = ArrayList<Triple<Uri, String, Long>>()
        contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, projection, selection,
            arrayOf(Environment.DIRECTORY_MOVIES + "/HTML2MP4/"),
            MediaStore.MediaColumns.DATE_ADDED + " DESC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            while (cursor.moveToNext()) {
                val uri = Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cursor.getLong(idCol).toString())
                rows.add(Triple(uri, cursor.getString(nameCol) ?: "HTML2MP4.mp4", cursor.getLong(sizeCol)))
            }
        }
        if (rows.isEmpty()) content.addView(text("Hələ ixrac edilmiş video yoxdur.", 13, MUTED))
        rows.forEach { row ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(Color.rgb(13, 23, 41), dp(18))
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            card.addView(text(row.second, 15, Color.WHITE, true))
            card.addView(text(String.format(Locale.US, "%.1f MB", row.third / 1024.0 / 1024.0), 12, MUTED), margin(0, 4, 0, 8))
            val report = preferences.getString("report:" + row.first, null)
            if (!report.isNullOrBlank()) card.addView(text(report, 11, MUTED), margin(0, 0, 0, 8))
            card.addView(pillButton("Videonu aç") {
                val open = Intent(Intent.ACTION_VIEW).setDataAndType(row.first, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                runCatching { startActivity(open) }.onFailure { toast("Video açmaq üçün uyğun tətbiq tapılmadı.") }
            })
            content.addView(card, margin(0, 0, 0, 10))
        }
        content.addView(pillButton("↻ Yenilə") { renderFiles() }, margin(0, 12, 0, 0))
        scroll.addView(content)
        pageHost.addView(scroll)
    }

    private fun switchTab(tab: String) {
        if (tab != TAB_HOME) stopPreview()
        activeTab = tab
        if (tab == TAB_HOME) renderHome() else renderFiles()
    }

    private fun launchPicker(request: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = when (request) {
                PICK_AUDIO -> "audio/*"
                PICK_COVER -> "image/*"
                PICK_BACKGROUND -> "*/*"
                else -> "*/*"
            }
            if (request == PICK_BACKGROUND) putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
            if (request == PICK_LRC) {
                type = "*/*"
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, request)
    }

    @Deprecated("Document picker callback retained for minSdk 29.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        when (requestCode) {
            PICK_AUDIO -> {
                audioUri = uri
                val id3 = runCatching { MediaParsers.readId3(this, uri) }.getOrNull()
                if (!id3?.title.isNullOrBlank()) titleEdit.setText(id3?.title)
                else titleEdit.setText(displayName(uri).substringBeforeLast('.', displayName(uri)).take(100))
                if (!id3?.artist.isNullOrBlank()) artistEdit.setText(id3?.artist)
                if (coverUri == null) id3?.cover?.let { updateCoverBitmap(it) }
                audioLabel.text = displayName(uri)
                resetPreviewPlayer()
                updatePreviewConfig()
            }
            PICK_COVER -> {
                coverUri = uri
                runCatching { decodePreviewBitmap(uri, 1024) }
                    .onSuccess {
                        updateCoverBitmap(it)
                        coverLabel.text = displayName(uri)
                    }
                    .onFailure { toast(it.message ?: "Şəkil açıla bilmədi.") }
                updatePreviewConfig()
            }
            PICK_BACKGROUND -> {
                bgUri = uri
                val name = displayName(uri)
                val mime = contentResolver.getType(uri).orEmpty()
                bgIsVideo = mime.startsWith("video/") || Regex("""\.(mp4|webm|mov|m4v)$""", RegexOption.IGNORE_CASE).containsMatchIn(name)
                if (!bgIsVideo) {
                    runCatching { decodePreviewBitmap(uri, 768) }
                        .onSuccess { updateBackgroundBitmap(it) }
                        .onFailure { toast(it.message ?: "Fon şəkli açıla bilmədi.") }
                } else {
                    bgBitmap = null
                    if (::previewRenderer.isInitialized) previewRenderer.setBitmaps(coverBitmap, null)
                }
                bgLabel.text = name + if (bgIsVideo) " · video" else " · şəkil"
                updatePreviewConfig()
            }
            PICK_LRC -> {
                lrcUri = uri
                lyrics = runCatching { MediaParsers.readLrc(contentResolver, uri) }.getOrElse {
                    toast(it.message ?: "LRC faylı oxunmadı.")
                    emptyList()
                }
                lrcStatus.text = if (lyrics.isEmpty()) "LRC oxunmadı və ya boşdur." else "✓ " + lyrics.size + " sətir oxundu — sözlü görünüş (#16) aktivdir"
                updatePreviewConfig()
            }
        }
        saveState()
    }

    private fun decodePreviewBitmap(uri: Uri, maxEdge: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Şəkil faylı açıla bilmədi." }
        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > maxEdge * 2) sample *= 2
        return contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            })
        } ?: throw IllegalArgumentException("Şəkil dekodlana bilmədi.")
    }

    private fun updateCoverBitmap(bitmap: Bitmap) {
        coverBitmap = bitmap
        if (::previewRenderer.isInitialized) {
            previewRenderer.setBitmaps(coverBitmap, bgBitmap)
            previewRenderer.updateConfig(buildConfig(false), lyrics)
        }
    }

    private fun updateBackgroundBitmap(bitmap: Bitmap) {
        bgBitmap = bitmap
        if (::previewRenderer.isInitialized) {
            previewRenderer.setBitmaps(coverBitmap, bgBitmap)
            previewRenderer.updateConfig(buildConfig(false), lyrics)
        }
    }

    private fun resetPreviewPlayer() {
        stopPreview()
        mediaPlayer?.release()
        mediaPlayer = null
        previewAudioComplete = false
        val uri = audioUri ?: return
        mediaPlayer = MediaPlayer().apply {
            setDataSource(this@MainActivity, uri)
            setOnPreparedListener { player ->
                player.setVolume(readVolume(), readVolume())
                previewTimeSec = 0.0
                player.seekTo((readClipStart() * 1000.0).toInt())
                if (::currentPosition.isInitialized) currentPosition.text = formatTime(0.0)
                updateSeekBounds(computePreviewDurationSec())
                updateLiveSummary()
            }
            setOnCompletionListener {
                previewAudioComplete = true
            }
            setOnErrorListener { _, _, _ ->
                toast("Musiqi önizləməsi açıla bilmədi.")
                true
            }
            prepareAsync()
        }
    }

    private fun computePreviewDurationSec(): Double {
        val clipDuration = readDurationSec()
        val trackDuration = mediaPlayer?.let { runCatching { it.duration / 1000.0 }.getOrDefault(0.0) } ?: 0.0
        return if (clipDuration > 0.0) clipDuration else max(0.0, trackDuration - readClipStart())
    }

    private fun updateSeekBounds(durationSec: Double) {
        if (!::seekPreview.isInitialized) return
        val newMax = if (durationSec > 0.0) (durationSec * 100.0).toInt().coerceAtLeast(100) else 3000
        if (seekPreview.max != newMax) seekPreview.max = newMax
    }

    private fun replayPreviewFromStart() {
        stopPreview()
        previewTimeSec = 0.0
        previewAudioComplete = false
        if (::seekPreview.isInitialized) seekPreview.progress = 0
        if (::currentPosition.isInitialized) currentPosition.text = formatTime(0.0)
        val player = mediaPlayer
        if (player != null) {
            runCatching {
                player.seekTo((readClipStart() * 1000.0).toInt())
                player.setVolume(readVolume(), readVolume())
                player.start()
            }
        }
        previewStartOffset = 0.0
        previewStartRealtime = SystemClock.elapsedRealtime()
        previewPlaying = true
        if (::previewRenderer.isInitialized) {
            previewRenderer.updateTime(0.0, true)
        }
        handler.removeCallbacks(previewTick)
        handler.post(previewTick)
    }

    private fun togglePreview() {
        if (previewPlaying) {
            pausePreview()
            return
        }
        val player = mediaPlayer
        if (player == null) {
            toast("Əvvəlcə musiqi seçin.")
            return
        }
        if (!player.isPlaying) {
            runCatching {
                if (previewAudioComplete) {
                    previewTimeSec = 0.0
                    previewAudioComplete = false
                }
                player.seekTo(((readClipStart() + previewTimeSec) * 1000.0).toInt())
                player.setVolume(readVolume(), readVolume())
                player.start()
                previewStartOffset = previewTimeSec
                previewStartRealtime = SystemClock.elapsedRealtime()
                previewPlaying = true
                if (::previewRenderer.isInitialized) previewRenderer.updateTime(previewTimeSec, true)
                handler.removeCallbacks(previewTick)
                handler.post(previewTick)
            }.onFailure { toast(it.message ?: "Önizləmə başlatmaq mümkün olmadı.") }
        }
    }

    private fun pausePreview() {
        previewPlaying = false
        handler.removeCallbacks(previewTick)
        runCatching { if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause() }
        if (::previewRenderer.isInitialized) previewRenderer.updateTime(previewTimeSec, false)
    }

    private fun stopPreview() {
        pausePreview()
        runCatching { mediaPlayer?.pause() }
    }

    private fun playSelectedPosition() {
        previewTimeSec = 0.0
        resetPreviewPlayer()
        handler.postDelayed({ togglePreview() }, 450L)
    }

    private fun changeStart(delta: Double) {
        val next = (readClipStart() + delta).coerceAtLeast(0.0)
        startEdit.setText(formatTimeCentiseconds(next))
    }

    private fun buildConfig(validate: Boolean): ExportConfig {
        val config = ExportConfig(
            audioUri = audioUri,
            title = if (::titleEdit.isInitialized) titleEdit.text.toString() else "Midnight Echoes",
            artist = if (::artistEdit.isInitialized) artistEdit.text.toString() else "Luna Ray",
            coverUri = coverUri,
            bgUri = bgUri,
            bgIsVideo = bgIsVideo,
            lrcUri = lrcUri,
            themeMode = themeMode,
            formatMode = formatMode,
            resolution = resolution,
            clipStartSec = if (::startEdit.isInitialized) readClipStart() else 0.0,
            clipDurationSec = if (::durationEdit.isInitialized) {
                durationEdit.text.toString().replace(',', '.').toDoubleOrNull() ?: selectedDuration
            } else selectedDuration,
            fxIntroEnabled = if (::introSwitch.isInitialized) introSwitch.isChecked else true,
            fxOutroEnabled = if (::outroSwitch.isInitialized) outroSwitch.isChecked else true,
            outroHandle = if (::handleEdit.isInitialized) handleEdit.text.toString() else "@midnight.vibes",
            outroBtn = if (::buttonEdit.isInitialized) buttonEdit.text.toString() else "İzlə",
            outroDoneBtn = if (::doneButtonEdit.isInitialized) doneButtonEdit.text.toString() else "İzlənildi",
            outroCta = if (::ctaEdit.isInitialized) ctaEdit.text.toString() else "Yeni musiqilər üçün izləmədə qal",
            volume = readVolume(),
            demoMode = false
        )
        return if (validate) config.validated() else config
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
        stopPreview()
        saveState()
        val intent = config.putInto(Intent(this, ExportService::class.java).setAction(ExportService.ACTION_START))
        try {
            ContextCompat.startForegroundService(this, intent)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            showProgress(true)
            progressText.text = "0%"
            progressDetail.text = "İxrac başladılır…"
        } catch (t: Throwable) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            toast(t.message ?: "İxrac xidməti başladılmadı.")
        }
    }

    private fun updatePreviewConfig() {
        if (::previewRenderer.isInitialized) previewRenderer.updateConfig(buildConfig(false), lyrics)
        updateSeekBounds(computePreviewDurationSec())
        saveState()
    }

    private fun updatePreviewLayout() {
        if (!::previewFrame.isInitialized) return
        previewFrame.aspectRatio = if (formatMode == VideoFormatMode.PORTRAIT_916) 9f / 16f else 16f / 9f
    }

    private fun restoreState() {
        audioUri = preferences.getString("audioUri", null)?.let(Uri::parse)
        coverUri = preferences.getString("coverUri", null)?.let(Uri::parse)
        bgUri = preferences.getString("bgUri", null)?.let(Uri::parse)
        lrcUri = preferences.getString("lrcUri", null)?.let(Uri::parse)
        bgIsVideo = preferences.getBoolean("bgIsVideo", false)
        selectedDuration = preferences.getFloat("duration", 30f).toDouble()
        themeMode = if (preferences.getString("theme", "ARCTIC") == "ADAPTIVE") ThemeMode.ADAPTIVE else ThemeMode.ARCTIC
        formatMode = if (preferences.getString("format", "PORTRAIT_916") == "LANDSCAPE_169") VideoFormatMode.LANDSCAPE_169 else VideoFormatMode.PORTRAIT_916
        resolution = if (preferences.getString("resolution", "HD_720") == "FHD_1080") ExportResolution.FHD_1080 else ExportResolution.HD_720
        latestReport = preferences.getString("latestReport", "") ?: ""
        latestExportUri = preferences.getString("latestExportUri", null)?.let(Uri::parse)
        if (audioUri != null) {
            runCatching {
                val id3 = MediaParsers.readId3(this, audioUri!!)
                coverBitmap = id3.cover
            }
        }
        if (coverUri != null) runCatching { coverBitmap = decodePreviewBitmap(coverUri!!, 1024) }
        if (bgUri != null && !bgIsVideo) runCatching { bgBitmap = decodePreviewBitmap(bgUri!!, 768) }
        if (lrcUri != null) runCatching { lyrics = MediaParsers.readLrc(contentResolver, lrcUri!!) }
    }

    private fun saveState() {
        val editor = preferences.edit()
            .putString("audioUri", audioUri?.toString())
            .putString("coverUri", coverUri?.toString())
            .putString("bgUri", bgUri?.toString())
            .putString("lrcUri", lrcUri?.toString())
            .putBoolean("bgIsVideo", bgIsVideo)
            .putFloat(
                "duration",
                if (::durationEdit.isInitialized) {
                    durationEdit.text.toString().replace(',', '.').toFloatOrNull() ?: selectedDuration.toFloat()
                } else selectedDuration.toFloat()
            )
            .putString("theme", themeMode.name)
            .putString("format", formatMode.name)
            .putString("resolution", resolution.name)
            .putFloat("volume", readVolume())
        if (::titleEdit.isInitialized) editor.putString("title", titleEdit.text.toString())
        if (::artistEdit.isInitialized) editor.putString("artist", artistEdit.text.toString())
        if (::handleEdit.isInitialized) editor.putString("handle", handleEdit.text.toString())
        if (::buttonEdit.isInitialized) editor.putString("outroButton", buttonEdit.text.toString())
        if (::doneButtonEdit.isInitialized) editor.putString("doneButton", doneButtonEdit.text.toString())
        if (::ctaEdit.isInitialized) editor.putString("cta", ctaEdit.text.toString())
        if (::startEdit.isInitialized) editor.putString("clipStart", startEdit.text.toString())
        if (::introSwitch.isInitialized) editor.putBoolean("intro", introSwitch.isChecked)
        if (::outroSwitch.isInitialized) editor.putBoolean("outro", outroSwitch.isChecked)
        editor.putString("latestReport", latestReport)
            .putString("latestExportUri", latestExportUri?.toString())
            .apply()
    }

    private fun installRepeatStep(button: Button, delta: Double) {
        var repeated = false
        val repeat = object : Runnable {
            override fun run() {
                repeated = true
                changeStart(delta)
                updatePreviewConfig()
                handler.postDelayed(this, 85L)
            }
        }
        button.setOnClickListener {
            changeStart(delta)
            updatePreviewConfig()
        }
        button.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    repeated = false
                    handler.postDelayed(repeat, 420L)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(repeat)
                    if (!repeated) view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(repeat)
                    true
                }
                else -> true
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
        val raw = if (::durationEdit.isInitialized) durationEdit.text.toString() else selectedDuration.toString()
        return raw.replace(',', '.').toDoubleOrNull()?.coerceIn(0.0, 3600.0) ?: selectedDuration
    }

    private fun updateLiveSummary() {
        if (!::liveSummary.isInitialized) return
        val start = readClipStart()
        val duration = readDurationSec()
        val trackDuration = mediaPlayer?.let { runCatching { it.duration / 1000.0 }.getOrDefault(0.0) } ?: 0.0
        val effective = if (duration > 0.0) duration else max(0.0, trackDuration - start)
        val end = start + effective
        val lineCount = lyrics.count { it.timeSec >= start && it.timeSec <= end }
        val shortTail = duration > 0.0 && trackDuration > 0.0 && trackDuration - start < duration
        liveSummary.text = buildString {
            append("Musiqi hissəsi: ").append(formatTime(start)).append(" → ").append(formatTime(end))
            append("\nÜmumi müddət: ").append(formatTime(effective))
            append(" · LRC sətirləri: ").append(lineCount)
            if (shortTail) append("\nMusiqi faylı qısa olduğuna görə son hissə səssiz olacaq.")
        }
    }

    private fun restoreExportStatus() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val state = prefs.getString("export_state", null) ?: return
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
                    latestReport = "Tətbiq bağlandığı üçün əvvəlki ixrac dayandırılıb."
                    preferences.edit().putString("latestReport", latestReport).putString("export_state", ExportService.STATE_FAILED).apply()
                }
            }
            ExportService.STATE_DONE -> {
                latestReport = message
                latestExportUri = prefs.getString("export_uri", null)?.let(Uri::parse)
            }
            ExportService.STATE_FAILED, ExportService.STATE_CANCELLED -> {
                latestReport = message
                if (latestReport.isBlank()) latestReport = if (state == ExportService.STATE_CANCELLED) "İxrac ləğv edildi." else "İxrac tamamlanmadı."
            }
        }
    }

    private fun formatDuration(milliseconds: Long): String {
        val seconds = (milliseconds.coerceAtLeast(0L) / 1000L).toInt()
        return "%d:%02d".format(seconds / 60, seconds % 60)
    }

    private fun openExport(uri: Uri) {
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(open) }
            .onFailure { toast("Video açmaq üçün uyğun tətbiq tapılmadı.") }
    }

    private fun statusText(uri: Uri?, empty: String): TextView =
        text(if (uri == null) empty else displayName(uri), 12, MUTED)

    private fun actionRow(title: String, status: TextView, action: () -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(12, 21, 37), dp(16))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }
        box.addView(text(title, 14, Color.WHITE, true))
        box.addView(status, margin(0, 3, 0, 0))
        return box.also { it.layoutParams = margin(0, 4, 0, 4) }
    }

    private fun radioRow(title: String, options: List<String>, selected: Int, changed: (Int) -> Unit): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(4)) }
        box.addView(text(title, 13, MUTED))
        val group = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        options.forEachIndexed { index, value ->
            val radio = RadioButton(this).apply {
                text = value
                setTextColor(Color.WHITE)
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
            setHint(hint)
            textSize = 14f
            setText(value)
            background = rounded(Color.rgb(12, 21, 37), dp(14))
            setPadding(dp(12), 0, dp(12), 0)
            layoutParams = margin(0, 5, 0, 5)
        }

    private fun sectionTitle(value: String): TextView =
        text(value, 17, Color.WHITE, true).also { it.layoutParams = margin(0, 20, 0, 8) }

    private fun pillButton(value: String, action: () -> Unit): Button =
        Button(this).apply {
            text = value
            textSize = 13f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(17, 39, 62), dp(16))
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { action() }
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
        if (::startButton.isInitialized) startButton.isEnabled = !show
    }

    private fun displayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: uri.toString()
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0) ?: name
        }
        return name
    }

    private fun readClipStart(): Double {
        if (!::startEdit.isInitialized) return preferences.getString("clipStart", "0:00.00")?.let(::parseTime) ?: 0.0
        return parseTime(startEdit.text.toString())
    }

    private fun parseTime(value: String): Double {
        val parts = value.trim().split(":")
        return if (parts.size == 2) {
            val minutes = parts[0].toDoubleOrNull() ?: 0.0
            val seconds = parts[1].replace(',', '.').toDoubleOrNull() ?: 0.0
            (minutes * 60.0 + seconds).coerceAtLeast(0.0)
        } else value.trim().replace(',', '.').toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
    }

    private fun formatTime(seconds: Double): String {
        val total = (seconds * 100.0).toInt().coerceAtLeast(0)
        return (total / 6000).toString() + ":" + String.format(Locale.US, "%02d.%02d", (total / 100) % 60, total % 100)
    }

    private fun formatTimeCentiseconds(seconds: Double): String = formatTime(seconds)
    private fun readVolume(): Float = if (::volumeBar.isInitialized) volumeBar.progress / 100f else preferences.getFloat("volume", 0.72f)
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
    }
}