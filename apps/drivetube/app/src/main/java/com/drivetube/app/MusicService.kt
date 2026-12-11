package com.drivetube.app

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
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
                    scheduleAutoSave(player)
                    errorsInRow = 0
                    Prefs.lastSource = "music"
                    PlayerBridge.pause() // only one thing plays at a time
                }
                saveQueue(player)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                mediaItem?.let { MusicStore.addRecent(TrackItems.toTrack(it).let { t -> MusicStore.track(t.id) ?: t }) }
                scheduleAutoSave(player)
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
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
