package com.drivetube.app

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import org.json.JSONArray
import org.json.JSONObject

data class SavedItem(val title: String, val url: String)

object Prefs {
    const val KEY_AUTOPLAY = "autoplay_enabled"
    const val KEY_SOURCE = "autoplay_source"
    const val KEY_DEVICES = "car_devices"
    const val KEY_ADBLOCK = "adblock_enabled"
    const val KEY_HOME = "home_url"
    const val KEY_AUDIO_QUALITY = "audio_quality"
    const val KEY_OFFLINE = "offline_mode"
    const val KEY_WIFI_DOWNLOADS = "wifi_only_downloads"
    const val KEY_AUTO_UPDATE = "auto_update"
    const val KEY_UPDATE_WIFI = "update_wifi_only"
    const val KEY_NOTIFY_NEW = "notify_new"
    const val KEY_BG_AUDIO = "bg_audio_only"
    const val KEY_VIDEO_QUALITY = "video_quality"
    const val KEY_LANGUAGE = "music_language"
    const val KEY_DRIVE_SYNC = "drive_sync"
    const val KEY_AUTO_SAVE = "auto_save_played"
    const val KEY_ENDLESS = "endless_play"

    const val SOURCE_RESUME = "resume"
    const val SOURCE_FAVORITE = "favorite"
    const val SOURCE_DOWNLOADS = "downloads"
    const val SOURCE_NEW = "new"
    const val SOURCE_TRENDING = "trending"
    const val SOURCE_EVERYTHING = "everything"

    const val DEFAULT_HOME = "https://m.youtube.com/"
    const val MUSIC_HOME = "https://music.youtube.com/"

    private const val KEY_LAST_URL = "last_url"
    private const val KEY_LAST_TITLE = "last_title"
    private const val KEY_LAST_POS = "last_position"
    private const val KEY_LAST_SOURCE = "last_source"
    private const val KEY_CAR_URL = "car_pick_url"
    private const val KEY_CAR_TITLE = "car_pick_title"
    private const val KEY_LIBRARY = "library"
    private const val KEY_RECENT = "recent"
    private const val KEY_LAST_TRIGGER = "last_trigger"
    private const val KEY_QUEUE = "music_queue"
    private const val KEY_QUEUE_INDEX = "music_queue_index"
    private const val KEY_QUEUE_POS = "music_queue_pos"
    private const val MAX_RECENT = 30

    private lateinit var sp: SharedPreferences
    /** The Gemini API key, kept apart from the other settings and out of backups. */
    private lateinit var secret: SharedPreferences

    fun init(ctx: Context) {
        sp = PreferenceManager.getDefaultSharedPreferences(ctx.applicationContext)
        secret = ctx.applicationContext.getSharedPreferences("gemini_secret", Context.MODE_PRIVATE)
        // The learning buddy was removed: delete its saved API key and settings from the phone.
        if (!sp.getBoolean("buddy_removed", false)) {
            runCatching { ctx.applicationContext.deleteSharedPreferences("buddy_secret") }
            sp.edit().apply {
                listOf("buddy_model", "buddy_language", "buddy_web", "buddy_rate", "buddy_spend", "buddy_spend_month")
                    .forEach { remove(it) }
            }.putBoolean("buddy_removed", true).apply()
        }
        // The old default kept overnight music to 2 GB; the new default fills the space the phone can spare.
        if (!sp.getBoolean("night_limit_v2", false)) {
            sp.edit().apply { if (sp.getString("night_limit", null) == "2048") putString("night_limit", "max") }
                .putBoolean("night_limit_v2", true).apply()
        }
    }

    val autoplayEnabled: Boolean get() = sp.getBoolean(KEY_AUTOPLAY, true)
    val autoplaySource: String get() = sp.getString(KEY_SOURCE, SOURCE_RESUME) ?: SOURCE_RESUME
    val carDevices: Set<String> get() = sp.getStringSet(KEY_DEVICES, emptySet()) ?: emptySet()
    val adblockEnabled: Boolean get() = sp.getBoolean(KEY_ADBLOCK, true)
    val homeUrl: String get() = sp.getString(KEY_HOME, null)?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_HOME

