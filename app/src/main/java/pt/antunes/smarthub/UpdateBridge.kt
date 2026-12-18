package pt.antunes.smarthub

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/*
 * Atualizações dentro da app, como no Freezer.
 * O GitHub Actions publica no Release "latest" o SmartHub.apk e o versao.json ({"versao","code","notas","tamanho"}).
 * A página pergunta se há versão nova, descarrega com barra de progresso e abre o instalador do Android.
 */
class UpdateBridge(private val act: Activity, private val web: WebView) {
    private val base = "https://github.com/JoaoAntunesss/Smart-Home-Android-Panel/releases/latest/download/"
    @Volatile private var busy = false
    private var pending: File? = null

    private fun js(o: JSONObject) { web.post { web.evaluateJavascript("window.__upd&&window.__upd(" + o + ")", null) } }

    private fun localCode(): Long = try {
        val pi = act.packageManager.getPackageInfo(act.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    } catch (e: Exception) { 0L }

    /** Meteorologia pela app (aceita a raiz da Let's Encrypt também no Android 7.0). Resposta em window.__wxNat(texto). */
    @JavascriptInterface fun weather(url: String) {
        if (!url.startsWith("https://api.open-meteo.com/")) return
        Thread {
            val txt = try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 10_000; c.readTimeout = 15_000
                c.inputStream.bufferedReader().use { it.readText() }
            } catch (e: Exception) { "" }
            web.post { web.evaluateJavascript("window.__wxNat&&window.__wxNat(" + JSONObject.quote(txt) + ")", null) }
        }.start()
    }

    @JavascriptInterface fun version(): String = try { act.packageManager.getPackageInfo(act.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }

    private fun open(url: String): HttpURLConnection {
        var c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 20000; c.useCaches = false; c.instanceFollowRedirects = false
        var n = 0
        while (c.responseCode in 300..399 && n++ < 6) {   // o GitHub redireciona para outro servidor
            val loc = c.getHeaderField("Location"); c.disconnect()
            c = URL(URL(url), loc).openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 20000; c.useCaches = false; c.instanceFollowRedirects = false
        }
        return c
    }

    @JavascriptInterface fun check(manual: Boolean) {
        Thread {
            try {
                val c = open(base + "versao.json?t=" + System.currentTimeMillis() / 60000)
                if (c.responseCode != 200) throw Exception("erro " + c.responseCode)
                val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                val code = j.optLong("code", 0)
                val o = JSONObject().put("type", if (code > localCode()) "avail" else "none")
                    .put("versao", j.optString("versao")).put("notas", j.optString("notas")).put("tamanho", j.optLong("tamanho"))
                    .put("atual", version()).put("manual", manual)
                js(o)
            } catch (e: Exception) { js(JSONObject().put("type", "checkerr").put("manual", manual).put("text", e.message ?: "")) }
        }.start()
    }

    @JavascriptInterface fun download() {
        if (busy) return
        busy = true
        Thread {
            try {
                val dir = if (Build.VERSION.SDK_INT >= 24) File(act.cacheDir, "upd") else (act.getExternalFilesDir(null) ?: act.cacheDir)
                dir.mkdirs()
                val f = File(dir, "SmartHub.apk")
                val c = open(base + "SmartHub.apk")
                if (c.responseCode != 200) throw Exception("erro " + c.responseCode)
                val total = c.contentLength.toLong()
                var last = -1
                c.inputStream.use { inp -> f.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var got = 0L; var n: Int
                    while (inp.read(buf).also { n = it } >= 0) {
                        out.write(buf, 0, n); got += n
                        val p = if (total > 0) (got * 100 / total).toInt() else -1
                        if (p != last) { last = p; js(JSONObject().put("type", "prog").put("p", p).put("got", got).put("total", total)) }
                    }
                } }
                pending = f
                js(JSONObject().put("type", "done"))
                act.runOnUiThread { install() }
            } catch (e: Exception) { js(JSONObject().put("type", "dlerr").put("text", e.message ?: "")) }
            finally { busy = false }
        }.start()
    }

    /** Descarrega e instala outra app do GitHub do João (ex.: AWplayer). */
    @JavascriptInterface fun installApp(url: String) {
        if (busy || !url.startsWith("https://github.com/JoaoAntunesss/")) return
        busy = true
        Thread {
            try {
                val dir = if (Build.VERSION.SDK_INT >= 24) File(act.cacheDir, "upd") else (act.getExternalFilesDir(null) ?: act.cacheDir)
                dir.mkdirs()
                val f = File(dir, "app.apk")
                val c = open(url)
                if (c.responseCode != 200) throw Exception("erro " + c.responseCode)
                val total = c.contentLength.toLong(); var last = -1
                c.inputStream.use { inp -> f.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var got = 0L; var n: Int
                    while (inp.read(buf).also { n = it } >= 0) {
                        out.write(buf, 0, n); got += n
                        val p = if (total > 0) (got * 100 / total).toInt() else -1
                        if (p != last && p % 5 == 0) { last = p; js(JSONObject().put("type", "app_prog").put("p", p)) }
                    }
                } }
                pending = f
                js(JSONObject().put("type", "app_done"))
                act.runOnUiThread { install() }
            } catch (e: Exception) { js(JSONObject().put("type", "app_err").put("text", e.message ?: "")) }
            finally { busy = false }
        }.start()
    }

    private fun canInstall(): Boolean = Build.VERSION.SDK_INT < 26 || act.packageManager.canRequestPackageInstalls()

    @JavascriptInterface fun installNow() { act.runOnUiThread { install() } }

    private fun install() {
        val f = pending ?: return
        if (!canInstall()) {
            js(JSONObject().put("type", "perm"))
            try { act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.packageName))) } catch (e: Exception) {}
            return
        }
        try {
            val uri = if (Build.VERSION.SDK_INT >= 24) Uri.parse("content://" + act.packageName + ".apk/" + f.name) else Uri.fromFile(f)
            act.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (e: Exception) { js(JSONObject().put("type", "dlerr").put("text", e.message ?: "")) }
    }

    /** Ao voltar das definições "instalar apps desconhecidas", continua sozinho. */
    fun onResume() { if (pending != null && canInstall() && !busy) { val f = pending; if (f != null && f.exists()) install() } }
}

/** Entrega o APK descarregado ao instalador do Android (Android 7 ou mais recente). */
class ApkProvider : ContentProvider() {
    private var last = "SmartHub.apk"
    private fun file(uri: Uri? = null): File {
        val n = uri?.lastPathSegment?.let { if (it == "app.apk") "app.apk" else "SmartHub.apk" } ?: last
        last = n; return File(File(context!!.cacheDir, "upd"), n)
    }
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/vnd.android.package-archive"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor {
        val c = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)); val f = file(uri); c.addRow(arrayOf<Any>(f.name, f.length())); return c
    }
    override fun insert(uri: Uri, v: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
