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
import android.view.KeyEvent
import android.media.AudioManager
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

class MainActivity : Activity(), android.hardware.SensorEventListener {
    // brilho: valor pedido pela página (ecrã de descanso à noite) e brilho automático pelo sensor de luz
    private var briOverride = -1f
    private var autoBri = false
    private var luxBri = -1f
    private var sm: android.hardware.SensorManager? = null
    private var fileCb: android.webkit.ValueCallback<Array<android.net.Uri>>? = null

    private fun applyBri() {
        val v = if (briOverride >= 0f) briOverride else if (autoBri && luxBri >= 0f) luxBri else -1f
        val lp = window.attributes
        if (lp.screenBrightness != v) { lp.screenBrightness = v; window.attributes = lp }
    }
    override fun onSensorChanged(e: android.hardware.SensorEvent) {
        val lux = e.values[0]
        val t = when { lux < 3f -> 0.04f; lux < 20f -> 0.12f; lux < 80f -> 0.3f; lux < 300f -> 0.55f; lux < 1000f -> 0.8f; else -> 1f }
        luxBri = if (luxBri < 0f) t else luxBri + (t - luxBri) * 0.35f
        applyBri()
    }
    override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
    private fun lightSensor(): android.hardware.Sensor? {
        if (sm == null) sm = getSystemService(SENSOR_SERVICE) as android.hardware.SensorManager
        return sm?.getDefaultSensor(android.hardware.Sensor.TYPE_LIGHT)
    }
    private fun setAuto(on: Boolean) {
        autoBri = on
        val ls = lightSensor()
        sm?.unregisterListener(this)
        if (on && ls != null) sm?.registerListener(this, ls, android.hardware.SensorManager.SENSOR_DELAY_NORMAL) else luxBri = -1f
        applyBri()
    }
    private lateinit var web: WebView
    private lateinit var spotify: SpotifyBridge
    private lateinit var voice: VoiceBridge
    private lateinit var upd: UpdateBridge
    private lateinit var cam: CamBridge
    private lateinit var aw: AwPanel

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // painel de parede: aparece por cima do ecrã de bloqueio (sem PIN, o bloqueio sai sozinho)
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        web = WebView(this)
        web.setBackgroundColor(0xFF1A1B21.toInt())
        // toque longo nas luzes abre as definições: sem menu de copiar texto do Android
        web.setOnLongClickListener { web.hitTestResult?.type != WebView.HitTestResult.EDIT_TEXT_TYPE }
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
        upd = UpdateBridge(this, web)
        web.addJavascriptInterface(upd, "UpdNative")
        web.webViewClient = WebViewClient()
        web.webChromeClient = object : WebChromeClient() {
            // escolher fotos para o ecrã de descanso (<input type="file">)
            override fun onShowFileChooser(view: WebView?, cb: android.webkit.ValueCallback<Array<android.net.Uri>>?, params: FileChooserParams?): Boolean {
                fileCb?.onReceiveValue(null); fileCb = cb
                return try {
                    val i = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply {
                        addCategory(android.content.Intent.CATEGORY_OPENABLE); type = "image/*"
                        putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, params?.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                    }
                    startActivityForResult(android.content.Intent.createChooser(i, "Escolher fotos"), REQ_FILE); true
                } catch (e: Exception) { fileCb = null; false }
            }
        }
        // a página e, por cima, a camada dos vídeos das câmaras (não apanha toques: passam para a página)
        val root = android.widget.FrameLayout(this)
        val camLayer = android.widget.FrameLayout(this)
        root.addView(web, android.widget.FrameLayout.LayoutParams(-1, -1))
        root.addView(camLayer, android.widget.FrameLayout.LayoutParams(-1, -1))
        cam = CamBridge(this, web, camLayer)
        web.addJavascriptInterface(cam, "CamNative")
        aw = AwPanel(this, root, web, { cam.pauseAll() }, { cam.resumeAll() })
        setContentView(root)
        if (savedInstanceState == null) web.loadUrl("file:///android_asset/index.html")
        else web.restoreState(savedInstanceState)
        intent?.getStringExtra("cfg")?.let { c -> web.postDelayed({ importCfg(c) }, 2500) }
        fs = getSharedPreferences("hub", MODE_PRIVATE).getBoolean("fs", true)
        web.addJavascriptInterface(HubBridge(), "HubNative")
        web.addJavascriptInterface(BtBridge(this, web), "BtNative")
        if (Build.VERSION.SDK_INT >= 21) web.addJavascriptInterface(MediaBridge(this), "MediaNative")
        web.addJavascriptInterface(KdeBridge(this, web), "KdeNative")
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

    private fun photoDir(): File = File(getExternalFilesDir(null) ?: filesDir, "fotos").apply { mkdirs() }

