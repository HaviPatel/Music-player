package com.havi.musiclink.core.pictures

import com.havi.musiclink.core.lyrics.LyricMoods
import com.havi.musiclink.core.lyrics.LyricsAi
import com.havi.musiclink.core.lyrics.LyricsAiClient
import com.havi.musiclink.core.pictures.PixelScenes.Look
import com.havi.musiclink.core.pictures.PixelScenes.Scene
import com.havi.musiclink.core.pictures.PixelScenes.Sky
import com.havi.musiclink.core.pictures.PixelScenes.Weather
import com.havi.musiclink.core.protocol.LyricLine
import java.io.IOException

// Pure Kotlin (no android.* imports): v1.9 song art (docs/PICTURE-MODE.md), unit-tested on the JVM.

/**
 * Song art for the display's picture mode: the phone's text AI reads the song (its lyric lines
 * with their times) and writes a short recipe for each part of it (scene, sky, weather, mood);
 * [PixelScenes] draws each recipe as a small looping pixel-art scene. The scenes come from the
 * song's themes, never its words. Without the AI (no key, offline, no answer) the lyric feelings
 * ([LyricMoods]) pick the scenes instead, so it always shows something.
 *
 * The recipe-to-picture step is [SongArt.Renderer], so an image AI can replace [PixelScenes] later
 * without touching the rest.
 */
object SongArt {
    /** Bump when the prompt or the parsing changes, so saved plans are asked again. */
    const val PROMPT_VERSION = 2

    /** One part of the song: from [startMs] (song time) it shows [look]. [mood]: one word, for the app. */
    data class Part(val startMs: Long, val look: Look, val mood: String)

    data class Plan(val parts: List<Part>, val fromAi: Boolean) {
        init {
            require(parts.isNotEmpty()) { "a plan has at least one part" }
        }

        /** The part showing at [positionMs]. */
        fun partAt(positionMs: Long): Int {
            var k = 0
            for (i in parts.indices) if (parts[i].startMs <= positionMs) k = i
            return k
        }
    }

    /** Turns one recipe into a show file. Pixel art now; an image AI can stand in later. */
    fun interface Renderer {
        fun render(look: Look, screenW: Int, screenH: Int): ByteArray
    }

    // ---- what to ask -----------------------------------------------------------------------------

    const val MIN_PARTS = 2
    const val MAX_PARTS = 8

    /** Lines longer than this are cut in the prompt (the themes are clear by then). */
    private const val MAX_LINE_CHARS = 90
    private const val MAX_LINES = 120

    val SYSTEM_PROMPT = """
        You design small pixel-art pictures that play on a music display while a song plays. You read the song's lyric lines only to understand its story, themes and feelings. Never quote, translate or paraphrase any of the song's words in your answer: answer only in the format below.

        Split the song into its parts (intro, verses, chorus, bridge, outro), between ${MIN_PARTS} and ${MAX_PARTS} parts. For each part, build one picture of what that part is about from 1 to 4 things in a setting. Make the pictures this song's own: pick the people, places and objects of its story (who is in it, where they are, what they hold, wait for or miss). Use space, stars or planets only when the song is really about them. Let the picture change from part to part; a chorus that comes back may use its picture again.

        things, from this list: ${PixelThings.NAMES.joinToString(", ")}
        place a thing with @ (optional): ${PixelThings.Slot.entries.joinToString(", ") { it.wire }}
        add +big to make one thing larger
        ground: ${PixelThings.Ground.entries.joinToString(", ") { it.wire }}
        sky: ${Sky.entries.joinToString(", ") { it.wire }}
        weather: ${Weather.entries.joinToString(", ") { it.wire }}
        accent, the picture's main colour: ${PixelThings.Accent.entries.joinToString(", ") { it.wire }}
        mood: one plain English word for the feeling (longing, lonely, devoted, trapped, hopeful, free, heartbroken, joyful, restless, calm...)

        Answer with one line per part, in song order, nothing else:
        line|sky|ground|weather|accent|mood|things
        where line is the number of the lyric line where that part starts (the first part starts at line 1) and things are separated by commas.

        The format looks like this (don't copy these pictures, make the song's own):
        1|dusk|rooftop|none|gold|longing|person@center, birds@sky_left, cloud@sky_right
        9|night|street|rain|blue|lonely|street_lamp@left, person@center, umbrella@right
        17|dark|floor|sparkles|red|devoted|couple@center, heart@air+big, candle@left
        31|dawn|hills|petals|pink|hopeful|kite@sky_left, tree@right, person@left
    """.trimIndent()

