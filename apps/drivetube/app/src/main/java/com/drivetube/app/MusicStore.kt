package com.drivetube.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

data class Track(val id: String, val title: String, val artist: String, val duration: Long = 0) {
    /** 320x180 thumbnail (~10 KB) to keep data use low. */
    val thumbnail: String get() = "https://i.ytimg.com/vi/$id/mqdefault.jpg"
    val bigThumbnail: String get() = "https://i.ytimg.com/vi/$id/hqdefault.jpg"

    fun toJson(): JSONObject =
        JSONObject().put("id", id).put("title", title).put("artist", artist).put("duration", duration)

    companion object {
        fun fromJson(o: JSONObject): Track? {
            val id = o.optString("id")
            if (id.isEmpty()) return null
            return Track(id, o.optString("title"), o.optString("artist"), o.optLong("duration"))
        }
    }
}

/** A playlist. "Smart" collections are filled from a YouTube Music search and refresh automatically. */
data class MusicCollection(
    val id: String,
    val name: String,
    val query: String?,
    val smart: Boolean,
    val trackIds: List<String> = emptyList(),
    val newIds: Set<String> = emptySet(),
    val updatedAt: Long = 0,
    val keepOffline: Boolean = false,
)

/** The music library, stored as one JSON file. Thread-safe. */
object MusicStore {
    const val LIKED = "liked"
    const val DOWNLOADS = "downloads"
    const val RECENT = "recent"
    const val DRIVE = "gdrive"
    private const val MAX_RECENT = 100

    const val FOR_YOU_QUERY = "@foryou"
    /** "@years:tamil": the hits of every year, newest year first (see Recommender.yearHits). */
    const val YEAR_HITS_PREFIX = "@years:"
    const val YEAR_HITS = "yearhits"

    /** Genres / moods. [search] gets the music language in front of it. */
    class Mood(val key: String, val title: String, val search: String, val tamil: String? = null)

    val moods = listOf(
        Mood("gym", "Gym workout", "gym workout songs", "tamil gym workout mass songs"),
        Mood("motivation", "Motivation", "motivational songs", "tamil motivational songs"),
        Mood("philosophy", "Philosophy", "philosophical songs", "tamil thathuva padalgal philosophical songs"),
        Mood("love", "Love", "love songs", "tamil love songs"),
        Mood("travel", "Travel", "travel road trip songs", "tamil travel road trip songs"),
        Mood("indie", "Independent & viral", "independent album songs viral", "tamil independent album songs viral"),
        Mood("melody", "Melodies", "melody songs", "tamil melody songs"),
        Mood("party", "Dance & party", "dance party songs", "tamil kuthu dance songs"),
        Mood("sad", "Sad songs", "sad songs", "tamil sad songs"),
        Mood("devotional", "Devotional", "devotional songs", "tamil devotional songs"),
        Mood("chill", "Chill & lo-fi", "lofi chill songs", "tamil lofi chill songs"),
        Mood("sleep", "Sleep & calm", "calm sleep songs", "tamil calm sleep songs"),
        Mood("bgm", "BGM & instrumental", "bgm instrumental", "tamil bgm instrumental"),
    )
    private val autoMoods = listOf("gym", "motivation", "philosophy", "love", "travel")
    private var moodsSeeded = false

    /** Raise when the built-in collections' searches change, so existing libraries pick them up. */
    private const val DEFAULTS_VERSION = 4
    private var defaultsVersion = 0

    private fun moodCollection(m: Mood, language: String): MusicCollection {
        val any = language.isBlank() || language.equals("Any", true)
        val query = when {
            any -> m.search
            language.equals("Tamil", true) && m.tamil != null -> m.tamil
            else -> "${language.lowercase()} ${m.search}"
        }
        val name = if (any) m.title else "${m.title} · $language"
        return MusicCollection("mood_${m.key}", name, query, true)
    }

    fun hasMood(key: String) = collection("mood_$key") != null

    /** Adds genre collections; returns the ids that were added. */
    fun addMoods(keys: List<String>): List<String> {
        val added = mutableListOf<String>()
        synchronized(lock) {
            keys.forEach { k ->
                val m = moods.firstOrNull { it.key == k } ?: return@forEach
                if (collections.none { it.id == "mood_$k" }) {
                    val c = moodCollection(m, Prefs.musicLanguage)
                    val at = collections.indexOfLast { it.smart } + 1
                    collections.add(at, c)
                    added += c.id
                }
            }
        }
        if (added.isNotEmpty()) changed()
        return added
    }

    /** Replaced by the current year when a collection updates, so it never goes stale. */
    const val YEAR = "{year}"

    fun searchText(query: String): String = query.replace(YEAR, java.time.Year.now().toString())

