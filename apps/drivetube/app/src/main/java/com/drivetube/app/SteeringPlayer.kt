package com.drivetube.app

import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession

/**
 * The steering wheel's ^ / v buttons (and the car screen's next / previous): see [SteerKeys].
 * One press jumps 10 seconds, twice quickly goes to the next / previous song, ^ v ^ starts Gemini,
 * v ^ v listens for what to play.
 * Drive Tube's own screens and notification still skip songs as usual.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class SteeringPlayer(
    player: Player,
    private val ownPackage: String,
    private val session: () -> MediaSession?,
    gemini: () -> Unit,
    listen: () -> Unit,
) : ForwardingPlayer(player) {

    companion object {
        private const val JUMP_MS = 10_000L
    }

    private val keys = SteerKeys(
        "music",
        canJump = { isCurrentMediaItemSeekable && !isCurrentMediaItemLive && duration != C.TIME_UNSET && duration > 0 },
        jump = { forward ->
            val target = currentPosition + if (forward) JUMP_MS else -JUMP_MS
            if (forward && target >= duration - 1_000) nextItem() else seekTo(target.coerceAtLeast(0))
        },
        skip = { forward -> if (forward) nextItem() else previousItem() },
        gemini = gemini,
        listen = listen,
    )

    private fun nextItem() = super.seekToNextMediaItem()
    private fun previousItem() = super.seekToPreviousMediaItem()

    /** Who sent a next / previous, when it's the car or a Bluetooth device rather than Drive Tube. */
    private fun carSender(): String? {
        if (Prefs.steerButtons != "jump") return null
        val pkg = runCatching { session()?.controllerForCurrentRequest?.packageName }.getOrNull() ?: return null
        return pkg.takeIf { it != ownPackage }
    }

    /**
     * A steering wheel / Bluetooth key. Media3 credits these to Drive Tube's own notification, so
     * they come here from [CarLibrary.onMediaButtonEvent] instead of through [seekToNext].
     */
    fun mediaKey(forward: Boolean, from: String) = keys.press(forward, from)

    override fun seekToNext() {
        carSender()?.let { keys.press(true, it) } ?: super.seekToNext()
    }

    override fun seekToNextMediaItem() {
        carSender()?.let { keys.press(true, it) } ?: super.seekToNextMediaItem()
    }

    override fun seekToPrevious() {
        carSender()?.let { keys.press(false, it) } ?: super.seekToPrevious()
    }

    override fun seekToPreviousMediaItem() {
        carSender()?.let { keys.press(false, it) } ?: super.seekToPreviousMediaItem()
    }
}
