package pt.antunes.smarthub

import android.app.Activity
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAssignedNumbers
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject

/**
 * Liga a coluna Bluetooth só como saída de som (A2DP).
 * O perfil de chamadas (HFP) fica desligado, para o microfone do tablet continuar a ser usado
 * pelo assistente de voz em vez do microfone da coluna.
 */
class BtBridge(private val act: Activity, private val web: WebView) {
    private val ad: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private var a2dp: BluetoothA2dp? = null
    private var hfp: BluetoothHeadset? = null
    private var pending: String? = null

    init {
        try {
            ad?.getProfileProxy(act, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(p: Int, proxy: BluetoothProfile) {
                    if (p == BluetoothProfile.A2DP) a2dp = proxy as BluetoothA2dp
                    if (p == BluetoothProfile.HEADSET) hfp = proxy as BluetoothHeadset
                    pending?.let { if (a2dp != null) { pending = null; doConnect(it) } }
                }
                override fun onServiceDisconnected(p: Int) {
                    if (p == BluetoothProfile.A2DP) a2dp = null
                    if (p == BluetoothProfile.HEADSET) hfp = null
                }
            }, BluetoothProfile.A2DP)
            ad?.getProfileProxy(act, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(p: Int, proxy: BluetoothProfile) { if (p == BluetoothProfile.HEADSET) hfp = proxy as BluetoothHeadset }
                override fun onServiceDisconnected(p: Int) { hfp = null }
            }, BluetoothProfile.HEADSET)
        } catch (e: Exception) {}
        // bateria: as colunas mandam-na pelo perfil de chamadas (comandos AT da Apple e da Plantronics)
        try {
            val f = IntentFilter(BluetoothHeadset.ACTION_VENDOR_SPECIFIC_HEADSET_EVENT)
            f.addCategory(BluetoothHeadset.VENDOR_SPECIFIC_HEADSET_EVENT_COMPANY_ID_CATEGORY + "." + BluetoothAssignedNumbers.APPLE)
            f.addCategory(BluetoothHeadset.VENDOR_SPECIFIC_HEADSET_EVENT_COMPANY_ID_CATEGORY + "." + BluetoothAssignedNumbers.PLANTRONICS)
            f.addAction("android.bluetooth.device.action.BATTERY_LEVEL_CHANGED")
            act.registerReceiver(object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { hfpGuard(i) } }, IntentFilter(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED))
            act.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    var lvl = -1
                    if (i.action == "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED") lvl = i.getIntExtra("android.bluetooth.device.extra.BATTERY_LEVEL", -1)
                    else {
                        val cmd = i.getStringExtra(BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_CMD) ?: ""
                        val args = i.getSerializableExtra(BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_ARGS) as? Array<*>
                        if (args != null) try {
                            if (cmd.contains("IPHONEACCEV")) { var k = 1; while (k + 1 < args.size) { if (args[k].toString().trim() == "1") lvl = (args[k + 1].toString().trim().toInt() + 1) * 10; k += 2 } }
                            else if (cmd.contains("XEVENT") && args.size >= 3 && args[0].toString().trim().equals("BATTERY", true)) {
                                val n = args[1].toString().trim().toInt(); val m = args[2].toString().trim().toInt(); if (m > 0) lvl = Math.round(n * 100f / m)
                            }
                        } catch (e: Exception) {}
                    }
                    if (lvl in 0..100) { batt = lvl; battAt = System.currentTimeMillis(); cb(JSONObject().put("battery", lvl).put("quiet", true)) }
                }
            }, f)
        } catch (e: Exception) {}
    }

    /** A coluna ligou-se sozinha também como mãos-livres: tira-lhe o microfone, para o assistente ouvir pelo tablet. */
    private fun hfpGuard(i: Intent) {
        val st = i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
        val dv = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
        if (st != BluetoothProfile.STATE_CONNECTED || checking) return
        web.postDelayed({ try { if (!checking) hfp?.let { it.javaClass.getMethod("disconnect", BluetoothDevice::class.java).invoke(it, dv) } } catch (e: Exception) {} }, 2500)
    }

    @Volatile private var batt = -1
    @Volatile private var battAt = 0L
    @Volatile private var checking = false

    @JavascriptInterface fun battery(): Int = batt
    @JavascriptInterface fun batteryAge(): Long = if (battAt == 0L) -1 else (System.currentTimeMillis() - battAt) / 1000

    /** Liga o perfil de chamadas uns segundos, para a coluna mandar a bateria, e volta a desligá-lo (o microfone volta ao tablet). */
    @JavascriptInterface fun checkBattery() {
        act.runOnUiThread {
            try {
                if (checking) return@runOnUiThread
                val d = a2dp?.connectedDevices?.firstOrNull() ?: return@runOnUiThread
                val h = hfp ?: return@runOnUiThread
                checking = true; val t0 = System.currentTimeMillis()
                val already = try { h.connectedDevices.any { it.address == d.address } } catch (e: Exception) { false }
                if (!already) h.javaClass.getMethod("connect", BluetoothDevice::class.java).invoke(h, d)
                web.postDelayed({
                    try { h.javaClass.getMethod("disconnect", BluetoothDevice::class.java).invoke(h, d) } catch (e: Exception) {}
                    checking = false
                    cb(JSONObject().put("battcheck", true).put("got", battAt >= t0).put("battery", batt).put("quiet", true))
                }, 12000)
            } catch (e: Exception) { checking = false; cb(JSONObject().put("battcheck", true).put("got", false).put("quiet", true)) }
        }
    }

    private fun cb(o: JSONObject) { web.post { web.evaluateJavascript("window.__bt&&window.__bt(" + o + ")", null) } }

    @JavascriptInterface fun available(): Boolean = ad != null

    /** Aparelhos já emparelhados nas definições do Android. */
    @JavascriptInterface fun list(): String {
        val a = JSONArray()
        try {
            val on = a2dp?.connectedDevices?.map { it.address }?.toSet() ?: emptySet()
            ad?.bondedDevices?.forEach { d ->
                val c = d.bluetoothClass?.majorDeviceClass
                a.put(JSONObject().put("name", d.name ?: d.address).put("addr", d.address)
                    .put("audio", c == 0x0400).put("on", d.address in on))
            }
        } catch (e: SecurityException) {}
        return a.toString()
    }

    @JavascriptInterface fun connected(): String =
        try { a2dp?.connectedDevices?.firstOrNull()?.let { it.name ?: it.address } ?: "" } catch (e: Exception) { "" }

    @JavascriptInterface fun connect(addr: String) {
        act.runOnUiThread {
            try {
                if (ad == null) { cb(JSONObject().put("ok", false).put("msg", "Este tablet não tem Bluetooth")); return@runOnUiThread }
                if (!ad.isEnabled) { ad.enable(); pending = addr; web.postDelayed({ if (a2dp != null) doConnect(addr) }, 3500); return@runOnUiThread }
                if (a2dp == null) { pending = addr; return@runOnUiThread }
                doConnect(addr)
            } catch (e: Exception) { cb(JSONObject().put("ok", false).put("msg", e.message ?: "erro")) }
        }
    }

    private fun doConnect(addr: String) {
        try {
            val d: BluetoothDevice = ad!!.getRemoteDevice(addr)
            // A2DP.connect e Headset.disconnect são escondidos no SDK, mas existem no Android 7 a 9
            a2dp!!.javaClass.getMethod("connect", BluetoothDevice::class.java).invoke(a2dp, d)
            web.postDelayed({
                try { hfp?.let { it.javaClass.getMethod("disconnect", BluetoothDevice::class.java).invoke(it, d) } } catch (e: Exception) {}
                val ok = try { a2dp?.connectedDevices?.any { it.address == addr } == true } catch (e: Exception) { false }
                cb(JSONObject().put("ok", ok).put("name", d.name ?: addr)
                    .put("msg", if (ok) "Coluna ligada" else "A coluna não respondeu. Confirma que está ligada e perto do tablet."))
            }, 4000)
        } catch (e: Exception) { cb(JSONObject().put("ok", false).put("msg", "Não deu para ligar a coluna")) }
    }

    @JavascriptInterface fun disconnect() {
        act.runOnUiThread {
            try { a2dp?.connectedDevices?.forEach { d -> a2dp!!.javaClass.getMethod("disconnect", BluetoothDevice::class.java).invoke(a2dp, d) } } catch (e: Exception) {}
            cb(JSONObject().put("ok", true).put("off", true).put("msg", "Coluna desligada"))
        }
    }
}