    /** Without lyric lines: a few pictures from the title alone, shown in turn. */
    val NO_LYRICS_NOTE = "This song has no lyrics we could find. Give 2 or 3 pictures that fit its title, numbered 1, 2, 3 instead of line numbers."

    fun userPrompt(title: String, artist: String, lines: List<LyricLine>): String = buildString {
        val song = listOf(title.trim(), artist.trim()).filter { it.isNotEmpty() }.joinToString(" by ")
        if (song.isNotEmpty()) append("Song: ").append(song).append("\n\n")
        val usable = lines.filter { it.text.isNotBlank() }.take(MAX_LINES)
        if (usable.isEmpty()) {
            append(NO_LYRICS_NOTE).append('\n')
            return@buildString
        }
        for ((i, line) in usable.withIndex()) {
            append(i + 1).append(". ")
            if (line.startMs != LyricLine.UNSYNCED) append('[').append(clock(line.startMs)).append("] ")
            append(line.text.trim().take(MAX_LINE_CHARS)).append('\n')
        }
    }

    fun requestBody(provider: LyricsAi.Provider, model: String, title: String, artist: String, lines: List<LyricLine>): String = buildString {
        append("{\"model\":").append(LyricsAi.json(model))
        append(",\"messages\":[{\"role\":\"system\",\"content\":").append(LyricsAi.json(SYSTEM_PROMPT)).append('}')
        append(",{\"role\":\"user\",\"content\":").append(LyricsAi.json(userPrompt(title, artist, lines))).append("}]")
        append(",\"temperature\":0.7,\"top_p\":0.95,\"max_tokens\":900")
        when (provider) {
            LyricsAi.Provider.OPENROUTER -> append(",\"reasoning\":{\"enabled\":false}")
            LyricsAi.Provider.NVIDIA -> append(",\"chat_template_kwargs\":{\"enable_thinking\":false}")
        }
        append('}')
    }

    // ---- what comes back -------------------------------------------------------------------------

    private val THINK = Regex("(?s)<think>.*?</think>")
    private val NUMBER = Regex("""\d{1,3}""")
    private val MARKUP = Regex("""\*\*|__|`|~~""")
    private val LEAD = Regex("""^[\s>*•·-]+""")

    /** One recipe line, read field by field (any order the model mixes up still mostly works). */
    private class Recipe {
        var sky: Sky? = null
        var ground: PixelThings.Ground? = null
        var weather: Weather? = null
        var accent: PixelThings.Accent? = null
        var scene: Scene? = null
        var mood: String = ""
        var things: List<PixelThings.Thing> = emptyList()
    }

