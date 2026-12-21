package com.drivetube.app

import android.content.Context
import android.content.Intent

/**
 * Opens Google's own Gemini app, listening (like holding the voice button), from the steering wheel.
 * Works when Gemini is the phone's assistant. Gemini Live itself can't be opened by another app:
 * once Gemini is listening, say "start Live" or tap Live.
 */
object GeminiApp {
    private const val PACKAGE = "com.google.android.apps.bard"

    /** The ways to open the assistant listening, best first. */
    private fun candidates(ctx: Context): List<Intent> = listOfNotNull(
        Intent(Intent.ACTION_VOICE_COMMAND),
        Intent(Intent.ACTION_VOICE_ASSIST),
        ctx.packageManager.getLaunchIntentForPackage(PACKAGE),
    )

    fun installed(ctx: Context): Boolean = ctx.packageManager.getLaunchIntentForPackage(PACKAGE) != null

    /** From the steering wheel (Drive Tube in the background). */
    fun openVoice(ctx: Context) {
        val app = ctx.applicationContext
        if (!android.provider.Settings.canDrawOverlays(app)) {
            val msg = "To open Gemini from the steering wheel, allow DriveTube to appear on top, in DriveTube Settings, Car autoplay."
            VoiceLog.add("Gemini app not opened: $msg")
            Speech.say(app, msg)
            return
        }
        val intent = candidates(app).firstOrNull { it.resolveActivity(app.packageManager) != null }
        if (intent == null) {
            VoiceLog.add("Gemini app not opened: no assistant on this phone")
            Speech.say(app, "I couldn't find the Gemini app on this phone.")
            return
        }
        VoiceLog.add("^ v ^ → Gemini app (${intent.action ?: "open"})")
        OverlayLaunch.start(app, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
