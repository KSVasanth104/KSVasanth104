package com.drivetube.app

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/** App-wide handle on the music player (a MediaController connected to MusicService). */
object MusicPlayer {
    private val main = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()
    private var future: ListenableFuture<MediaController>? = null
    private val waiting = mutableListOf<(MediaController) -> Unit>()
    private val listeners = CopyOnWriteArraySet<Player.Listener>()

    var controller: MediaController? = null
        private set

    val isPlaying: Boolean get() = controller?.isPlaying == true
    val currentId: String? get() = controller?.currentMediaItem?.mediaId

    fun connect(ctx: Context) {
        if (controller != null || future != null) return
        val app = ctx.applicationContext
        val f = MediaController.Builder(app, SessionToken(app, ComponentName(app, MusicService::class.java))).buildAsync()
        future = f
        f.addListener({
            try {
                val c = f.get()
                controller = c
                listeners.forEach { c.addListener(it) }
                val run = waiting.toList()
                waiting.clear()
                run.forEach { it(c) }
            } catch (_: Exception) {
                future = null
                waiting.clear()
            }
        }, ContextCompat.getMainExecutor(app))
    }

    fun addListener(l: Player.Listener) {
        listeners.add(l)
        controller?.addListener(l)
    }

    fun removeListener(l: Player.Listener) {
        listeners.remove(l)
        controller?.removeListener(l)
    }

    /** Runs [block] once the player is connected (on the main thread). */
    fun whenReady(ctx: Context, block: (MediaController) -> Unit) {
        val c = controller
        if (c != null) block(c) else {
            waiting.add(block)
            connect(ctx)
        }
    }

    fun pause() {
        controller?.takeIf { it.isPlaying }?.pause()
    }

    fun offlineNow(ctx: Context) = Prefs.offlineMode || !Net.isOnline(ctx)

    /** Plays a list. When offline, only songs that are downloaded or cached are queued. */
    fun playTracks(ctx: Context, tracks: List<Track>, startIndex: Int = 0, shuffle: Boolean = false, positionMs: Long = 0, from: String? = null): Boolean {
        if (tracks.isEmpty()) return false
        val startId = tracks.getOrNull(startIndex)?.id
        val list = if (offlineNow(ctx)) tracks.filter { MusicCache.availableOffline(it.id) } else tracks
        if (list.isEmpty()) {
            Toast.makeText(ctx, "You're offline and none of these songs are downloaded", Toast.LENGTH_LONG).show()
            return false
        }
        MusicStore.putTracks(list)
        val idx = if (shuffle && startIndex < 0) list.indices.random() else list.indexOfFirst { it.id == startId }.coerceAtLeast(0)
        val items = list.map { TrackItems.build(it, from) }
        PlayerBridge.pause()
        Prefs.lastSource = "music"
        whenReady(ctx) { c ->
            c.shuffleModeEnabled = shuffle
            c.setMediaItems(items, idx, if (list[idx].id == startId) positionMs else 0)
            c.prepare()
            c.play()
        }
        return true
    }

    /** Shuffles so the same songs don't keep repeating: songs you haven't heard lately come first. */
    fun shuffle(ctx: Context, tracks: List<Track>, from: String? = null) = playTracks(ctx, Taste.freshOrder(tracks), startIndex = 0, from = from)

    /** Shuffles one of the playlists, labelled with its name. */
    fun shuffleCollection(ctx: Context, id: String) = shuffle(ctx, MusicStore.tracksOf(id), MusicStore.name(id).ifBlank { null })

    /** Shuffle across every category: all genres, For you, New, Trending, decades, liked. */
    fun shuffleEverything(ctx: Context): Boolean = playTracks(ctx, Recommender.shuffleAll(ctx), startIndex = 0, from = Recommender.SHUFFLE_LABEL)

    fun playNext(ctx: Context, t: Track) = whenReady(ctx) { c ->
        MusicStore.putTracks(listOf(t))
        val item = TrackItems.build(t)
        if (c.mediaItemCount == 0) playTracks(ctx, listOf(t)) else c.addMediaItem(c.currentMediaItemIndex + 1, item)
    }

    fun addToQueue(ctx: Context, t: Track) = whenReady(ctx) { c ->
        MusicStore.putTracks(listOf(t))
        if (c.mediaItemCount == 0) playTracks(ctx, listOf(t)) else c.addMediaItem(TrackItems.build(t))
    }

    /**
     * Plays any YouTube video or playlist link as audio only (saves data). A single video is
     * followed by related songs, like a radio.
     */
    fun playYouTube(ctx: Context, url: String, positionMs: Long = 0, title: String? = null, artist: String? = null): Boolean {
        val id = MediaUrls.videoId(url) ?: return false
        val list = try {
            Uri.parse(url).getQueryParameter("list")
        } catch (_: Exception) {
            null
        }
        val first = MusicStore.track(id)?.takeIf { it.title.isNotBlank() } ?: Track(id, title ?: "", artist ?: "")
        if (!playTracks(ctx, listOf(first), 0, false, positionMs, from = "YouTube")) return false
        if (offlineNow(ctx)) return true
        val app = ctx.applicationContext
        bg.execute {
            val info = if (first.title.isBlank()) runCatching { YouTubeMusic.track(id) }.getOrNull() else null
            val more = try {
                if (list != null && !list.startsWith("RD")) YouTubeMusic.playlistTracks("https://www.youtube.com/playlist?list=$list")
                else YouTubeMusic.related(id)
            } catch (_: Exception) {
                emptyList()
            }
            MusicStore.putTracks(more + listOfNotNull(info))
            main.post {
                whenReady(app) { c ->
                    if (c.currentMediaItem?.mediaId != id) return@whenReady
                    if (info != null) c.replaceMediaItem(c.currentMediaItemIndex, TrackItems.build(info, "YouTube"))
                    if (c.mediaItemCount != 1) return@whenReady
                    val pos = more.indexOfFirst { it.id == id }
                    val before = if (pos > 0) more.subList(0, pos) else emptyList()
                    val after = (if (pos >= 0) more.drop(pos + 1) else more).filter { it.id != id }
                    val label = if (list != null && !list.startsWith("RD")) "YouTube playlist" else "Similar songs"
                    if (after.isNotEmpty()) c.addMediaItems(after.map { TrackItems.build(it, label) })
                    if (before.isNotEmpty()) c.addMediaItems(0, before.map { TrackItems.build(it, label) })
                }
            }
        }
        return true
    }

    /** Continues the last music queue where it stopped. */
    fun restoreAndPlay(ctx: Context): Boolean {
        val (tracks, index, pos) = Prefs.loadQueue() ?: return false
        return playTracks(ctx, tracks, index, false, pos, from = Prefs.queueSource)
    }
}