    /**
     * The model's text as a plan: one part per recipe line, at the time of the lyric line it names.
     * Forgiving: markdown, numbered lists, extra spaces, words outside the lists (they're matched
     * to the nearest known one or left out) and the older scene format all still read.
     * [lines]: the lyric lines it was given (empty: parts share [durationMs] evenly). Null if
     * nothing in it is usable.
     */
    fun parse(content: String, lines: List<LyricLine>, durationMs: Long): Plan? {
        val usable = lines.filter { it.text.isNotBlank() }.take(MAX_LINES)
        val synced = usable.isNotEmpty() && usable.all { it.startMs != LyricLine.UNSYNCED }
        val found = ArrayList<Pair<Int, Part>>()
        for (raw in THINK.replace(content, "").lineSequence()) {
            val clean = LEAD.replace(MARKUP.replace(raw, ""), "").trim().lowercase()
            if ('|' !in clean) continue
            val fields = clean.split('|').map { it.trim() }.filter { it.isNotEmpty() }
            if (fields.size < 2) continue
            val n = NUMBER.findAll(fields[0]).lastOrNull()?.value?.toIntOrNull() ?: continue
            val r = read(fields.drop(1))
            if (r.things.isEmpty() && r.scene == null && r.sky == null && r.mood.isEmpty()) continue
            if (found.any { it.first == n }) continue
            found += n to Part(0, lookOf(r, n), r.mood.ifEmpty { "calm" })
        }
        if (found.isEmpty()) return null
        found.sortBy { it.first }
        val parts = when {
            synced -> found.mapNotNull { (n, part) ->
                val line = usable.getOrNull(n - 1) ?: return@mapNotNull null
                part.copy(startMs = line.startMs)
            }
            else -> found.take(MAX_PARTS).mapIndexed { i, (_, part) ->
                part.copy(startMs = if (durationMs > 0) durationMs * i / found.size.coerceAtMost(MAX_PARTS) else i * 60_000L)
            }
        }.distinctBy { it.startMs }.take(MAX_PARTS)
        if (parts.isEmpty()) return null
        // the first part covers the start of the song (the intro before line 1)
        return Plan(listOf(parts[0].copy(startMs = 0)) + parts.drop(1), fromAi = true)
    }

    private fun read(fields: List<String>): Recipe {
        val r = Recipe()
        if (fields.size == 6 && fields.none { Scene.of(it) != null }) {
            // the asked-for order: sky|ground|weather|accent|mood|things
            r.sky = Sky.of(fields[0])
            r.ground = PixelThings.Ground.of(fields[1])
            r.weather = weatherOf(fields[2])
            r.accent = PixelThings.Accent.of(fields[3])
            r.mood = moodOf(fields[4])
            r.things = thingsOf(fields[5])
            return r
        }
        for ((i, f) in fields.withIndex()) {
            val last = i == fields.lastIndex
            when {
                (last || '@' in f || ',' in f) && r.things.isEmpty() && thingsOf(f).size >= (if (last) 1 else 2) -> r.things = thingsOf(f)
                r.sky == null && Sky.of(f) != null -> r.sky = Sky.of(f)
                r.scene == null && Scene.of(f) != null -> r.scene = Scene.of(f)
                r.ground == null && PixelThings.Ground.of(f) != null && f != "none" -> r.ground = PixelThings.Ground.of(f)
                r.weather == null && weatherOf(f) != null -> r.weather = weatherOf(f)
                r.accent == null && PixelThings.Accent.of(f) != null -> r.accent = PixelThings.Accent.of(f)
                r.things.isEmpty() && thingsOf(f).isNotEmpty() -> r.things = thingsOf(f)
                r.mood.isEmpty() -> r.mood = moodOf(f)
            }
        }
        return r
    }

    private fun moodOf(f: String) = f.filter { it.isLetter() || it == ' ' || it == '-' }.trim().take(16)

    /** A weather word, folded onto the ones we draw ("shooting stars" -> stars, "drizzle" -> rain). */
    fun weatherOf(word: String): Weather? {
        val w = word.trim().lowercase()
        Weather.of(w)?.let { return it }
        return when {
            w.isEmpty() || w in setOf("clear", "no", "nothing", "calm", "-", "n/a") -> Weather.NONE
            "rain" in w || "drizzle" in w || "storm" in w || "shower" in w -> Weather.RAIN
            "snow" in w || "frost" in w -> Weather.SNOW
            "petal" in w || "blossom" in w || "flower" in w || "leaves" in w || "leaf" in w -> Weather.PETALS
            "firefl" in w || "glow" in w || "lantern" in w -> Weather.FIREFLIES
            "star" in w || "meteor" in w -> Weather.STARS
            "sparkl" in w || "glitter" in w || "shimmer" in w || "confetti" in w || "light" in w -> Weather.SPARKLES
            else -> null
        }
    }