    private fun am(): AudioManager = getSystemService(AUDIO_SERVICE) as AudioManager
    private fun volPct(): Int { val a = am(); val m = a.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1); return Math.round(a.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / m) }
    private fun tellVol() { val p = volPct(); web.post { web.evaluateJavascript("window.__vol&&window.__vol($p)", null) } }

    /** Botões físicos do volume: muda o volume do tablet e mostra a barra da própria app. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val k = event.keyCode
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                try { am().adjustStreamVolume(AudioManager.STREAM_MUSIC, if (k == KeyEvent.KEYCODE_VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0) } catch (e: Exception) {}
                tellVol()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    inner class HubBridge {
        /** volume do tablet (e da coluna Bluetooth ligada), em percentagem */
        @JavascriptInterface fun getVol(): Int = try { volPct() } catch (e: Exception) { -1 }
        @JavascriptInterface fun setVol(pct: Int) { try { val a = am(); val m = a.getStreamMaxVolume(AudioManager.STREAM_MUSIC); a.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(pct.coerceIn(0, 100) * m / 100f), 0) } catch (e: Exception) {} }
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
            runOnUiThread { briOverride = if (v < 0f) -1f else v.coerceIn(0.01f, 1f); applyBri() }
        }
        @JavascriptInterface fun hasLightSensor(): Boolean = lightSensor() != null
        @JavascriptInterface fun isAutoBrightness(): Boolean = getSharedPreferences("hub", MODE_PRIVATE).getBoolean("autobri", false)
        @JavascriptInterface fun setAutoBrightness(on: Boolean) {
            getSharedPreferences("hub", MODE_PRIVATE).edit().putBoolean("autobri", on).apply()
            runOnUiThread { setAuto(on) }
        }
        @JavascriptInterface fun isBoot(): Boolean = getSharedPreferences("hub", MODE_PRIVATE).getBoolean("boot", true)
        /** Outras apps do tablet (ex.: AWplayer). */
        /** Abre o AWplayer dentro do Smart Hub (só o site do player). */
        @JavascriptInterface fun openAw(url: String) {
            if (!url.startsWith("https://player.awdigital.pt") && !url.startsWith("https://www.speedtest.net")) return
            runOnUiThread { aw.open(url) }
        }
        @JavascriptInterface fun closeAw() { runOnUiThread { aw.close() } }
        @JavascriptInterface fun isAwOpen(): Boolean = aw.isOpen
        @JavascriptInterface fun hasApp(pkg: String): Boolean = try { packageManager.getPackageInfo(pkg, 0); true } catch (e: Exception) { false }
        /** Liga logo ao PC pelo RustDesk (só endereços rustdesk://connection/new/<ID>). */
        @JavascriptInterface fun openRustDesk(id: String): Boolean = try {
            val clean = id.filter { it.isDigit() }
            if (clean.length < 6) false else {
                val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("rustdesk://connection/new/$clean"))
                i.setPackage("com.carriez.flutter_hbb"); i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(i); true
            }
        } catch (e: Exception) { false }
        @JavascriptInterface fun openApp(pkg: String): Boolean = try {
            val i = packageManager.getLaunchIntentForPackage(pkg) ?: packageManager.getLeanbackLaunchIntentForPackage(pkg)
            if (i != null) { i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i); true } else false
        } catch (e: Exception) { false }
        /** Fotos copiadas para Android/data/pt.antunes.smarthub/files/fotos (sem pedir permissões). */
        @JavascriptInterface fun folderPhotos(): String {
            val a = org.json.JSONArray()
            try { photoDir().listFiles()?.filter { it.isFile && it.name.lowercase().matches(Regex(".*\\.(jpe?g|png|webp)$")) }?.sortedBy { it.name }?.forEach { a.put(it.name) } } catch (e: Exception) {}
            return a.toString()
        }
        @JavascriptInterface fun photoData(name: String): String {
            return try {
                val f = File(photoDir(), File(name).name)
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(f.absolutePath, o)
                var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 1600) s *= 2
                var b = android.graphics.BitmapFactory.decodeFile(f.absolutePath, android.graphics.BitmapFactory.Options().apply { inSampleSize = s }) ?: return ""
                val m = 1600f / maxOf(b.width, b.height)
                if (m < 1f) b = Bitmap.createScaledBitmap(b, (b.width * m).toInt(), (b.height * m).toInt(), true)
                val out = java.io.ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.JPEG, 82, out)
                "data:image/jpeg;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
            } catch (e: Throwable) { "" }
        }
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
    override fun onResume() { super.onResume(); if (aw.isOpen) aw.resume() else web.onResume(); upd.onResume(); cam.resumeAll(); if (getSharedPreferences("hub", MODE_PRIVATE).getBoolean("autobri", false)) setAuto(true) }
    override fun onPause() { aw.pause(); web.onPause(); sm?.unregisterListener(this); cam.pauseAll(); super.onPause() }
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_FILE) return
        var res: Array<android.net.Uri>? = null
        if (resultCode == RESULT_OK && data != null) {
            val cd = data.clipData
            res = if (cd != null) Array(cd.itemCount) { cd.getItemAt(it).uri } else data.data?.let { arrayOf(it) }
        }
        fileCb?.onReceiveValue(res); fileCb = null
    }
    companion object { const val REQ_FILE = 78 }
    override fun onDestroy() { voice.destroy(); cam.releaseAll(); super.onDestroy() }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == VoiceBridge.REQ_MIC) voice.onPermission(grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (aw.back()) return
        web.evaluateJavascript("(window.__back&&window.__back())?1:0") { r ->
            if (r != "1") { if (web.canGoBack()) web.goBack() }   // é o ecrã inicial do tablet: não sai
        }
    }
}
