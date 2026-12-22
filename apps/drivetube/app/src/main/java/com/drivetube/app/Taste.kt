package com.drivetube.app

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Learns what you like from what you do: songs you finish, skip, like and replay.
 * Used to keep music fresh (no repeating the same songs) and to build the "For you" mix.
 */
object Taste {
    private const val TAG = "Taste"
    private const val DAY = 24 * 3600_000L

    private class Stat(var plays: Int = 0, var skips: Int = 0, var last: Long = 0)

    private val lock = Any()
    private val songs = HashMap<String, Stat>()
    private val artists = HashMap<String, Double>()
    private lateinit var file: File
    private val writer = Executors.newSingleThreadExecutor()

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "taste.json")
        synchronized(lock) { load() }
    }

    /** A song was listened to until the end (or nearly). */
    fun finished(t: Track) = record(t, played = true, weight = 1.0)

    /** The listener skipped a song after [playedMs]. */
    fun skipped(t: Track, playedMs: Long) {
        if (playedMs > 60_000) record(t, played = true, weight = 0.3) // gave it a real chance
        else record(t, played = false, weight = -1.0)
    }

    fun liked(t: Track) = record(t, played = false, weight = 3.0)

    private fun record(t: Track, played: Boolean, weight: Double) {
        if (t.id.isBlank()) return
        synchronized(lock) {
            val s = songs.getOrPut(t.id) { Stat() }
            if (played) s.plays++ else if (weight < 0) s.skips++
            s.last = System.currentTimeMillis()
            artistKey(t.artist)?.let { a -> artists[a] = (artists[a] ?: 0.0) + weight }
        }
        save()
    }

    fun lastPlayed(id: String): Long = synchronized(lock) { songs[id]?.last ?: 0 }

    /** Skipped at least twice and more often than finished: don't auto-play it any more. */
    fun disliked(id: String): Boolean = synchronized(lock) {
        val s = songs[id] ?: return false
        s.skips >= 2 && s.skips > s.plays
    }

    fun playedWithin(id: String, ms: Long): Boolean {
        val l = lastPlayed(id)
        return l > 0 && System.currentTimeMillis() - l < ms
    }

    /** How much listening the app has learned from. */
    fun events(): Int = synchronized(lock) { songs.values.sumOf { it.plays + it.skips } }

    fun topArtists(n: Int): List<String> = synchronized(lock) {
        artists.entries.filter { it.value > 0 }.sortedByDescending { it.value }.take(n).map { it.key }
    }

    /** Songs you finished most recently and liked: seeds for finding similar music. */
    fun seeds(n: Int): List<String> = synchronized(lock) {
        val likedIds = MusicStore.tracksOf(MusicStore.LIKED).map { it.id }.toSet()
        songs.entries.filter { it.value.plays > 0 && it.value.plays >= it.value.skips }
            .sortedByDescending { it.value.last + (if (it.key in likedIds) 7 * DAY else 0) + it.value.plays * DAY }
            .take(n).map { it.key }
    }

    /**
     * Orders songs so the same ones don't keep repeating: never-played songs first, then the ones
     * played longest ago, shuffled within each group. Songs you keep skipping go last.
     */
    fun freshOrder(tracks: List<Track>): List<Track> {
        val now = System.currentTimeMillis()
        val hot = Recommender.hotIds()
        return tracks.distinctBy { it.id }.shuffled().sortedBy { t ->
            val last = lastPlayed(t.id)
            // Within the same freshness, songs trending right now come first.
            val fresh = when {
                disliked(t.id) -> 9
                last == 0L -> 0
                now - last > 30 * DAY -> 1
                now - last > 14 * DAY -> 2
                now - last > 7 * DAY -> 3
                now - last > 3 * DAY -> 4
                now - last > DAY -> 5
                else -> 6
            }
            fresh * 2 + if (t.id in hot) 0 else 1
        }
    }

    private fun artistKey(a: String): String? {
        val k = a.substringBefore(",").substringBefore(" & ").substringBefore(" ft").trim()
        return k.takeIf { it.isNotBlank() && !it.equals("various artists", true) }
    }

    private fun save() {
        val json = synchronized(lock) {
            JSONObject()
                .put("songs", JSONObject().apply {
                    songs.forEach { (k, s) -> put(k, JSONObject().put("p", s.plays).put("s", s.skips).put("l", s.last)) }
                })
                .put("artists", JSONObject().apply { artists.forEach { (k, v) -> put(k, v) } })
                .toString()
        }
        writer.execute {
            try {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(json)
                tmp.renameTo(file)
            } catch (e: Exception) {
                Log.w(TAG, "save failed", e)
            }
        }
    }

    private fun load() {
        if (!file.exists()) return
        try {
            val o = JSONObject(file.readText())
            o.optJSONObject("songs")?.let { s ->
                s.keys().forEach { k ->
                    val v = s.optJSONObject(k) ?: return@forEach
                    songs[k] = Stat(v.optInt("p"), v.optInt("s"), v.optLong("l"))
                }
            }
            o.optJSONObject("artists")?.let { a -> a.keys().forEach { k -> artists[k] = a.optDouble(k) } }
        } catch (e: Exception) {
            Log.w(TAG, "load failed", e)
        }
    }
}

