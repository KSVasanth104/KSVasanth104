package com.drivetube.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class DriveTubeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        AdBlocker.load(this)
        createChannels()
        PlayerBridge.addListener(StateRecorder::onState)
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(PlaybackService.CHANNEL_ID, "Now playing", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Playback controls"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CarAutoplay.CHANNEL_ID, "Car connected", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Shown when your car connects and the app can't open by itself"
            }
        )
    }
}
