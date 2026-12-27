package com.nova.html2mp4

import android.Manifest
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.ActivityNotFoundException
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.ValueCallback
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.Executors
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var statusView: TextView
    private lateinit var selectOverlay: Button
    private lateinit var toolbar: LinearLayout
    private lateinit var toolbarScroll: ScrollView
    @Volatile private var activeHtmlHost: String = "html2mp4.local"
    @Volatile private var outputFormat: String = "916"
    private var htmlLoaded = false
    private val htmlLoader = Executors.newSingleThreadExecutor()
    private var pendingStart = false
    private var preRecordingOrientation: Int? = null
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private val projectionManager by lazy { getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager }

    companion object {
        private const val MAX_HTML_BYTES = 50L * 1024L * 1024L
        private const val REQUEST_HTML = 1001
        private const val REQUEST_AUDIO = 1002
        private const val REQUEST_PROJECTION = 1003
        private const val REQUEST_WEB_FILE = 1004
    }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val state = intent?.getStringExtra(RecordingService.EXTRA_STATE) ?: return
            val message = intent.getStringExtra(RecordingService.EXTRA_MESSAGE) ?: state
            runOnUiThread {
                setStatus(message)
                // Keep the user's selected orientation; starting capture must never rotate the Activity.
                dispatchRecorderEvent(state, message)
                if (state == "stopped" || state == "error") {
                    setAudioCapturePolicy(false)
                    restoreOrientationAfterRecording()
                }
                if (state == "recording" || state == "error") {
                    resumeHtmlPlaybackAfterReady()
                } else if (state == "stopped") {
                    releaseHtmlPlaybackWait()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        buildInterface()
        cleanupInterruptedFiles()
        ContextCompat.registerReceiver(this, statusReceiver, IntentFilter(RecordingService.ACTION_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED)
        setAudioCapturePolicy(RecordingService.isRecording || RecordingService.isPreparing)
        setStatus("HTML faylını seç. Qeyd əmrlərini HTML özü göndərəcək.")
    }

    private fun buildInterface() {
        // The WebView always fills the screen; the premium control panel floats above it.
        val root = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.rgb(8, 11, 18))
        }

        toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(17), dp(18), dp(16))
            background = roundedBackground(0xF0141B2A.toInt(), 0xFF26334A.toInt(), 1, 24)
            elevation = dp(10).toFloat()
            isClickable = true
            isFocusable = true
        }

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandMark = ImageView(this).apply {
            setImageResource(R.drawable.html2mp4_icon)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = getString(R.string.app_name)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }
        brandRow.addView(brandMark)
        val brandText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), 0, 0, 0)
        }
        brandText.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 17f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFFF4F6FF.toInt())
        })
        brandText.addView(TextView(this).apply {
            text = "HTML-dən videoya"
            textSize = 11f
            setTextColor(0xFF8995AD.toInt())
        })
        brandRow.addView(brandText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toolbar.addView(brandRow)

        val heading = TextView(this).apply {
            text = "Videonu yarat"
            textSize = 25f
            typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
            setTextColor(0xFFF7F8FC.toInt())
            setPadding(0, dp(23), 0, dp(4))
        }
        toolbar.addView(heading)
        toolbar.addView(TextView(this).apply {
            text = "HTML layihəni aç və animasiyanı MP4 formatında qeydə al."
            textSize = 12f
            setTextColor(0xFF9AA6BC.toInt())
            setLineSpacing(dp(2).toFloat(), 1f)
        })

        val selectCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = roundedBackground(0xFF1A2334.toInt(), 0xFF34435E.toInt(), 1, 18)
        }
        selectCard.addView(TextView(this).apply {
            text = "LAYİHƏ FAYLI"
            textSize = 10f
            letterSpacing = 1.2f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFF9EACC7.toInt())
        })
        val selectButton = makeButton("＋    HTML faylı seç") { chooseHtml() }
        selectButton.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { topMargin = dp(11) }
        selectCard.addView(selectButton)
        val bundledButton = makeButton("Daxili Liquid Glass player-i aç") { loadBundledHtml() }
        bundledButton.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { topMargin = dp(9) }
        selectCard.addView(bundledButton)
        toolbar.addView(selectCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(19) })

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = roundedBackground(0xFF101827.toInt(), 0xFF26344B.toInt(), 1, 16)
        }
        statusCard.addView(TextView(this).apply {
            text = "VƏZİYYƏT"
            textSize = 9f
            letterSpacing = 1.3f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFF7F91B0.toInt())
        })
        statusView = TextView(this).apply {
            text = "HTML faylını seçərək başla."
            textSize = 12f
            setTextColor(0xFFD7DEEC.toInt())
            setPadding(0, dp(6), 0, 0)
        }
        statusCard.addView(statusView)
        toolbar.addView(statusCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })

        toolbarScroll = ScrollView(this).apply {
            isFillViewport = false
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(toolbar, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        webView = WebView(this).apply {
            setBackgroundColor(android.graphics.Color.rgb(8, 11, 18))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = true // Required for WebView's native file chooser result URIs.
            settings.allowFileAccessFromFileURLs = false
            settings.allowUniversalAccessFromFileURLs = false
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            settings.mediaPlaybackRequiresUserGesture = false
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
                    val mimeTypes = acceptedTypes.flatMap { type ->
                        type.split(",").mapNotNull { raw ->
                            val value = raw.trim().lowercase()
                            when {
                                value.isBlank() -> null
                                value.startsWith(".") -> MimeTypeMap.getSingleton()
                                    .getMimeTypeFromExtension(value.removePrefix("."))
                                value.contains("/") -> value
                                else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(value)
                            }
                        }
                    }.distinct()
                    val isVisualMedia = mimeTypes.isNotEmpty() &&
                        mimeTypes.all { it.startsWith("image/") || it.startsWith("video/") }
                    val chooserIntent = Intent(
                        if (isVisualMedia) Intent.ACTION_GET_CONTENT else Intent.ACTION_OPEN_DOCUMENT
                    ).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = if (mimeTypes.size == 1) mimeTypes[0] else "*/*"
                        if (mimeTypes.isNotEmpty()) putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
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
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return true
                    return uri.scheme != "https" || uri.host != activeHtmlHost
                }

                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                    val uri = request?.url ?: return null
                    val local = uri.scheme == "https" && uri.host == activeHtmlHost
                    val embedded = uri.scheme == "data" || uri.scheme == "blob" || uri.scheme == "about"
                    return when {
                        local -> WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                        embedded -> null
                        else -> WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url == "about:blank") return
                    installHtmlControls()
                    htmlLoaded = true
                    selectOverlay.visibility = View.GONE
                    webView.visibility = View.VISIBLE
                    toolbarScroll.visibility = View.GONE
                    enterImmersiveHtmlMode()
                    setStatus("HTML hazırdır. Qeydiyyat HTML tərəfindən başladılacaq.")
                }
            }
            addJavascriptInterface(AndroidRecorderBridge(), "AndroidRecorder")
        }

        root.addView(webView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        webView.visibility = View.GONE
        root.addView(toolbarScroll, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP
        ))
        selectOverlay = makeButton("HTML faylını seç") { chooseHtml() }.apply {
            textSize = 16f
            minHeight = dp(58)
            minimumHeight = dp(58)
            elevation = dp(4).toFloat()
            setPadding(dp(28), 0, dp(28), 0)
            visibility = View.GONE
        }
        root.addView(selectOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(58), Gravity.CENTER
        ))
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }

    private fun cleanupInterruptedFiles() {
        // Preserve app-private/cache files. Remove only abandoned unpublished
        // MP4 rows older than 24 hours, never an active recording.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        Thread({
            try {
                val collection = android.provider.MediaStore.Video.Media.getContentUri(
                    android.provider.MediaStore.VOLUME_EXTERNAL
                )
                val projection = arrayOf(android.provider.MediaStore.Video.Media._ID)
                val cutoff = System.currentTimeMillis() / 1000L - 24L * 60L * 60L
                val selection = "${android.provider.MediaStore.Video.Media.RELATIVE_PATH}=? AND " +
                    "${android.provider.MediaStore.Video.Media.IS_PENDING}=1 AND " +
                    "${android.provider.MediaStore.Video.Media.DATE_ADDED}<?"
                contentResolver.query(
                    collection, projection, selection, arrayOf("Movies/HTML2MP4/", cutoff.toString()), null
                )?.use { cursor ->
                    val idColumn = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Video.Media._ID)
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idColumn)
                        contentResolver.delete(android.content.ContentUris.withAppendedId(collection, id), null, null)
                    }
                }
            } catch (error: Exception) {
                android.util.Log.w("HTML2MP4", "Interrupted MP4 cleanup failed", error)
            }
        }, "html2mp4-cleanup").start()
    }

    private fun roundedBackground(
        fill: Int,
        stroke: Int,
        strokeWidth: Int,
        radius: Int
    ) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(strokeWidth), stroke)
    }

    private fun makeButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(android.graphics.Color.WHITE)
        background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0xFF527BFF.toInt(), 0xFF765BFF.toInt())
        ).apply { cornerRadius = dp(14).toFloat() }
        stateListAnimator = null
        elevation = dp(2).toFloat()
        setPadding(dp(12), 0, dp(12), 0)
        setOnClickListener { action() }
    }

    private fun loadBundledHtml() {
        htmlLoaded = false
        setStatus("Daxili player hazırlanır…")
        try {
            val html = assets.open("index.html").use { readBoundedHtml(it) }
            activeHtmlHost = createIsolatedHtmlHost()
            webView.visibility = View.VISIBLE
            webView.loadDataWithBaseURL(
                "https://$activeHtmlHost/", html, "text/html", "UTF-8", null
            )
        } catch (error: Exception) {
            toolbarScroll.visibility = View.VISIBLE
            webView.visibility = View.GONE
            setStatus("Daxili player açıla bilmədi: " + (error.localizedMessage ?: "xəta"))
        }
    }

    private fun readBoundedHtml(input: java.io.InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        input.use { stream ->
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                if (total > MAX_HTML_BYTES) {
                    throw IllegalStateException("HTML faylı çox böyükdür (maksimum 50 MB).")
                }
                output.write(buffer, 0, count)
            }
        }
        if (total == 0L) throw IllegalStateException("HTML faylı boşdur.")
        return String(output.toByteArray(), Charsets.UTF_8)
            .removePrefix("\uFEFF")
    }

    private fun createIsolatedHtmlHost(): String {
        val previousHost = activeHtmlHost
        if (previousHost != "html2mp4.local") {
            try {
                android.webkit.WebStorage.getInstance()
                    .deleteOrigin("https://$previousHost")
            } catch (error: Exception) {
                android.util.Log.w("HTML2MP4", "Previous WebView origin cleanup failed", error)
            }
        }
        return "html2mp4-${UUID.randomUUID()}.local"
    }

    private fun chooseHtml() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/html", "application/xhtml+xml"))
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_HTML)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "HTML faylı seçmək üçün fayl meneceri tapılmadı.", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Legacy activity result used for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_WEB_FILE -> {
                val result = if (resultCode == RESULT_OK && data != null) {
                    val clipData = data.clipData
                    when {
                        clipData != null -> Array(clipData.itemCount) { index -> clipData.getItemAt(index).uri }
                        data.data != null -> arrayOf(data.data!!)
                        else -> null
                    }
                } else null
                fileChooserCallback?.onReceiveValue(result)
                fileChooserCallback = null
            }
            REQUEST_HTML -> if (resultCode == RESULT_OK && data?.data != null) loadHtml(data.data!!)
            REQUEST_PROJECTION -> {
                if (resultCode == RESULT_OK && data != null && pendingStart) {
                    setStatus("Ekran yazısı icazəsi alındı. Qeyd başladılır…")
                    launchRecordingService(data)
                } else if (pendingStart) {
                    pendingStart = false
                    val message = if (resultCode != RESULT_OK) {
                        "Ekran yazısı icazəsi verilmədi."
                    } else {
                        "MediaProjection icazə məlumatı alınmadı."
                    }
                    setStatus(message)
                    setAudioCapturePolicy(false)
                    dispatchRecorderEvent("error", message)
                    resumeHtmlPlaybackAfterReady()
                }
            }
        }
    }

    private fun loadHtml(uri: Uri) {
        htmlLoaded = false
        selectOverlay.visibility = View.GONE
        toolbarScroll.visibility = View.VISIBLE
        webView.visibility = View.GONE
        setStatus("HTML faylı oxunur…")
        htmlLoader.execute {
            try {
                val size = contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
                } ?: -1L
                if (size > MAX_HTML_BYTES) throw IllegalStateException("HTML faylı çox böyükdür (maksimum 50 MB).")
                val html = contentResolver.openInputStream(uri)?.let { readBoundedHtml(it) }
                    ?: throw IllegalStateException("HTML faylı oxunmadı")
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        activeHtmlHost = createIsolatedHtmlHost()
                        webView.loadDataWithBaseURL(
                            "https://$activeHtmlHost/", html, "text/html", "UTF-8", null
                        )
                        setStatus("HTML yükləndi. Bütün resurslar HTML faylının daxilində olmalıdır.")
                    }
                }
            } catch (error: Throwable) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this, "HTML açılmadı: " + (error.message ?: error.javaClass.simpleName), Toast.LENGTH_LONG).show()
                        selectOverlay.visibility = View.VISIBLE
                        webView.visibility = View.GONE
                        setStatus("HTML faylı açıla bilmədi.")
                    }
                }
            }
        }
    }

    private fun requestRecordingPermissions() {
        // Android shows its own system dialogs; no custom permission explainer screen is used.
        val required = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            required.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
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

    @Deprecated("Legacy permission callback used for broad Android compatibility")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_AUDIO) {
            val audioGranted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(
                    this, Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED

            if (!audioGranted) {
                pendingStart = false
                setStatus("Daxili audio icazəsi verilmədi. Mikrofon istifadə edilmir.")
                Toast.makeText(this, "Daxili audio icazəsi verilməlidir.", Toast.LENGTH_LONG).show()
                setAudioCapturePolicy(false)
                dispatchRecorderEvent("error", "Audio icazəsi verilmədi")
                resumeHtmlPlaybackAfterReady()
                return
            }

            if (!notificationsGranted) {
                pendingStart = false
                setStatus("Bildiriş icazəsi verilmədi. Çəkilişi bildiriş panelindən idarə etmək üçün icazəni aktiv et.")
                Toast.makeText(
                    this,
                    "HTML2MP4 bildirişlərini aktiv et: Parametrlər → Tətbiqlər → HTML2MP4 → Bildirişlər.",
                    Toast.LENGTH_LONG
                ).show()
                setAudioCapturePolicy(false)
                dispatchRecorderEvent("error", "Bildiriş icazəsi verilmədi")
                resumeHtmlPlaybackAfterReady()
                return
            }

            if (pendingStart) requestProjectionConsent()
        }
    }

    private fun requestProjectionConsent() {
        @Suppress("DEPRECATION")
        startActivityForResult(projectionManager.createScreenCaptureIntent(), REQUEST_PROJECTION)
    }

    private fun onHtmlStartRequested() {
        if (pendingStart || RecordingService.isRecording || RecordingService.isPreparing) return
        applyOutputOrientation()
        pendingStart = true
        setAudioCapturePolicy(true)
        pauseHtmlUntilRecorderReady()
        dispatchRecorderEvent("preparing", "İcazələr və qeyd sistemi hazırlanır")
        requestRecordingPermissions()
    }

    // Freeze HTML media while Android permission dialogs are open.
    private fun pauseHtmlUntilRecorderReady() {
        if (!::webView.isInitialized) return
        val script = "(function(){window.__html2mp4WaitingForRecorder=true;document.querySelectorAll('audio,video').forEach(function(m){try{m.__html2mp4WasPlaying=!m.paused;m.pause();if(m.__html2mp4WasPlaying)m.currentTime=0;}catch(e){}});window.dispatchEvent(new CustomEvent('androidrecorderprepare'));})();"
        webView.evaluateJavascript(script, null)
    }

    private fun resumeHtmlPlaybackAfterReady() {
        if (!::webView.isInitialized) return
        val script = "(function(){window.__html2mp4WaitingForRecorder=false;document.querySelectorAll('audio,video').forEach(function(m){try{if(m.__html2mp4WasPlaying){m.__html2mp4WasPlaying=false;var p=m.play();if(p&&p.catch)p.catch(function(){});}}catch(e){}});window.dispatchEvent(new CustomEvent('androidrecorderready'));})();"
        webView.evaluateJavascript(script, null)
    }

    private fun releaseHtmlPlaybackWait() {
        if (!::webView.isInitialized) return
        webView.evaluateJavascript("window.__html2mp4WaitingForRecorder=false;window.dispatchEvent(new CustomEvent('androidrecordercancel'));", null)
    }

    private fun launchRecordingService(data: Intent) {
        pendingStart = false
        val serviceIntent = Intent(this, RecordingService::class.java).apply {
            action = RecordingService.ACTION_START
            putExtra(RecordingService.EXTRA_RESULT_CODE, Activity.RESULT_OK)
            putExtra(RecordingService.EXTRA_RESULT_DATA, data)
            putExtra(RecordingService.EXTRA_FORMAT, outputFormat)
        }
        lockOrientationForRecording()
        try {
            // Preserve the current orientation selected in the HTML screen.
            ContextCompat.startForegroundService(this, serviceIntent)
            toolbarScroll.visibility = View.GONE
            enterImmersiveHtmlMode()
            setStatus("Qeyd başladılır…")
        } catch (error: Exception) {
            pendingStart = false
            restoreOrientationAfterRecording()
            toolbarScroll.visibility = if (htmlLoaded) View.GONE else View.VISIBLE
            setStatus("Qeyd başlatmaq olmadı: " + error.message)
            setAudioCapturePolicy(false)
            dispatchRecorderEvent("error", error.message ?: "Qeyd xətası")
            resumeHtmlPlaybackAfterReady()
        }
    }

    private fun onHtmlStopRequested() {
        pendingStart = false
        startService(Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_STOP))
        setStatus("Qeyd dayandırılır, MP4 hazırlanır…")
    }

    private fun setAudioCapturePolicy(enabled: Boolean) {
        val manager = getSystemService(AUDIO_SERVICE) as AudioManager
        manager.allowedCapturePolicy = if (enabled) {
            android.media.AudioAttributes.ALLOW_CAPTURE_BY_ALL
        } else {
            android.media.AudioAttributes.ALLOW_CAPTURE_BY_SYSTEM
        }
    }

    private fun setStatus(message: String) {
        if (::statusView.isInitialized) statusView.text = message
    }

    private fun dispatchRecorderEvent(state: String, message: String) {
        if (!::webView.isInitialized) return
        val detail = JSONObject()
            .put("state", state)
            .put("message", message)
            .toString()
        webView.evaluateJavascript(
            "window.dispatchEvent(new CustomEvent('androidrecorderstatus',{detail:$detail}));",
            null
        )
    }

    private inner class AndroidRecorderBridge {
        @JavascriptInterface fun startRecording() { runOnUiThread { onHtmlStartRequested() } }
        @JavascriptInterface fun stopRecording() { runOnUiThread { onHtmlStopRequested() } }
        @JavascriptInterface fun isRecording(): Boolean = RecordingService.isRecording
        @JavascriptInterface fun setOutputFormat(format: String) {
            runOnUiThread {
                if (pendingStart || RecordingService.isPreparing || RecordingService.isRecording) {
                    return@runOnUiThread
                }
                outputFormat = if (format == "169") "169" else "916"
                applyOutputOrientation()
            }
        }
        @JavascriptInterface fun toggleOrientation() {
            runOnUiThread {
                if (!pendingStart && !RecordingService.isRecording && !RecordingService.isPreparing) {
                    toggleOrientationFromHtml()
                }
            }
        }
    }

    private fun applyOutputOrientation() {
        val target = if (outputFormat == "169") {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        if (requestedOrientation != target) requestedOrientation = target
    }

    private fun lockOrientationForRecording() {
        if (preRecordingOrientation == null) {
            preRecordingOrientation = requestedOrientation
        }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
    }

    private fun restoreOrientationAfterRecording() {
        val previous = preRecordingOrientation ?: return
        preRecordingOrientation = null
        if (requestedOrientation != previous) requestedOrientation = previous
    }

    private fun dispatchOutputFormatToHtml(format: String) {
        if (!::webView.isInitialized) return
        val detail = JSONObject().put("format", format).toString()
        webView.evaluateJavascript(
            "window.dispatchEvent(new CustomEvent('androidrecorderformatchange',{detail:$detail}));",
            null
        )
    }

    private fun toggleOrientationFromHtml() {
        if (pendingStart || RecordingService.isPreparing || RecordingService.isRecording) return
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        outputFormat = if (isLandscape) "916" else "169"
        requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        webView.postDelayed({
            updateHtmlOrientationButton()
            dispatchOutputFormatToHtml(outputFormat)
        }, 180)
    }

    private fun updateHtmlOrientationButton() {
        if (!::webView.isInitialized || webView.url == "about:blank") return
        val label = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) "↻ Şaquli" else "↻ Yatay"
        webView.evaluateJavascript("(function(){var b=document.getElementById('html2mp4-orientation');if(b)b.textContent='" + label + "';})();", null)
    }

    private fun installHtmlControls() {
        val script = """
            (function(){
              var b=document.getElementById('html2mp4-orientation');
              if(!b){
                b=document.createElement('button');
                b.id='html2mp4-orientation';
                b.type='button';
                b.setAttribute('aria-label','Ekranı şaquli və ya yatay çevir');
                b.style.cssText='position:fixed;z-index:2147483647;top:calc(env(safe-area-inset-top,0px) + 12px);right:12px;padding:10px 15px;border:1px solid rgba(255,255,255,.24);border-radius:999px;background:rgba(15,20,32,.78);color:#fff;font:600 13px sans-serif;';
                b.addEventListener('click',function(){if(window.AndroidRecorder&&!AndroidRecorder.isRecording())AndroidRecorder.toggleOrientation();});
                (document.body||document.documentElement).appendChild(b);
              }
              function visible(e){return !!(e&&e.getClientRects().length&&getComputedStyle(e).visibility!=='hidden'&&getComputedStyle(e).display!=='none');}
              function refresh(){
                var controls=[].slice.call(document.querySelectorAll('button,[role=button],input[type=button],input[type=submit]'));
                var setup=controls.some(function(e){return e!==b&&visible(e)&&((e.innerText||e.value||'').trim().toLocaleLowerCase().indexOf('başlat')>=0);});
                var nextDisplay=setup?'block':'none';
                if(b.style.display!==nextDisplay)b.style.display=nextDisplay;
                controls.forEach(function(e){
                  var t=(e.innerText||e.value||'').replace(/\s+/g,' ').trim().toLocaleLowerCase();
                  // Keep the explicit stop control on the HTML2MP4 demo page visible.
                  // Other imported HTML stop controls remain hidden as requested for the player UI.
                  var isDemoStop=e.id==='stop'||e.id==='html2mp4-stop'||e.hasAttribute('data-html2mp4-stop');
                  if(!isDemoStop&&(t.indexOf('çəkilişi bitir')>=0||t.indexOf('çəkilişi dayandır')>=0)&&e.style.display!=='none'){
                    e.style.display='none';
                    e.setAttribute('aria-hidden','true');
                  }
                });
              }
              b.textContent=(screen.orientation&&screen.orientation.type&&screen.orientation.type.indexOf('landscape')>=0)?'↻ Şaquli':'↻ Yatay';
              refresh();
              new MutationObserver(refresh).observe(document.documentElement,{subtree:true,childList:true,characterData:true,attributes:true,attributeFilter:['class','style','hidden']});
              window.addEventListener('resize',refresh);
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    private fun enterImmersiveHtmlMode() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (htmlLoaded) {
            enterImmersiveHtmlMode()
            updateHtmlOrientationButton()
        }
    }

    override fun onResume() {
        super.onResume()
        if (htmlLoaded) {
            toolbarScroll.visibility = View.GONE
            enterImmersiveHtmlMode()
        } else if (::toolbar.isInitialized && !RecordingService.isRecording) {
            toolbarScroll.visibility = View.VISIBLE
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        try { unregisterReceiver(statusReceiver) } catch (_: Exception) { }
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        htmlLoader.shutdownNow()
        if (!RecordingService.isRecording && !RecordingService.isPreparing) {
            try { setAudioCapturePolicy(false) } catch (_: Exception) {}
        }
        if (activeHtmlHost != "html2mp4.local") {
            try {
                android.webkit.WebStorage.getInstance()
                    .deleteOrigin("https://$activeHtmlHost")
            } catch (_: Exception) {}
        }
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.removeJavascriptInterface("AndroidRecorder")
            webView.loadUrl("about:blank")
            webView.removeAllViews()
            webView.destroy()
        }
        super.onDestroy()
    }
}
