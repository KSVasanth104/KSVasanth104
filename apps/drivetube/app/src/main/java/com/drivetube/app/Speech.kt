package com.drivetube.app

import android.content.Context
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
 * Short spoken messages in the car ("Sorry, I couldn't find …"), made with the phone's own
 * text-to-speech and played like a track, so Android Auto never just shows an error.
 */
object Speech {
    /** Media id prefix of a spoken message in the player queue. */
    const val PREFIX = "say:"

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var state = 0 // 0 not started, 1 starting, 2 ready, 3 failed
    private val waiting = mutableListOf<(TextToSpeech?) -> Unit>()
    private val done = ConcurrentHashMap<String, (Boolean) -> Unit>()
    private val counter = AtomicInteger()

    lateinit var dir: File
        private set

    fun init(ctx: Context) {
        dir = File(ctx.cacheDir, "speech").apply { mkdirs() }
        // The old learning buddy's audio files.
        File(ctx.cacheDir, "buddy").deleteRecursively()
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
                if (t.setLanguage(Locale("en", "IN")) < 0) t.setLanguage(Locale.ENGLISH)
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { utteranceId?.let { done.remove(it)?.invoke(true) } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { utteranceId?.let { done.remove(it)?.invoke(false) } }
                    override fun onError(utteranceId: String?, errorCode: Int) { onError(utteranceId) }
                })
            }
            val ready = if (state == 2) t else null
            val list = waiting.toList()
            waiting.clear()
            list.forEach { it(ready) }
        }
    }

    /** Says [text] now, through the media audio (heard in the car). */
    fun say(ctx: Context, text: String) = whenReady(ctx) { t ->
        t?.setAudioAttributes(
            android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        t?.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "say-${counter.incrementAndGet()}")
    }

    /** Blocking (call off the main thread): writes [text] to an audio file. */
    fun toFile(ctx: Context, text: String): File? {
        val ready = CountDownLatch(1)
        var engine: TextToSpeech? = null
        whenReady(ctx) { engine = it; ready.countDown() }
        if (!ready.await(15, TimeUnit.SECONDS)) return null
        val t = engine ?: return null
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(10)?.forEach { it.delete() }
        val n = counter.incrementAndGet()
        val file = File(dir, "say-${System.currentTimeMillis()}-$n.wav")
        val id = "file-$n"
        val finished = CountDownLatch(1)
        var ok = false
        done[id] = { success -> ok = success; finished.countDown() }
        if (t.synthesizeToFile(text, Bundle(), file, id) != TextToSpeech.SUCCESS) {
            done.remove(id)
            return null
        }
        return if (finished.await(30, TimeUnit.SECONDS) && ok && file.exists()) file else null
    }

    /** A queue item that plays [file]. */
    fun item(file: File, title: String = "DriveTube"): MediaItem =
        MediaItem.Builder()
            .setMediaId(PREFIX + file.name)
            .setUri(Uri.fromFile(file))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist("Drive Tube")
                    .setArtworkUri(Uri.parse("android.resource://com.drivetube.app/${R.drawable.ic_music_note}"))
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .build()
            )
            .build()

    /** For a queue item that lost its file link (e.g. after being handed over by a controller). */
    fun rebuild(item: MediaItem): MediaItem? {
        if (item.localConfiguration != null) return item
        val f = File(dir, item.mediaId.removePrefix(PREFIX))
        return if (f.exists()) item(f, item.mediaMetadata.title?.toString() ?: "DriveTube") else null
    }
}
