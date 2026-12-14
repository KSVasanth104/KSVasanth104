package com.drivetube.app

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * What Android Auto (and other car / watch screens) can browse, and how voice requests
 * ("Hey Google, play gym songs on DriveTube") are answered.
 */
class CarLibrary(private val ctx: Context) : MediaLibrarySession.Callback {

    /** Set by MusicService: the player that turns ^ / v presses into 10-second jumps. */
    var steering: SteeringPlayer? = null

    /**
     * Keys from the steering wheel or a Bluetooth device. The notification's own buttons also come
     * here; those keep skipping songs.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: android.content.Intent): Boolean {
        val steer = steering ?: return false
        if (Prefs.steerButtons != "jump" || session.isMediaNotificationController(controllerInfo)) return false
        @Suppress("DEPRECATION")
        val key = intent.getParcelableExtra<android.view.KeyEvent>(android.content.Intent.EXTRA_KEY_EVENT) ?: return false
        val forward = when (key.keyCode) {
            android.view.KeyEvent.KEYCODE_MEDIA_NEXT, android.view.KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> true
            android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS, android.view.KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> false
            else -> return false
        }
        if (key.action != android.view.KeyEvent.ACTION_DOWN) return true
        if (key.repeatCount > 0) return true  // held down: one press only
        steer.mediaKey(forward, controllerInfo.packageName)
        return true
    }

    private val worker = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
    private var lastParent: String? = null
    private val main = Handler(Looper.getMainLooper())

    /** A voice request still being looked up (searching YouTube takes a few seconds). */
    @Volatile private var pending: ListenableFuture<MediaItemsWithStartPosition>? = null

    /**
     * Google often sends a voice request as "prepare this search" followed by a separate "play",
     * which arrives before the search is done. Remember the request, and start playing once it's ready.
     */
    private fun voiceRequest(session: MediaSession, work: () -> MediaItemsWithStartPosition): ListenableFuture<MediaItemsWithStartPosition> {
        val future = worker.submit(Callable { work() })
        pending = future
        val player = session.player
        future.addListener({
            main.postDelayed({
                if (pending === future) pending = null
                if (future.isDone && runCatching { future.get() }.isSuccess && !player.isPlaying && player.mediaItemCount > 0) {
                    player.play()
                }
            }, 700)
        }, MoreExecutors.directExecutor())
        return future
    }

    /**
     * Opens Talk mode on the phone and keeps the songs where they were (they carry on after the chat).
     * When the phone isn't set up for it yet, says what to do instead.
     */
    private fun talk(session: MediaSession, query: String): ListenableFuture<MediaItemsWithStartPosition> {
        val problem = when {
            Prefs.geminiKey.isEmpty() -> "To talk with Gemini, first add your Gemini key on the phone: DriveTube, Settings, Talk with Gemini."
            !TalkActivity.readyHandsFree(ctx) -> "To talk with Gemini, open Talk on the phone once and allow the microphone."
            !Settings.canDrawOverlays(ctx) -> "To start Gemini from the car, allow DriveTube to appear on top, in DriveTube Settings, Car autoplay."
            !Net.isOnline(ctx) -> "There's no signal for Gemini right now."
            else -> null
        }
        if (problem != null) {
            VoiceLog.add("Talk not started: $problem")
            return voiceRequest(session) { spoken(problem) }
        }
        val player = session.player
        val items = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
            .filterNot { it.mediaId.startsWith(Speech.PREFIX) }
        val current = player.currentMediaItem
        val idx = items.indexOfFirst { it.mediaId == current?.mediaId }
        val at = idx.coerceAtLeast(0)
        val pos = if (idx >= 0) player.currentPosition else C.TIME_UNSET
        val question = if (Gemini.isTalkStart(query)) null else query
        val asked = SystemClock.elapsedRealtime()
        TalkActivity.open(ctx, question, fromCar = true)
        return voiceRequest(session) {
            // Wait for the Talk screen to come up on the phone; Android can block it.
            while (TalkActivity.shownAt < asked && SystemClock.elapsedRealtime() - asked < 4_000) Thread.sleep(200)
            val queue = items.ifEmpty { Recommender.shuffleAll(ctx).map { TrackItems.build(it) } }
            if (TalkActivity.shownAt >= asked) {
                if (queue.isEmpty()) throw IllegalStateException("nothing to play")
                MediaItemsWithStartPosition(queue, if (items.isEmpty()) 0 else at, if (items.isEmpty()) C.TIME_UNSET else pos)
            } else {
                VoiceLog.add("Talk screen didn't open on the phone (Android blocked it)")
                val msg = Speech.toFile(ctx, "I couldn't open Gemini on the phone. Unlock the phone once, then ask again.")
                    ?: throw IllegalStateException("talk blocked")
                MediaItemsWithStartPosition(listOf(Speech.item(msg)) + queue, 0, C.TIME_UNSET)
            }
        }
    }

