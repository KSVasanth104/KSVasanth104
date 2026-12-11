package com.drivetube.app

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * The music player. Audio only, with lock-screen / notification controls, car display and
 * steering-wheel buttons (via the media session), and pause when Bluetooth disconnects.
 */
class MusicService : MediaSessionService() {

    private var session: MediaSession? = null
    private var errorsInRow = 0

    // What the listener does with each song, to learn their taste.
    private var current: Track? = null
    private var playedMs = 0L
    private var playingSince = 0L
    private val bg = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var extending = false

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(MusicCache.dataSourceFactory()))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // Not downloaded while offline, or the song is unavailable: skip to the next one.
                player.currentMediaItem?.mediaId?.let { YouTubeMusic.forget(it) }
                if (player.hasNextMediaItem() && errorsInRow++ < 8) {
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    playingSince = SystemClock.elapsedRealtime()
                } else if (playingSince > 0) {
                    playedMs += SystemClock.elapsedRealtime() - playingSince
                    playingSince = 0
                }
                if (isPlaying) {
                    scheduleAutoSave(player)
                    errorsInRow = 0
                    Prefs.lastSource = "music"
                    PlayerBridge.pause() // only one thing plays at a time
                }
                saveQueue(player)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                learn(player, reason)
                mediaItem?.let { MusicStore.addRecent(TrackItems.toTrack(it).let { t -> MusicStore.track(t.id) ?: t }) }
                scheduleAutoSave(player)
                keepGoing(player)
                saveQueue(player)
            }
        })

        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MusicActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(object : MediaSession.Callback {
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> =
                    Futures.immediateFuture(mediaItems.map { TrackItems.rebuild(it) }.toMutableList())
            })
            .build()
    }

    /** Records whether the previous song was finished or skipped. */
    private fun learn(player: Player, reason: Int) {
        val prev = current
        val played = playedMs + if (playingSince > 0) SystemClock.elapsedRealtime() - playingSince else 0
        if (prev != null && prev.id.length == 11) {
            when (reason) {
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> Taste.finished(prev)
                Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> if (played > 2_000) Taste.skipped(prev, played)
            }
        }
        current = player.currentMediaItem?.let { TrackItems.toTrack(it).let { t -> MusicStore.track(t.id) ?: t } }
        playedMs = 0
        playingSince = if (player.isPlaying) SystemClock.elapsedRealtime() else 0
    }

    /** Near the end of the queue, adds similar songs you haven't heard lately (like a radio). */
    private fun keepGoing(player: Player) {
        if (!Prefs.endlessPlay || extending || player.repeatMode != Player.REPEAT_MODE_OFF) return
        val nearEnd = if (player.shuffleModeEnabled) !player.hasNextMediaItem()
        else player.mediaItemCount - player.currentMediaItemIndex <= 2
        if (!nearEnd || Prefs.offlineMode || !Net.isOnline(this)) return
        val seed = current?.id?.takeIf { it.length == 11 } ?: return
        val inQueue = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toSet()
        extending = true
        bg.execute {
            val more = Recommender.more(seed, inQueue)
            main.post {
                extending = false
                if (more.isEmpty() || session == null) return@post
                MusicStore.putTracks(more)
                player.addMediaItems(more.map { TrackItems.build(it) })
            }
        }
    }

    private val autoSave = Handler(Looper.getMainLooper())

    /** A song that keeps playing for 30 seconds is saved to the phone (and to Google Drive). */
    private fun scheduleAutoSave(player: Player) {
        autoSave.removeCallbacksAndMessages(null)
        val item = player.currentMediaItem ?: return
        val id = TrackItems.toTrack(item).id
        autoSave.postDelayed({
            val now = player.currentMediaItem ?: return@postDelayed
            val t = TrackItems.toTrack(now)
            if (Prefs.autoSavePlayed && t.id == id && player.isPlaying && t.id.length == 11) {
                Downloads.enqueue(this, MusicStore.track(t.id) ?: t)
            }
        }, 30_000)
    }

    private fun saveQueue(player: Player) {
        val count = player.mediaItemCount
        if (count == 0) return
        val from = (player.currentMediaItemIndex - 50).coerceAtLeast(0)
        val to = (from + 300).coerceAtMost(count)
        val tracks = (from until to).map { TrackItems.toTrack(player.getMediaItemAt(it)) }
        Prefs.saveQueue(tracks, player.currentMediaItemIndex - from, player.currentPosition)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        autoSave.removeCallbacksAndMessages(null)
        main.removeCallbacksAndMessages(null)
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
