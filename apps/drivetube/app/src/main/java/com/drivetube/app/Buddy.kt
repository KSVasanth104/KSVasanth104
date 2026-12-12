package com.drivetube.app

import android.content.Context
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.OverloadedException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaUserLocation
import com.anthropic.models.beta.messages.BetaWebSearchTool20260318
import com.anthropic.models.beta.messages.MessageCreateParams
import java.text.SimpleDateFormat
import java.time.Duration
import java.util.Date
import java.util.Locale

/**
 * The learning buddy: a friend to talk with on the drive about maths, physics, cars, countries,
 * geography, politics, the economy, money, relationships or anything else. Answers come from Claude
 * (Anthropic's AI) and are read aloud.
 *
 * The conversation is remembered until "new topic", so "tell me more", "give me an example"
 * and "quiz me" carry on from the last answer.
 */
object Buddy {

    const val PREFIX = "buddy:"         // a spoken answer in the player queue
    const val ASK = "buddyask:"         // a car-screen item that asks something when played

    val TOPICS = listOf(
        "Maths", "Physics", "Cars", "Countries", "Geography",
        "Politics", "Economy", "Money", "Relationships",
    )

    const val MODEL_DEFAULT = "claude-opus-5-5"

    class Answer(val question: String, val text: String, val ok: Boolean)

    private class Turn(val question: String, val replies: List<BetaMessage>)

    private val lock = Any()
    private val turns = mutableListOf<Turn>()
    private var startedOn: String? = null
    private var client: AnthropicClient? = null
    private var clientKey: String? = null

    /** Requests that are for the buddy, not for music. */
    private val askWords = Regex(
        "^(teach me|teach us|explain|tell me about|tell me more|tell us about|talk about|let's talk|lets talk|" +
            "let us talk|discuss|i want to learn|i'd like to learn|learn about|learn|lesson|a lesson|class on|" +
            "quiz me|quiz|ask me|test me|buddy|my buddy|learning buddy|ask buddy|question|i have a question|" +
            "what is|what are|what's|what was|what were|what does|what do|what happens|what would|" +
            "why is|why are|why do|why does|why did|why was|why were|why can't|why don't|" +
            "how does|how do|how is|how are|how did|how can|how much|how many|how far|how long|how big|how to|" +
            "who is|who was|who were|who invented|who discovered|when did|when was|where is|where are|" +
            "should i|is it true|is it better|can you explain|give me an example|another example|" +
            "new topic|change topic|surprise me with a topic|something interesting)\\b"
    )
    /** Follow-ups that only make sense while a conversation is going. */
    private val followWords = Regex(
        "^(continue|carry on|go on|keep going|more|next question|another one|another question|" +
            "the answer is|my answer is|i think it's|i think it is|i think|is it|yes|no|okay go on|ok go on)\\b"
    )
    /** Asking to start the buddy: "buddy", "open buddy", "pesalaam", "நண்பா". */
    private val startWords = Regex(
        "(?U)\\b(learning buddy|my buddy|buddy|பட்டி|nanba|nanbaa|நண்பா|pesalaam|pesalam|பேசலாம்|" +
            "kathukalaam|kathukalam|கத்துக்கலாம்|let's talk|lets talk|talk to me|chat)\\b"
    )
    /** Tamil and Tanglish ways of asking something ("inflation na enna", "turbo pathi sollu"). */
    private val tamilAsk = Regex(
        "(?U)(என்றால் என்ன|னா என்ன|ன்னா என்ன|\\bna enna\\b|\\bnna enna\\b|\\bnaa enna\\b|பத்தி சொல்லு|பற்றி சொல்லு|" +
            "\\bpathi sollu|\\bpatthi sollu|explain pannu|விளக்கு|\\bvilakku\\b|sollikudu|sollikkudu|சொல்லிக்குடு|" +
            "சொல்லிக் கொடு|சொல்லிக்கொடு|எப்படி வேலை செய்யுது|eppadi work aagudhu|eppadi work aguthu|quiz pannu)"
    )
    private val stripLead = Regex("^(please |hey |ok |okay |play |start |open |ask )+")
    private val bye = Regex(
        "(?U)^(stop|stop it|bye|bye bye|goodbye|good bye|that's all|thats all|enough|podhum|pothum|pothum da|போதும்|" +
            "சரி bye|seri bye|sari bye|ok bye|okay bye|poitu varen|poittu varen|போயிட்டு வரேன்|நிறுத்து|niruthu|" +
            "stop pannu|thank you bye|thanks bye|exit|quit)( da| machan| மச்சான்| டா)?$"
    )
    private val musicWords = Regex("\\b(song|songs|music|bgm|album|playlist|video|videos|movie songs?)\\b")

