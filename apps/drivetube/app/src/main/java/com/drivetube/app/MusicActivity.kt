package com.drivetube.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.bottomnavigation.BottomNavigationView
import org.schabi.newpipe.extractor.Page
import java.util.concurrent.Executors

/** The music app: Home (auto-updating collections), YouTube (videos played as audio), Search, Library. */
class MusicActivity : AppCompatActivity() {

    private lateinit var home: RecyclerView
    private lateinit var searchPage: View
    private lateinit var libraryList: RecyclerView
    private lateinit var youtubePage: View
    private lateinit var ytBox: EditText
    private lateinit var ytProgress: ProgressBar
    private lateinit var bottomNav: BottomNavigationView
    private lateinit var searchBox: EditText
    private lateinit var searchProgress: ProgressBar
    private lateinit var offlineBanner: TextView
    private lateinit var offlineButton: ImageButton
    private lateinit var mini: MiniPlayer

    private val homeAdapter = HomeAdapter()
    private val libraryAdapter = RowsAdapter()
    private lateinit var searchAdapter: TrackAdapter
    private val videoAdapter = VideoAdapter()

    // YouTube tab state
    private var ytQuery: String? = null
    private var ytNext: Page? = null
    private var ytLoading = false
    private var ytFeedLanguage: String? = null

    private val bg = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val storeListener: () -> Unit = { refresh() }
    private var fromCar = false

