package com.netblock.app

import android.content.Context

/** What the user chose: the master switch and the list of apps that get no internet. */
object Prefs {
    private const val FILE = "netblock"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_BLOCKED = "blocked_packages"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun isEnabled(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_ENABLED, false)

    fun setEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean(KEY_ENABLED, on).apply()
    }

    fun blocked(ctx: Context): MutableSet<String> =
        HashSet(sp(ctx).getStringSet(KEY_BLOCKED, emptySet()) ?: emptySet())

    fun setBlocked(ctx: Context, pkg: String, block: Boolean) {
        val set = blocked(ctx)
        if (block) set.add(pkg) else set.remove(pkg)
        sp(ctx).edit().putStringSet(KEY_BLOCKED, set).apply()
    }
}
