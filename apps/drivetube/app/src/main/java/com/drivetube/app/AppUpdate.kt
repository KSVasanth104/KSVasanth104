package com.drivetube.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.pm.PackageInfoCompat
import okhttp3.Request
import org.json.JSONObject

/**
 * Tells you when a newer DriveTube is on the download link. Android doesn't let an app that isn't
 * from the Play Store update itself, so a tap opens the download and you confirm Install.
 */
object AppUpdate {
    const val CHANNEL_ID = "app_update"
    const val APK_URL = "https://github.com/KSVasanth104/KSVasanth104/releases/download/drivetube-latest/DriveTube.apk"
    private const val RELEASE_API = "https://api.github.com/repos/KSVasanth104/KSVasanth104/releases/tags/drivetube-latest"
    private const val CHECK_EVERY = 12 * 3600_000L

    fun installedBuild(ctx: Context): Long = try {
        PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(ctx.packageName, 0))
    } catch (_: Exception) {
        0
    }

    fun installedName(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (_: Exception) {
        "?"
    }

    /** Build number of the APK on the download link, or null if it can't be read. Blocking. */
    fun latestBuild(): Long? = try {
        val req = Request.Builder().url(RELEASE_API).header("Accept", "application/vnd.github+json").build()
        Net.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@use null
            val body = JSONObject(r.body?.string() ?: "{}").optString("body")
            Regex("versionCode (\\d+)").find(body)?.groupValues?.get(1)?.toLongOrNull()
        }
    } catch (e: Exception) {
        Log.w("AppUpdate", "check failed", e)
        null
    }

    /** Checks at most every 12 hours (background thread) and notifies once per new build. */
    fun checkInBackground(ctx: Context) {
        val app = ctx.applicationContext
        if (System.currentTimeMillis() - Prefs.lastUpdateCheck < CHECK_EVERY) return
        Thread { check(app) }.start()
    }

    /** Blocking. Returns the newer build number, or null when up to date / unknown. */
    fun check(ctx: Context): Long? {
        val latest = latestBuild() ?: return null
        Prefs.lastUpdateCheck = System.currentTimeMillis()
        if (latest <= installedBuild(ctx)) return null
        if (Prefs.updateNotified != latest) {
            Prefs.updateNotified = latest
            notify(ctx)
        }
        return latest
    }

    fun download(ctx: Context) {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(APK_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun notify(ctx: Context) {
        val pi = PendingIntent.getActivity(
            ctx, 9, Intent(Intent.ACTION_VIEW, Uri.parse(APK_URL)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle("DriveTube update available")
            .setContentText("Tap to download, then open it and tap Install. Your music and settings stay.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "Tap to download, then open it and tap Install. Your music, downloads and settings stay."
            ))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(88, n)
        } catch (_: SecurityException) {
        }
    }
}
