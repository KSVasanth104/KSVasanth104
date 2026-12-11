package com.drivetube.app

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Overnight on Wi-Fi while charging: refresh the library, download tomorrow's music, back up to
 * Google Drive, free space from old auto-saved songs, and check for an app update.
 */
object NightPrep {
    private const val WORK = "night_prep"
    private const val SONG_BYTES = 4L * 1024 * 1024 // a 4-minute song in normal quality
    private const val DAY = 24 * 3600_000L

    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        if (!Prefs.nightPrep) {
            wm.cancelUniqueWork(WORK)
            return
        }
        // Wi-Fi + charging + not in use: in practice, at night.
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresCharging(true)
            .setRequiresDeviceIdle(true)
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()
        val req = PeriodicWorkRequestBuilder<NightWorker>(20, TimeUnit.HOURS).setConstraints(constraints).build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /** "Run it now": only needs Wi-Fi. */
    fun runNow(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<NightWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .addTag("night_now")
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("${WORK}_now", ExistingWorkPolicy.KEEP, req)
    }

    fun run(ctx: Context, stopped: () -> Boolean) {
        // 1. Fresh song lists first, so tonight's downloads are the newest songs.
        val report = LibraryUpdater.updateCollections(ctx, null, stopped)
        if (report.isNotEmpty() && Prefs.notifyNew) LibraryUpdater.notifyNew(ctx, report)

        // 2. What to have on the phone tomorrow, most wanted first.
        val picks = LinkedHashMap<String, Track>()
        fun add(list: List<Track>, n: Int) = list.filterNot { Taste.disliked(it.id) }.take(n).forEach { picks.putIfAbsent(it.id, it) }
        add(MusicStore.tracksOf(MusicStore.LIKED), 500)
        add(MusicStore.tracksOf("foryou"), 30)
        add(MusicStore.tracksOf("new"), 25)
        add(MusicStore.tracksOf("trending"), 25)
        MusicStore.collections().filter { it.smart && it.id.startsWith("mood_") }.forEach { add(MusicStore.tracksOf(it.id), 12) }
        MusicStore.collections().filter { it.smart && !it.id.startsWith("mood_") }.forEach { add(MusicStore.tracksOf(it.id), 8) }

        // 3. Make room: auto-saved songs you haven't played for a month (they stay in Drive).
        val freed = if (Prefs.autoCleanup) cleanUp(ctx, picks.keys) else 0L

        // 4. Download as many as fit in the space you allowed.
        val limit = Prefs.nightLimitMb * 1024L * 1024
        val room = ((limit - MusicStore.downloadedBytes()) / SONG_BYTES).toInt().coerceAtLeast(0)
        val todo = picks.values.filter { MusicStore.downloadPath(it.id) == null }.take(room)
        Downloads.enqueueAll(ctx, todo, auto = true)

        // 5. Back up to Google Drive and look for an app update.
        DriveSync.sync(ctx)
        AppUpdate.check(ctx)

        val parts = mutableListOf("${todo.size} songs downloading")
        if (freed > 0) parts += Formatter.formatShortFileSize(ctx, freed) + " freed"
        report.sumOf { it.second }.takeIf { it > 0 }?.let { parts += "$it new in your library" }
        Prefs.nightSummary = "Last run " + DateUtils.formatDateTime(
            ctx, System.currentTimeMillis(), DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH,
        ) + ": " + parts.joinToString(", ")
    }

    /** Removes songs the app saved by itself that you haven't touched in 30 days. */
    private fun cleanUp(ctx: Context, keep: Set<String>): Long {
        val now = System.currentTimeMillis()
        val protected = HashSet(keep)
        protected += MusicStore.tracksOf(MusicStore.LIKED).map { it.id }
        MusicStore.collections().filter { it.keepOffline }
            .forEach { c -> protected += MusicStore.tracksOf(c.id).take(LibraryUpdater.MAX_OFFLINE).map { it.id } }
        var freed = 0L
        for (t in MusicStore.tracksOf(MusicStore.DOWNLOADS)) {
            val id = t.id
            if (!MusicStore.isAuto(id) || id in protected) continue
            val path = MusicStore.downloadPath(id) ?: continue
            val file = File(path)
            val lastUse = maxOf(Taste.lastPlayed(id), file.lastModified())
            if (now - lastUse < 30 * DAY) continue
            if (Prefs.driveSync && !MusicStore.isOnDrive(id)) continue // not backed up yet
            freed += file.length()
            Downloads.remove(ctx, id)
        }
        return freed
    }
}

class NightWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        if (!Prefs.nightPrep && tags.none { it.contains("now") }) return Result.success()
        return try {
            NightPrep.run(applicationContext) { isStopped }
            Result.success()
        } catch (e: Exception) {
            Log.w("NightWorker", "night prep failed", e)
            Result.success() // try again tomorrow night
        }
    }
}
