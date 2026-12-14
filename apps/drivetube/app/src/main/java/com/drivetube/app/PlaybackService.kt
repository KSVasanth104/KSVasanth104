package com.drivetube.app

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Keeps the app alive while playing (screen off / app in background) and publishes a media
 * session, so the lock screen, the car's display and its steering-wheel buttons all work.
 */
class PlaybackService : Service() {

    companion object {
        const val CHANNEL_ID = "playback"
        private const val TAG = "PlaybackService"
        private const val NOTIF_ID = 7
        private const val ACTION_PLAY_PAUSE = "com.drivetube.app.action.PLAY_PAUSE"
        private const val ACTION_NEXT = "com.drivetube.app.action.NEXT"
        private const val ACTION_PREV = "com.drivetube.app.action.PREV"
        private const val ACTION_CLOSE = "com.drivetube.app.action.CLOSE"

        @Volatile
        var running = false
            private set

        fun start(ctx: Context) {
            if (running) return
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, PlaybackService::class.java))
            } catch (e: Exception) {
                // Android 12+ may refuse while the app is in the background.
                Log.w(TAG, "Could not start playback service", e)
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, PlaybackService::class.java))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var session: MediaSessionCompat
    private var wakeLock: PowerManager.WakeLock? = null
    private var artUrl: String? = null
    private var art: Bitmap? = null
    private var lastMetaKey: String? = null
    private var current = PlayerState()

    private val listener: (PlayerState) -> Unit = { onState(it) }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            // Headphones unplugged / car disconnected: pause like a music app would.
            if (i.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) PlayerBridge.pause()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private val steerHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var steerPending: Runnable? = null
    private var steerForward = false

    /** The steering wheel's ^ / v: one press jumps 10 s, two quick presses change the video. */
    private fun steer(forward: Boolean) {
        val skip = { if (forward) PlayerBridge.next() else PlayerBridge.previous() }
        val s = PlayerBridge.state
        val jump = Prefs.steerButtons == "jump" && s.duration > 0 && !s.isAd
        VoiceLog.add("Steering ${if (forward) "next" else "previous"} (browser video): ${if (jump) "jump 10 s" else "skip"}")
        if (!jump) { skip(); return }
        val waiting = steerPending
        if (waiting != null && steerForward == forward) {
            steerHandler.removeCallbacks(waiting)
            steerPending = null
            skip()
            return
        }
        waiting?.let { steerHandler.removeCallbacks(it); it.run() }
        val r = Runnable {
            steerPending = null
            val now = PlayerBridge.state
            val target = now.position + if (forward) 10.0 else -10.0
            if (forward && target >= now.duration - 1) skip() else PlayerBridge.seekTo(target)
        }
        steerPending = r
        steerForward = forward
        steerHandler.postDelayed(r, 450)
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        session = MediaSessionCompat(this, "DriveTube").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = PlayerBridge.play()
                override fun onPause() = PlayerBridge.pause()
                // From the car or a Bluetooth button: jump 10 s; twice quickly for the next / previous video.
                override fun onSkipToNext() = steer(true)
                override fun onSkipToPrevious() = steer(false)
                override fun onSeekTo(pos: Long) = PlayerBridge.seekTo(pos / 1000.0)
                override fun onStop() {
                    PlayerBridge.pause()
                    stopSelf()
                }
            })
            setSessionActivity(contentIntent())
            isActive = true
        }
        current = PlayerBridge.state
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(current), type)
        applyState(current)
        PlayerBridge.addListener(listener)
        ContextCompat.registerReceiver(
            this, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> PlayerBridge.toggle()
            ACTION_NEXT -> PlayerBridge.next()
            ACTION_PREV -> PlayerBridge.previous()
            ACTION_CLOSE -> {
                PlayerBridge.pause()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        PlayerBridge.pause()
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        PlayerBridge.removeListener(listener)
        try {
            unregisterReceiver(noisyReceiver)
        } catch (_: Exception) {
        }
        setWakeLock(false)
        session.isActive = false
        session.release()
        super.onDestroy()
    }

    private fun onState(s: PlayerState) {
        current = s
        applyState(s)
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(s))
    }

    private fun applyState(s: PlayerState) {
        val code = if (s.playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_SEEK_TO or
                        PlaybackStateCompat.ACTION_STOP
                )
                .setState(code, (s.position * 1000).toLong(), if (s.playing) 1f else 0f)
                .build()
        )
        pushMetadata(s, force = false)
        setWakeLock(s.playing)
        loadArtwork(s)
    }

    private fun title(s: PlayerState) = when {
        s.isAd -> "Skipping ad…"
        s.title.isNotBlank() -> s.title
        else -> getString(R.string.app_name)
    }

    private fun artist(s: PlayerState) = s.artist.ifBlank { if (MediaUrls.isYouTube(s.url)) "YouTube" else "" }

    private fun pushMetadata(s: PlayerState, force: Boolean) {
        val key = "${title(s)}|${artist(s)}|${s.duration.toLong()}|${art?.hashCode()}"
        if (!force && key == lastMetaKey) return
        lastMetaKey = key
        val b = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title(s))
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist(s))
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, (s.duration * 1000).toLong())
        art?.let { b.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it) }
        session.setMetadata(b.build())
    }

    private fun loadArtwork(s: PlayerState) {
        val url = s.artwork ?: MediaUrls.thumbnail(s.url) ?: return
        if (url == artUrl) return
        artUrl = url
        art = null
        thread(name = "artwork", isDaemon = true) {
            val bmp = try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 10_000
                conn.inputStream.use { BitmapFactory.decodeStream(it) }?.let { scale(it) }
            } catch (_: Exception) {
                null
            }
            main.post {
                if (running && artUrl == url && bmp != null) {
                    art = bmp
                    pushMetadata(current, force = true)
                    getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(current))
                }
            }
        }
    }

    private fun scale(b: Bitmap): Bitmap {
        val max = 512
        if (b.width <= max && b.height <= max) return b
        val ratio = minOf(max.toFloat() / b.width, max.toFloat() / b.height)
        return Bitmap.createScaledBitmap(b, (b.width * ratio).toInt(), (b.height * ratio).toInt(), true)
    }

    private fun setWakeLock(on: Boolean) {
        if (on) {
            val wl = wakeLock ?: (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DriveTube:playback")
                .also {
                    it.setReferenceCounted(false)
                    wakeLock = it
                }
            wl.acquire(4 * 60 * 60 * 1000L)
        } else {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
    }

    private fun contentIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun action(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, PlaybackService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun buildNotification(s: PlayerState): Notification {
        val playPause = if (s.playing) {
            NotificationCompat.Action(R.drawable.ic_pause, "Pause", action(ACTION_PLAY_PAUSE, 1))
        } else {
            NotificationCompat.Action(R.drawable.ic_play, "Play", action(ACTION_PLAY_PAUSE, 1))
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle(title(s))
            .setContentText(artist(s))
            .setLargeIcon(art)
            .setContentIntent(contentIntent())
            .setDeleteIntent(action(ACTION_CLOSE, 4))
            .setOngoing(s.playing)
            .setSilent(true)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(R.drawable.ic_prev, "Previous", action(ACTION_PREV, 2))
            .addAction(playPause)
            .addAction(R.drawable.ic_next, "Next", action(ACTION_NEXT, 3))
            .addAction(R.drawable.ic_close, "Close", action(ACTION_CLOSE, 4))
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }
}
