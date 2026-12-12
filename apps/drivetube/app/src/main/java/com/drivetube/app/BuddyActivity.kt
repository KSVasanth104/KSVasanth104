package com.drivetube.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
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
 * Talk with the learning buddy, hands-free: it answers out loud, then listens for your reply.
 * Say "stop" or "bye" to finish. Music pauses while you talk and comes back afterwards.
 */
class BuddyActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_QUESTION = "question"

        fun open(ctx: Context, question: String? = null) {
            ctx.startActivity(
                Intent(ctx, BuddyActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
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
    private var musicWasPlaying = false
    private var finished = false

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else setStatus("Microphone permission is needed to talk. You can still tap a topic.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        } else if (!handleIntent(intent) && !Buddy.hasConversation) {
            setStatus("Pick a topic or tap Talk and ask anything. Say \"bye\" when you're done.")
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?): Boolean {
        val q = i?.getStringExtra(EXTRA_QUESTION)?.takeIf { it.isNotBlank() } ?: return false
        i.removeExtra(EXTRA_QUESTION)
        ask(q)
        return true
    }

    override fun onDestroy() {
        recognizer?.destroy()
        recognizer = null
        if (!finished) BuddyVoice.stop()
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

    private fun pauseMusic() {
        val c = MusicPlayer.controller
        if (c?.isPlaying == true) {
            musicWasPlaying = true
            MusicPlayer.pause()
        }
    }

    // ---- Asking ----

    private fun ask(question: String, shown: String = question) {
        if (busy) return
        if (!Buddy.hasKey()) { showKeyHelp(); return }
        stopListening()
        BuddyVoice.stop()
        pauseMusic()
        val q = VoiceCommands.normalize(question)
        if (Regex("^(stop|bye|bye bye|goodbye|good bye|that's all|thats all|thank you bye|thanks bye|ok bye|okay bye|exit|quit)$").matches(q)) {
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
                if (!BuddyVoice.languageOk && Prefs.buddyLanguage == "Tamil") {
                    Toast.makeText(this, "No Tamil voice on this phone: install it in Settings › Text-to-speech", Toast.LENGTH_LONG).show()
                }
                setStatus("Speaking… (tap Talk to interrupt)")
                BuddyVoice.speak(this, a.text) { completed ->
                    if (isDestroyed || finished) return@speak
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
        val resume = {
            if (musicWasPlaying) {
                musicWasPlaying = false
                MusicPlayer.controller?.play()
            }
        }
        if (sayBye) {
            addLine("Buddy", "Bye! Drive safe.")
            BuddyVoice.speak(this, "Bye! Drive safe.") { resume() }
        } else {
            resume()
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
        pauseMusic()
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
                val noSpeech = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                if (noSpeech && handsFree.isChecked && !finished && misses++ < 1) {
                    listen()
                } else {
                    misses = 0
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
        val lang = if (Prefs.buddyLanguage == "Tamil") "ta-IN" else "en-IN"
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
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
