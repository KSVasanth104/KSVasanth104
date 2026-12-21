package com.drivetube.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/**
 * v ^ v on the steering wheel: the phone listens (its own microphone, no Google Assistant or
 * Android Auto needed) and plays what you ask for: "Tamil news", "gym playlist", "Anirudh songs",
 * "next song". A question or "let's talk" opens Talk with Gemini.
 *
 * It's a screen (over the lock screen) because Android lets an app use the microphone only while
 * it's showing.
 */
class ListenActivity : AppCompatActivity() {

    companion object {
        private const val REQ_MIC = 52
        private val work = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())

        /** When the screen last came up (elapsedRealtime), to check that a steering request opened it. */
        @Volatile var shownAt = 0L
            private set

        /** Why it can't listen from the steering wheel right now (said out loud), or null. */
        private fun problem(ctx: Context): String? = when {
            !SpeechRecognizer.isRecognitionAvailable(ctx) ->
                "Voice recognition isn't available on this phone. Install or update the Google app."
            !android.provider.Settings.canDrawOverlays(ctx) ->
                "To listen from the steering wheel, allow DriveTube to appear on top, in DriveTube Settings, Car autoplay."
            else -> null
        }

        /** v ^ v on the steering wheel. */
        fun fromSteering(ctx: Context) {
            val app = ctx.applicationContext
            problem(app)?.let {
                VoiceLog.add("Listen not started: $it")
                Speech.say(app, it)
                return
            }
            val asked = SystemClock.elapsedRealtime()
            OverlayLaunch.start(app, Intent(app, ListenActivity::class.java))
            main.postDelayed({
                if (shownAt < asked) {
                    VoiceLog.add("Listen screen didn't open on the phone (Android blocked it)")
                    Speech.say(app, "I couldn't open the microphone on the phone. Unlock the phone once, then try again.")
                }
            }, 4_000)
        }

        private val controls = Regex(
            "^(pause|stop|stop music|pause music|next|skip|next song|skip song|skip this|previous|back|previous song|go back|resume|continue|play again)$"
        )
    }

    private var recognizer: SpeechRecognizer? = null
    private var done = false
    private var browserWasPlaying = false
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shownAt = SystemClock.elapsedRealtime()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status = TextView(this).apply {
            textSize = 26f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(48, 48, 48, 48)
            text = "Listening…\n\nSay what to play:\n\"Tamil news\", \"gym playlist\",\n\"Anirudh songs\", \"next song\",\nor \"let's talk\" for Gemini"
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(16, 16, 20))
            addView(status, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            setOnClickListener { finish() }
        })
        // Quiet, so it hears you.
        Talk.musicHook?.invoke(true)
        browserWasPlaying = PlayerBridge.state.playing
        if (browserWasPlaying) PlayerBridge.pause()
        VoiceLog.add("Steering: listening on the phone")
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
        else ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_MIC) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) begin()
        else end("Drive Tube needs the microphone to hear you. Allow it on the phone, then try again.")
    }

    /** A short beep in the car, then listen. */
    private fun begin() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
            main.postDelayed({ tone.release() }, 400)
        }
        main.postDelayed({ if (!done && !isFinishing) listen() }, 400)
    }

    private fun listen() {
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { status.text = "…" }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onError(error: Int) {
                end(when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Sorry, I didn't catch that."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "There's no signal to understand you right now."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Drive Tube needs the microphone to hear you. Allow it on the phone, then try again."
                    else -> "Sorry, listening didn't work. Please try again."
                }, "error $error")
            }

            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (text.isEmpty()) end("Sorry, I didn't catch that.") else heard(text)
            }
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        )
    }

    private fun heard(text: String) {
        if (done) return
        done = true
        VoiceLog.add("Steering: heard \"$text\"")
        status.text = "\"$text\""
        val app = applicationContext
        val q = VoiceCommands.normalize(text)
        when {
            controls.matches(q) -> {
                if (Regex("^(pause|stop).*").matches(q)) {
                    Talk.musicWasPlaying = false // stay paused
                } else {
                    resumeOld()
                    VoiceCommands.handle(this, text)
                }
            }
            Gemini.isTalkStart(text) && Prefs.geminiOpens == "app" -> {
                // "Let's talk": Google's Gemini app, listening. Its own audio pauses the music.
                resumeOld()
                GeminiApp.openVoice(app)
            }
            Gemini.isQuestion(text) && Prefs.geminiKey.isEmpty() -> {
                // A question without Drive Tube's chat set up: the Gemini app (ask again there).
                resumeOld()
                Speech.say(app, "Opening Gemini. Please ask again.")
                main.postDelayed({ GeminiApp.openVoice(app) }, 1_500)
            }
            Gemini.isQuestion(text) -> {
                // Music stays paused for the chat and comes back after it.
                Talk.musicHeldForTalk = Talk.musicWasPlaying
                Talk.musicWasPlaying = false
                VoiceLog.add("→ Talk with Gemini")
                TalkActivity.open(app, if (Gemini.isTalkStart(text)) null else text, fromCar = true)
            }
            else -> {
                status.text = "Finding \"$text\"…"
                val browser = browserWasPlaying
                work.execute {
                    val r = runCatching { VoiceCommands.resolve(app, text) }
                        .onFailure { VoiceLog.add("→ search failed: ${it.javaClass.simpleName} ${it.message?.take(120)}") }
                        .getOrNull()
                    main.post {
                        if (r != null && r.tracks.isNotEmpty()) {
                            VoiceLog.add("→ playing ${r.label} (${r.tracks.size})")
                            Talk.musicWasPlaying = false
                            MusicPlayer.playTracks(app, r.tracks, 0)
                        } else {
                            VoiceLog.add("→ nothing found for \"$text\"")
                            Speech.say(app, "Sorry, I couldn't find $text.")
                            main.postDelayed({ resume(browser) }, 3_000)
                        }
                    }
                }
            }
        }
        main.postDelayed({ if (!isFinishing) finish() }, 1_200)
    }

    /** Couldn't hear or understand: say so, and the music carries on. */
    private fun end(message: String, detail: String? = null) {
        if (done) return
        done = true
        VoiceLog.add("Steering listen: $message" + (detail?.let { " ($it)" } ?: ""))
        Speech.say(applicationContext, message)
        val browser = browserWasPlaying
        main.postDelayed({ resume(browser) }, 2_500)
        finish()
    }

    private fun resumeOld() = resume(browserWasPlaying)

    private fun resume(browser: Boolean) {
        Talk.musicHook?.invoke(false)
        if (browser) PlayerBridge.play()
    }

    override fun onDestroy() {
        recognizer?.destroy()
        recognizer = null
        if (!done) {
            // Closed before hearing anything (tapped away).
            done = true
            resumeOld()
        }
        super.onDestroy()
    }
}
