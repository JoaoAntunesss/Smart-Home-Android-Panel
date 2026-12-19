package pt.antunes.smarthub

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Voz do assistente: ouvir (reconhecimento da Google, pt-PT) e responder em voz alta. */
class VoiceBridge(private val act: Activity, private val web: WebView) : TextToSpeech.OnInitListener {
    private var sr: SpeechRecognizer? = null
    private val tts: TextToSpeech = TextToSpeech(act, this)
    private var ttsOk = false

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        val r = tts.setLanguage(Locale("pt", "PT"))
        ttsOk = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
        if (!ttsOk) {
            val r2 = tts.setLanguage(Locale("pt", "BR"))
            ttsOk = r2 != TextToSpeech.LANG_MISSING_DATA && r2 != TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    private var lastRms = 0L
    private fun js(o: JSONObject) {
        web.post { web.evaluateJavascript("window.__voice&&window.__voice(" + o.toString() + ")", null) }
    }
    private fun js(type: String, text: String = "") { js(JSONObject().put("type", type).put("text", text)) }

    @JavascriptInterface fun available(): Boolean = SpeechRecognizer.isRecognitionAvailable(act)

    @JavascriptInterface fun listen() {
        act.runOnUiThread {
            if (Build.VERSION.SDK_INT >= 23 &&
                act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                act.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
                js("perm")
            } else start()
        }
    }

    fun onPermission(granted: Boolean) { if (granted) js("permok") }

    private fun start() {
        try {
            tts.stop()
            sr?.destroy()
            val r = SpeechRecognizer.createSpeechRecognizer(act)
            sr = r
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { js("ready") }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) { val t = System.currentTimeMillis(); if (t - lastRms > 110) { lastRms = t; js("rms", String.format(java.util.Locale.US, "%.1f", rmsdB)) } }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { js("end") }
                override fun onError(error: Int) { js("error", error.toString()) }
                override fun onResults(results: Bundle?) {
                    val l = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
                    val a = JSONArray(); for (x in l) a.put(x)
                    js(JSONObject().put("type", "final").put("text", l.firstOrNull() ?: "").put("alts", a))
                }
                override fun onPartialResults(partial: Bundle?) {
                    val l = partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    if (!l.isNullOrEmpty() && l[0].isNotBlank()) js("partial", l[0])
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-PT")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, act.packageName)
            }
            r.startListening(i)
        } catch (e: Exception) { js("error", "x") }
    }

    @JavascriptInterface fun stop() { act.runOnUiThread { try { sr?.stopListening() } catch (e: Exception) {} } }

    @JavascriptInterface fun speak(text: String) {
        if (ttsOk) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "hub")
    }

    @JavascriptInterface fun canSpeak(): Boolean = ttsOk

    /** Cala a voz já (botão ✕, tocar no microfone outra vez). */
    @JavascriptInterface fun shutUp() { try { tts.stop() } catch (e: Exception) {} }

    /** tom e velocidade da voz (definições: grave e calma, normal, mais rápida) */
    @JavascriptInterface fun setStyle(pitch: Float, rate: Float) { try { tts.setPitch(pitch.coerceIn(0.5f, 2f)); tts.setSpeechRate(rate.coerceIn(0.5f, 2f)) } catch (e: Exception) {} }

    fun destroy() { try { sr?.destroy(); tts.shutdown() } catch (e: Exception) {} }

    companion object { const val REQ_MIC = 77 }
}
