package com.drivetube.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/**
 * General-knowledge questions go to Google Gemini. In the car, Gemini is built into Android Auto:
 * hold the voice button and say "Hey Google, let's talk" for a spoken conversation.
 */
object Gemini {
    private const val PACKAGE = "com.google.android.apps.bard"

    const val CAR_HINT = "For questions, ask Gemini directly. Hold the voice button and say: Hey Google, let's talk."

    private val question = Regex(
        "^(what|whats|what's|who|whos|who's|why|how|when|where|which|whose|is|are|was|were|can|could|does|do|did|" +
            "should|will|would|explain|tell me about|tell me|teach me|define|meaning of|difference between|" +
            "let's talk|lets talk|talk to me|quiz me)\\b|" +
            "(என்ன|எப்படி|ஏன்|யார்|எங்கே|எப்போ|எப்போது|எத்தனை|na enna|nna enna|naa enna|eppadi|epdi|\\byen\\b|\\byaaru\\b|" +
            "pathi sollu|patthi sollu|பத்தி சொல்லு|பற்றி சொல்லு|explain pannu|sollikudu|விளக்கு)"
    )
    private val commands = Regex("\\b(play|shuffle|next|pause|resume|stop|previous|skip|open|start)\\b")
    private val music = Regex("\\b(song|songs|music|bgm|album|playlist|video|videos|news|radio|live|podcast)\\b|பாட்டு|பாடல்")

    /** A question or "let's talk", not a request for music or talk shows. */
    fun isQuestion(raw: String): Boolean {
        val q = VoiceCommands.normalize(raw)
            .replace(Regex("\\b(on drive ?tube|drive ?tube|hey google|ok google|please)\\b"), " ").trim()
        if (commands.containsMatchIn(q) || music.containsMatchIn(q)) return false
        return question.containsMatchIn(q)
    }

    /** Opens Gemini listening (it answers out loud); falls back to the Gemini app, then the Play Store. */
    fun open(ctx: Context) {
        val tries = listOf(
            Intent(Intent.ACTION_VOICE_COMMAND),
            ctx.packageManager.getLaunchIntentForPackage(PACKAGE),
            Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PACKAGE")),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$PACKAGE")),
        )
        for (i in tries) {
            if (i == null) continue
            if (runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        }
        Toast.makeText(ctx, "Install the Gemini app from the Play Store", Toast.LENGTH_LONG).show()
    }
}
