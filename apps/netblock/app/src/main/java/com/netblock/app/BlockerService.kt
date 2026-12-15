package com.netblock.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.util.concurrent.CopyOnWriteArraySet

/**
 * How the blocking works: Android lets an app create a VPN and say exactly which apps go through it
 * (addAllowedApplication). NetBlock creates one that only the chosen apps go through, and simply
 * throws away every packet they send. Those apps see "no internet"; every other app is untouched
 * and keeps using Wi-Fi / mobile data directly. Nothing ever leaves the phone through NetBlock.
 */
class BlockerService : VpnService() {

    companion object {
        private const val TAG = "NetBlock"
        private const val ACTION_APPLY = "com.netblock.app.APPLY"
        private const val ACTION_STOP = "com.netblock.app.STOP"

        /** Starts, updates or stops blocking to match what is saved in [Prefs]. */
        fun sync(ctx: Context) {
            val run = Prefs.isEnabled(ctx) && Prefs.blocked(ctx).isNotEmpty()
            if (!run && !Status.running) return
            val intent = Intent(ctx, BlockerService::class.java)
                .setAction(if (run) ACTION_APPLY else ACTION_STOP)
            try {
                ctx.startService(intent)
            } catch (e: Exception) {
                // Android refuses to start services from the background in some cases.
                Log.w(TAG, "Could not start the blocker", e)
            }
        }
    }

    /** Lets the screen show whether blocking is really running. */
    object Status {
        @Volatile var running = false
            private set
        @Volatile var appCount = 0
            private set

        private val listeners = CopyOnWriteArraySet<() -> Unit>()
        private val main = Handler(Looper.getMainLooper())

        fun addListener(l: () -> Unit) { listeners.add(l) }
        fun removeListener(l: () -> Unit) { listeners.remove(l) }

        internal fun set(running: Boolean, appCount: Int) {
            this.running = running
            this.appCount = appCount
            main.post { listeners.forEach { it() } }
        }
    }

    private var tun: ParcelFileDescriptor? = null
    private var drainThread: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // ACTION_APPLY from the app, or no action when Android starts us (always-on VPN, restart).
        if (intent?.action == ACTION_STOP || !Prefs.isEnabled(this)) {
            stopBlocking()
            return START_NOT_STICKY
        }
        if (!applyBlocking()) {
            stopBlocking()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    /** (Re)builds the VPN with the current list of blocked apps. Returns false if nothing to block. */
    private fun applyBlocking(): Boolean {
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            // Catch everything the blocked apps send, over IPv4 and IPv6.
            .addAddress("10.111.222.1", 32)
            .addRoute("0.0.0.0", 0)
            .addAddress("fd00:6e62:6c6b::1", 128)
            .addRoute("::", 0)
            .setBlocking(false)
            .setConfigureIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)

        var added = 0
        for (pkg in Prefs.blocked(this)) {
            if (pkg == packageName) continue
            try {
                builder.addAllowedApplication(pkg)
                added++
            } catch (e: PackageManager.NameNotFoundException) {
                // The app was uninstalled; skip it.
            }
        }
        // IMPORTANT: a VPN with no apps listed would apply to EVERY app and cut off the whole phone.
        if (added == 0) return false

        val newTun = try {
            builder.establish()
        } catch (e: Exception) {
            Log.w(TAG, "Could not start the VPN", e)
            null
        } ?: return false // permission was taken away, or another VPN app is always-on

        // Swap in the new list without a gap, then close the old one.
        val oldTun = tun
        val oldThread = drainThread
        tun = newTun
        drainThread = startDrain(newTun)
        oldThread?.interrupt()
        closeQuietly(oldTun)

        Status.set(running = true, appCount = added)
        return true
    }

    /** Reads and throws away what the blocked apps send, so their connections just fail. */
    private fun startDrain(pfd: ParcelFileDescriptor): Thread {
        val thread = Thread({
            val fd = pfd.fileDescriptor
            val buffer = ByteArray(32 * 1024)
            val pollFds = arrayOf(StructPollfd().apply {
                this.fd = fd
                events = OsConstants.POLLIN.toShort()
            })
            val errorMask = OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL
            try {
                loop@ while (!Thread.currentThread().isInterrupted) {
                    val ready = try {
                        Os.poll(pollFds, 2000)
                    } catch (e: ErrnoException) {
                        if (e.errno == OsConstants.EINTR) continue@loop else break@loop
                    }
                    if (ready <= 0) continue@loop
                    if ((pollFds[0].revents.toInt() and errorMask) != 0) break@loop
                    while (true) {
                        val n = try {
                            Os.read(fd, buffer, 0, buffer.size)
                        } catch (e: ErrnoException) {
                            if (e.errno == OsConstants.EAGAIN) break else break@loop
                        }
                        if (n <= 0) break
                        // Dropped.
                    }
                }
            } catch (e: Exception) {
                // The VPN was closed; nothing to do.
            }
        }, "netblock-drain")
        thread.isDaemon = true
        thread.start()
        return thread
    }

    private fun stopBlocking() {
        drainThread?.interrupt()
        drainThread = null
        closeQuietly(tun)
        tun = null
        Status.set(running = false, appCount = 0)
        stopSelf()
    }

    /** The user turned NetBlock off in Android's VPN settings, or another VPN app took over. */
    override fun onRevoke() {
        Prefs.setEnabled(this, false)
        stopBlocking()
    }

    override fun onDestroy() {
        drainThread?.interrupt()
        closeQuietly(tun)
        tun = null
        Status.set(running = false, appCount = 0)
        super.onDestroy()
    }

    private fun closeQuietly(pfd: ParcelFileDescriptor?) {
        try {
            pfd?.close()
        } catch (e: Exception) {
        }
    }
}