    private val SPLIT_THINGS = Regex("""\s*(?:[,;/]|\band\b|\bwith\b)\s*""")
    private val ARTICLE = Regex("""^(?:a|an|the|two|one|\d+)\s+""")

    /** "couple@center, heart@air+big, big moon (sky)" as things; unknown names are left out. */
    fun thingsOf(field: String): List<PixelThings.Thing> {
        val out = ArrayList<PixelThings.Thing>()
        for (tok0 in field.lowercase().split(SPLIT_THINGS)) {
            var tok = tok0.trim()
            if (tok.isEmpty()) continue
            var big = false
            if ("+big" in tok || "+large" in tok) {
                big = true
                tok = tok.replace("+big", "").replace("+large", "")
            }
            for (b in listOf("big ", "large ", "giant ", "huge ")) if (tok.startsWith(b)) {
                big = true
                tok = tok.removePrefix(b)
            }
            var slot: PixelThings.Slot? = null
            val at = tok.indexOf('@')
            if (at >= 0) {
                slot = PixelThings.Slot.of(tok.substring(at + 1).trim().trimEnd('+'))
                tok = tok.substring(0, at)
            }
            val paren = Regex("""\(([^)]*)\)""").find(tok)
            if (paren != null) {
                slot = slot ?: PixelThings.Slot.of(paren.groupValues[1])
                tok = tok.replace(paren.value, "")
            }
            for (sep in listOf(" in the ", " at the ", " on the ", " in ", " at ", " on ")) {
                val k = tok.indexOf(sep)
                if (k > 0) {
                    slot = slot ?: PixelThings.Slot.of(tok.substring(k + sep.length))
                    tok = tok.substring(0, k)
                }
            }
            tok = ARTICLE.replace(tok.trim(), "").trim()
            val words = tok.split(' ').filter { it.isNotEmpty() }
            val sp = PixelThings.sprite(tok) ?: words.lastOrNull()?.let { PixelThings.sprite(it) } ?: words.firstOrNull()?.let { PixelThings.sprite(it) } ?: continue
            out += PixelThings.Thing(sp.name, slot, big)
            if (out.size == PixelThings.MAX_THINGS) break
        }
        return out
    }

    private fun lookOf(r: Recipe, n: Int): Look {
        if (r.things.isEmpty() && r.scene != null && r.scene != Scene.COMPOSED) {
            val scene: Scene = r.scene ?: Scene.MOON_FIELD
            return Look(scene, r.sky ?: PixelScenes.defaultSky(scene), r.weather ?: Weather.NONE, seed = n)
        }
        val mood = moodNumber(r.mood)
        val things = r.things.ifEmpty { pick(POOLS.getValue(mood).things, n, 3).map { PixelThings.Thing(it) } }
        val sky = r.sky ?: POOLS.getValue(mood).sky
        return Look.composed(
            sky = sky,
            ground = r.ground ?: groundFor(things, POOLS.getValue(mood).ground),
            things = things,
            weather = r.weather ?: Weather.NONE,
            accent = r.accent ?: POOLS.getValue(mood).accent,
            seed = n,
        )
    }

    /** The mood word the model gave, as one of the lyric feelings (for the defaults). */
    private fun moodNumber(word: String): Int {
        val w = word.lowercase()
        return when {
            w.isEmpty() -> LyricMoods.NONE
            listOf("love", "devot", "romant", "tender", "passion", "adore", "affection").any { it in w } -> LyricMoods.LOVE
            listOf("sad", "lonel", "heartbr", "grief", "melanch", "longing", "miss", "hurt", "pain", "regret", "loss").any { it in w } -> LyricMoods.SAD
            listOf("happy", "joy", "hope", "free", "bright", "cheer", "glad", "playful").any { it in w } -> LyricMoods.HAPPY
            listOf("party", "energ", "wild", "hype", "excit", "confiden", "bold").any { it in w } -> LyricMoods.PARTY
            listOf("dream", "awe", "wonder", "proud", "triumph").any { it in w } -> LyricMoods.SHINE
            listOf("anger", "angry", "rage", "fury", "bitter", "restless", "defian").any { it in w } -> LyricMoods.ANGRY
            listOf("confus", "dizzy", "lost", "trapped", "anxious", "haunt", "strange").any { it in w } -> LyricMoods.DIZZY
            listOf("calm", "sleep", "peace", "quiet", "soft", "nostalg", "gentle").any { it in w } -> LyricMoods.SLEEPY
            else -> LyricMoods.NONE
        }
    }