/** Finds music: rotating collection sources, the "For you" mix and endless play. */
object Recommender {
    private const val DAY = 24 * 3600_000L

    /** Changes every 12 hours, so each update pulls from a different source. */
    fun round(): Int = (System.currentTimeMillis() / (12 * 3600_000L)).toInt()

    /** Songs for an auto-updating collection: fresh ones first, skipped-out songs dropped. */
    fun collection(query: String, old: List<String>): List<Track> {
        // Several searches ("a | b | c") are mixed together, so each kind of song shows up.
        val parts = query.split("|").map { it.trim() }.filter { it.isNotEmpty() }
        val sources = if (parts.size <= 1) listOf(YouTubeMusic.collectionTracks(query, round()))
        else parts.map { p -> runCatching { YouTubeMusic.collectionTracks(p, round()).take(40) }.getOrDefault(emptyList()) }
        val mixed = LinkedHashMap<String, Track>()
        for (i in 0 until (sources.maxOfOrNull { it.size } ?: 0)) {
            sources.forEach { src -> src.getOrNull(i)?.let { mixed.putIfAbsent(it.id, it) } }
        }
        // Songs only: no full TV episodes or hour-long jukeboxes.
        val found = mixed.values.filter { it.duration == 0L || it.duration in 60..900 }
        if (found.isEmpty()) return found
        val oldSet = old.toSet()
        val fresh = found.filter { it.id !in oldSet }
        val known = found.filter { it.id in oldSet }
        // New finds on top, then songs not heard lately, then the rest.
        return (fresh + Taste.freshOrder(known)).filterNot { Taste.disliked(it.id) }.distinctBy { it.id }.take(120)
    }

    /** The "For you" mix: similar to what you finish and like, minus what you heard this week. */
    fun forYou(): List<Track> {
        if (Taste.events() < 5) return emptyList()
        val out = LinkedHashMap<String, Track>()
        Taste.seeds(4).forEach { id ->
            runCatching { YouTubeMusic.related(id) }.getOrDefault(emptyList()).take(15).forEach { out.putIfAbsent(it.id, it) }
        }
        val lang = Prefs.musicLanguage.takeUnless { it == "Any" }?.let { "$it " } ?: ""
        Taste.topArtists(4).forEach { a ->
            runCatching { YouTubeMusic.searchSongs("$a ${lang}songs") }.getOrDefault(emptyList()).take(10)
                .forEach { out.putIfAbsent(it.id, it) }
        }
        return out.values
            .filter { it.duration == 0L || it.duration in 90..900 } // songs, not long videos
            .filterNot { Taste.disliked(it.id) || Taste.playedWithin(it.id, 7 * DAY) }
            .shuffled()
            .take(60)
    }

    const val SHUFFLE_LABEL = "Shuffle everything (hits)"

    /** Trending and top songs: what people are playing right now. */
    fun hotIds(): Set<String> =
        (MusicStore.tracksOf("top") + MusicStore.tracksOf(MusicStore.YEAR_HITS).take(2 * PER_YEAR)).mapTo(HashSet()) { it.id }

