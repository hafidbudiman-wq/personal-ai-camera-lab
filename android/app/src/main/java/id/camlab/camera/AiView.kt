package id.camlab.camera

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.speech.tts.TextToSpeech
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import java.util.Locale

/** The analysis pages of a CamLab server (this phone or another one), shown inside a native screen. */
class AiView(private val activity: Activity, private val holder: ViewGroup) {
    private var web: WebView? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private var origin = ""

    @SuppressLint("SetJavaScriptEnabled") // only our own pages are ever loaded, see shouldOverrideUrlLoading
    fun open(page: String, server: String, token: String) {
        require(page in PAGES)
        origin = server
        if (tts == null) tts = TextToSpeech(activity.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) { tts?.language = Locale.forLanguageTag("id-ID"); ttsReady = true }
        }
        val w = web ?: WebView(activity).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    !request.url.toString().startsWith("$origin/")
            }
            addJavascriptInterface(Bridge(), "CamLabApp")
            holder.addView(this, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            web = this
        }
        val cookie = "${WebServer.COOKIE}=${Auth(token).cookie}; Path=/; HttpOnly; SameSite=Lax"
        CookieManager.getInstance().setCookie(server, cookie) { if (web === w && origin == server) w.loadUrl("$server/$page?embed=1") }
    }

    /** Destroys the page, so no analysis keeps running in the background. */
    fun close() {
        web?.let { web = null; holder.removeView(it); it.destroy() }
        tts?.stop()
    }

    fun resume() { web?.onResume() }
    fun pause() { web?.onPause() }
    fun destroy() { close(); tts?.shutdown(); tts = null }

    private inner class Bridge {
        @JavascriptInterface fun say(text: String) {
            if (ttsReady) tts?.speak(text.take(200), TextToSpeech.QUEUE_FLUSH, null, "camlab")
        }
    }

    companion object {
        val PAGES = listOf("analisa", "deteksi")
        const val LOCAL = "http://127.0.0.1:${CameraService.PORT}"
    }
}
