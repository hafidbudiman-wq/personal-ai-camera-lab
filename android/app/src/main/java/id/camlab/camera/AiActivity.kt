package id.camlab.camera

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import java.util.Locale

/** Shows the analysis pages on the camera phone itself, from this phone's own server. */
class AiActivity : Activity() {
    private lateinit var web: WebView
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false

    @SuppressLint("SetJavaScriptEnabled") // only our own pages are ever loaded, see shouldOverrideUrlLoading
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) { tts?.language = Locale.forLanguageTag("id-ID"); ttsReady = true }
        }
        web = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    !request.url.toString().startsWith("$ORIGIN/")
            }
            addJavascriptInterface(Bridge(), "CamLabApp")
        }
        setContentView(FrameLayout(this).apply { fitsSystemWindows = true; addView(web) })
        val page = intent.getStringExtra(EXTRA_PAGE).takeIf { it in PAGES } ?: PAGES.first()
        CookieManager.getInstance().setCookie(ORIGIN, "${WebServer.COOKIE}=${Auth(Settings.token(this)).cookie}; Path=/; HttpOnly; SameSite=Lax") {
            if (!isDestroyed) web.loadUrl("$ORIGIN/$page")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onResume() { super.onResume(); web.onResume() }
    override fun onPause() { web.onPause(); super.onPause() }
    override fun onDestroy() { tts?.shutdown(); web.destroy(); super.onDestroy() }

    private inner class Bridge {
        @JavascriptInterface fun say(text: String) {
            if (ttsReady) tts?.speak(text.take(200), TextToSpeech.QUEUE_FLUSH, null, "camlab")
        }
    }

    companion object {
        const val EXTRA_PAGE = "page"
        val PAGES = listOf("analisa", "deteksi")
        private const val ORIGIN = "http://127.0.0.1:${CameraService.PORT}"
    }
}