    private val OLD = listOf("2010s", "2000s", "90s", "80s")
    private const val FIRST_HIT_YEAR = 2000
    private const val PER_YEAR = 25

    /**
     * The hits of every year, newest year first: each year's best-known songs, from a
     * "<language> hit songs <year>" playlist (from this year back to 2000).
     */
    fun yearHits(language: String, stopped: () -> Boolean = { false }): List<Track> {
        val now = java.time.Year.now().value
        val out = LinkedHashMap<String, Track>()
        for (y in now downTo FIRST_HIT_YEAR) {
            if (stopped()) break
            val q = (if (language.isBlank()) "" else "$language ") + "hit songs $y"
            runCatching { YouTubeMusic.hitsOf(q, round()) }.getOrDefault(emptyList())
                .filter { (it.duration == 0L || it.duration in 90..900) && !Taste.disliked(it.id) }
                .take(PER_YEAR)
                .forEach { out.putIfAbsent(it.id, it) }
        }
        return out.values.toList()
    }

    /**
     * Everything, in the order to play it: see [ordered]. [accept] filters songs (e.g. only ones not
     * downloaded yet). Overnight downloads and songs for a weak signal use this.
     */
    fun mixAll(max: Int, perCategory: Int = 60, accept: (Track) -> Boolean = { true }): List<Track> =
        ordered(perCategory, accept, hitsOnly = false).map { it.first }.take(max)

    /** How long before a song may come round again in a shuffle; this year's hits sooner. */
    private const val REPEAT_GAP = 3 * DAY
    private const val HOT_GAP = DAY

    /**
     * Songs in play order with their group:
     *  0: hits people know: Top songs right now taking turns with the hits of every year, newest first,
     *  1: 90s and 80s hits,
     *  2: (unless [hitsOnly]) everything else: New, Trending, genres, For you, liked, downloads,
     *  3: songs heard lately, which wait until the end, oldest first, so a repeat comes days later.
     * Only songs in the music language.
     */
    private fun ordered(perCategory: Int, accept: (Track) -> Boolean, hitsOnly: Boolean): List<Pair<Track, Int>> {
        val lang = Lang.chosen()
        val ok = { t: Track -> !Taste.disliked(t.id) && Lang.fits(t, lang) && accept(t) }
        fun pick(list: List<Track>, max: Int = perCategory) = list.filter(ok).take(max)

        val hits = listOf(pick(MusicStore.tracksOf(MusicStore.YEAR_HITS), Int.MAX_VALUE), pick(MusicStore.tracksOf("top")))
        val older = listOf("90s", "80s").map { pick(Taste.freshOrder(MusicStore.tracksOf(it))) }
        val groups = mutableListOf(interleave(hits, shuffleSources = false), interleave(older))

        if (!hitsOnly) {
            // Songs found by searches in the music language; liked / downloaded / For you songs must be
            // one of these, or plainly in the language themselves.
            val searched = MusicStore.collections().filter { it.smart && it.id != "foryou" }
                .flatMapTo(HashSet()) { MusicStore.tracksOf(it.id).map { t -> t.id } }
            val inLanguage = { t: Track -> lang == null || t.id in searched || Lang.shows(t, lang) }
            val rest = mutableListOf<List<Track>>()
            MusicStore.collections().filter { it.smart && it.id !in setOf(MusicStore.YEAR_HITS, "top", "90s", "80s") }.forEach { c ->
                val list = MusicStore.tracksOf(c.id).let { if (c.id == "foryou") it.filter(inLanguage) else it }
                rest += pick(Taste.freshOrder(list))
            }
            rest += pick(Taste.freshOrder(MusicStore.tracksOf(MusicStore.LIKED).filter(inLanguage)))
            rest += pick(Taste.freshOrder(MusicStore.tracksOf(MusicStore.DOWNLOADS).filter(inLanguage)))
            groups += interleave(rest)
        }

        val seen = HashSet<String>()
        val out = mutableListOf<Pair<Track, Int>>()
        groups.forEachIndexed { group, songs -> songs.forEach { if (seen.add(it.id)) out += it to group } }
        val thisYear = MusicStore.tracksOf(MusicStore.YEAR_HITS).take(PER_YEAR).mapTo(HashSet()) { it.id }
        val (later, now) = out.partition { (t, _) -> Taste.playedWithin(t.id, if (t.id in thisYear) HOT_GAP else REPEAT_GAP) }
        return now + later.sortedBy { Taste.lastPlayed(it.first.id) }.map { it.first to 3 }
    }