    /**
     * Trending mixes several searches ("|" separated): charts, independent (non-film) album songs,
     * viral songs, and for Tamil the songs made popular by Vijay TV shows.
     */
    private fun trendingQuery(language: String, any: Boolean): String {
        if (any) return "trending songs $YEAR | viral songs $YEAR | independent music hits $YEAR"
        val q = language.lowercase()
        val parts = mutableListOf(
            "trending $q songs $YEAR",
            "$q independent album songs $YEAR",
            "$q viral songs $YEAR",
        )
        if (q == "tamil") {
            parts += "i pop star vijay tv songs"
            parts += "vijay tv show songs $YEAR"
        }
        return parts.joinToString(" | ")
    }

    private val defaultIds = listOf("foryou", YEAR_HITS, "new", "trending", "top", "2020s", "2010s", "2000s", "90s", "80s")

    /** The built-in auto-updating collections, in the chosen music language. */
    private fun defaultsFor(language: String): List<MusicCollection> {
        val any = language.isBlank() || language.equals("Any", true)
        val l = if (any) "" else "$language "
        val q = l.lowercase()
        return listOf(
            MusicCollection("foryou", "For you", FOR_YOU_QUERY, true),
            MusicCollection(YEAR_HITS, "${l}Hits of every year", YEAR_HITS_PREFIX + q.trim(), true),
            MusicCollection("new", if (any) "New releases" else "New ${l}songs", if (any) "new music this week" else "new ${q}songs $YEAR", true, keepOffline = true),
            MusicCollection("trending", if (any) "Trending now" else "Trending ${l}songs", trendingQuery(language, any), true),
            MusicCollection("top", if (any) "Top songs right now" else "Top ${l}songs", if (any) "top 100 songs" else "top ${q}songs", true),
            MusicCollection("2020s", "2020s ${l}hits", "2020s ${q}hits", true),
            MusicCollection("2010s", "2010s ${l}hits", "2010s ${q}hits", true),
            MusicCollection("2000s", "2000s ${l}hits", "2000s ${q}hits", true),
            MusicCollection("90s", "90s ${l}hits", "90s ${q}hits", true),
            MusicCollection("80s", "80s ${l}hits", "80s ${q}hits", true),
        )
    }

    private val lock = Any()
    private lateinit var file: File
    lateinit var dir: File
        private set

    private val tracks = HashMap<String, Track>()
    private val collections = mutableListOf<MusicCollection>()
    private val liked = mutableListOf<String>()
    private val recent = mutableListOf<String>()
    private val downloads = LinkedHashMap<String, String>()
    private val drive = LinkedHashMap<String, String>()
    private val removedDefaults = HashSet<String>()
    private val autoDownloads = HashSet<String>()
    private var appliedLanguage: String? = null

    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val writer = Executors.newSingleThreadExecutor()

    fun init(ctx: Context) {
        dir = File(ctx.filesDir, "music").apply { mkdirs() }
        file = File(ctx.filesDir, "music_library.json")
        synchronized(lock) {
            load()
        }
        // Only on a language change (or a new built-in collection), so a collection whose search
        // you edited keeps your search.
        val missing = defaultIds.any { id -> id !in removedDefaults && collection(id) == null }
        if (appliedLanguage != Prefs.musicLanguage || missing || defaultsVersion < DEFAULTS_VERSION) {
            defaultsVersion = DEFAULTS_VERSION
            applyLanguage(Prefs.musicLanguage)
        }
        if (!moodsSeeded) {
            moodsSeeded = true
            if (addMoods(autoMoods).isEmpty()) save()
        }
    }

    /**
     * Makes the built-in collections match the music language. Collections whose search changed
     * are emptied and reloaded on the next update.
     */
    fun applyLanguage(language: String): Boolean {
        var changed = false
        synchronized(lock) {
            appliedLanguage = language
            defaultsFor(language).forEachIndexed { order, wanted ->
                if (wanted.id in removedDefaults) return@forEachIndexed
                val idx = collections.indexOfFirst { it.id == wanted.id }
                if (idx < 0) {
                    collections.add(order.coerceAtMost(collections.size), wanted)
                    changed = true
                } else if (collections[idx].query != wanted.query) {
                    collections[idx] = wanted.copy(keepOffline = collections[idx].keepOffline)
                    changed = true
                }
            }
            moods.forEach { m ->
                val idx = collections.indexOfFirst { it.id == "mood_${m.key}" }
                if (idx < 0) return@forEach
                val wanted = moodCollection(m, language)
                if (collections[idx].query != wanted.query) {
                    collections[idx] = wanted.copy(keepOffline = collections[idx].keepOffline)
                    changed = true
                }
            }
        }
        if (changed) changed() else save()
        return changed
    }

    fun isDefault(id: String) = id in defaultIds

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun notifyChanged() = main.post { listeners.forEach { it() } }

    // ---------- tracks ----------
    fun track(id: String): Track? = synchronized(lock) { tracks[id] }

