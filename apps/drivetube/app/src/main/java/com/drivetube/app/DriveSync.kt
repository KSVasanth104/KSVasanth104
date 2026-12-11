package com.drivetube.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Copies downloaded songs into a "DriveTube Music" folder in the user's Google Drive.
 * Uses the drive.file permission: the app can only see the files it creates.
 */
object DriveSync {
    private const val TAG = "DriveSync"
    private const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    const val FOLDER_NAME = "DriveTube Music"

    class NotConnected : IOException("Google Drive is not connected")

    private fun request(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    /** Asks the user to allow Drive access (shows Google's consent screen when needed). */
    fun connect(activity: Activity, launcher: ActivityResultLauncher<IntentSenderRequest>, done: (Boolean, String?) -> Unit) {
        Identity.getAuthorizationClient(activity).authorize(request())
            .addOnSuccessListener { r ->
                val pi = r.pendingIntent
                if (r.hasResolution() && pi != null) {
                    launcher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                } else {
                    done(r.accessToken != null, null)
                }
            }
            .addOnFailureListener { e -> done(false, explain(activity, e)) }
    }

    /** Result of the consent screen. */
    fun handleResult(ctx: Context, data: Intent?): Pair<Boolean, String?> = if (data == null) false to null else try {
        val r = Identity.getAuthorizationClient(ctx).getAuthorizationResultFromIntent(data)
        (r.accessToken != null) to null
    } catch (e: Exception) {
        false to explain(ctx, e)
    }

    fun explain(ctx: Context, e: Exception): String {
        val code = (e as? ApiException)?.statusCode
        return if (code == 10 || e.message?.contains("10:") == true) {
            "Google hasn't been told about this app yet. Do the one-time Google Drive setup " +
                "(Settings › Google Drive setup) with package ${ctx.packageName} and SHA-1 ${signingSha1(ctx)}."
        } else {
            "Couldn't connect to Google Drive: ${e.message}"
        }
    }

    /** Blocking; background threads only. */
    private fun token(ctx: Context): String {
        val r = Tasks.await(Identity.getAuthorizationClient(ctx).authorize(request()), 30, TimeUnit.SECONDS)
        if (r.hasResolution()) throw NotConnected()
        return r.accessToken ?: throw NotConnected()
    }

    fun enqueue(ctx: Context, id: String) {
        if (!Prefs.driveSync || MusicStore.isOnDrive(id) || MusicStore.downloadPath(id) == null) return
        val req = OneTimeWorkRequestBuilder<DriveUploadWorker>()
            .setInputData(workDataOf("id" to id))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (Prefs.wifiOnlyDownloads) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .addTag("drive")
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("drive_$id", ExistingWorkPolicy.KEEP, req)
    }

    /** Uploads every downloaded song that isn't in Drive yet. */
    fun enqueueAll(ctx: Context): Int {
        val ids = MusicStore.tracksOf(MusicStore.DOWNLOADS).map { it.id }.filterNot { MusicStore.isOnDrive(it) }
        ids.forEach { enqueue(ctx, it) }
        return ids.size
    }

    fun upload(ctx: Context, id: String) {
        val path = MusicStore.downloadPath(id) ?: return
        val file = File(path)
        if (!file.exists()) return
        val token = token(ctx)
        val folder = folderId(token)
        val track = MusicStore.track(id)
        val ext = file.extension.ifBlank { "m4a" }
        val name = fileName(track, id) + ".$ext"
        val mime = if (ext == "webm") "audio/webm" else "audio/mp4"

        // Already there (uploaded from another phone or before a reinstall)?
        findById(token, folder, id)?.let {
            MusicStore.markOnDrive(id, it)
            return
        }
        val meta = JSONObject()
            .put("name", name)
            .put("parents", JSONArray().put(folder))
            .put("appProperties", JSONObject().put("videoId", id))
            .put("description", listOf(track?.title ?: "", track?.artist ?: "", "https://youtu.be/$id").joinToString("\n"))
        val start = Request.Builder()
            .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id")
            .header("Authorization", "Bearer $token")
            .header("X-Upload-Content-Type", mime)
            .header("X-Upload-Content-Length", file.length().toString())
            .post(meta.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .build()
        val session = client().newCall(start).execute().use { r ->
            if (r.code == 404 && Prefs.driveFolderId != null) {
                Prefs.driveFolderId = null // folder was deleted; recreate next time
            }
            if (!r.isSuccessful) throw IOException("Drive upload start failed: HTTP ${r.code}")
            r.header("Location") ?: throw IOException("No upload URL")
        }
        val put = Request.Builder().url(session).put(file.asRequestBody(mime.toMediaType())).build()
        val fileId = client().newCall(put).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Drive upload failed: HTTP ${r.code}")
            JSONObject(r.body?.string() ?: "{}").optString("id")
        }
        MusicStore.markOnDrive(id, fileId)
    }

    private fun findById(token: String, folder: String, id: String): String? {
        val q = "'$folder' in parents and trashed = false and appProperties has { key='videoId' and value='$id' }"
        val req = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files?fields=files(id)&q=" + URLEncoder.encode(q, "UTF-8"))
            .header("Authorization", "Bearer $token")
            .build()
        return client().newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@use null
            JSONObject(r.body?.string() ?: "{}").optJSONArray("files")?.optJSONObject(0)?.optString("id")
                ?.takeIf { it.isNotBlank() }
        }
    }

