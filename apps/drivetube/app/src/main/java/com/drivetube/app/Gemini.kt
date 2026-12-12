package com.drivetube.app

/**
 * Which voice requests are for Gemini (Talk mode) rather than for music: questions
 * ("what is inflation") and "let's talk", but not "play the talk show" or "tamil news".
 */
object Gemini {
    private val question = Regex(
        "^(what|whats|what's|who|whos|who's|why|how|when|where|which|whose|is|are|was|were|can|could|does|do|did|" +
            "should|will|would|explain|tell me about|tell me|teach me|define|meaning of|difference between|quiz me)\\b|" +
            "(என்ன|எப்படி|ஏன்|யார்|எங்கே|எப்போ|எப்போது|எத்தனை|na enna|nna enna|naa enna|eppadi|epdi|\\byen\\b|\\byaaru\\b|" +
            "pathi sollu|patthi sollu|பத்தி சொல்லு|பற்றி சொல்லு|explain pannu|sollikudu|விளக்கு)"
    )
    private val talk = Regex(
        "^((play|start|open) )?(let's talk|lets talk|let us talk|talk|talk to me|talk with me|chat|let's chat|lets chat|gemini|" +
            "talk to gemini|talk with gemini|ask gemini|gemini live|gemini chat|talking|" +
            "pesalaam|pesalam|பேசலாம்|vaa pesalaam|vaa pesalam|வா பேசலாம்|நண்பா|nanba|machan pesalaam)$"
    )
    /**
     * Google Assistant in the car refuses "play Gemini" (it isn't music) and blocks "news" as video,
     * but passes "play Gemini podcast on DriveTube" to DriveTube. So these start a chat too.
     */
    private val talkPodcast = Regex(
        "^((play|start|open) )?(the |my )?(gemini|nanba|nanban|pesalaam|pesalam|machan|ai friend|ai buddy|chat|talk)" +
            "( (podcast|podcasts|radio|chat|talk|live|conversation|friend|time))?$"
    )
    private val commands = Regex("\\b(play|shuffle|next|pause|resume|stop|previous|skip|open|start)\\b")
    private val media = Regex(
        "\\b(song|songs|music|bgm|album|playlist|video|videos|news|radio|live|podcast|show|shows|comedy|speech|" +
            "speeches|interview|interviews|debate|story|stories)\\b|பாட்டு|பாடல்"
    )

    private fun clean(raw: String) = VoiceCommands.normalize(raw)
        .replace(Regex("\\b(on drive ?tube|in drive ?tube|drive ?tube|hey google|ok google|please)\\b"), " ")
        .replace(Regex("\\s+"), " ").trim()

    /** "Let's talk", "talk to Gemini", "pesalaam": start a conversation. */
    fun isTalkStart(raw: String): Boolean = clean(raw).let { talk.matches(it) || talkPodcast.matches(it) }

    /** A question, not a request for music or a show. */
    fun isQuestion(raw: String): Boolean {
        val q = clean(raw)
        if (isTalkStart(raw)) return true
        if (commands.containsMatchIn(q) || media.containsMatchIn(q)) return false
        return question.containsMatchIn(q)
    }
}
