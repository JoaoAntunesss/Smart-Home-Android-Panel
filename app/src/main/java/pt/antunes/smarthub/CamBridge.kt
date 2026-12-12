package pt.antunes.smarthub

import android.app.Activity
import android.graphics.Outline
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.datasource.DefaultHttpDataSource
import org.json.JSONObject

/*
 * Câmaras em tempo real: leitor nativo (ExoPlayer) por cima da página.
 * A página diz onde está cada quadrado de vídeo (em píxeis CSS) e o leitor é posto exatamente aí.
 * RTSP dá cerca de 1 segundo de atraso; HLS fica como reserva quando a câmara não dá RTSP.
 */
class CamBridge(private val act: Activity, private val web: WebView, private val layer: FrameLayout) {
    private class Cam(val box: FrameLayout, val tv: TextureView, val player: ExoPlayer) { var url = ""; var radius = 0f; var muted = true }
    private val cams = HashMap<String, Cam>()
    private var paused = false

    private fun ui(f: () -> Unit) = act.runOnUiThread { try { f() } catch (e: Exception) {} }
    private fun js(key: String, ev: String, msg: String = "") {
        val o = JSONObject().put("key", key).put("ev", ev).put("msg", msg)
        web.post { web.evaluateJavascript("window.__cam&&window.__cam(" + o + ")", null) }
    }

    private fun create(key: String): Cam {
        val box = FrameLayout(act)
        val tv = TextureView(act)
        box.addView(tv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        box.setBackgroundColor(0xFF0C0D10.toInt())
        box.visibility = View.INVISIBLE
        val lc = DefaultLoadControl.Builder().setBufferDurationsMs(700, 4000, 300, 600).build()
        val p = ExoPlayer.Builder(act).setLoadControl(lc).build()
        p.setVideoTextureView(tv)
        p.volume = 0f
        val c = Cam(box, tv, p)
        box.clipToOutline = true
        box.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, c.radius) }
        }
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(s: Int) {
                if (s == Player.STATE_READY) js(key, "playing")
                if (s == Player.STATE_ENDED) js(key, "ended")
            }
            override fun onPlayerError(e: PlaybackException) { js(key, "error", e.errorCodeName) }
        })
        layer.addView(box, FrameLayout.LayoutParams(1, 1))
        cams[key] = c
        return c
    }

    @JavascriptInterface fun available(): Boolean = true

    @JavascriptInterface fun play(key: String, url: String) = ui {
        val c = cams[key] ?: create(key)
        c.url = url
        val item = MediaItem.Builder().setUri(url)
            .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(1500).build()).build()
        val src = if (url.startsWith("rtsp", true))
            RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(8000).createMediaSource(item)
        else HlsMediaSource.Factory(DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)).createMediaSource(item)
        c.player.setMediaSource(src)
        c.player.prepare()
        c.player.playWhenReady = !paused
    }

    /** Posição em píxeis CSS (relativos à página) e se está visível. */
    @JavascriptInterface fun place(key: String, x: Float, y: Float, w: Float, h: Float, radius: Float, visible: Boolean) = ui {
        val c = cams[key] ?: return@ui
        val d = act.resources.displayMetrics.density
        val lp = c.box.layoutParams as FrameLayout.LayoutParams
        val nw = Math.max(1, (w * d).toInt()); val nh = Math.max(1, (h * d).toInt())
        if (lp.width != nw || lp.height != nh) { lp.width = nw; lp.height = nh; c.box.layoutParams = lp }
        c.box.translationX = x * d; c.box.translationY = y * d
        if (c.radius != radius * d) { c.radius = radius * d; c.box.invalidateOutline() }
        c.box.visibility = if (visible && !paused) View.VISIBLE else View.INVISIBLE
    }

    @JavascriptInterface fun mute(key: String, m: Boolean) = ui { val c = cams[key] ?: return@ui; c.muted = m; c.player.volume = if (m) 0f else 1f }

    @JavascriptInterface fun stop(key: String) = ui {
        val c = cams.remove(key) ?: return@ui
        c.player.release(); layer.removeView(c.box)
    }

    fun pauseAll() { paused = true; for (c in cams.values) { c.player.playWhenReady = false; c.box.visibility = View.INVISIBLE } }
    fun resumeAll() {
        paused = false
        for ((k, c) in cams) {
            // ao voltar à app, volta a ligar ao vivo (o endereço pode ter expirado: a página pede outro se der erro)
            c.player.seekToDefaultPosition(); c.player.prepare(); c.player.playWhenReady = true
            js(k, "resume")
        }
    }
    fun releaseAll() { for (c in cams.values) c.player.release(); cams.clear() }
}
