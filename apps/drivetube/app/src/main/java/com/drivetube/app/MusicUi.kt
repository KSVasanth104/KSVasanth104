package com.drivetube.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.recyclerview.widget.RecyclerView
import coil.load

fun formatDuration(sec: Long): String = if (sec <= 0) "" else "%d:%02d".format(sec / 60, sec % 60)

/** A list of songs. */
class TrackAdapter(
    private val onClick: (List<Track>, Int) -> Unit,
    private val onMore: (View, Track) -> Unit,
) : RecyclerView.Adapter<TrackAdapter.VH>() {

    var tracks: List<Track> = emptyList()
        private set
    private var newIds: Set<String> = emptySet()
    private var currentId: String? = null

    fun submit(list: List<Track>, newIds: Set<String> = emptySet()) {
        tracks = list
        this.newIds = newIds
        currentId = MusicPlayer.currentId
        notifyDataSetChanged()
    }

    fun refreshState() {
        currentId = MusicPlayer.currentId
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.track_thumb)
        val title: TextView = v.findViewById(R.id.track_title)
        val subtitle: TextView = v.findViewById(R.id.track_subtitle)
        val badge: TextView = v.findViewById(R.id.track_badge)
        val status: ImageView = v.findViewById(R.id.track_status)
        val more: ImageButton = v.findViewById(R.id.track_more)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_track, parent, false))

    override fun getItemCount() = tracks.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val t = tracks[position]
        val ctx = h.itemView.context
        h.title.text = t.title.ifBlank { "Unknown song" }
        h.title.setTextColor(ContextCompat.getColor(ctx, if (t.id == currentId) R.color.accent else R.color.text_primary))
        h.subtitle.text = listOf(t.artist, formatDuration(t.duration)).filter { it.isNotBlank() }.joinToString(" · ")
        h.badge.visibility = if (t.id in newIds) View.VISIBLE else View.GONE
        when {
            MusicStore.downloadPath(t.id) != null -> {
                h.status.setImageResource(R.drawable.ic_download_done)
                h.status.alpha = 1f
                h.status.visibility = View.VISIBLE
            }
            Downloads.isPending(t.id) -> {
                h.status.setImageResource(R.drawable.ic_download)
                h.status.alpha = 0.6f
                h.status.visibility = View.VISIBLE
            }
            else -> h.status.visibility = View.GONE
        }
        h.itemView.alpha = if (MusicPlayer.offlineNow(ctx) && !MusicCache.availableOffline(t.id)) 0.4f else 1f
        h.thumb.load(t.thumbnail) {
            crossfade(true)
            placeholder(R.color.surface_high)
            error(R.color.surface_high)
        }
        h.itemView.setOnClickListener {
            val pos = h.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onClick(tracks, pos)
        }
        h.more.setOnClickListener { onMore(it, t) }
    }
}

/** The "⋮" menu on a song. */
object TrackActions {
    fun show(activity: Activity, anchor: View, t: Track, collectionId: String? = null) {
        val menu = PopupMenu(activity, anchor)
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += "Play next" to { MusicPlayer.playNext(activity, t) }
        actions += "Add to queue" to { MusicPlayer.addToQueue(activity, t) }
        val liked = MusicStore.isLiked(t.id)
        actions += (if (liked) "Remove from Liked songs" else "Like") to { MusicStore.toggleLike(t) }
        if (MusicStore.downloadPath(t.id) != null) {
            actions += "Remove download" to { Downloads.remove(activity, t.id) }
        } else if (!Downloads.isPending(t.id)) {
            actions += "Download (play offline)" to {
                Downloads.enqueue(activity, t)
                toastDownload(activity)
            }
        }
        actions += "Add to playlist…" to { addToPlaylist(activity, t) }
        val coll = collectionId?.let { MusicStore.collection(it) }
        if (coll != null && !coll.smart) {
            actions += "Remove from this playlist" to { MusicStore.removeFromCollection(coll.id, t.id) }
        }
        actions += "Watch video" to { openVideo(activity, t.id) }
        actions += "Play this when the car connects" to {
            Prefs.carPick = SavedItem(t.title, "https://www.youtube.com/watch?v=${t.id}")
            Prefs.setAutoplaySource(Prefs.SOURCE_FAVORITE)
            Toast.makeText(activity, "Will play when your car connects", Toast.LENGTH_SHORT).show()
        }
        actions.forEachIndexed { i, (label, _) -> menu.menu.add(0, i, i, label) }
        menu.setOnMenuItemClickListener { actions[it.itemId].second(); true }
        menu.show()
    }

