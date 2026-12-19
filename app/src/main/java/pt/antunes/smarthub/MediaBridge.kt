package pt.antunes.smarthub

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Base64
import android.webkit.JavascriptInterface
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Só existe para o Android deixar o Smart Hub ver o que está a tocar noutras apps (OuterTune, AWplayer…). */
class MediaListener : NotificationListenerService()

/** Cartão "A tocar" do início: mostra e controla a música de qualquer app do tablet. */
class MediaBridge(private val act: Activity) {
    private val comp = ComponentName(act, MediaListener::class.java)
    private var lastArtKey = ""; private var lastArt = ""

    @JavascriptInterface fun hasAccess(): Boolean {
        val s = Settings.Secure.getString(act.contentResolver, "enabled_notification_listeners") ?: return false
        return s.contains(act.packageName)
    }
    @JavascriptInterface fun askAccess() {
        act.runOnUiThread { try { act.startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")) } catch (e: Exception) {} }
    }

    private fun ctrl(): MediaController? {
        if (!hasAccess()) return null
        return try {
            val m = act.getSystemService(MediaSessionManager::class.java)
            val l = m.getActiveSessions(comp).filter { it.packageName != act.packageName }
            l.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: l.firstOrNull()
        } catch (e: Exception) { null }
    }

    @JavascriptInterface fun now(): String {
        val c = ctrl() ?: return "{}"
        return try {
            val md = c.metadata; val ps = c.playbackState
            val o = JSONObject().put("pkg", c.packageName)
                .put("t", md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "")
                .put("a", md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "")
                .put("d", md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
                .put("p", ps?.position ?: 0L)
                .put("play", ps?.state == PlaybackState.STATE_PLAYING)
            val key = c.packageName + o.optString("t")
            if (key != lastArtKey) {
                lastArtKey = key; lastArt = ""
                val b: Bitmap? = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                if (b != null) {
                    val s = Bitmap.createScaledBitmap(b, 200, (200f * b.height / b.width).toInt().coerceAtLeast(1), true)
                    val out = ByteArrayOutputStream(); s.compress(Bitmap.CompressFormat.JPEG, 80, out)
                    lastArt = "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                }
            }
            o.put("img", lastArt).toString()
        } catch (e: Exception) { "{}" }
    }

    @JavascriptInterface fun cmd(a: String) {
        val t = ctrl()?.transportControls ?: return
        try { when (a) { "play" -> t.play(); "pause" -> t.pause(); "next" -> t.skipToNext(); "prev" -> t.skipToPrevious() } } catch (e: Exception) {}
    }
}
