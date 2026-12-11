package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine

// Pure Kotlin (no android.*): unit-tested on the JVM, and tools/lyrics-ai runs this same code
// against the real model to score it (docs: tools/lyrics-ai/README.md).

/**
 * AI lyrics: NVIDIA's Nemotron 3 Ultra reads a song once and gives back, for every line,
 *  * its **feeling by meaning** (the eyes' reaction, v1.5 §13), where the word lists only see words
 *    ("neend na aaye" is longing, not sleepy; a sad line without "dard" is still sad), and
 *  * for lines not in Latin letters, the **romanization fans type** (Hinglish, Roman Urdu, romanized
 *    Punjabi, Korean, Japanese...), where the rules and word lists guess, and
 *  * how **intense** that part of the song is, 0 calm … 3 peak (v1.7 §15: [SongEnergy] turns it into
 *    the song's energy map, so the eyes and the lyric transitions follow the song).
 *
 * Talks the OpenAI-style chat API of OpenRouter ("sk-or-..." keys) or NVIDIA's own API ("nvapi-...").
 * Only what's needed is asked: a chorus once ([plan]), short answers ("12|sad|1|tere bina"), the
 * model's thinking switched off, one request for most songs ([chunks]). Whatever the answer gets
 * wrong or leaves out is filled from the word-list version ([merge]), so it can only help.
 */
object LyricsAi {
    /** Bump when the prompt or the parsing changes, so saved answers are asked again. */
    const val PROMPT_VERSION = 2

    const val MODEL = "nvidia/nemotron-3-ultra-550b-a55b"

    enum class Provider(val url: String, val keyPrefix: String, val label: String) {
        OPENROUTER("https://openrouter.ai/api/v1/chat/completions", "sk-or-", "OpenRouter"),
        NVIDIA("https://integrate.api.nvidia.com/v1/chat/completions", "nvapi-", "NVIDIA"),
    }

    /** The provider a key belongs to, by its prefix; null if it's neither. */
    fun providerFor(key: String): Provider? = Provider.entries.firstOrNull { key.trim().startsWith(it.keyPrefix) }

    /** Plausible key: a known prefix and nothing that can't go in a header. */
    fun looksLikeKey(key: String): Boolean {
        val k = key.trim()
        return providerFor(k) != null && k.length in 20..200 && k.all { it in '!'..'~' }
    }

    /** "sk-or-v1-d384…23d0": enough to recognise a key, too little to use it. */
    fun maskKey(key: String): String {
        val k = key.trim()
        return if (k.length <= 16) "…" else k.take(10) + "…" + k.takeLast(4)
    }

    /** OpenRouter has a free copy of the model (a daily limit); NVIDIA's API is free for development. */
    fun model(provider: Provider, free: Boolean): String = if (provider == Provider.OPENROUTER && free) "$MODEL:free" else MODEL

    // ---- what to ask ---------------------------------------------------------------------------

    /**
     * The song boiled down: its distinct non-empty lines in order of first appearance (a chorus is
     * asked once), whether each needs romanizing, and which distinct line each song line is.
     */
    class Plan(val lines: List<String>, val needsRoman: BooleanArray, val indexOf: IntArray) {
        val size: Int get() = lines.size
        val romanCount: Int get() = needsRoman.count { it }
    }

    fun plan(original: List<LyricLine>): Plan {
        val distinct = LinkedHashMap<String, Int>()
        val indexOf = IntArray(original.size) { i ->
            val text = original[i].text.trim().replace(SPACES, " ")
            if (text.isEmpty() || Scripts.dominant(text) == Script.NONE) -1 else distinct.getOrPut(text) { distinct.size }
        }
        val lines = distinct.keys.toList()
        val needsRoman = BooleanArray(lines.size) { Scripts.dominant(lines[it]) != Script.LATIN }
        return Plan(lines, needsRoman, indexOf)
    }

    /** Distinct lines [first], [first] + 1 ... of one request. */
    data class Chunk(val first: Int, val count: Int) {
        val end: Int get() = first + count
    }

    /** One request for up to [MAX_LINES_PER_REQUEST] distinct lines (nearly every song), else even parts. */
    fun chunks(plan: Plan): List<Chunk> {
        val n = minOf(plan.size, MAX_LINES)
        if (n == 0) return emptyList()
        val parts = (n + MAX_LINES_PER_REQUEST - 1) / MAX_LINES_PER_REQUEST
        val per = (n + parts - 1) / parts
        return (0 until parts).map { p -> Chunk(p * per, minOf(per, n - p * per)) }.filter { it.count > 0 }
    }

