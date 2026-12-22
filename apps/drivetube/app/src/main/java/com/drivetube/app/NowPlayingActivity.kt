package com.drivetube.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import coil.load
import com.google.android.material.button.MaterialButton
import java.io.File

/** Full-screen player. */
class NowPlayingActivity : AppCompatActivity() {

    private lateinit var art: ImageView
    private lateinit var titleView: TextView
    private lateinit var artistView: TextView
    private lateinit var sourceView: TextView
    private lateinit var seek: SeekBar
    private lateinit var pos: TextView
    private lateinit var dur: TextView
    private lateinit var play: ImageButton
    private lateinit var shuffle: ImageButton
    private lateinit var repeat: ImageButton
    private lateinit var like: MaterialButton
    private lateinit var download: MaterialButton
    private lateinit var dataInfo: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var dragging = false
    private var artFor: String? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = render()
    }
    private val storeListener: () -> Unit = { render() }

    private val ticker = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_now_playing)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = "Now playing"

        art = findViewById(R.id.np_art)
        titleView = findViewById(R.id.np_title)
        artistView = findViewById(R.id.np_artist)
        sourceView = findViewById(R.id.np_source)
        seek = findViewById(R.id.np_seek)
        pos = findViewById(R.id.np_pos)
        dur = findViewById(R.id.np_dur)
        play = findViewById(R.id.np_play)
        shuffle = findViewById(R.id.np_shuffle)
        repeat = findViewById(R.id.np_repeat)
        like = findViewById(R.id.np_like)
        download = findViewById(R.id.np_download)
        dataInfo = findViewById(R.id.np_data)

        play.setOnClickListener { MusicPlayer.controller?.let { if (it.isPlaying) it.pause() else it.play() } }
        findViewById<ImageButton>(R.id.np_next).setOnClickListener { MusicPlayer.controller?.seekToNext() }
        findViewById<ImageButton>(R.id.np_prev).setOnClickListener { MusicPlayer.controller?.seekToPrevious() }
        shuffle.setOnClickListener { MusicPlayer.controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
        repeat.setOnClickListener {
            MusicPlayer.controller?.let {
                it.repeatMode = when (it.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            }
        }
        like.setOnClickListener { current()?.let { MusicStore.toggleLike(it) } }
        download.setOnClickListener {
            val t = current() ?: return@setOnClickListener
            if (MusicStore.downloadPath(t.id) != null) {
                Downloads.remove(this, t.id)
            } else {
                Downloads.enqueue(this, t)
                TrackActions.toastDownload(this)
            }
        }
        findViewById<MaterialButton>(R.id.np_video).setOnClickListener {
            current()?.let { TrackActions.openVideo(this, it.id) }
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) pos.text = formatDuration(progress.toLong())
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
                dragging = true
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                dragging = false
                MusicPlayer.controller?.seekTo(sb.progress * 1000L)
            }
        })
    }

    override fun onStart() {
        super.onStart()
        MusicPlayer.addListener(listener)
        MusicStore.addListener(storeListener)
        MusicPlayer.whenReady(this) { render() }
        handler.post(ticker)
    }

    override fun onStop() {
        handler.removeCallbacks(ticker)
        MusicPlayer.removeListener(listener)
        MusicStore.removeListener(storeListener)
        super.onStop()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun current(): Track? {
        val item = MusicPlayer.controller?.currentMediaItem ?: return null
        return MusicStore.track(item.mediaId) ?: TrackItems.toTrack(item)
    }

    private fun render() {
        val c = MusicPlayer.controller ?: return
        val item = c.currentMediaItem
        if (item == null) {
            titleView.text = "Nothing playing"
            artistView.text = ""
            return
        }
        val id = item.mediaId
        titleView.text = item.mediaMetadata.title ?: ""
        artistView.text = item.mediaMetadata.artist ?: ""
        val from = TrackItems.from(item)
        sourceView.text = if (from != null) "Playing from: $from" else ""
        sourceView.visibility = if (from != null) android.view.View.VISIBLE else android.view.View.GONE
        play.setImageResource(if (c.isPlaying || c.playWhenReady) R.drawable.ic_pause else R.drawable.ic_play)
        val on = ContextCompat.getColor(this, R.color.accent)
        val off = ContextCompat.getColor(this, R.color.text_primary)
        shuffle.setColorFilter(if (c.shuffleModeEnabled) on else off)
        repeat.setColorFilter(if (c.repeatMode != Player.REPEAT_MODE_OFF) on else off)
        repeat.alpha = if (c.repeatMode == Player.REPEAT_MODE_ONE) 0.6f else 1f

        val liked = MusicStore.isLiked(id)
        like.text = if (liked) "Liked" else "Like"
        like.setIconResource(if (liked) R.drawable.ic_favorite else R.drawable.ic_favorite_border)
        val downloaded = MusicStore.downloadPath(id) != null
        download.text = when {
            downloaded -> "Downloaded"
            Downloads.isPending(id) -> "Queued…"
            else -> "Download"
        }
        download.setIconResource(if (downloaded) R.drawable.ic_download_done else R.drawable.ic_download)
        dataInfo.text = when {
            downloaded -> "Playing from your phone · no data used"
            MusicCache.isCached(id) -> "Played before · from cache, no data used"
            Prefs.offlineMode -> "Offline mode"
            else -> "Streaming audio only · " + when (Quality.forStreaming(this)) {
                Quality.SAVER -> "data saver (~50 kbps, ~1.5 MB per song)"
                Quality.NORMAL -> "normal (~128 kbps)"
                Quality.HIGH -> "high quality"
            }
        }

        if (artFor != id) {
            artFor = id
            val local = File(MusicStore.dir, "$id.jpg")
            if (local.exists()) art.load(local) else art.load("https://i.ytimg.com/vi/$id/hqdefault.jpg") {
                placeholder(R.color.surface_high)
                error(R.color.surface_high)
            }
        }
        updateProgress()
    }

    private fun updateProgress() {
        val c = MusicPlayer.controller ?: return
        val d = c.duration
        if (d > 0) {
            seek.max = (d / 1000).toInt()
            dur.text = formatDuration(d / 1000)
        }
        if (!dragging) {
            seek.progress = (c.currentPosition / 1000).toInt()
            pos.text = formatDuration(c.currentPosition / 1000).ifEmpty { "0:00" }
        }
    }
}
