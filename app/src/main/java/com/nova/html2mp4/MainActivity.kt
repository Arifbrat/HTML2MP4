package com.nova.html2mp4

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var selectButton: Button
    private lateinit var root: FrameLayout
    private lateinit var bottomNavigation: LinearLayout
    private lateinit var filesPage: ScrollView
    private lateinit var filesContent: LinearLayout
    private lateinit var homeNavItem: LinearLayout
    private lateinit var filesNavItem: LinearLayout
    private lateinit var playerGestureDetector: GestureDetector
    private var currentTab = "home"
    private var chromeVisible = true

    @Volatile private var activeHtmlHost: String = ""
    @Volatile private var assetLoader: WebViewAssetLoader? = null
    private var activeImportDir: File? = null
    private var oldImportDirToDelete: File? = null
    private var recorderScriptHandler: ScriptHandler? = null
    private var recorderBridgeAvailable = false
    private var htmlLoaded = false
    private var activityResumed = false
    private var pendingStart = false
    private var serviceStartDispatched = false
    private var outputFormat = "916"
    private var preRecordingOrientation: Int? = null
    private var preRecordingDisplayModeId: Int? = null
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var lastUserGestureAt = 0L
    private var orientationWaitAttempts = 0

    private val htmlLoader = Executors.newSingleThreadExecutor()
    private val projectionManager by lazy {
        getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    }

    companion object {
        private const val MAX_HTML_BYTES = 50L * 1024L * 1024L
        private const val REQUEST_HTML = 1001
        private const val REQUEST_AUDIO = 1002
        private const val REQUEST_PROJECTION = 1003
        private const val REQUEST_WEB_FILE = 1004
        private const val IMPORT_DIR_PREFIX = "html2mp4-import-"
        private const val SAVED_HTML_DIR = "saved-html"
        private const val USER_GESTURE_WINDOW_MS = 2_000L
    }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val state = intent?.getStringExtra(RecordingService.EXTRA_STATE) ?: return
            val message = intent.getStringExtra(RecordingService.EXTRA_MESSAGE) ?: state
            runOnUiThread {
                setStatus(message)
                dispatchRecorderEvent(state, message)
                when (state) {
                    "preparing" -> {
                        pendingStart = true
                        serviceStartDispatched = true
                        updateWebViewRendererPriority(true)
                        syncPickerRecordingState()
                    }
                    "recording" -> {
                        pendingStart = false
                        serviceStartDispatched = false
                        updateWebViewRendererPriority(true)
                        syncPickerRecordingState()
                        resumeHtmlPlaybackAfterReady()
                    }
                    "stopped" -> {
                        pendingStart = false
                        serviceStartDispatched = false
                        updateWebViewRendererPriority(false)
                        currentTab = "home"
                        setPickerSystemBars()
                        updateNavigationState()
                        if (activityResumed) {
                            if (!htmlLoaded) {
                                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                            }
                            getSharedPreferences("html2mp4_status", Context.MODE_PRIVATE)
                                .edit().putBoolean("report_pending", false).apply()
                        }
                        restoreOrientationAfterRecording()
                        syncPickerRecordingState()
                        releaseHtmlPlaybackWait()
                    }
                    "error" -> {
                        pendingStart = false
                        serviceStartDispatched = false
                        updateWebViewRendererPriority(false)
                        currentTab = "home"
                        setPickerSystemBars()
                        updateNavigationState()
                        if (activityResumed) {
                            if (!htmlLoaded) {
                                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                            }
                            getSharedPreferences("html2mp4_status", Context.MODE_PRIVATE)
                                .edit().putBoolean("report_pending", false).apply()
                        }
                        restoreOrientationAfterRecording()
                        syncPickerRecordingState()
                        resumeHtmlPlaybackAfterReady()
                    }
                }
                updateKeepScreenOnState()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAppAudioPlaybackCapture()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setPickerSystemBars()
        buildInterface()
        cleanupInterruptedFiles()
        cleanupOldImportDirectories()
        ContextCompat.registerReceiver(
            this,
            statusReceiver,
            IntentFilter(RecordingService.ACTION_STATUS),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        setStatus("HTML2MP4 hazırdır.")
        loadSavedHtmlOnLaunch()
    }

    private fun enableAppAudioPlaybackCapture() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            audioManager.allowedCapturePolicy = android.media.AudioAttributes.ALLOW_CAPTURE_BY_ALL
        } catch (error: Exception) {
            android.util.Log.w("HTML2MP4", "App audio playback capture could not be enabled", error)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildInterface() {
        root = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.rgb(8, 11, 18))
        }

        webView = WebView(this).apply {
            setBackgroundColor(android.graphics.Color.rgb(8, 11, 18))

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = false
                allowContentAccess = true
                allowFileAccessFromFileURLs = false
                allowUniversalAccessFromFileURLs = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mediaPlaybackRequiresUserGesture = false
                loadsImagesAutomatically = true
                useWideViewPort = true
                loadWithOverviewMode = false
                textZoom = 100
                defaultTextEncodingName = "UTF-8"
                defaultFontSize = 16
                defaultFixedFontSize = 13
                cacheMode = WebSettings.LOAD_DEFAULT
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
            }

            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    view: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.fileChooserCallback?.onReceiveValue(null)
                    this@MainActivity.fileChooserCallback = filePathCallback

                    val acceptedTypes = fileChooserParams?.acceptTypes
                        ?.filter { it.isNotBlank() }
                        ?.toTypedArray()
                        ?: emptyArray()
                    val mimeTypes = acceptedTypes.flatMap { accepted ->
                        accepted.split(",").mapNotNull { raw ->
                            val value = raw.trim().lowercase()
                            when {
                                value.isBlank() -> null
                                value.startsWith(".") ->
                                    MimeTypeMap.getSingleton().getMimeTypeFromExtension(value.removePrefix("."))
                                value.contains("/") -> value
                                else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(value)
                            }
                        }
                    }.distinct()

                    val chooserIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = if (mimeTypes.size == 1) mimeTypes[0] else "*/*"
                        if (mimeTypes.isNotEmpty()) {
                            putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
                        }
                        putExtra(
                            Intent.EXTRA_ALLOW_MULTIPLE,
                            fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                        )
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }

                    return try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(chooserIntent, REQUEST_WEB_FILE)
                        true
                    } catch (_: Exception) {
                        this@MainActivity.fileChooserCallback?.onReceiveValue(null)
                        this@MainActivity.fileChooserCallback = null
                        false
                    }
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.deny()
                }

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: android.webkit.GeolocationPermissions.Callback?
                ) {
                    callback?.invoke(origin, false, false)
                }

                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                        consoleMessage?.let {
                            android.util.Log.d(
                                "HTML2MP4-Web",
                                it.message() + " (" + it.sourceId() + ":" + it.lineNumber() + ")"
                            )
                        }
                    }
                    return true
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return true
                    return when (uri.scheme?.lowercase()) {
                        "https" -> {
                            val isLocalHtmlOrigin =
                                uri.host.equals(activeHtmlHost, ignoreCase = true) &&
                                    (uri.port == -1 || uri.port == 443)
                            if (isLocalHtmlOrigin) {
                                false
                            } else {
                                if (request?.isForMainFrame == true) {
                                    try {
                                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                                    } catch (_: ActivityNotFoundException) {
                                        android.util.Log.w("HTML2MP4", "No browser can handle " + uri)
                                    }
                                }
                                true
                            }
                        }
                        "mailto", "tel", "sms" -> {
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, uri))
                            } catch (_: ActivityNotFoundException) {
                                android.util.Log.w("HTML2MP4", "No app can handle " + uri)
                            }
                            true
                        }
                        else -> true
                    }
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val uri = request?.url ?: return null
                    if (uri.scheme.equals("https", ignoreCase = true) &&
                        uri.host.equals(activeHtmlHost, ignoreCase = true) &&
                        (uri.port == -1 || uri.port == 443)
                    ) {
                        return assetLoader?.shouldInterceptRequest(uri)
                            ?: blockedResponse(404, "Local resource not found")
                    }
                    if (uri.scheme.equals("http", ignoreCase = true)) {
                        return blockedResponse(403, "Cleartext HTTP is disabled")
                    }
                    return null
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url == null || url == "about:blank") return
                    htmlLoaded = true
                    currentTab = "home"
                    selectButton.visibility = View.GONE
                    filesPage.visibility = View.GONE
                    webView.visibility = View.VISIBLE
                    enterImmersiveHtmlMode()
                    updateNavigationState()
                    webView.requestFocus()
                    Toast.makeText(
                        this@MainActivity,
                        "İdarəetmə üçün ekranın yuxarı-sol küncünə 2 dəfə toxun.",
                        Toast.LENGTH_LONG
                    ).show()
                    oldImportDirToDelete?.let { old ->
                        if (old != activeImportDir) old.deleteRecursively()
                        oldImportDirToDelete = null
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: android.webkit.WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        runOnUiThread {
                            htmlLoaded = false
                            webView.visibility = View.GONE
                            filesPage.visibility = View.GONE
                            selectButton.visibility = View.VISIBLE
                            selectButton.isEnabled = true
                            selectButton.text = "HTML faylını seç"
                            setPickerSystemBars()
                            Toast.makeText(
                                this@MainActivity,
                                "HTML səhifəsi açıla bilmədi: " +
                                    (error?.description?.toString() ?: "naməlum xəta"),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        }

        playerGestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent): Boolean = true

            override fun onDoubleTap(event: MotionEvent): Boolean {
                if (!htmlLoaded || RecordingService.isRecording ||
                    RecordingService.isPreparing || pendingStart || currentTab != "home"
                ) return false

                // A small top-left hot corner keeps the gesture away from the player's
                // normal album, transport and lyric controls.
                if (event.x <= dp(76) && event.y <= dp(76)) {
                    revealAppControls()
                    return true
                }
                return false
            }
        })
        webView.setOnTouchListener { _, event ->
            playerGestureDetector.onTouchEvent(event)
            false
        }

        root.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        webView.visibility = View.GONE

        selectButton = makeSelectButton().apply {
            visibility = View.VISIBLE
        }
        root.addView(
            selectButton,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(58),
                Gravity.CENTER
            ).apply {
                marginStart = dp(28)
                marginEnd = dp(28)
            }
        )

        filesPage = buildFilesPage()
        root.addView(
            filesPage,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        filesPage.visibility = View.GONE

        bottomNavigation = buildBottomNavigation()
        root.addView(
            bottomNavigation,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(76),
                Gravity.BOTTOM
            ).apply {
                leftMargin = dp(14)
                rightMargin = dp(14)
                bottomMargin = dp(8)
            }
        )

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            if (chromeVisible) {
                val safe = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            } else {
                view.setPadding(0, 0, 0, 0)
            }
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }

    private fun buildFilesPage(): ScrollView {
        filesContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(110))
            setBackgroundColor(0xFF080E1B.toInt())
        }
        return ScrollView(this).apply {
            setFillViewport(true)
            isVerticalScrollBarEnabled = false
            addView(filesContent, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
    }

    private fun buildBottomNavigation(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = premiumRounded(0xF20D1729.toInt(), 0xFF31415E.toInt(), dp(24).toFloat())
            elevation = dp(14).toFloat()
        }
        homeNavItem = makeNavItem("⌂", "Əsas ekran")
        filesNavItem = makeNavItem("▤", "Fayllar")
        homeNavItem.setOnClickListener { selectTab("home") }
        filesNavItem.setOnClickListener { selectTab("files") }
        bar.addView(homeNavItem, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            marginEnd = dp(5)
        })
        bar.addView(filesNavItem, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = dp(5)
        })
        return bar
    }

    private fun makeNavItem(iconText: String, caption: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), 0)
            addView(TextView(this@MainActivity).apply {
                text = iconText
                textSize = 22f
                gravity = Gravity.CENTER
                setTextColor(0xFFDDE5FF.toInt())
            }, LinearLayout.LayoutParams(dp(30), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(TextView(this@MainActivity).apply {
                text = caption
                textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(0xFFDDE5FF.toInt())
                setPadding(dp(4), 0, 0, 0)
            })
            isClickable = true
            isFocusable = true
        }
    }

    private fun selectTab(tab: String) {
        if (RecordingService.isRecording || RecordingService.isPreparing || pendingStart) {
            if (tab != "home") Toast.makeText(this, "Çəkiliş zamanı bölmə dəyişmək mümkün deyil.", Toast.LENGTH_SHORT).show()
            return
        }
        currentTab = if (tab == "files") "files" else "home"
        if (currentTab == "files") {
            webView.visibility = View.GONE
            selectButton.visibility = View.GONE
            filesPage.visibility = View.VISIBLE
            setPickerSystemBars()
            refreshFilesPage()
        } else {
            filesPage.visibility = View.GONE
            if (htmlLoaded) {
                webView.visibility = View.VISIBLE
                selectButton.visibility = View.GONE
                enterImmersiveHtmlMode()
            } else {
                webView.visibility = View.GONE
                selectButton.visibility = View.VISIBLE
                setPickerSystemBars()
            }
        }
        updateNavigationState()
        updateWebViewBottomInset()
    }

    private fun revealAppControls() {
        if (!htmlLoaded || RecordingService.isRecording ||
            RecordingService.isPreparing || pendingStart
        ) return
        currentTab = "home"
        setPickerSystemBars()
        bottomNavigation.alpha = 0f
        bottomNavigation.animate().alpha(1f).setDuration(180L).start()
        updateNavigationState()
        Toast.makeText(
            this,
            "Faylları idarə etmək üçün «Fayllar» bölməsinə keç.",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun updateNavigationState() {
        if (!::homeNavItem.isInitialized || !::filesNavItem.isInitialized) return
        val active = premiumRounded(0xFF2A3D68.toInt(), 0xFF647BFA.toInt(), dp(17).toFloat())
        val idle = premiumRounded(0x00000000, 0, dp(17).toFloat())
        homeNavItem.background = if (currentTab == "home") active else idle
        filesNavItem.background = if (currentTab == "files") active else idle
        homeNavItem.alpha = if (currentTab == "home") 1f else 0.7f
        filesNavItem.alpha = if (currentTab == "files") 1f else 0.7f
    }

    private fun premiumRounded(fill: Int, stroke: Int, radius: Float): android.graphics.drawable.GradientDrawable {
        return android.graphics.drawable.GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radius
            if (stroke != 0) setStroke(dp(1), stroke)
        }
    }

    private fun premiumLabel(value: String, size: Float, color: Int, bold: Boolean = false): TextView {
        return TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
            includeFontPadding = true
        }
    }

    private fun premiumCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(17), dp(17), dp(17), dp(17))
            background = premiumRounded(0xFF111D30.toInt(), 0xFF293A58.toInt(), dp(19).toFloat())
        }
    }

    private fun premiumAction(label: String, primary: Boolean, action: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(if (primary) android.graphics.Color.WHITE else 0xFFD5DDF0.toInt())
            background = if (primary) {
                android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(0xFF5578F5.toInt(), 0xFF8964F2.toInt())
                ).apply { cornerRadius = dp(14).toFloat() }
            } else premiumRounded(0xFF1A2941.toInt(), 0xFF3A4D6D.toInt(), dp(14).toFloat())
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }
    }

    private fun refreshFilesPage() {
        if (!::filesContent.isInitialized) return
        filesContent.removeAllViews()
        filesContent.addView(premiumLabel("Fayllar", 27f, 0xFFF4F6FF.toInt(), true))
        filesContent.addView(premiumLabel(
            "HTML kitabxanan və çəkiliş tarixçən.",
            13f, 0xFF8D9AB3.toInt()
        ).apply { setPadding(0, dp(6), 0, dp(22)) })

        val htmlFile = File(File(filesDir, SAVED_HTML_DIR), "index.html")
        val displayName = getSharedPreferences("html2mp4_library", Context.MODE_PRIVATE)
            .getString("saved_name", "HTML player") ?: "HTML player"
        val htmlCard = premiumCard()
        htmlCard.addView(premiumLabel("SAXLANMIŞ HTML", 10f, 0xFF91A0BE.toInt(), true))
        htmlCard.addView(premiumLabel(
            if (htmlFile.isFile) displayName else "Hələ HTML saxlanmayıb",
            17f, 0xFFF3F5FD.toInt(), true
        ).apply { setPadding(0, dp(9), 0, dp(5)) })
        htmlCard.addView(premiumLabel(
            if (htmlFile.isFile) "Tətbiqi hər açanda bu fayl Əsas ekranda avtomatik açılır."
            else "Fayl seç və yadda saxla. Növbəti açılışda avtomatik yüklənəcək.",
            12f, 0xFF8C9AB3.toInt()
        ))
        htmlCard.addView(premiumAction(
            if (htmlFile.isFile) "HTML faylını dəyiş" else "HTML seç və yadda saxla",
            true
        ) { chooseHtml() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ).apply { topMargin = dp(15) })
        if (htmlFile.isFile) {
            htmlCard.addView(premiumAction("Əsas ekranda aç", false) {
                openSavedHtml()
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
            ).apply { topMargin = dp(8) })
            htmlCard.addView(premiumAction("Saxlanmış HTML-i sil", false) {
                deleteSavedHtml()
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42)
            ).apply { topMargin = dp(8) })
        }
        filesContent.addView(htmlCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(22) })

        filesContent.addView(premiumLabel("ÇƏKİLİŞ JURNALI", 10f, 0xFF91A0BE.toInt(), true).apply {
            letterSpacing = 0.12f
            setPadding(dp(3), 0, 0, dp(11))
        })
        val raw = getSharedPreferences("html2mp4_history", Context.MODE_PRIVATE)
            .getString("items", "[]") ?: "[]"
        val history = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        if (history.length() == 0) {
            val emptyCard = premiumCard()
            emptyCard.addView(premiumLabel("Hələ çəkiliş yoxdur", 15f, 0xFFE7ECF8.toInt(), true))
            emptyCard.addView(premiumLabel(
                "Yaradılan MP4 videolar və texniki hesabatlar burada görünəcək.",
                12f, 0xFF8998B2.toInt()
            ).apply { setPadding(0, dp(7), 0, 0) })
            filesContent.addView(emptyCard)
        } else {
            for (i in history.length() - 1 downTo 0) {
                val log = history.optJSONObject(i) ?: continue
                val success = log.optString("state") == "success"
                val dateValue = log.optLong("timestamp", 0L)
                val dateText = if (dateValue > 0L) {
                    java.text.SimpleDateFormat("dd.MM.yyyy · HH:mm", java.util.Locale.getDefault())
                        .format(java.util.Date(dateValue))
                } else "Tarix məlum deyil"
                val card = premiumCard()
                val heading = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                heading.addView(premiumLabel(
                    if (success) "MP4 hazırdır" else "Çəkiliş xətası",
                    15f, if (success) 0xFF9AE6CC.toInt() else 0xFFFF9CAC.toInt(), true
                ), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                heading.addView(premiumLabel(dateText, 10f, 0xFF8190AA.toInt()))
                card.addView(heading)
                card.addView(premiumLabel(
                    log.optString("fileName", "HTML2MP4 video"),
                    13f, 0xFFE5EAF7.toInt(), true
                ).apply { setPadding(0, dp(9), 0, dp(5)) })
                val elapsed = (log.optLong("durationMs", 0L).coerceAtLeast(0L) / 1000L)
                val format = if (log.optString("format") == "169") "16:9" else "9:16"
                val elapsedText = (elapsed / 60L).toString() + ":" + (elapsed % 60L).toString().padStart(2, '0')
                card.addView(premiumLabel(
                    format + "  ·  " + elapsedText + "  ·  " + if (success) "Uğurlu" else "Xəta",
                    11f, 0xFF8E9BB2.toInt()
                ))
                card.addView(premiumLabel(
                    log.optString("message", ""),
                    11f, 0xFF9AA7BD.toInt()
                ).apply {
                    setPadding(0, dp(8), 0, 0)
                    maxLines = 5
                })
                val videoUri = log.optString("uri")
                if (success && videoUri.isNotBlank()) {
                    card.addView(premiumAction("Videonu aç", false) {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(Uri.parse(videoUri), "video/mp4")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            })
                        } catch (_: Exception) {
                            Toast.makeText(this, "Video açıla bilmədi.", Toast.LENGTH_SHORT).show()
                        }
                    }, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(42)
                    ).apply { topMargin = dp(10) })
                }
                filesContent.addView(card, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(11) })
            }
        }
    }

    private fun openSavedHtml() {
        val file = File(File(filesDir, SAVED_HTML_DIR), "index.html")
        if (!file.isFile) {
            Toast.makeText(this, "Saxlanmış HTML tapılmadı.", Toast.LENGTH_SHORT).show()
            return
        }
        if (htmlLoaded) selectTab("home") else loadSavedHtmlOnLaunch()
    }

    private fun deleteSavedHtml() {
        if (RecordingService.isRecording || RecordingService.isPreparing || pendingStart) return
        File(filesDir, SAVED_HTML_DIR).deleteRecursively()
        getSharedPreferences("html2mp4_library", Context.MODE_PRIVATE).edit().clear().apply()
        if (htmlLoaded) resetToPicker()
        currentTab = "files"
        selectTab("files")
        Toast.makeText(this, "Saxlanmış HTML silindi.", Toast.LENGTH_SHORT).show()
    }

    private fun makeSelectButton(): Button = Button(this).apply {
        text = "HTML faylını seç"
        isAllCaps = false
        textSize = 16f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(android.graphics.Color.WHITE)
        background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0xFF527BFF.toInt(), 0xFF765BFF.toInt())
        ).apply {
            cornerRadius = dp(16).toFloat()
        }
        stateListAnimator = null
        elevation = dp(3).toFloat()
        setPadding(dp(28), 0, dp(28), 0)
        minWidth = dp(240)
        minimumWidth = dp(240)
        minHeight = dp(58)
        minimumHeight = dp(58)
        setOnClickListener { chooseHtml() }
    }

    private fun configureSecureRecorderBridge(host: String) {
        val supported =
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (!supported) {
            recorderBridgeAvailable = false
            android.util.Log.e(
                "HTML2MP4",
                "Installed Android System WebView does not support secure document-start messaging."
            )
            Toast.makeText(
                this,
                "Android System WebView köhnədir. WebView-i yeniləyin və yenidən cəhd edin.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        try {
            WebViewCompat.removeWebMessageListener(webView, "HTML2MP4Native")
        } catch (_: Exception) {
            // It is harmless when this is the first imported page.
        }
        WebViewCompat.addWebMessageListener(
            webView,
            "HTML2MP4Native",
            setOf("https://" + host),
            object : WebViewCompat.WebMessageListener {
                override fun onPostMessage(
                    view: WebView,
                    message: WebMessageCompat,
                    sourceOrigin: Uri,
                    isMainFrame: Boolean,
                    replyProxy: JavaScriptReplyProxy
                ) {
                    if (message.type != WebMessageCompat.TYPE_STRING) return
                    if (!isTrustedRecorderOrigin(sourceOrigin, isMainFrame)) return
                    val payload = try {
                        JSONObject(message.data)
                    } catch (_: Exception) {
                        return
                    }

                    runOnUiThread {
                        if (!isTrustedRecorderOrigin(sourceOrigin, isMainFrame)) return@runOnUiThread
                        handleRecorderMessage(payload)
                        try {
                            replyProxy.postMessage(
                                JSONObject()
                                    .put("ok", true)
                                    .put(
                                        "recording",
                                        RecordingService.isRecording || RecordingService.isPreparing || pendingStart
                                    )
                                    .toString()
                            )
                        } catch (_: Exception) {
                            // The page may have navigated away while the command was handled.
                        }
                    }
                }
            }
        )
        recorderBridgeAvailable = true
    }

    private fun isTrustedRecorderOrigin(origin: Uri, isMainFrame: Boolean): Boolean {
        return isMainFrame &&
            origin.scheme.equals("https", ignoreCase = true) &&
            origin.host.equals(activeHtmlHost, ignoreCase = true) &&
            (origin.port == -1 || origin.port == 443) &&
            activeHtmlHost.isNotBlank()
    }

    private fun installRecorderAdapter(host: String) {
        if (!recorderBridgeAvailable) return
        recorderScriptHandler?.let {
            try { it.remove() } catch (_: Exception) {}
        }
        val script = """
            (() => {
              if (window !== window.top || !window.HTML2MP4Native) return;
              window.__html2mp4NativeRecording = false;
              const native = window.HTML2MP4Native;
              const send = (action, value) => {
                try {
                  const message = value === undefined
                    ? { action }
                    : { action, value };
                  native.postMessage(JSON.stringify(message));
                } catch (_) {}
              };
              Object.defineProperty(window, 'AndroidRecorder', {
                configurable: false,
                enumerable: false,
                writable: false,
                value: Object.freeze({
                  startRecording: () => send('start'),
                  stopRecording: () => send('stop'),
                  isRecording: () => window.__html2mp4NativeRecording === true,
                  setOutputFormat: format => send('format', format),
                  toggleOrientation: () => send('toggleOrientation')
                })
              });
            })();
        """.trimIndent()
        recorderScriptHandler = try {
            WebViewCompat.addDocumentStartJavaScript(
                webView,
                script,
                setOf("https://" + host)
            )
        } catch (error: Exception) {
            android.util.Log.e("HTML2MP4", "Secure recorder adapter could not be installed", error)
            null
        }
    }

    private fun handleRecorderMessage(payload: JSONObject) {
        when (payload.optString("action")) {
            "start" -> {
                val recentGesture =
                    SystemClock.uptimeMillis() - lastUserGestureAt <= USER_GESTURE_WINDOW_MS
                if (recentGesture) {
                    onHtmlStartRequested()
                } else {
                    dispatchRecorderEvent(
                        "error",
                        "Çəkilişi başlatmaq üçün HTML səhifəsindəki düyməyə toxun."
                    )
                }
            }
            "stop" -> onHtmlStopRequested()
            "perf" -> {
                payload.optJSONObject("value")?.let { perf ->
                    RecordingService.lastWebPerf = String.format(
                        Locale.US,
                        "rAF %.1f FPS (>25 ms: %d, max %.1f ms)",
                        perf.optDouble("rafFps", 0.0),
                        perf.optInt("longGapsOver25ms"),
                        perf.optDouble("maxGapMs", 0.0)
                    )
                }
            }
            "format" -> {
                if (pendingStart || RecordingService.isPreparing || RecordingService.isRecording) return
                outputFormat = if (payload.optString("value") == "169") "169" else "916"
                applyOutputOrientation()
                dispatchOutputFormatToHtml(outputFormat)
            }
            "toggleOrientation" -> {
                if (!pendingStart && !RecordingService.isPreparing && !RecordingService.isRecording) {
                    toggleOrientationFromHtml()
                }
            }
        }
    }

    private fun blockedResponse(status: Int, reason: String): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            status,
            reason,
            emptyMap(),
            java.io.ByteArrayInputStream(ByteArray(0))
        )
    }

    private fun chooseHtml() {
        if (RecordingService.isRecording || RecordingService.isPreparing || pendingStart) {
            Toast.makeText(this, "Çəkiliş davam edir. Əvvəlcə bildirişdən dayandır.", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/html", "application/xhtml+xml"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_HTML)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "HTML seçmək üçün fayl meneceri tapılmadı.", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Legacy activity result retained for MediaProjection compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_HTML -> {
                if (resultCode == RESULT_OK && data?.data != null) {
                    // The selected document is copied into private app storage immediately,
                    // so a long-lived document permission is not needed.
                    loadHtml(data.data!!)
                }
            }
            REQUEST_WEB_FILE -> {
                val result = if (resultCode == RESULT_OK && data != null) {
                    val clipData = data.clipData
                    when {
                        clipData != null ->
                            Array(clipData.itemCount) { index -> clipData.getItemAt(index).uri }
                        data.data != null -> arrayOf(data.data!!)
                        else -> null
                    }
                } else null
                fileChooserCallback?.onReceiveValue(result)
                fileChooserCallback = null
            }
            REQUEST_PROJECTION -> {
                if (resultCode == RESULT_OK && data != null && pendingStart) {
                    launchRecordingService(data)
                } else if (pendingStart) {
                    abortPendingStart("Ekran yazısı icazəsi verilmədi.")
                }
            }
        }
    }

    private fun loadHtml(uri: Uri) {
        if (RecordingService.isRecording || RecordingService.isPreparing || pendingStart) return
        selectButton.isEnabled = false
        selectButton.text = "HTML açılır…"
        setPickerSystemBars()

        try {
            htmlLoader.execute {
                var importDir: File? = null
                try {
                    val displayName = queryDisplayName(uri)
                    val reportedSize = contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.SIZE),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
                    } ?: -1L

                    if (reportedSize > MAX_HTML_BYTES) {
                        throw IllegalStateException("HTML faylı maksimum 50 MB ola bilər.")
                    }

                    importDir = File(cacheDir, IMPORT_DIR_PREFIX + UUID.randomUUID())
                    if (!importDir.mkdirs()) {
                        throw IllegalStateException("HTML üçün müvəqqəti qovluq yaradıla bilmədi.")
                    }
                    val htmlFile = File(importDir, "index.html")
                    val input = contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("HTML faylı oxunmadı.")

                    var total = 0L
                    input.use { stream ->
                        FileOutputStream(htmlFile).use { output ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                val count = stream.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > MAX_HTML_BYTES) {
                                    throw IllegalStateException("HTML faylı maksimum 50 MB ola bilər.")
                                }
                                output.write(buffer, 0, count)
                            }
                            output.fd.sync()
                        }
                    }
                    if (total == 0L) throw IllegalStateException("HTML faylı boşdur.")

                    val readyDir = importDir
                    persistSelectedHtml(File(readyDir, "index.html"), displayName)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) {
                            readyDir.deleteRecursively()
                            return@runOnUiThread
                        }
                        openImportedDirectory(readyDir)
                    }
                } catch (error: Exception) {
                    importDir?.deleteRecursively()
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            selectButton.isEnabled = true
                            selectButton.text = "HTML faylını seç"
                            selectButton.visibility = View.VISIBLE
                            webView.visibility = View.GONE
                            filesPage.visibility = View.GONE
                            currentTab = "home"
                            setPickerSystemBars()
                            updateNavigationState()
                            Toast.makeText(
                                this,
                                "HTML açılmadı: " +
                                    (error.localizedMessage ?: error.javaClass.simpleName),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            selectButton.isEnabled = true
            selectButton.text = "HTML faylını seç"
            Toast.makeText(this, "HTML yükləmə sistemi bağlıdır.", Toast.LENGTH_LONG).show()
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }?.takeIf { !it.isNullOrBlank() } ?: "player.html"
        } catch (_: Exception) {
            "player.html"
        }
    }

    private fun persistSelectedHtml(source: File, displayName: String) {
        val folder = File(filesDir, SAVED_HTML_DIR)
        if (!folder.exists() && !folder.mkdirs()) {
            throw IllegalStateException("HTML yaddaş qovluğu yaradıla bilmədi.")
        }
        val target = File(folder, "index.html")
        val staged = File(folder, "index.html.new")
        val backup = File(folder, "index.html.backup")
        staged.delete()
        backup.delete()
        FileInputStream(source).use { input ->
            FileOutputStream(staged).use { output ->
                input.copyTo(output)
                output.fd.sync()
            }
        }
        if (target.exists() && !target.renameTo(backup)) {
            staged.delete()
            throw IllegalStateException("Əvvəlki HTML yenilənə bilmədi.")
        }
        if (!staged.renameTo(target)) {
            if (backup.exists()) backup.renameTo(target)
            staged.delete()
            throw IllegalStateException("HTML faylı yadda saxlanıla bilmədi.")
        }
        backup.delete()
        getSharedPreferences("html2mp4_library", Context.MODE_PRIVATE).edit()
            .putString("saved_name", displayName)
            .putLong("saved_at", System.currentTimeMillis())
            .apply()
    }

    private fun openImportedDirectory(readyDir: File) {
        val oldDir = activeImportDir
        activeImportDir = readyDir
        oldImportDirToDelete = oldDir
        activeHtmlHost = "html2mp4-" + UUID.randomUUID().toString() + ".local"
        assetLoader = WebViewAssetLoader.Builder()
            .setDomain(activeHtmlHost)
            .addPathHandler(
                "/assets/",
                WebViewAssetLoader.InternalStoragePathHandler(this, readyDir)
            )
            .build()
        configureSecureRecorderBridge(activeHtmlHost)
        installRecorderAdapter(activeHtmlHost)
        htmlLoaded = false
        currentTab = "home"
        filesPage.visibility = View.GONE
        selectButton.visibility = View.GONE
        webView.visibility = View.VISIBLE
        webView.loadUrl("https://" + activeHtmlHost + "/assets/index.html")
        enterImmersiveHtmlMode()
        updateNavigationState()
        refreshFilesPage()
    }

    private fun loadSavedHtmlOnLaunch() {
        val savedFile = File(File(filesDir, SAVED_HTML_DIR), "index.html")
        if (!savedFile.isFile || htmlLoaded || RecordingService.isRecording || RecordingService.isPreparing) return
        try {
            htmlLoader.execute {
                var importDir: File? = null
                try {
                    if (savedFile.length() <= 0L || savedFile.length() > MAX_HTML_BYTES) {
                        throw IllegalStateException("Saxlanmış HTML faylının ölçüsü etibarlı deyil.")
                    }
                    importDir = File(cacheDir, IMPORT_DIR_PREFIX + UUID.randomUUID())
                    if (!importDir.mkdirs()) {
                        throw IllegalStateException("Müvəqqəti HTML qovluğu yaradıla bilmədi.")
                    }
                    val target = File(importDir, "index.html")
                    FileInputStream(savedFile).use { input ->
                        FileOutputStream(target).use { output ->
                            input.copyTo(output)
                            output.fd.sync()
                        }
                    }
                    val readyDir = importDir
                    runOnUiThread {
                        if (isFinishing || isDestroyed) {
                            readyDir.deleteRecursively()
                            return@runOnUiThread
                        }
                        openImportedDirectory(readyDir)
                    }
                } catch (error: Exception) {
                    importDir?.deleteRecursively()
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(
                                this,
                                "Saxlanmış HTML açıla bilmədi: " +
                                    (error.localizedMessage ?: error.javaClass.simpleName),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            Toast.makeText(this, "HTML yükləmə sistemi bağlıdır.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun onHtmlStartRequested() {
        if (!htmlLoaded || pendingStart || RecordingService.isRecording || RecordingService.isPreparing) return
        if (!recorderBridgeAvailable) {
            Toast.makeText(this, "Təhlükəsiz WebView körpüsü hazır deyil. WebView-i yeniləyin.", Toast.LENGTH_LONG).show()
            return
        }
        applyOutputOrientation()
        pendingStart = true
        updateKeepScreenOnState()
        pauseHtmlUntilRecorderReady()
        dispatchRecorderEvent("preparing", "İcazələr və qeyd sistemi hazırlanır")
        requestRecordingPermissions()
    }

    private fun requestRecordingPermissions() {
        val required = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            required.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            required.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (required.isNotEmpty()) {
            @Suppress("DEPRECATION")
            requestPermissions(required.toTypedArray(), REQUEST_AUDIO)
        } else {
            requestProjectionConsent()
        }
    }

    @Deprecated("Legacy permission callback retained for broad Android compatibility")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_AUDIO || !pendingStart) return

        val audioGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

        if (!audioGranted) {
            abortPendingStart("Daxili audio icazəsi verilmədi.")
            Toast.makeText(this, "Daxili audio yazısı üçün icazə lazımdır.", Toast.LENGTH_LONG).show()
            return
        }
        if (!notificationsGranted) {
            abortPendingStart("Bildiriş icazəsi verilmədi.")
            Toast.makeText(
                this,
                "Çəkilişi bildirişdən idarə etmək üçün HTML2MP4 bildirişlərini aktiv et.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        requestProjectionConsent()
    }

    private fun requestProjectionConsent() {
        if (!pendingStart) return
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(
                projectionManager.createScreenCaptureIntent(),
                REQUEST_PROJECTION
            )
        } catch (error: Exception) {
            abortPendingStart(
                "Ekran yazısı icazəsi açıla bilmədi: " +
                    (error.localizedMessage ?: "xəta")
            )
        }
    }

    private fun abortPendingStart(message: String) {
        orientationWaitAttempts = 0
        pendingStart = false
        serviceStartDispatched = false
        updateKeepScreenOnState()
        restoreOrientationAfterRecording()
        dispatchRecorderEvent("error", message)
        resumeHtmlPlaybackAfterReady()
        setStatus(message)
    }

    private fun pauseHtmlUntilRecorderReady() {
        if (!::webView.isInitialized) return
        val script = """
            (function(){
              window.__html2mp4WaitingForRecorder = true;
              document.querySelectorAll('audio,video').forEach(function(media){
                try {
                  media.__html2mp4WasPlaying = !media.paused;
                  media.pause();
                } catch (_) {}
              });
              window.dispatchEvent(new CustomEvent('androidrecorderprepare'));
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    private fun resumeHtmlPlaybackAfterReady() {
        if (!::webView.isInitialized) return
        val script = """
            (function(){
              window.__html2mp4WaitingForRecorder = false;
              document.querySelectorAll('audio,video').forEach(function(media){
                try {
                  if (media.__html2mp4WasPlaying) {
                    media.__html2mp4WasPlaying = false;
                    var promise = media.play();
                    if (promise && promise.catch) promise.catch(function(){});
                  }
                } catch (_) {}
              });
              window.dispatchEvent(new CustomEvent('androidrecorderready'));
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    private fun releaseHtmlPlaybackWait() {
        if (!::webView.isInitialized) return
        webView.evaluateJavascript(
            "window.__html2mp4WaitingForRecorder=false;window.dispatchEvent(new CustomEvent('androidrecordercancel'));",
            null
        )
    }

    private fun launchRecordingService(data: Intent) {
        val expectedOrientation = if (outputFormat == "169") {
            Configuration.ORIENTATION_LANDSCAPE
        } else {
            Configuration.ORIENTATION_PORTRAIT
        }
        val orientationCanBeRequested =
            !isInMultiWindowMode && resources.configuration.smallestScreenWidthDp < 600
        if (orientationCanBeRequested &&
            resources.configuration.orientation != expectedOrientation
        ) {
            if (orientationWaitAttempts < 20) {
                orientationWaitAttempts += 1
                applyOutputOrientation()
                webView.postDelayed({
                    if (pendingStart && !serviceStartDispatched) launchRecordingService(data)
                }, 100L)
                return
            }
            orientationWaitAttempts = 0
            abortPendingStart("Seçilmiş video formatı üçün ekran istiqaməti hazırlana bilmədi.")
            return
        }
        orientationWaitAttempts = 0
        serviceStartDispatched = true
        val serviceIntent = Intent(this, RecordingService::class.java).apply {
            action = RecordingService.ACTION_START
            putExtra(RecordingService.EXTRA_RESULT_CODE, Activity.RESULT_OK)
            putExtra(RecordingService.EXTRA_RESULT_DATA, data)
            putExtra(RecordingService.EXTRA_FORMAT, outputFormat)
        }
        lockOrientationForRecording()
        try {
            ContextCompat.startForegroundService(this, serviceIntent)
            enterImmersiveHtmlMode()
        } catch (error: Exception) {
            serviceStartDispatched = false
            restoreOrientationAfterRecording()
            abortPendingStart(
                "Qeyd başlatmaq olmadı: " +
                    (error.localizedMessage ?: error.javaClass.simpleName)
            )
        }
    }

    private fun onHtmlStopRequested() {
        if (pendingStart && !serviceStartDispatched &&
            !RecordingService.isPreparing && !RecordingService.isRecording
        ) {
            pendingStart = false
            restoreOrientationAfterRecording()
            dispatchRecorderEvent("stopped", "Çəkiliş başlamadan ləğv edildi.")
            resumeHtmlPlaybackAfterReady()
            return
        }
        if (serviceStartDispatched || RecordingService.isRecording || RecordingService.isPreparing) {
            try {
                startService(
                    Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_STOP)
                )
                setStatus("Qeyd dayandırılır, MP4 hazırlanır…")
            } catch (error: Exception) {
                setStatus("Qeyd dayandırıla bilmədi: " + (error.localizedMessage ?: "xəta"))
            }
        }
    }

    private fun dispatchRecorderEvent(state: String, message: String) {
        if (!::webView.isInitialized) return
        val detail = JSONObject()
            .put("state", state)
            .put("message", message)
            .toString()
        val recording = state == "recording" || state == "preparing"
        webView.evaluateJavascript(
            "window.__html2mp4NativeRecording=" + recording + ";" +
                "window.dispatchEvent(new CustomEvent('androidrecorderstatus',{detail:" + detail + "}));",
            null
        )
    }

    private fun applyOutputOrientation() {
        if (isInMultiWindowMode || resources.configuration.smallestScreenWidthDp >= 600) return
        val target = if (outputFormat == "169") {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        if (requestedOrientation != target) requestedOrientation = target
    }

    @android.annotation.SuppressLint("NewApi")
    private fun lockDisplayRateForRecording() {
        val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else windowManager.defaultDisplay
        val currentMode = activeDisplay?.mode ?: return
        val mode60 = activeDisplay.supportedModes
            .filter { it.physicalWidth == currentMode.physicalWidth && it.physicalHeight == currentMode.physicalHeight }
            .minByOrNull { kotlin.math.abs(it.refreshRate - 60f) }
            ?.takeIf { kotlin.math.abs(it.refreshRate - 60f) <= 2f } ?: return
        if (preRecordingDisplayModeId == null) {
            preRecordingDisplayModeId = window.attributes.preferredDisplayModeId
        }
        if (window.attributes.preferredDisplayModeId != mode60.modeId ||
            kotlin.math.abs(window.attributes.preferredRefreshRate - mode60.refreshRate) > 0.5f
        ) {
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = mode60.modeId
                preferredRefreshRate = mode60.refreshRate
            }
        }
    }

    private fun restoreDisplayRateAfterRecording() {
        val previous = preRecordingDisplayModeId ?: return
        preRecordingDisplayModeId = null
        window.attributes = window.attributes.apply {
            preferredDisplayModeId = previous
            preferredRefreshRate = 0f
        }
    }

    private fun lockOrientationForRecording() {
        lockDisplayRateForRecording()
        if (isInMultiWindowMode || resources.configuration.smallestScreenWidthDp >= 600) {
            preRecordingOrientation = null
            return
        }
        if (preRecordingOrientation == null) {
            preRecordingOrientation = requestedOrientation
        }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
    }

    private fun restoreOrientationAfterRecording() {
        val previous = preRecordingOrientation
        preRecordingOrientation = null
        if (previous != null && requestedOrientation != previous) requestedOrientation = previous
        restoreDisplayRateAfterRecording()
    }

    private fun dispatchOutputFormatToHtml(format: String) {
        if (!::webView.isInitialized) return
        val detail = JSONObject().put("format", format).toString()
        webView.evaluateJavascript(
            "window.dispatchEvent(new CustomEvent('androidrecorderformatchange',{detail:" + detail + "}));",
            null
        )
    }

    private fun toggleOrientationFromHtml() {
        if (pendingStart || RecordingService.isPreparing || RecordingService.isRecording) return
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        outputFormat = if (isLandscape) "916" else "169"
        applyOutputOrientation()
        webView.postDelayed({ dispatchOutputFormatToHtml(outputFormat) }, 180)
    }

    private fun setPickerSystemBars() {
        chromeVisible = true
        if (::bottomNavigation.isInitialized &&
            !RecordingService.isRecording && !RecordingService.isPreparing
        ) bottomNavigation.visibility = View.VISIBLE
        if (::filesPage.isInitialized && currentTab != "files") filesPage.visibility = View.GONE
        updateWebViewBottomInset()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            show(WindowInsetsCompat.Type.systemBars())
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        if (::root.isInitialized) ViewCompat.requestApplyInsets(root)
    }

    private fun updateWebViewBottomInset() {
        if (!::webView.isInitialized) return
        val params = webView.layoutParams as? FrameLayout.LayoutParams ?: return
        val desired = if (chromeVisible && htmlLoaded && currentTab == "home") dp(88) else 0
        if (params.bottomMargin != desired) {
            params.bottomMargin = desired
            webView.layoutParams = params
        }
    }

    private fun enterImmersiveHtmlMode() {
        chromeVisible = false
        updateWebViewBottomInset()
        if (::bottomNavigation.isInitialized) bottomNavigation.visibility = View.GONE
        if (::filesPage.isInitialized) filesPage.visibility = View.GONE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        root.setPadding(0, 0, 0, 0)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    private fun resetToPicker() {
        if (RecordingService.isRecording || RecordingService.isPreparing || pendingStart) {
            Toast.makeText(this, "Əvvəlcə çəkilişi dayandır.", Toast.LENGTH_SHORT).show()
            return
        }
        htmlLoaded = false
        recorderScriptHandler?.let {
            try { it.remove() } catch (_: Exception) {}
        }
        recorderScriptHandler = null
        try { WebViewCompat.removeWebMessageListener(webView, "HTML2MP4Native") } catch (_: Exception) {}
        activeHtmlHost.takeIf { it.isNotBlank() }?.let { host ->
            try { android.webkit.WebStorage.getInstance().deleteOrigin("https://" + host) } catch (_: Exception) {}
        }
        activeHtmlHost = ""
        assetLoader = null
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        webView.visibility = View.GONE
        selectButton.text = "HTML faylını seç"
        selectButton.isEnabled = true
        selectButton.visibility = View.VISIBLE
        activeImportDir?.deleteRecursively()
        activeImportDir = null
        oldImportDirToDelete?.deleteRecursively()
        oldImportDirToDelete = null
        setPickerSystemBars()
    }

    private fun cleanupInterruptedFiles() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        Thread({
            try {
                val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                val projection = arrayOf(MediaStore.Video.Media._ID)
                val cutoff = System.currentTimeMillis() / 1000L - 24L * 60L * 60L
                val selection = MediaStore.Video.Media.RELATIVE_PATH + "=? AND " +
                    MediaStore.Video.Media.IS_PENDING + "=1 AND " +
                    MediaStore.Video.Media.DATE_ADDED + "<?"
                contentResolver.query(
                    collection,
                    projection,
                    selection,
                    arrayOf("Movies/HTML2MP4/", cutoff.toString()),
                    null
                )?.use { cursor ->
                    val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idColumn)
                        contentResolver.delete(
                            android.content.ContentUris.withAppendedId(collection, id),
                            null,
                            null
                        )
                    }
                }
            } catch (error: Exception) {
                android.util.Log.w("HTML2MP4", "Interrupted MP4 cleanup failed", error)
            }
        }, "html2mp4-cleanup").start()
    }

    private fun cleanupOldImportDirectories() {
        Thread({
            try {
                cacheDir.listFiles()
                    ?.filter { it.isDirectory && it.name.startsWith(IMPORT_DIR_PREFIX) }
                    ?.forEach { dir ->
                        if (System.currentTimeMillis() - dir.lastModified() > 24L * 60L * 60L * 1000L) {
                            dir.deleteRecursively()
                        }
                    }
            } catch (error: Exception) {
                android.util.Log.w("HTML2MP4", "Import cache cleanup failed", error)
            }
        }, "html2mp4-import-cleanup").start()
    }

    private fun setStatus(message: String) {
        android.util.Log.i("HTML2MP4", message)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN ||
            event.actionMasked == MotionEvent.ACTION_UP
        ) {
            lastUserGestureAt = SystemClock.uptimeMillis()
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (htmlLoaded) {
            if (RecordingService.isRecording || RecordingService.isPreparing ||
                currentTab == "home"
            ) enterImmersiveHtmlMode() else setPickerSystemBars()
            webView.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('androidrecorderorientationchange'));",
                null
            )
        } else {
            setPickerSystemBars()
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        updateKeepScreenOnState()
        updateWebViewRendererPriority(RecordingService.isRecording || RecordingService.isPreparing)
        if (RecordingService.isRecording || RecordingService.isPreparing) {
            enterImmersiveHtmlMode()
        } else {
            setPickerSystemBars()
            if (!htmlLoaded) {
                selectButton.visibility = if (currentTab == "files") View.GONE else View.VISIBLE
                syncPickerRecordingState()
                if (currentTab == "files") {
                    filesPage.visibility = View.VISIBLE
                }
            } else if (currentTab == "files") {
                webView.visibility = View.GONE
                filesPage.visibility = View.VISIBLE
            } else {
                webView.visibility = View.VISIBLE
                enterImmersiveHtmlMode()
            }
        }
        showUnseenRecordingReport()
    }

    override fun onPause() {
        activityResumed = false
        super.onPause()
    }

    /**
     * Keep the foreground WebView renderer important while MediaProjection,
     * EGL and H.264 encoding are active. Restore its normal bound policy after
     * capture so ordinary playback and power use remain unchanged.
     */
    private fun updateWebViewRendererPriority(recording: Boolean) {
        if (!::webView.isInitialized || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val priority = if (recording) {
            WebView.RENDERER_PRIORITY_IMPORTANT
        } else {
            WebView.RENDERER_PRIORITY_BOUND
        }
        try {
            webView.setRendererPriorityPolicy(priority, false)
        } catch (error: Exception) {
            android.util.Log.w("HTML2MP4", "WebView renderer priority could not be updated", error)
        }
    }

    private fun updateKeepScreenOnState() {
        val keepAwake = pendingStart || RecordingService.isPreparing || RecordingService.isRecording
        if (keepAwake) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun syncPickerRecordingState() {
        if (!::selectButton.isInitialized || htmlLoaded) return
        val active = RecordingService.isRecording || RecordingService.isPreparing || pendingStart
        selectButton.isEnabled = !active
        selectButton.text = if (active) {
            "Çəkiliş gedir — bildirişdən dayandır"
        } else {
            "HTML faylını seç"
        }
    }

    private fun showUnseenRecordingReport() {
        if (RecordingService.isRecording || RecordingService.isPreparing) return
        val prefs = getSharedPreferences("html2mp4_status", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("report_pending", false)) return
        val message = prefs.getString("last_message", null)
        if (!message.isNullOrBlank()) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
        prefs.edit().putBoolean("report_pending", false).apply()
    }

    @Deprecated("Use the system back dispatcher")
    override fun onBackPressed() {
        when {
            RecordingService.isRecording || RecordingService.isPreparing || pendingStart -> {
                Toast.makeText(this, "Çəkilişi bildiriş panelindən dayandır.", Toast.LENGTH_SHORT).show()
            }
            currentTab == "files" -> selectTab("home")
            htmlLoaded && webView.canGoBack() -> webView.goBack()
            htmlLoaded -> selectTab("home")
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!RecordingService.isRecording && !RecordingService.isPreparing) restoreOrientationAfterRecording()
        try { unregisterReceiver(statusReceiver) } catch (_: Exception) {}
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        htmlLoader.shutdownNow()
        recorderScriptHandler?.let {
            try { it.remove() } catch (_: Exception) {}
        }
        if (::webView.isInitialized) {
            try { WebViewCompat.removeWebMessageListener(webView, "HTML2MP4Native") } catch (_: Exception) {}
        }
        val captureStillActive = RecordingService.isRecording || RecordingService.isPreparing
        if (!captureStillActive) {
            activeHtmlHost.takeIf { it.isNotBlank() }?.let { host ->
                try { android.webkit.WebStorage.getInstance().deleteOrigin("https://" + host) } catch (_: Exception) {}
            }
            val importDirs = listOfNotNull(activeImportDir, oldImportDirToDelete).distinct()
            if (importDirs.isNotEmpty()) {
                Thread({
                    importDirs.forEach { directory ->
                        try { directory.deleteRecursively() } catch (_: Exception) {}
                    }
                }, "html2mp4-import-cleanup").start()
            }
        }
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.removeAllViews()
            webView.destroy()
        }
        super.onDestroy()
    }
}