    val SYSTEM_PROMPT: String = """
        You prepare song lyrics for a tiny music display. It can only draw Latin letters, and it shows a pair of animated eyes that react to the feeling of the line being sung.

        For every numbered input line, write one output line:
        number|feeling|energy|romanized

        feeling: what that line itself expresses, judged by its meaning in the song (not by single words). Exactly one of:
        love: romance, desire, devotion, longing for a lover, sweet talk to a lover
        sad: heartbreak, crying, loneliness, missing someone, pain, regret, goodbye
        happy: joy, smiling, laughter, gratitude, feeling good about life
        party: dancing, partying, celebrating, letting loose
        shine: stars, moon, light, sparkle, dreams, wonder, beauty that shines
        angry: rage, hate, revenge, fighting, threats
        dizzy: drunk, intoxicated, crazy, losing one's senses
        sleepy: sleep, lullaby, tiredness, rest
        none: no clear feeling (most lines: storytelling, filler, plain statements)
        Choose the strongest one; when a line is unclear, use none. Only about a third of lines should get a feeling. Negation and context matter: "can't sleep without you" is love or sad, not sleepy.

        energy: how intense the music is likely to be where this line is sung, judged from its place in the song (verse, pre-chorus, chorus, bridge, outro) and its words. Exactly one digit:
        0: calm (soft intro or verse, quiet bridge, fading outro)
        1: steady (a normal verse)
        2: building (rising towards a chorus or a drop, pre-chorus)
        3: peak (chorus, hook, drop, the loudest and fullest part)
        Repeated chorus or hook lines are usually 3, the lines right before them often 2.

        romanized: only for lines not written in Latin letters (Devanagari, Urdu, Gurmukhi or any other script). Write the line in Latin letters exactly the way fans type it in comments (Hinglish, Roman Urdu, romanized Punjabi, standard romanization for other languages): plain ASCII, no accents; everyday spellings like main, mein, hai, hain, nahi, kya, tera, mera, dil, pyaar, ishq, zindagi, aankhon, raat, yaad, khuda; drop the silent a (dil, not dila); keep English words in English. Do not translate and do not add or remove words. For lines already in Latin letters leave it empty.

        Output only these lines, one per input line, in the same order, nothing else.

        Example input:
        1. Raat bhar neend na aaye
        2. तेरी यादों में खोया हूँ
        3. Chalo sab milke naacho
        4. میں گھر سے نکلا
        Example output:
        1|sad|1|
        2|sad|2|teri yaadon mein khoya hoon
        3|party|3|
        4|none|0|main ghar se nikla
    """.trimIndent()

    fun userPrompt(plan: Plan, chunk: Chunk, title: String, artist: String): String = buildString {
        val song = listOf(title.trim(), artist.trim()).filter { it.isNotEmpty() }.joinToString(" by ")
        if (song.isNotEmpty()) append("Song: ").append(song).append("\n\n")
        for (i in chunk.first until chunk.end) {
            append(i - chunk.first + 1).append(". ").append(plan.lines[i].take(MAX_LINE_CHARS)).append('\n')
        }
    }

    /** Room for the answer: a short line per input line, more for romanized ones (never cut short). */
    fun maxTokens(plan: Plan, chunk: Chunk): Int {
        var tokens = 64
        for (i in chunk.first until chunk.end) {
            tokens += if (plan.needsRoman[i]) 14 + plan.lines[i].length else 10
        }
        return minOf(tokens * 3 / 2, 8000)
    }

    /** The chat request: thinking off by default (the job is quick, and answers come in seconds). */
    fun requestBody(
        provider: Provider,
        model: String,
        plan: Plan,
        chunk: Chunk,
        title: String,
        artist: String,
        thinking: Boolean = false,
    ): String = buildString {
        append("{\"model\":").append(json(model))
        append(",\"messages\":[{\"role\":\"system\",\"content\":").append(json(SYSTEM_PROMPT)).append('}')
        append(",{\"role\":\"user\",\"content\":").append(json(userPrompt(plan, chunk, title, artist))).append("}]")
        append(",\"temperature\":0.2,\"top_p\":0.9")
        append(",\"max_tokens\":").append(if (thinking) maxTokens(plan, chunk) + 4000 else maxTokens(plan, chunk))
        when (provider) {
            Provider.OPENROUTER -> append(",\"reasoning\":").append(if (thinking) "{\"effort\":\"low\",\"exclude\":true}" else "{\"enabled\":false}")
            Provider.NVIDIA -> append(",\"chat_template_kwargs\":{\"enable_thinking\":").append(thinking).append('}')
        }
        append('}')
    }

