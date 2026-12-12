package com.drivetube.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.concurrent.Executors

/**
 * Talk with the learning buddy, hands-free: it answers out loud (through the car over Bluetooth or
 * Android Auto), then listens on the phone's microphone for your reply. Say "bye" or "podhum" to finish.
 * Music pauses while you talk and comes back afterwards.
 *
 * Opened from the app, or by voice from the steering wheel ("Hey Google, open buddy on DriveTube"),
 * in which case it comes up even over the lock screen and starts by saying hello.
 */
class BuddyActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_QUESTION = "question"
        const val EXTRA_HANDS_FREE = "hands_free"

        fun open(ctx: Context, question: String? = null, handsFree: Boolean = false) {
            ctx.startActivity(
                Intent(ctx, BuddyActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_HANDS_FREE, handsFree)
                    .apply { question?.let { putExtra(EXTRA_QUESTION, it) } }
            )
        }
    }

    private val bg = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var transcript: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var talk: MaterialButton
    private lateinit var handsFree: MaterialSwitch
    private var recognizer: SpeechRecognizer? = null
    private var busy = false
    private var listening = false
    private var misses = 0
    private var finished = false
    private var fromCar = false
    private var focus: AudioFocusRequest? = null

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else setStatus("Microphone permission is needed to talk. You can still tap a topic.")
    }

    /** Asked the first time the buddy is opened on the phone, so it never has to ask while driving. */
    private val micUpFront = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) setStatus("Allow the microphone so the buddy can hear you, also in the car.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Come up over the lock screen when started from the car.
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        setContentView(R.layout.activity_buddy)
        supportActionBar?.title = "Learning buddy"
        status = findViewById(R.id.buddy_status)
        transcript = findViewById(R.id.buddy_transcript)
        scroll = findViewById(R.id.buddy_scroll)
        talk = findViewById(R.id.buddy_talk)
        handsFree = findViewById(R.id.buddy_handsfree)

        val chips = findViewById<ChipGroup>(R.id.buddy_topics)
        (Buddy.TOPICS + "Surprise me").forEach { topic ->
            chips.addView(Chip(this).apply {
                text = topic
                setOnClickListener { ask(Buddy.topicPrompt(topic), shown = topic) }
            })
        }
        talk.setOnClickListener {
            when {
                listening -> stopListening()
                BuddyVoice.speaking -> { BuddyVoice.stop(); listen() }
                else -> listen()
            }
        }
        findViewById<MaterialButton>(R.id.buddy_stop).setOnClickListener { finishTalk(sayBye = false) }
        findViewById<MaterialButton>(R.id.buddy_new).setOnClickListener {
            BuddyVoice.stop()
            Buddy.newTopic()
            transcript.removeAllViews()
            setStatus("New topic. Pick one or tap Talk.")
        }

        if (!Buddy.hasKey()) {
            showKeyHelp()
            if (intent?.getBooleanExtra(EXTRA_HANDS_FREE, false) == true) {
                speakThen("To talk with your buddy, first add your Anthropic key in DriveTube settings.") {}
            }
        } else if (!handleIntent(intent)) {
            setStatus("Pick a topic or tap Talk and ask anything. Say \"bye\" when you're done.")
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                micUpFront.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?): Boolean {
        if (i == null) return false
        val q = i.getStringExtra(EXTRA_QUESTION)?.takeIf { it.isNotBlank() }
        val hands = i.getBooleanExtra(EXTRA_HANDS_FREE, false)
        i.removeExtra(EXTRA_QUESTION)
        i.removeExtra(EXTRA_HANDS_FREE)
        if (hands) {
            fromCar = true
            handsFree.isChecked = true
        }
        return when {
            q != null -> { ask(q); true }
            hands -> { greet(); true }
            else -> false
        }
    }

    override fun onDestroy() {
        recognizer?.destroy()
        recognizer = null
        if (!finished) {
            BuddyVoice.stop()
            releaseFocus()
        }
        super.onDestroy()
    }

    private fun setStatus(s: String) { status.text = s }

    private fun addLine(who: String, text: String) {
        transcript.addView(TextView(this).apply {
            this.text = if (who.isEmpty()) text else "$who: $text"
            textSize = if (who == "Buddy") 17f else 16f
            setTextColor(ContextCompat.getColor(context, if (who == "Buddy") R.color.text_primary else R.color.text_secondary))
            setPadding(0, 12, 0, 12)
            setTextIsSelectable(true)
        })
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    // ---- Sharing the speakers with music ----

    /** Music (ours or another app's) pauses while we talk, and resumes by itself afterwards. */
    private fun takeFocus() {
        if (focus != null) return
        val am = getSystemService(AudioManager::class.java) ?: return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener { }
            .build()
        if (am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = req
        else MusicPlayer.pause()
    }

    private fun releaseFocus() {
        val req = focus ?: return
        focus = null
        getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(req)
    }

    private fun speakThen(text: String, then: (Boolean) -> Unit) {
        takeFocus()
        BuddyVoice.speak(this, text) { ok -> if (!isDestroyed) then(ok) }
    }

    private fun greet() {
        finished = false
        bg.execute {
            BuddyVoice.warmUp(applicationContext) // so the greeting is in the right language
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val hello = Buddy.greeting()
                addLine("Buddy", hello)
                setStatus("Speaking…")
                speakThen(hello) { if (!finished) listen() }
            }
        }
    }

    // ---- Asking ----

    private fun ask(question: String, shown: String = question) {
        if (busy) return
        if (!Buddy.hasKey()) { showKeyHelp(); return }
        stopListening()
        BuddyVoice.stop()
        takeFocus()
        if (Buddy.isBye(question)) {
            addLine("You", shown)
            finishTalk(sayBye = true)
            return
        }
        busy = true
        finished = false
        addLine("You", shown)
        setStatus("Thinking…")
        talk.isEnabled = false
        bg.execute {
            val a = Buddy.ask(applicationContext, question)
            runOnUiThread {
                busy = false
                talk.isEnabled = true
                if (isDestroyed) return@runOnUiThread
                addLine("Buddy", a.text)
                if (BuddyVoice.tamilVoice == false && Prefs.buddyLanguage != "English") {
                    setStatus("No Tamil voice on this phone: Settings › Text-to-speech › Install voice data › Tamil")
                } else {
                    setStatus("Speaking… (tap Talk to interrupt)")
                }
                speakThen(a.text) { completed ->
                    if (finished) return@speakThen
                    if (completed && a.ok && handsFree.isChecked) listen()
                    else setStatus("Tap Talk to reply, or pick a topic.")
                }
            }
        }
    }

    private fun finishTalk(sayBye: Boolean) {
        finished = true
        stopListening()
        BuddyVoice.stop()
        val done = {
            releaseFocus()
            if (fromCar) finish() // back to whatever was on the phone
        }
        if (sayBye) {
            val line = Buddy.goodbye()
            addLine("Buddy", line)
            takeFocus()
            BuddyVoice.speak(this, line) { done() }
        } else {
            done()
        }
        setStatus("Paused. Tap Talk or a topic to carry on.")
    }

    // ---- Listening ----

    private fun listen() {
        if (busy) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setStatus("Speech recognition isn't available on this phone (install or update the Google app).")
            return
        }
        takeFocus()
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also { recognizer = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { setStatus("Listening…") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { setStatus("…") }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onError(error: Int) {
                listening = false
                talk.text = "Talk"
                if (finished) return
                val noSpeech = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                // In the car, keep waiting a little longer for an answer before giving up.
                if (noSpeech && handsFree.isChecked && misses++ < (if (fromCar) 3 else 1)) {
                    listen()
                    return
                }
                misses = 0
                if (fromCar) {
                    finishTalk(sayBye = true)
                } else {
                    releaseFocus()
                    setStatus(if (noSpeech) "Didn't catch that. Tap Talk when you're ready." else "Couldn't listen (error $error). Tap Talk to try again.")
                }
            }

            override fun onResults(results: Bundle?) {
                listening = false
                misses = 0
                talk.text = "Talk"
                val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (heard.isBlank()) setStatus("Didn't catch that. Tap Talk to try again.") else ask(heard)
            }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
        when (Prefs.buddyLanguage) {
            "English" -> i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            "Tamil" -> i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ta-IN")
            else -> {
                // Tamil and English mixed: Tamil first, and let newer phones switch between the two mid-chat.
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ta-IN")
                i.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                i.putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, arrayListOf("ta-IN", "en-IN"))
            }
        }
        listening = true
        talk.text = "Listening… (tap to stop)"
        r.startListening(i)
    }

    private fun stopListening() {
        if (listening) {
            recognizer?.cancel()
            listening = false
            talk.text = "Talk"
        }
    }

    private fun showKeyHelp() {
        AlertDialog.Builder(this)
            .setTitle("Set up the learning buddy")
            .setMessage(
                "The buddy uses Claude, Anthropic's AI, through your own Anthropic account. You pay as you go: " +
                    "with the default model each question costs roughly one to three rupees.\n\n" +
                    "1. On a computer or phone browser, open console.anthropic.com and sign up.\n" +
                    "2. Add some credit under Billing.\n" +
                    "3. Open API keys, create a key and copy it.\n" +
                    "4. In DriveTube: Settings › Learning buddy › Anthropic API key, and paste it."
            )
            .setPositiveButton("Open settings") { _, _ -> startActivity(Intent(this, SettingsActivity::class.java)) }
            .setNegativeButton("Later", null)
            .show()
    }
}
