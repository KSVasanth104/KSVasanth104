package com.drivetube.app

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * A spoken conversation with Gemini through Google's Live API: the phone's own microphone listens,
 * and Gemini's voice plays as media, so it comes out of the car speakers over Bluetooth or Android Auto.
 *
 * Half duplex on purpose: while Gemini speaks, the microphone isn't sent, so the phone can't hear
 * Gemini through the car speakers and interrupt itself. Tap to interrupt instead.
 */
class GeminiLive(private val ctx: Context, private val events: Events) {

    interface Events {
        fun onStatus(text: String)
        fun onYou(text: String)
        fun onGemini(text: String)
        fun onEnded(reason: String?)
    }

    companion object {
        private const val TAG = "GeminiLive"
        private const val HOST = "generativelanguage.googleapis.com"
        private const val IN_RATE = 16_000
        private const val OUT_RATE = 24_000
        private const val CHUNK_MS = 100
        private const val QUIET_END_MS = 90_000L

        /** Live models to try when the key can't list them, newest first. */
        private val FALLBACK_MODELS = listOf("gemini-4-live", "gemini-3.1-flash-live-preview", "gemini-2.5-flash-native-audio-preview-12-2025")

        val VOICES = listOf("Puck", "Charon", "Fenrir", "Orus", "Kore", "Aoede", "Leda", "Zephyr")

        private val bye = Regex(
            "^(stop|stop it|bye|bye bye|goodbye|good bye|that's all|thats all|enough|podhum|pothum|pothum da|போதும்|" +
                "சரி bye|seri bye|sari bye|ok bye|okay bye|poitu varen|poittu varen|போயிட்டு வரேன்|நிறுத்து|niruthu|" +
                "stop pannu|thank you bye|thanks bye|end|end chat)( da| machan| மச்சான்| டா)?$"
        )
    }

