package com.drivetube.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class DriveTubeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        VoiceLog.init(this)
        Net.init(this)
        MusicStore.init(this)
        Taste.init(this)
        MusicCache.init(this)
        Speech.init(this)
        YouTubeMusic.init()
        AdBlocker.load(this)
        createChannels()
        PlayerBridge.addListener(StateRecorder::onState)
        LibraryUpdater.schedule(this)
        NightPrep.schedule(this)
        // After an update Android doesn't always reconnect the YouTube watcher by itself.
        if (YouTubeHandoff.allowed(this)) runCatching {
            android.service.notification.NotificationListenerService.requestRebind(
                android.content.ComponentName(this, YouTubeHandoff::class.java)
            )
        }
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(PlaybackService.CHANNEL_ID, "Now playing (browser)", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Playback controls for videos in the browser"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CarAutoplay.CHANNEL_ID, "Car connected", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Shown when your car connects and the app can't open by itself"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(LibraryUpdater.CHANNEL_ID, "New music", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "New releases added to your library"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(TalkService.CHANNEL_ID, "Talk with Gemini", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while Gemini is listening"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(AppUpdate.CHANNEL_ID, "App updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When a newer DriveTube is ready to install"
            }
        )
    }
}