    fun headers(provider: Provider, key: String): Map<String, String> = buildMap {
        put("Authorization", "Bearer " + key.trim())
        put("Content-Type", "application/json")
        put("Accept", "application/json")
        if (provider == Provider.OPENROUTER) put("X-Title", "Music Link")
    }

    // ---- what comes back -----------------------------------------------------------------------

    /**
     * The answers so far: per distinct line, its feeling (-1 = no answer), energy ([SongEnergy] 0–3,
     * -1 = none) and romanization (null = none).
     */
    class Answer(size: Int) {
        val moods = IntArray(size) { -1 }
        val energies = IntArray(size) { -1 }
        val romans = arrayOfNulls<String>(size)

        /** Distinct lines that got a feeling. */
        val answered: Int get() = moods.count { it >= 0 }
    }

    /** One chat reply: the text, or what went wrong. */
    class Reply(
        val content: String?,
        val error: String?,
        val finishReason: String?,
        val promptTokens: Int,
        val completionTokens: Int,
        val servedBy: String?,
    )

    /** Reads the API's JSON (an answer or an error); null if it isn't the expected shape. */
    fun reply(responseJson: String): Reply? {
        val root = try {
            MiniJson.parse(responseJson) as? Map<*, *>
        } catch (e: IllegalArgumentException) {
            null
        } ?: return null
        val usage = root["usage"] as? Map<*, *>
        val error = (root["error"] as? Map<*, *>)?.let { (it["message"] as? String) ?: "error ${it["code"]}" }
        val choice = (root["choices"] as? List<*>)?.firstOrNull() as? Map<*, *>
        val message = choice?.get("message") as? Map<*, *>
        if (error == null && message == null) return null
        return Reply(
            content = message?.get("content") as? String,
            error = error,
            finishReason = choice?.get("finish_reason") as? String,
            promptTokens = (usage?.get("prompt_tokens") as? Number)?.toInt() ?: 0,
            completionTokens = (usage?.get("completion_tokens") as? Number)?.toInt() ?: 0,
            servedBy = root["provider"] as? String,
        )
    }

    /**
     * Takes what it can from the model's text for [chunk] into [into]: "n|feeling|energy|romanized"
     * lines (the energy may be missing: "n|feeling|romanized" still counts),
     * forgiving about thinking tags, code fences, bullets and spacing; a line number outside the
     * chunk, an unknown feeling or an implausible romanization is ignored. Returns the lines taken.
     */
    fun parse(content: String, plan: Plan, chunk: Chunk, into: Answer): Int {
        var taken = 0
        val text = THINK.replace(content, "")
        for (raw in text.lineSequence()) {
            val m = LINE.matchEntire(raw.trim()) ?: continue
            val n = m.groupValues[1].toInt()
            if (n < 1 || n > chunk.count) continue
            val i = chunk.first + n - 1
            val mood = moodOf(m.groupValues[2]) ?: continue
            if (into.moods[i] >= 0) continue // (a repeated number: the first one counts)
            into.moods[i] = mood
            val rest = m.groupValues[3]
            val bar = rest.indexOf('|')
            val roman: String
            if (bar >= 0) {
                into.energies[i] = energyOf(rest.substring(0, bar)) ?: -1
                roman = rest.substring(bar + 1)
            } else {
                // one field: the energy (romanization left out) or the romanization (energy left out)
                val energy = energyOf(rest)
                if (energy != null) into.energies[i] = energy
                roman = if (energy != null) "" else rest
            }
            if (plan.needsRoman[i]) into.romans[i] = acceptRoman(plan.lines[i], roman)
            taken++
        }
        return taken
    }

