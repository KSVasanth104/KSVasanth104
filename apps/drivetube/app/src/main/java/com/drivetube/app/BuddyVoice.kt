package com.drivetube.app

import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The buddy's voice, using the phone's text-to-speech (Google's voices by default, no extra cost).
 * Speaks straight out (in the app), or makes an audio file the player can play (in Android Auto).
 */
object BuddyVoice {

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var state = 0 // 0 not started, 1 starting, 2 ready, 3 failed
    private val waiting = mutableListOf<(TextToSpeech?) -> Unit>()
    private val done = ConcurrentHashMap<String, (Boolean) -> Unit>()
    private val counter = AtomicInteger()

    /** False when the chosen language has no voice installed (English is used instead). */
    @Volatile var languageOk = true
        private set

    /** Whether the phone has a Tamil voice (null until the speech engine has started). */
    @Volatile var tamilVoice: Boolean? = null
        private set

    lateinit var dir: File
        private set

    fun init(ctx: Context) {
        dir = File(ctx.cacheDir, "buddy").apply { mkdirs() }
    }

    private val tamil = Locale("ta", "IN")

    fun locale(): Locale = when {
        Prefs.buddyLanguage == "English" -> Locale("en", "IN")
        Prefs.buddyLanguage == "Mix" && tamilVoice == false -> Locale("en", "IN") // replies come in English letters then
        else -> tamil
    }

    /** Blocking (off the main thread): starts the speech engine so [tamilVoice] is known. */
    fun warmUp(ctx: Context) {
        val ready = CountDownLatch(1)
        whenReady(ctx) { ready.countDown() }
        ready.await(10, TimeUnit.SECONDS)
    }

    private fun whenReady(ctx: Context, cb: (TextToSpeech?) -> Unit) = main.post {
        when (state) {
            2 -> cb(tts)
            3 -> { state = 0; tts?.shutdown(); tts = null; start(ctx, cb) }
            1 -> waiting += cb
            else -> start(ctx, cb)
        }
    }

    private fun start(ctx: Context, cb: (TextToSpeech?) -> Unit) {
        state = 1
        waiting += cb
        tts = TextToSpeech(ctx.applicationContext) { status ->
            val t = tts
            state = if (status == TextToSpeech.SUCCESS && t != null) 2 else 3
            if (state == 2 && t != null) {
                tamilVoice = t.isLanguageAvailable(tamil) >= TextToSpeech.LANG_AVAILABLE
                t.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { utteranceId?.let { done.remove(it)?.invoke(true) } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { utteranceId?.let { done.remove(it)?.invoke(false) } }
                    override fun onError(utteranceId: String?, errorCode: Int) { onError(utteranceId) }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        utteranceId?.let { done.remove(it)?.invoke(false) }
                    }
                })
            }
            val ready = if (state == 2) t else null
            val list = waiting.toList()
            waiting.clear()
            list.forEach { it(ready) }
        }
    }

    private fun useLanguage(t: TextToSpeech) {
        val r = t.setLanguage(locale())
        languageOk = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
        if (!languageOk) t.setLanguage(Locale("en", "IN")).let { if (it < 0) t.setLanguage(Locale.ENGLISH) }
        t.setSpeechRate(Prefs.buddyRate)
    }

    /** Splits long text at sentence ends so each part fits the engine's limit. */
    private fun parts(text: String, max: Int): List<String> {
        if (text.length <= max) return listOf(text)
        val out = mutableListOf<String>()
        var rest = text
        while (rest.length > max) {
            val cut = rest.lastIndexOfAny(charArrayOf('.', '?', '!', '\n', '।'), max - 1).takeIf { it > max / 3 } ?: (max - 1)
            out += rest.substring(0, cut + 1)
            rest = rest.substring(cut + 1).trimStart()
        }
        if (rest.isNotBlank()) out += rest
        return out
    }

    /** Speaks now. [onDone] runs on the main thread (false if stopped or failed). */
    fun speak(ctx: Context, text: String, onDone: (Boolean) -> Unit) = whenReady(ctx) { t ->
        if (t == null) { onDone(false); return@whenReady }
        useLanguage(t)
        val pieces = parts(text, TextToSpeech.getMaxSpeechInputLength().coerceAtMost(3500))
        pieces.forEachIndexed { i, p ->
            val id = "say-${counter.incrementAndGet()}"
            if (i == pieces.lastIndex) done[id] = { ok -> main.post { onDone(ok) } }
            t.speak(p, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, Bundle(), id)
        }
    }

    fun stop() = main.post { tts?.stop() }

    val speaking: Boolean get() = tts?.isSpeaking == true

    /** Blocking (call off the main thread): writes [text] to audio files, one per part. */
    fun toFiles(ctx: Context, text: String): List<File> {
        val ready = CountDownLatch(1)
        var engine: TextToSpeech? = null
        whenReady(ctx) { engine = it; ready.countDown() }
        if (!ready.await(15, TimeUnit.SECONDS)) return emptyList()
        val t = engine ?: return emptyList()
        cleanUp()
        val out = mutableListOf<File>()
        useLanguage(t)
        for (p in parts(text, TextToSpeech.getMaxSpeechInputLength().coerceAtMost(3500))) {
            val n = counter.incrementAndGet()
            val file = File(dir, "answer-${System.currentTimeMillis()}-$n.wav")
            val id = "file-$n"
            val finished = CountDownLatch(1)
            var ok = false
            done[id] = { success -> ok = success; finished.countDown() }
            val started = t.synthesizeToFile(p, Bundle(), file, id)
            if (started != TextToSpeech.SUCCESS) { done.remove(id); break }
            if (!finished.await(90, TimeUnit.SECONDS) || !ok || !file.exists()) break
            out += file
        }
        return out
    }

    /** Keeps the newest answers only. */
    private fun cleanUp() {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        files.drop(30).forEach { it.delete() }
    }

    // ---- In the player queue (Android Auto) ----

    fun item(file: File, title: String, part: Int = 0, of: Int = 1): MediaItem =
        MediaItem.Builder()
            .setMediaId(Buddy.PREFIX + file.name)
            .setUri(Uri.fromFile(file))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title.replaceFirstChar { it.titlecase() } + if (of > 1) " (${part + 1}/$of)" else "")
                    .setArtist("Learning buddy")
                    .setArtworkUri(Uri.parse("android.resource://com.drivetube.app/${R.drawable.ic_school}"))
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .build()
            )
            .build()

    /** A moment of silence for the car's "now playing" while the chat runs on the phone. */
    fun silenceItem(): MediaItem {
        val f = File(dir, "silence.wav")
        if (!f.exists()) {
            val rate = 16000
            val samples = rate // one second
            val dataLen = samples * 2
            val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + dataLen); put("WAVE".toByteArray())
                put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2)
                putShort(2); putShort(16)
                put("data".toByteArray()); putInt(dataLen)
            }.array()
            f.writeBytes(header + ByteArray(dataLen))
        }
        return MediaItem.Builder()
            .setMediaId(Buddy.PREFIX + f.name)
            .setUri(Uri.fromFile(f))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Learning buddy: talk now")
                    .setArtist("Listening on your phone")
                    .setArtworkUri(Uri.parse("android.resource://com.drivetube.app/${R.drawable.ic_school}"))
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .build()
            )
            .build()
    }

    /** For a queue item that lost its file link (e.g. after being handed over by a controller). */
    fun rebuild(item: MediaItem): MediaItem? {
        if (item.localConfiguration != null) return item
        val f = File(dir, item.mediaId.removePrefix(Buddy.PREFIX))
        return if (f.exists()) item(f, item.mediaMetadata.title?.toString() ?: "Learning buddy") else null
    }

    /** Asks and turns the answer into playable audio. Blocking. */
    fun answerItems(ctx: Context, question: String): List<MediaItem> {
        val a = Buddy.ask(ctx, question)
        val files = toFiles(ctx, a.text)
        if (files.isEmpty()) throw IllegalStateException("Couldn't make the voice for the answer")
        val title = Buddy.titleFor(question)
        return files.mapIndexed { i, f -> item(f, title, i, files.size) }
    }
}
