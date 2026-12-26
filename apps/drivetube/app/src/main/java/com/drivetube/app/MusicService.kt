package com.drivetube.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.PowerManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import java.util.concurrent.Executors
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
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
    private var refreshedLinkFor: String? = null
    private var nudges = 0
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(MusicCache.dataSourceFactory())
                    // Keep retrying through short signal drops instead of giving up.
                    .setLoadErrorHandlingPolicy(RetryPolicy())
            )
            // Audio is small, so buffer far ahead: up to 10 minutes (~4 MB in data-saver quality).
            // When the signal drops, music keeps playing from the buffer, and the next song is
            // fetched before the current one ends.
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(120_000, 600_000, 1_500, 2_000)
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
                // YouTube refused the link (it expired or changed): get a fresh one once, from where
                // the song was. Before, this was mistaken for lost signal and the song stayed stuck.
                val refused = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
                if (refused && id != null && refreshedLinkFor != id && Net.isOnline(this@MusicService)) {
                    refreshedLinkFor = id
                    main.postDelayed({ player.prepare(); player.play() }, 500)
                    return
                }
                if (!refused && error.errorCode in 2000..2999 && id != null && !MusicCache.availableOffline(id)) {
                    // Signal trouble. With a good connection, try again a few times...
                    val bad = Prefs.offlineMode || !Net.isOnline(this@MusicService) || Net.isWeak(this@MusicService)
                    if (!bad && retries < 3) {
                        retries++
                        main.postDelayed({ player.prepare(); player.play() }, 2_000L * retries)
                        return
                    }
                    // ...otherwise play songs that are on the phone until the signal is back.
                    if (playFromPhone(player)) {
                        retries = 0
                        player.prepare()
                        player.play()
                    } else {
                        waitingForSignal = true // resumes by itself when the connection returns
                        main.postDelayed(signalCheck, 15_000)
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

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // Another app (YouTube, Shorts, Instagram…) took the sound while the music played: remember,
                // so the music comes back once that app goes quiet with the screen off. Pausing or playing
                // by hand forgets it.
                interruptedAt = if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
                    VoiceLog.add("Music paused: another app is playing")
                    SystemClock.elapsedRealtime()
                } else 0L
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // Talking with Gemini: the "play" Google sends after a car voice request waits until the chat ends.
                if (isPlaying && Talk.holdsMusic()) {
                    Talk.musicWasPlaying = true
                    player.pause()
                    return
                }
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

            override fun onPlaybackStateChanged(playbackState: Int) {
                main.removeCallbacks(stallCheck)
                if (playbackState == Player.STATE_BUFFERING && player.playWhenReady) {
                    stallFrom = player.bufferedPosition
                    main.postDelayed(stallCheck, if (signalBad()) 4_000 else 10_000)
                }
            }

            override fun onIsLoadingChanged(isLoading: Boolean) {
                // Fetch the next songs only once this one is fully loaded, so they never compete with it.
                if (!isLoading && player.bufferedPosition >= player.duration - 1_000 && player.duration > 0) {
                    prefetchAhead(player)
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) chosenAt = SystemClock.elapsedRealtime()
                nudges = 0
                if (mediaItem?.mediaId != refreshedLinkFor) refreshedLinkFor = null
                learn(player, reason)
                mediaItem?.takeIf { it.mediaId.length == 11 }
                    ?.let { MusicStore.addRecent(TrackItems.toTrack(it).let { t -> MusicStore.track(t.id) ?: t }) }
                scheduleAutoSave(player)
                keepGoing(player)
                stayOnPhone(player)
                warmNext(player)
                saveQueue(player)
            }
        })
        playerRef = player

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
                    } else if (player.playbackState == Player.STATE_BUFFERING && player.playWhenReady) {
                        nudge(player) // the old connection may be dead: start a fresh one now
                    }
                }, 1_500)
            }
        }.also { cb -> runCatching { cm?.registerDefaultNetworkCallback(cb) } }

        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MusicActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Browsable and voice-searchable from Android Auto ("Hey Google, play … on DriveTube").
        Talk.musicHook = { talking ->
            main.post {
                if (talking) {
                    if (player.playWhenReady) {
                        Talk.musicWasPlaying = true
                        player.pause()
                    }
                } else if (Talk.musicWasPlaying) {
                    Talk.musicWasPlaying = false
                    if (player.mediaItemCount > 0) { player.prepare(); player.play() }
                }
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(
            this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // The steering wheel's ^ / v buttons jump 10 s (twice quickly: next / previous song).
        val steering = SteeringPlayer(
            player, packageName, { session },
            gemini = { TalkActivity.fromSteering(this) },
            listen = { ListenActivity.fromSteering(this) },
        )
        session = MediaLibrarySession.Builder(this, steering, CarLibrary(this).also { it.steering = steering })
            .setSessionActivity(open)
            .build()
    }

    private var playerRef: ExoPlayer? = null

    /** When another app took the sound and paused the music (elapsedRealtime), or 0. */
    private var interruptedAt = 0L

    /**
     * The screen turned off: if the YouTube app had paused the music (Shorts…), you were watching it,
     * it has now gone quiet (it stops with the screen off) and Bluetooth audio is on, the music carries on.
     */
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (interruptedAt == 0L || !Prefs.youTubeHandoff) return
            // Only for a recent interruption (the last hour).
            if (SystemClock.elapsedRealtime() - interruptedAt > 3600_000L) { interruptedAt = 0L; return }
            // Only after watching the YouTube app, not other apps.
            val (youTube, why) = WatchingYouTube.wasWatching(this@MusicService, interruptedAt)
            if (!youTube) {
                VoiceLog.add("Screen off, but you weren't watching YouTube ($why): music stays paused")
                return
            }
            listOf(1_500L, 4_000L, 8_000L).forEach { main.postDelayed({ resumeAfterOtherApp() }, it) }
        }
    }

    private fun resumeAfterOtherApp() {
        val player = playerRef ?: return
        if (interruptedAt == 0L || player.playWhenReady) return
        if (getSystemService(PowerManager::class.java)?.isInteractive != false) return // screen back on
        if (getSystemService(AudioManager::class.java)?.isMusicActive == true) return // the other app still plays
        if (player.mediaItemCount == 0) return
        interruptedAt = 0L
        // Only through the car or earbuds: never out loud from the phone's speaker.
        if (!AudioOut.bluetooth(this)) {
            VoiceLog.add("Screen off and the other app went quiet, but no Bluetooth audio is connected: music stays paused")
            return
        }
        VoiceLog.add("Screen off and the other app went quiet: resuming Drive Tube music")
        player.prepare()
        player.play()
        main.postDelayed({
            if (playerRef?.isPlaying != true) {
                VoiceLog.add("Music didn't start: Android may be holding Drive Tube back. Set Battery to Unrestricted in Settings › Car autoplay")
            }
        }, 5_000)
    }
    private var stallFrom = 0L

    /**
     * Stuck "loading". With a weak or no signal, switch to songs on the phone after 4 s; with a good
     * signal, reconnect after 10 s without progress instead of waiting for the old connection.
     */
    private val stallCheck = object : Runnable {
        override fun run() {
            val p = playerRef ?: return
            if (p.playbackState != Player.STATE_BUFFERING || !p.playWhenReady) return
            if (signalBad() && playFromPhone(p)) return
            if (p.bufferedPosition <= stallFrom + 1_000 && Net.isOnline(this@MusicService)) nudge(p)
            stallFrom = p.bufferedPosition
            main.postDelayed(this, 10_000)
        }
    }

    private fun nudge(p: ExoPlayer) {
        if (nudges++ >= 4) return
        val id = p.currentMediaItem?.mediaId ?: return
        if (MusicCache.availableOffline(id)) return
        p.seekTo(p.currentMediaItemIndex, p.currentPosition) // drops the stuck connection and opens a new one
    }

    /** No signal and nothing on the phone: try again every 15 s while there is any connection. */
    private val signalCheck = object : Runnable {
        override fun run() {
            val p = playerRef ?: return
            if (!waitingForSignal) return
            if (Net.isOnline(this@MusicService)) {
                waitingForSignal = false
                retries = 0
                p.prepare()
                p.play()
            } else {
                main.postDelayed(this, 15_000)
            }
        }
    }

    /** Looks up the next song's stream link now (it can take a few seconds), so it starts without a pause. */
    private fun warmNext(player: Player) {
        val i = player.nextMediaItemIndex
        if (i == C.INDEX_UNSET) return
        val id = player.getMediaItemAt(i).mediaId
        if (id.length != 11 || YouTubeMusic.isLive(id) || MusicCache.availableOffline(id) || Prefs.offlineMode) return
        val app = applicationContext
        bg.execute { runCatching { YouTubeMusic.audio(id, Quality.forStreaming(app)) } }
    }

    /** Network trouble: retry every second for a while. A refused link fails at once (a new one is fetched). */
    private class RetryPolicy : DefaultLoadErrorHandlingPolicy(20) {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val e = info.exception
            if (e is HttpDataSource.InvalidResponseCodeException && e.responseCode in 400..499) return C.TIME_UNSET
            return super.getRetryDelayMsFor(info).let { if (it == C.TIME_UNSET) it else minOf(it, 1_000L) }
        }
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
                player.addMediaItems(more.map { TrackItems.build(it, "Similar songs") })
            }
        }
    }

    /** Puts up to 3 songs from the phone right after [idx]; returns how many. */
    private fun addPhoneSongs(player: Player, idx: Int): Int {
        val n = player.mediaItemCount
        val inQueue = (0 until n).map { player.getMediaItemAt(it).mediaId }.toSet()
        val recentArtists = (maxOf(0, idx - 3)..idx).map { player.getMediaItemAt(it).mediaMetadata.artist?.toString().orEmpty() }
        val songs = Recommender.fromPhone(inQueue, recentArtists, 3)
        if (songs.isNotEmpty()) player.addMediaItems(idx + 1, songs.map { TrackItems.build(it, "Songs on your phone (weak signal)") })
        return songs.size
    }

    /**
     * After switching to phone songs, stay with them for 10 minutes (the speed estimate doesn't update
     * while nothing streams), or for as long as there's no connection at all. Then try streaming again.
     */
    private var phoneUntil = 0L

    /** Still a weak signal while a phone song plays: line up more phone songs, so there's no gap. */
    private fun stayOnPhone(player: Player) {
        val noConnection = Prefs.offlineMode || !Net.isOnline(this)
        if (player.shuffleModeEnabled || (!noConnection && SystemClock.elapsedRealtime() > phoneUntil)) return
        val idx = player.currentMediaItemIndex
        val next = idx + 1
        if (idx == C.INDEX_UNSET || next >= player.mediaItemCount) return
        if (!MusicCache.availableOffline(player.getMediaItemAt(idx).mediaId)) return
        if (MusicCache.availableOffline(player.getMediaItemAt(next).mediaId)) return
        addPhoneSongs(player, idx)
    }

    private fun signalBad(): Boolean = Prefs.offlineMode || !Net.isOnline(this) || Net.isWeak(this)

    private var phoneNoticeAt = 0L
    /** When something new was asked for (a search, a voice request, a list). */
    private var chosenAt = 0L

    /**
     * Weak or no signal and the current song isn't on the phone: play downloaded songs instead, chosen
     * so nothing feels like a repeat (see [Recommender.fromPhone]). The song that got stuck moves
     * after them and plays when it's reached again (by then usually with signal). Returns false when
     * nothing suitable is on the phone.
     */
    private fun playFromPhone(player: Player): Boolean {
        val idx = player.currentMediaItemIndex
        val n = player.mediaItemCount
        if (idx == C.INDEX_UNSET || n == 0) return false
        val stuck = player.getMediaItemAt(idx).mediaId
        // Only songs: a live news stream or a talk keeps waiting for the signal.
        if (stuck.length != 11 || YouTubeMusic.isLive(stuck) || MusicCache.availableOffline(stuck)) return false
        // Something just asked for (news, a podcast, a song) gets half a minute to load before it's replaced.
        if (SystemClock.elapsedRealtime() - chosenAt < 30_000) return false
        // The next song in the queue is already on the phone: just play it first.
        val next = idx + 1
        if (!player.shuffleModeEnabled && next < n && MusicCache.availableOffline(player.getMediaItemAt(next).mediaId)) {
            player.moveMediaItem(idx, next)
            player.seekTo(idx, 0)
            phoneUntil = SystemClock.elapsedRealtime() + 10 * 60_000L
            return true
        }
        val added = addPhoneSongs(player, idx)
        if (added == 0) return false
        VoiceLog.add("Weak signal: switched to $added songs from the phone")
        if (!player.shuffleModeEnabled) player.moveMediaItem(idx, idx + added)
        player.seekTo(if (player.shuffleModeEnabled) idx + 1 else idx, 0)
        val now = SystemClock.elapsedRealtime()
        phoneUntil = now + 10 * 60_000L
        if (now - phoneNoticeAt > 10 * 60_000L) {
            phoneNoticeAt = now
            Toast.makeText(this, "Weak signal: playing songs from your phone", Toast.LENGTH_SHORT).show()
        }
        return true
    }

    /** On Wi-Fi or a good connection, fetch the next few songs completely, for dead zones later. */
    private fun prefetchAhead(player: Player) {
        if (Prefs.offlineMode || !Net.isOnline(this) || Net.isWeak(this)) return
        // On mobile data the player already loads the next song itself; a second copy would only compete.
        if (Net.isMetered(this)) return
        val ahead = 5
        // Only songs after this one: fetching the current song a second time halved its speed.
        val from = player.currentMediaItemIndex + 1
        val ids = (from until minOf(from + ahead, player.mediaItemCount))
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
        // Spoken messages aren't kept: the last music queue stays saved for later.
        if ((0 until count).any { player.getMediaItemAt(it).mediaId.startsWith(Speech.PREFIX) }) return
        val from = (player.currentMediaItemIndex - 50).coerceAtLeast(0)
        val to = (from + 300).coerceAtMost(count)
        val tracks = (from until to).map { TrackItems.toTrack(player.getMediaItemAt(it)) }
        Prefs.saveQueue(tracks, player.currentMediaItemIndex - from, player.currentPosition)
        Prefs.queueSource = TrackItems.from(player.currentMediaItem)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOff) }
        Talk.musicHook = null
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
