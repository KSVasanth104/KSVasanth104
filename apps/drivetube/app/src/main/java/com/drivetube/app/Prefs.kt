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
    const val SOURCE_RESUME = "resume"
    const val SOURCE_FAVORITE = "favorite"

    const val DEFAULT_HOME = "https://m.youtube.com/"
    const val MUSIC_HOME = "https://music.youtube.com/"

    private const val KEY_LAST_URL = "last_url"
    private const val KEY_LAST_TITLE = "last_title"
    private const val KEY_LAST_POS = "last_position"
    private const val KEY_CAR_URL = "car_pick_url"
    private const val KEY_CAR_TITLE = "car_pick_title"
    private const val KEY_LIBRARY = "library"
    private const val KEY_RECENT = "recent"
    private const val KEY_LAST_TRIGGER = "last_trigger"
    private const val MAX_RECENT = 30

    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = PreferenceManager.getDefaultSharedPreferences(ctx.applicationContext)
    }

    val autoplayEnabled: Boolean get() = sp.getBoolean(KEY_AUTOPLAY, true)
    val autoplaySource: String get() = sp.getString(KEY_SOURCE, SOURCE_RESUME) ?: SOURCE_RESUME
    val carDevices: Set<String> get() = sp.getStringSet(KEY_DEVICES, emptySet()) ?: emptySet()
    val adblockEnabled: Boolean get() = sp.getBoolean(KEY_ADBLOCK, true)
    val homeUrl: String get() = sp.getString(KEY_HOME, null)?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_HOME

    var lastUrl: String?
        get() = sp.getString(KEY_LAST_URL, null)
        set(v) = sp.edit().putString(KEY_LAST_URL, v).apply()

    var lastTitle: String?
        get() = sp.getString(KEY_LAST_TITLE, null)
        set(v) = sp.edit().putString(KEY_LAST_TITLE, v).apply()

    var lastPosition: Float
        get() = sp.getFloat(KEY_LAST_POS, 0f)
        set(v) = sp.edit().putFloat(KEY_LAST_POS, v).apply()

    var lastTrigger: Long
        get() = sp.getLong(KEY_LAST_TRIGGER, 0L)
        set(v) = sp.edit().putLong(KEY_LAST_TRIGGER, v).apply()

    var carPick: SavedItem?
        get() {
            val url = sp.getString(KEY_CAR_URL, null) ?: return null
            return SavedItem(sp.getString(KEY_CAR_TITLE, null) ?: url, url)
        }
        set(v) {
            sp.edit().putString(KEY_CAR_URL, v?.url).putString(KEY_CAR_TITLE, v?.title).apply()
        }

    fun setAutoplaySource(source: String) = sp.edit().putString(KEY_SOURCE, source).apply()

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
