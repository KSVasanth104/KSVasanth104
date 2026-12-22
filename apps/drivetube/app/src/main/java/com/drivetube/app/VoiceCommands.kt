package com.drivetube.app

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Understands spoken requests ("play gym songs", "play Anirudh songs", "shuffle everything",
 * "play Vaathi Coming video", "trending Tamil songs") and turns them into songs to play.
 * Used by Android Auto / Google Assistant voice search and the microphone button in the app.
 */
object VoiceCommands {

    class Result(val label: String, val tracks: List<Track>)

    private val bg = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private val filler = Regex(
        "\\b(please|play|playing|put on|start|listen to|i want to hear|i want|can you|could you|me|some|a|an|the|" +
            "song|songs|music|track|tracks|playlist|mix|collection|hits|on drive ?tube|from drive ?tube|in drive ?tube|drive ?tube|" +
            "tamil|hindi|telugu|malayalam|kannada|english|for|my)\\b"
    )

    private val collections = listOf(
        Regex("\\b(for me|for you|my mix|recommended|what i like)\\b") to "foryou",
        Regex("\\b(trending|viral|popular now|chart|charts)\\b") to "trending",
        Regex("\\b(new|newest|latest|new release|new releases|recent)\\b") to "new",
        Regex("\\b(top|best)\\b") to "top",
        Regex("\\b(liked|favou?rites?|my favou?rites?)\\b") to MusicStore.LIKED,
        Regex("\\b(downloads?|downloaded|offline)\\b") to MusicStore.DOWNLOADS,
        Regex("\\b(80s|eighties|80's)\\b") to "80s",
        Regex("\\b(90s|nineties|90's)\\b") to "90s",
        Regex("\\b(2000s|two thousands)\\b") to "2000s",
        Regex("\\b(2010s)\\b") to "2010s",
        Regex("\\b(2020s)\\b") to "2020s",
    )

    private val moods = listOf(
        Regex("\\b(gym|workout|work out|exercise|running|fitness)\\b") to "gym",
        Regex("\\b(motivation|motivational|inspiring|inspirational)\\b") to "motivation",
        Regex("\\b(philosophy|philosophical|thathuva|thathuvam)\\b") to "philosophy",
        Regex("\\b(love|romantic|romance)\\b") to "love",
        Regex("\\b(travel|road trip|driving|drive|journey|long drive)\\b") to "travel",
        Regex("\\b(melody|melodies|melodious)\\b") to "melody",
        Regex("\\b(party|dance|dancing|kuthu)\\b") to "party",
        Regex("\\b(sad|breakup|heartbreak|emotional)\\b") to "sad",
        Regex("\\b(devotional|god|bhakti|prayer|temple)\\b") to "devotional",
        Regex("\\b(chill|lofi|lo fi|relax|relaxing)\\b") to "chill",
        Regex("\\b(sleep|sleeping|calm|peaceful)\\b") to "sleep",
        Regex("\\b(bgm|instrumental|background music)\\b") to "bgm",
        Regex("\\b(indie|independent|album)\\b") to "indie",
    )

    /** Talk, not music: goes to YouTube videos (played as audio). */
    private val spoken = Regex(
        "\\b(news|headlines|bulletin|podcast|podcasts|interview|interviews|speech|speeches|debate|talk show|" +
            "comedy|stand ?up|story|stories|kathai|kadhai|audiobook|audio book|sermon|pravachanam|discourse|" +
            "commentary|cricket|match|live|documentary|lecture|class|explained|seithigal|seithikal|seithi|seydhigal)\\b|" +
            "செய்திகள்|செய்தி"
    )
    /**
     * Asking for music: "… songs", "… music", "… paatu", "… lyrics", "<song> by <singer>". Google drops
     * a trailing "song" ("Airbus vs Boeing song" arrives as "Airbus versus Boeing"), so the others matter.
     */
    private val musicWord = Regex(
        "\\b(song|songs|music|track|tracks|album|albums|playlist|bgm|hits|lyrics|lyric|paatu|paattu|paadal|paadalgal)\\b|" +
            "பாட்டு|பாடல்|\\w \\bby\\b \\w"
    )


    /** "… on YouTube": a YouTube video, played as audio, never one of the playlists. */
    private val youTubeWord = Regex("\\b(youtube|you tube)\\b")

    private val liveWord = Regex("\\b(live|now live|live stream)\\b")

    private val everything = Regex("\\b(everything|anything|something|all|shuffle|random|surprise me|any)\\b")

