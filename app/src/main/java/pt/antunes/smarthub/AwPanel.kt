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
    private var sideMode = false
    private var proxyOn = true

    @SuppressLint("SetJavaScriptEnabled")
    fun open(url: String) {
        if (box != null) return
        proxyOn = url.contains("awdigital.pt")   // o teste de velocidade vai direto à rede, para medir bem
        onOpen()                            // as câmaras param enquanto se vê televisão
        // no tablet deitado, o AWplayer ocupa só a parte da direita: o painel da casa (relógio, tempo, botões) continua à vista
        val dm = act.resources.displayMetrics
        val side = if (dm.widthPixels / dm.density >= 880 && dm.widthPixels > dm.heightPixels) (300 * dm.density).toInt() else 0
        if (side == 0) home.onPause()
        sideMode = side > 0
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
        // o site do AWplayer usa um service worker: os pedidos dele também passam pelo Android
        if (android.os.Build.VERSION.SDK_INT >= 24) try {
            ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
                override fun shouldInterceptRequest(r: WebResourceRequest): WebResourceResponse? = proxy(r)
            })
        } catch (e: Exception) {}
        w.webViewClient = object : WebViewClient() {
            /* As listas de TV (Xtream/M3U) não deixam páginas web lê-las (CORS). Aqui o pedido é feito pelo Android
               e a resposta volta à página com autorização, como na app AWplayer. */
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                // sem service worker: dentro dele o Android bloqueia as listas em http
                if ((r.url.host ?: "").endsWith("awdigital.pt") && (r.url.path ?: "").endsWith("/sw.js"))
                    return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", HashMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                return proxy(r)
            }
            // O HLS próprio do WebView (Android 7) usa o MediaPlayer do sistema, que falha com estes canais:
            // dizer que não o suporta faz o AWplayer usar o hls.js, que passa pela rede da app.
            private val HLSFIX = "(function(){ if(window.__hlsfix) return; window.__hlsfix=1; var o=HTMLMediaElement.prototype.canPlayType; HTMLMediaElement.prototype.canPlayType=function(t){ return /mpegurl/i.test(String(t))?'':o.call(this,t); }; })();"
            override fun onPageStarted(v: WebView, url: String, fav: android.graphics.Bitmap?) { super.onPageStarted(v, url, fav); v.evaluateJavascript(HLSFIX, null) }
            override fun onPageFinished(v: WebView, url: String) {
                v.evaluateJavascript(HLSFIX, null)
                v.evaluateJavascript("(function(){ if(!navigator.serviceWorker) return; navigator.serviceWorker.getRegistrations().then(function(rs){ var had=!!navigator.serviceWorker.controller; Promise.all(rs.map(function(r){ return r.unregister(); })).then(function(){ if(had&&!sessionStorage.getItem('swgone')){ sessionStorage.setItem('swgone','1'); location.reload(); } }); }); })()", null)
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val h = r.url.host ?: return false
                return !(h.endsWith("awdigital.pt") || h.endsWith("speedtest.net") || h.endsWith("ookla.com") || h.endsWith("firebaseapp.com") || h.endsWith("googleapis.com") || h.endsWith("google.com"))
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
        root.addView(b, FrameLayout.LayoutParams(-1, -1).apply { leftMargin = side })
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
        if (!sideMode) home.onResume(); onClose(); chrome = null
        home.evaluateJavascript("window.__awClosed&&window.__awClosed()", null)
    }

    private fun proxy(r: WebResourceRequest): WebResourceResponse? {
        if (!proxyOn) return null
        val u = r.url; val h = u.host ?: return null
        if (r.method != "GET" || !(u.scheme == "http" || u.scheme == "https")) return null
        if (h.endsWith("awdigital.pt") || h.contains("google") || h.contains("gstatic") || h.contains("firebase") || h.contains("jsdelivr") || h.contains("cloudflare")) return null
        return try {
            var url = java.net.URL(u.toString()); var c: java.net.HttpURLConnection; var n = 0
            while (true) {
                c = url.openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 15000; c.readTimeout = 30000; c.instanceFollowRedirects = false
                for ((k, value) in r.requestHeaders) if (!k.equals("Origin", true) && !k.equals("Referer", true)) c.setRequestProperty(k, value)
                val code = c.responseCode
                if (code in 300..399 && n++ < 5) { val loc = c.getHeaderField("Location") ?: break; url = java.net.URL(url, loc); c.disconnect(); continue }
                break
            }
            val code = c.responseCode
            val ct = c.contentType ?: "application/octet-stream"
            val mime = ct.substringBefore(';').trim()
            val cs = Regex("charset=([^;]+)").find(ct)?.groupValues?.get(1)?.trim()
            val hd = HashMap<String, String>()
            c.headerFields.forEach { (k, vs) -> if (k != null && vs.isNotEmpty() && !k.startsWith("Access-Control", true)) hd[k] = vs.joinToString(",") }
            hd["Access-Control-Allow-Origin"] = "*"
            var body: java.io.InputStream = try { c.inputStream } catch (e: Exception) { c.errorStream ?: java.io.ByteArrayInputStream(ByteArray(0)) }
            // a lista do canal redirecionou para outro servidor: os segmentos têm de ser pedidos a esse servidor,
            // não ao primeiro (o WebView não sabe do redirecionamento, porque foi seguido aqui)
            val moved = url.toString() != u.toString()
            if (moved && code == 200 && (mime.contains("mpegurl", true) || u.path?.endsWith(".m3u8", true) == true || url.path.endsWith(".m3u8", true))) {
                val txt = body.bufferedReader().use { it.readText() }
                if (txt.startsWith("#EXTM3U")) {
                    val base = url
                    val out = txt.lines().joinToString("\n") { l ->
                        val t = l.trim()
                        when {
                            t.isEmpty() -> l
                            t.startsWith("#") -> Regex("URI=\"([^\"]+)\"").replace(l) { m -> "URI=\"" + java.net.URL(base, m.groupValues[1]) + "\"" }
                            else -> java.net.URL(base, t).toString()
                        }
                    }
                    hd.remove("Content-Length"); hd.remove("content-length")
                    body = java.io.ByteArrayInputStream(out.toByteArray())
                } else body = java.io.ByteArrayInputStream(txt.toByteArray())
            }
            WebResourceResponse(mime, cs, code, c.responseMessage?.ifBlank { "OK" } ?: "OK", hd, body)
        } catch (e: Exception) { null }
    }

    fun pause() { wv?.onPause() }
    fun resume() { wv?.onResume() }
}
