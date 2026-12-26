package com.nova.html2mp4

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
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
import android.widget.Button
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var statusView: TextView
    private lateinit var toolbar: LinearLayout
    private var pendingStart = false
    private var projectionData: Intent? = null
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private val projectionManager by lazy { getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager }

    companion object {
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
                if (state == "stopped" || state == "error") {
                    toolbar.visibility = View.VISIBLE
                    if (state == "stopped") projectionData = null
                }
                dispatchRecorderEvent(state, message)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(16, 19, 27)
        window.navigationBarColor = android.graphics.Color.rgb(16, 19, 27)
        buildInterface()
        ContextCompat.registerReceiver(this, statusReceiver, IntentFilter(RecordingService.ACTION_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED)
        configureAudioCapturePolicy()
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
        }

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandMark = TextView(this).apply {
            text = "H"
            textSize = 21f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF6D8CFF.toInt(), 0xFF805BFF.toInt())
            ).apply { cornerRadius = dp(13).toFloat() }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }
        brandRow.addView(brandMark)
        val brandText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), 0, 0, 0)
        }
        brandText.addView(TextView(this).apply {
            text = "HTML2MP4"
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
        brandRow.addView(TextView(this).apply {
            text = "STUDIO"
            textSize = 9f
            letterSpacing = 1.4f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFFB7C5FF.toInt())
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = roundedBackground(0x223F69FF, 0x554F75FF, 1, 30)
        })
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

        webView = WebView(this).apply {
            setBackgroundColor(android.graphics.Color.rgb(8, 11, 18))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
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
                        type.split(",").map { value -> value.trim().lowercase() }
                    }.filter { it.isNotBlank() }.distinct()
                    val isVisualMedia = mimeTypes.isNotEmpty() &&
                        mimeTypes.all { it.startsWith("image/") || it.startsWith("video/") }

                    val chooserIntent = Intent(
                        if (isVisualMedia) Intent.ACTION_GET_CONTENT else Intent.ACTION_OPEN_DOCUMENT
                    ).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = when {
                            mimeTypes.size == 1 -> mimeTypes[0]
                            isVisualMedia -> "*/*"
                            else -> "*/*"
                        }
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
                override fun onPageFinished(view: WebView?, url: String?) {
                    setStatus("HTML hazırdır. Qeydiyyat HTML tərəfindən başladılacaq.")
                }
            }
            addJavascriptInterface(AndroidRecorderBridge(), "AndroidRecorder")
        }

        root.addView(webView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        root.addView(toolbar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ).apply {
            setMargins(dp(12), dp(12), dp(12), 0)
        })
        setContentView(root)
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

    private fun chooseHtml() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/html"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_HTML)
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
                if (resultCode == RESULT_OK && data != null) {
                    projectionData = data
                    setStatus("Ekran yazısı icazəsi alındı. HTML startRecording() çağıranda başlayacaq; mikrofon istifadə edilmir.")
                    if (pendingStart) launchRecordingService()
                } else {
                    pendingStart = false
                    setStatus("Ekran yazısı icazəsi verilmədi.")
                    dispatchRecorderEvent("error", "Ekran yazısı icazəsi verilmədi")
                }
            }
        }
    }

    private fun loadHtml(uri: Uri) {
        try {
            val html = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: throw IllegalStateException("HTML faylı oxunmadı")
            webView.loadDataWithBaseURL("https://html2mp4.local/", html, "text/html", "UTF-8", null)
            setStatus("HTML yükləndi. İlk versiyada HTML bir fayl daxilində olmalıdır.")
        } catch (error: Exception) {
            Toast.makeText(this, "HTML açılmadı: " + error.message, Toast.LENGTH_LONG).show()
            setStatus("HTML faylı açıla bilmədi.")
        }
    }

    private fun requestRecordingPermissions() {
        // Android displays its own runtime permission dialog when recording first needs audio.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            @Suppress("DEPRECATION")
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO)
        } else {
            requestProjectionConsent()
        }
    }

    @Deprecated("Legacy permission callback used for broad Android compatibility")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_AUDIO) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) requestProjectionConsent()
            else {
                pendingStart = false
                setStatus("Daxili audio icazəsi verilmədi. Mikrofon istifadə edilmir.")
                dispatchRecorderEvent("error", "Audio icazəsi verilmədi")
            }
        }
    }

    private fun requestProjectionConsent() {
        @Suppress("DEPRECATION")
        startActivityForResult(projectionManager.createScreenCaptureIntent(), REQUEST_PROJECTION)
    }

    private fun onHtmlStartRequested() {
        if (projectionData != null) {
            pendingStart = true
            launchRecordingService()
        } else {
            pendingStart = true
            requestRecordingPermissions()
        }
    }

    private fun launchRecordingService() {
        val data = projectionData ?: run { requestProjectionConsent(); return }
        pendingStart = false
        val serviceIntent = Intent(this, RecordingService::class.java).apply {
            action = RecordingService.ACTION_START
            putExtra(RecordingService.EXTRA_RESULT_CODE, Activity.RESULT_OK)
            putExtra(RecordingService.EXTRA_RESULT_DATA, data)
        }
        try {
            ContextCompat.startForegroundService(this, serviceIntent)
            projectionData = null
            toolbar.visibility = View.GONE
            setStatus("Qeyd başladılır…")
        } catch (error: Exception) {
            toolbar.visibility = View.VISIBLE
            setStatus("Qeyd başlatmaq olmadı: " + error.message)
            dispatchRecorderEvent("error", error.message ?: "Qeyd xətası")
        }
    }

    private fun onHtmlStopRequested() {
        startService(Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_STOP))
        setStatus("Qeyd dayandırılır, MP4 hazırlanır…")
    }

    private fun configureAudioCapturePolicy() {
        if (Build.VERSION.SDK_INT >= 29) {
            val manager = getSystemService(AUDIO_SERVICE) as AudioManager
            manager.allowedCapturePolicy = android.media.AudioAttributes.ALLOW_CAPTURE_BY_ALL
        }
    }

    private fun setStatus(message: String) {
        if (::statusView.isInitialized) statusView.text = message
    }

    private fun dispatchRecorderEvent(state: String, message: String) {
        if (!::webView.isInitialized) return
        val safeState = state.replace("\\", "\\\\").replace("'", "\\'")
        val safeMessage = message.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ")
        webView.post {
            webView.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('androidrecorderstatus',{detail:{state:'" + safeState + "',message:'" + safeMessage + "'}}));",
                null
            )
        }
    }

    private inner class AndroidRecorderBridge {
        @JavascriptInterface fun startRecording() { runOnUiThread { onHtmlStartRequested() } }
        @JavascriptInterface fun stopRecording() { runOnUiThread { onHtmlStopRequested() } }
        @JavascriptInterface fun isRecording(): Boolean = RecordingService.isRecording
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        try { unregisterReceiver(statusReceiver) } catch (_: Exception) { }
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }
}
