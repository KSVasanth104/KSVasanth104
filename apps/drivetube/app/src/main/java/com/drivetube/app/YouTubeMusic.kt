package com.drivetube.app

import android.content.Context
import android.net.Uri
import android.util.Log
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

enum class Quality {
    SAVER, NORMAL, HIGH;

    companion object {
        /** Streaming: in "auto" mode, the best stream on Wi-Fi and data saver on mobile data or a weak signal. */
        fun forStreaming(ctx: Context): Quality = when (Prefs.audioQuality) {
            "saver" -> SAVER
            "normal" -> if (Net.isWeak(ctx)) SAVER else NORMAL
            "high" -> if (Net.isWeak(ctx)) SAVER else HIGH
            else -> if (Net.isMetered(ctx) || Net.isWeak(ctx)) SAVER else HIGH
        }

        /** Downloads: in "auto" mode, the best stream on Wi-Fi (overnight), data saver on mobile data. */
        fun forDownload(ctx: Context): Quality = when (Prefs.audioQuality) {
            "saver" -> SAVER
            "normal" -> NORMAL
            "high" -> HIGH
            else -> if (Net.isMetered(ctx)) SAVER else HIGH
        }
    }
}

/** A YouTube video shown with its thumbnail in the YouTube tab. */
data class Video(val track: Track, val info: String)

class VideoPage(val items: List<Video>, val next: Page?)

data class AudioSource(val url: String, val headers: Map<String, String>, val suffix: String, val expiresAt: Long)

