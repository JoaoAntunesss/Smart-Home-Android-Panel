package pt.antunes.smarthub

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.webkit.*
import android.widget.FrameLayout
import android.widget.TextView

/**
 * AWplayer dentro do Smart Hub: uma página do player.awdigital.pt por cima da casa.
 * Só existe enquanto está aberta. Ao fechar é destruída, para não ficar a gastar memória no tablet.
 */
class AwPanel(private val act: Activity, private val root: FrameLayout, private val home: WebView, private val onOpen: () -> Unit, private val onClose: () -> Unit) {
    private var chrome: WebChromeClient? = null
    private var box: FrameLayout? = null
    private var wv: WebView? = null
    private var full: View? = null
    private var fullCb: WebChromeClient.CustomViewCallback? = null

    val isOpen get() = box != null

    @SuppressLint("SetJavaScriptEnabled")
    fun open(url: String) {
        if (box != null) return
        home.onPause(); onOpen()            // a casa e as câmaras ficam paradas enquanto se vê televisão
        val b = FrameLayout(act); b.setBackgroundColor(Color.BLACK)
        val w = WebView(act)
        w.setBackgroundColor(Color.BLACK)
        w.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW   // muitas listas de TV são http
            loadWithOverviewMode = true; useWideViewPort = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val h = r.url.host ?: return false
                return !(h.endsWith("awdigital.pt") || h.endsWith("firebaseapp.com") || h.endsWith("googleapis.com") || h.endsWith("google.com"))
            }
        }
        val cc = object : WebChromeClient() {
            override fun onShowCustomView(v: View, cb: CustomViewCallback) {
                full = v; fullCb = cb; b.addView(v, FrameLayout.LayoutParams(-1, -1))
            }
            override fun onHideCustomView() { full?.let { b.removeView(it) }; full = null; fullCb?.onCustomViewHidden(); fullCb = null }
        }
        chrome = cc; w.webChromeClient = cc
        b.addView(w, FrameLayout.LayoutParams(-1, -1))
        val x = TextView(act).apply {
            text = "✕"; textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setBackgroundColor(0x99000000.toInt())
            val d = (44 * act.resources.displayMetrics.density).toInt()
            layoutParams = FrameLayout.LayoutParams(d, d, Gravity.TOP or Gravity.END).apply { topMargin = d / 4; rightMargin = d / 4 }
            setOnClickListener { close() }
            contentDescription = "Fechar o AWplayer"
        }
        b.addView(x)
        root.addView(b, FrameLayout.LayoutParams(-1, -1))
        box = b; wv = w
        w.loadUrl(url)
    }

    /** Botão "voltar": primeiro dentro do AWplayer, e só depois fecha. */
    fun back(): Boolean {
        if (box == null) return false
        if (full != null) { chrome?.onHideCustomView(); return true }
        val w = wv
        if (w != null && w.canGoBack()) { w.goBack(); return true }
        close(); return true
    }

    fun close() {
        val b = box ?: return
        try { wv?.let { it.stopLoading(); it.loadUrl("about:blank"); b.removeView(it); it.destroy() } } catch (e: Exception) {}
        root.removeView(b); box = null; wv = null; full = null; fullCb = null
        home.onResume(); onClose(); chrome = null
        home.evaluateJavascript("window.__awClosed&&window.__awClosed()", null)
    }

    fun pause() { wv?.onPause() }
    fun resume() { wv?.onResume() }
}
