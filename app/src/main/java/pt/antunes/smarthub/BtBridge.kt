package pt.antunes.smarthub

import android.app.Activity
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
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
