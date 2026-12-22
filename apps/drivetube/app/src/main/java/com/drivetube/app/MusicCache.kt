package com.drivetube.app

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.util.concurrent.TimeUnit
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Audio data path:
 *  - downloaded songs play from local files (no data),
 *  - streamed songs are kept in a 400 MB cache, so replaying them is free and works offline,
 *  - the stream link is looked up only when the song isn't cached ("yt://track/<id>" URIs).
 */
object MusicCache {
    private lateinit var app: Context
    lateinit var cache: SimpleCache
        private set

    fun init(ctx: Context) {
        app = ctx.applicationContext
        cache = SimpleCache(
            File(ctx.cacheDir, "audio"),
            LeastRecentlyUsedCacheEvictor(400L * 1024 * 1024),
            StandaloneDatabaseProvider(app),
        )
        dropLowQualityOnce()
    }

    /**
     * Songs cached by older versions in data-saver quality could be as low as 30 kbps. Forget them
     * once, so they stream again in the better quality.
     */
    private fun dropLowQualityOnce() {
        val sp = androidx.preference.PreferenceManager.getDefaultSharedPreferences(app)
        if (sp.getBoolean("cache_quality_v2", false)) return
        sp.edit().putBoolean("cache_quality_v2", true).apply()
        Thread {
            runCatching {
                cache.keys.toList().forEach { key ->
                    val q = runCatching { cache.getContentMetadata(key).get(QUALITY_KEY, null as String?) }.getOrNull()
                    if (q == Quality.SAVER.name) runCatching { cache.removeResource(key) }
                }
            }
        }.start()
    }

    /**
     * One shared connection pool. Short timeouts: when the signal comes back, a dead connection is
     * dropped within seconds and a fresh one takes over, instead of hanging for half a minute.
     */
    private val http: OkHttpDataSource.Factory by lazy {
        OkHttpDataSource.Factory(
            Net.client.newBuilder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()
        )
    }

    fun isCached(id: String): Boolean = try {
        val len = ContentMetadata.getContentLength(cache.getContentMetadata(id))
        len > 0 && cache.isCached(id, 0, len)
    } catch (_: Exception) {
        false
    }

    fun availableOffline(id: String): Boolean = MusicStore.downloadPath(id) != null || isCached(id)

    private val local: DataSource.Factory by lazy { DefaultDataSource.Factory(app, http) }

    /** YouTube audio, fetched in 1 MB pieces (see [ChunkedDataSource]). */
    private val chunked = DataSource.Factory { ChunkedDataSource(http.createDataSource()) }

    private val remote: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(ResolvingDataSource.Factory(chunked) { spec -> resolve(spec) })
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** Live streams: address looked up each time, never cached. */
    private val live: DataSource.Factory by lazy {
        ResolvingDataSource.Factory(local) { spec ->
            if (spec.uri.scheme != "ytlive") spec
            else {
                val id = spec.uri.lastPathSegment ?: throw IOException("Bad live URI ${spec.uri}")
                if (Prefs.offlineMode) throw IOException("Offline mode")
                spec.buildUpon().setUri(Uri.parse(YouTubeMusic.liveUrl(id))).build()
            }
        }
    }

    fun dataSourceFactory(): DataSource.Factory =
        DataSource.Factory { RoutingDataSource(local.createDataSource(), remote.createDataSource(), live.createDataSource()) }

    private const val QUALITY_KEY = "dt-quality"

    private fun resolve(spec: DataSpec): DataSpec {
        if (spec.uri.scheme != "yt") return spec
        val id = spec.uri.lastPathSegment ?: throw IOException("Bad track URI ${spec.uri}")
        if (Prefs.offlineMode) throw IOException("Offline mode: $id is not downloaded")
        // A partly cached song must continue in the same quality, or the pieces won't fit together.
        val started = runCatching { cache.getContentMetadata(id).get(QUALITY_KEY, null as String?) }.getOrNull()
            ?.let { q -> runCatching { Quality.valueOf(q) }.getOrNull() }
        val quality = started ?: Quality.forStreaming(app)
        if (started == null) {
            runCatching { cache.applyContentMetadataMutations(id, ContentMetadataMutations().set(QUALITY_KEY, quality.name)) }
        }
        val src = YouTubeMusic.audio(id, quality)
        return spec.buildUpon().setUri(Uri.parse(src.url)).setHttpRequestHeaders(src.headers).build()
    }

