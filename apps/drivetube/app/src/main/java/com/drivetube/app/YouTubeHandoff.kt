package com.drivetube.app

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
 */
class YouTubeHandoff : NotificationListenerService() {

    companion object {
        private val PACKAGES = setOf("com.google.android.youtube", "com.google.android.apps.youtube.music")
        /** YouTube counts as "playing when the screen went off" if it played this close to it. */
        private const val WINDOW_MS = 4_000L

        /** Last time (elapsedRealtime) YouTube was seen playing, for the music service. */
        @Volatile var seenPlayingAt = 0L

        fun allowed(ctx: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
    }

    private val main = Handler(Looper.getMainLooper())
    private var sessions: MediaSessionManager? = null
    private var registered = false
    private val watched = mutableMapOf<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()

    /** Last time (elapsedRealtime) YouTube was seen playing. */
    private var youTubePlayedAt = 0L
        set(v) { field = v; seenPlayingAt = v }
    private var screenOffAt = 0L
    private var handled = true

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
                    if (youTubePlayingNow()) youTubePlayedAt = screenOffAt
                    // YouTube takes a moment to pause; with Premium it keeps playing, so check twice.
                    main.postDelayed({ check("screen off") }, 1_500)
                    main.postDelayed({ check("screen off") }, 4_000)
                }
                Intent.ACTION_SCREEN_ON -> handled = true
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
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

    /** The screen is off, and YouTube was playing right up to then but has stopped: play the music. */
    private fun check(why: String) {
        if (handled || !Prefs.youTubeHandoff) return
        if (getSystemService(PowerManager::class.java)?.isInteractive != false) return // screen is on
        if (screenOffAt == 0L || youTubePlayedAt < screenOffAt - WINDOW_MS) return // YouTube wasn't playing
        if (youTubePlayingNow()) return // YouTube Premium: still playing
        handled = true
        if (!AudioOut.bluetooth(this)) {
            VoiceLog.add("YouTube app stopped with the screen off, but no Bluetooth audio is connected: music stays paused")
            return
        }
        VoiceLog.add("YouTube app stopped with the screen off ($why): resuming Drive Tube music")
        MusicPlayer.whenReady(applicationContext) { c ->
            if (c.isPlaying) return@whenReady
            when {
                c.mediaItemCount > 0 -> { c.prepare(); c.play() }
                MusicPlayer.restoreAndPlay(applicationContext) -> {}
                else -> MusicPlayer.shuffleEverything(applicationContext)
            }
            main.postDelayed({
                if (!MusicPlayer.isPlaying) {
                    VoiceLog.add("Music didn't start: Android may be holding Drive Tube back. Set Battery to Unrestricted in Settings › Car autoplay")
                }
            }, 5_000)
        }
    }

    private fun stopWatching() {
        runCatching { sessions?.removeOnActiveSessionsChangedListener(sessionsChanged) }
        watched.values.forEach { (c, cb) -> runCatching { c.unregisterCallback(cb) } }
        watched.clear()
        if (registered) {
            runCatching { unregisterReceiver(screen) }
            registered = false
        }
    }

    override fun onDestroy() {
        stopWatching()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