    /** Reads which songs are in the Drive folder, so they're kept and reused (also after a reinstall). */
    fun restore(ctx: Context): Int {
        val token = token(ctx)
        val folder = folderId(token)
        val files = LinkedHashMap<String, String>()
        val info = mutableListOf<Track>()
        var pageToken: String? = null
        do {
            val q = "'$folder' in parents and trashed = false"
            val url = "https://www.googleapis.com/drive/v3/files?pageSize=1000&orderBy=createdTime" +
                "&fields=nextPageToken,files(id,description,appProperties)&q=" + URLEncoder.encode(q, "UTF-8") +
                (pageToken?.let { "&pageToken=" + URLEncoder.encode(it, "UTF-8") } ?: "")
            val req = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
            pageToken = client().newCall(req).execute().use { r ->
                if (r.code == 404) Prefs.driveFolderId = null
                if (!r.isSuccessful) throw IOException("Drive list failed: HTTP ${r.code}")
                val o = JSONObject(r.body?.string() ?: "{}")
                val arr = o.optJSONArray("files") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val f = arr.optJSONObject(i) ?: continue
                    val vid = f.optJSONObject("appProperties")?.optString("videoId").orEmpty()
                    if (vid.isBlank()) continue
                    files[vid] = f.optString("id")
                    val lines = f.optString("description").split("\n")
                    info += Track(vid, lines.getOrElse(0) { "" }, lines.getOrElse(1) { "" })
                }
                o.optString("nextPageToken").takeIf { it.isNotBlank() }
            }
        } while (pageToken != null)
        MusicStore.setDrive(files, info)
        return files.size
    }

    /** Copies a song from Google Drive to [out]. */
    fun download(ctx: Context, id: String, out: File) {
        val fileId = MusicStore.driveFileId(id) ?: throw IOException("Not in Drive")
        val req = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files/$fileId?alt=media")
            .header("Authorization", "Bearer ${token(ctx)}")
            .build()
        client().newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Drive download failed: HTTP ${r.code}")
            val body = r.body ?: throw IOException("Empty response")
            out.outputStream().use { body.byteStream().copyTo(it) }
        }
    }

    /** Reads what's in Drive, then uploads every downloaded song that isn't there yet. */
    fun sync(ctx: Context) {
        if (!Prefs.driveSync) return
        val req = OneTimeWorkRequestBuilder<DriveSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("drive_sync", ExistingWorkPolicy.KEEP, req)
    }

    private fun folderId(token: String): String {
        Prefs.driveFolderId?.let { return it }
        val q = "name = '$FOLDER_NAME' and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
        val list = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files?fields=files(id)&q=" + URLEncoder.encode(q, "UTF-8"))
            .header("Authorization", "Bearer $token")
            .build()
        val existing = client().newCall(list).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Drive list failed: HTTP ${r.code}")
            JSONObject(r.body?.string() ?: "{}").optJSONArray("files")?.optJSONObject(0)?.optString("id")
        }
        val id = existing?.takeIf { it.isNotBlank() } ?: run {
            val body = JSONObject().put("name", FOLDER_NAME).put("mimeType", "application/vnd.google-apps.folder")
            val create = Request.Builder()
                .url("https://www.googleapis.com/drive/v3/files?fields=id")
                .header("Authorization", "Bearer $token")
                .post(body.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
                .build()
            client().newCall(create).execute().use { r ->
                if (!r.isSuccessful) throw IOException("Drive folder create failed: HTTP ${r.code}")
                JSONObject(r.body?.string() ?: "{}").optString("id")
            }
        }
        Prefs.driveFolderId = id
        return id
    }

    private fun client() = Net.client.newBuilder()
        .writeTimeout(5, TimeUnit.MINUTES)
        .readTimeout(2, TimeUnit.MINUTES)
        .build()

    private fun fileName(t: Track?, id: String): String {
        val raw = when {
            t == null || t.title.isBlank() -> id
            t.artist.isBlank() || t.title.contains(t.artist, ignoreCase = true) -> t.title
            else -> "${t.artist} - ${t.title}"
        }
        return raw.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), " ").replace(Regex("\\s+"), " ").trim().take(120)
    }

    /** SHA-1 of the app's signing key, needed for the Google Cloud setup. */
    @Suppress("DEPRECATION")
    fun signingSha1(ctx: Context): String = try {
        val pm = ctx.packageManager
        val cert = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
        } else {
            pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures?.firstOrNull()?.toByteArray()
        }
        MessageDigest.getInstance("SHA-1").digest(cert ?: ByteArray(0)).joinToString(":") { "%02X".format(it) }
    } catch (e: Exception) {
        "unknown"
    }
}

class DriveSyncWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        if (!Prefs.driveSync) return Result.success()
        return try {
            DriveSync.restore(applicationContext)
            DriveSync.enqueueAll(applicationContext)
            Result.success()
        } catch (e: DriveSync.NotConnected) {
            Result.failure()
        } catch (e: Exception) {
            Log.w("DriveSync", "Sync failed", e)
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}

class DriveUploadWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val id = inputData.getString("id") ?: return Result.failure()
        if (!Prefs.driveSync || MusicStore.isOnDrive(id)) return Result.success()
        return try {
            DriveSync.upload(applicationContext, id)
            Result.success()
        } catch (e: DriveSync.NotConnected) {
            Log.w("DriveUpload", "Drive not connected", e)
            Result.failure()
        } catch (e: Exception) {
            Log.w("DriveUpload", "Upload of $id failed", e)
            if (runAttemptCount < 4) Result.retry() else Result.failure()
        }
    }
}