    fun normalize(raw: String): String =
        raw.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}' ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** What's left after removing words like "play", "some", "songs". */
    private fun rest(q: String, remove: Regex? = null): String {
        var s = q
        if (remove != null) s = remove.replace(s, " ")
        return filler.replace(s, " ").replace(Regex("\\s+"), " ").trim()
    }

    /** Blocking (may search YouTube). Returns null when nothing matched. */
    fun resolve(ctx: Context, raw: String): Result? {
        val q = normalize(raw)
        val offline = MusicPlayer.offlineNow(ctx)
        // Songs only when asked for by name: "play Vaathi Coming song", "Anirudh songs", "gym music".
        // Anything else ("Airbus vs Boeing", "podcast on women's struggle") is a YouTube video, as audio.
        val wantsMusic = musicWord.containsMatchIn(q)

        // "Play Vaathi Coming on YouTube", "play love songs on YouTube": straight to YouTube.
        if (youTubeWord.containsMatchIn(q) && !offline) {
            if (spoken.containsMatchIn(q)) spokenContent(q)?.let { return it }
            topVideos(q)?.let { return it }
        }

        // "play music", "shuffle everything", "play anything"
        if (rest(q).isEmpty() || rest(q, everything).isEmpty()) {
            return Result("Shuffle everything", Recommender.shuffleAll(ctx)).orNullIfEmpty()
        }

        // One of the playlists by name: "play travel songs", "play my gym playlist", "Trending Tamil songs".
        val wanted = rest(q)
        MusicStore.collections().firstOrNull { c -> rest(normalize(c.name)) == wanted }?.let { c ->
            val tracks = MusicStore.tracksOf(c.id)
            if (tracks.isNotEmpty()) return Result(c.name, if (c.id == "trending" || c.id == "top") tracks else Taste.freshOrder(tracks))
        }

        // A built-in playlist: "trending songs", "90s hits", "play my liked songs". The word alone
        // counts too ("trending", "90s"): Google drops "songs".
        for ((re, id) in collections) {
            if (re.containsMatchIn(q) && rest(q, re).isEmpty()) {
                val tracks = MusicStore.tracksOf(id)
                if (tracks.isNotEmpty()) return Result(MusicStore.name(id).ifBlank { id }, if (id == "trending" || id == "top") tracks else Taste.freshOrder(tracks))
            }
        }

        // A genre / mood playlist: "love songs", "gym", "travel" (Google drops "songs": "play travel
        // songs" arrives as "travel"). "… on YouTube" was handled above.
        for ((re, key) in moods) {
            if (re.containsMatchIn(q) && rest(q, re).isEmpty()) {
                val id = "mood_$key"
                if (!MusicStore.hasMood(key)) MusicStore.addMoods(listOf(key))
                val have = MusicStore.tracksOf(id)
                if (have.isNotEmpty()) return Result(MusicStore.collection(id)?.name ?: key, Taste.freshOrder(have))
                if (offline) break
                val c = MusicStore.collection(id) ?: break
                val found = runCatching {
                    Recommender.collection(MusicStore.searchText(c.query ?: return@runCatching emptyList()), emptyList())
                }.getOrDefault(emptyList())
                if (found.isNotEmpty()) {
                    MusicStore.updateCollection(id, found)
                    return Result(c.name, found)
                }
            }
        }

        if (offline) return offlineMatch(q)

        if (!wantsMusic) {
            // "Tamil news", "Tamil news live": today's bulletins or a live channel.
            if (spoken.containsMatchIn(q)) spokenContent(q)?.let { return it }
            // Everything else: the best YouTube videos on it, played as audio...
            val videos = topVideos(q)
            // ...unless it's a film or a song: Google drops the word "songs" ("Motha Rathiri songs" arrives as
            // "Motha Rathiri"), but YouTube then answers with trailers, video songs and jukeboxes.
            if (videos != null && !wantsVideo.containsMatchIn(q) && isFilmOrSong(videos.tracks)) {
                VoiceLog.add("\"$raw\" looks like a film or song: playing songs")
            } else if (videos != null) {
                return videos
            }
        }

        // A song, singer, album or film. Top match first, then the other results.
        val search = q.replace(Regex("\\b(play|please|on drive ?tube|drive ?tube|can you|could you|song|songs|paatu|paattu|paadal)\\b|பாட்டு|பாடல்"), " ")
            .replace(Regex("\\s+"), " ").trim().ifEmpty { q }
        val songs = runCatching { YouTubeMusic.searchSongs(search) }.getOrDefault(emptyList())
        if (songs.isNotEmpty()) return Result(songs.first().title, songs)
        topVideos(q)?.let { return it }
        return null
    }

    /** Asking for the video itself: "Leo trailer", "Motha Rathiri full movie", "… interview". */
    private val wantsVideo = Regex(
        "\\b(trailer|teaser|movie|full movie|film|video|videos|interview|review|scene|scenes|comedy|speech|vlog|vlogs|" +
            "podcast|news|explained|documentary|vs|versus)\\b"
    )
    private val filmOrSong = Regex(
        "\\b(trailer|teaser|full movie|jukebox|video song|video songs|lyric|lyrics|lyrical|audio song|audio songs|" +
            "song|songs|first single|single|bgm|ost|soundtrack|promo song|audio launch)\\b|பாடல்|பாட்டு"
    )

    /** At least 3 of the top 10 videos are trailers, video songs or jukeboxes: it's a film or a song. */
    private fun isFilmOrSong(videos: List<Track>): Boolean =
        videos.take(10).count { filmOrSong.containsMatchIn(normalize(it.title)) } >= 3

    /** YouTube videos (not YouTube Music) for a topic, best first. */
    private fun topVideos(q: String): Result? {
        val search = q.replace(Regex("\\b(play|please|put on|start|on drive ?tube|drive ?tube|can you|could you|on youtube|on you tube|youtube|you tube|video|videos)\\b"), " ")
            .replace(Regex("\\s+"), " ").trim().ifEmpty { return null }
        val found = runCatching { YouTubeMusic.searchVideos(search).items.map { it.track } }.getOrDefault(emptyList())
            .filterNot { YouTubeMusic.isLive(it.id) }.take(12)
        if (found.isEmpty()) return null
        return Result("YouTube: ${found.first().title}", found)
    }

    private fun spokenContent(q: String): Result? {
        val wantLive = liveWord.containsMatchIn(q)
        var search = q.replace(Regex("\\b(play|please|put on|start|on drive ?tube|drive ?tube|can you|could you|on youtube|on you tube|youtube|you tube)\\b"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val isNews = Regex("\\b(news|headlines|bulletin|seithigal|seithikal|seithi|seydhigal)\\b|செய்தி").containsMatchIn(q)
        if (isNews && !wantLive && !Regex("\\b(today|latest|now)\\b").containsMatchIn(search)) search += " today"
        if (isNews && Regex("\\b(tamil|hindi|telugu|malayalam|kannada|english)\\b").containsMatchIn(search).not()) {
            Prefs.musicLanguage.takeUnless { it == "Any" }?.let { search = "${it.lowercase()} $search" }
        }
        val found = runCatching { YouTubeMusic.searchVideos(search, includeLive = wantLive).items.map { it.track } }
            .getOrDefault(emptyList())
        if (found.isEmpty()) return null
        val list = if (wantLive) {
            val lives = found.filter { YouTubeMusic.isLive(it.id) }
            (lives.ifEmpty { found }).take(8)
        } else {
            found.filterNot { YouTubeMusic.isLive(it.id) }.take(12)
        }
        if (list.isEmpty()) return null
        val first = list.first()
        val label = (if (YouTubeMusic.isLive(first.id)) "LIVE: " else "YouTube: ") + first.title
        return Result(label, list)
    }

    /** No connection: look through songs on the phone. */
    private fun offlineMatch(q: String): Result? {
        val words = rest(q).split(" ").filter { it.length >= 3 }
        val onPhone = (MusicStore.tracksOf(MusicStore.DOWNLOADS) + MusicStore.tracksOf(MusicStore.RECENT))
            .distinctBy { it.id }.filter { MusicCache.availableOffline(it.id) }
        val hits = onPhone.filter { t ->
            val text = (t.title + " " + t.artist).lowercase()
            words.any { text.contains(it) }
        }
        return when {
            hits.isNotEmpty() -> Result("${hits.size} songs on your phone", hits)
            onPhone.isNotEmpty() -> Result("No signal: your downloads", Taste.freshOrder(onPhone))
            else -> null
        }
    }

    private fun Result.orNullIfEmpty() = if (tracks.isEmpty()) null else this

    /** For the microphone button and assistant requests that open the app. */
    fun handle(activity: Activity, raw: String) {
        val q = normalize(raw)
        val c = MusicPlayer.controller
        when {
            Regex("^(pause|stop|stop music|pause music)$").matches(q) -> { MusicPlayer.pause(); return }
            Regex("^(next|skip|next song|skip song|skip this)$").matches(q) -> { c?.seekToNext(); return }
            Regex("^(previous|back|previous song|go back)$").matches(q) -> { c?.seekToPrevious(); return }
            Regex("^(resume|continue|play again)$").matches(q) -> { c?.play(); return }
        }
        // "What is inflation", "let's talk": a spoken conversation with Gemini.
        if (Gemini.isQuestion(raw)) {
            TalkActivity.open(activity, if (Gemini.isTalkStart(raw)) null else raw)
            return
        }
        Toast.makeText(activity, "Finding \"$raw\"…", Toast.LENGTH_SHORT).show()
        bg.execute {
            val r = runCatching { resolve(activity.applicationContext, raw) }.getOrNull()
            main.post {
                if (r == null) {
                    Toast.makeText(activity, "Couldn't find \"$raw\"", Toast.LENGTH_LONG).show()
                } else if (MusicPlayer.playTracks(activity, r.tracks, 0, from = r.label)) {
                    Toast.makeText(activity, "Playing: ${r.label}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
