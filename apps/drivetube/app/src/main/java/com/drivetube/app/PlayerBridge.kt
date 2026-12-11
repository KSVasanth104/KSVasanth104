package com.drivetube.app

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet

data class PlayerState(
    val playing: Boolean = false,
    val hasMedia: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val isAd: Boolean = false,
    val artwork: String? = null,
    val url: String = "",
)

/** Connects the web player (inside the WebView) with the notification, car controls and UI. */
object PlayerBridge {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(PlayerState) -> Unit>()

    @Volatile
    var webView: WebView? = null

    @Volatile
    var state = PlayerState()
        private set

    fun addListener(l: (PlayerState) -> Unit) { listeners.add(l) }
    fun removeListener(l: (PlayerState) -> Unit) { listeners.remove(l) }

    fun play() = command("play()")
    fun pause() = command("pause()")
    fun next() = command("next()")
    fun previous() = command("previous()")
    fun autoplay() = command("autoplay()")
    fun seekTo(seconds: Double) = command("seekTo(${seconds.coerceAtLeast(0.0)})")
    fun toggle() = if (state.playing) pause() else play()

    /** Forget the old page's state (called before loading a new page). */
    fun reset() = update(PlayerState())

    private fun command(call: String) {
        main.post {
            webView?.evaluateJavascript("(function(){try{if(window.__dt){window.__dt.$call;}}catch(e){}})();", null)
        }
    }

    fun update(s: PlayerState) {
        main.post {
            state = s
            listeners.forEach { it(s) }
        }
    }
}

/** Receives player updates from inject.js. Called on a WebView background thread. */
class JsInterface {
    /** Preferred YouTube video quality (data saving): auto | large | medium | small | tiny. */
    @JavascriptInterface
    fun videoQuality(): String = if (Net.isWeak()) "tiny" else Prefs.videoQuality

    @JavascriptInterface
    fun onState(json: String) {
        try {
            val o = JSONObject(json)
            fun num(key: String): Double = o.optDouble(key, 0.0).let { if (it.isNaN() || it.isInfinite()) 0.0 else it }
            fun str(key: String): String = if (o.isNull(key)) "" else o.optString(key, "")
            PlayerBridge.update(
                PlayerState(
                    playing = o.optBoolean("playing"),
                    hasMedia = o.optBoolean("hasMedia"),
                    title = str("title"),
                    artist = str("artist"),
                    position = num("position"),
                    duration = num("duration"),
                    isAd = o.optBoolean("isAd"),
                    artwork = str("artwork").takeIf { it.startsWith("http") },
                    url = str("url"),
                )
            )
        } catch (_: Exception) {
        }
    }
}

/** Remembers what was played (for "resume in the car" and the Recently played list). */
object StateRecorder {
    private var lastKey: String? = null
    private var lastSave = 0L
    private var wasPlaying = false

    fun onState(s: PlayerState) {
        val playingBefore = wasPlaying
        wasPlaying = s.playing
        if (!s.hasMedia || s.isAd || s.title.isBlank() || !MediaUrls.isMedia(s.url)) return
        val url = MediaUrls.canonical(s.url)
        if (s.playing) {
            if (Prefs.lastSource != "web") Prefs.lastSource = "web"
            val key = "$url|${s.title}"
            if (key != lastKey) {
                lastKey = key
                Prefs.lastUrl = url
                Prefs.lastTitle = s.title
                Prefs.lastPosition = s.position.toFloat()
                Prefs.addRecent(SavedItem(s.title, url))
            }
        }
        val now = SystemClock.elapsedRealtime()
        if (url == Prefs.lastUrl && (now - lastSave > 5000 || (playingBefore && !s.playing))) {
            lastSave = now
            Prefs.lastPosition = s.position.toFloat()
        }
    }
}
