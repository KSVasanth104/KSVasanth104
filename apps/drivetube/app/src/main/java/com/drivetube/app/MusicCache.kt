package com.drivetube.app

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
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
    }

    fun isCached(id: String): Boolean = try {
        val len = ContentMetadata.getContentLength(cache.getContentMetadata(id))
        len > 0 && cache.isCached(id, 0, len)
    } catch (_: Exception) {
        false
    }

    fun availableOffline(id: String): Boolean = MusicStore.downloadPath(id) != null || isCached(id)

    private val local: DataSource.Factory by lazy {
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        DefaultDataSource.Factory(app, http)
    }

    private val remote: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(ResolvingDataSource.Factory(local) { spec -> resolve(spec) })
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
    fun build(t: Track): MediaItem {
        if (YouTubeMusic.isLive(t.id)) {
            return MediaItem.Builder()
                .setMediaId(t.id)
                .setUri(Uri.parse("ytlive://track/${t.id}"))
                .setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
                .setMediaMetadata(
                    MediaMetadata.Builder().setTitle(t.title.ifBlank { "Live" }).setArtist(t.artist + " · LIVE")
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
        if (item.mediaId.startsWith(Buddy.PREFIX)) return BuddyVoice.rebuild(item) ?: item
        return build(MusicStore.track(item.mediaId) ?: toTrack(item))
    }

    fun toTrack(item: MediaItem): Track = Track(
        item.mediaId,
        item.mediaMetadata.title?.toString()?.takeIf { it != "Loading…" } ?: "",
        item.mediaMetadata.artist?.toString() ?: "",
    )
}
