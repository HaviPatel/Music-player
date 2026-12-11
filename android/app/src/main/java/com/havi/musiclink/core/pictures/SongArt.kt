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
    const val PROMPT_VERSION = 1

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
        You design small pixel-art scenes that play on a music display while a song plays. You read the song's lyric lines only to understand its story, themes and feelings. Never quote, translate or paraphrase any of the song's words in your answer: answer only with the codes below.

        Split the song into its parts (intro, verses, chorus, bridge, outro), between ${MIN_PARTS} and ${MAX_PARTS} parts, and give each part one scene that fits what that part is about.

        scene, one of: ${Scene.entries.joinToString(", ") { it.wire }}
        sky, one of: ${Sky.entries.joinToString(", ") { it.wire }}
        weather, one of: ${Weather.entries.joinToString(", ") { it.wire }}
        mood: one plain English word for the feeling (longing, lonely, devoted, trapped, hopeful, free, heartbroken, joyful, restless, calm...)

        Answer with one line per part, in song order, nothing else:
        line|scene|sky|weather|mood
        where line is the number of the lyric line where that part starts (the first part starts at line 1). When the same part comes back (a chorus), you may use the same scene again.

        Example output:
        1|cage_and_bird|dusk|none|longing
        9|alone_in_crowd|night|none|lonely
        17|burning_heart|dark|sparkles|devoted
        31|moon_field|deep_night|fireflies|calm
    """.trimIndent()

    /** Without lyric lines: a few scenes from the title alone, shown in turn. */
    val NO_LYRICS_NOTE = "This song has no lyrics we could find. Give 2 or 3 scenes that fit its title, numbered 1, 2, 3 instead of line numbers."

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
        append(",\"temperature\":0.4,\"top_p\":0.9,\"max_tokens\":600")
        when (provider) {
            LyricsAi.Provider.OPENROUTER -> append(",\"reasoning\":{\"enabled\":false}")
            LyricsAi.Provider.NVIDIA -> append(",\"chat_template_kwargs\":{\"enable_thinking\":false}")
        }
        append('}')
    }

    // ---- what comes back -------------------------------------------------------------------------

    private val THINK = Regex("(?s)<think>.*?</think>")
    private val LINE = Regex("""^[\s*>`-]*(\d{1,3})\s*[|.:)]\s*([a-z_ -]{3,24})\s*\|\s*([a-z_ ]{3,16})\s*\|\s*([a-z ]{3,12})\s*(?:\|\s*([A-Za-z ]{0,20}))?\s*$""")

    /**
     * The model's text as a plan: one part per usable line, at the time of the lyric line it names.
     * [lines]: the lyric lines it was given (empty: parts share [durationMs] evenly). Null if
     * nothing in it is usable.
     */
    fun parse(content: String, lines: List<LyricLine>, durationMs: Long): Plan? {
        val usable = lines.filter { it.text.isNotBlank() }.take(MAX_LINES)
        val synced = usable.isNotEmpty() && usable.all { it.startMs != LyricLine.UNSYNCED }
        val found = ArrayList<Pair<Int, Part>>()
        for (raw in THINK.replace(content, "").lineSequence()) {
            val m = LINE.matchEntire(raw.trim().lowercase()) ?: continue
            val n = m.groupValues[1].toInt()
            val scene = Scene.of(m.groupValues[2]) ?: continue
            val sky = Sky.of(m.groupValues[3]) ?: PixelScenes.defaultSky(scene)
            val weather = Weather.of(m.groupValues[4]) ?: Weather.NONE
            val mood = m.groupValues.getOrNull(5).orEmpty().trim().filter { it.isLetter() || it == ' ' }.take(16)
            if (found.any { it.first == n }) continue
            found += n to Part(0, Look(scene, sky, weather, seed = n), mood)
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

    // ---- without the AI --------------------------------------------------------------------------

    /**
     * Scenes from the lyric feelings: the song in parts of about [linesPerPart] lines, each part's
     * strongest feeling choosing its scene. No lyrics: one calm scene (or a lively one for a fast
     * song, [bpm] > 0).
     */
    fun fallback(lines: List<LyricLine>, bpm: Float = 0f, linesPerPart: Int = 8): Plan {
        val usable = lines.filter { it.text.isNotBlank() && it.startMs != LyricLine.UNSYNCED }
        if (usable.isEmpty()) {
            val look = if (bpm >= 118f) Look(Scene.DANCE_FLOOR, Sky.NIGHT) else Look(Scene.MOON_FIELD, Sky.DEEP_NIGHT, Weather.FIREFLIES)
            return Plan(listOf(Part(0, look, if (bpm >= 118f) "lively" else "calm")), fromAi = false)
        }
        val parts = ArrayList<Part>()
        for ((k, chunk) in usable.chunked(linesPerPart).withIndex()) {
            val counts = IntArray(9)
            for (l in chunk) counts[LyricMoods.of(l.text).coerceIn(0, 8)]++
            counts[LyricMoods.NONE] = 0
            val mood = counts.indices.maxByOrNull { counts[it] }?.takeIf { counts[it] > 0 } ?: LyricMoods.NONE
            val look = lookFor(mood, k)
            val start = if (k == 0) 0L else chunk.first().startMs
            if (parts.lastOrNull()?.look == look) continue
            parts += Part(start, look, moodWord(mood))
        }
        return Plan(parts.take(MAX_PARTS), fromAi = false)
    }

    private fun lookFor(mood: Int, k: Int): Look = when (mood) {
        LyricMoods.LOVE -> Look(Scene.BURNING_HEART, Sky.DARK, Weather.SPARKLES, k)
        LyricMoods.SAD -> if (k % 2 == 0) Look(Scene.RAIN_WINDOW, Sky.STORM, Weather.NONE, k) else Look(Scene.BROKEN_HEART, Sky.DARK, Weather.RAIN, k)
        LyricMoods.HAPPY -> Look(Scene.SUNRISE_HILLS, Sky.DAWN, Weather.PETALS, k)
        LyricMoods.PARTY -> Look(Scene.DANCE_FLOOR, Sky.NIGHT, Weather.NONE, k)
        LyricMoods.SHINE -> Look(Scene.STARRY_SPACE, Sky.DEEP_NIGHT, Weather.NONE, k)
        LyricMoods.ANGRY -> Look(Scene.NIGHT_DRIVE, Sky.STORM, Weather.RAIN, k)
        LyricMoods.DIZZY -> Look(Scene.CRACKED_MIRROR, Sky.VIOLET, Weather.NONE, k)
        LyricMoods.SLEEPY -> Look(Scene.MOON_FIELD, Sky.DEEP_NIGHT, Weather.FIREFLIES, k)
        else -> if (k % 2 == 0) Look(Scene.OCEAN_WAVES, Sky.DAY, Weather.NONE, k) else Look(Scene.MOON_FIELD, Sky.DEEP_NIGHT, Weather.STARS, k)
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
        if (provider == null || !LyricsAi.looksLikeKey(key)) return fallback(lines, bpm)
        val body = requestBody(provider, LyricsAi.model(provider, free), title, artist, lines)
        val response = try {
            transport.post(provider.url, LyricsAi.headers(provider, key), body, TIMEOUT_MS)
        } catch (e: IOException) {
            onFailure("unreachable: ${e.message ?: e.javaClass.simpleName}")
            return fallback(lines, bpm)
        }
        val reply = LyricsAi.reply(response.body)
        val content = reply?.content
        if (response.code != 200 || content == null) {
            onFailure("HTTP ${response.code}: ${reply?.error ?: "no answer"}")
            return fallback(lines, bpm)
        }
        return parse(content, lines, durationMs) ?: run {
            onFailure("no usable scenes in the answer")
            fallback(lines, bpm)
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