    /** The feeling's wire value (LyricMoods), accepting a few synonyms; null if unknown. */
    fun moodOf(word: String): Int? = when (word.trim().lowercase()) {
        "", "none", "neutral", "no", "-" -> LyricMoods.NONE
        "love", "romance", "romantic", "longing" -> LyricMoods.LOVE
        "sad", "sadness", "heartbreak", "melancholy" -> LyricMoods.SAD
        "happy", "joy", "joyful" -> LyricMoods.HAPPY
        "party", "dance", "dancing" -> LyricMoods.PARTY
        "shine", "sparkle", "stars", "dreamy" -> LyricMoods.SHINE
        "angry", "anger", "rage" -> LyricMoods.ANGRY
        "dizzy", "drunk", "crazy" -> LyricMoods.DIZZY
        "sleepy", "sleep", "tired" -> LyricMoods.SLEEPY
        else -> null
    }

    /** The energy's value ([SongEnergy] 0 calm … 3 peak), accepting the names too; null if it isn't one. */
    fun energyOf(word: String): Int? = when (word.trim().trim('*').trim().lowercase()) {
        "0", "calm", "soft", "quiet", "low" -> SongEnergy.CALM
        "1", "steady", "verse", "medium", "mid" -> SongEnergy.STEADY
        "2", "building", "build", "rising", "pre-chorus" -> SongEnergy.BUILDING
        "3", "peak", "chorus", "high", "drop" -> SongEnergy.PEAK
        else -> null
    }

    /** The romanization if it's plausible for [original]: Latin letters, a sane length; else null. */
    fun acceptRoman(original: String, roman: String): String? {
        val r = roman.trim().trim('"', '“', '”', '`', '\'').trim().replace(SPACES, " ")
        if (r.isEmpty() || Scripts.dominant(r) != Script.LATIN) return null
        val have = letters(original)
        val got = letters(r)
        if (got == 0 || got < have * 2 / 5 || got > have * 4 + 12) return null
        return r
    }

    private fun letters(text: String): Int {
        var n = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (Character.isLetter(cp)) n++
            i += Character.charCount(cp)
        }
        return n
    }

    /**
     * The song with the answers: each line's feeling from the model where it gave one (else the
     * word lists'), romanized lines from the model where it wrote a plausible one (else today's
     * romanization), then [DeviceGlyphs.fit]. [prepared] is [Romanizer.prepare] of [original] (or
     * [LyricsBody.NONE] if nothing drawable came of it: the model may rescue those, e.g. Punjabi).
     */
    fun merge(original: LyricsBody, prepared: LyricsBody, plan: Plan, answer: Answer): LyricsBody {
        val aligned = prepared.found && prepared.lines.size == original.lines.size
        var romanized = aligned && prepared.converted
        val lines = original.lines.mapIndexed { i, line ->
            val base = if (aligned) prepared.lines[i] else line.copy(mood = LyricMoods.of(line.text))
            val u = plan.indexOf.getOrElse(i) { -1 }
            if (u < 0) {
                base
            } else {
                val roman = answer.romans[u]
                if (roman != null) romanized = true
                base.copy(
                    text = roman ?: base.text,
                    mood = answer.moods[u].takeIf { it >= 0 } ?: base.mood,
                    energy = answer.energies[u].takeIf { it >= 0 } ?: base.energy,
                )
            }
        }
        return DeviceGlyphs.fit(original.copy(lines = lines, converted = romanized))
    }

    /** Enough of the song answered to keep (and save) the result. */
    fun goodEnough(plan: Plan, answer: Answer): Boolean {
        val asked = minOf(plan.size, MAX_LINES)
        return asked == 0 || answer.answered * 10 >= asked * 8
    }

    // ---- JSON text ------------------------------------------------------------------------------

    fun json(s: String): String = buildString(s.length + 2) {
        append('"')
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }

    /** Distinct lines per request: one request for nearly every song (free plans count requests). */
    const val MAX_LINES_PER_REQUEST = 90

    /** Distinct lines asked at most (the rest keep the word-list version). */
    const val MAX_LINES = 180
    private const val MAX_LINE_CHARS = 200

    private val SPACES = Regex("""\s+""")
    private val THINK = Regex("""<think>[\s\S]*?(</think>|$)""")

    /** "12|sad|1|tere bina", "12|sad|tere bina", "12. | Sad | 2 |", "**12|love|3|...**", "- 12|none" */
    private val LINE = Regex("""^[-*•>\s]*\**\s*(\d{1,3})\s*[.):]?\s*\|\s*\**([A-Za-z\-]*)\**\s*(?:\|(.*?))?\**$""")
}
