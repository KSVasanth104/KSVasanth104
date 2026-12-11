package com.drivetube.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object Net {
    lateinit var client: OkHttpClient
        private set
    private lateinit var app: Context

    fun init(ctx: Context) {
        app = ctx.applicationContext
        client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .build()
    }

    /**
     * Weak or patchy signal: no confirmed internet, a slow connection type, or the speed the
     * player actually measured is low (below ~500 kbps).
     */
    fun isWeak(ctx: Context = app): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return true
        val link = caps.linkDownstreamBandwidthKbps
        if (link in 1 until 1500) return true
        val measured = try {
            DefaultBandwidthMeter.getSingletonInstance(ctx).bitrateEstimate
        } catch (_: Exception) {
            0L
        }
        return measured in 1 until 500_000
    }

    fun isOnline(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Mobile data (or a metered hotspot). */
    fun isMetered(ctx: Context): Boolean =
        ctx.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true
}
