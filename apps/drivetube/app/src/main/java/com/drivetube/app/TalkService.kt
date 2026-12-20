package com.drivetube.app

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.Locale

/** The conversation everyone shows: the Talk screen, the notification and the music player. */
object Talk {
    class Line(val you: Boolean, var text: String)

    val lines = mutableListOf<Line>()
    var status = ""
        private set
    var active = false
        private set
    /** Why the last conversation ended, when it wasn't a normal goodbye. */
    var endedReason: String? = null
        private set
    private var startedAt = 0L
    /** The music was playing when the conversation started, so it carries on afterwards. */
    @Volatile var musicWasPlaying = false
    /** The music was playing before the steering "listen" paused it and handed over to a chat. */
    @Volatile var musicHeldForTalk = false

    /** Set by the music service: pause for the conversation (true) or carry on after it (false). */
    var musicHook: ((Boolean) -> Unit)? = null

    private val listeners = mutableSetOf<() -> Unit>()

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.toList().forEach { it() }

    /**
     * The first seconds of a conversation keep music paused: Google sends "play" a moment after a
     * car voice request, and that shouldn't start the songs over Gemini's voice.
     */
    fun holdsMusic(): Boolean = active && SystemClock.elapsedRealtime() - startedAt < 10_000

    internal fun began() {
        lines.clear()
        replyOpen = false
        endedReason = null
        active = true
        startedAt = SystemClock.elapsedRealtime()
        status = "Connecting to Gemini…"
        changed()
    }

    internal fun setStatus(s: String) { status = s; changed() }

    private var replyOpen = false

    internal fun you(text: String) {
        lines += Line(true, text)
        replyOpen = false
        changed()
    }

    /** Gemini's words arrive a few at a time; "\n" means the reply is finished. */
    internal fun gemini(text: String) {
        val last = lines.lastOrNull()
        when {
            text == "\n" -> replyOpen = false
            replyOpen && last != null && !last.you -> last.text += text
            else -> { lines += Line(false, text.trimStart()); replyOpen = true }
        }
        changed()
    }

    internal fun ended(reason: String?) {
        active = false
        endedReason = reason
        status = reason ?: "Ended. Tap Talk to start again."
        lines.removeAll { it.text.isBlank() }
        changed()
    }
}

/**
 * Keeps a Gemini conversation going with the screen off: the phone's microphone listens and
 * Gemini's voice plays as media, so it comes out of the car speakers.
 */
class TalkService : Service() {

    companion object {
        const val CHANNEL_ID = "talk"
        private const val NOTIFICATION_ID = 7
        private const val ACTION_START = "com.drivetube.app.TALK_START"
        private const val ACTION_STOP = "com.drivetube.app.TALK_STOP"
        private const val ACTION_INTERRUPT = "com.drivetube.app.TALK_INTERRUPT"
        private const val EXTRA_QUESTION = "question"

        /** Call only while the Talk screen is showing: Android starts the microphone only for visible apps. */
        fun start(ctx: Context, question: String?) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, TalkService::class.java)
                .setAction(ACTION_START).putExtra(EXTRA_QUESTION, question))
        }

        fun stop(ctx: Context) {
            if (Talk.active) ctx.startService(Intent(ctx, TalkService::class.java).setAction(ACTION_STOP))
        }

        fun interrupt(ctx: Context) {
            if (Talk.active) ctx.startService(Intent(ctx, TalkService::class.java).setAction(ACTION_INTERRUPT))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var live: GeminiLive? = null
    private var focus: AudioFocusRequest? = null
    private var tts: TextToSpeech? = null
    private var destroyed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                live?.stop(null) ?: finish()
                return START_NOT_STICKY
            }
            ACTION_INTERRUPT -> {
                live?.interrupt()
                return START_NOT_STICKY
            }
        }
        // Start: become a foreground service first (Android requires it within seconds).
        val type = if (Build.VERSION.SDK_INT >= 30) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else 0
        val ok = runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification("Connecting to Gemini…"), type)
        }.isSuccess
        if (!ok) {
            VoiceLog.add("Talk: Android refused the microphone service")
            Talk.ended("Couldn't start the microphone. Open Talk on the phone and try again.")
            stopSelf()
            return START_NOT_STICKY
        }
        if (live != null) return START_NOT_STICKY
        Talk.began()
        VoiceLog.add("Talk started, connecting to Gemini")
        holdAudio()
        live = GeminiLive(this, object : GeminiLive.Events {
            override fun onStatus(text: String) {
                Talk.setStatus(text)
                notify(text)
            }

            override fun onYou(text: String) = Talk.you(text)

            override fun onGemini(text: String) = Talk.gemini(text)

            override fun onEnded(reason: String?) {
                if (destroyed) return
                VoiceLog.add("Talk ended" + (reason?.let { ": $it" } ?: " (goodbye)"))
                live = null
                Talk.ended(reason)
                if (reason != null) say(reason) { finish() } else finish()
            }
        }).also { it.start(intent?.getStringExtra(EXTRA_QUESTION)) }
        return START_NOT_STICKY
    }

    /** Pauses the music and other apps' sound while you talk. */
    private fun holdAudio() {
        Talk.musicWasPlaying = Talk.musicHeldForTalk
        Talk.musicHeldForTalk = false
        Talk.musicHook?.invoke(true)
        PlayerBridge.pause()
        val am = getSystemService(AudioManager::class.java) ?: return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            .setOnAudioFocusChangeListener { } // keep talking whatever else happens
            .build()
        am.requestAudioFocus(req)
        focus = req
    }

    private fun releaseAudio() {
        focus?.let { getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(it) }
        focus = null
        Talk.musicHook?.invoke(false)
    }

    /** Errors are said out loud too: the driver can't read the screen. */
    private fun say(text: String, then: () -> Unit) {
        var finished = false
        val done = { main.post { if (!finished) { finished = true; then() } }; Unit }
        main.postDelayed({ done() }, 12_000)
        tts = TextToSpeech(applicationContext) { status ->
            val t = tts
            if (status != TextToSpeech.SUCCESS || t == null) { done(); return@TextToSpeech }
            if (t.setLanguage(Locale("en", "IN")) < 0) t.setLanguage(Locale.ENGLISH)
            t.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { done() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { done() }
            })
            if (t.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "talk-end") != TextToSpeech.SUCCESS) done()
        }
    }

    private fun finish() {
        releaseAudio()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, TalkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, TalkService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sparkle)
            .setContentTitle("Talking with Gemini")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .addAction(0, "End", stop)
            .build()
    }

    private fun notify(text: String) {
        if (live == null) return
        runCatching { getSystemService(android.app.NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(text)) }
    }

    override fun onDestroy() {
        destroyed = true
        live?.stop(null)
        live = null
        tts?.shutdown()
        tts = null
        if (focus != null) releaseAudio()
        if (Talk.active) Talk.ended(null)
        super.onDestroy()
    }
}
