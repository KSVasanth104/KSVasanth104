package com.drivetube.app

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowManager

/**
 * Opens a screen while DriveTube is in the background (e.g. Talk, asked for from the car).
 * Since Android 15, "Display over other apps" only allows this while the app has a window showing,
 * so a 1-pixel invisible window is shown for a moment while the screen opens.
 */
object OverlayLaunch {
    private val main = Handler(Looper.getMainLooper())

    fun start(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        main.post {
            val wm = app.getSystemService(WindowManager::class.java)
            val view = View(app)
            val added = Settings.canDrawOverlays(app) && wm != null && runCatching {
                wm.addView(view, WindowManager.LayoutParams(
                    1, 1,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT,
                ))
            }.isSuccess
            main.postDelayed({
                runCatching { app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { VoiceLog.add("Couldn't open the screen: ${it.message}") }
                if (added) main.postDelayed({ runCatching { wm?.removeView(view) } }, 4_000)
            }, if (added) 200L else 0L)
        }
    }
}
