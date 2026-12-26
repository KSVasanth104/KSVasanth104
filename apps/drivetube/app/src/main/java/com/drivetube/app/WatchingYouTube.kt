package com.drivetube.app

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process

/** Was the YouTube app what you were looking at when the screen went off? */
object WatchingYouTube {
    val PACKAGES = setOf("com.google.android.youtube", "com.google.android.apps.youtube.music")

    /** Android's "Usage access" for Drive Tube: shows which app is in front (works for Shorts too). */
    fun usageAllowed(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** The app that was last brought to the front (not Drive Tube), or null if unknown. */
    fun frontApp(ctx: Context): String? {
        if (!usageAllowed(ctx)) return null
        val usm = ctx.getSystemService(UsageStatsManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        return runCatching {
            val events = usm.queryEvents(now - 60 * 60_000L, now + 1_000L)
            val e = UsageEvents.Event()
            var last: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                // 1 = an app's screen came to the front (ACTIVITY_RESUMED / MOVE_TO_FOREGROUND).
                if (e.eventType == 1 && e.packageName != ctx.packageName) last = e.packageName
            }
            last
        }.getOrNull()
    }

    /**
     * YouTube was in front when the screen went off (Usage access), or, without it, YouTube was seen
     * playing since [sinceElapsed] (Notification access).
     */
    fun wasWatching(ctx: Context, sinceElapsed: Long): Pair<Boolean, String> {
        frontApp(ctx)?.let { app ->
            return (app in PACKAGES) to "the app in front was $app"
        }
        val seen = YouTubeHandoff.seenPlayingAt
        if (seen != 0L && seen >= sinceElapsed - 5_000L) return true to "YouTube was seen playing"
        return false to if (usageAllowed(ctx) || YouTubeHandoff.allowed(ctx)) "YouTube wasn't seen"
        else "can't tell which app it was: allow Usage access in Settings › YouTube app with the screen off"
    }
}
