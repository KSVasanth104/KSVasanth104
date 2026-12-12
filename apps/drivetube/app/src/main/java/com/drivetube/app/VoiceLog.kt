package com.drivetube.app

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The last car voice requests and Talk attempts, and what happened to each. Shown in
 * Settings › Voice log, so a problem in the car can be seen afterwards and fixed.
 */
object VoiceLog {
    private const val MAX = 60
    private lateinit var sp: SharedPreferences
    private val time = SimpleDateFormat("d MMM HH:mm:ss", Locale.ENGLISH)

    fun init(ctx: Context) {
        sp = ctx.applicationContext.getSharedPreferences("voice_log", Context.MODE_PRIVATE)
    }

    @Synchronized
    fun add(line: String) {
        if (!::sp.isInitialized) return
        android.util.Log.i("VoiceLog", line)
        val old = sp.getString("lines", "").orEmpty().split('\n').filter { it.isNotBlank() }
        val all = (old + "${time.format(Date())}  ${line.replace('\n', ' ')}").takeLast(MAX)
        sp.edit().putString("lines", all.joinToString("\n")).apply()
    }

    /** Newest first. */
    fun text(): String = sp.getString("lines", "").orEmpty().split('\n').filter { it.isNotBlank() }
        .reversed().joinToString("\n").ifEmpty { "Nothing yet. Ask for something in the car, then look here." }

    fun clear() = sp.edit().remove("lines").apply()
}
