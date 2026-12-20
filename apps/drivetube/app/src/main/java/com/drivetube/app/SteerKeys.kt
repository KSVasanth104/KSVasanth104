package com.drivetube.app

import android.os.Handler
import android.os.Looper

/**
 * The steering wheel's ^ / v buttons, read as patterns:
 *  - one press: jump 10 seconds forward / back (or the next / previous item if it can't jump),
 *  - the same button twice quickly: next / previous song or video,
 *  - ^ v ^ quickly: start Talk with Gemini (or end the chat if one is on),
 *  - v ^ v quickly: the phone listens and plays what you ask for (see [ListenActivity]).
 * Each press waits [WAIT_MS] to see whether more follow.
 */
class SteerKeys(
    private val where: String,
    private val canJump: () -> Boolean,
    private val jump: (forward: Boolean) -> Unit,
    private val skip: (forward: Boolean) -> Unit,
    private val gemini: () -> Unit,
    private val listen: () -> Unit,
) {
    companion object {
        const val WAIT_MS = 600L
        private val GEMINI = listOf(true, false, true)
        private val LISTEN = listOf(false, true, false)
        private fun arrow(forward: Boolean) = if (forward) "^" else "v"
    }

    private val main = Handler(Looper.getMainLooper())
    private val presses = ArrayList<Boolean>()
    private var from = ""
    private val settle = Runnable {
        val left = presses.toList()
        presses.clear()
        left.forEach { single(it) }
    }

    /** Call on the main thread. */
    fun press(forward: Boolean, from: String) {
        this.from = from
        main.removeCallbacks(settle)
        presses += forward
        val n = presses.size
        when {
            n >= 3 && presses.subList(n - 3, n) == GEMINI -> {
                val before = presses.take(n - 3)
                presses.clear()
                before.forEach { single(it) }
                log("^ v ^: Gemini")
                gemini()
            }
            n >= 3 && presses.subList(n - 3, n) == LISTEN -> {
                val before = presses.take(n - 3)
                presses.clear()
                before.forEach { single(it) }
                log("v ^ v: listen")
                listen()
            }
            n >= 2 && presses[n - 1] == presses[n - 2] -> {
                val before = presses.take(n - 2)
                presses.clear()
                before.forEach { single(it) }
                log("${arrow(forward)} ${arrow(forward)}: ${if (forward) "next" else "previous"}")
                skip(forward)
            }
            else -> main.postDelayed(settle, WAIT_MS)
        }
    }

    private fun single(forward: Boolean) {
        if (canJump()) {
            log("${arrow(forward)}: jump 10 s")
            jump(forward)
        } else {
            log("${arrow(forward)}: can't jump here, ${if (forward) "next" else "previous"}")
            skip(forward)
        }
    }

    private fun log(what: String) = VoiceLog.add("Steering ($where, from $from) $what")
}
