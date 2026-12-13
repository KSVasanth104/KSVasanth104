package com.drivetube.app

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * The YouTube app stops playing when the screen turns off (without YouTube Premium). This notices
 * that and resumes Drive Tube's music, so something keeps playing.
 *
 * Android only lets an app see what other apps are playing through "notification access", so this
 * is a notification listener. It doesn't read or keep any notifications.
 */
class YouTubeHandoff : NotificationListenerService() {

    companion object {
        private val PACKAGES = setOf("com.google.android.youtube", "com.google.android.apps.youtube.music")

        fun allowed(ctx: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
    }

    private val main = Handler(Looper.getMainLooper())
    private var sessions: MediaSessionManager? = null
    private var registered = false

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!Prefs.youTubeHandoff) return
            val yt = youTube() ?: return // YouTube wasn't playing
            // YouTube pauses a moment after the screen goes off; with Premium it keeps playing, so leave it.
            main.postDelayed({ resumeMusic(yt) }, 1_500)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        sessions = getSystemService(MediaSessionManager::class.java)
        if (!registered) {
            ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        }
    }

    override fun onListenerDisconnected() {
        if (registered) {
            runCatching { unregisterReceiver(screenOff) }
            registered = false
        }
        super.onListenerDisconnected()
    }

    private fun youTube(): MediaController? = runCatching {
        sessions?.getActiveSessions(ComponentName(this, YouTubeHandoff::class.java))
            ?.firstOrNull { it.packageName in PACKAGES && it.playbackState?.state == PlaybackState.STATE_PLAYING }
    }.getOrNull()

    /** YouTube stopped because the screen went off: carry on with Drive Tube's music. */
    private fun resumeMusic(yt: MediaController) {
        if (yt.playbackState?.state == PlaybackState.STATE_PLAYING) return // YouTube Premium: still playing
        VoiceLog.add("YouTube app stopped with the screen off: resuming Drive Tube music")
        MusicPlayer.whenReady(applicationContext) { c ->
            if (c.isPlaying) return@whenReady
            when {
                c.mediaItemCount > 0 -> { c.prepare(); c.play() }
                MusicPlayer.restoreAndPlay(applicationContext) -> {}
                else -> MusicPlayer.shuffleEverything(applicationContext)
            }
        }
    }

    override fun onDestroy() {
        if (registered) runCatching { unregisterReceiver(screenOff) }
        registered = false
        super.onDestroy()
    }
}