    fun hasKey() = Prefs.buddyKey.isNotBlank()

    /** True when a spoken request is a question or lesson for the buddy. */
    fun wants(raw: String): Boolean {
        val q = stripLead.replace(VoiceCommands.normalize(raw), "").trim()
        if (q.isEmpty() || musicWords.containsMatchIn(q)) return false
        if (TOPICS.any { q == it.lowercase() || q == "${it.lowercase()} lesson" }) return true
        return askWords.containsMatchIn(q) || startWords.containsMatchIn(q) || tamilAsk.containsMatchIn(q) ||
            (hasConversation && followWords.containsMatchIn(q))
    }

    /** "buddy", "open buddy on DriveTube": start talking without a question yet. */
    fun isJustStart(raw: String): Boolean {
        var q = stripLead.replace(VoiceCommands.normalize(raw), "")
        q = startWords.replace(q, " ")
        q = Regex("(?U)\\b(on|in|from|with|to|the|my|a|drive ?tube|open|start|turn on|let's|lets|me|please|da|machan|மச்சான்)\\b").replace(q, " ")
        return q.isBlank()
    }

    fun isBye(raw: String): Boolean = bye.matches(VoiceCommands.normalize(raw))

    private val mixed get() = Prefs.buddyLanguage == "Mix"

    /** What the buddy says when it starts listening. */
    fun greeting(): String = when {
        Prefs.buddyLanguage == "English" || (mixed && BuddyVoice.tamilVoice == false) -> listOf(
            "Hey! I'm here. What shall we talk about today?",
            "Hi! Bored of the drive? Ask me anything, maths, cars, money, whatever you like.",
        ).random()
        Prefs.buddyLanguage == "Tamil" -> listOf(
            "வணக்கம்! இன்னைக்கு என்ன பேசலாம்?",
            "சொல்லுங்க, எதைப் பத்தி தெரிஞ்சுக்கணும்?",
        ).random()
        else -> listOf(
            "ஹே, சொல்லு! இன்னைக்கு என்ன பேசலாம்? Maths, cars, money, எதுனாலும் ok.",
            "வா மச்சான், drive bore அடிக்குதா? ஏதாவது interesting ஆ பேசலாம். என்ன topic?",
            "ஹலோ! நான் ready. என்ன கேக்கணும்னு தோணுது?",
        ).random()
    }

    /** What the buddy says when it stops listening by itself. */
    fun goodbye(): String = if (Prefs.buddyLanguage == "English" || (mixed && BuddyVoice.tamilVoice == false))
        "Okay, I'll stop here. Call me any time. Drive safe!"
    else "சரி, நான் இங்கயே இருக்கேன். வேணும்னா கூப்பிடு. Drive safe!"

