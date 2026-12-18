package com.drivetube.app

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * The YouTube app stops playing when the screen turns off (without YouTube Premium). This notices
 * that and resumes Drive Tube's music, so something keeps playing.
 *
 * YouTube often pauses a split second before Android announces "screen off", so YouTube is watched
 * all the time: what counts is that it was playing right up to the moment the screen went off.
 *
 * Android only lets an app see what other apps are playing through "notification access", so this
 * is a notification listener. It doesn't read or keep any notifications.
 *
 * Two signals, because YouTube doesn't always report its player properly: YouTube's media session,
 * and the phone's audio (any other app's media sound playing, and whether it stopped).
 */
class YouTubeHandoff : NotificationListenerService() {

    companion object {
        private val PACKAGES = setOf("com.google.android.youtube", "com.google.android.apps.youtube.music")
        /** YouTube counts as "playing when the screen went off" if it played this close to it. */
        private const val WINDOW_MS = 4_000L

        fun allowed(ctx: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

        /** Android has started the watcher (access alone isn't enough: it must also connect). */
        @Volatile var connected = false
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private var sessions: MediaSessionManager? = null
    private var registered = false
    private val watched = mutableMapOf<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()

    /** Last time (elapsedRealtime) YouTube was seen playing. */
    private var youTubePlayedAt = 0L
    private var screenOffAt = 0L
    private var handled = true
    private var checks = 0

    private var audio: AudioManager? = null
    /** Another app's media sound is playing (not Drive Tube's), and when it last was. */
    private var otherAudio = false
    private var otherAudioAt = 0L

    private val audioWatch = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            sampleAudio()
            main.postDelayed({ sampleAudio() }, 300)
        }
    }

    private fun ours() = MusicService.playingNow || PlayerBridge.state.playing

    private fun sampleAudio() {
        val now = audio?.isMusicActive == true && !ours()
        if (now || otherAudio) otherAudioAt = SystemClock.elapsedRealtime()
        otherAudio = now
    }

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        watch(list.orEmpty())
        // YouTube's player went away (that also happens when the screen goes off).
        main.postDelayed({ check("YouTube closed its player") }, 500)
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOffAt = SystemClock.elapsedRealtime()
                    handled = false
                    checks = 0
                    if (youTubePlayingNow()) youTubePlayedAt = screenOffAt
                    sampleAudio()
                    if (otherAudio) otherAudioAt = screenOffAt
                    if (recent(youTubePlayedAt) || recent(otherAudioAt)) {
                        VoiceLog.add("Screen off: YouTube played ${ago(youTubePlayedAt)}, other audio ${ago(otherAudioAt)} (YouTube players: ${watched.size})")
                    }
                    // YouTube takes a moment to pause; with Premium it keeps playing, so check twice.
                    main.postDelayed({ check("screen off") }, 1_500)
                    main.postDelayed({ check("screen off") }, 4_000)
                }
                Intent.ACTION_SCREEN_ON -> handled = true
            }
        }
    }

    private fun recent(at: Long) = screenOffAt != 0L && at >= screenOffAt - WINDOW_MS
    private fun ago(at: Long) = if (at == 0L) "never" else "${(screenOffAt - at).coerceAtLeast(0) / 1000.0}s before"

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        audio = getSystemService(AudioManager::class.java)
        runCatching { audio?.registerAudioPlaybackCallback(audioWatch, main) }
        val sm = getSystemService(MediaSessionManager::class.java)
        sessions = sm
        val me = ComponentName(this, YouTubeHandoff::class.java)
        runCatching {
            sm?.addOnActiveSessionsChangedListener(sessionsChanged, me, main)
            watch(sm?.getActiveSessions(me).orEmpty())
        }.onFailure { VoiceLog.add("Can't see YouTube: ${it.message}") }
        if (!registered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            ContextCompat.registerReceiver(this, screen, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        }
    }

    override fun onListenerDisconnected() {
        connected = false
        stopWatching()
        super.onListenerDisconnected()
    }

    /** Follows every YouTube player, noting when it plays and when it stops. */
    private fun watch(list: List<MediaController>) {
        val youTube = list.filter { it.packageName in PACKAGES }
        val tokens = youTube.map { it.sessionToken }.toSet()
        // Players that went away.
        watched.keys.filter { it !in tokens }.forEach { t ->
            watched.remove(t)?.let { (c, cb) -> runCatching { c.unregisterCallback(cb) } }
        }
        for (c in youTube) {
            if (c.sessionToken in watched) continue
            val cb = object : MediaController.Callback() {
                private var playing = c.playbackState?.state == PlaybackState.STATE_PLAYING

                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    val now = state?.state == PlaybackState.STATE_PLAYING
                    if (now || playing) youTubePlayedAt = SystemClock.elapsedRealtime()
                    if (playing && !now) main.postDelayed({ check("YouTube paused") }, 500)
                    playing = now
                }

                override fun onSessionDestroyed() {
                    if (playing) youTubePlayedAt = SystemClock.elapsedRealtime()
                    main.postDelayed({ check("YouTube closed") }, 500)
                }
            }
            c.registerCallback(cb, main)
            watched[c.sessionToken] = c to cb
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING) youTubePlayedAt = SystemClock.elapsedRealtime()
        }
    }

    private fun youTubePlayingNow(): Boolean =
        watched.values.any { (c, _) -> c.playbackState?.state == PlaybackState.STATE_PLAYING }

    /**
     * The screen is off, and YouTube (or another app's sound) was playing right up to then but has
     * stopped: play the music.
     */
    private fun check(why: String) {
        if (handled || !Prefs.youTubeHandoff) return
        if (getSystemService(PowerManager::class.java)?.isInteractive != false) return // screen is on
        if (!recent(youTubePlayedAt) && !recent(otherAudioAt)) return // nothing was playing
        // Still sound (YouTube Premium, or a video app that keeps playing): leave it. YouTube's player
        // sometimes still says "playing" after it went quiet, so the sound decides.
        val sound = audio?.isMusicActive
        if (sound == true || (sound == null && youTubePlayingNow())) {
            if (++checks == 2) VoiceLog.add("Screen off: still playing (YouTube Premium?), not resuming")
            return
        }
        handled = true
        VoiceLog.add("YouTube app stopped with the screen off ($why): resuming Drive Tube music")
        MusicPlayer.whenReady(applicationContext) { c ->
            if (c.isPlaying) return@whenReady
            when {
                c.mediaItemCount > 0 -> { c.prepare(); c.play() }
                MusicPlayer.restoreAndPlay(applicationContext) -> {}
                else -> MusicPlayer.shuffleEverything(applicationContext)
            }
            main.postDelayed({
                if (!MusicService.playingNow) {
                    VoiceLog.add("Music didn't start: Android may be holding Drive Tube back. Set Battery to Unrestricted in Settings › Car autoplay")
                }
            }, 5_000)
        }
    }

    private fun stopWatching() {
        runCatching { sessions?.removeOnActiveSessionsChangedListener(sessionsChanged) }
        runCatching { audio?.unregisterAudioPlaybackCallback(audioWatch) }
        watched.values.forEach { (c, cb) -> runCatching { c.unregisterCallback(cb) } }
        watched.clear()
        if (registered) {
            runCatching { unregisterReceiver(screen) }
            registered = false
        }
    }

    override fun onDestroy() {
        connected = false
        stopWatching()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