    fun putTracks(list: List<Track>) {
        synchronized(lock) {
            list.forEach { t ->
                val old = tracks[t.id]
                tracks[t.id] = if (old != null && t.title.isBlank()) old else t
            }
        }
        save()
    }

    // ---------- collections ----------
    fun collections(): List<MusicCollection> = synchronized(lock) { collections.toList() }
    fun collection(id: String): MusicCollection? = synchronized(lock) { collections.firstOrNull { it.id == id } }

    fun name(id: String): String = when (id) {
        LIKED -> "Liked songs"
        DOWNLOADS -> "Downloaded"
        RECENT -> "Recently played"
        DRIVE -> "In Google Drive"
        else -> collection(id)?.name ?: "Playlist"
    }

    fun tracksOf(id: String): List<Track> = synchronized(lock) {
        val ids = when (id) {
            LIKED -> liked
            DOWNLOADS -> downloads.keys.toList().asReversed()
            RECENT -> recent
            DRIVE -> drive.keys.toList().asReversed()
            else -> collections.firstOrNull { it.id == id }?.trackIds ?: emptyList()
        }
        ids.mapNotNull { tracks[it] }
    }

    /** Replaces a smart collection's songs; returns the songs that are new since last time. */
    fun updateCollection(id: String, list: List<Track>): List<Track> {
        val fresh: List<Track>
        synchronized(lock) {
            val idx = collections.indexOfFirst { it.id == id }
            if (idx < 0) return emptyList()
            list.forEach { tracks[it.id] = it }
            val old = collections[idx]
            val oldIds = old.trackIds.toSet()
            val ids = list.map { it.id }.distinct()
            fresh = if (old.updatedAt == 0L) emptyList() else list.filter { it.id !in oldIds }.distinctBy { it.id }
            val stillNew = old.newIds.filter { it in ids }.toSet()
            collections[idx] = old.copy(
                trackIds = ids,
                newIds = stillNew + fresh.map { it.id },
                updatedAt = System.currentTimeMillis(),
            )
        }
        changed()
        return fresh
    }

    fun addCollection(name: String, query: String?): MusicCollection {
        val c = MusicCollection("c${System.currentTimeMillis()}", name, query?.takeIf { it.isNotBlank() }, !query.isNullOrBlank())
        synchronized(lock) { collections.add(c) }
        changed()
        return c
    }

    fun editCollection(id: String, name: String, query: String?) = modify(id) {
        it.copy(name = name, query = if (it.smart) (query?.takeIf { q -> q.isNotBlank() } ?: it.query) else null, updatedAt = 0)
    }

    fun setKeepOffline(id: String, on: Boolean) = modify(id) { it.copy(keepOffline = on) }
    fun clearNew(id: String) = modify(id) { if (it.newIds.isEmpty()) it else it.copy(newIds = emptySet()) }

    fun addToCollection(id: String, track: Track) {
        synchronized(lock) { tracks[track.id] = track }
        modify(id) { if (track.id in it.trackIds) it else it.copy(trackIds = it.trackIds + track.id) }
    }

    fun removeFromCollection(id: String, trackId: String) = modify(id) { it.copy(trackIds = it.trackIds - trackId) }

    fun removeCollection(id: String) {
        synchronized(lock) {
            collections.removeAll { it.id == id }
            if (id in defaultIds) removedDefaults.add(id)
        }
        changed()
    }

    private fun modify(id: String, f: (MusicCollection) -> MusicCollection) {
        synchronized(lock) {
            val idx = collections.indexOfFirst { it.id == id }
            if (idx < 0) return
            collections[idx] = f(collections[idx])
        }
        changed()
    }

    // ---------- liked / recent ----------
    fun isLiked(id: String): Boolean = synchronized(lock) { id in liked }

    fun toggleLike(track: Track): Boolean {
        val nowLiked: Boolean
        synchronized(lock) {
            tracks[track.id] = tracks[track.id] ?: track
            nowLiked = if (liked.remove(track.id)) false else {
                liked.add(0, track.id)
                true
            }
        }
        changed()
        if (nowLiked) Taste.liked(track)
        return nowLiked
    }

    fun addRecent(track: Track) {
        synchronized(lock) {
            if (tracks[track.id] == null || track.title.isNotBlank()) tracks[track.id] = track
            recent.remove(track.id)
            recent.add(0, track.id)
            while (recent.size > MAX_RECENT) recent.removeAt(recent.size - 1)
        }
        changed()
    }

    // ---------- downloads ----------
    fun downloadPath(id: String): String? = synchronized(lock) { downloads[id] }
    fun downloadCount(): Int = synchronized(lock) { downloads.size }
    fun downloadedBytes(): Long = synchronized(lock) { downloads.values.sumOf { File(it).length() } }