    // ---- without the AI --------------------------------------------------------------------------

    /** The look each feeling falls back to: things to pick from, and its sky, ground and colour. */
    private class Pool(val things: List<String>, val sky: Sky, val ground: PixelThings.Ground, val accent: PixelThings.Accent, val weather: Weather, val subject: String?)

    private val POOLS: Map<Int, Pool> = mapOf(
        LyricMoods.LOVE to Pool(listOf("couple", "heart", "rose", "candle", "ring", "letter", "butterfly"), Sky.DUSK, PixelThings.Ground.GRASS, PixelThings.Accent.RED, Weather.PETALS, "couple"),
        LyricMoods.SAD to Pool(listOf("person", "bench", "street_lamp", "umbrella", "broken_heart", "window", "letter"), Sky.STORM, PixelThings.Ground.STREET, PixelThings.Accent.BLUE, Weather.RAIN, "person"),
        LyricMoods.HAPPY to Pool(listOf("sun", "kite", "flower", "tree", "birds", "butterfly", "balloon"), Sky.DAY, PixelThings.Ground.HILLS, PixelThings.Accent.GOLD, Weather.PETALS, "person"),
        LyricMoods.PARTY to Pool(listOf("music_notes", "microphone", "guitar", "diamond", "city", "car"), Sky.NIGHT, PixelThings.Ground.FLOOR, PixelThings.Accent.PURPLE, Weather.SPARKLES, null),
        LyricMoods.SHINE to Pool(listOf("lighthouse", "full_moon", "crown", "diamond", "balloon", "comet"), Sky.DEEP_NIGHT, PixelThings.Ground.WATER, PixelThings.Accent.GOLD, Weather.SPARKLES, "person"),
        LyricMoods.ANGRY to Pool(listOf("car", "fire", "city", "street_lamp", "broken_heart"), Sky.STORM, PixelThings.Ground.STREET, PixelThings.Accent.ORANGE, Weather.RAIN, null),
        LyricMoods.DIZZY to Pool(listOf("eye", "clock", "door", "cage", "diamond", "butterfly"), Sky.VIOLET, PixelThings.Ground.FLOOR, PixelThings.Accent.TEAL, Weather.SPARKLES, null),
        LyricMoods.SLEEPY to Pool(listOf("moon", "house", "cat", "candle", "tree", "window"), Sky.DEEP_NIGHT, PixelThings.Ground.GRASS, PixelThings.Accent.TEAL, Weather.FIREFLIES, null),
        LyricMoods.NONE to Pool(listOf("palm", "boat", "bicycle", "tree", "coffee", "book", "train", "mountain", "kite", "dog"), Sky.DUSK, PixelThings.Ground.HILLS, PixelThings.Accent.ORANGE, Weather.NONE, null),
    )

    /** What a lyric word suggests drawing: a thing, or a sky, weather or ground. */
    private class Hint(val thing: String? = null, val sky: Sky? = null, val weather: Weather? = null, val ground: PixelThings.Ground? = null)

    private fun hints(words: String, hint: Hint): List<Pair<String, Hint>> = words.split(' ').map { it to hint }