    private val prefetcher = Executors.newSingleThreadExecutor()
    private val prefetching: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Fetches upcoming songs completely into the cache while the connection is good, so they play
     * without signal later (tunnels, villages, basements).
     */
    fun prefetch(ids: List<String>) {
        ids.filter { !YouTubeMusic.isLive(it) && !availableOffline(it) && prefetching.add(it) }.forEach { id ->
            prefetcher.execute {
                try {
                    if (!Prefs.offlineMode && Net.isOnline(app) && !Net.isWeak(app)) {
                        val spec = DataSpec.Builder().setUri(Uri.parse("yt://track/$id")).setKey(id).build()
                        CacheWriter(remote.createDataSource(), spec, null, null).cache()
                    }
                } catch (_: Exception) {
                } finally {
                    prefetching.remove(id)
                }
            }
        }
    }

    /** Local files go straight to disk; YouTube tracks go through the cache. */
    private class RoutingDataSource(
        private val local: DataSource,
        private val remote: DataSource,
        private val live: DataSource,
    ) : DataSource {
        private var current: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            local.addTransferListener(transferListener)
            remote.addTransferListener(transferListener)
            live.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val ds = when (dataSpec.uri.scheme) {
                "yt" -> remote
                "ytlive" -> live
                else -> local
            }
            current = ds
            return ds.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            current?.read(buffer, offset, length) ?: throw IOException("Not opened")

        override fun getUri(): Uri? = current?.uri

        override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

        override fun close() {
            try {
                current?.close()
            } finally {
                current = null
            }
        }
    }
}

/** Converts between library tracks and player items. */
object TrackItems {
    /**
     * [from] is where the song is playing from (a playlist, "Shuffle everything", a voice request):
     * shown on the player screens and as the album line on the car screen.
     */
    fun build(t: Track, from: String? = null): MediaItem {
        if (YouTubeMusic.isLive(t.id)) {
            return MediaItem.Builder()
                .setMediaId(t.id)
                .setUri(Uri.parse("ytlive://track/${t.id}"))
                .setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
                .setMediaMetadata(
                    MediaMetadata.Builder().setTitle(t.title.ifBlank { "Live" }).setArtist(t.artist + " · LIVE")
                        .setStation(from).setAlbumTitle(from)
                        .setArtworkUri(Uri.parse(t.bigThumbnail)).setIsPlayable(true).setIsBrowsable(false).build()
                )
                .build()
        }
        val local = MusicStore.downloadPath(t.id)
        val thumbFile = File(MusicStore.dir, "${t.id}.jpg")
        val art = if (thumbFile.exists()) Uri.fromFile(thumbFile) else Uri.parse(t.bigThumbnail)
        val md = MediaMetadata.Builder()
            .setTitle(t.title.ifBlank { "Loading…" })
            .setArtist(t.artist)
            .setStation(from)
            .setAlbumTitle(from)
            .setArtworkUri(art)
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .build()
        return MediaItem.Builder()
            .setMediaId(t.id)
            .setUri(if (local != null) Uri.fromFile(File(local)) else Uri.parse("yt://track/${t.id}"))
            .setCustomCacheKey(t.id)
            .setMediaMetadata(md)
            .build()
    }

    fun rebuild(item: MediaItem): MediaItem {
        if (item.mediaId.startsWith(Speech.PREFIX)) return Speech.rebuild(item) ?: item
        return build(MusicStore.track(item.mediaId) ?: toTrack(item), from(item))
    }

    /** Where a queued song is playing from (see [build]). */
    fun from(item: MediaItem?): String? = item?.mediaMetadata?.station?.toString()?.takeIf { it.isNotBlank() }

    fun toTrack(item: MediaItem): Track = Track(
        item.mediaId,
        item.mediaMetadata.title?.toString()?.takeIf { it != "Loading…" } ?: "",
        item.mediaMetadata.artist?.toString() ?: "",
    )
}
