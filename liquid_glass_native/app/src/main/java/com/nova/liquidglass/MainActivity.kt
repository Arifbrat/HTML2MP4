package com.nova.liquidglass

import androidx.activity.ComponentActivity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.BlurMaskFilter
import android.graphics.RectF
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.util.Locale
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private enum class Picker { AUDIO, COVER, BACKGROUND, LRC }

    private lateinit var prefs: SharedPreferences
    private lateinit var root: FrameLayout
    private lateinit var videoBackground: VideoView
    private lateinit var backgroundImage: ImageView
    private lateinit var stageFrame: FrameLayout
    private lateinit var glassSurface: LiquidGlassGLSurface
    private var cardSurfaceView: View? = null
    private var artSurfaceView: View? = null
    private var volumeSurfaceView: View? = null
    private lateinit var toolsRow: LinearLayout
    private lateinit var sequenceOverlay: SequenceOverlayView
    private lateinit var handler: Handler
    private lateinit var audioPicker: androidx.activity.result.ActivityResultLauncher<Array<String>>
    private lateinit var imagePicker: androidx.activity.result.ActivityResultLauncher<Array<String>>
    private lateinit var backgroundPicker: androidx.activity.result.ActivityResultLauncher<Array<String>>
    private lateinit var lrcPicker: androidx.activity.result.ActivityResultLauncher<Array<String>>

    private var pendingPicker = Picker.AUDIO
    private var mediaPlayer: MediaPlayer? = null
    private var audioUri: Uri? = null
    private var audioReady = false
    private var audioDurationMs = 0
    private var audioFileName = "Seçilməyib"
    private var coverFileName = "Seçilməyib"
    private var bgFileName = "Seçilməyib"
    private var lrcFileName = "Seçilməyib"
    private var coverBitmap: Bitmap? = null
    private var backgroundBitmap: Bitmap? = null
    private var backgroundUri: Uri? = null
    private var backgroundIsVideo = false
    private var coverPinned = false
    private var titleEdited = false
    private var artistEdited = false

    private var trackTitle = "Midnight Echoes"
    private var trackArtist = "Luna Ray"
    private var themeMode = "arctic"
    private var formatMode = "916"
    private var introEnabled = true
    private var outroEnabled = true
    private var clipStartSeconds = 0.0
    private var clipDurationSeconds = 30.0
    private var volumeValue = 0.72f
    private var lastVolumeValue = 0.72f
    private var isMuted = false
    private var playing = false
    private var armedClip = false
    private var miniListening = false

    private var lrcLines: List<LrcLine> = emptyList()
    private var activeLrcIndex = -1
    private var showingLrc = false

    private var accentColor = Color.rgb(14, 165, 233)
    private var accentLight = Color.rgb(156, 236, 255)

    private var setupDialog: Dialog? = null
    private var previewDialog: Dialog? = null
    private var titleEdit: EditText? = null
    private var artistEdit: EditText? = null
    private var handleEdit: EditText? = null
    private var followEdit: EditText? = null
    private var doneEdit: EditText? = null
    private var ctaEdit: EditText? = null
    private var clipStartEdit: EditText? = null
    private var clipDurationEdit: EditText? = null
    private var previewLiveText: TextView? = null
    private var previewListenButton: TextView? = null
    private var setupAudioName: TextView? = null
    private var setupCoverName: TextView? = null
    private var setupBgName: TextView? = null
    private var setupLrcName: TextView? = null
    private var setupLrcStatus: TextView? = null
    private var setupIntroButton: TextView? = null
    private var setupOutroButton: TextView? = null
    private var previewIntroButton: TextView? = null
    private var previewOutroButton: TextView? = null

    private var titleView: TextView? = null
    private var artistView: TextView? = null
    private var currentTimeView: TextView? = null
    private var durationTimeView: TextView? = null
    private var seekBar: SeekBar? = null
    private var volumeSeekBar: SeekBar? = null
    private var playButton: TextView? = null
    private var coverView: ImageView? = null
    private var lyricsContainer: LinearLayout? = null
    private var lyricsTextView: TextView? = null
    private var lrcMetaTitle: TextView? = null
    private var lrcMetaArtist: TextView? = null
    private var eqView: EqualizerBarsView? = null
    private var lrcEqView: EqualizerBarsView? = null
    private var isSeeking = false
    private var lastAlbumTap = 0L
    private var lastScreenTap = 0L
    private var lastScreenTapX = 0f
    private var lastScreenTapY = 0f

    // Sequence timeline. Intro and outro overlap the selected music segment, matching the HTML logic.
    private var sequenceActive = false
    private var sequencePreview = false
    private var sequencePhase = "idle" // idle, intro, main, outro, ended
    private var sequenceDurationSeconds = 30.0
    private var sequenceStartPositionMs = 0
    private var sequenceStartElapsedMs = 0L
    private var silentTail = false
    private var silentTailBaseSeconds = 0.0
    private var silentTailStartMs = 0L
    private var outroStartSeconds = 0.0
    private var finishPreviewRunnable: Runnable? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private lateinit var audioManager: AudioManager
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change <= AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pauseAudio()
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            updatePlaybackUi()
            updateSequenceTimeline()
            if (::glassSurface.isInitialized) {
                glassSurface.setPlaying(playing)
                glassSurface.syncFromViews(cardSurfaceView, artSurfaceView, volumeSurfaceView, formatMode == "916", resources.displayMetrics.density)
            }
            if (miniListening && audioReady) {
                val end = clipStartSeconds + if (clipDurationSeconds > 0) clipDurationSeconds else Double.MAX_VALUE
                if (currentAudioSeconds() >= end) stopMiniListen()
            }
            handler.postDelayed(this, 40L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(5, 8, 15)
        window.navigationBarColor = Color.rgb(5, 8, 15)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        prefs = getSharedPreferences("liquid_glass_player", MODE_PRIVATE)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        handler = Handler(Looper.getMainLooper())
        loadPreferences()
        setupActivityResultLaunchers()
        buildRoot()
        createDefaultCover()
        glassSurface.setCover(coverBitmap)
        glassSurface.setAccent(accentColor)
        if (themeMode == "adaptive") coverBitmap?.let { updateAccentFromCover(it) }
        rebuildStage()
        updateToolsVisibility(false)
        handler.post(tickRunnable)
        // The supplied HTML opens with its TikTok setup panel visible.
        // Show the equivalent native settings dialog after the first layout pass.
        window.decorView.post { if (!isFinishing && setupDialog == null) openSetupDialog() }
    }

    private fun setupActivityResultLaunchers() {
        audioPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { handlePickedUri(Picker.AUDIO, it) } }
        imagePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { handlePickedUri(Picker.COVER, it) } }
        backgroundPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { handlePickedUri(Picker.BACKGROUND, it) } }
        lrcPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { handlePickedUri(Picker.LRC, it) } }
    }

    private fun buildRoot() {
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(5, 8, 15))
            isClickable = true
        }
        glassSurface = LiquidGlassGLSurface(this)
        videoBackground = VideoView(this).apply {
            visibility = View.GONE
            alpha = .24f
        }
        backgroundImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = .32f
            visibility = View.GONE
        }
        val scrim = View(this).apply {
            // The original WebGL shader owns the complete ambient/backdrop composition.
            visibility = View.GONE
        }
        stageFrame = FrameLayout(this)
        sequenceOverlay = SequenceOverlayView(this).apply { visibility = View.GONE }
        toolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(7), dp(8), dp(7))
            background = LiquidGlassDrawable(accentColor, dp(24).toFloat())
            elevation = dp(16).toFloat()
            visibility = View.GONE
        }
        val fullScreenButton = actionChip("Tam ekran") { toggleFullscreen() }
        val previewButton = actionChip("Önizləmə") { openPreviewDialog() }
        toolsRow.addView(fullScreenButton, LinearLayout.LayoutParams(0, dp(42), 1f))
        toolsRow.addView(space(7))
        toolsRow.addView(previewButton, LinearLayout.LayoutParams(0, dp(42), 1f))

        // SurfaceView-backed OpenGL is placed first so Android Views remain above it.
        root.addView(glassSurface, 0, FrameLayout.LayoutParams(-1, -1))
        root.addView(videoBackground, FrameLayout.LayoutParams(-1, -1))
        root.addView(backgroundImage, FrameLayout.LayoutParams(-1, -1))
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        root.addView(stageFrame, FrameLayout.LayoutParams(-1, -1))
        root.addView(toolsRow, FrameLayout.LayoutParams(dp(250), -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(20) })
        root.addView(sequenceOverlay, FrameLayout.LayoutParams(-1, -1))

        root.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                val now = SystemClock.elapsedRealtime()
                val distance = kotlin.math.hypot(event.x - lastScreenTapX, event.y - lastScreenTapY)
                if (now - lastScreenTap < 420 && distance < dp(64)) {
                    updateToolsVisibility(toolsRow.visibility != View.VISIBLE)
                    lastScreenTap = 0L
                    glassSurface.setRipple(event.x, event.y)
                    true
                } else {
                    lastScreenTap = now
                    lastScreenTapX = event.x
                    lastScreenTapY = event.y
                    false
                }
            } else false
        }
        root.bringChildToFront(stageFrame)
        root.bringChildToFront(toolsRow)
        root.bringChildToFront(sequenceOverlay)
        setContentView(root)
    }

    private fun rebuildStage() {
        stageFrame.removeAllViews()
        cardSurfaceView = null
        artSurfaceView = null
        volumeSurfaceView = null
        val metrics = resources.displayMetrics
        val screenW = metrics.widthPixels
        val screenH = metrics.heightPixels
        val vertical = formatMode == "916"
        val stageW: Int
        val stageH: Int
        if (vertical) {
            stageW = screenW
            stageH = min(screenH, (screenW * 16f / 9f).roundToInt())
        } else {
            stageW = min(screenW, (screenH * 16f / 9f).roundToInt())
            stageH = (stageW * 9f / 16f).roundToInt()
        }
        val stage = FrameLayout(this)
        stageFrame.addView(stage, FrameLayout.LayoutParams(stageW, stageH, Gravity.CENTER))
        if (showingLrc && lrcLines.isNotEmpty()) buildLyricsStage(stage, vertical) else buildClassicStage(stage, vertical)
        refreshTrackText()
        stage.post {
            glassSurface.setCover(coverBitmap)
            glassSurface.setBackground(backgroundBitmap ?: coverBitmap)
            glassSurface.setAccent(accentColor)
            glassSurface.setPlaying(playing)
            glassSurface.syncFromViews(cardSurfaceView, artSurfaceView, volumeSurfaceView, vertical, resources.displayMetrics.density)
        }
    }

    private fun buildClassicStage(stage: FrameLayout, vertical: Boolean) {
        glassSurface.setLrcMode(false)
        val targetCardWidth = if (vertical) (stage.layoutParams.width * 0.62f).roundToInt() else (stage.layoutParams.width * 0.94f).roundToInt()
        val c = targetCardWidth.toFloat()
        val card = LinearLayout(this).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            background = ColorDrawable(Color.TRANSPARENT)
            elevation = 0f
            clipToOutline = false
            setPadding(0, 0, 0, 0)
        }
        cardSurfaceView = card
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(if (vertical) (c * .068f).roundToInt() else (c * .054f).roundToInt(),
                if (vertical) (c * .062f).roundToInt() else (c * .025f).roundToInt(),
                if (vertical) (c * .068f).roundToInt() else (c * .054f).roundToInt(),
                if (vertical) (c * .068f).roundToInt() else (c * .025f).roundToInt())
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val titleColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        val titleLabel = TextView(this).apply {
            text = trackTitle
            setTextColor(Color.rgb(247, 251, 255))
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, if (vertical) c * .062f else c * .035f)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
        }
        val artistLabel = TextView(this).apply {
            text = trackArtist
            setTextColor(Color.argb(190, 228, 239, 250))
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, if (vertical) c * .035f else c * .0154f)
            maxLines = 1
        }
        titleView = titleLabel
        artistView = artistLabel
        titleColumn.addView(titleLabel)
        titleColumn.addView(artistLabel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
        val equalizer = EqualizerBarsView(this).apply { accent = accentLight; playing = this@MainActivity.playing }
        eqView = equalizer
        header.addView(titleColumn)
        header.addView(equalizer, LinearLayout.LayoutParams(dp(35), dp(27)).apply { leftMargin = dp(10) })
        info.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = if (vertical) (c * .058f).roundToInt() else (c * .041f).roundToInt() })

        val seek = SeekBar(this).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(accentLight)
            thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.argb(72, 255, 255, 255))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser) {
                        isSeeking = true
                        val d = audioDurationMs
                        if (d > 0) updateTimeLabels(value / 1000.0 * d / 1000.0, d / 1000.0)
                    }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) { isSeeking = true }
                override fun onStopTrackingTouch(bar: SeekBar?) {
                    val d = audioDurationMs
                    if (d > 0) {
                        stopSequenceForSeek()
                        val pos = (bar?.progress ?: 0) / 1000.0 * d
                        runCatching { mediaPlayer?.seekTo(pos.roundToInt()) }
                        armedClip = false
                    }
                    isSeeking = false
                }
            })
        }
        seekBar = seek
        info.addView(seek, LinearLayout.LayoutParams(-1, dp(30)))
        val timeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val timeSize = if (vertical) c * .027f else c * .0112f
        val currentLabel = smallLabel("0:00", 10f).apply { setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, timeSize) }
        val durationLabel = smallLabel("-0:00", 10f).apply { gravity = Gravity.END; setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, timeSize) }
        currentTimeView = currentLabel
        durationTimeView = durationLabel
        timeRow.addView(currentLabel, LinearLayout.LayoutParams(0, -2, 1f))
        timeRow.addView(durationLabel, LinearLayout.LayoutParams(0, -2, 1f))
        info.addView(timeRow)

        val transport = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, 0, 0, 0) }
        val previousButton = controlButton("|◀", false) { previousTrack() }
        val playControl = controlButton("▶", true) { togglePlayback() }
        playButton = playControl
        val nextButton = controlButton("▶|", false) { nextTrack() }
        val skipSize = if (vertical) (c * .11f).roundToInt() else (c * .045f).roundToInt()
        val mainSize = if (vertical) (c * .155f).roundToInt() else (c * .064f).roundToInt()
        val transportGap = if (vertical) (c * .086f).roundToInt() else (c * .042f).roundToInt()
        transport.addView(previousButton, LinearLayout.LayoutParams(skipSize, skipSize))
        transport.addView(space(transportGap))
        transport.addView(playControl, LinearLayout.LayoutParams(mainSize, mainSize))
        transport.addView(space(transportGap))
        transport.addView(nextButton, LinearLayout.LayoutParams(skipSize, skipSize))
        info.addView(transport, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = if (vertical) (c * .066f).roundToInt() else (c * .0435f).roundToInt() })

        val volRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ColorDrawable(Color.TRANSPARENT)
            setPadding(if (vertical) (c * .046f).roundToInt() else (c * .0205f).roundToInt(), 0,
                if (vertical) (c * .046f).roundToInt() else (c * .0205f).roundToInt(), 0)
        }
        val mute = actionChip(if (isMuted) "×" else "◖") { toggleMute() }
        val vol = SeekBar(this).apply {
            max = 100
            progress = (volumeValue * 100).roundToInt()
            progressTintList = android.content.res.ColorStateList.valueOf(accentLight)
            thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) { if (fromUser) setVolume(value / 100f) }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        volumeSeekBar = vol
        val volumeUp = actionChip("+") { setVolume((volumeValue + .10f).coerceAtMost(1f)) }
        volRow.addView(mute, LinearLayout.LayoutParams(dp(35), dp(42)))
        volRow.addView(vol, LinearLayout.LayoutParams(0, dp(40), 1f))
        volRow.addView(volumeUp, LinearLayout.LayoutParams(dp(35), dp(42)))
        info.addView(volRow, LinearLayout.LayoutParams(-1, if (vertical) (c * .118f).roundToInt() else (c * .052f).roundToInt()).apply { topMargin = if (vertical) 0 else dp(4) })
        volumeSurfaceView = volRow

        val artPanel = FrameLayout(this).apply {
            background = ColorDrawable(Color.TRANSPARENT)
            clipToOutline = false
        }
        val artMargin = if (vertical) (c * .03f).roundToInt() else (c * .022f).roundToInt()
        artPanel.setPadding(artMargin, artMargin, artMargin, if (vertical) 0 else artMargin)
        val artFrame = FrameLayout(this).apply {
            background = ColorDrawable(Color.TRANSPARENT)
            clipToOutline = false
            setOnClickListener { handleAlbumTap() }
        }
        val coverImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(coverBitmap)
            visibility = View.GONE // The native GLES shader samples the art texture directly.
            setOnClickListener { handleAlbumTap() }
        }
        coverView = coverImage
        artPanel.addView(artFrame, FrameLayout.LayoutParams(-1, -1))
        artSurfaceView = artFrame

        if (vertical) {
            val artPanelW = c - artMargin * 2
            val artPanelH = (artPanelW * .90f).roundToInt()
            card.addView(artPanel, LinearLayout.LayoutParams(-1, artPanelH + artMargin))
            card.addView(info, LinearLayout.LayoutParams(-1, -2))
            stage.addView(card, FrameLayout.LayoutParams(targetCardWidth, -2, Gravity.CENTER).apply { topMargin = -(targetCardWidth * .066f).roundToInt() })
        } else {
            card.orientation = LinearLayout.HORIZONTAL
            card.addView(info, LinearLayout.LayoutParams(0, -1, 1.18f))
            card.addView(artPanel, LinearLayout.LayoutParams(0, -1, .82f).apply { leftMargin = dp(4) })
            stage.addView(card, FrameLayout.LayoutParams(targetCardWidth, (stage.layoutParams.height * .94f).roundToInt(), Gravity.CENTER))
        }
    }

    private fun buildLyricsStage(stage: FrameLayout, vertical: Boolean) {
        glassSurface.setLrcMode(true)
        cardSurfaceView = null
        artSurfaceView = null
        volumeSurfaceView = null
        val lyricsRoot = FrameLayout(this)
        val lyricPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(22), dp(18), dp(22), dp(18))
        }
        lyricsContainer = lyricPanel
        val lyricsLabel = TextView(this).apply {
            text = ""
            textSize = if (vertical) 28f else 24f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            maxLines = 4
            setShadowLayer(18f, 0f, 3f, Color.BLACK)
        }
        lyricsTextView = lyricsLabel
        lyricPanel.addView(lyricsLabel, LinearLayout.LayoutParams(-1, -2))
        lyricsRoot.addView(lyricPanel, FrameLayout.LayoutParams(-1, -1))

        val meta = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = LiquidGlassDrawable(accentColor, dp(25).toFloat())
            elevation = dp(16).toFloat()
            setPadding(dp(7), dp(7), dp(14), dp(7))
            setOnClickListener { togglePlayback() }
        }
        val miniArt = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(coverBitmap)
            background = rounded(Color.DKGRAY, dp(18).toFloat(), Color.argb(70, 255, 255, 255))
            clipToOutline = true
            setOnClickListener { handleAlbumTap() }
        }
        meta.addView(miniArt, LinearLayout.LayoutParams(dp(if (vertical) 62 else 56), dp(if (vertical) 62 else 56)))
        val metaText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0); layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        val metaTitle = TextView(this).apply { text = trackTitle; setTextColor(Color.WHITE); textSize = 15f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MARQUEE; isSelected = true; typeface = Typeface.DEFAULT_BOLD }
        val metaArtist = TextView(this).apply { text = trackArtist; setTextColor(Color.argb(190, 230, 239, 249)); textSize = 12f; maxLines = 1 }
        lrcMetaTitle = metaTitle
        lrcMetaArtist = metaArtist
        metaText.addView(metaTitle)
        metaText.addView(metaArtist)
        meta.addView(metaText)
        val metaEqualizer = EqualizerBarsView(this).apply { accent = accentLight; playing = this@MainActivity.playing }
        lrcEqView = metaEqualizer
        meta.addView(metaEqualizer, LinearLayout.LayoutParams(dp(28), dp(24)))
        val metaWidth = if (vertical) (resources.displayMetrics.widthPixels * .88f).roundToInt() else (resources.displayMetrics.widthPixels * .62f).roundToInt()
        val metaHeight = dp(if (vertical) 78 else 70)
        val metaParams = FrameLayout.LayoutParams(metaWidth, metaHeight, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(if (vertical) 26 else 8) }
        lyricsRoot.addView(meta, metaParams)
        stage.addView(lyricsRoot, FrameLayout.LayoutParams(-1, -1))
        if (lrcLines.isNotEmpty()) syncLyrics(currentAudioSeconds(), force = true)
    }

    private fun handleAlbumTap() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAlbumTap < 420) {
            lastAlbumTap = 0L
            openSetupDialog()
        } else lastAlbumTap = now
    }

    private fun refreshTrackText() {
        titleView?.text = trackTitle
        artistView?.text = trackArtist
        lrcMetaTitle?.text = trackTitle
        lrcMetaArtist?.text = trackArtist
        coverView?.setImageBitmap(coverBitmap)
        eqView?.playing = playing
        lrcEqView?.playing = playing
    }

    private fun createDefaultCover() {
        val size = 1024
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(),
            intArrayOf(Color.rgb(4, 26, 32), Color.rgb(9, 43, 53), Color.rgb(20, 23, 36), Color.rgb(6, 10, 22)),
            floatArrayOf(0f, .32f, .62f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        paint.shader = android.graphics.RadialGradient(size * .18f, size * .46f, size * .48f,
            intArrayOf(Color.argb(174, 64, 218, 214), Color.argb(87, 18, 118, 136), Color.TRANSPARENT),
            floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        paint.shader = android.graphics.RadialGradient(size * .56f, size * .50f, size * .40f,
            intArrayOf(Color.argb(158, 244, 158, 108), Color.argb(82, 198, 98, 84), Color.TRANSPARENT),
            floatArrayOf(0f, .40f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        paint.shader = android.graphics.RadialGradient(size * .84f, size * .28f, size * .42f,
            intArrayOf(Color.argb(112, 104, 96, 192), Color.argb(56, 46, 56, 128), Color.TRANSPARENT),
            floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)

        var seed = 4207L
        fun rnd(): Float {
            seed = (seed * 16807L) % 2147483647L
            return ((seed - 1L).toDouble() / 2147483646.0).toFloat()
        }
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        for (i in 0 until 36) {
            val left = i < 22
            val x = if (left) rnd() * size * .44f else size * .44f + rnd() * size * .52f
            val y = size * .08f + rnd() * size * .84f
            val r = 20f + rnd() * 74f
            val color = if (left) { if (i % 3 == 0) Color.rgb(148, 252, 244) else Color.rgb(42, 196, 204) }
                else { when (i % 3) { 0 -> Color.rgb(244, 162, 118); 1 -> Color.rgb(182, 112, 188); else -> Color.rgb(78, 108, 210) } }
            val alpha = ((.07f + rnd() * .22f) * 255).roundToInt()
            paint.shader = android.graphics.RadialGradient(x, y, r,
                intArrayOf(Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)),
                    Color.argb((alpha * .4f).roundToInt(), Color.red(color), Color.green(color), Color.blue(color)), Color.TRANSPARENT),
                floatArrayOf(0f, .68f, 1f), Shader.TileMode.CLAMP)
            canvas.drawCircle(x, y, r, paint)
        }
        paint.shader = null
        paint.maskFilter = BlurMaskFilter(1.1f, BlurMaskFilter.Blur.NORMAL)
        for (i in 0 until 120) {
            val x = rnd() * size
            val y = rnd() * size
            val len = 18f + rnd() * 82f
            val col = if (x < size * .44f) Color.argb(((.06f + rnd() * .14f) * 255).roundToInt(), 176, 248, 248)
                else Color.argb(((.03f + rnd() * .08f) * 255).roundToInt(), 235, 212, 204)
            paint.color = col
            paint.strokeWidth = .8f + rnd() * 1.4f
            canvas.drawLine(x, y, x + (rnd() - .5f) * 3.5f, y + len, paint)
        }
        paint.maskFilter = null
        paint.style = Paint.Style.FILL
        for (i in 0 until 170) {
            val x = rnd() * size
            val y = rnd() * size
            val r = 1.2f + rnd() * 4.2f
            val alpha = .08f + rnd() * .34f
            paint.color = if (x < size * .46f) Color.argb((alpha * 255).roundToInt(), 202, 254, 252)
                else Color.argb((alpha * .7f * 255).roundToInt(), 248, 220, 206)
            canvas.drawOval(x - r * .82f, y - r * 1.15f, x + r * .82f, y + r * 1.15f, paint)
        }
        paint.xfermode = null
        paint.shader = android.graphics.RadialGradient(size * .5f, size * .5f, size * .76f,
            intArrayOf(Color.TRANSPARENT, Color.argb(184, 2, 5, 12)),
            floatArrayOf(.14f / .76f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        paint.shader = null

        fun drawSpaced(text: String, y: Float, gap: Float, fontSize: Float, color: Int) {
            paint.color = color
            paint.textSize = fontSize
            paint.typeface = if (text == "MIDNIGHT") Typeface.create("sans-serif-light", Typeface.NORMAL)
                else Typeface.create("sans-serif", Typeface.NORMAL)
            paint.textAlign = Paint.Align.LEFT
            paint.setShadowLayer(18f, 0f, 0f, Color.argb(115, 0, 0, 0))
            val fm = paint.fontMetrics
            val baseline = y - (fm.ascent + fm.descent) * .5f
            val chars = text.toCharArray()
            val widths = chars.map { paint.measureText(it.toString()) }
            val total = widths.sum() + gap * (chars.size - 1)
            var x = size * .5f - total * .5f
            chars.forEachIndexed { index, ch ->
                canvas.drawText(ch.toString(), x, baseline, paint)
                x += widths[index] + gap
            }
            paint.clearShadowLayer()
        }
        drawSpaced("MIDNIGHT", size * .815f, 19f, 44f, Color.argb(235, 245, 250, 255))
        drawSpaced("ECHOES", size * .870f, 14f, 24f, Color.argb(214, 232, 240, 248))
        val pixels = IntArray(size * size)
        bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
        for (i in pixels.indices) {
            val pixel = pixels[i]
            val noise = ((rnd() - .5f) * 10f).roundToInt()
            val red = (Color.red(pixel) + noise).coerceIn(0, 255)
            val green = (Color.green(pixel) + noise).coerceIn(0, 255)
            val blue = (Color.blue(pixel) + noise).coerceIn(0, 255)
            pixels[i] = Color.argb(Color.alpha(pixel), red, green, blue)
        }
        bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
        coverBitmap = bitmap
        setAmbientCover()
    }

    private fun setAmbientCover() {
        if (backgroundUri == null && !backgroundIsVideo) {
            coverBitmap?.let {
                glassSurface.setCover(it)
                glassSurface.setBackground(it)
                backgroundImage.visibility = View.GONE
            }
        }
    }

    private fun updateAccentFromCover(bitmap: Bitmap) {
        if (themeMode != "adaptive") return
        val x = (bitmap.width * .5f).toInt().coerceIn(0, bitmap.width - 1)
        val y = (bitmap.height * .5f).toInt().coerceIn(0, bitmap.height - 1)
        val c = bitmap.getPixel(x, y)
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        hsv[1] = max(.46f, hsv[1])
        hsv[2] = max(.72f, hsv[2])
        accentColor = Color.HSVToColor(hsv)
        glassSurface.setAccent(accentColor)
        hsv[1] = .40f
        hsv[2] = 1f
        accentLight = Color.HSVToColor(hsv)
        updateGlassColors()
    }

    private fun updateGlassColors() {
        sequenceOverlay.accent = accentColor
        if (::glassSurface.isInitialized) glassSurface.setAccent(accentColor)
        toolsRow.background = LiquidGlassDrawable(accentColor, dp(24).toFloat())
        rebuildStage()
    }

    private fun openSetupDialog() {
        stopMiniListen()
        stopSequence(restoreVolume = true)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = rounded(Color.rgb(10, 16, 27), dp(26).toFloat(), Color.argb(95, 255, 255, 255))
        }
        val headingRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val heading = TextView(this).apply { text = "TikTok Çəkiliş Paneli"; setTextColor(Color.WHITE); textSize = 21f; typeface = Typeface.DEFAULT_BOLD }
        headingRow.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        headingRow.addView(actionChip("×") { setupDialog?.dismiss(); setupDialog = null }, LinearLayout.LayoutParams(dp(42), dp(42)))
        val sub = TextView(this).apply { text = "Faylları, formatı və I-04 / O-06 keçidlərini ayarlayın."; setTextColor(Color.LTGRAY); textSize = 12f }
        content.addView(headingRow)
        content.addView(sub, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
        val scroll = android.widget.ScrollView(this)
        val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(fields)

        fields.addView(sectionTitle("Musiqi və fayllar"))
        fields.addView(pickerRow("Musiqi seçin", audioFileName) { pendingPicker = Picker.AUDIO; audioPicker.launch(arrayOf("audio/*")) }.also { setupAudioName = it.second }.first)
        fields.addView(label("Musiqi adı"))
        titleEdit = editField(trackTitle, "Midnight Echoes", 100).also { field ->
            fields.addView(field)
            field.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { trackTitle = s?.toString().orEmpty().ifBlank { "Midnight Echoes" }; refreshTrackText() }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        fields.addView(label("Sənətçi adı"))
        artistEdit = editField(trackArtist, "Luna Ray", 80).also { field ->
            fields.addView(field)
            field.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { trackArtist = s?.toString().orEmpty().ifBlank { "Luna Ray" }; refreshTrackText() }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        fields.addView(pickerRow("Albom şəkli", coverFileName) { pendingPicker = Picker.COVER; imagePicker.launch(arrayOf("image/*")) }.also { setupCoverName = it.second }.first)
        fields.addView(pickerRow("Arxa fon (şəkil / video)", bgFileName) { pendingPicker = Picker.BACKGROUND; backgroundPicker.launch(arrayOf("image/*", "video/*")) }.also { setupBgName = it.second }.first)
        fields.addView(pickerRow("LRC söz faylı (ixtiyari)", lrcFileName) { pendingPicker = Picker.LRC; lrcPicker.launch(arrayOf("text/*", "application/octet-stream", "*/*")) }.also { setupLrcName = it.second }.first)
        val lrcStatus = TextView(this).apply {
            text = if (lrcLines.isEmpty()) "LRC seçilməyib — klassik player" else "✓ ${lrcLines.size} sətir oxundu — sözlü görünüş aktivdir"
            textSize = 11f
            setTextColor(if (lrcLines.isEmpty()) Color.LTGRAY else accentLight)
        }
        setupLrcStatus = lrcStatus
        fields.addView(lrcStatus)
        if (lrcLines.isNotEmpty()) fields.addView(actionChip("LRC faylını sil") { lrcLines = emptyList(); showingLrc = false; activeLrcIndex = -1; lrcFileName = "Seçilməyib"; setupLrcName?.text = lrcFileName; rebuildStage(); setupLrcStatus?.text = "LRC seçilməyib — klassik player" })

        fields.addView(sectionTitle("Görünüş"))
        fields.addView(label("Rəng seçimi"))
        val themeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        themeRow.addView(actionChip(if (themeMode == "arctic") "✓ Arktik Mavi" else "Arktik Mavi") { readSetupFields(); themeMode = "arctic"; setDefaultAccent(); savePreferences(); setupDialog?.dismiss(); openSetupDialog() }, LinearLayout.LayoutParams(0, dp(44), 1f))
        themeRow.addView(space(8))
        themeRow.addView(actionChip(if (themeMode == "adaptive") "✓ Albom Rəngi" else "Albom Rəngi") { readSetupFields(); themeMode = "adaptive"; coverBitmap?.let { updateAccentFromCover(it) }; savePreferences(); setupDialog?.dismiss(); openSetupDialog() }, LinearLayout.LayoutParams(0, dp(44), 1f))
        fields.addView(themeRow)
        fields.addView(label("Video formatı"))
        val formatRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        formatRow.addView(actionChip(if (formatMode == "916") "✓ 9:16" else "9:16") { readSetupFields(); formatMode = "916"; savePreferences(); rebuildStage(); setupDialog?.dismiss(); openSetupDialog() }, LinearLayout.LayoutParams(0, dp(44), 1f))
        formatRow.addView(space(8))
        formatRow.addView(actionChip(if (formatMode == "169") "✓ 16:9" else "16:9") { readSetupFields(); formatMode = "169"; savePreferences(); rebuildStage(); setupDialog?.dismiss(); openSetupDialog() }, LinearLayout.LayoutParams(0, dp(44), 1f))
        fields.addView(formatRow)

        fields.addView(sectionTitle("Giriş və Bitiş (I-04 / O-06)"))
        fields.addView(label("Səhifə adı (kapsulda yazılan)"))
        handleEdit = editField(prefs.getString("handle", "@midnight.vibes") ?: "@midnight.vibes", "@midnight.vibes", 30).also { fields.addView(it) }
        fields.addView(label("Düymə mətni"))
        followEdit = editField(prefs.getString("follow", "İzlə") ?: "İzlə", "İzlə", 16).also { fields.addView(it) }
        fields.addView(label("Basılandan sonra"))
        doneEdit = editField(prefs.getString("done", "İzlənildi") ?: "İzlənildi", "İzlənildi", 18).also { fields.addView(it) }
        fields.addView(label("Alt yazı (kapsulun altında)"))
        ctaEdit = editField(prefs.getString("cta", "Yeni musiqilər üçün izləmədə qal") ?: "Yeni musiqilər üçün izləmədə qal", "Yeni musiqilər üçün izləmədə qal", 80).also { fields.addView(it) }
        val fxRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val setupIntro = actionChip(if (introEnabled) "✓ I-04 Giriş" else "I-04 Giriş") { introEnabled = !introEnabled; refreshFxButtons(); savePreferences() }
        val setupOutro = actionChip(if (outroEnabled) "✓ O-06 Bitiş" else "O-06 Bitiş") { outroEnabled = !outroEnabled; refreshFxButtons(); savePreferences() }
        setupIntroButton = setupIntro
        setupOutroButton = setupOutro
        fxRow.addView(setupIntro, LinearLayout.LayoutParams(0, dp(44), 1f))
        fxRow.addView(space(8))
        fxRow.addView(setupOutro, LinearLayout.LayoutParams(0, dp(44), 1f))
        fields.addView(fxRow)

        val startButton = primaryButton("Videonu Başlat") {
            readSetupFields()
            savePreferences()
            setupDialog?.dismiss()
            setupDialog = null
            startSequence(preview = false)
        }
        content.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(startButton, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(14) })
        content.addView(TextView(this).apply {
            text = "Ayarlar paneli: albom şəklinə 2 dəfə toxunun.\nTam ekran və Önizləmə: boş ekrana 2 dəfə toxunun.\n.lrc seçildikdə sözlü, seçilmədikdə klassik player açılır."
            textSize = 10.5f
            setTextColor(Color.argb(165, 220, 232, 244))
            setPadding(0, dp(10), 0, 0)
        })
        setupDialog = createGlassDialog(content)
        setupDialog?.show()
        setupDialog?.window?.setLayout((resources.displayMetrics.widthPixels - dp(26)), (resources.displayMetrics.heightPixels * .88f).roundToInt())
        setupDialog?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun openPreviewDialog() {
        if (setupDialog?.isShowing == true) setupDialog?.dismiss()
        stopSequence(restoreVolume = true)
        stopMiniListen()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = rounded(Color.rgb(10, 16, 27), dp(26).toFloat(), Color.argb(95, 255, 255, 255))
        }
        val previewHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        previewHeader.addView(TextView(this).apply { text = "Önizləmə və Vaxt"; textSize = 21f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD }, LinearLayout.LayoutParams(0, -2, 1f))
        previewHeader.addView(actionChip("×") { previewDialog?.dismiss(); previewDialog = null }, LinearLayout.LayoutParams(dp(42), dp(42)))
        content.addView(previewHeader)
        content.addView(TextView(this).apply { text = "Musiqinin başlama saniyəsini 0.01s dəqiqliklə seçin."; textSize = 12f; setTextColor(Color.LTGRAY) }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
        val liveTimeLabel = TextView(this).apply { text = formatPrecise(currentAudioSeconds()); textSize = 12f; setTextColor(accentLight); gravity = Gravity.END }
        previewLiveText = liveTimeLabel
        content.addView(label("Başlanğıc vaxtı (MM:SS.cc)"))
        content.addView(liveTimeLabel)
        clipStartEdit = editField(formatPrecise(clipStartSeconds), "0:00.00", 20).also { content.addView(it) }
        val stepRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stepRow.addView(actionChip("−0.01s") { nudgeClipStart(-.01) }, LinearLayout.LayoutParams(0, dp(42), 1f))
        stepRow.addView(space(7))
        stepRow.addView(actionChip("+0.01s") { nudgeClipStart(.01) }, LinearLayout.LayoutParams(0, dp(42), 1f))
        content.addView(stepRow)
        val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        quickRow.addView(actionChip("Cari yeri götür") {
            if (!audioReady) toast("Əvvəlcə musiqi seçin.") else {
                clipStartSeconds = currentAudioSeconds().let { (it * 100).roundToInt() / 100.0 }
                clipStartEdit?.setText(formatPrecise(clipStartSeconds))
            }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        quickRow.addView(space(7))
        val listenControl = actionChip(if (miniListening) "Dayandır" else "Seçilən yerdən dinlə") { toggleMiniListen() }
        previewListenButton = listenControl
        quickRow.addView(listenControl, LinearLayout.LayoutParams(0, dp(44), 1f))
        content.addView(quickRow)
        content.addView(label("Video müddəti (saniyə, 0 = sona qədər)"))
        clipDurationEdit = editField(clipDurationSeconds.toString().removeSuffix(".0"), "30", 8, number = true).also { content.addView(it) }
        var summaryTextView: TextView? = null
        val presets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(15.0, 30.0, 60.0, 0.0).forEach { d ->
            presets.addView(actionChip(if (clipDurationSeconds == d) "✓ ${if (d == 0.0) "Tam" else "${d.toInt()}s"}" else if (d == 0.0) "Tam" else "${d.toInt()}s") {
                clipDurationSeconds = d
                clipDurationEdit?.setText(d.toString().removeSuffix(".0"))
                summaryTextView?.text = makeClipSummary()
                savePreferences()
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(4) })
        }
        content.addView(presets)
        val summary = TextView(this).apply {
            text = makeClipSummary()
            textSize = 11f
            setTextColor(Color.argb(205, 228, 240, 250))
            setPadding(dp(10), dp(12), dp(10), dp(12))
            background = rounded(Color.argb(38, 255, 255, 255), dp(14).toFloat(), Color.argb(45, 255, 255, 255))
        }
        summaryTextView = summary
        content.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        clipStartEdit?.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { parseTimeInput(s?.toString().orEmpty())?.let { clipStartSeconds = it }; summary.text = makeClipSummary() }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        clipDurationEdit?.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { s?.toString()?.replace(',', '.')?.toDoubleOrNull()?.let { clipDurationSeconds = it.coerceIn(0.0, 3600.0) }; summary.text = makeClipSummary() }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        val fxRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, dp(7)) }
        val previewIntro = actionChip(if (introEnabled) "✓ I-04 Giriş" else "I-04 Giriş") { introEnabled = !introEnabled; refreshFxButtons(); summary.text = makeClipSummary(); savePreferences() }
        val previewOutro = actionChip(if (outroEnabled) "✓ O-06 Bitiş" else "O-06 Bitiş") { outroEnabled = !outroEnabled; refreshFxButtons(); summary.text = makeClipSummary(); savePreferences() }
        previewIntroButton = previewIntro
        previewOutroButton = previewOutro
        fxRow.addView(previewIntro, LinearLayout.LayoutParams(0, dp(42), 1f))
        fxRow.addView(space(7))
        fxRow.addView(previewOutro, LinearLayout.LayoutParams(0, dp(42), 1f))
        content.addView(fxRow)
        content.addView(actionChip("↺ Önizləməni təkrar izlə") { readPreviewFields(); previewDialog?.dismiss(); previewDialog = null; startSequence(preview = true) }, LinearLayout.LayoutParams(-1, dp(46)))
        content.addView(primaryButton("Hazırdır") {
            readPreviewFields()
            stopMiniListen()
            stopSequence(restoreVolume = true)
            previewDialog?.dismiss(); previewDialog = null
            pauseAudio()
            seekToClipStart()
            armedClip = true
            toast("Hazırdır: ${formatPrecise(clipStartSeconds)}")
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })

        val previewScroll = android.widget.ScrollView(this).apply { isFillViewport = true; addView(content) }
        previewDialog = createGlassDialog(previewScroll)
        previewDialog?.show()
        previewDialog?.window?.setLayout(resources.displayMetrics.widthPixels - dp(26), (resources.displayMetrics.heightPixels * .84f).roundToInt())
        previewDialog?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun createGlassDialog(content: View): Dialog {
        return Dialog(this).apply {
            setContentView(content)
            window?.setBackgroundDrawableResource(android.R.color.transparent)
            window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setDimAmount(.68f)
            setOnDismissListener { if (setupDialog === this) setupDialog = null; if (previewDialog === this) previewDialog = null }
        }
    }

    private fun pickerRow(title: String, initialName: String, onClick: () -> Unit): Pair<View, TextView> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = rounded(Color.argb(42, 255, 255, 255), dp(14).toFloat(), Color.argb(62, 255, 255, 255))
            isClickable = true
            setOnClickListener { onClick() }
        }
        val label = TextView(this).apply { text = title; textSize = 13f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD }
        val filename = TextView(this).apply { text = initialName; textSize = 11f; setTextColor(Color.argb(190, 214, 229, 242)) }
        row.addView(label)
        row.addView(filename, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
        val params = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) }
        row.layoutParams = params
        return row to filename
    }

    private fun handlePickedUri(type: Picker, uri: Uri) {
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val displayName = queryDisplayName(uri) ?: uri.lastPathSegment ?: "Fayl"
        when (type) {
            Picker.AUDIO -> loadAudio(uri, displayName)
            Picker.COVER -> loadCover(uri, displayName)
            Picker.BACKGROUND -> loadBackground(uri, displayName)
            Picker.LRC -> loadLrc(uri, displayName)
        }
        setupAudioName?.text = audioFileName
        setupCoverName?.text = coverFileName
        setupBgName?.text = bgFileName
        setupLrcName?.text = lrcFileName
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun loadAudio(uri: Uri, name: String) {
        audioUri = uri
        audioFileName = name
        audioReady = false
        audioDurationMs = 0
        clipStartSeconds = 0.0
        titleEdited = false
        artistEdited = false
        val base = name.substringBeforeLast('.', name).replace('_', ' ').trim()
        val parts = base.split(Regex("\\s+-\\s+"), limit = 2)
        trackTitle = if (parts.size > 1) parts[1] else base.ifEmpty { "Midnight Echoes" }
        trackArtist = if (parts.size > 1) parts[0] else "Naməlum sənətçi"
        var foundEmbeddedArtwork = false
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(this, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }?.let { trackTitle = it }
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }?.let { trackArtist = it }
                val embedded = retriever.embeddedPicture
                if (embedded != null && !coverPinned) {
                    BitmapFactory.decodeByteArray(embedded, 0, embedded.size)?.let {
                        coverBitmap?.recycle(); coverBitmap = it; foundEmbeddedArtwork = true; updateAccentFromCover(it); setAmbientCover()
                    }
                }
            } finally { retriever.release() }
        }
        if (!coverPinned && !foundEmbeddedArtwork) {
            coverBitmap?.recycle()
            createDefaultCover()
            setAmbientCover()
        }
        titleEdit?.setText(trackTitle)
        artistEdit?.setText(trackArtist)
        refreshTrackText()
        releaseMediaPlayer()
        val player = MediaPlayer()
        mediaPlayer = player
        player.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        player.setOnPreparedListener {
            audioReady = true
            audioDurationMs = it.duration.coerceAtLeast(0)
            it.setVolume(volumeValue, volumeValue)
            it.seekTo((clipStartSeconds * 1000).roundToInt().coerceIn(0, max(0, audioDurationMs - 100)))
            updatePlaybackUi()
            toast("Musiqi hazırdır")
        }
        player.setOnCompletionListener { onAudioCompleted() }
        player.setOnErrorListener { _, what, extra ->
            audioReady = false
            playing = false
            refreshPlayButton()
            toast("Musiqi açıla bilmədi ($what/$extra)")
            true
        }
        runCatching { player.setDataSource(this, uri); player.prepareAsync() }
            .onFailure { audioReady = false; toast("Audio faylı oxunmadı") }
        refreshTrackText()
    }

    private fun loadCover(uri: Uri, name: String) {
        if (fileSize(uri) > 25L * 1024L * 1024L) { toast("Şəkil faylı çox böyükdür (maks. 25 MB)"); return }
        val bitmap = decodeScaledBitmap(uri, 1400)
        if (bitmap == null) { toast("Şəkil açıla bilmədi"); return }
        coverBitmap?.recycle()
        coverBitmap = bitmap
        glassSurface.setCover(bitmap)
        if (backgroundUri == null) glassSurface.setBackground(bitmap)
        coverPinned = true
        coverFileName = name
        updateAccentFromCover(bitmap)
        setAmbientCover()
        refreshTrackText()
    }

    private fun loadBackground(uri: Uri, name: String) {
        val mime = contentResolver.getType(uri).orEmpty()
        val isVideo = mime.startsWith("video/") || name.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("mp4", "webm", "mov", "m4v", "3gp")
        backgroundUri = uri
        bgFileName = name
        backgroundIsVideo = isVideo
        if (isVideo) {
            backgroundImage.visibility = View.GONE
            runCatching { videoBackground.stopPlayback() }
            videoBackground.visibility = View.VISIBLE
            runCatching {
                videoBackground.setVideoURI(uri)
                videoBackground.setOnPreparedListener { mp -> mp.isLooping = true; mp.setVolume(0f, 0f); videoBackground.start() }
                videoBackground.setOnErrorListener { _, _, _ -> toast("Fon videosu açıla bilmədi"); true }
            }
        } else {
            runCatching { videoBackground.stopPlayback() }
            if (fileSize(uri) > 25L * 1024L * 1024L) { toast("Fon şəkli çox böyükdür (maks. 25 MB)"); return }
            val bitmap = decodeScaledBitmap(uri, 1600)
            if (bitmap == null) { toast("Fon şəkli açıla bilmədi"); return }
            backgroundBitmap?.recycle()
            backgroundBitmap = bitmap
            glassSurface.setBackground(bitmap)
            backgroundImage.setImageBitmap(bitmap)
            backgroundImage.visibility = View.GONE
            videoBackground.visibility = View.GONE
        }
    }

    private fun fileSize(uri: Uri): Long = runCatching { contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L }.getOrDefault(-1L)

    private fun decodeScaledBitmap(uri: Uri, maxEdge: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > maxEdge || bounds.outHeight / sample > maxEdge) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample.coerceAtLeast(1); inPreferredConfig = Bitmap.Config.ARGB_8888 }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }.getOrNull()
    }

    private fun readBounded(uri: Uri, maxBytes: Int): ByteArray? = runCatching {
        contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count <= 0) break
                val keep = min(count, maxBytes - total)
                if (keep > 0) out.write(buffer, 0, keep)
                total += count
                if (total >= maxBytes) break
            }
            out.toByteArray()
        }
    }.getOrNull()

    private fun loadLrc(uri: Uri, name: String) {
        val bytes = readBounded(uri, 2 * 1024 * 1024 + 1)
        if (bytes == null) { toast("LRC faylı oxunmadı"); return }
        if (bytes.size > 2 * 1024 * 1024) { toast("LRC faylı çox böyükdür (maks. 2 MB)"); return }
        val parsed = LrcParser.parse(LrcParser.decode(bytes))
        if (parsed.isEmpty()) {
            lrcLines = emptyList(); showingLrc = false; lrcFileName = "Seçilməyib"
            setupLrcStatus?.text = "Bu faylda zaman damğası tapılmadı"
            rebuildStage()
            toast("Bu faylda [00:00] zaman damğası tapılmadı")
            return
        }
        lrcLines = parsed
        showingLrc = true
        activeLrcIndex = -1
        lrcFileName = name
        setupLrcStatus?.text = "✓ ${parsed.size} sətir oxundu — sözlü görünüş aktivdir"
        rebuildStage()
        toast("${parsed.size} LRC sətri oxundu")
    }

    private fun togglePlayback() {
        if (sequencePhase == "intro" || sequencePhase == "outro") return
        if (sequencePhase == "ended") { startSequence(preview = false); return }
        val player = mediaPlayer
        if (player == null || !audioReady) {
            if (armedClip) {
                armedClip = false
                sequenceActive = true
                sequencePhase = "main"
                sequenceDurationSeconds = computeSequenceDuration()
                sequenceStartElapsedMs = SystemClock.elapsedRealtime()
                silentTail = true
                silentTailBaseSeconds = 0.0
                silentTailStartMs = sequenceStartElapsedMs
                setPlaying(true)
            } else {
                toast("Əvvəlcə musiqi seçin")
            }
            return
        }
        runCatching {
            if (player.isPlaying) {
                player.pause()
                setPlaying(false)
            } else {
                if (armedClip) {
                    armedClip = false
                    sequenceActive = true
                    sequencePhase = "main"
                    sequenceDurationSeconds = computeSequenceDuration()
                    sequenceStartPositionMs = (clipStartSeconds * 1000).roundToInt()
                    sequenceStartElapsedMs = SystemClock.elapsedRealtime()
                    silentTail = false
                }
                requestAudioFocus()
                player.setVolume(volumeValue, volumeValue)
                player.start()
                setPlaying(true)
            }
        }.onFailure { toast("Səsləndirmə baş tutmadı") }
    }

    private fun previousTrack() {
        val p = mediaPlayer
        if (p != null && audioReady) {
            runCatching { p.seekTo((clipStartSeconds * 1000).roundToInt()) }
            if (showingLrc) syncLyrics(clipStartSeconds, true)
        }
    }

    private fun nextTrack() {
        toast("Növbəti mahnı siyahısı yoxdur")
    }

    private fun setPlaying(value: Boolean) {
        playing = value
        if (::glassSurface.isInitialized) glassSurface.setPlaying(value)
        window.addFlags(if (value || sequenceActive) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0)
        if (!value && !sequenceActive) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        refreshPlayButton()
        eqView?.playing = value
        lrcEqView?.playing = value
    }

    private fun refreshPlayButton() {
        playButton?.text = if (playing) "Ⅱ" else "▶"
    }

    private fun pauseAudio() {
        runCatching { if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause() }
        setPlaying(false)
    }

    private fun setVolume(value: Float) {
        volumeValue = value.coerceIn(0f, 1f)
        if (volumeValue > 0f) lastVolumeValue = volumeValue
        isMuted = volumeValue <= 0f
        mediaPlayer?.setVolume(volumeValue, volumeValue)
        volumeSeekBar?.progress = (volumeValue * 100).roundToInt()
    }

    private fun toggleMute() {
        if (isMuted || volumeValue <= 0f) setVolume(if (lastVolumeValue > 0f) lastVolumeValue else .72f)
        else { lastVolumeValue = volumeValue; setVolume(0f) }
    }

    private fun currentAudioSeconds(): Double = if (audioReady) runCatching { (mediaPlayer?.currentPosition ?: 0) / 1000.0 }.getOrDefault(0.0) else 0.0

    private fun updatePlaybackUi() {
        val current = currentAudioSeconds()
        val duration = audioDurationMs / 1000.0
        if (!isSeeking && audioReady && duration > 0.0) seekBar?.progress = ((current / duration) * 1000).roundToInt().coerceIn(0, 1000)
        if (audioReady) updateTimeLabels(current, duration)
        previewLiveText?.text = formatPrecise(current)
        if (showingLrc && lrcLines.isNotEmpty() && (playing || sequenceActive)) syncLyrics(current)
    }

    private fun updateTimeLabels(current: Double, duration: Double) {
        currentTimeView?.text = formatTime(current)
        durationTimeView?.text = if (duration > 0) "-${formatTime((duration - current).coerceAtLeast(0.0))}" else "-0:00"
    }

    private fun onAudioCompleted() {
        if (miniListening) {
            stopMiniListen()
            return
        }
        playing = false
        refreshPlayButton()
        if (sequenceActive) {
            silentTail = true
            silentTailBaseSeconds = sequenceElapsedSeconds()
            silentTailStartMs = SystemClock.elapsedRealtime()
        } else {
            runCatching { mediaPlayer?.seekTo((clipStartSeconds * 1000).roundToInt()) }
            setPlaying(false)
        }
    }

    private fun startSequence(preview: Boolean) {
        if (audioUri != null && !audioReady) {
            toast("Musiqi hələ hazırlanır. Hazır olduqdan sonra yenidən başladın.")
            return
        }
        readSetupFields()
        stopSequence(restoreVolume = true)
        stopMiniListen()
        showingLrc = lrcLines.isNotEmpty()
        rebuildStage()
        sequencePreview = preview
        sequenceActive = true
        sequenceDurationSeconds = computeSequenceDuration()
        outroStartSeconds = max(0.0, sequenceDurationSeconds - 3.75)
        sequenceStartElapsedMs = SystemClock.elapsedRealtime()
        sequenceStartPositionMs = (clipStartSeconds * 1000).roundToInt()
        silentTail = false
        silentTailBaseSeconds = 0.0
        sequencePhase = if (introEnabled) "intro" else "main"
        sequenceOverlay.handle = handleEdit?.text?.toString()?.trim().orEmpty().ifBlank { prefs.getString("handle", "@midnight.vibes") ?: "@midnight.vibes" }
        sequenceOverlay.followText = followEdit?.text?.toString()?.trim().orEmpty().ifBlank { "İzlə" }
        sequenceOverlay.doneText = doneEdit?.text?.toString()?.trim().orEmpty().ifBlank { "İzlənildi" }
        sequenceOverlay.ctaText = ctaEdit?.text?.toString()?.trim().orEmpty().ifBlank { "Yeni musiqilər üçün izləmədə qal" }
        sequenceOverlay.accent = accentColor
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (backgroundIsVideo && videoBackground.visibility == View.VISIBLE) runCatching { videoBackground.start() }
        if (audioReady) {
            runCatching {
                val p = mediaPlayer ?: throw IllegalStateException("no player")
                p.setVolume(volumeValue, volumeValue)
                p.seekTo(sequenceStartPositionMs.coerceIn(0, max(0, audioDurationMs - 100)))
                requestAudioFocus()
                p.start()
                setPlaying(true)
            }.onFailure { toast("Musiqi başlatmaq mümkün olmadı"); sequenceActive = false; sequencePhase = "idle" }
        } else {
            setPlaying(true) // Audio-less demo clock, as in the HTML prototype.
        }
        if (showingLrc) syncLyrics(clipStartSeconds, force = true, instant = true)
        updateSequenceOverlay(0.0)
    }

    private fun computeSequenceDuration(): Double {
        if (clipDurationSeconds > 0.0) return clipDurationSeconds
        val available = if (audioDurationMs > 0) max(0.0, audioDurationMs / 1000.0 - safeClipStart()) else 0.0
        if (audioReady && available > 0.0) return available
        val musicSpan = if (lrcLines.isNotEmpty()) max(6.0, (lrcLines.lastOrNull()?.timeSeconds ?: 8.0) + 3.0 - safeClipStart()) else 8.0
        return musicSpan + (if (introEnabled) 2.15 else .85) + (if (outroEnabled) 3.75 else 0.0)
    }

    private fun sequenceElapsedSeconds(): Double {
        if (!sequenceActive) return 0.0
        if (silentTail || !audioReady) {
            return silentTailBaseSeconds + (SystemClock.elapsedRealtime() - if (silentTail) silentTailStartMs else sequenceStartElapsedMs) / 1000.0
        }
        return max(0.0, ((mediaPlayer?.currentPosition ?: sequenceStartPositionMs) - sequenceStartPositionMs) / 1000.0)
    }

    private fun updateSequenceTimeline() {
        if (!sequenceActive) return
        val elapsed = sequenceElapsedSeconds()
        if (sequencePhase == "intro" && elapsed >= 2.15) sequencePhase = "main"
        if (sequencePhase == "main" && outroEnabled && elapsed >= outroStartSeconds) sequencePhase = "outro"
        if (sequencePhase == "main" && !outroEnabled) {
            val fadeWindow = min(3.0, sequenceDurationSeconds * .45)
            val remaining = sequenceDurationSeconds - elapsed
            if (remaining <= fadeWindow && audioReady && !silentTail) {
                val mul = (remaining / max(.05, fadeWindow)).coerceIn(0.0, 1.0).toFloat()
                mediaPlayer?.setVolume(volumeValue * mul, volumeValue * mul)
            }
        }
        if (sequencePhase == "outro") {
            val outroProgress = ((elapsed - outroStartSeconds) / 3.75).coerceIn(0.0, 1.0)
            val remaining = sequenceDurationSeconds - elapsed
            val fadeWindow = min(3.0, sequenceDurationSeconds * .45)
            if (audioReady && !silentTail && remaining <= fadeWindow) {
                val mul = (remaining / max(.05, fadeWindow)).coerceIn(0.0, 1.0).toFloat()
                mediaPlayer?.setVolume(volumeValue * mul, volumeValue * mul)
            }
            updateSequenceOverlay(outroProgress)
            if (outroProgress >= 1.0) finishSequence()
        } else if (sequencePhase == "intro") {
            updateSequenceOverlay((elapsed / 2.15).coerceIn(0.0, 1.0))
        } else {
            sequenceOverlay.update("idle", 0f)
        }
        if (sequencePhase != "outro" && elapsed >= sequenceDurationSeconds && !outroEnabled) finishSequence()
        if (sequencePhase == "main" && outroEnabled && elapsed >= sequenceDurationSeconds && sequenceDurationSeconds <= outroStartSeconds) {
            sequencePhase = "outro"
            updateSequenceOverlay(0.0)
        }
    }

    private fun updateSequenceOverlay(progress: Double) {
        sequenceOverlay.update(sequencePhase, progress.toFloat())
    }

    private fun finishSequence() {
        if (!sequenceActive) return
        sequenceActive = false
        sequencePhase = if (outroEnabled) "ended" else "idle"
        mediaPlayer?.setVolume(0f, 0f)
        runCatching { if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause() }
        setPlaying(false)
        mediaPlayer?.setVolume(volumeValue, volumeValue)
        abandonAudioFocus()
        if (sequencePhase == "ended") {
            sequenceOverlay.update("outro", 1f)
            if (!sequencePreview) {
                handler.postDelayed({
                    if (!sequenceActive) {
                        sequenceOverlay.update("idle", 0f)
                        sequencePhase = "idle"
                        seekToClipStart()
                    }
                }, 700L)
            }
        } else {
            sequenceOverlay.update("idle", 0f)
            seekToClipStart()
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (sequencePreview) {
            sequencePreview = false
            finishPreviewRunnable?.let { handler.removeCallbacks(it) }
            val r = Runnable {
                sequenceOverlay.update("idle", 0f)
                sequencePhase = "idle"
                openPreviewDialog()
            }
            finishPreviewRunnable = r
            handler.postDelayed(r, 250L)
        }
    }

    private fun stopSequence(restoreVolume: Boolean) {
        sequenceActive = false
        sequencePreview = false
        sequencePhase = "idle"
        silentTail = false
        finishPreviewRunnable?.let { handler.removeCallbacks(it) }
        sequenceOverlay.update("idle", 0f)
        if (restoreVolume) mediaPlayer?.setVolume(volumeValue, volumeValue)
        if (!playing) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun stopSequenceForSeek() {
        if (sequenceActive) stopSequence(restoreVolume = true)
    }

    private fun seekToClipStart() {
        if (audioReady) runCatching {
            mediaPlayer?.seekTo((safeClipStart() * 1000).roundToInt().coerceIn(0, max(0, audioDurationMs - 100)))
        }
        updatePlaybackUi()
        if (showingLrc) syncLyrics(safeClipStart(), true, true)
    }

    private fun safeClipStart(): Double {
        val maxStart = if (audioDurationMs > 0) max(0.0, audioDurationMs / 1000.0 - .1) else 36000.0
        return clipStartSeconds.coerceIn(0.0, maxStart)
    }

    private fun nudgeClipStart(delta: Double) {
        val parsed = clipStartEdit?.text?.toString()?.let { parseTimeInput(it) }
        if (parsed != null) clipStartSeconds = parsed
        clipStartSeconds = ((clipStartSeconds + delta) * 100).roundToInt() / 100.0
        clipStartSeconds = clipStartSeconds.coerceIn(0.0, if (audioDurationMs > 0) max(0.0, audioDurationMs / 1000.0 - .1) else 36000.0)
        clipStartEdit?.setText(formatPrecise(clipStartSeconds))
        if (!miniListening) seekToClipStart()
    }

    private fun readSetupFields() {
        titleEdit?.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { trackTitle = it }
        artistEdit?.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { trackArtist = it }
        handleEdit?.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { prefs.edit().putString("handle", it.take(30)).apply() }
        followEdit?.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { prefs.edit().putString("follow", it.take(16)).apply() }
        doneEdit?.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { prefs.edit().putString("done", it.take(18)).apply() }
        ctaEdit?.text?.toString()?.let { prefs.edit().putString("cta", it.take(80)).apply() }
        refreshTrackText()
    }

    private fun readPreviewFields() {
        clipStartEdit?.text?.toString()?.let { parseTimeInput(it) }?.let { clipStartSeconds = it }
        clipDurationEdit?.text?.toString()?.replace(',', '.')?.toDoubleOrNull()?.let { clipDurationSeconds = it.coerceIn(0.0, 3600.0) }
        clipStartSeconds = safeClipStart()
        savePreferences()
    }

    private fun makeClipSummary(): String {
        val start = safeClipStart()
        val length = if (clipDurationSeconds > 0) clipDurationSeconds else if (audioDurationMs > 0) max(0.0, audioDurationMs / 1000.0 - start) else computeSequenceDuration()
        val end = start + length
        val lrcCount = lrcLines.count { it.timeSeconds >= max(0.0, start - .05) && it.timeSeconds <= end }
        val total = if (audioReady) length else length + (if (introEnabled) 2.15 else .85) + (if (outroEnabled) 3.75 else 0.0)
        return "Musiqi hissəsi: ${formatPrecise(start)} → ${formatPrecise(end)} (${String.format(Locale.US, "%.2f", length)}s)\nGiriş + musiqi + bitiş: ${String.format(Locale.US, "%.2f", total)} san\nBu aralıqda $lrcCount LRC sətri var"
    }

    private fun toggleMiniListen() {
        readPreviewFields()
        if (!audioReady) { toast("Dinləmək üçün musiqi seçin"); return }
        if (miniListening) { stopMiniListen(); return }
        stopSequence(restoreVolume = true)
        seekToClipStart()
        requestAudioFocus()
        mediaPlayer?.setVolume(volumeValue, volumeValue)
        runCatching { mediaPlayer?.start(); miniListening = true; previewListenButton?.text = "Dayandır"; setPlaying(true) }
            .onFailure { toast("Səs başladılmadı") }
    }

    private fun stopMiniListen() {
        miniListening = false
        previewListenButton?.text = "Seçilən yerdən dinlə"
        if (audioReady && mediaPlayer?.isPlaying == true) runCatching { mediaPlayer?.pause() }
        if (!sequenceActive) setPlaying(false)
    }

    private fun syncLyrics(seconds: Double, force: Boolean = false, instant: Boolean = false) {
        if (!showingLrc || lrcLines.isEmpty()) return
        val index = LrcParser.activeIndex(lrcLines, seconds)
        if (!force && index == activeLrcIndex) return
        activeLrcIndex = index
        val line = lrcLines.getOrNull(index)?.text.orEmpty()
        val target = lyricsTextView ?: return
        target.animate().cancel()
        if (instant || target.text.isEmpty()) {
            target.text = line
            target.alpha = 1f
            target.translationY = 0f
            return
        }
        target.animate().alpha(0f).translationY(-dp(10).toFloat()).setDuration(160L).withEndAction {
            target.text = line
            target.translationY = dp(12).toFloat()
            target.animate().alpha(1f).translationY(0f).setDuration(260L).start()
        }.start()
    }

    private fun refreshFxButtons() {
        setupIntroButton?.text = if (introEnabled) "✓ I-04 Giriş" else "I-04 Giriş"
        setupOutroButton?.text = if (outroEnabled) "✓ O-06 Bitiş" else "O-06 Bitiş"
        previewIntroButton?.text = if (introEnabled) "✓ I-04 Giriş" else "I-04 Giriş"
        previewOutroButton?.text = if (outroEnabled) "✓ O-06 Bitiş" else "O-06 Bitiş"
    }

    private fun updateToolsVisibility(show: Boolean) {
        toolsRow.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun toggleFullscreen() {
        val flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val currently = (window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_FULLSCREEN) != 0
        window.decorView.systemUiVisibility = if (currently) View.SYSTEM_UI_FLAG_LAYOUT_STABLE else flags
        updateToolsVisibility(false)
        rebuildStage()
    }

    private fun requestAudioFocus() {
        if (Build.VERSION.SDK_INT >= 26) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setOnAudioFocusChangeListener(audioFocusListener).build()
            audioFocusRequest = request
            audioManager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(audioFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= 26) audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusListener)
        }
    }

    private fun releaseMediaPlayer() {
        runCatching { mediaPlayer?.setOnCompletionListener(null); mediaPlayer?.stop() }
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
        audioReady = false
        audioDurationMs = 0
        playing = false
        abandonAudioFocus()
    }

    private fun loadPreferences() {
        themeMode = prefs.getString("theme", "arctic") ?: "arctic"
        formatMode = prefs.getString("format", "916") ?: "916"
        introEnabled = prefs.getBoolean("intro", true)
        outroEnabled = prefs.getBoolean("outro", true)
        clipDurationSeconds = prefs.getFloat("clipDuration", 30f).toDouble()
        if (themeMode == "adaptive") coverBitmap?.let { updateAccentFromCover(it) }
    }

    private fun savePreferences() {
        prefs.edit()
            .putString("theme", themeMode)
            .putString("format", formatMode)
            .putBoolean("intro", introEnabled)
            .putBoolean("outro", outroEnabled)
            .putFloat("clipDuration", clipDurationSeconds.toFloat())
            .apply()
    }

    private fun setDefaultAccent() {
        accentColor = Color.rgb(14, 165, 233)
        accentLight = Color.rgb(156, 236, 255)
        updateGlassColors()
    }

    private fun sectionTitle(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(accentLight)
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(15), 0, dp(8))
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(Color.argb(220, 234, 242, 250))
        textSize = 12f
        setPadding(0, dp(9), 0, dp(5))
    }

    private fun smallLabel(text: String, size: Float) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(Color.argb(175, 223, 235, 247))
    }

    private fun editField(value: String, hint: String, maxLength: Int, number: Boolean = false): EditText {
        return EditText(this).apply {
            setText(value)
            this.hint = hint
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            textSize = 14f
            setSingleLine(true)
            inputType = if (number) android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL else android.text.InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(android.text.InputFilter.LengthFilter(maxLength))
            background = rounded(Color.argb(48, 255, 255, 255), dp(12).toFloat(), Color.argb(60, 255, 255, 255))
            setPadding(dp(12), dp(5), dp(12), dp(5))
            layoutParams = LinearLayout.LayoutParams(-1, dp(46)).apply { bottomMargin = dp(5) }
        }
    }

    private fun actionChip(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        background = rounded(Color.argb(58, 255, 255, 255), dp(18).toFloat(), Color.argb(82, 255, 255, 255))
        setPadding(dp(9), 0, dp(9), 0)
        setOnClickListener { onClick() }
    }

    private fun controlButton(text: String, primary: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = if (primary) 24f else 18f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.rgb(246, 251, 255))
        background = rounded(
            if (primary) Color.argb(12, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)) else Color.argb(10, 255, 255, 255),
            dp(80).toFloat(),
            if (primary) Color.argb(165, Color.red(accentLight), Color.green(accentLight), Color.blue(accentLight)) else Color.argb(66, 255, 255, 255)
        )
        elevation = 0f
        setOnClickListener { onClick() }
    }

    private fun primaryButton(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.rgb(4, 17, 25))
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(accentLight, accentColor)).apply { cornerRadius = dp(18).toFloat() }
        setOnClickListener { onClick() }
    }

    private fun rounded(fill: Int, radius: Float, stroke: Int = Color.TRANSPARENT): GradientDrawable =
        GradientDrawable().apply { setColor(fill); cornerRadius = radius; setStroke(dp(1), stroke) }

    private fun space(width: Int): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(width, 1) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun formatTime(value: Double): String {
        val s = value.coerceAtLeast(0.0).toInt()
        val hours = s / 3600
        val minutes = (s % 3600) / 60
        val seconds = s % 60
        return if (hours > 0) String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        else String.format(Locale.US, "%d:%02d", minutes, seconds)
    }

    private fun formatPrecise(value: Double): String {
        val centiseconds = (value.coerceAtLeast(0.0) * 100).roundToInt()
        val secTotal = centiseconds / 100
        val hundredths = centiseconds % 100
        val hours = secTotal / 3600
        val minutes = (secTotal % 3600) / 60
        val seconds = secTotal % 60
        return if (hours > 0) String.format(Locale.US, "%d:%02d:%02d.%02d", hours, minutes, seconds, hundredths)
        else String.format(Locale.US, "%d:%02d.%02d", minutes, seconds, hundredths)
    }

    private fun parseTimeInput(raw: String): Double? {
        val cleaned = raw.trim().replace(',', '.')
        if (cleaned.isEmpty()) return null
        cleaned.toDoubleOrNull()?.let { return (it.coerceAtLeast(0.0) * 100).roundToInt() / 100.0 }
        val parts = cleaned.split(':')
        if (parts.size !in 2..3) return null
        var total = 0.0
        for (part in parts) {
            val v = part.toDoubleOrNull() ?: return null
            total = total * 60 + v
        }
        return (total.coerceAtLeast(0.0) * 100).roundToInt() / 100.0
    }

    override fun onPause() {
        super.onPause()
        if (::glassSurface.isInitialized) glassSurface.onPause()
        if (videoBackground.isPlaying) videoBackground.pause()
        // The audio player stays local to this screen; pause on background to avoid an orphaned player.
        if (mediaPlayer?.isPlaying == true) pauseAudio()
        if (sequenceActive) stopSequence(restoreVolume = true)
    }

    override fun onResume() {
        super.onResume()
        if (::glassSurface.isInitialized) glassSurface.onResume()
        if (backgroundIsVideo && videoBackground.visibility == View.VISIBLE) runCatching { videoBackground.start() }
    }

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        finishPreviewRunnable?.let { handler.removeCallbacks(it) }
        runCatching { videoBackground.stopPlayback() }
        releaseMediaPlayer()
        coverBitmap?.recycle()
        backgroundBitmap?.recycle()
        super.onDestroy()
    }
}
