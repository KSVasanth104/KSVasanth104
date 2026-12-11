package com.drivetube.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat

/** What happens when the car's Bluetooth connects. */
object CarAutoplay {
    const val EXTRA_CAR = "com.drivetube.app.extra.CAR_AUTOPLAY"
    const val CHANNEL_ID = "car"
    private const val NOTIF_ID = 42

    fun onCarConnected(ctx: Context, force: Boolean = false) {
        if (!force) {
            if (!Prefs.autoplayEnabled) return
            // Cars often send several connect events in a row.
            val now = System.currentTimeMillis()
            if (now - Prefs.lastTrigger < 30_000) return
            Prefs.lastTrigger = now
        }

        val intent = Intent(ctx, MusicActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_CAR, true)

        // Android only lets an app open itself from the background if it may "display over other apps".
        if (force || Settings.canDrawOverlays(ctx)) {
            try {
                ctx.startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
        // Can't open: if something is loaded, try to just press play (works when battery use is unrestricted).
        val c = MusicPlayer.controller
        if (Prefs.lastSource == "music" && c != null && c.mediaItemCount > 0) {
            c.play()
            return
        }
        if (PlayerBridge.webView != null && PlayerBridge.state.hasMedia && MediaUrls.isMedia(PlayerBridge.state.url)) {
            PlayerBridge.play()
            PlaybackService.start(ctx)
            return
        }
        showTapToPlay(ctx, intent)
    }

    private fun showTapToPlay(ctx: Context, intent: Intent) {
        val pi = PendingIntent.getActivity(
            ctx, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = Prefs.lastTitle ?: "your music"
        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle("Car connected")
            .setContentText("Tap to play $title")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
    }
}
