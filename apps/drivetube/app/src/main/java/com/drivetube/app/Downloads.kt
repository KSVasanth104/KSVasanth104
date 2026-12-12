package com.drivetube.app

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Saves songs to the phone for offline listening (Wi-Fi only by default). */
object Downloads {
    private val pending: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun isPending(id: String) = id in pending

    /** [auto]: saved by the app on its own (may be cleaned up later), not by you. */
    fun enqueue(ctx: Context, track: Track, auto: Boolean = false) {
        if (!auto) MusicStore.setAuto(track.id, false) // you asked for it: keep it
        if (MusicStore.downloadPath(track.id) != null || track.id in pending) return
        MusicStore.putTracks(listOf(track))
        pending.add(track.id)
        val constraints = Constraints.Builder()
            // Songs saved automatically while you listen wait for Wi-Fi, so they never slow down the music.
            .setRequiredNetworkType(if (auto || Prefs.wifiOnlyDownloads) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true)
            .build()
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf("id" to track.id, "auto" to auto))
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag("download")
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("dl_${track.id}", ExistingWorkPolicy.KEEP, req)
        MusicStore.notifyChanged()
    }

    fun enqueueAll(ctx: Context, tracks: List<Track>, auto: Boolean = false) = tracks.forEach { enqueue(ctx, it, auto) }

    fun remove(ctx: Context, id: String) {
        WorkManager.getInstance(ctx).cancelUniqueWork("dl_$id")
        pending.remove(id)
        MusicStore.removeDownload(id)?.let { File(it).delete() }
        File(MusicStore.dir, "$id.jpg").delete()
    }

    internal fun started(id: String) = pending.add(id)
    internal fun finished(id: String) {
        pending.remove(id)
        MusicStore.notifyChanged()
    }
}

class DownloadWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        val id = inputData.getString("id") ?: return Result.failure()
        if (MusicStore.downloadPath(id) != null) {
            Downloads.finished(id)
            return Result.success()
        }
        Downloads.started(id)
        return try {
            val tmp = File(MusicStore.dir, "$id.part")
            // Already in Google Drive: take it from there instead of YouTube.
            val fromDrive = MusicStore.isOnDrive(id) && Prefs.driveSync &&
                runCatching { DriveSync.download(applicationContext, id, tmp) }.isSuccess
            val out = if (fromDrive) {
                File(MusicStore.dir, "$id.m4a")
            } else {
                val src = YouTubeMusic.audio(id, Quality.forDownload(applicationContext), preferM4a = true)
                fetch(src, tmp)
                File(MusicStore.dir, "$id.${src.suffix}")
            }
            if (!tmp.renameTo(out)) throw IOException("Could not save $id")
            saveThumbnail(id)
            MusicStore.markDownloaded(id, out.absolutePath)
            if (inputData.getBoolean("auto", false)) MusicStore.setAuto(id, true)
            Downloads.finished(id)
            DriveSync.enqueue(applicationContext, id)
            Result.success()
        } catch (e: Exception) {
            YouTubeMusic.forget(id)
            if (runAttemptCount < 3 && !isStopped) {
                Result.retry()
            } else {
                Downloads.finished(id)
                Result.failure()
            }
        }
    }

    /** Downloads in 1 MB ranges; YouTube slows down single large requests. */
    private fun fetch(src: AudioSource, tmp: File) {
        tmp.delete()
        var pos = 0L
        var total = -1L
        FileOutputStream(tmp).use { out ->
            while (total < 0 || pos < total) {
                if (isStopped) throw IOException("Stopped")
                val req = Request.Builder().url(src.url)
                    .header("Range", "bytes=$pos-${pos + CHUNK - 1}")
                    .apply { src.headers.forEach { (k, v) -> header(k, v) } }
                    .build()
                Net.client.newCall(req).execute().use { r ->
                    val body = r.body ?: throw IOException("Empty response")
                    when (r.code) {
                        200 -> {
                            body.byteStream().copyTo(out)
                            return
                        }
                        206 -> {
                            total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1L
                            val n = body.byteStream().copyTo(out)
                            if (n <= 0) throw IOException("No data")
                            pos += n
                            if (total < 0) return
                        }
                        else -> throw IOException("HTTP ${r.code}")
                    }
                }
            }
        }
    }

    private fun saveThumbnail(id: String) {
        try {
            val req = Request.Builder().url("https://i.ytimg.com/vi/$id/hqdefault.jpg").build()
            Net.client.newCall(req).execute().use { r ->
                if (r.isSuccessful) r.body?.byteStream()?.use { input ->
                    File(MusicStore.dir, "$id.jpg").outputStream().use { input.copyTo(it) }
                }
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val CHUNK = 1024L * 1024
    }
}