    /** auto | saver | normal | high */
    val audioQuality: String get() = sp.getString(KEY_AUDIO_QUALITY, "auto") ?: "auto"
    val wifiOnlyDownloads: Boolean get() = sp.getBoolean(KEY_WIFI_DOWNLOADS, true)
    val autoUpdate: Boolean get() = sp.getBoolean(KEY_AUTO_UPDATE, true)
    val updateWifiOnly: Boolean get() = sp.getBoolean(KEY_UPDATE_WIFI, false)
    val notifyNew: Boolean get() = sp.getBoolean(KEY_NOTIFY_NEW, true)
    val bgAudioOnly: Boolean get() = sp.getBoolean(KEY_BG_AUDIO, true)
    /** auto | large (480p) | medium (360p) | small (240p) | tiny (144p) */
    val videoQuality: String get() = sp.getString(KEY_VIDEO_QUALITY, "medium") ?: "medium"

    /** Language for the automatic collections and the YouTube tab, e.g. "Tamil" ("Any" = no language). */
    val musicLanguage: String get() = sp.getString(KEY_LANGUAGE, "Tamil") ?: "Tamil"

    /** Download every song that plays for 30 seconds (and copy it to Google Drive when that is on). */
    val autoSavePlayed: Boolean get() = sp.getBoolean(KEY_AUTO_SAVE, true)

    /** When the queue runs out, keep playing similar songs. */
    val endlessPlay: Boolean get() = sp.getBoolean(KEY_ENDLESS, true)

    /** Overnight on Wi-Fi + charging: refresh, download tomorrow's music, back up, clean up. */
    val nightPrep: Boolean get() = sp.getBoolean("night_prep", true)
    /** Space for overnight music in MB, or null for "as much as fits". */
    val nightLimitMb: Int? get() = sp.getString("night_limit", "max")?.toIntOrNull()
    val autoCleanup: Boolean get() = sp.getBoolean("auto_cleanup", true)

    /** Carry on in Drive Tube when the YouTube app stops because the screen turned off. */
    val youTubeHandoff: Boolean get() = sp.getBoolean("yt_handoff", true)

    /** jump: the steering wheel's ^ / v jump 10 s (twice quickly: next song) | track: next / previous song */
    val steerButtons: String get() = sp.getString("steer_buttons", "jump") ?: "jump"

    // ---- Talk with Gemini ----
    var geminiKey: String
        get() = secret.getString("key", "")?.trim().orEmpty()
        set(v) = secret.edit().putString("key", v.trim()).apply()

    /** The Live model that last worked with this key. */
    var geminiModel: String
        get() = sp.getString("gemini_model", "") ?: ""
        set(v) = sp.edit().putString("gemini_model", v).apply()

    val geminiVoice: String get() = sp.getString("gemini_voice", "Puck") ?: "Puck"
    val geminiSearch: Boolean get() = sp.getBoolean("gemini_search", true)
    /** Mix (Tamil and English) | English | Tamil */
    val talkLanguage: String get() = sp.getString("talk_language", "Mix") ?: "Mix"

    var nightSummary: String?
        get() = sp.getString("night_summary", null)
        set(v) = sp.edit().putString("night_summary", v).apply()

    var lastUpdateCheck: Long
        get() = sp.getLong("last_update_check", 0)
        set(v) = sp.edit().putLong("last_update_check", v).apply()

    var updateNotified: Long
        get() = sp.getLong("update_notified", 0)
        set(v) = sp.edit().putLong("update_notified", v).apply()

    var driveSync: Boolean
        get() = sp.getBoolean(KEY_DRIVE_SYNC, false)
        set(v) = sp.edit().putBoolean(KEY_DRIVE_SYNC, v).apply()

    var driveFolderId: String?
        get() = sp.getString("drive_folder_id", null)
        set(v) = sp.edit().putString("drive_folder_id", v).apply()