    /** Said out loud in the car instead of failing silently ("This content is not available"). */
    private fun spoken(text: String): MediaItemsWithStartPosition {
        val file = Speech.toFile(ctx, text) ?: throw IllegalStateException(text)
        return MediaItemsWithStartPosition(listOf(Speech.item(file)), 0, C.TIME_UNSET)
    }

    /** "Play" with nothing queued (a voice "play", the car's play button): what was playing last time. */
    @androidx.annotation.OptIn(UnstableApi::class)
    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): ListenableFuture<MediaItemsWithStartPosition> {
        pending?.takeIf { !it.isDone }?.let { return it }
        return worker.submit(Callable {
            val saved = Prefs.loadQueue()
            if (saved != null) {
                MediaItemsWithStartPosition(saved.first.map { TrackItems.build(it) }, saved.second, saved.third)
            } else {
                val tracks = Recommender.shuffleAll(ctx)
                if (tracks.isEmpty()) throw IllegalStateException("Nothing to play yet")
                MediaItemsWithStartPosition(tracks.map { TrackItems.build(it) }, 0, C.TIME_UNSET)
            }
        })
    }

    companion object {
        const val ROOT = "root"
        const val EVERYTHING = "a:everything"
        const val TALK = "a:talk"
        const val COLLECTION = "c:"
    }

    private fun folder(id: String, title: String, subtitle: String? = null, playable: Boolean = false, icon: Int = R.drawable.ic_music_note) =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(!playable)
                    .setIsPlayable(playable)
                    .setMediaType(if (playable) MediaMetadata.MEDIA_TYPE_PLAYLIST else MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
                    .setArtworkUri(Uri.parse("android.resource://${ctx.packageName}/$icon"))
                    .build()
            )
            .build()

    private fun rootChildren(): List<MediaItem> {
        val out = mutableListOf(folder(EVERYTHING, "Shuffle everything", "All genres, taking turns", playable = true))
        out += talkItem()
        MusicStore.collections().filter { it.smart }.forEach { c ->
            out += folder(COLLECTION + c.id, c.name, "${c.trackIds.size} songs")
        }
        out += folder(COLLECTION + MusicStore.LIKED, "Liked songs")
        out += folder(COLLECTION + MusicStore.DOWNLOADS, "Downloaded", "Plays without signal")
        out += folder(COLLECTION + MusicStore.RECENT, "Recently played")
        return out
    }

    /** Tap on the car screen to talk with Gemini (the phone listens). */
    private fun talkItem() = folder(TALK, "Talk with Gemini", "The phone listens, Gemini answers here", playable = true, icon = R.drawable.ic_sparkle)

    private fun page(list: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> =
        if (pageSize <= 0 || pageSize == Int.MAX_VALUE) list else list.drop(page * pageSize).take(pageSize)

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> =
        Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT, "Drive Tube"), params))

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val items = when {
            parentId == ROOT -> rootChildren()
            parentId.startsWith(COLLECTION) -> {
                val id = parentId.removePrefix(COLLECTION)
                lastParent = id
                MusicStore.tracksOf(id).take(300).map { TrackItems.build(it) }
            }
            else -> emptyList()
        }
        return Futures.immediateFuture(LibraryResult.ofItemList(page(items, page, pageSize), params))
    }

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        val item = when {
            mediaId == ROOT -> folder(ROOT, "Drive Tube")
            mediaId == EVERYTHING -> rootChildren().first()
            mediaId == TALK -> talkItem()
            mediaId.startsWith(COLLECTION) -> folder(mediaId, MusicStore.name(mediaId.removePrefix(COLLECTION)))
            else -> MusicStore.track(mediaId)?.let { TrackItems.build(it) }
        }
        return Futures.immediateFuture(
            if (item != null) LibraryResult.ofItem(item, null) else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
        )
    }

    // ---- Search typed or spoken on the car screen ----

    private val results = HashMap<String, List<MediaItem>>()

    override fun onSearch(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> {
        worker.execute {
            val r = runCatching { VoiceCommands.resolve(ctx, query) }.getOrNull()
            val items = r?.tracks?.take(50)?.map { TrackItems.build(it) } ?: emptyList()
            synchronized(results) { results[query] = items }
            MusicStore.putTracks(r?.tracks ?: emptyList())
            session.notifySearchResultChanged(browser, query, items.size, params)
        }
        return Futures.immediateFuture(LibraryResult.ofVoid())
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val items = synchronized(results) { results[query] } ?: emptyList()
        return Futures.immediateFuture(LibraryResult.ofItemList(page(items, page, pageSize), params))
    }

    // ---- Playing ----

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaItemsWithStartPosition> {
        val single = mediaItems.singleOrNull()
        val query = single?.requestMetadata?.searchQuery
        if (query != null) {
            val extras = single?.requestMetadata?.extras?.let { b -> b.keySet().joinToString { k -> "$k=${b.get(k)}" } }
            VoiceLog.add("Car asked: \"$query\" (from ${controller.packageName})" + (extras?.let { " [$it]" } ?: ""))
        }
        else if (single?.mediaId == TALK) VoiceLog.add("Car screen: Talk with Gemini tapped")
        // "Let's talk on DriveTube", or a question: Talk with Gemini, listening on the phone.
        if (single != null && query != null && Gemini.isQuestion(query)) {
            VoiceLog.add("→ Talk with Gemini")
            return talk(mediaSession, query)
        }
        // "Hey Google, play … on DriveTube"
        if (single != null && query != null) {
            return voiceRequest(mediaSession) {
                val r = runCatching { VoiceCommands.resolve(ctx, query) }
                    .onFailure {
                        android.util.Log.w("CarLibrary", "voice request failed: $query", it)
                        VoiceLog.add("→ search failed: ${it.javaClass.simpleName} ${it.message?.take(120)}")
                    }
                    .getOrNull()
                VoiceLog.add(if (r != null && r.tracks.isNotEmpty()) "→ playing ${r.label} (${r.tracks.size})"
                    else "→ nothing found for \"$query\"" + if (MusicPlayer.offlineNow(ctx)) " (offline)" else "")
                if (r != null && r.tracks.isNotEmpty()) {
                    MusicStore.putTracks(r.tracks)
                    MediaItemsWithStartPosition(r.tracks.map { TrackItems.build(it) }, 0, C.TIME_UNSET)
                } else if (MusicPlayer.offlineNow(ctx)) {
                    spoken("There's no signal, and nothing on your phone matches $query.")
                } else {
                    spoken("Sorry, I couldn't find $query right now. Please try saying it another way.")
                }
            }
        }
        if (single?.mediaId == TALK) return talk(mediaSession, "talk")
        if (single?.mediaId == EVERYTHING) {
            return voiceRequest(mediaSession) {
                val tracks = Recommender.shuffleAll(ctx)
                if (tracks.isEmpty()) spoken("Nothing to play yet. Open DriveTube on the phone once with signal.")
                else MediaItemsWithStartPosition(tracks.map { TrackItems.build(it) }, 0, C.TIME_UNSET)
            }
        }
        // A song picked in a list on the car screen: play the whole list from that song.
        val parent = lastParent
        if (single != null && parent != null && controller.packageName != ctx.packageName) {
            val list = MusicStore.tracksOf(parent).take(300)
            val at = list.indexOfFirst { it.id == single.mediaId }
            if (at >= 0) {
                return Futures.immediateFuture(MediaItemsWithStartPosition(list.map { TrackItems.build(it) }, at, C.TIME_UNSET))
            }
        }
        return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<MutableList<MediaItem>> =
        Futures.immediateFuture(
            mediaItems.filter { it.mediaId.length == 11 || it.localConfiguration != null || it.mediaId.startsWith(Speech.PREFIX) }
                .map { TrackItems.rebuild(it) }
                .filter { it.localConfiguration != null }
                .toMutableList()
        )
}
