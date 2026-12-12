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
            "tamil|hindi|telugu|malayalam|kannada|english|for)\\b"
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
    /** A topic to learn about, not a song: "Airbus vs Boeing", "women's struggle", "how a turbo works". */
    private val topic = Regex(
        "\\b(vs|versus|how|why|explained|explainer|explain|review|comparison|compare|compared|difference|documentary|" +
            "history|analysis|facts|tutorial|struggle|struggles|biography|podcast|podcasts|interview|interviews|" +
            "lecture|debate|discussion|case study|truth|secret|secrets|mystery|crisis|economy|science)\\b"
    )
    private val liveWord = Regex("\\b(live|now live|live stream)\\b")

    private val everything = Regex("\\b(everything|anything|something|all|shuffle|random|surprise me|any)\\b")
    private val videoWords = Regex("\\b(video|videos|youtube|you tube)\\b")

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

        // "play music", "shuffle everything", "play anything"
        if (rest(q).isEmpty() || rest(q, everything).isEmpty()) {
            return Result("Shuffle everything", Recommender.shuffleAll(ctx)).orNullIfEmpty()
        }

        // A built-in collection: "trending songs", "play my liked songs", "90s hits"
        for ((re, id) in collections) {
            if (re.containsMatchIn(q) && rest(q, re).isEmpty()) {
                val tracks = MusicStore.tracksOf(id)
                if (tracks.isNotEmpty()) return Result(MusicStore.name(id).ifBlank { id }, Taste.freshOrder(tracks))
            }
        }

        // A genre / mood: "gym songs", "some love songs", "road trip music"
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

        // "Tamil news", "Tamil news live", "Sadhguru speech", "comedy": YouTube videos as audio.
        if (spoken.containsMatchIn(q)) spokenContent(q)?.let { return it }

        // "Airbus vs Boeing", "women's struggle": the best YouTube video on it, as audio.
        if (topic.containsMatchIn(q)) topVideos(q)?.let { return it }

        // "Vaathi Coming video", "play X on YouTube": a YouTube video as audio, then similar ones.
        if (videoWords.containsMatchIn(q)) {
            val search = rest(q, videoWords).ifBlank { q }
            val first = runCatching { YouTubeMusic.searchVideos(search).items.firstOrNull()?.track }.getOrNull()
            if (first != null) {
                val more = runCatching { YouTubeMusic.related(first.id) }.getOrDefault(emptyList()).take(25)
                return Result("YouTube: ${first.title}", listOf(first) + more)
            }
        }

        // Anything else: a song, artist, album or film. Top match first, then the other results.
        val search = q.replace(Regex("\\b(play|please|on drive ?tube|drive ?tube|can you|could you)\\b"), " ").trim()
        val songs = runCatching { YouTubeMusic.searchSongs(search) }.getOrDefault(emptyList())
        // Only when the song really is what was asked for (its name or singer has the words said):
        // otherwise it's a topic, and a YouTube video fits better than an unrelated song.
        if (songs.isNotEmpty() && matches(search, songs.first())) return Result(songs.first().title, songs)
        topVideos(q)?.let { return it }
        if (songs.isNotEmpty()) return Result(songs.first().title, songs)
        val videos = runCatching { YouTubeMusic.searchVideos(search).items.map { it.track } }.getOrDefault(emptyList())
        if (videos.isNotEmpty()) return Result(videos.first().title, videos)
        return null
    }

    private val small = setOf("the", "and", "for", "with", "from", "about", "your", "you", "our", "this", "that", "what", "on", "of", "in")

    /** At least half of the words said appear in the song's name or singer. */
    private fun matches(query: String, t: Track): Boolean {
        val words = query.replace("'", "").split(" ").filter { it.length >= 3 && it !in small }
        if (words.isEmpty()) return true
        val text = normalize(t.title + " " + t.artist).replace("'", "")
        val hits = words.count { w -> text.contains(w.removeSuffix("s")) }
        return hits * 2 >= words.size
    }

    /** YouTube videos (not YouTube Music) for a topic, best first. */
    private fun topVideos(q: String): Result? {
        val search = q.replace(Regex("\\b(play|please|put on|start|on drive ?tube|drive ?tube|can you|could you|on youtube|youtube|video|videos)\\b"), " ")
            .replace(Regex("\\s+"), " ").trim().ifEmpty { return null }
        val found = runCatching { YouTubeMusic.searchVideos(search).items.map { it.track } }.getOrDefault(emptyList())
            .filterNot { YouTubeMusic.isLive(it.id) }.take(12)
        if (found.isEmpty()) return null
        return Result("YouTube: ${found.first().title}", found)
    }

    private fun spokenContent(q: String): Result? {
        val wantLive = liveWord.containsMatchIn(q)
        var search = q.replace(Regex("\\b(play|please|put on|start|on drive ?tube|drive ?tube|can you|could you|on youtube|youtube)\\b"), " ")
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
                } else if (MusicPlayer.playTracks(activity, r.tracks, 0)) {
                    Toast.makeText(activity, "Playing: ${r.label}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