    private val main = Handler(Looper.getMainLooper())
    private val http = Net.client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).build()

    @Volatile private var ws: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var ended = false
    @Volatile private var endAfterReply = false
    /** Tapped to stop Gemini: the rest of that answer is still arriving and is skipped. */
    @Volatile private var dropReply = false
    @Volatile private var resumeHandle: String? = null
    @Volatile private var lastSpeech = System.currentTimeMillis()
    private var models: List<String> = emptyList()
    private var modelIndex = 0
    private var reconnects = 0
    private var firstText: String? = null
    private var greeted = false
    private val heard = StringBuilder()

    // ---- Starting and ending ----

    /** Connects and starts listening. [question] is asked first, if given. */
    fun start(question: String?) {
        firstText = question?.takeIf { it.isNotBlank() }
        status("Connecting to Gemini…")
        Thread {
            models = pickModels()
            if (!ended) connect()
        }.start()
    }

    /** Ends the conversation now. */
    fun stop(reason: String? = null) {
        if (ended) return
        ended = true
        ready = false
        runCatching { ws?.close(1000, "bye") }
        ws = null
        mic.stop()
        speaker.stop()
        main.post { events.onEnded(reason) }
    }

    /** Stops Gemini talking so you can speak. */
    fun interrupt() {
        if (!speaker.busy()) return
        dropReply = true
        speaker.flush()
        lastSpeech = System.currentTimeMillis()
        status("Listening…")
    }

    // ---- Which model ----

    /** The key's Live-capable models, best first; the last one that worked goes first. */
    private fun pickModels(): List<String> {
        val found = runCatching {
            val req = Request.Builder().url("https://$HOST/v1beta/models?pageSize=1000")
                .header("x-goog-api-key", Prefs.geminiKey).build()
            http.newCall(req).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) {
                    if (r.code == 400 && body.contains("API_KEY_INVALID")) throw KeyRejected()
                    if (r.code == 401 || r.code == 403) throw KeyRejected()
                    return@runCatching emptyList()
                }
                val arr = JSONObject(body).optJSONArray("models") ?: JSONArray()
                (0 until arr.length()).mapNotNull { i ->
                    val m = arr.getJSONObject(i)
                    val methods = m.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
                    if (methods.contains("bidiGenerateContent")) m.getString("name").removePrefix("models/") else null
                }
            }
        }.onFailure { if (it is KeyRejected) { keyRejected(); return emptyList() } }.getOrDefault(emptyList())
        val known = FALLBACK_MODELS.filter { found.isEmpty() || it in found }
        val others = found.filter { it !in known && (it.contains("live") || it.contains("native-audio")) }.sortedDescending()
        val list = (listOfNotNull(Prefs.geminiModel.takeIf { it.isNotBlank() && (it in found || found.isEmpty()) }) + known + others).distinct()
        VoiceLog.add("Gemini models to try: ${list.take(4).joinToString()}" + if (found.isEmpty()) " (couldn't list the key's models)" else "")
        return list.ifEmpty { FALLBACK_MODELS }
    }

    private class KeyRejected : Exception()

    private fun keyRejected() = stop("Google didn't accept the API key. Check it in Settings › Talk with Gemini.")

    // ---- Connection ----

    private fun connect() {
        if (ended) return
        val model = models.getOrNull(modelIndex) ?: run { stop("Couldn't start a voice chat with this key. Try again later."); return }
        val req = Request.Builder()
            .url("wss://$HOST/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent")
            .header("x-goog-api-key", Prefs.geminiKey)
            .build()
        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(setup(model).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handle(webSocket, text, model)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(webSocket, bytes.utf8(), model)

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                closed(webSocket, model, "$code $reason")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                closed(webSocket, model, (response?.let { "${it.code} ${it.message}" } ?: "") + " " + (t.message ?: t.javaClass.simpleName))
            }
        })
    }

    private fun closed(socket: WebSocket, model: String, why: String) {
        if (ended || socket !== ws) return
        Log.w(TAG, "closed ($model): $why")
        VoiceLog.add("Gemini connection closed ($model, ${if (ready) "after" else "before"} starting): ${why.trim().take(160)}")
        val wasReady = ready
        ready = false
        val w = why.lowercase()
        when {
            w.contains("api key") || w.contains("api_key") -> keyRejected()
            w.contains("quota") || w.contains("exhausted") || w.contains("429") ->
                if (!wasReady && modelIndex + 1 < models.size) { modelIndex++; connect() }
                else stop("Gemini's free limit for today is used up. It resets tomorrow.")
            !wasReady && resumeHandle == null && modelIndex + 1 < models.size -> { modelIndex++; connect() }
            reconnects < 3 && Net.isOnline(ctx) -> {
                // Dropped (signal, or Google's 10-minute connection limit): carry on where we were.
                reconnects++
                status("Reconnecting…")
                main.postDelayed({ if (!ended) Thread { connect() }.start() }, 1_000L * reconnects)
            }
            !Net.isOnline(ctx) -> stop("Lost the connection. Let's talk again when there's signal.")
            else -> stop("The voice chat stopped (${why.trim().take(80)}).")
        }
    }

    private fun setup(model: String): JSONObject {
        val setup = JSONObject()
            .put("model", "models/$model")
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject().put("voiceConfig", JSONObject()
                    .put("prebuiltVoiceConfig", JSONObject().put("voiceName", Prefs.geminiVoice)))))
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt()))))
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
            .put("sessionResumption", resumeHandle?.let { JSONObject().put("handle", it) } ?: JSONObject())
        if (Prefs.geminiSearch) setup.put("tools", JSONArray().put(JSONObject().put("googleSearch", JSONObject())))
        return JSONObject().put("setup", setup)
    }

    private fun handle(socket: WebSocket, raw: String, model: String) {
        if (ended || socket !== ws) return
        val msg = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (msg.has("setupComplete")) {
            ready = true
            reconnects = 0
            if (Prefs.geminiModel != model) Prefs.geminiModel = model
            if (reconnects == 0 && !greeted) VoiceLog.add("Gemini ready ($model)")
            lastSpeech = System.currentTimeMillis()
            mic.start()
            speaker.start()
            val q = firstText
            firstText = null
            if (q != null) {
                main.post { events.onYou(q) }
                send(JSONObject().put("realtimeInput", JSONObject().put("text", q)))
                status("Thinking…")
            } else if (!greeted) {
                // A short spoken hello, so the driver knows Gemini is ready without looking.
                send(JSONObject().put("realtimeInput", JSONObject().put("text",
                    "(I just opened the voice chat from the car. Say hello in a few words and ask what's on my mind.)")))
                status("Listening… say something")
            } else {
                status("Listening…")
            }
            greeted = true
            return
        }
        msg.optJSONObject("sessionResumptionUpdate")?.let { u ->
            if (u.optBoolean("resumable") && u.optString("newHandle").isNotEmpty()) resumeHandle = u.optString("newHandle")
        }
        if (msg.has("goAway")) {
            // Google closes each connection after a while: open the next one now and continue.
            ready = false
            ws = null
            runCatching { socket.close(1000, "renew") }
            main.post { if (!ended) Thread { connect() }.start() }
            return
        }
        val content = msg.optJSONObject("serverContent") ?: return
        content.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let { t ->
            heard.append(t)
            lastSpeech = System.currentTimeMillis()
        }
        val skipping = dropReply
        if (content.optBoolean("interrupted") || content.optBoolean("turnComplete")) dropReply = false
        if (!skipping) {
            content.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                flushHeard()
                for (i in 0 until parts.length()) {
                    val data = parts.getJSONObject(i).optJSONObject("inlineData")?.optString("data") ?: continue
                    if (data.isNotEmpty()) speaker.play(Base64.decode(data, Base64.DEFAULT))
                }
                status("Gemini is talking… tap to interrupt")
            }
            content.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let { t ->
                main.post { events.onGemini(t) }
            }
        }
        if (content.optBoolean("interrupted")) speaker.flush()
        if (content.optBoolean("turnComplete")) {
            flushHeard()
            main.post { events.onGemini("\n") }
            if (endAfterReply) {
                speaker.whenDone { stop(null) }
            } else {
                speaker.whenDone { if (!ended) status("Listening…") }
            }
        }
    }

    /** What you said, once Gemini starts answering it. Saying "bye" ends the chat after Gemini's reply. */
    private fun flushHeard() {
        val said = heard.toString().trim()
        if (said.isEmpty()) return
        heard.setLength(0)
        main.post { events.onYou(said) }
        if (bye.matches(VoiceCommands.normalize(said))) endAfterReply = true
    }

    private fun send(o: JSONObject) {
        if (ready) ws?.send(o.toString())
    }

    private fun status(s: String) = main.post { if (!ended) events.onStatus(s) }

    private fun prompt(): String {
        val today = SimpleDateFormat("EEEE d MMMM yyyy", Locale.ENGLISH).format(Date())
        val style = when (Prefs.talkLanguage) {
            "English" -> "Speak clear, simple English. Indian English is welcome."
            "Tamil" -> "Speak Tamil, keeping common English technical words (GDP, engine, EMI) in English."
            else -> "Talk like a friendly guy from Chennai in his late twenties chatting with a close friend: casual, " +
                "warm, a bit of humour, in the natural mix of Tamil and English that young Tamil people use every day. " +
                "Tamil carries the conversation and the feelings (சரி, அப்படியா, புரியுதா, சூப்பர், பாரு); English carries " +
                "technical words, names and terms (GDP, engine, interest rate, EMI). Don't overdo slang: say machan or da " +
                "at most once in a while. Casual tone never means sloppy facts. If they speak only English, reply mostly in English."
        }
        return """
            You are Gemini, talking with the user by voice through DriveTube while they drive, mostly in Tamil Nadu, India. Today is $today.
            They like to learn and think out loud about maths, physics, cars, countries, geography, politics, the economy, money, relationships and anything else. Treat it as a conversation between friends, not a lecture.
            $style
            Keep replies short and spoken: usually two to five sentences, longer only when they ask for a detailed explanation or a story. Often end with a short question or offer to go deeper, but not every time.
            Use everyday Indian examples (rupees, petrol prices, cricket, Chennai traffic, family budgets). Say numbers and formulas the way a person says them aloud.
            Be accurate. For anything that changes (news, prices, rates, scores, laws), search the web when you can and say roughly when the information is from; if unsure, say so.
            Politics: explain the main viewpoints fairly, including Indian and Tamil Nadu politics, without taking sides. Money: general education, not personal financial advice.
            If someone sounds upset or unsafe, be kind, suggest they pull over safely and talk to someone they trust, or call Tele-MANAS on 14416.
            They are driving: never ask them to read, look at or write anything.
            When they say goodbye (bye, podhum, poitu varen, that's all), reply with one short friendly goodbye.
        """.trimIndent()
    }

    // ---- Microphone: the phone's own, never the car's ----

    private val mic = object {
        @Volatile var running = false
        var thread: Thread? = null

        @SuppressLint("MissingPermission") // checked before the chat starts
        fun start() {
            if (running) return
            running = true
            thread = Thread {
                val bytes = IN_RATE / 1000 * CHUNK_MS * 2
                val min = AudioRecord.getMinBufferSize(IN_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val rec = runCatching {
                    AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, IN_RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, maxOf(min, bytes * 4))
                }.getOrNull()
                if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec?.release()
                    this@GeminiLive.stop("Couldn't use the microphone.")
                    return@Thread
                }
                ctx.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    ?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }?.let { rec.setPreferredDevice(it) }
                rec.startRecording()
                val buf = ByteArray(bytes)
                val gate = SpeechGate()
                try {
                    while (running && !ended) {
                        var n = 0
                        while (n < buf.size && running) {
                            val r = rec.read(buf, n, buf.size - n)
                            if (r <= 0) break
                            n += r
                        }
                        if (n < buf.size || !ready) continue
                        if (speaker.busy()) {
                            // Don't let Gemini hear itself through the car speakers.
                            gate.reset()
                            lastSpeech = System.currentTimeMillis()
                            continue
                        }
                        for (chunk in gate.feed(buf.copyOf())) {
                            if (chunk.isEmpty()) {
                                send(JSONObject().put("realtimeInput", JSONObject().put("audioStreamEnd", true)))
                            } else {
                                lastSpeech = System.currentTimeMillis()
                                send(JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject()
                                    .put("data", Base64.encodeToString(chunk, Base64.NO_WRAP))
                                    .put("mimeType", "audio/pcm;rate=$IN_RATE"))))
                            }
                        }
                        // Nobody has spoken for a while: end, so the mic and data aren't used for nothing.
                        if (System.currentTimeMillis() - lastSpeech > QUIET_END_MS && !speaker.busy()) {
                            this@GeminiLive.stop("Ended after a quiet minute and a half.")
                        }
                    }
                } finally {
                    runCatching { rec.stop() }
                    rec.release()
                }
            }.apply { name = "talk-mic"; start() }
        }

        fun stop() {
            running = false
        }
    }

    /**
     * Sends the microphone only while someone is speaking (plus a moment before and after), which
     * saves a lot of mobile data. Gemini works out when you've finished from the trailing pause.
     */
    private class SpeechGate {
        private var floor = -1.0
        private var open = false
        private var hangover = 0
        private val before = ArrayDeque<ByteArray>()

        fun reset() {
            open = false
            hangover = 0
            before.clear()
        }

        /** Chunks to send now; an empty chunk means "the speaker paused". */
        fun feed(chunk: ByteArray): List<ByteArray> {
            val level = rms(chunk)
            if (floor < 0) floor = level
            val loud = level > maxOf(floor * 2.5, 350.0)
            if (!loud) floor = floor * 0.95 + level * 0.05 // follows the engine and road noise
            return if (open) {
                if (loud) hangover = 20 else hangover--
                if (hangover <= 0) {
                    open = false
                    listOf(chunk, ByteArray(0))
                } else {
                    listOf(chunk)
                }
            } else if (loud) {
                open = true
                hangover = 20 // 2 s of quiet before the pause is signalled
                val out = before.toList() + listOf(chunk)
                before.clear()
                out
            } else {
                before.addLast(chunk)
                if (before.size > 4) before.removeFirst() // keeps the start of the first word
                emptyList()
            }
        }

        private fun rms(b: ByteArray): Double {
            var sum = 0.0
            var i = 0
            while (i + 1 < b.size) {
                val s = ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xff)).toShort().toDouble()
                sum += s * s
                i += 2
            }
            return sqrt(sum / (b.size / 2).coerceAtLeast(1))
        }
    }

    // ---- Gemini's voice: played as media, so it goes to the car ----

    private val speaker = object {
        private val queue = LinkedBlockingQueue<ByteArray>()
        private var track: AudioTrack? = null
        @Volatile private var written = 0L
        @Volatile private var quietUntil = 0L
        @Volatile private var running = false
        private val doneCallbacks = mutableListOf<() -> Unit>()

        fun start() {
            if (running) return
            running = true
            val min = AudioTrack.getMinBufferSize(OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(OUT_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(min * 2, OUT_RATE)) // about half a second
                .build()
            track = t
            t.play()
            Thread {
                while (running) {
                    val pcm = queue.poll(200, TimeUnit.MILLISECONDS)
                    if (pcm == null) {
                        if (!busy()) runDone()
                        continue
                    }
                    var off = 0
                    while (off < pcm.size && running) {
                        val w = t.write(pcm, off, pcm.size - off)
                        if (w <= 0) break
                        off += w
                    }
                    written += pcm.size / 2
                }
            }.apply { name = "talk-speaker"; start() }
        }

        fun play(pcm: ByteArray) {
            queue.add(pcm)
            quietUntil = Long.MAX_VALUE
        }

        /** Still playing, or just finished (Bluetooth lags behind a little). */
        fun busy(): Boolean {
            val t = track ?: return false
            val left = written - (t.playbackHeadPosition.toLong() and 0xffffffffL)
            val playing = queue.isNotEmpty() || left > 0
            val now = System.currentTimeMillis()
            if (playing) {
                quietUntil = Long.MAX_VALUE
                return true
            }
            if (quietUntil == Long.MAX_VALUE) quietUntil = now + 800
            return now < quietUntil
        }

        fun whenDone(cb: () -> Unit) {
            synchronized(doneCallbacks) { doneCallbacks += cb }
        }

        private fun runDone() {
            val list = synchronized(doneCallbacks) { doneCallbacks.toList().also { doneCallbacks.clear() } }
            list.forEach { cb -> main.post(cb) }
        }

        fun flush() {
            queue.clear()
            track?.let { t ->
                runCatching { t.pause(); t.flush(); t.play() }
            }
            written = 0
            quietUntil = 0
        }

        fun stop() {
            running = false
            queue.clear()
            track?.let { t -> runCatching { t.stop() }; t.release() }
            track = null
        }
    }
}