    var offlineMode: Boolean
        get() = sp.getBoolean(KEY_OFFLINE, false)
        set(v) = sp.edit().putBoolean(KEY_OFFLINE, v).apply()

    var lastUrl: String?
        get() = sp.getString(KEY_LAST_URL, null)
        set(v) = sp.edit().putString(KEY_LAST_URL, v).apply()

    var lastTitle: String?
        get() = sp.getString(KEY_LAST_TITLE, null)
        set(v) = sp.edit().putString(KEY_LAST_TITLE, v).apply()

    var lastPosition: Float
        get() = sp.getFloat(KEY_LAST_POS, 0f)
        set(v) = sp.edit().putFloat(KEY_LAST_POS, v).apply()

    /** "music" (native player) or "web" (browser) — what to resume in the car. */
    var lastSource: String
        get() = sp.getString(KEY_LAST_SOURCE, "music") ?: "music"
        set(v) = sp.edit().putString(KEY_LAST_SOURCE, v).apply()

    var lastTrigger: Long
        get() = sp.getLong(KEY_LAST_TRIGGER, 0L)
        set(v) = sp.edit().putLong(KEY_LAST_TRIGGER, v).apply()

    /** A YouTube link, or "collection:<id>". */
    var carPick: SavedItem?
        get() {
            val url = sp.getString(KEY_CAR_URL, null) ?: return null
            return SavedItem(sp.getString(KEY_CAR_TITLE, null) ?: url, url)
        }
        set(v) {
            sp.edit().putString(KEY_CAR_URL, v?.url).putString(KEY_CAR_TITLE, v?.title).apply()
        }

    fun setAutoplaySource(source: String) = sp.edit().putString(KEY_SOURCE, source).apply()

    // ---- Saved web pages (browser library) ----
    fun library(): List<SavedItem> = readList(KEY_LIBRARY)

    fun addToLibrary(item: SavedItem) {
        val list = library().filterNot { it.url == item.url }.toMutableList()
        list.add(0, item)
        writeList(KEY_LIBRARY, list)
    }

    fun removeFromLibrary(url: String) = writeList(KEY_LIBRARY, library().filterNot { it.url == url })

    fun recent(): List<SavedItem> = readList(KEY_RECENT)

    fun addRecent(item: SavedItem) {
        val list = recent().filterNot { it.url == item.url }.toMutableList()
        list.add(0, item)
        writeList(KEY_RECENT, list.take(MAX_RECENT))
    }

    fun clearRecent() = writeList(KEY_RECENT, emptyList())

    // ---- Music queue (for resuming) ----
    /** Where the saved queue was playing from (shown again when it's continued). */
    var queueSource: String?
        get() = sp.getString("queue_source", null)
        set(v) = sp.edit().putString("queue_source", v).apply()

    fun saveQueue(tracks: List<Track>, index: Int, positionMs: Long) {
        val arr = JSONArray()
        tracks.forEach { arr.put(it.toJson()) }
        sp.edit().putString(KEY_QUEUE, arr.toString()).putInt(KEY_QUEUE_INDEX, index)
            .putLong(KEY_QUEUE_POS, positionMs).apply()
    }

    fun loadQueue(): Triple<List<Track>, Int, Long>? {
        val raw = sp.getString(KEY_QUEUE, null) ?: return null
        val tracks = try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(Track::fromJson) }
        } catch (_: Exception) {
            return null
        }
        if (tracks.isEmpty()) return null
        return Triple(tracks, sp.getInt(KEY_QUEUE_INDEX, 0).coerceIn(0, tracks.size - 1), sp.getLong(KEY_QUEUE_POS, 0))
    }

    private fun readList(key: String): List<SavedItem> {
        val raw = sp.getString(key, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val url = o.optString("url")
                if (url.isEmpty()) null else SavedItem(o.optString("title", url), url)
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writeList(key: String, items: List<SavedItem>) {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("title", it.title).put("url", it.url)) }
        sp.edit().putString(key, arr.toString()).apply()
    }
}