    /** English and romanized Hindi/Urdu words (songs Havi plays) and what they suggest. */
    private val WORDS: Map<String, Hint> = listOf(
        hints("moon chand chaand chanda mahtaab mahtab", Hint("moon")),
        hints("star stars taare tare taara tara sitare sitara sitaare", Hint("star")),
        hints("sun suraj sooraj dhoop sunshine", Hint("sun", sky = Sky.DAY)),
        hints("sky aasman asmaan aasmaan falak cloud clouds badal baadal", Hint("cloud")),
        hints("rain baarish barish sawan saawan barsaat barse tears aansu aansoo", Hint("umbrella", weather = Weather.RAIN)),
        hints("snow barf winter", Hint(weather = Weather.SNOW, ground = PixelThings.Ground.SNOW)),
        hints("heart hearts dil dilon jigar", Hint("heart")),
        hints("broken toota tuta toote tooti", Hint("broken_heart")),
        hints("fire aag flame flames burn burning jale jalta", Hint("fire")),
        hints("sea ocean samundar samandar sagar saagar waves lehrein lehren dariya river nadi", Hint("boat", ground = PixelThings.Ground.WATER)),
        hints("beach shore kinara kinare sand", Hint("palm", ground = PixelThings.Ground.SAND)),
        hints("road roads street streets raah raste raaste rasta safar journey drive driving highway", Hint("car", ground = PixelThings.Ground.STREET)),
        hints("home ghar house", Hint("house")),
        hints("city shehar sheher town", Hint("city")),
        hints("flower flowers phool gul bloom bahaar bahar garden bagh", Hint("flower")),
        hints("rose roses gulab", Hint("rose")),
        hints("bird birds parinda parinde panchhi chidiya wings pankh fly flying udd", Hint("birds")),
        hints("eyes aankhen ankhein aankhon nazar nazrein nigahen", Hint("eye")),
        hints("hand hands haath hath", Hint("hands")),
        hints("letter letters khat chitthi", Hint("letter")),
        hints("phone call calling", Hint("phone")),
        hints("time waqt wakt lamhe lamha clock", Hint("clock")),
        hints("door darwaza darwaaza", Hint("door")),
        hints("window khidki", Hint("window")),
        hints("dance dancing nach naach nachle", Hint("music_notes", ground = PixelThings.Ground.FLOOR)),
        hints("song songs sing singing geet gaana music melody dhun", Hint("music_notes")),
        hints("guitar", Hint("guitar")),
        hints("mic stage", Hint("microphone", ground = PixelThings.Ground.FLOOR)),
        hints("mountain mountains pahad pahaad parbat", Hint("mountain")),
        hints("tree trees ped jungle forest", Hint("tree")),
        hints("wind hawa breeze kite patang", Hint("kite")),
        hints("together saath sath", Hint("couple")),
        hints("alone akela akele tanha tanhai lonely", Hint("bench")),
        hints("ring angoothi wedding shaadi marry", Hint("ring")),
        hints("king queen raja rani crown throne", Hint("crown")),
        hints("candle diya deepak", Hint("candle")),
        hints("coffee chai tea", Hint("coffee")),
        hints("book kitaab kitab story kahani", Hint("book")),
        hints("boat kashti naav naiya", Hint("boat", ground = PixelThings.Ground.WATER)),
        hints("train station rail", Hint("train")),
        hints("dog puppy", Hint("dog")),
        hints("cat", Hint("cat")),
        hints("night raat raaton raatein midnight", Hint(sky = Sky.NIGHT)),
        hints("morning subah savera sawera sunrise", Hint(sky = Sky.DAWN)),
        hints("evening shaam sham sunset", Hint(sky = Sky.DUSK)),
        hints("dream dreams sapne sapna khwab khwaab", Hint("cloud", sky = Sky.VIOLET)),
        hints("cage pinjra pinjre chains zanjeer", Hint("cage")),
        hints("diamond heera", Hint("diamond")),
        hints("butterfly titli", Hint("butterfly")),
        hints("plane flight airport", Hint("airplane")),
        hints("rainbow", Hint("rainbow")),
        hints("balloon balloons", Hint("balloon")),
        hints("planet space galaxy universe", Hint("planet")),
    ).flatten().toMap()

    private val WORD = Regex("""[a-z]+""")

