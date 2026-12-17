package com.drivetube.app

/**
 * Keeps the music in the chosen language (Settings › Music language). Song lists are searched in
 * that language already; this catches the ones that slip in from another language (a Hindi or
 * Telugu version, a Korean hit), and checks liked / downloaded songs before they're shuffled in.
 */
object Lang {
    private val alias = mapOf(
        "bollywood" to "hindi", "tollywood" to "telugu", "mollywood" to "malayalam",
        "sandalwood" to "kannada", "kollywood" to "tamil", "kpop" to "korean", "k pop" to "korean",
    )
    private val named = Regex(
        "\\b(tamil|hindi|telugu|malayalam|kannada|english|punjabi|bhojpuri|marathi|bengali|gujarati|korean|" +
            "bollywood|tollywood|mollywood|sandalwood|kollywood|kpop|k pop)\\b"
    )
    /** Letters of other scripts: Devanagari to Oriya, Telugu to Sinhala, Arabic, Cyrillic, Japanese, Chinese, Korean. */
    private val otherScript = Regex("[\\u0900-\\u0B7F\\u0C00-\\u0DFF\\u0600-\\u06FF\\u0400-\\u04FF\\u3040-\\u30FF\\u4E00-\\u9FFF\\uAC00-\\uD7AF]")
    /** Clearly a Tamil song: Tamil letters, "Tamil", or a Tamil music composer. */
    private val tamilHint = Regex(
        "[\\u0B80-\\u0BFF]|\\b(tamil|kollywood|anirudh|ilaiyaraaja|ilayaraja|ilaiyaraja|ilayaraaja|yuvan|yuvan shankar raja|" +
            "harris jayaraj|g v prakash|gv prakash|santhosh narayanan|imman|hiphop tamizha|sean roldan|ghibran|vidyasagar|" +
            "leon james|govind vasantha|justin prabhakaran|vijay antony|arivu|dhee|sid sriram|a r rahman|ar rahman|rahman)\\b"
    )

    fun chosen(): String? = Prefs.musicLanguage.lowercase().trim().takeUnless { it.isEmpty() || it == "any" }

    private fun text(t: Track) = VoiceCommands.normalize(t.title + " " + t.artist)

    /** False for a song that's plainly in a language other than [lang]. */
    fun fits(t: Track, lang: String? = chosen()): Boolean {
        lang ?: return true
        val s = text(t)
        if (lang == "tamil" && otherScript.containsMatchIn(s)) return false
        val langs = named.findAll(s).map { alias[it.value] ?: it.value }.toSet()
        return langs.isEmpty() || lang in langs
    }

    /** True when the song itself shows it's in [lang] (for songs not found by a search in that language). */
    fun shows(t: Track, lang: String? = chosen()): Boolean {
        lang ?: return true
        val s = text(t)
        return if (lang == "tamil") tamilHint.containsMatchIn(s) else Regex("\\b$lang\\b").containsMatchIn(s)
    }
}
