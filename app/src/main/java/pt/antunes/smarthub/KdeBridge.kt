package pt.antunes.smarthub

import android.app.Activity
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/**
 * Telemóveis e PCs com o KDE Connect no Wi-Fi de casa: bateria, chamadas, mensagens e "encontrar".
 * Fala o protocolo do KDE Connect (descoberta por UDP 1716, ligação TCP com TLS, emparelhamento pedido no telemóvel).
 */
class KdeBridge(private val act: Activity, private val web: WebView) {
    private val prefs = act.getSharedPreferences("kde", Context.MODE_PRIVATE)
    private val myId: String = prefs.getString("id", null) ?: UUID.randomUUID().toString().replace('-', '_').also { prefs.edit().putString("id", it).apply() }
    private val ALIAS = "smarthub_kde"
    private val PORT = 1716

    private class Dev(val id: String, var name: String, var type: String) {
        var out: OutputStream? = null; var sock: SSLSocket? = null
        var battery = -1; var charging = false; var online = false
        val notes = JSONArray()
    }
    private val devs = ConcurrentHashMap<String, Dev>()
    @Volatile private var running = false
    private var lock: WifiManager.MulticastLock? = null

    private fun paired(): MutableSet<String> = prefs.getStringSet("paired", emptySet())!!.toMutableSet()
    private fun setPaired(id: String, on: Boolean) { val p = paired(); if (on) p.add(id) else p.remove(id); prefs.edit().putStringSet("paired", p).apply() }

    private fun js(o: JSONObject) { web.post { web.evaluateJavascript("window.__kde&&window.__kde(" + o + ")", null) } }

    private fun identity(): JSONObject {
        val caps = JSONArray(listOf("kdeconnect.battery", "kdeconnect.notification", "kdeconnect.telephony", "kdeconnect.ping"))
        val outc = JSONArray(listOf("kdeconnect.battery.request", "kdeconnect.findmyphone.request", "kdeconnect.ping", "kdeconnect.notification.request"))
        return JSONObject().put("id", System.currentTimeMillis()).put("type", "kdeconnect.identity").put("body", JSONObject()
            .put("deviceId", myId).put("deviceName", "Smart Hub da casa").put("deviceType", "tablet")
            .put("protocolVersion", 8).put("incomingCapabilities", caps).put("outgoingCapabilities", outc).put("tcpPort", PORT))
    }