    /** Downloaded by the app on its own (played songs, overnight), not by you. */
    fun isAuto(id: String): Boolean = synchronized(lock) { id in autoDownloads }

    fun setAuto(id: String, on: Boolean) {
        val changedNow = synchronized(lock) { if (on) autoDownloads.add(id) else autoDownloads.remove(id) }
        if (changedNow) save()
    }

    fun markDownloaded(id: String, path: String) {
        synchronized(lock) { downloads[id] = path }
        changed()
    }

    fun removeDownload(id: String): String? {
        val p = synchronized(lock) { downloads.remove(id) }
        changed()
        return p
    }

    // ---------- Google Drive copies ----------
    fun isOnDrive(id: String): Boolean = synchronized(lock) { id in drive }
    fun driveCount(): Int = synchronized(lock) { drive.size }

    fun driveFileId(id: String): String? = synchronized(lock) { drive[id] }

    /** Replaces the list of songs in Google Drive with what is really there. */
    fun setDrive(files: Map<String, String>, info: List<Track>) {
        synchronized(lock) {
            info.forEach { t -> if (tracks[t.id]?.title.isNullOrBlank()) tracks[t.id] = t }
            drive.clear()
            drive.putAll(files)
        }
        changed()
    }

    fun markOnDrive(id: String, fileId: String) {
        synchronized(lock) { drive[id] = fileId }
        changed()
    }

    // ---------- persistence ----------
    private fun changed() {
        save()
        notifyChanged()
    }

    private fun save() {
        val json = synchronized(lock) { toJson().toString() }
        writer.execute {
            try {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(json)
                tmp.renameTo(file)
            } catch (_: Exception) {
            }
        }
    }

    private fun toJson(): JSONObject {
        val o = JSONObject()
        val needed = HashSet<String>()
        collections.forEach { needed.addAll(it.trackIds) }
        needed.addAll(liked); needed.addAll(recent); needed.addAll(downloads.keys); needed.addAll(drive.keys)
        o.put("tracks", JSONArray().apply { needed.forEach { id -> tracks[id]?.let { put(it.toJson()) } } })
        o.put("collections", JSONArray().apply {
            collections.forEach { c ->
                put(
                    JSONObject().put("id", c.id).put("name", c.name).put("query", c.query ?: JSONObject.NULL)
                        .put("smart", c.smart).put("tracks", JSONArray(c.trackIds)).put("new", JSONArray(c.newIds.toList()))
                        .put("updatedAt", c.updatedAt).put("keepOffline", c.keepOffline)
                )
            }
        })
        o.put("liked", JSONArray(liked))
        o.put("recent", JSONArray(recent))
        o.put("downloads", JSONObject().apply { downloads.forEach { (k, v) -> put(k, v) } })
        o.put("language", appliedLanguage ?: JSONObject.NULL)
        o.put("moodsSeeded", moodsSeeded)
        o.put("autoDownloads", JSONArray(autoDownloads.toList()))
        o.put("defaultsVersion", defaultsVersion)
        o.put("removedDefaults", JSONArray(removedDefaults.toList()))
        o.put("drive", JSONObject().apply { drive.forEach { (k, v) -> put(k, v) } })
        return o
    }

    private fun load() {
        if (!file.exists()) return
        try {
            val o = JSONObject(file.readText())
            o.optJSONArray("tracks")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let(Track::fromJson)?.let { tracks[it.id] = it }
            }
            o.optJSONArray("collections")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val c = arr.optJSONObject(i) ?: continue
                    collections.add(
                        MusicCollection(
                            id = c.optString("id"),
                            name = c.optString("name"),
                            query = if (c.isNull("query")) null else c.optString("query"),
                            smart = c.optBoolean("smart"),
                            trackIds = c.optJSONArray("tracks").strings(),
                            newIds = c.optJSONArray("new").strings().toSet(),
                            updatedAt = c.optLong("updatedAt"),
                            keepOffline = c.optBoolean("keepOffline"),
                        )
                    )
                }
            }
            liked.addAll(o.optJSONArray("liked").strings())
            recent.addAll(o.optJSONArray("recent").strings())
            o.optJSONObject("downloads")?.let { d ->
                d.keys().forEach { k ->
                    val p = d.optString(k)
                    if (File(p).exists()) downloads[k] = p
                }
            }
            moodsSeeded = o.optBoolean("moodsSeeded")
            autoDownloads.addAll(o.optJSONArray("autoDownloads").strings())
            defaultsVersion = o.optInt("defaultsVersion")
            appliedLanguage = if (o.isNull("language")) null else o.optString("language")
            removedDefaults.addAll(o.optJSONArray("removedDefaults").strings())
            o.optJSONObject("drive")?.let { d -> d.keys().forEach { k -> drive[k] = d.optString(k) } }
        } catch (_: Exception) {
        }
    }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotEmpty() } }
}