    /**
     * Pictures without the AI: the song in parts of about [linesPerPart] lines. Each part's
     * pictures come from what its lines mention (a moon, a road, the rain, in English or
     * romanized Hindi) and its strongest feeling ([LyricMoods]) fills in the sky, the ground and
     * the rest, so each song looks like itself and the parts differ. No lyrics: pictures from the
     * [title] and the tempo ([bpm] > 0).
     */
    fun fallback(lines: List<LyricLine>, bpm: Float = 0f, linesPerPart: Int = 8, title: String = ""): Plan {
        val usable = lines.filter { it.text.isNotBlank() && it.startMs != LyricLine.UNSYNCED }
        val salt = title.lowercase().hashCode() and 0x7fff
        if (usable.isEmpty()) {
            val mood = if (bpm >= 118f) LyricMoods.PARTY else LyricMoods.NONE
            val first = compose(listOf(title), mood, salt, null)
            val second = compose(listOf(title), if (bpm >= 118f) LyricMoods.HAPPY else LyricMoods.SLEEPY, salt + 1, first)
            return Plan(listOf(Part(0, first, moodWord(mood)), Part(90_000, second, moodWord(mood))), fromAi = false)
        }
        val parts = ArrayList<Part>()
        for ((k, chunk) in usable.chunked(linesPerPart).withIndex()) {
            val counts = IntArray(9)
            for (l in chunk) counts[LyricMoods.of(l.text).coerceIn(0, 8)]++
            counts[LyricMoods.NONE] = 0
            val mood = counts.indices.maxByOrNull { counts[it] }?.takeIf { counts[it] > 0 } ?: LyricMoods.NONE
            val look = compose(chunk.map { it.text }, mood, salt + k * 7 + 1, parts.lastOrNull()?.look)
            val start = if (k == 0) 0L else chunk.first().startMs
            parts += Part(start, look, moodWord(mood))
            if (parts.size == MAX_PARTS) break
        }
        return Plan(parts, fromAi = false)
    }

    /** One picture from some lines' words and a feeling; never the same things as [previous]. */
    private fun compose(texts: List<String>, mood: Int, seed: Int, previous: Look?): Look {
        val pool = POOLS.getValue(mood)
        val score = LinkedHashMap<String, Int>()
        var sky: Sky? = null
        var weather: Weather? = null
        var ground: PixelThings.Ground? = null
        for (text in texts) for (m in WORD.findAll(text.lowercase())) {
            val h = WORDS[m.value] ?: continue
            h.thing?.let { score[it] = (score[it] ?: 0) + 1 }
            sky = sky ?: h.sky
            weather = weather ?: h.weather
            ground = ground ?: h.ground
        }
        val names = ArrayList(score.entries.sortedByDescending { it.value }.map { it.key }.take(3))
        // someone to look at: the feeling's subject, unless the words already gave people
        val subject = pool.subject
        if (subject != null && names.none { it == "person" || it == "couple" } && names.size < 4) names.add(0, if ("bench" in names && subject == "couple") "person" else subject)
        for (extra in pick(pool.things, seed, 4)) if (names.size < 3 && extra !in names) names += extra
        var things = names.take(4).map { PixelThings.Thing(it) }
        if (previous != null && previous.things.map { it.name }.toSet() == things.map { it.name }.toSet()) {
            // same things as the part before: swap one for something else of the feeling
            val swap = pick(pool.things, seed + 3, pool.things.size).firstOrNull { n -> things.none { it.name == n } }
            if (swap != null) things = things.dropLast(1) + PixelThings.Thing(swap)
        }
        val accents = PixelThings.Accent.entries
        return Look.composed(
            sky = sky ?: pool.sky,
            ground = ground ?: groundFor(things, pool.ground),
            things = things,
            weather = weather ?: (if (seed % 3 == 0) Weather.NONE else pool.weather),
            accent = if (seed % 4 == 3) accents[seed % accents.size] else pool.accent,
            seed = seed,
        )
    }

