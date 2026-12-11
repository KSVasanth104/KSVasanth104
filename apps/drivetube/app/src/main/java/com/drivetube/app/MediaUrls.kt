package com.drivetube.app

import android.net.Uri

/** Helpers for recognising and normalising YouTube / YouTube Music links. */
object MediaUrls {
    private val ytHost = Regex("(^|\\.)(youtube\\.com|youtu\\.be|youtube-nocookie\\.com)$")

    fun isYouTube(url: String?): Boolean {
        val host = parse(url)?.host?.lowercase() ?: return false
        return ytHost.containsMatchIn(host)
    }

    /** A page that plays a specific video, song or playlist. */
    fun isMedia(url: String?): Boolean {
        val uri = parse(url) ?: return false
        if (!isYouTube(url)) return false
        val path = uri.path ?: ""
        return path.startsWith("/watch") || path.startsWith("/shorts/") ||
            (uri.host == "youtu.be" && path.length > 1)
    }

    /** Keeps only what identifies the item, so the same video isn't saved twice. */
    fun canonical(url: String): String {
        val uri = parse(url) ?: return url
        return try {
            if (uri.path?.startsWith("/watch") == true) {
                val b = uri.buildUpon().clearQuery().fragment(null)
                uri.getQueryParameter("v")?.let { b.appendQueryParameter("v", it) }
                uri.getQueryParameter("list")?.let { b.appendQueryParameter("list", it) }
                b.build().toString()
            } else {
                uri.buildUpon().fragment(null).build().toString()
            }
        } catch (e: Exception) {
            url
        }
    }

    fun videoId(url: String?): String? {
        val uri = parse(url) ?: return null
        return try {
            when {
                uri.host == "youtu.be" -> uri.pathSegments.firstOrNull()
                uri.path?.startsWith("/shorts/") == true -> uri.pathSegments.getOrNull(1)
                else -> uri.getQueryParameter("v")
            }
        } catch (e: Exception) {
            null
        }
    }

    fun thumbnail(url: String?): String? = videoId(url)?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }

    private fun parse(url: String?): Uri? {
        if (url.isNullOrBlank()) return null
        val uri = Uri.parse(url)
        return if (uri.isHierarchical && uri.host != null) uri else null
    }
}