    /* certificado próprio, guardado no AndroidKeyStore */
    private fun ssl(): SSLContext {
        val ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null)
        if (!ks.containsAlias(ALIAS)) {
            val g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            val from = Calendar.getInstance().apply { add(Calendar.YEAR, -1) }; val to = Calendar.getInstance().apply { add(Calendar.YEAR, 10) }
            g.initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_DECRYPT)
                .setCertificateSubject(X500Principal("CN=$myId,O=KDE,OU=Kde connect"))
                .setCertificateSerialNumber(BigInteger.ONE).setCertificateNotBefore(from.time).setCertificateNotAfter(to.time)
                .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512, KeyProperties.DIGEST_NONE)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1)
                .build())
            g.generateKeyPair()
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); kmf.init(ks, null)
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
            override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, arrayOf<TrustManager>(trustAll), null) }
    }

    @JavascriptInterface fun start() {
        if (running || Build.VERSION.SDK_INT < 23) return
        running = true
        try { lock = (act.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("kde").apply { setReferenceCounted(false); acquire() } } catch (e: Exception) {}
        Thread { tcpServer() }.start()
        Thread { udpListen() }.start()
        Thread { while (running) { announce(); Thread.sleep(30000) } }.start()
    }

    private fun announce() {
        try { DatagramSocket().use { s -> s.broadcast = true; val b = (identity().toString() + "\n").toByteArray(); s.send(DatagramPacket(b, b.size, InetAddress.getByName("255.255.255.255"), PORT)) } } catch (e: Exception) {}
    }

    /* telemóvel liga-se a nós: recebemos a identidade dele e somos o lado "cliente" do TLS */
    private fun tcpServer() {
        try {
            val ss = ServerSocket(PORT)
            while (running) { val s = ss.accept(); Thread { try { val r = BufferedReader(InputStreamReader(s.getInputStream())); val id = JSONObject(r.readLine()); handshake(s, id, false) } catch (e: Exception) { try { s.close() } catch (x: Exception) {} } }.start() }
        } catch (e: Exception) {}
    }

    /* ouvimos o anúncio de um telemóvel: ligamo-nos a ele, enviamos a nossa identidade e somos o lado "servidor" do TLS */
    private fun udpListen() {
        try {
            DatagramSocket(null).use { s ->
                s.reuseAddress = true; s.bind(java.net.InetSocketAddress(PORT))
                val buf = ByteArray(8192)
                while (running) {
                    val p = DatagramPacket(buf, buf.size); s.receive(p)
                    try {
                        val o = JSONObject(String(p.data, 0, p.length).trim()); val b = o.getJSONObject("body")
                        val id = b.getString("deviceId"); if (id == myId || devs[id]?.online == true) continue
                        val port = b.optInt("tcpPort", PORT); val addr = p.address
                        Thread { try { val sk = Socket(addr, port); sk.getOutputStream().write((identity().toString() + "\n").toByteArray()); handshake(sk, o, true) } catch (e: Exception) {} }.start()
                    } catch (e: Exception) {}
                }
            }
        } catch (e: Exception) {}
    }

    private fun handshake(raw: Socket, idPkt: JSONObject, serverMode: Boolean) {
        val b = idPkt.getJSONObject("body"); val id = b.getString("deviceId")
        val ssl = ssl().socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
        ssl.useClientMode = !serverMode
        if (serverMode) ssl.wantClientAuth = true
        ssl.startHandshake()
        val out = ssl.outputStream; val r = BufferedReader(InputStreamReader(ssl.inputStream))
        val ver = b.optInt("protocolVersion", 7)
        var name = b.optString("deviceName", "Telemóvel"); var type = b.optString("deviceType", "phone")
        if (ver >= 8) {   // na versão 8 as identidades repetem-se já dentro do TLS
            out.write((identity().toString() + "\n").toByteArray()); out.flush()
            val again = JSONObject(r.readLine()).getJSONObject("body"); name = again.optString("deviceName", name); type = again.optString("deviceType", type)
        }
        val d = devs.getOrPut(id) { Dev(id, name, type) }; d.name = name; d.type = type
        d.sock = ssl; d.out = out; d.online = true
        js(JSONObject().put("type", "dev").put("id", id))
        if (id in paired()) send(d, "kdeconnect.battery.request", JSONObject().put("request", true))
        try {
            while (true) { val line = r.readLine() ?: break; if (line.isNotBlank()) onPacket(d, JSONObject(line)) }
        } catch (e: Exception) {}
        d.online = false; d.out = null
        js(JSONObject().put("type", "dev").put("id", id))
    }

    private fun send(d: Dev, type: String, body: JSONObject) {
        val o = d.out ?: return
        Thread { try { synchronized(o) { o.write((JSONObject().put("id", System.currentTimeMillis()).put("type", type).put("body", body).toString() + "\n").toByteArray()); o.flush() } } catch (e: Exception) {} }.start()
    }

    private fun onPacket(d: Dev, p: JSONObject) {
        val b = p.optJSONObject("body") ?: JSONObject()
        when (p.optString("type")) {
            "kdeconnect.pair" -> {
                if (b.optBoolean("pair")) {
                    when {
                        waiting.remove(d.id) -> { setPaired(d.id, true); send(d, "kdeconnect.battery.request", JSONObject().put("request", true)); js(JSONObject().put("type", "paired").put("id", d.id)) }
                        d.id in paired() -> send(d, "kdeconnect.pair", JSONObject().put("pair", true).put("timestamp", System.currentTimeMillis() / 1000))
                        else -> js(JSONObject().put("type", "pairReq").put("id", d.id).put("name", d.name))
                    }
                } else { setPaired(d.id, false); js(JSONObject().put("type", "dev").put("id", d.id)) }
            }
            "kdeconnect.battery" -> { if (d.id !in paired()) return; d.battery = b.optInt("currentCharge", -1); d.charging = b.optBoolean("isCharging"); js(JSONObject().put("type", "dev").put("id", d.id)) }
            "kdeconnect.notification" -> {
                if (d.id !in paired() || b.optBoolean("isCancel") || b.optBoolean("silent")) return
                val n = JSONObject().put("app", b.optString("appName")).put("title", b.optString("title")).put("text", b.optString("text", b.optString("ticker"))).put("t", System.currentTimeMillis())
                synchronized(d.notes) { d.notes.put(n); while (d.notes.length() > 20) d.notes.remove(0) }
                js(JSONObject().put("type", "note").put("id", d.id).put("name", d.name).put("n", n))
            }
            "kdeconnect.telephony" -> {
                if (d.id !in paired()) return
                js(JSONObject().put("type", "call").put("id", d.id).put("name", d.name).put("event", b.optString("event"))
                    .put("who", b.optString("contactName", b.optString("phoneNumber", ""))).put("text", b.optString("messageBody", "")))
            }
        }
    }

    private val waiting = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    @JavascriptInterface fun list(): String {
        val a = JSONArray(); val p = paired()
        devs.values.forEach { d -> a.put(JSONObject().put("id", d.id).put("name", d.name).put("type", d.type).put("online", d.online)
            .put("paired", d.id in p).put("battery", d.battery).put("charging", d.charging).put("notes", synchronized(d.notes) { JSONArray(d.notes.toString()) })) }
        return a.toString()
    }
    /** pede o emparelhamento: aparece um pedido no telemóvel para aceitar */
    @JavascriptInterface fun pair(id: String) { val d = devs[id] ?: return; waiting.add(id); send(d, "kdeconnect.pair", JSONObject().put("pair", true).put("timestamp", System.currentTimeMillis() / 1000)) }
    /** aceitar um pedido que veio do telemóvel */
    @JavascriptInterface fun accept(id: String) { val d = devs[id] ?: return; setPaired(id, true); send(d, "kdeconnect.pair", JSONObject().put("pair", true).put("timestamp", System.currentTimeMillis() / 1000)); send(d, "kdeconnect.battery.request", JSONObject().put("request", true)); js(JSONObject().put("type", "paired").put("id", id)) }
    @JavascriptInterface fun unpair(id: String) { val d = devs[id]; setPaired(id, false); if (d != null) send(d, "kdeconnect.pair", JSONObject().put("pair", false)) ; js(JSONObject().put("type", "dev").put("id", id)) }
    @JavascriptInterface fun ring(id: String) { val d = devs[id] ?: return; if (id in paired()) send(d, "kdeconnect.findmyphone.request", JSONObject()) }
    @JavascriptInterface fun refresh() { announce(); devs.values.forEach { if (it.id in paired()) send(it, "kdeconnect.battery.request", JSONObject().put("request", true)) } }
    @JavascriptInterface fun fingerprint(): String = try { val ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null); val c = ks.getCertificate(ALIAS); MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString(":") { "%02X".format(it) }.take(23) } catch (e: Exception) { "" }
}