    /**
     * "Shuffle everything": only songs that were hits, this year's first and then back year by year,
     * then 90s and 80s hits (see [ordered]). Without signal or with a weak one, songs already on the
     * phone come first so nothing waits; on mobile data, songs on the phone come first within each
     * group, to save data.
     */
    fun shuffleAll(ctx: android.content.Context, max: Int = 400): List<Track> {
        // Until the hits are loaded (first start), everything.
        val mix = ordered(perCategory = 400, accept = { true }, hitsOnly = true)
            .ifEmpty { ordered(perCategory = 400, accept = { true }, hitsOnly = false) }
        val onPhone = { t: Track -> MusicCache.availableOffline(t.id) }
        val list = when {
            MusicPlayer.offlineNow(ctx) || Net.isWeak(ctx) -> mix.map { it.first }.partition(onPhone).let { (a, b) -> a + b }
            Net.isMetered(ctx) -> mix.sortedBy { (t, group) -> group * 2 + if (onPhone(t)) 0 else 1 }.map { it.first }
            else -> mix.map { it.first }
        }
        return list.take(max)
    }

    /**
     * Songs on the phone (downloaded or fully cached) to play while the signal is weak or gone.
     * Picked so it doesn't feel like a repeat: nothing already in the queue, songs not heard lately
     * first (anything from the last 3 days last), categories taking turns, and never the same singer
     * twice within a few songs.
     */
    fun fromPhone(exclude: Set<String>, recentArtists: List<String>, n: Int): List<Track> {
        val pool = mixAll(max = Int.MAX_VALUE, perCategory = 400) { it.id !in exclude && MusicCache.availableOffline(it.id) }
            .toMutableList()
        val lastArtists = ArrayDeque(recentArtists.map { artistKey(it) }.takeLast(3))
        val out = mutableListOf<Track>()
        while (out.size < n && pool.isNotEmpty()) {
            // The first song whose singer wasn't just heard (within the first 30, to keep the fresh order).
            val i = pool.take(30).indexOfFirst { artistKey(it.artist) !in lastArtists }.takeIf { it >= 0 } ?: 0
            val t = pool.removeAt(i)
            out += t
            lastArtists.addLast(artistKey(t.artist))
            if (lastArtists.size > 3) lastArtists.removeFirst()
        }
        return out
    }

    private fun artistKey(a: String): String =
        a.substringBefore(",").substringBefore(" & ").substringBefore(" ft").trim().lowercase()

    /** The lists take turns, one song each. */
    private fun interleave(sources: List<List<Track>>, shuffleSources: Boolean = true): List<Track> {
        val queues = sources.filter { it.isNotEmpty() }.map { it.toMutableList() }
            .let { if (shuffleSources) it.shuffled() else it }.toMutableList()
        val out = LinkedHashMap<String, Track>()
        while (queues.isNotEmpty()) {
            val iter = queues.iterator()
            while (iter.hasNext()) {
                val q = iter.next()
                var added = false
                while (q.isNotEmpty() && !added) {
                    val t = q.removeAt(0)
                    if (out.putIfAbsent(t.id, t) == null) added = true
                }
                if (q.isEmpty()) iter.remove()
            }
        }
        return out.values.toList()
    }

    /** More songs like [seed] for when the queue runs out. */
    fun more(seed: String, exclude: Set<String>): List<Track> =
        runCatching { YouTubeMusic.related(seed) }.getOrDefault(emptyList())
            .filter { it.id !in exclude && (it.duration == 0L || it.duration in 90..900) && Lang.fits(it) }
            .filterNot { Taste.disliked(it.id) || Taste.playedWithin(it.id, 3 * DAY) }
            .take(10)
}