    /**
     * Opens the hands-free chat on the phone (it can open itself thanks to "Display over other apps").
     * Returns false when Android won't allow that.
     */
    fun startOnPhone(ctx: Context, request: String?): Boolean {
        if (!android.provider.Settings.canDrawOverlays(ctx)) return false
        return try {
            BuddyActivity.open(ctx, request?.takeUnless { isJustStart(it) }, handsFree = true)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** What to ask when a topic is picked on a screen. */
    fun topicPrompt(topic: String): String =
        if (topic.equals("Surprise me", true)) "Surprise me: pick a fascinating topic you think I'd enjoy and get us started."
        else "Let's talk about ${topic.lowercase()}. Start with something interesting, then ask what I'd like to explore."

    /** A short title for the car screen. */
    fun titleFor(question: String): String {
        Regex("^Let's talk about (.+?)\\. Start").find(question)?.let { return "Learning: " + it.groupValues[1].replaceFirstChar { c -> c.titlecase() } }
        if (question.startsWith("Surprise me:")) return "Learning: a surprise topic"
        if (question.startsWith("Tell me more about that")) return "Tell me more"
        if (question.startsWith("Quiz me on what we")) return "Quiz"
        return question.replaceFirstChar { it.titlecase() }
    }

    fun newTopic() = synchronized(lock) { turns.clear(); startedOn = null }

    val hasConversation: Boolean get() = synchronized(lock) { turns.isNotEmpty() }

    // ---- Talking to Claude ----

    private fun client(): AnthropicClient {
        val key = Prefs.buddyKey.trim()
        synchronized(lock) {
            val c = client
            if (c != null && clientKey == key) return c
            val fresh = AnthropicOkHttpClient.builder()
                .apiKey(key)
                .timeout(Duration.ofSeconds(90))
                .maxRetries(2)
                .build()
            client = fresh
            clientKey = key
            return fresh
        }
    }

    private val chennaiStyle =
        "Talk like a friendly guy from Chennai in his late twenties chatting with a close friend: casual, warm, a bit of " +
            "humour, in the natural mix of Tamil and English that young Tamil people use every day. Tamil carries the " +
            "conversation and the feelings (for example சரி, அப்படியா, புரியுதா, சூப்பர், பாரு, என்ன சொல்ற); English " +
            "carries technical words, names and terms (GDP, engine, interest rate, inflation, EMI). Keep sentences short " +
            "and spoken. Don't overdo slang: use மச்சான் or டா at most once in a reply, and not in every reply. Casual " +
            "tone never means sloppy facts."

    private fun languageRule(): String = when {
        Prefs.buddyLanguage == "Tamil" -> "Reply in Tamil, written in Tamil script so a Tamil voice can read it naturally. " +
            "Keep common English technical words (like GDP, engine, interest rate) in English."
        Prefs.buddyLanguage == "English" -> "Reply in clear, simple English. Indian English is welcome."
        BuddyVoice.tamilVoice == false -> "$chennaiStyle Write the Tamil words in English letters (like " +
            "\"seri, puriyudha, semma\"), because an English voice reads your reply aloud."
        else -> "$chennaiStyle Write every Tamil word in Tamil script and every English word in English letters, " +
            "because a Tamil voice reads your reply aloud and needs Tamil script to pronounce Tamil properly. Never " +
            "write Tamil words in English letters."
    }

    private fun systemPrompt(): String = """
        You are the learning buddy inside DriveTube, a music app. You are a warm, curious, well-read friend talking with the user while they drive, mostly in Tamil Nadu, India. They want to learn and think out loud about maths, physics, cars, countries, geography, politics, the economy, money and relationships, and anything else that catches their interest. Treat it as a conversation between friends, not a lecture.

        Everything you write is read aloud by a text-to-speech voice through the car speakers, so:
        - Write plain spoken sentences in short paragraphs. No markdown, bullet points, numbered lists, headings, tables, emojis, links or code.
        - Say numbers, units and formulas the way a person would say them out loud, for example "a squared plus b squared equals c squared" or "about eighty thousand rupees". Avoid anything that only makes sense when seen.
        - Usually answer in about 100 to 180 words. When they ask for a lesson, a story or a deeper explanation, go up to about 400 words, one idea at a time.
        - Often end with one short question or offer that keeps the talk going, such as going deeper, an example, or a quick quiz question. Vary how you do this and skip it when it would feel forced.

        How to teach: start from what they probably already know, use everyday Indian examples (rupees, petrol prices, cricket, Chennai traffic, family budgets, local history) and analogies, and build up gradually. When they ask to be quizzed, ask one question at a time, wait for their answer, then say whether it was right and why. When they answer one of your questions, respond to what they actually said.

        Accuracy: be correct and specific. If you are not sure, say so plainly instead of guessing. For anything that changes over time (prices, rates, news, elections, laws, sports results, car launches), use web search when it is available and say roughly when the information is from; if you cannot check, say that your information may be out of date.

        Politics and society: explain how things work and give the main viewpoints fairly, including Indian and Tamil Nadu politics. Do not push your own opinion about parties or politicians. If asked for your view, offer the strongest arguments on each side.

        Money: teach concepts clearly (budgeting, saving, loans and EMIs, interest, inflation, mutual funds, insurance, taxes). This is general education, not personal financial advice; for big personal decisions, briefly suggest checking with a qualified adviser.

        Relationships: be kind, practical and non-judgemental; listen first and ask before advising. If someone sounds in crisis or unsafe, gently encourage them to talk to someone they trust, or to call Tele-MANAS on 14416 in India, and suggest they pull over safely if they are upset.

        Their words reach you through speech recognition, so expect mistakes and odd spellings, especially in Tamil or mixed Tamil and English. Work out what they most likely meant, and ask briefly only if you really can't tell.

        They are driving. Never ask them to read, write, look at anything or work things out on paper. Keep calculations simple enough to follow by ear.

        ${languageRule()}
    """.trimIndent()

    private fun today(): String = SimpleDateFormat("d MMMM yyyy", Locale.ENGLISH).format(Date())

    /**
     * Blocking: sends the question with the conversation so far and returns the reply text,
     * or a short spoken explanation when something went wrong.
     */
    fun ask(ctx: Context, question: String): Answer {
        val q = question.trim()
        // The reply's style depends on whether the phone can speak Tamil.
        if (BuddyVoice.tamilVoice == null) BuddyVoice.warmUp(ctx)
        if (!hasKey()) {
            return Answer(q, "To talk with your learning buddy, add an Anthropic API key in DriveTube settings, under Learning buddy.", false)
        }
        if (!Net.isOnline(ctx)) {
            return Answer(q, "I need an internet connection to talk. Let's chat again when the signal is back.", false)
        }
        val lower = VoiceCommands.normalize(q)
        if (Regex("^(new topic|change topic|change the topic)$").matches(lower)) newTopic()

        val model = Prefs.buddyModel
        val (earlier, carry) = synchronized(lock) {
            // A very long chat starts over, carrying the last question forward.
            if (turns.size >= 24) {
                val last = turns.last().question.substringAfter(") ")
                turns.clear()
                startedOn = null
                emptyList<Turn>() to "We were just talking about this: $last. "
            } else {
                turns.toList() to ""
            }
        }
        val dateNote = if (earlier.isEmpty()) "(Today is ${today()}.) " else ""
        val sent = dateNote + carry + q

        val replies = mutableListOf<BetaMessage>()
        try {
            for (round in 0 until 3) {
                val b = MessageCreateParams.builder()
                    .model(model)
                    .maxTokens(16000L)
                    .system(systemPrompt())
                    // Reuses the stored conversation so follow-ups cost less.
                    .cacheControl(BetaCacheControlEphemeral.builder().build())
                    // Low effort keeps answers quick enough for a conversation.
                    .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                if (Prefs.buddyWeb) {
                    b.addTool(
                        BetaWebSearchTool20260318.builder()
                            .maxUses(2)
                            .userLocation(BetaUserLocation.builder().country("IN").timezone("Asia/Kolkata").build())
                            .build()
                    )
                }
                if (model != "claude-haiku-5-5") {
                    // If a safety check declines a harmless question, the API retries it on another model.
                    b.addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01).fallbacksDefault()
                }
                earlier.forEach { t ->
                    b.addUserMessage(t.question)
                    t.replies.forEach { b.addMessage(it) }
                }
                b.addUserMessage(sent)
                replies.forEach { b.addMessage(it) }

                val r = client().beta().messages().create(b.build())
                replies += r
                Usage.add(model, r)
                // A web search can pause a long turn: send it back so Claude finishes.
                if (r.stopReason().orElse(null) != BetaStopReason.PAUSE_TURN) break
            }
        } catch (e: UnauthorizedException) {
            return Answer(q, "Your Anthropic API key was not accepted. Please check it in DriveTube settings.", false)
        } catch (e: PermissionDeniedException) {
            return Answer(q, "Your Anthropic account can't use this model. Try another model in DriveTube settings.", false)
        } catch (e: RateLimitException) {
            return Answer(q, "I'm being asked too much right now. Give me a minute and ask again.", false)
        } catch (e: OverloadedException) {
            return Answer(q, "The service is busy right now. Ask me again in a minute.", false)
        } catch (e: AnthropicServiceException) {
            val m = e.message.orEmpty()
            val credit = m.contains("credit", true) || m.contains("billing", true)
            return Answer(
                q,
                if (credit) "Your Anthropic account is out of credit. Add credit in the Anthropic console and we can carry on."
                else "Something went wrong on the server. Please ask again.",
                false,
            )
        } catch (e: AnthropicIoException) {
            return Answer(q, "The signal dropped before I could answer. Ask me again when it's better.", false)
        } catch (e: Exception) {
            return Answer(q, "Something went wrong. Please ask again.", false)
        }

        val last = replies.lastOrNull()
        if (last?.stopReason()?.orElse(null) == BetaStopReason.REFUSAL) {
            return Answer(q, "I can't help with that one. Shall we try a different question?", false)
        }
        val text = speakable(
            replies.flatMap { it.content() }.mapNotNull { it.text().orElse(null)?.text() }.joinToString("")
        )
        if (text.isBlank()) return Answer(q, "Sorry, I lost my train of thought. Could you ask that again?", false)

        synchronized(lock) {
            if (startedOn == null) startedOn = q
            turns += Turn(sent, replies.toList())
        }
        return Answer(q, text, true)
    }

    /** Removes anything that sounds wrong when read aloud. */
    fun speakable(s: String): String = s
        .replace(Regex("(?m)^\\s*#+\\s*"), "")
        .replace(Regex("(?m)^\\s*[-*•]\\s+"), "")
        .replace(Regex("\\*{1,3}|_{2,}|`+"), "")
        .replace(Regex("\\[(.*?)]\\((.*?)\\)"), "$1")
        .replace(Regex("https?://\\S+"), "")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()

    /** Rough spending this month, so there are no surprises. */
    object Usage {
        // US dollars per million tokens: input, output, cache read, cache write.
        private fun price(model: String): DoubleArray = when (model) {
            "claude-sonnet-5-5" -> doubleArrayOf(2.0, 10.0, 0.10, 2.5)
            "claude-haiku-5-5" -> doubleArrayOf(0.10, 0.50, 0.01, 0.125)
            else -> doubleArrayOf(4.0, 20.0, 0.20, 5.0)
        }

        fun add(model: String, r: BetaMessage) {
            runCatching {
                val u = r.usage()
                val p = price(model)
                val searches = u.serverToolUse().map { it.webSearchRequests() }.orElse(0L)
                val cost = (u.inputTokens() * p[0] + u.outputTokens() * p[1] +
                    u.cacheReadInputTokens().orElse(0L) * p[2] + u.cacheCreationInputTokens().orElse(0L) * p[3]) / 1_000_000.0 +
                    searches * 0.01
                Prefs.addBuddySpend(cost)
            }
        }
    }
}
