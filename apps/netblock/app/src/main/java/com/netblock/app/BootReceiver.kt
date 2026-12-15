package com.netblock.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService

/** Turns blocking back on after a restart or an app update, if it was on before. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return
        if (!Prefs.isEnabled(context)) return
        // Only if the VPN permission is still granted (prepare() returns null then).
        if (VpnService.prepare(context) != null) return
        BlockerService.sync(context)
    }
}
