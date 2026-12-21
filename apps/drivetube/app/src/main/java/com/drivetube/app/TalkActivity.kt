package com.drivetube.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * Talk mode: a spoken conversation with Gemini. The phone listens; the answers come out of the car.
 * Opens over the lock screen, so it also works when started from the car with the phone in a pocket.
 */
class TalkActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_QUESTION = "question"
        const val EXTRA_FROM_CAR = "from_car"
        private const val REQ_MIC = 41
        private const val KEY_PAGE = "https://aistudio.google.com/apikey"

        /** When the Talk screen last came up (elapsedRealtime), to check that a car request opened it. */
        @Volatile var shownAt = 0L
            private set

        fun open(ctx: Context, question: String? = null, fromCar: Boolean = false) {
            val i = Intent(ctx, TalkActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_QUESTION, question)
                .putExtra(EXTRA_FROM_CAR, fromCar)
            if (fromCar) OverlayLaunch.start(ctx, i) else ctx.startActivity(i)
        }

        /** Why Talk can't start from the car right now (said out loud there), or null when it can. */
        fun carProblem(ctx: Context): String? = when {
            Prefs.geminiKey.isEmpty() -> "To talk with Gemini, first add your Gemini key on the phone: DriveTube, Settings, Talk with Gemini."
            !readyHandsFree(ctx) -> "To talk with Gemini, open Talk on the phone once and allow the microphone."
            !android.provider.Settings.canDrawOverlays(ctx) -> "To start Gemini from the car, allow DriveTube to appear on top, in DriveTube Settings, Car autoplay."
            !Net.isOnline(ctx) -> "There's no signal for Gemini right now."
            else -> null
        }

        /** ^ v ^ on the steering wheel: start a chat, or end the one that's on. */
        fun fromSteering(ctx: Context) {
            val app = ctx.applicationContext
            if (Prefs.geminiOpens == "app" && !Talk.active) {
                GeminiApp.openVoice(app)
                return
            }
            if (Talk.active) {
                VoiceLog.add("^ v ^: ending the Gemini chat")
                TalkService.stop(app)
                return
            }
            val problem = carProblem(app)
            if (problem != null) {
                VoiceLog.add("Talk not started: $problem")
                Speech.say(app, problem)
                return
            }
            val asked = android.os.SystemClock.elapsedRealtime()
            open(app, null, fromCar = true)
            Handler(Looper.getMainLooper()).postDelayed({
                if (shownAt < asked) {
                    VoiceLog.add("Talk screen didn't open on the phone (Android blocked it)")
                    Speech.say(app, "I couldn't open Gemini on the phone. Unlock the phone once, then try again.")
                }
            }, 4_000)
        }

        /** Ready to talk from the car without touching the phone: a key and the microphone allowed. */
        fun readyHandsFree(ctx: Context): Boolean =
            Prefs.geminiKey.isNotEmpty() &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        /** Asks for the Gemini API key, with how to get a free one. */
        fun askKey(activity: Activity, then: (() -> Unit)? = null) {
            val input = EditText(activity).apply {
                hint = "Paste the key here (starts with AIza)"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                setSingleLine()
                setText(Prefs.geminiKey)
            }
            val box = FrameLayout(activity).apply {
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, 0, pad, 0)
                addView(input)
            }
            AlertDialog.Builder(activity)
                .setTitle("Gemini API key")
                .setMessage("Talk mode uses Google's Gemini API, which is free within a daily limit.\n\n" +
                    "1. Tap \"Get a free key\" and sign in with your Google account.\n" +
                    "2. Tap \"Create API key\" and copy it.\n" +
                    "3. Come back here and paste it.\n\n" +
                    "Your Gemini app subscription isn't used for this. The key stays on this phone only.")
                .setView(box)
                .setPositiveButton("Save") { _, _ ->
                    Prefs.geminiKey = input.text.toString().trim()
                    Prefs.geminiModel = ""
                    if (Prefs.geminiKey.isEmpty()) return@setPositiveButton
                    Toast.makeText(activity, "Key saved", Toast.LENGTH_SHORT).show()
                    then?.invoke()
                }
                .setNeutralButton("Get a free key") { _, _ ->
                    runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(KEY_PAGE))) }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var text: TextView
    private lateinit var scroll: ScrollView
    private lateinit var button: Button
    private var fromCar = false
    private var pendingQuestion: String? = null
    private val render: () -> Unit = { main.post { show() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_talk)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        status = findViewById(R.id.talk_status)
        text = findViewById(R.id.talk_text)
        scroll = findViewById(R.id.talk_scroll)
        button = findViewById(R.id.talk_button)
        findViewById<ImageButton>(R.id.talk_close).setOnClickListener { finish() }
        scroll.setOnClickListener { TalkService.interrupt(this) }
        text.setOnClickListener { TalkService.interrupt(this) }
        button.setOnClickListener {
            if (Talk.active) TalkService.stop(this) else begin(null)
        }
        Talk.listen(render)
        handle(intent)
        show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        shownAt = android.os.SystemClock.elapsedRealtime()
        fromCar = intent?.getBooleanExtra(EXTRA_FROM_CAR, false) ?: false
        if (fromCar) VoiceLog.add("Talk screen opened on the phone")
        val q = intent?.getStringExtra(EXTRA_QUESTION)
        intent?.removeExtra(EXTRA_QUESTION)
        if (!Talk.active) begin(q)
    }

    private fun begin(question: String?) {
        if (Prefs.geminiKey.isEmpty()) {
            askKey(this) { begin(question) }
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingQuestion = question
            val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), REQ_MIC)
            return
        }
        if (!Net.isOnline(this)) {
            Toast.makeText(this, "Talk needs an internet connection", Toast.LENGTH_LONG).show()
            return
        }
        TalkService.start(this, question)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_MIC) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            begin(pendingQuestion)
        } else {
            Toast.makeText(this, "Talk needs the microphone to hear you", Toast.LENGTH_LONG).show()
        }
        pendingQuestion = null
    }

    private fun show() {
        status.text = Talk.status.ifEmpty { "Tap Talk to start" }
        button.text = if (Talk.active) "End" else "Talk"
        val out = SpannableStringBuilder()
        val grey = getColor(R.color.text_secondary)
        for (line in Talk.lines) {
            if (line.text.isBlank()) continue
            val start = out.length
            out.append(if (line.you) "You: " else "Gemini: ")
            out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val textStart = out.length
            out.append(line.text.trim())
            if (line.you) out.setSpan(ForegroundColorSpan(grey), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            else out.setSpan(ForegroundColorSpan(getColor(R.color.text_primary)), textStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.append("\n\n")
        }
        text.text = out
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        // Keep the screen on only while talking.
        if (Talk.active) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Started from the car and finished normally: get out of the way.
        if (!Talk.active && fromCar && Talk.endedReason == null && Talk.lines.isNotEmpty()) {
            main.postDelayed({ if (!Talk.active && !isFinishing) finish() }, 4_000)
        }
    }

    override fun onDestroy() {
        Talk.unlisten(render)
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
