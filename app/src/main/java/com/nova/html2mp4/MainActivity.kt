package com.nova.html2mp4

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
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
        // Keep the WebView at a constant full size. The toolbar is an overlay,
        // not a layout row, so hiding it for recording cannot resize/recenter HTML.
        val root = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.rgb(16, 19, 27))
        }
        toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
            setBackgroundColor(android.graphics.Color.rgb(24, 29, 41))
        }
        toolbar.addView(TextView(this).apply {
            text = "HTML2MP4"
            textSize = 20f
            setTextColor(android.graphics.Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        })
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(makeButton("HTML seç") { chooseHtml() }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(6) })
        actions.addView(makeButton("Daxili səs icazəsi") { requestRecordingPermissions() }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(6) })
        toolbar.addView(actions)
        statusView = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFFB7C1D6.toInt())
            setPadding(dp(2), dp(8), dp(2), 0)
        }
        toolbar.addView(statusView)
        webView = WebView(this).apply {
            setBackgroundColor(android.graphics.Color.rgb(16, 19, 27))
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

                    // Android's native media picker is used for photos/videos.
                    // Audio, LRC and other documents continue to use the document picker.
                    val chooserIntent = Intent(
                        if (isVisualMedia) Intent.ACTION_GET_CONTENT else Intent.ACTION_OPEN_DOCUMENT
                    ).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = when {
                            mimeTypes.size == 1 -> mimeTypes[0]
                            isVisualMedia -> "*/*"
                            else -> if (mimeTypes.size == 1) mimeTypes[0] else "*/*"
                        }
                        if (mimeTypes.isNotEmpty()) {
                            putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
                        }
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
                    setStatus("HTML hazırdır. AndroidRecorder.startRecording() / stopRecording()")
                }
            }
            addJavascriptInterface(AndroidRecorderBridge(), "AndroidRecorder")
        }
        root.addView(webView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        root.addView(toolbar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))
        setContentView(root)
    }

    private fun makeButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 13f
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
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            AlertDialog.Builder(this)
                .setTitle("Daxili səsə icazə")
                .setMessage(
                    "Android daxili tətbiq səsini yazmaq üçün RECORD_AUDIO icazəsi tələb edir. " +
                    "HTML2MP4 mikrofonu açmır və ətrafdakı səsləri yazmır; yalnız AudioPlaybackCapture ilə tətbiqin audio çıxışını tutur."
                )
                .setNegativeButton("İmtina") { _, _ ->
                    pendingStart = false
                }
                .setPositiveButton("Davam et") { _, _ ->
                    @Suppress("DEPRECATION")
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO)
                }
                .show()
        } else requestProjectionConsent()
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