/** YouTube / YouTube Music access through NewPipe Extractor: search, playlists, audio-only streams. */
object YouTubeMusic {
    private const val TAG = "YouTubeMusic"
    private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    private val sources = ConcurrentHashMap<String, AudioSource>()
    private val infos = object : LinkedHashMap<String, Pair<Long, StreamInfo>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, StreamInfo>>?) = size > 30
    }

    private val yt get() = ServiceList.YouTube

    fun init() {
        val locale = Locale.getDefault()
        val country = locale.country.takeIf { it.length == 2 } ?: "US"
        NewPipe.init(OkHttpDownloader(), Localization.fromLocale(locale), ContentCountry(country))
    }

    // ---------------- audio streams ----------------

    /**
     * Audio-only stream for a video. [preferM4a]: pick AAC/.m4a (plays everywhere, also in
     * Google Drive) over WebM/Opus.
     */
    fun audio(id: String, q: Quality, preferM4a: Boolean = false): AudioSource {
        val key = "$id:$q:$preferM4a"
        sources[key]?.let { if (it.expiresAt > System.currentTimeMillis() + 120_000) return it }
        val info = streamInfo(id)
        val all = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        if (all.isEmpty()) throw IOException("No audio stream for $id")
        val streams = if (preferM4a) all.filter { it.format == MediaFormat.M4A }.ifEmpty { all } else all
        // YouTube now also offers ~30 kbps "ultra low" streams that sound muffled; never pick those
        // unless nothing else exists.
        val usable = streams.filter { kbps(it) >= 48 }.ifEmpty { streams }
        val pick = when (q) {
            Quality.SAVER -> usable.minBy { abs(kbps(it) - 64) }
            Quality.HIGH -> usable.maxBy { kbps(it) }
            Quality.NORMAL -> (usable.filter { kbps(it) >= 96 }.ifEmpty { usable }).minBy { abs(kbps(it) - 140) }
        }
        val url = pick.content
        val expire = Uri.parse(url).getQueryParameter("expire")?.toLongOrNull()?.times(1000)
            ?: (System.currentTimeMillis() + 3 * 3600_000L)
        return AudioSource(url, headersFor(url), pick.format?.suffix ?: "m4a", expire).also { sources[key] = it }
    }

    /** Forget cached stream links (e.g. after a download or playback error). */
    fun forget(id: String) {
        sources.keys.removeAll { it.startsWith("$id:") }
        synchronized(infos) { infos.remove(id) }
    }

    fun track(id: String): Track {
        val info = streamInfo(id)
        return Track(id, info.name ?: "", cleanArtist(info.uploaderName), info.duration.coerceAtLeast(0))
    }

    /** "Song radio": songs YouTube suggests after this one. */
    fun related(id: String): List<Track> =
        streamInfo(id).relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull(::toTrack)

    private fun streamInfo(id: String): StreamInfo {
        synchronized(infos) {
            infos[id]?.let { (at, info) -> if (System.currentTimeMillis() - at < 3600_000L) return info }
        }
        val info = StreamInfo.getInfo(yt, "https://www.youtube.com/watch?v=$id")
        synchronized(infos) { infos[id] = System.currentTimeMillis() to info }
        return info
    }

    private fun kbps(s: AudioStream): Int = when {
        s.averageBitrate > 0 -> s.averageBitrate
        s.bitrate > 0 -> s.bitrate / 1000
        else -> 128
    }

    /** googlevideo.com expects headers that match the YouTube client the link was made for. */
    private fun headersFor(url: String): Map<String, String> {
        val client = try {
            Uri.parse(url).getQueryParameter("c")?.uppercase() ?: ""
        } catch (_: Exception) {
            ""
        }
        return when {
            client.startsWith("ANDROID") -> mapOf(
                "User-Agent" to (helperUserAgent("getAndroidUserAgent")
                    ?: "com.google.android.youtube/19.28.35 (Linux; U; Android 14) gzip")
            )
            client.startsWith("IOS") -> mapOf(
                "User-Agent" to (helperUserAgent("getIosUserAgent")
                    ?: "com.google.ios.youtube/19.28.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)")
            )
            else -> mapOf(
                "User-Agent" to DESKTOP_UA,
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/",
            )
        }
    }

    private fun helperUserAgent(method: String): String? = try {
        Class.forName("org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper")
            .getMethod(method, Localization::class.java)
            .invoke(null, null) as? String
    } catch (_: Throwable) {
        null
    }

    // ---------------- search & playlists ----------------

    fun searchSongs(query: String): List<Track> =
        search(query, "music_songs").filterIsInstance<StreamInfoItem>().mapNotNull(::toTrack)

    /** YouTube video search (all videos, not just YouTube Music), page by page. */
    /** Videos that are live streams (news channels and the like): played through HLS, never cached. */
    val liveIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun isLive(id: String) = id in liveIds

    /** The live stream's HLS address. */
    fun liveUrl(id: String): String =
        streamInfo(id).hlsUrl?.takeIf { it.isNotBlank() } ?: throw IOException("$id is not live")

    fun searchVideos(query: String, page: Page? = null, includeLive: Boolean = false): VideoPage {
        val handler = yt.searchQHFactory.fromQuery(query, listOf("videos"), "")
        val items: List<InfoItem>
        val next: Page?
        if (page == null) {
            val info = SearchInfo.getInfo(yt, handler)
            items = info.relatedItems
            next = info.nextPage
        } else {
            val more = SearchInfo.getMoreItems(yt, handler, page)
            items = more.items
            next = more.nextPage
        }
        val videos = items.filterIsInstance<StreamInfoItem>()
            .filter { v ->
                val live = v.streamType == StreamType.LIVE_STREAM || v.streamType == StreamType.AUDIO_LIVE_STREAM
                if (live && includeLive) MediaUrls.videoId(v.url)?.let { liveIds.add(it) }
                v.duration > 0 || (live && includeLive)
            }
            .mapNotNull { v -> toTrack(v)?.let { Video(it, videoInfo(v)) } }
        return VideoPage(videos, if (Page.isValid(next)) next else null)
    }

    private fun videoInfo(v: StreamInfoItem): String {
        val views = v.viewCount.let {
            when {
                it >= 1_000_000_000 -> "%.1fB views".format(it / 1e9)
                it >= 1_000_000 -> "%.1fM views".format(it / 1e6)
                it >= 1_000 -> "%.0fK views".format(it / 1e3)
                it > 0 -> "$it views"
                else -> null
            }
        }
        return listOfNotNull(cleanArtist(v.uploaderName).takeIf { it.isNotBlank() }, views, v.textualUploadDate)
            .joinToString(" · ")
    }

    private fun search(query: String, filter: String): List<InfoItem> {
        val handler = yt.searchQHFactory.fromQuery(query, listOf(filter), "")
        return SearchInfo.getInfo(yt, handler).relatedItems
    }

    fun playlistTracks(url: String, max: Int = 150): List<Track> {
        val plUrl = normalizePlaylistUrl(url)
        val info = PlaylistInfo.getInfo(yt, plUrl)
        val out = info.relatedItems.mapNotNull(::toTrack).toMutableList()
        var page: Page? = info.nextPage
        while (Page.isValid(page) && out.size < max) {
            val more = PlaylistInfo.getMoreItems(yt, plUrl, page)
            out += more.items.mapNotNull(::toTrack)
            page = more.nextPage
        }
        return out.distinctBy { it.id }.take(max)
    }

    /**
     * Fills an auto-updating collection: the best matching YouTube Music playlist for the query,
     * or a pasted playlist link, falling back to a song search.
     */
    /**
     * Songs for an auto-updating collection. [round] changes every update, so each time the songs
     * come from a different mix of playlists instead of the same top one.
     */
    /**
     * One year's hits ("tamil hit songs 2019"): the songs of a hits playlist for that year, in the
     * playlist's order. A different one of the top playlists each [round], for variety.
     */
    fun hitsOf(query: String, round: Int = 0): List<Track> {
        val lists = runCatching { search(query, "music_playlists").filterIsInstance<PlaylistInfoItem>().take(3) }
            .getOrDefault(emptyList())
        if (lists.isNotEmpty()) {
            val start = Math.floorMod(round, lists.size)
            for (i in lists.indices) {
                val t = runCatching { playlistTracks(lists[(start + i) % lists.size].url, 40) }.getOrDefault(emptyList())
                if (t.size >= 10) return t
            }
        }
        return searchSongs(query)
    }

    fun collectionTracks(query: String, round: Int = 0): List<Track> {
        val q = query.trim()
        if (q.startsWith("http") && q.contains("list=")) return playlistTracks(q)
        val lists = try {
            search(q, "music_playlists").filterIsInstance<PlaylistInfoItem>().take(8)
        } catch (e: Exception) {
            Log.w(TAG, "playlist search failed for $q", e)
            emptyList()
        }
        val picked = mutableListOf<List<Track>>()
        if (lists.isNotEmpty()) {
            val start = Math.floorMod(round, lists.size)
            for (i in lists.indices) {
                if (picked.size >= 2) break
                val pl = lists[(start + i) % lists.size]
                try {
                    val t = playlistTracks(pl.url, 80)
                    if (t.size >= 10) picked += t.shuffled()
                } catch (e: Exception) {
                    Log.w(TAG, "playlist ${pl.url} failed", e)
                }
            }
        }
        val songs = try {
            searchSongs(q)
        } catch (e: Exception) {
            if (picked.isEmpty()) throw e
            emptyList()
        }
        picked += songs
        // Interleave the sources so the collection mixes them.
        val out = LinkedHashMap<String, Track>()
        val longest = picked.maxOf { it.size }
        for (i in 0 until longest) picked.forEach { src -> src.getOrNull(i)?.let { out.putIfAbsent(it.id, it) } }
        return out.values.toList()
    }

    private fun normalizePlaylistUrl(url: String): String {
        val list = try {
            Uri.parse(url).getQueryParameter("list")
        } catch (_: Exception) {
            null
        }
        return if (list != null) "https://www.youtube.com/playlist?list=$list" else url
    }

    private fun toTrack(item: StreamInfoItem): Track? {
        val id = MediaUrls.videoId(item.url) ?: return null
        return Track(id, item.name ?: "", cleanArtist(item.uploaderName), item.duration.coerceAtLeast(0))
    }

    private fun cleanArtist(name: String?): String = (name ?: "").removeSuffix(" - Topic").trim()

    /** Lets NewPipe Extractor make its web requests through OkHttp. */
    private class OkHttpDownloader : Downloader() {
        override fun execute(request: Request): Response {
            val method = request.httpMethod()
            val data = request.dataToSend()
            val body = when {
                data != null -> data.toRequestBody()
                method == "POST" || method == "PUT" -> ByteArray(0).toRequestBody()
                else -> null
            }
            val builder = okhttp3.Request.Builder()
                .url(request.url())
                .method(method, body)
                .header("User-Agent", DESKTOP_UA)
            request.headers().forEach { (name, values) ->
                builder.removeHeader(name)
                values.forEach { builder.addHeader(name, it) }
            }
            return Net.client.newCall(builder.build()).execute().use { r ->
                if (r.code == 429) throw ReCaptchaException("reCaptcha challenge requested", request.url())
                Response(r.code, r.message, r.headers.toMultimap(), r.body?.string(), r.request.url.toString())
            }
        }
    }
}
