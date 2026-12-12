package pt.antunes.smarthub

import android.annotation.SuppressLint
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import java.io.File
import java.io.FileOutputStream
import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var spotify: SpotifyBridge
    private lateinit var voice: VoiceBridge

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        web = WebView(this)
        web.setBackgroundColor(0xFF1A1B21.toInt())
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true            // guarda o estado das luzes (localStorage)
            allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        web.addJavascriptInterface(TuyaBridge(this, web), "TuyaNative")
        web.addJavascriptInterface(com.antunes.remote.TvBridge(this, web), "TvNative")
        web.addJavascriptInterface(LocalBridge(this, web), "TuyaLocalNative")
        spotify = SpotifyBridge(this, web)
        web.addJavascriptInterface(spotify, "SpotifyNative")
        voice = VoiceBridge(this, web)
        web.addJavascriptInterface(voice, "VoiceNative")
        web.webViewClient = WebViewClient()
        web.webChromeClient = WebChromeClient()
        setContentView(web)
        if (savedInstanceState == null) web.loadUrl("file:///android_asset/index.html")
        else web.restoreState(savedInstanceState)
        intent?.getStringExtra("cfg")?.let { c -> web.postDelayed({ importCfg(c) }, 2500) }
        fs = getSharedPreferences("hub", MODE_PRIVATE).getBoolean("fs", true)
        web.addJavascriptInterface(HubBridge(), "HubNative")
        applyFs()
        intent?.data?.let { if (it.scheme == "smarthub") spotify.handleRedirect(it) }
    }

    private var fs = true

    private fun applyFs() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            if (fs) (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
            else View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyFs()
    }

    private fun tellJs(ok: Boolean, msg: String) {
        web.post { web.evaluateJavascript("window.__snap && window.__snap(" + ok + "," + org.json.JSONObject.quote(msg) + ")", null) }
    }

    private fun saveShot(bmp: Bitmap) {
        Thread {
            try {
                val name = "SmartHub_" + System.currentTimeMillis() + ".jpg"
                if (Build.VERSION.SDK_INT >= 29) {
                    val cv = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SmartHub")
                    }
                    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)!!
                    contentResolver.openOutputStream(uri)!!.use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                    tellJs(true, "Guardada em Fotografias › SmartHub")
                } else {
                    val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: filesDir
                    val f = File(dir, name)
                    FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                    tellJs(true, "Guardada em " + f.absolutePath)
                }
            } catch (e: Exception) { tellJs(false, e.message ?: "erro") }
        }.start()
    }

    inner class HubBridge {
        /** Fotografa a zona do ecrã onde está o vídeo (x, y, largura, altura em pixels CSS). */
        @JavascriptInterface fun snapshot(x: Int, y: Int, w: Int, h: Int) {
            runOnUiThread {
                try {
                    val d = resources.displayMetrics.density
                    val loc = IntArray(2); web.getLocationInWindow(loc)
                    val ww = (w * d).toInt().coerceAtLeast(1); val hh = (h * d).toInt().coerceAtLeast(1)
                    val l = loc[0] + (x * d).toInt(); val t = loc[1] + (y * d).toInt()
                    val bmp = Bitmap.createBitmap(ww, hh, Bitmap.Config.ARGB_8888)
                    if (Build.VERSION.SDK_INT >= 26) {
                        PixelCopy.request(window, Rect(l, t, l + ww, t + hh), bmp, { res ->
                            if (res == PixelCopy.SUCCESS) saveShot(bmp) else tellJs(false, "Não foi possível capturar")
                        }, Handler(Looper.getMainLooper()))
                    } else {
                        val c = Canvas(bmp); c.translate(-l.toFloat(), -t.toFloat()); window.decorView.draw(c); saveShot(bmp)
                    }
                } catch (e: Exception) { tellJs(false, e.message ?: "erro") }
            }
        }

        @JavascriptInterface fun isFullscreen(): Boolean = fs
        /** Brilho do ecrã (0 a 1); -1 volta ao brilho do sistema. Usado no ecrã de descanso à noite. */
        @JavascriptInterface fun setBrightness(v: Float) {
            runOnUiThread { val lp = window.attributes; lp.screenBrightness = if (v < 0f) -1f else v.coerceIn(0.01f, 1f); window.attributes = lp }
        }
        @JavascriptInterface fun isBoot(): Boolean = getSharedPreferences("hub", MODE_PRIVATE).getBoolean("boot", false)
        @JavascriptInterface fun setBoot(on: Boolean) { getSharedPreferences("hub", MODE_PRIVATE).edit().putBoolean("boot", on).apply() }
        @JavascriptInterface fun isTv(): Boolean {
            val um = getSystemService(android.content.Context.UI_MODE_SERVICE) as android.app.UiModeManager
            val pm = packageManager
            return um.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
                pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) ||
                !pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN)
        }
        @JavascriptInterface fun exportPrefs(): String {
            val o = org.json.JSONObject()
            for (n in listOf("tuya", "tlocal", "tv", "spotify")) {
                val t = org.json.JSONObject()
                for ((k, v) in getSharedPreferences(n, MODE_PRIVATE).all) t.put(k, v)
                o.put(n, t)
            }
            return o.toString()
        }
        @JavascriptInterface fun setFullscreen(on: Boolean) {
            fs = on
            getSharedPreferences("hub", MODE_PRIVATE).edit().putBoolean("fs", on).apply()
            runOnUiThread { applyFs() }
        }
    }

    /** Importa a configuração (chaves nativas + dados da página) vinda de outro aparelho. */
    private fun importCfg(b64: String) {
        try {
            val txt = String(android.util.Base64.decode(b64, android.util.Base64.DEFAULT), Charsets.UTF_8)
            val o = org.json.JSONObject(txt)
            val pr = o.optJSONObject("p")
            if (pr != null) for (n in pr.keys()) {
                val e = getSharedPreferences(n, MODE_PRIVATE).edit(); val t = pr.getJSONObject(n)
                for (k in t.keys()) { val v = t.get(k); when (v) { is Boolean -> e.putBoolean(k, v); is Int -> e.putInt(k, v); is Long -> e.putLong(k, v); is String -> e.putString(k, v) } }
                e.apply()
            }
            val ls = o.optJSONObject("ls")
            if (ls != null) {
                val js = "try{var d=" + ls.toString() + ";for(var k in d)localStorage.setItem(k,d[k]);}catch(e){};location.reload();"
                web.post { web.evaluateJavascript(js, null) }
            } else web.post { web.reload() }
        } catch (e: Exception) { }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("cfg")?.let { importCfg(it) }
        intent.data?.let { if (it.scheme == "smarthub") spotify.handleRedirect(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); web.saveState(outState) }
    override fun onResume() { super.onResume(); web.onResume() }
    override fun onPause() { web.onPause(); super.onPause() }
    override fun onDestroy() { voice.destroy(); super.onDestroy() }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == VoiceBridge.REQ_MIC) voice.onPermission(grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("(window.__back&&window.__back())?1:0") { r ->
            if (r != "1") { if (web.canGoBack()) web.goBack() else super.onBackPressed() }
        }
    }
}
