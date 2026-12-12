package com.drivetube.app

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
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

    private val worker = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
    private var lastParent: String? = null

    companion object {
        const val ROOT = "root"
        const val EVERYTHING = "a:everything"
        const val COLLECTION = "c:"
        const val LEARN = "l:buddy"
    }

    /** A car-screen item that asks the learning buddy something when played. */
    private fun askItem(prompt: String, title: String, subtitle: String? = null) =
        MediaItem.Builder()
            .setMediaId(Buddy.ASK + prompt)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtist("Learning buddy")
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                    .setArtworkUri(Uri.parse("android.resource://${ctx.packageName}/${R.drawable.ic_school}"))
                    .build()
            )
            .build()

    private fun learnChildren(): List<MediaItem> {
        val out = mutableListOf<MediaItem>()
        if (Buddy.hasConversation) {
            out += askItem("Tell me more about that.", "Tell me more", "Carry on from the last answer")
            out += askItem("Quiz me on what we just talked about. One question at a time.", "Quiz me", "On what we just talked about")
        }
        Buddy.TOPICS.forEach { out += askItem(Buddy.topicPrompt(it), it) }
        out += askItem(Buddy.topicPrompt("Surprise me"), "Surprise me", "A topic you might enjoy")
        if (Buddy.hasConversation) out += askItem("new topic", "New topic", "Start a fresh conversation")
        return out
    }

    private fun folder(id: String, title: String, subtitle: String? = null, playable: Boolean = false) =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(!playable)
                    .setIsPlayable(playable)
                    .setMediaType(if (playable) MediaMetadata.MEDIA_TYPE_PLAYLIST else MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
                    .setArtworkUri(Uri.parse("android.resource://${ctx.packageName}/${R.drawable.ic_music_note}"))
                    .build()
            )
            .build()

    private fun rootChildren(): List<MediaItem> {
        val out = mutableListOf(folder(EVERYTHING, "Shuffle everything", "All genres, taking turns", playable = true))
        MusicStore.collections().filter { it.smart }.forEach { c ->
            out += folder(COLLECTION + c.id, c.name, "${c.trackIds.size} songs")
        }
        out += folder(COLLECTION + MusicStore.LIKED, "Liked songs")
        out += folder(COLLECTION + MusicStore.DOWNLOADS, "Downloaded", "Plays without signal")
        out += folder(COLLECTION + MusicStore.RECENT, "Recently played")
        out += folder(LEARN, "Learning buddy", "Talk and learn on the drive")
        return out
    }

    private fun page(list: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> =
        if (pageSize <= 0 || pageSize == Int.MAX_VALUE) list else list.drop(page * pageSize).take(pageSize)

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> =
        Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT, "DriveTube"), params))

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
            parentId == LEARN -> learnChildren()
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
            mediaId == ROOT -> folder(ROOT, "DriveTube")
            mediaId == EVERYTHING -> rootChildren().first()
            mediaId == LEARN -> folder(LEARN, "Learning buddy")
            mediaId.startsWith(Buddy.ASK) -> mediaId.removePrefix(Buddy.ASK).let { askItem(it, it) }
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
            // Questions go to the learning buddy first; music matches follow.
            val ask = if (Buddy.wants(query)) listOf(askItem(query, "Ask buddy: $query", "Tap to hear the answer")) else emptyList()
            val r = runCatching { VoiceCommands.resolve(ctx, query) }.getOrNull()
            val items = ask + (r?.tracks?.take(50)?.map { TrackItems.build(it) } ?: emptyList())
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
        // The learning buddy: a topic picked on the car screen, or "Hey Google, play a lesson on inflation on DriveTube".
        val buddyQuestion = when {
            single?.mediaId?.startsWith(Buddy.ASK) == true -> single.mediaId.removePrefix(Buddy.ASK)
            single != null && query != null && Buddy.wants(query) -> query
            else -> null
        }
        if (buddyQuestion != null) {
            // Best: a hands-free chat through the phone's microphone, answered through the car.
            val player = mediaSession.player
            val musicOn = player.isPlaying && player.mediaItemCount > 0
            if (Buddy.startOnPhone(ctx, buddyQuestion)) {
                // Keep the music where it was (it pauses while we talk and resumes afterwards).
                val keep = if (musicOn) (0 until player.mediaItemCount).map { player.getMediaItemAt(it) } else null
                return if (keep != null) {
                    Futures.immediateFuture(MediaItemsWithStartPosition(keep, player.currentMediaItemIndex, player.currentPosition))
                } else {
                    worker.submit(Callable { MediaItemsWithStartPosition(listOf(BuddyVoice.silenceItem()), 0, C.TIME_UNSET) })
                }
            }
            // Otherwise: the answer plays like a track.
            return worker.submit(Callable {
                MediaItemsWithStartPosition(BuddyVoice.answerItems(ctx, buddyQuestion), 0, C.TIME_UNSET)
            })
        }
        // "Hey Google, play … on DriveTube"
        if (single != null && query != null) {
            return worker.submit(Callable {
                val r = VoiceCommands.resolve(ctx, query) ?: throw IllegalStateException("Nothing found for $query")
                MusicStore.putTracks(r.tracks)
                MediaItemsWithStartPosition(r.tracks.map { TrackItems.build(it) }, 0, C.TIME_UNSET)
            })
        }
        if (single?.mediaId == EVERYTHING) {
            return worker.submit(Callable {
                val tracks = Recommender.shuffleAll(ctx)
                if (tracks.isEmpty()) throw IllegalStateException("Nothing to play yet")
                MediaItemsWithStartPosition(tracks.map { TrackItems.build(it) }, 0, C.TIME_UNSET)
            })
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
            mediaItems.filter { it.mediaId.length == 11 || it.localConfiguration != null || it.mediaId.startsWith(Buddy.PREFIX) }
                .map { TrackItems.rebuild(it) }
                .filter { it.localConfiguration != null }
                .toMutableList()
        )
}
