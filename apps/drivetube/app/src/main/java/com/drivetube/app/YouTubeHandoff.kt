package com.drivetube.app

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * The YouTube app stops playing when the screen turns off (without YouTube Premium). This notices
 * that and carries on the same video in Drive Tube, as audio, from where it stopped.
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

    /** What the YouTube app was playing, and where, at one moment. */
    private class Playing(val title: String, val channel: String, val durationMs: Long, val positionMs: Long, val at: Long)

    private val main = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()
    private var sessions: MediaSessionManager? = null
    private var registered = false

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!Prefs.youTubeHandoff) return
            val yt = youTube() ?: return
            val now = snapshot(yt) ?: return // not playing
            // YouTube pauses a moment after the screen goes off; with Premium it keeps playing, so leave it.
            main.postDelayed({ takeOver(yt, now) }, 1_500)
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

    private fun snapshot(c: MediaController): Playing? {
        val state = c.playbackState ?: return null
        if (state.state != PlaybackState.STATE_PLAYING) return null
        val meta = c.metadata ?: return null
        val title = meta.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() } ?: return null
        val channel = meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: ""
        val now = SystemClock.elapsedRealtime()
        val pos = state.position + ((now - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
        return Playing(title, channel, meta.getLong(MediaMetadata.METADATA_KEY_DURATION), pos.coerceAtLeast(0), now)
    }

    private fun takeOver(yt: MediaController, was: Playing) {
        if (yt.playbackState?.state == PlaybackState.STATE_PLAYING) return // YouTube Premium: still playing
        // Carry on from where YouTube stopped: the screen went off at was.at, YouTube paused just after.
        val stoppedAt = yt.playbackState?.position?.takeIf { it > 0 } ?: was.positionMs
        VoiceLog.add("YouTube app paused with the screen off: continuing \"${was.title}\" in Drive Tube")
        bg.execute {
            val found = runCatching { YouTubeMusic.searchVideos("${was.title} ${was.channel}".trim()).items.map { it.track } }
                .getOrDefault(emptyList())
            val pick = best(found, was)
            if (pick == null) {
                VoiceLog.add("Couldn't find \"${was.title}\" to continue it")
                return@execute
            }
            val more = runCatching { YouTubeMusic.related(pick.id) }.getOrDefault(emptyList())
                .filter { it.id != pick.id }.take(20)
            main.post {
                MusicPlayer.playTracks(applicationContext, listOf(pick) + more, startIndex = 0,
                    positionMs = (stoppedAt - 2_000).coerceAtLeast(0))
            }
        }
    }

    /** The same video: same title (or close) and, when known, the same length. */
    private fun best(found: List<Track>, was: Playing): Track? {
        fun words(s: String) = VoiceCommands.normalize(s).split(" ").filter { it.length >= 2 }.toSet()
        val want = words(was.title)
        val seconds = was.durationMs / 1000
        return found.take(10).maxByOrNull { t ->
            val have = words(t.title)
            val overlap = if (want.isEmpty()) 0.0 else want.count { it in have }.toDouble() / want.size
            val sameLength = seconds > 0 && t.duration > 0 && abs(t.duration - seconds) <= 3
            val sameChannel = was.channel.isNotBlank() && t.artist.equals(was.channel.removeSuffix(" - Topic"), ignoreCase = true)
            overlap + (if (sameLength) 1.0 else 0.0) + (if (sameChannel) 0.5 else 0.0)
        }?.takeIf { t ->
            // Not a stranger's video: at least half the title words, or the same length and channel.
            val have = words(t.title)
            want.isEmpty() || want.count { it in have } * 2 >= want.size ||
                (seconds > 0 && abs(t.duration - seconds) <= 3)
        }
    }

    override fun onDestroy() {
        if (registered) runCatching { unregisterReceiver(screenOff) }
        registered = false
        bg.shutdown()
        super.onDestroy()
    }
}
