package pt.antunes.smarthub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Abre o Smart Hub quando o tablet liga (se estiver ativado nas definições). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!c.getSharedPreferences("hub", Context.MODE_PRIVATE).getBoolean("boot", false)) return
        try { c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) {}
    }
}
