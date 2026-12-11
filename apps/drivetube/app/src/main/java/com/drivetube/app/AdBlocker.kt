package com.drivetube.app

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Brave-style request blocking: known ad/tracker hosts plus YouTube ad endpoints. */
object AdBlocker {
    private const val LIST_URL = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"
    private const val DOWNLOADED = "blocklist_downloaded.txt"

    @Volatile
    private var hosts: Set<String> = emptySet()

    /** YouTube ad / ad-tracking endpoints (matched against the path on any host). */
    private val pathRules = listOf(
        "/pagead/", "/api/stats/ads", "/api/stats/atr", "/ptracking", "/get_midroll_",
        "/pcs/activeview", "/ad_data_204", "/youtubei/v1/player/ad_break", "/generate_204?ad",
    )

    /** Hosts that must never be blocked by the host list, or video playback breaks. */
    private val protectedSuffixes = listOf(
        "youtube.com", "googlevideo.com", "ytimg.com", "ggpht.com", "youtu.be",
        "youtube-nocookie.com", "gstatic.com", "accounts.google.com", "www.google.com",
    )

    val count: Int get() = hosts.size

    fun load(ctx: Context) {
        thread(name = "adblock-load", isDaemon = true) { loadNow(ctx) }
    }

    private fun loadNow(ctx: Context) {
        val set = HashSet<String>(4096)
        try {
            ctx.assets.open("blocklist.txt").bufferedReader().useLines { parse(it, set) }
        } catch (_: Exception) {
        }
        val f = File(ctx.filesDir, DOWNLOADED)
        if (f.exists()) {
            try {
                f.bufferedReader().useLines { parse(it, set) }
            } catch (_: Exception) {
            }
        }
        hosts = set
    }

    private fun parse(lines: Sequence<String>, out: MutableSet<String>) {
        for (raw in lines) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val parts = line.split(' ', '\t').filter { it.isNotEmpty() }
            val host = (if (parts.size >= 2) parts[1] else parts[0]).lowercase()
            if (!host.contains('.') || host == "0.0.0.0" || host.endsWith(".localdomain") ||
                host == "localhost.localdomain" || host == "broadcasthost"
            ) continue
            out.add(host)
        }
    }

    fun shouldBlock(uri: Uri): Boolean {
        val host = uri.host?.lowercase() ?: return false
        val path = uri.encodedPath ?: ""
        val full = if (uri.encodedQuery != null) "$path?${uri.encodedQuery}" else path
        if (pathRules.any { full.startsWith(it) }) return true
        if (protectedSuffixes.any { host == it || host.endsWith(".$it") }) return false
        val set = hosts
        var h = host
        while (true) {
            if (set.contains(h)) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
            if (!h.contains('.')) return false
        }
    }

    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    /** Downloads a large community hosts list. Callback runs on a background thread. */
    fun downloadFullList(ctx: Context, done: (ok: Boolean, count: Int) -> Unit) {
        thread(name = "adblock-update", isDaemon = true) {
            val ok = try {
                val conn = URL(LIST_URL).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                val tmp = File(ctx.filesDir, "$DOWNLOADED.tmp")
                conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                conn.disconnect()
                tmp.renameTo(File(ctx.filesDir, DOWNLOADED))
            } catch (e: Exception) {
                false
            }
            loadNow(ctx)
            done(ok, count)
        }
    }
}