    /** [n] names from [pool], in an order set by [seed]. */
    private fun pick(pool: List<String>, seed: Int, n: Int): List<String> {
        if (pool.isEmpty()) return emptyList()
        val start = Math.floorMod(seed * 5, pool.size)
        return (pool.indices).map { pool[(start + it * 3) % pool.size] }.distinct().let { it + pool.filter { p -> p !in it } }.take(n)
    }

    /** Where things stand when nothing says: on water for a boat, the street for a car, and so on. */
    private fun groundFor(things: List<PixelThings.Thing>, otherwise: PixelThings.Ground): PixelThings.Ground {
        val names = things.map { it.name }.toSet()
        return when {
            "boat" in names || "wave" in names -> PixelThings.Ground.WATER
            "palm" in names -> PixelThings.Ground.SAND
            "car" in names || "street_lamp" in names || "bicycle" in names -> PixelThings.Ground.STREET
            "microphone" in names || "guitar" in names -> PixelThings.Ground.FLOOR
            "train" in names || "mountain" in names -> PixelThings.Ground.HILLS
            else -> otherwise
        }
    }

    private fun moodWord(mood: Int): String = when (mood) {
        LyricMoods.NONE -> "calm"
        else -> LyricMoods.name(mood).lowercase()
    }

    // ---- asking ----------------------------------------------------------------------------------

    /**
     * Asks the model once (blocking: off the main thread). Falls back to [fallback] on any
     * failure; [onFailure] hears why (for the log and the app).
     */
    fun plan(
        transport: LyricsAiClient.Transport,
        key: String,
        free: Boolean,
        title: String,
        artist: String,
        lines: List<LyricLine>,
        durationMs: Long,
        bpm: Float = 0f,
        onFailure: (String) -> Unit = {},
    ): Plan {
        val provider = LyricsAi.providerFor(key)
        if (provider == null || !LyricsAi.looksLikeKey(key)) return fallback(lines, bpm, title = title)
        val body = requestBody(provider, LyricsAi.model(provider, free), title, artist, lines)
        val response = try {
            transport.post(provider.url, LyricsAi.headers(provider, key), body, TIMEOUT_MS)
        } catch (e: IOException) {
            onFailure("unreachable: ${e.message ?: e.javaClass.simpleName}")
            return fallback(lines, bpm, title = title)
        }
        val reply = LyricsAi.reply(response.body)
        val content = reply?.content
        if (response.code != 200 || content == null) {
            onFailure("HTTP ${response.code}: ${reply?.error ?: "no answer"}")
            return fallback(lines, bpm, title = title)
        }
        return parse(content, lines, durationMs) ?: run {
            onFailure("no usable scenes in the answer")
            fallback(lines, bpm, title = title)
        }
    }

    private const val TIMEOUT_MS = 45_000

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    // ---- drawing ---------------------------------------------------------------------------------

    /** Frames per scene loop and how long each shows: 8 x 250 ms = a 2-second loop. */
    const val FRAMES = 8
    const val FRAME_MS = 250
    const val QUALITY = 92

    /** [PixelScenes] at half the screen's size, doubled sharply by the display (flags bit1). */
    val PIXELS = Renderer { look, screenW, screenH ->
        val size = PixelScenes.canvasFor(screenW, screenH)
        val jpegs = ArrayList<ByteArray>(FRAMES)
        val order = IntArray(FRAMES)
        val seen = HashMap<Int, Int>() // identical frames are stored once
        for (f in 0 until FRAMES) {
            val px = PixelScenes.draw(look, size.width, size.height, f, FRAMES)
            val hash = px.contentHashCode()
            order[f] = seen.getOrPut(hash) {
                jpegs += JpegEncoder.encode(px, size.width, size.height, QUALITY)
                jpegs.size - 1
            }
        }
        ShowFileWriter.build(size.width, size.height, FRAME_MS, ShowFileWriter.FLAG_LOOP or ShowFileWriter.FLAG_PIXELS, jpegs, order)
    }

    /** The two show slots song art takes turns with (one shows while the next arrives). */
    val SLOTS = listOf("pic-art-a", "pic-art-b")

    fun isSongArt(showId: String): Boolean = showId in SLOTS
}
