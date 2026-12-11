package com.drivetube.app

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/** Spotify-style library: what plays in the car, saved items and recently played. */
class LibraryActivity : AppCompatActivity() {

    private enum class Kind { CAR, SAVED, RECENT }

    private sealed class Row {
        data class Header(val text: String) : Row()
        data class Hint(val text: String) : Row()
        data class Entry(val item: SavedItem, val kind: Kind, val subtitle: String) : Row()
    }

    private lateinit var list: ListView
    private var rows: List<Row> = emptyList()
    private val adapter = RowAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        list = ListView(this).apply {
            dividerHeight = 0
            adapter = this@LibraryActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> (rows[pos] as? Row.Entry)?.let { open(it.item.url) } }
            setOnItemLongClickListener { _, _, pos, _ ->
                (rows[pos] as? Row.Entry)?.let { showOptions(it) }
                true
            }
        }
        setContentView(list)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun refresh() {
        val r = mutableListOf<Row>()
        r += Row.Header("Plays when your car connects")
        val pick = Prefs.carPick
        if (Prefs.autoplaySource == Prefs.SOURCE_FAVORITE && pick != null) {
            r += Row.Entry(pick, Kind.CAR, "Your car pick · long-press any item to change")
        } else {
            val url = Prefs.lastUrl
            if (url != null) {
                r += Row.Entry(SavedItem(Prefs.lastTitle ?: url, url), Kind.CAR, "Resumes where you left off")
            } else {
                r += Row.Hint("Whatever you play last will resume in the car. Long-press an item to pin it instead.")
            }
        }

        r += Row.Header("Saved")
        val saved = Prefs.library()
        if (saved.isEmpty()) r += Row.Hint("Nothing saved yet. Open a video, song or playlist and choose Menu › Save to Library.")
        saved.forEach { r += Row.Entry(it, Kind.SAVED, host(it.url)) }

        r += Row.Header("Recently played")
        val recent = Prefs.recent()
        if (recent.isEmpty()) r += Row.Hint("Nothing played yet.")
        recent.forEach { r += Row.Entry(it, Kind.RECENT, host(it.url)) }

        rows = r
        adapter.notifyDataSetChanged()
    }

    private fun host(url: String): String = when {
        url.contains("music.youtube.com") -> "YouTube Music"
        url.contains("list=") -> "YouTube playlist"
        MediaUrls.isYouTube(url) -> "YouTube"
        else -> Uri.parse(url).host ?: url
    }

    private fun open(url: String) {
        if (url.startsWith("collection:")) {
            startActivity(
                Intent(this, CollectionActivity::class.java)
                    .putExtra(CollectionActivity.EXTRA_ID, url.removePrefix("collection:"))
            )
            return
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }

    private fun showOptions(entry: Row.Entry) {
        val item = entry.item
        val options = mutableListOf<Pair<String, () -> Unit>>()
        options += "Play" to { open(item.url) }
        options += "Play this when the car connects" to {
            Prefs.carPick = item
            Prefs.setAutoplaySource(Prefs.SOURCE_FAVORITE)
            Toast.makeText(this, "Will play in the car", Toast.LENGTH_SHORT).show()
        }
        if (entry.kind == Kind.CAR && Prefs.autoplaySource == Prefs.SOURCE_FAVORITE) {
            options += "Resume last played instead" to { Prefs.setAutoplaySource(Prefs.SOURCE_RESUME) }
        }
        if (entry.kind != Kind.SAVED) {
            options += "Save to Library" to { Prefs.addToLibrary(item) }
        }
        if (entry.kind == Kind.SAVED) {
            options += "Remove from Library" to { Prefs.removeFromLibrary(item.url) }
        }
        if (entry.kind == Kind.RECENT) {
            options += "Clear recently played" to { Prefs.clearRecent() }
        }
        AlertDialog.Builder(this)
            .setTitle(item.title)
            .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                options[which].second()
                refresh()
            }
            .show()
    }

    private inner class RowAdapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 3
        override fun getItemViewType(position: Int) = when (rows[position]) {
            is Row.Header -> 0
            is Row.Hint -> 1
            is Row.Entry -> 2
        }
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = rows[position] is Row.Entry

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val ctx = parent.context
            return when (val row = rows[position]) {
                is Row.Header -> (convertView as? TextView ?: TextView(ctx).apply {
                    setPadding(dp(16), dp(24), dp(16), dp(8))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                }).apply { text = row.text }

                is Row.Hint -> (convertView as? TextView ?: TextView(ctx).apply {
                    setPadding(dp(16), dp(4), dp(16), dp(8))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                }).apply { text = row.text }

                is Row.Entry -> {
                    val v = convertView ?: layoutInflater.inflate(android.R.layout.simple_list_item_2, parent, false)
                    v.findViewById<TextView>(android.R.id.text1).apply {
                        text = row.item.title
                        maxLines = 2
                        setTextColor(ContextCompat.getColor(ctx, if (row.kind == Kind.CAR) R.color.accent else R.color.text_primary))
                    }
                    v.findViewById<TextView>(android.R.id.text2).apply {
                        text = row.subtitle
                        setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                    }
                    v
                }
            }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
