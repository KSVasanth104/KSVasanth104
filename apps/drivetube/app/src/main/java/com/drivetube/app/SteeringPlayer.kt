package com.drivetube.app

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession

/**
 * The steering wheel's ^ / v buttons (and the car screen's next / previous) jump 10 seconds
 * forward or back; pressing twice quickly goes to the next / previous song. Drive Tube's own
 * screens and notification still skip songs as usual.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class SteeringPlayer(
    player: Player,
    private val ownPackage: String,
    private val session: () -> MediaSession?,
) : ForwardingPlayer(player) {

    companion object {
        private const val JUMP_MS = 10_000L
        private const val DOUBLE_PRESS_MS = 450L
    }

    private val main = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null
    private var pendingForward = false

    /** A press from the car or a Bluetooth button, not from Drive Tube itself. */
    private fun fromCar(): Boolean {
        if (Prefs.steerButtons != "jump") return false
        val pkg = runCatching { session()?.controllerForCurrentRequest?.packageName }.getOrNull() ?: return false
        return pkg != ownPackage
    }

    private fun canJump(): Boolean =
        isCurrentMediaItemSeekable && !isCurrentMediaItemLive && duration != C.TIME_UNSET && duration > 0

    /**
     * A steering wheel / Bluetooth key. Media3 credits these to Drive Tube's own notification, so
     * they come here from [CarLibrary.onMediaButtonEvent] instead of through [seekToNext].
     */
    fun mediaKey(forward: Boolean, from: String) {
        val jump = canJump()
        VoiceLog.add("Steering ${if (forward) "next" else "previous"} from $from: ${if (jump) "jump 10 s" else "can't jump here, skipping"}")
        if (forward) press(true) { super.seekToNextMediaItem() } else press(false) { super.seekToPreviousMediaItem() }
    }

    private fun press(forward: Boolean, skip: () -> Unit) {
        val waiting = pending
        if (waiting != null && pendingForward == forward) {
            // Second press: a whole song instead.
            main.removeCallbacks(waiting)
            pending = null
            skip()
            return
        }
        waiting?.let { main.removeCallbacks(it); it.run() }
        if (!canJump()) { skip(); return }
        val r = Runnable {
            pending = null
            val target = currentPosition + if (forward) JUMP_MS else -JUMP_MS
            when {
                forward && target >= duration - 1_000 -> skip()
                else -> seekTo(target.coerceAtLeast(0))
            }
        }
        pending = r
        pendingForward = forward
        main.postDelayed(r, DOUBLE_PRESS_MS)
    }

    override fun seekToNext() {
        if (fromCar()) press(true) { super.seekToNext() } else super.seekToNext()
    }

    override fun seekToNextMediaItem() {
        if (fromCar()) press(true) { super.seekToNextMediaItem() } else super.seekToNextMediaItem()
    }

    override fun seekToPrevious() {
        if (fromCar()) press(false) { super.seekToPreviousMediaItem() } else super.seekToPrevious()
    }

    override fun seekToPreviousMediaItem() {
        if (fromCar()) press(false) { super.seekToPreviousMediaItem() } else super.seekToPreviousMediaItem()
    }
}
