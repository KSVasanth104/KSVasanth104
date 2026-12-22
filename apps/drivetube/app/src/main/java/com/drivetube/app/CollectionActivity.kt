package com.drivetube.app

import android.os.Bundle
import android.text.format.DateUtils
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton

/** One collection / playlist: Liked, Downloaded, Recently played, a decade, New releases, … */
class CollectionActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ID = "collection_id"
    }

    private lateinit var id: String
    private lateinit var adapter: TrackAdapter
    private lateinit var details: TextView
    private lateinit var empty: TextView
    private lateinit var offlineBtn: MaterialButton
    private lateinit var refreshBtn: MaterialButton
    private lateinit var mini: MiniPlayer
    private var shownNew: Set<String> = emptySet()
    private val storeListener: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getStringExtra(EXTRA_ID) ?: run { finish(); return }
        setContentView(R.layout.activity_collection)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = MusicStore.name(id)

        details = findViewById(R.id.coll_details)
        empty = findViewById(R.id.coll_empty)
        offlineBtn = findViewById(R.id.btn_offline_all)
        refreshBtn = findViewById(R.id.btn_refresh)
        mini = MiniPlayer(this)
        // Remember which songs were new when the page opened, then mark them as seen.
        shownNew = MusicStore.collection(id)?.newIds ?: emptySet()
        MusicStore.clearNew(id)

        adapter = TrackAdapter(
            onClick = { list, pos -> MusicPlayer.playTracks(this, list, pos, from = MusicStore.name(id).ifBlank { null }) },
            onMore = { v, t -> TrackActions.show(this, v, t, id) },
        )
        findViewById<RecyclerView>(R.id.coll_tracks).apply {
            layoutManager = LinearLayoutManager(this@CollectionActivity)
            adapter = this@CollectionActivity.adapter
        }

        findViewById<MaterialButton>(R.id.btn_play_all).setOnClickListener {
            MusicPlayer.playTracks(this, MusicStore.tracksOf(id), from = MusicStore.name(id).ifBlank { null })
        }
        findViewById<MaterialButton>(R.id.btn_shuffle).setOnClickListener {
            MusicPlayer.shuffleCollection(this, id)
        }
        offlineBtn.setOnClickListener { toggleOffline() }
        refreshBtn.setOnClickListener {
            LibraryUpdater.refreshNow(this, id)
            Toast.makeText(this, "Checking for new songs…", Toast.LENGTH_SHORT).show()
        }
        MusicStore.addListener(storeListener)
    }

    override fun onStart() {
        super.onStart()
        mini.attach()
        refresh()
    }

    override fun onStop() {
        mini.detach()
        super.onStop()
    }

    override fun onDestroy() {
        MusicStore.removeListener(storeListener)
        super.onDestroy()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (MusicStore.collection(id) != null) {
            menu.add(0, 1, 0, "Play when the car connects")
            menu.add(0, 2, 1, "Rename")
            menu.add(0, 3, 2, "Remove")
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val c = MusicStore.collection(id) ?: return super.onOptionsItemSelected(item)
        when (item.itemId) {
            1 -> {
                Prefs.carPick = SavedItem(c.name, "collection:${c.id}")
                Prefs.setAutoplaySource(Prefs.SOURCE_FAVORITE)
                Toast.makeText(this, "${c.name} will play when your car connects", Toast.LENGTH_SHORT).show()
            }
            2 -> TrackActions.askText(this, "Rename", "Name", c.name) { n ->
                MusicStore.editCollection(c.id, n, c.query)
                title = n
            }
            3 -> {
                MusicStore.removeCollection(c.id)
                finish()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun toggleOffline() {
        val tracks = MusicStore.tracksOf(id)
        val c = MusicStore.collection(id)
        if (c != null) {
            MusicStore.setKeepOffline(id, !c.keepOffline)
            if (!c.keepOffline) {
                Downloads.enqueueAll(this, tracks.take(100))
                TrackActions.toastDownload(this)
            }
        } else {
            Downloads.enqueueAll(this, tracks)
            TrackActions.toastDownload(this)
        }
    }

    private fun refresh() {
        val tracks = MusicStore.tracksOf(id)
        val c = MusicStore.collection(id)
        adapter.submit(tracks, shownNew)

        val downloaded = tracks.count { MusicStore.downloadPath(it.id) != null }
        val parts = mutableListOf("${tracks.size} songs", "$downloaded downloaded")
        if (c?.smart == true) {
            parts += if (c.updatedAt > 0) "updated ${DateUtils.getRelativeTimeSpanString(c.updatedAt)}" else "not loaded yet"
            if (c.query?.startsWith("@") == false) parts += "search: \"${MusicStore.searchText(c.query ?: "")}\""
        }
        details.text = parts.joinToString(" · ")

        refreshBtn.visibility = if (c?.smart == true) View.VISIBLE else View.GONE
        when {
            id == MusicStore.DOWNLOADS -> offlineBtn.visibility = View.GONE
            c != null -> {
                offlineBtn.visibility = View.VISIBLE
                offlineBtn.text = if (c.keepOffline) "Kept offline ✓" else "Keep offline"
            }
            else -> {
                offlineBtn.visibility = if (downloaded < tracks.size) View.VISIBLE else View.GONE
                offlineBtn.text = "Download all"
            }
        }

        empty.visibility = if (tracks.isEmpty()) View.VISIBLE else View.GONE
        empty.text = when {
            id == MusicStore.DOWNLOADS -> "No downloads yet. Use ⋮ › Download on a song, or \"Keep offline\" on a collection."
            id == MusicStore.LIKED -> "Songs you like appear here."
            c?.query == MusicStore.FOR_YOU_QUERY -> "Play some music: songs you finish, like and skip teach the app what to put here. It refreshes every 12 hours."
            id == MusicStore.DRIVE -> "Nothing in Google Drive yet. Turn on Settings › Save downloads to Google Drive."
            c?.smart == true && LibraryUpdater.running -> "Loading songs…"
            c?.smart == true -> "No songs yet. Tap Update when you're online."
            else -> "Nothing here yet."
        }
    }
}