    fun toastDownload(ctx: Context) {
        val msg = if (Prefs.wifiOnlyDownloads && Net.isMetered(ctx)) "Will download when you're on Wi-Fi" else "Downloading…"
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
    }

    fun addToPlaylist(activity: Activity, t: Track) {
        val lists = MusicStore.collections().filter { !it.smart }
        val names = (lists.map { it.name } + "New playlist…").toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("Add to playlist")
            .setItems(names) { _, which ->
                if (which < lists.size) {
                    MusicStore.addToCollection(lists[which].id, t)
                    Toast.makeText(activity, "Added to ${lists[which].name}", Toast.LENGTH_SHORT).show()
                } else {
                    askText(activity, "New playlist", "Name", "") { name ->
                        val c = MusicStore.addCollection(name, null)
                        MusicStore.addToCollection(c.id, t)
                    }
                }
            }
            .show()
    }

    fun openVideo(ctx: Context, id: String) {
        val pos = if (MusicPlayer.currentId == id) (MusicPlayer.controller?.currentPosition ?: 0) / 1000 else 0
        MusicPlayer.pause()
        val url = "https://m.youtube.com/watch?v=$id" + if (pos > 5) "&t=${pos}s" else ""
        ctx.startActivity(Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(url)))
    }

    fun askText(activity: Activity, title: String, hint: String, initial: String, done: (String) -> Unit) {
        val input = EditText(activity).apply {
            this.hint = hint
            setText(initial)
            setSingleLine()
        }
        val box = LinearLayout(activity).apply {
            setPadding(48, 16, 48, 0)
            addView(input, LinearLayout.LayoutParams(-1, -2))
        }
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("OK") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(done) }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

/** The "now playing" bar at the bottom of the music screens. */
class MiniPlayer(private val activity: Activity) : Player.Listener {
    private val view: View = activity.findViewById(R.id.music_mini)
    private val art: ImageView = activity.findViewById(R.id.mini_art)
    private val title: TextView = activity.findViewById(R.id.mini_title)
    private val artist: TextView = activity.findViewById(R.id.mini_artist)
    private val play: ImageButton = activity.findViewById(R.id.mini_play)
    private var artFor: String? = null

    init {
        view.setOnClickListener { activity.startActivity(Intent(activity, NowPlayingActivity::class.java)) }
        play.setOnClickListener { MusicPlayer.controller?.let { if (it.isPlaying) it.pause() else it.play() } }
        activity.findViewById<ImageButton>(R.id.mini_next).setOnClickListener { MusicPlayer.controller?.seekToNext() }
    }

    fun attach() {
        MusicPlayer.addListener(this)
        MusicPlayer.whenReady(activity) { render() }
        render()
    }

    fun detach() = MusicPlayer.removeListener(this)

    override fun onEvents(player: Player, events: Player.Events) = render()

    fun render() {
        val c = MusicPlayer.controller
        val item = c?.currentMediaItem
        if (item == null) {
            view.visibility = View.GONE
            return
        }
        view.visibility = View.VISIBLE
        val md = item.mediaMetadata
        title.text = md.title ?: ""
        // "Artist · Trending Tamil songs": where it's playing from.
        artist.text = listOfNotNull(md.artist?.toString()?.takeIf { it.isNotBlank() }, TrackItems.from(item)).joinToString(" · ")
        play.setImageResource(if (c.isPlaying || c.playWhenReady) R.drawable.ic_pause else R.drawable.ic_play)
        if (artFor != item.mediaId) {
            artFor = item.mediaId
            art.load(MusicStore.track(item.mediaId)?.thumbnail ?: "https://i.ytimg.com/vi/${item.mediaId}/mqdefault.jpg") {
                placeholder(R.color.surface_high)
                error(R.color.surface_high)
            }
        }
    }
}
