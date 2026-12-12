package com.drivetube.app

import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession

/**
 * The music player. Audio only, with lock-screen / notification controls, car display and
 * steering-wheel buttons (via the media session), and pause when Bluetooth disconnects.
 */
class MusicService : MediaLibraryService() {

    private var session: MediaLibrarySession? = null
    private var errorsInRow = 0

    // What the listener does with each song, to learn their taste.
    private var current: Track? = null
    private var playedMs = 0L
    private var playingSince = 0L
    private val bg = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var extending = false

    // Weak signal handling.
    private var retries = 0
    private var waitingForSignal = false
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(MusicCache.dataSourceFactory())
                    // Keep retrying through short signal drops instead of giving up.
                    .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(8))
            )
            // Audio is small, so buffer far ahead: up to 10 minutes (~4 MB in data-saver quality).
            // When the signal drops, music keeps playing from the buffer, and the next song is
            // fetched before the current one ends.
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(120_000, 600_000, 1_500, 3_000)
                    .setTargetBufferBytes(64 * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build()
            )
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        // Live streams come with video: skip the picture and take the smallest stream (saves data).
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .setForceLowestBitrate(true)
            .build()

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val id = player.currentMediaItem?.mediaId
                id?.let { YouTubeMusic.forget(it) }
                if (error.errorCode in 2000..2999 && id != null && !MusicCache.availableOffline(id)) {
                    // Signal trouble. Try again a few times while there is some connection...
                    if (Net.isOnline(this@MusicService) && !Prefs.offlineMode && retries < 3) {
                        retries++
                        main.postDelayed({ player.prepare(); player.play() }, 2_000L * retries)
                        return
                    }
                    // ...otherwise play songs that are on the phone until the signal is back.
                    val next = nextOnPhone(player)
                    if (next != null) {
                        retries = 0
                        player.seekTo(next, 0)
                        player.prepare()
                        player.play()
                    } else {
                        waitingForSignal = true // resumes by itself when the connection returns
                    }
                    return
                }
                // The song itself is unavailable: skip to the next one.
                if (player.hasNextMediaItem() && errorsInRow++ < 8) {
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    retries = 0
                    waitingForSignal = false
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
                mediaItem?.takeIf { it.mediaId.length == 11 }
                    ?.let { MusicStore.addRecent(TrackItems.toTrack(it).let { t -> MusicStore.track(t.id) ?: t }) }
                scheduleAutoSave(player)
                keepGoing(player)
                prefetchAhead(player)
                saveQueue(player)
            }
        })

        // When the signal comes back, continue where the music stopped.
        val cm = getSystemService(ConnectivityManager::class.java)
        netCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.postDelayed({
                    if (waitingForSignal && session != null) {
                        waitingForSignal = false
                        retries = 0
                        player.prepare()
                        player.play()
                    }
                    prefetchAhead(player)
                }, 1_500)
            }
        }.also { cb -> runCatching { cm?.registerDefaultNetworkCallback(cb) } }

        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MusicActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Browsable and voice-searchable from Android Auto ("Hey Google, play … on DriveTube").
        session = MediaLibrarySession.Builder(this, player, CarLibrary(this))
            .setSessionActivity(open)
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

    /** The next song in the queue that is downloaded or fully cached. */
    private fun nextOnPhone(player: Player): Int? {
        val n = player.mediaItemCount
        if (n == 0) return null
        val from = player.currentMediaItemIndex
        for (step in 1 until n) {
            val i = (from + step) % n
            if (MusicCache.availableOffline(player.getMediaItemAt(i).mediaId)) return i
        }
        return null
    }

    /** On Wi-Fi or a good connection, fetch the next few songs completely, for dead zones later. */
    private fun prefetchAhead(player: Player) {
        if (Prefs.offlineMode || !Net.isOnline(this) || Net.isWeak(this)) return
        val ahead = if (Net.isMetered(this)) 1 else 5
        val from = player.currentMediaItemIndex
        val ids = (from until minOf(from + 1 + ahead, player.mediaItemCount))
            .map { player.getMediaItemAt(it).mediaId }
            .filter { it.length == 11 }
        MusicCache.prefetch(ids)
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
            if (Prefs.autoSavePlayed && t.id == id && player.isPlaying && t.id.length == 11 && !YouTubeMusic.isLive(t.id)) {
                Downloads.enqueue(this, MusicStore.track(t.id) ?: t, auto = true)
            }
        }, 30_000)
    }

    private fun saveQueue(player: Player) {
        val count = player.mediaItemCount
        if (count == 0) return
        // Learning-buddy answers aren't kept: the last music queue stays saved for later.
        if ((0 until count).any { player.getMediaItemAt(it).mediaId.startsWith(Buddy.PREFIX) }) return
        val from = (player.currentMediaItemIndex - 50).coerceAtLeast(0)
        val to = (from + 300).coerceAtMost(count)
        val tracks = (from until to).map { TrackItems.toTrack(player.getMediaItemAt(it)) }
        Prefs.saveQueue(tracks, player.currentMediaItemIndex - from, player.currentPosition)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        autoSave.removeCallbacksAndMessages(null)
        main.removeCallbacksAndMessages(null)
        netCallback?.let { cb -> runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
