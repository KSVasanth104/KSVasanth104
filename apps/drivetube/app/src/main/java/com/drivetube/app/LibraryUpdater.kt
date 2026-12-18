package com.drivetube.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/** Keeps the auto-updating collections (New releases, decades, …) fresh. */
object LibraryUpdater {
    const val CHANNEL_ID = "library"
    const val MAX_OFFLINE = 60
    private const val PERIODIC = "library_update"

    @Volatile
    var running = false
        internal set

    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        if (!Prefs.autoUpdate) {
            wm.cancelUniqueWork(PERIODIC)
            return
        }
        val req = PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS)
            .setConstraints(networkConstraints(Prefs.updateWifiOnly))
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /** Refreshes one collection (or all when [collectionId] is null) right away. */
    fun refreshNow(ctx: Context, collectionId: String? = null) {
        val req = OneTimeWorkRequestBuilder<UpdateWorker>()
            .setInputData(workDataOf("id" to collectionId))
            .setConstraints(networkConstraints(false))
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("refresh_${collectionId ?: "all"}", ExistingWorkPolicy.REPLACE, req)
    }

    /** First start: fill the collections that were never loaded. */
    fun fillEmpty(ctx: Context) {
        MusicStore.collections().filter { it.smart && it.updatedAt == 0L }.forEach { refreshNow(ctx, it.id) }
    }

    /** Refreshes the auto-updating collections; returns (collection name, new songs). Blocking. */
    fun updateCollections(ctx: Context, only: String?, stopped: () -> Boolean = { false }): List<Pair<String, Int>> {
        val report = mutableListOf<Pair<String, Int>>()
        running = true
        MusicStore.notifyChanged()
        try {
            for (c in MusicStore.collections()) {
                if (stopped()) break
                val query = c.query ?: continue
                if (!c.smart || (only != null && c.id != only)) continue
                try {
                    val tracks = when {
                        query == MusicStore.FOR_YOU_QUERY -> Recommender.forYou()
                        query.startsWith(MusicStore.YEAR_HITS_PREFIX) ->
                            Recommender.yearHits(query.removePrefix(MusicStore.YEAR_HITS_PREFIX), stopped)
                        else -> Recommender.collection(MusicStore.searchText(query), c.trackIds)
                    }
                    if (tracks.isEmpty()) continue
                    val fresh = MusicStore.updateCollection(c.id, tracks)
                    if (fresh.isNotEmpty()) report += c.name to fresh.size
                    if (c.keepOffline) Downloads.enqueueAll(ctx, tracks.take(MAX_OFFLINE), auto = true)
                } catch (e: Exception) {
                    Log.w("UpdateWorker", "Could not update ${c.name}", e)
                }
            }
        } finally {
            running = false
            MusicStore.notifyChanged()
        }
        return report
    }

    fun notifyNew(ctx: Context, report: List<Pair<String, Int>>) {
        val total = report.sumOf { it.second }
        val text = report.joinToString(" · ") { (name, n) -> "$n new in $name" }
        val pi = PendingIntent.getActivity(
            ctx, 3, Intent(ctx, MusicActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, LibraryUpdater.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle("$total new songs in your library")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(77, n)
    }

    private fun networkConstraints(wifiOnly: Boolean) = Constraints.Builder()
        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .build()
}

class UpdateWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        val only = inputData.getString("id")
        val report = LibraryUpdater.updateCollections(applicationContext, only) { isStopped }
        if (report.isNotEmpty() && Prefs.notifyNew && only == null) LibraryUpdater.notifyNew(applicationContext, report)
        if (only == null) AppUpdate.checkInBackground(applicationContext)
        return Result.success()
    }


}