    private val voice = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!text.isNullOrBlank()) VoiceCommands.handle(this, text)
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_music)

        home = findViewById(R.id.page_home)
        searchPage = findViewById(R.id.page_search)
        libraryList = findViewById(R.id.page_library)
        youtubePage = findViewById(R.id.page_youtube)
        ytBox = findViewById(R.id.yt_search_box)
        ytProgress = findViewById(R.id.yt_progress)
        bottomNav = findViewById(R.id.bottom_nav)
        searchBox = findViewById(R.id.search_box)
        searchProgress = findViewById(R.id.search_progress)
        offlineBanner = findViewById(R.id.offline_banner)
        offlineButton = findViewById(R.id.btn_offline)
        mini = MiniPlayer(this)

        val grid = GridLayoutManager(this, 2)
        grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = when (homeAdapter.rows[position]) {
                is HomeRow.Header, HomeRow.ShuffleAll -> 2
                else -> 1
            }
        }
        home.layoutManager = grid
        home.adapter = homeAdapter

        searchAdapter = TrackAdapter(
            onClick = { list, pos -> MusicPlayer.playTracks(this, list, pos) },
            onMore = { v, t -> TrackActions.show(this, v, t) },
        )
        findViewById<RecyclerView>(R.id.search_results).apply {
            layoutManager = LinearLayoutManager(this@MusicActivity)
            adapter = searchAdapter
        }
        val ytLayout = LinearLayoutManager(this)
        findViewById<RecyclerView>(R.id.yt_results).apply {
            layoutManager = ytLayout
            adapter = videoAdapter
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (dy > 0 && ytLayout.findLastVisibleItemPosition() >= videoAdapter.itemCount - 4) loadVideos(more = true)
                }
            })
        }
        ytBox.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(ytBox.windowToken, 0)
                val q = ytBox.text.toString().trim()
                ytQuery = q.ifEmpty { null }
                loadVideos(more = false)
                true
            } else {
                false
            }
        }
        libraryList.layoutManager = LinearLayoutManager(this)
        libraryList.adapter = libraryAdapter

        searchBox.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runSearch(searchBox.text.toString())
                true
            } else {
                false
            }
        }

        bottomNav.setOnItemSelectedListener { item ->
            home.visibility = if (item.itemId == R.id.nav_home) View.VISIBLE else View.GONE
            youtubePage.visibility = if (item.itemId == R.id.nav_youtube) View.VISIBLE else View.GONE
            if (item.itemId == R.id.nav_youtube && (videoAdapter.items.isEmpty() || ytFeedLanguage != Prefs.musicLanguage)) {
                loadVideos(more = false)
            }
            searchPage.visibility = if (item.itemId == R.id.nav_search) View.VISIBLE else View.GONE
            libraryList.visibility = if (item.itemId == R.id.nav_library) View.VISIBLE else View.GONE
            true
        }

        findViewById<ImageButton>(R.id.btn_browser).setOnClickListener {
            bottomNav.selectedItemId = R.id.nav_youtube
        }
        offlineButton.setOnClickListener {
            Prefs.offlineMode = !Prefs.offlineMode
            Toast.makeText(
                this,
                if (Prefs.offlineMode) "Offline mode on: only downloaded songs, no data used" else "Offline mode off",
                Toast.LENGTH_SHORT,
            ).show()
            refresh()
        }
        findViewById<ImageButton>(R.id.btn_music_menu).setOnClickListener { showMenu(it) }
        findViewById<ImageButton>(R.id.btn_voice).setOnClickListener { listen() }
        findViewById<ImageButton>(R.id.btn_buddy).setOnClickListener { BuddyActivity.open(this) }

        MusicPlayer.connect(this)
        MusicStore.addListener(storeListener)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        LibraryUpdater.fillEmpty(this)
        DriveSync.sync(this)
        AppUpdate.checkInBackground(this)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        mini.attach()
        refresh()
        if (youtubePage.visibility == View.VISIBLE && ytQuery == null && ytFeedLanguage != Prefs.musicLanguage) {
            loadVideos(more = false)
        }
    }

    override fun onStop() {
        mini.detach()
        super.onStop()
    }

    override fun onDestroy() {
        MusicStore.removeListener(storeListener)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------------- content ----------------

    private fun refresh() {
        val offline = Prefs.offlineMode
        offlineBanner.visibility = if (offline) View.VISIBLE else View.GONE
        offlineButton.alpha = if (offline) 1f else 0.5f
        offlineButton.setColorFilter(ContextCompat.getColor(this, if (offline) R.color.accent else R.color.text_primary))

        val rows = mutableListOf<HomeRow>()
        rows += HomeRow.Header(
            when {
                LibraryUpdater.running -> "Updating your library…"
                Prefs.autoUpdate -> "Your collections update automatically with new releases and hits."
                else -> "Automatic updates are off (Settings)."
            }
        )
        rows += HomeRow.ShuffleAll
        MusicStore.collections().filter { it.smart }.forEach { rows += HomeRow.Coll(it) }
        rows += HomeRow.Add
        homeAdapter.rows = rows
        homeAdapter.notifyDataSetChanged()

        val lib = mutableListOf<Row>()
        lib += Row.Item("Liked songs", "${MusicStore.tracksOf(MusicStore.LIKED).size} songs") { openCollection(MusicStore.LIKED) }
        lib += Row.Item(
            "Downloaded",
            "${MusicStore.downloadCount()} songs · ${Formatter.formatShortFileSize(this, MusicStore.downloadedBytes())} · play without data",
        ) { openCollection(MusicStore.DOWNLOADS) }
        if (Prefs.driveSync || MusicStore.driveCount() > 0) {
            lib += Row.Item("In Google Drive", "${MusicStore.driveCount()} songs · kept in your Drive") {
                openCollection(MusicStore.DRIVE)
            }
        }
        lib += Row.Item("Recently played", "${MusicStore.tracksOf(MusicStore.RECENT).size} songs") { openCollection(MusicStore.RECENT) }
        lib += Row.Header("Your playlists")
        val mine = MusicStore.collections().filter { !it.smart }
        if (mine.isEmpty()) lib += Row.Hint("Use ⋮ › Add to playlist on any song to make one.")
        mine.forEach { c -> lib += Row.Item(c.name, "${c.trackIds.size} songs") { openCollection(c.id) } }
        lib += Row.Header("Browser")
        lib += Row.Item("Saved pages and videos", "From the browser's Save to Library") {
            startActivity(Intent(this, LibraryActivity::class.java))
        }
        libraryAdapter.rows = lib
        libraryAdapter.notifyDataSetChanged()
        searchAdapter.refreshState()
    }

    private fun runSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(searchBox.windowToken, 0)
        if (MusicPlayer.offlineNow(this)) {
            Toast.makeText(this, "Search needs an internet connection", Toast.LENGTH_SHORT).show()
            return
        }
        searchProgress.visibility = View.VISIBLE
        bg.execute {
            val result = runCatching { YouTubeMusic.searchSongs(q) }
            handler.post {
                searchProgress.visibility = View.GONE
                result.onSuccess { searchAdapter.submit(it) }
                    .onFailure { Toast.makeText(this, "Search failed: ${it.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun openCollection(id: String) {
        startActivity(Intent(this, CollectionActivity::class.java).putExtra(CollectionActivity.EXTRA_ID, id))
    }

    private fun showMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.music_menu, popup.menu)
        popup.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.m_add -> addCollection()
                R.id.m_refresh -> {
                    LibraryUpdater.refreshNow(this)
                    Toast.makeText(this, "Checking for new music…", Toast.LENGTH_SHORT).show()
                }
                R.id.m_browser -> startActivity(Intent(this, MainActivity::class.java))
                R.id.m_drive -> uploadToDrive()
                R.id.m_settings -> startActivity(Intent(this, SettingsActivity::class.java))
            }
            true
        }
        popup.show()
    }

    private fun uploadToDrive() {
        if (!Prefs.driveSync) {
            Toast.makeText(this, "Turn on \"Save downloads to Google Drive\" in Settings first", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, SettingsActivity::class.java))
            return
        }
        DriveSync.sync(this)
        Toast.makeText(this, "Syncing with Google Drive…", Toast.LENGTH_SHORT).show()
    }

    // ---------------- YouTube tab ----------------

    private fun feedQuery(): String {
        val lang = Prefs.musicLanguage
        return if (lang == "Any") "music" else "$lang songs"
    }

    private fun loadVideos(more: Boolean) {
        if (ytLoading) return
        if (more && ytNext == null) return
        if (MusicPlayer.offlineNow(this)) {
            if (!more) Toast.makeText(this, "YouTube needs an internet connection", Toast.LENGTH_SHORT).show()
            return
        }
        val query = ytQuery ?: feedQuery()
        val page = if (more) ytNext else null
        if (!more) ytFeedLanguage = Prefs.musicLanguage
        ytLoading = true
        ytProgress.visibility = View.VISIBLE
        bg.execute {
            val result = runCatching { YouTubeMusic.searchVideos(query, page) }
            handler.post {
                ytLoading = false
                ytProgress.visibility = View.GONE
                if (isDestroyed) return@post
                result.onSuccess { r ->
                    ytNext = r.next
                    if (more) videoAdapter.append(r.items) else videoAdapter.set(r.items)
                }.onFailure {
                    if (!more) Toast.makeText(this, "YouTube search failed: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun playVideo(v: Video) {
        val t = v.track
        MusicStore.putTracks(listOf(t))
        if (MusicPlayer.playYouTube(this, "https://www.youtube.com/watch?v=${t.id}", title = t.title, artist = t.artist)) {
            startActivity(Intent(this, NowPlayingActivity::class.java))
        } else {
            Toast.makeText(this, "Can't play this video", Toast.LENGTH_SHORT).show()
        }
    }

    private inner class VideoAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        val items = mutableListOf<Video>()

        fun set(list: List<Video>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        fun append(list: List<Video>) {
            val known = items.map { it.track.id }.toHashSet()
            val fresh = list.filter { it.track.id !in known }
            val start = items.size
            items.addAll(fresh)
            notifyItemRangeInserted(start, fresh.size)
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_video, parent, false)
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val item = items[position]
            val t = item.track
            val v = holder.itemView
            val thumb = v.findViewById<ImageView>(R.id.video_thumb)
            val w = resources.displayMetrics.widthPixels
            thumb.layoutParams = thumb.layoutParams.apply { height = w * 9 / 16 }
            thumb.load(if (Net.isMetered(this@MusicActivity) || Net.isWeak(this@MusicActivity)) t.thumbnail else t.bigThumbnail) {
                placeholder(R.color.surface_high)
                error(R.color.surface_high)
            }
            v.findViewById<TextView>(R.id.video_title).text = t.title
            v.findViewById<TextView>(R.id.video_info).text = item.info
            v.findViewById<TextView>(R.id.video_duration).apply {
                text = formatDuration(t.duration)
                visibility = if (t.duration > 0) View.VISIBLE else View.GONE
            }
            v.setOnClickListener { playVideo(item) }
            v.findViewById<View>(R.id.video_more).setOnClickListener { 
                MusicStore.putTracks(listOf(t))
                TrackActions.show(this@MusicActivity, it, t)
            }
        }
    }

    /** Pick a genre / mood, or type any search. */
    private fun addCollection() {
        val choices = MusicStore.moods.filter { !MusicStore.hasMood(it.key) }
        val labels = choices.map { it.title } + "Something else (artist, film, playlist link)…"
        AlertDialog.Builder(this)
            .setTitle("Add music")
            .setItems(labels.toTypedArray()) { _, i ->
                if (i < choices.size) {
                    MusicStore.addMoods(listOf(choices[i].key)).forEach { LibraryUpdater.refreshNow(this, it) }
                } else {
                    addCustomCollection()
                }
            }
            .show()
    }

    private fun addCustomCollection() {
        TrackActions.askText(
            this, "New auto-updating collection",
            "e.g. 90s Tamil hits, or paste a playlist link", "",
        ) { query ->
            val name = if (query.startsWith("http")) "My playlist" else query.replaceFirstChar { it.uppercase() }
            val c = MusicStore.addCollection(name, query)
            LibraryUpdater.refreshNow(this, c.id)
        }
    }

    private fun collectionOptions(c: MusicCollection) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += "Shuffle play" to { MusicPlayer.shuffle(this, MusicStore.tracksOf(c.id)) }
        actions += (if (c.keepOffline) "Stop keeping offline" else "Keep offline (download on Wi-Fi)") to {
            MusicStore.setKeepOffline(c.id, !c.keepOffline)
            if (!c.keepOffline) {
                Downloads.enqueueAll(this, MusicStore.tracksOf(c.id).take(60))
                TrackActions.toastDownload(this)
            }
        }
        actions += "Play this when the car connects" to {
            Prefs.carPick = SavedItem(c.name, "collection:${c.id}")
            Prefs.setAutoplaySource(Prefs.SOURCE_FAVORITE)
            Toast.makeText(this, "${c.name} will play when your car connects", Toast.LENGTH_SHORT).show()
        }
        actions += "Update now" to { LibraryUpdater.refreshNow(this, c.id) }
        actions += "Change search" to {
            TrackActions.askText(this, "Search for this collection", "Search or playlist link", c.query ?: "") { q ->
                MusicStore.editCollection(c.id, c.name, q)
                LibraryUpdater.refreshNow(this, c.id)
            }
        }
        actions += "Rename" to {
            TrackActions.askText(this, "Rename", "Name", c.name) { n -> MusicStore.editCollection(c.id, n, c.query) }
        }
        actions += "Remove" to { MusicStore.removeCollection(c.id) }
        AlertDialog.Builder(this)
            .setTitle(c.name)
            .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
            .show()
    }

    // ---------------- car autoplay ----------------

    /** Microphone button: say a song, artist, film, genre, "trending", "shuffle everything", "next"… */
    private fun listen() {
        val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "What would you like to hear?")
        try {
            voice.launch(i)
        } catch (_: Exception) {
            Toast.makeText(this, "Voice input isn't available on this phone (install or update the Google app)", Toast.LENGTH_LONG).show()
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            val q = intent.getStringExtra(android.app.SearchManager.QUERY).orEmpty()
            intent.action = Intent.ACTION_MAIN // don't repeat it on rotation
            MusicPlayer.whenReady(this) { VoiceCommands.handle(this, q.ifBlank { "shuffle everything" }) }
            return
        }
        if (intent?.getBooleanExtra(CarAutoplay.EXTRA_CAR, false) == true) {
            intent.removeExtra(CarAutoplay.EXTRA_CAR)
            MusicPlayer.whenReady(this) { startCarAutoplay() }
        }
    }

    private fun startCarAutoplay() {
        fromCar = true
        val started = when (Prefs.autoplaySource) {
            Prefs.SOURCE_FAVORITE -> playPick() || resume()
            Prefs.SOURCE_DOWNLOADS -> MusicPlayer.shuffle(this, MusicStore.tracksOf(MusicStore.DOWNLOADS)) || resume()
            Prefs.SOURCE_NEW -> MusicPlayer.shuffle(this, MusicStore.tracksOf("new")) || resume()
            Prefs.SOURCE_TRENDING -> MusicPlayer.shuffle(this, MusicStore.tracksOf("trending")) || resume()
            Prefs.SOURCE_EVERYTHING -> MusicPlayer.shuffleEverything(this) || resume()
            else -> resume()
        }
        if (!started) {
            Toast.makeText(this, "Nothing to play yet. Play or download some music first.", Toast.LENGTH_LONG).show()
            return
        }
        // Don't keep the phone screen busy while driving.
        handler.postDelayed({ if (fromCar && MusicPlayer.isPlaying) moveTaskToBack(true) }, 5000)
    }

    private fun playPick(): Boolean {
        val pick = Prefs.carPick ?: return false
        return if (pick.url.startsWith("collection:")) {
            MusicPlayer.shuffle(this, MusicStore.tracksOf(pick.url.removePrefix("collection:")))
        } else {
            MusicPlayer.playYouTube(this, pick.url, title = pick.title)
        }
    }

    private fun resume(): Boolean {
        val c = MusicPlayer.controller
        if (Prefs.lastSource != "web" && c != null && c.mediaItemCount > 0) {
            c.play()
            return true
        }
        val webUrl = Prefs.lastUrl
        if (Prefs.lastSource == "web" && webUrl != null &&
            MusicPlayer.playYouTube(this, webUrl, (Prefs.lastPosition * 1000).toLong(), Prefs.lastTitle)
        ) return true
        if (MusicPlayer.restoreAndPlay(this)) return true
        if (webUrl != null && MusicPlayer.playYouTube(this, webUrl, (Prefs.lastPosition * 1000).toLong(), Prefs.lastTitle)) return true
        // No signal and nothing to resume: play downloads.
        return MusicPlayer.shuffle(this, MusicStore.tracksOf(MusicStore.DOWNLOADS))
    }

    // ---------------- adapters ----------------

    private sealed class HomeRow {
        data class Header(val text: String) : HomeRow()
        data class Coll(val c: MusicCollection) : HomeRow()
        object Add : HomeRow()
        object ShuffleAll : HomeRow()
    }

    private inner class HomeAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var rows: List<HomeRow> = emptyList()

        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = when (rows[position]) {
            is HomeRow.Header -> 0
            HomeRow.ShuffleAll -> 2
            else -> 1
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == 2) return object : RecyclerView.ViewHolder(shuffleButton(parent)) {}
            val v = if (viewType == 0) headerView(parent) else
                LayoutInflater.from(parent.context).inflate(R.layout.item_collection, parent, false)
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val v = holder.itemView
            when (val row = rows[position]) {
                is HomeRow.Header -> (v as TextView).text = row.text
                HomeRow.ShuffleAll -> Unit
                is HomeRow.Coll -> bindCollection(v, row.c)
                HomeRow.Add -> {
                    v.findViewById<ImageView>(R.id.coll_cover).apply {
                        setImageResource(R.drawable.ic_add)
                        scaleType = ImageView.ScaleType.CENTER
                    }
                    v.findViewById<TextView>(R.id.coll_name).text = "Add music"
                    v.findViewById<TextView>(R.id.coll_info).text = "A mood, genre, artist or film"
                    v.findViewById<View>(R.id.coll_badge).visibility = View.GONE
                    v.findViewById<View>(R.id.coll_offline).visibility = View.GONE
                    v.setOnClickListener { addCollection() }
                    v.setOnLongClickListener(null)
                }
            }
        }

        private fun bindCollection(v: View, c: MusicCollection) {
            val tracks = MusicStore.tracksOf(c.id)
            val cover = v.findViewById<ImageView>(R.id.coll_cover)
            cover.scaleType = ImageView.ScaleType.CENTER_CROP
            val first = tracks.firstOrNull()
            if (first != null) {
                cover.load(first.thumbnail) {
                    placeholder(R.color.surface_high)
                    error(R.color.surface_high)
                }
            } else {
                cover.setImageResource(R.drawable.ic_music_note)
                cover.scaleType = ImageView.ScaleType.CENTER
            }
            v.findViewById<TextView>(R.id.coll_name).text = c.name
            val offlineCount = if (Prefs.offlineMode) tracks.count { MusicCache.availableOffline(it.id) } else -1
            v.findViewById<TextView>(R.id.coll_info).text = when {
                c.query == MusicStore.FOR_YOU_QUERY && tracks.isEmpty() -> "Learns from what you play"
                c.updatedAt == 0L -> if (LibraryUpdater.running) "Loading…" else "Waiting for internet…"
                offlineCount >= 0 -> "$offlineCount of ${tracks.size} offline"
                else -> "${tracks.size} songs · " + DateUtils.getRelativeTimeSpanString(c.updatedAt)
            }
            val badge = v.findViewById<TextView>(R.id.coll_badge)
            badge.visibility = if (c.newIds.isNotEmpty()) View.VISIBLE else View.GONE
            badge.text = "${c.newIds.size} NEW"
            v.findViewById<View>(R.id.coll_offline).visibility = if (c.keepOffline) View.VISIBLE else View.GONE
            v.setOnClickListener { openCollection(c.id) }
            v.setOnLongClickListener {
                collectionOptions(c)
                true
            }
        }

        private fun shuffleButton(parent: ViewGroup) =
            com.google.android.material.button.MaterialButton(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(-1, dp(56)).apply { setMargins(dp(8), 0, dp(8), dp(8)) }
                text = "Shuffle everything"
                isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setIconResource(R.drawable.ic_shuffle)
                iconGravity = com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_START
                setOnClickListener {
                    if (MusicPlayer.shuffleEverything(this@MusicActivity)) {
                        startActivity(Intent(this@MusicActivity, NowPlayingActivity::class.java))
                    } else {
                        Toast.makeText(this@MusicActivity, "Nothing to play yet. Your collections are still loading.", Toast.LENGTH_SHORT).show()
                    }
                }
            }

        private fun headerView(parent: ViewGroup) = TextView(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(-1, -2)
            setPadding(dp(8), dp(4), dp(8), dp(8))
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
    }

    private sealed class Row {
        data class Header(val text: String) : Row()
        data class Hint(val text: String) : Row()
        data class Item(val title: String, val subtitle: String, val onClick: () -> Unit) : Row()
    }

    private inner class RowsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var rows: List<Row> = emptyList()

        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Item) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = if (viewType == 1) {
                LayoutInflater.from(parent.context).inflate(android.R.layout.simple_list_item_2, parent, false).apply {
                    setBackgroundResource(android.R.drawable.list_selector_background)
                }
            } else {
                TextView(parent.context).apply { layoutParams = RecyclerView.LayoutParams(-1, -2) }
            }
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val v = holder.itemView
            val ctx = v.context
            when (val row = rows[position]) {
                is Row.Header -> (v as TextView).apply {
                    text = row.text
                    setPadding(dp(16), dp(24), dp(16), dp(8))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                }
                is Row.Hint -> (v as TextView).apply {
                    text = row.text
                    setPadding(dp(16), dp(4), dp(16), dp(8))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTypeface(null, Typeface.NORMAL)
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                }
                is Row.Item -> {
                    v.findViewById<TextView>(android.R.id.text1).apply {
                        text = row.title
                        setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                    }
                    v.findViewById<TextView>(android.R.id.text2).apply {
                        text = row.subtitle
                        setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                    }
                    v.setOnClickListener { row.onClick() }
                }
            }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
