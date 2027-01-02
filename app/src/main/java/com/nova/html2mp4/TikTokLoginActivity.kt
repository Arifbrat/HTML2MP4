package com.nova.html2mp4

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity

/** TikTok account sign-in in an in-app WebView; cookies are stored encrypted. */
class TikTokLoginActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private lateinit var status: TextView
    private lateinit var continueButton: Button
    private lateinit var loadingProgress: ProgressBar
    private var sessionSaved = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(7, 10, 17)
        window.navigationBarColor = Color.rgb(7, 10, 17)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            setBackgroundColor(Color.rgb(7, 10, 17))
        }
        root.addView(TextView(this).apply {
            text = "TikTok LIVE hesabına giriş"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(8))
        })
        status = TextView(this).apply {
            text = "TikTok hesabına daxil olun. Sessiya bu cihazda şifrələnmiş saxlanılır."
            textSize = 13f
            setTextColor(Color.LTGRAY)
        }
        root.addView(status)
        loadingProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
        }
        root.addView(loadingProgress, LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(10) })

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.userAgentString =
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    loadingProgress.visibility = View.VISIBLE
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    loadingProgress.visibility = View.GONE
                    CookieManager.getInstance().flush()
                    saveSessionIfReady()
                }
            }
        }
        root.addView(webView, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            topMargin = dp(12)
            bottomMargin = dp(12)
        })
        continueButton = Button(this).apply {
            text = "Giriş tamamlandı — davam et"
            isEnabled = false
            setOnClickListener {
                saveSessionIfReady()
                if (sessionSaved) {
                    setResult(RESULT_OK)
                    finish()
                } else {
                    status.text = "TikTok sessiyası hələ tapılmadı. Hesaba daxil olduğunuzdan əmin olun."
                }
            }
        }
        root.addView(continueButton, LinearLayout.LayoutParams(-1, dp(50)))
        setContentView(root)

        webView.loadUrl(
            "https://www.tiktok.com/login?is_modal=1&hide_toggle_login_signup=1" +
                "&enter_method=live_studio&enter_from=live_studio&lang=en"
        )
    }

    private fun saveSessionIfReady() {
        val cookie = CookieManager.getInstance().getCookie("https://www.tiktok.com").orEmpty()
        val valid = cookie.split(';').map { it.trim().substringBefore('=') }
            .any { it == "sessionid" || it == "sid_tt" }
        if (!valid) return
        runCatching {
            TikTokSessionStore(this).saveCookies(cookie)
        }.onSuccess {
            sessionSaved = true
            continueButton.isEnabled = true
            status.text = "TikTok sessiyası alındı və şifrələnmiş saxlanıldı. Davam edə bilərsiniz."
        }.onFailure {
            status.text = "Sessiyanı təhlükəsiz saxlamaq mümkün olmadı: " + it.message.orEmpty()
        }
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.removeAllViews()
            webView.destroy()
        }
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
