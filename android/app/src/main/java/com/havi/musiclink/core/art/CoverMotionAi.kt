package com.havi.musiclink.core.art

import com.havi.musiclink.core.lyrics.LyricsAi
import com.havi.musiclink.core.lyrics.LyricsAiClient
import com.havi.musiclink.core.lyrics.MiniJson
import com.havi.musiclink.core.protocol.MotionRule
import java.io.IOException
import java.util.Base64

// Plain JVM (no android.*): tests fake the transport.

/**
 * Asks NVIDIA's vision model, Nemotron 3.5 Super VL (with the user's own OpenRouter or NVIDIA key,
 * the one AI lyrics use), which parts of a cover could move and how. It answers rough boxes;
 * [CoverMotion.regions] finds the exact pixels. The model never draws anything.
 */
object CoverMotionAi {
    /** Bump when the prompt or the parsing changes, so saved answers are asked again. */
    const val PROMPT_VERSION = 1

    /** OpenRouter's name (":free" = the free copy, which NVIDIA logs); NVIDIA's own API names it differently. */
    const val OPENROUTER_MODEL = "nvidia/nemotron-3.5-super-vl"
    const val NVIDIA_MODEL = "nvidia/nemotron-3.5-super-vl-120b-a12b"

    const val MAX_PARTS = 8
    private const val TIMEOUT_MS = 60_000

    fun model(provider: LyricsAi.Provider, free: Boolean): String = when (provider) {
        LyricsAi.Provider.OPENROUTER -> if (free) "$OPENROUTER_MODEL:free" else OPENROUTER_MODEL
        LyricsAi.Provider.NVIDIA -> NVIDIA_MODEL
    }

    sealed interface Outcome {
        /** [parts]: what moves (maybe none: the model said keep it still). */
        class Done(val parts: List<CoverMotion.Part>, val model: String, val millis: Long) : Outcome

        /** [why]: for the log; [retryLater]: worth asking again for another cover soon. */
        class Failed(val why: String, val retryLater: Boolean) : Outcome
    }

    /**
     * Blocking: call it off the main thread. [jpeg] is the cover as the display gets it, [n] its
     * edge in pixels (the boxes come back in those pixels).
     */
    fun ask(transport: LyricsAiClient.Transport, key: String, free: Boolean, jpeg: ByteArray, n: Int): Outcome {
        val provider = LyricsAi.providerFor(key)
        if (provider == null || !LyricsAi.looksLikeKey(key)) return Outcome.Failed("no key", retryLater = false)
        val model = model(provider, free)
        val started = System.nanoTime()
        val response = try {
            transport.post(provider.url, LyricsAi.headers(provider, key), requestBody(provider, model, jpeg), TIMEOUT_MS)
        } catch (e: IOException) {
            return Outcome.Failed("unreachable: ${e.message ?: e.javaClass.simpleName}", retryLater = true)
        }
        val reply = LyricsAi.reply(response.body)
        val content = reply?.content
        if (response.code != 200 || content == null) {
            val bad = response.code == 401 || response.code == 403 || response.code == 402
            return Outcome.Failed("HTTP ${response.code}: ${reply?.error ?: "no answer"}", retryLater = !bad)
        }
        val parts = parse(content, n) ?: return Outcome.Failed("no usable answer", retryLater = false)
        return Outcome.Done(parts, model, (System.nanoTime() - started) / 1_000_000)
    }

    val SYSTEM_PROMPT = """
        You look at album covers for a small music display that can make parts of a cover move, like a living photo.
        The display only moves the cover's own pixels; nothing new is drawn.
        Find the parts that would move in real life, and say how. Moves:
        spin = turns round its centre (car or bike wheels, a record, a fan)
        scroll = slides sideways (road markings, a moving belt)
        flicker = flames (fire, candles, torches)
        twinkle = many small lights (city windows, stars)
        blink = one light flashing (a beacon, a signal)
        ripple = water or reflections on water
        drift = clouds, smoke, fog
        sway = trees, grass, flags, hair in the wind
        pulse = a glow (neon, the sun, a moon's halo)
        Never pick text, logos, faces or people's bodies.
        Answer one part per line, nothing else:
        move|x0,y0,x1,y1|what
        The box is the part's corners, from 0,0 at the top left to 1000,1000 at the bottom right. Keep boxes tight.
        Give each wheel its own line. At most 8 lines. If nothing should move, answer NONE.
    """.trimIndent()

    fun requestBody(provider: LyricsAi.Provider, model: String, jpeg: ByteArray): String = buildString {
        val url = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg)
        append("{\"model\":").append(LyricsAi.json(model))
        append(",\"messages\":[{\"role\":\"system\",\"content\":").append(LyricsAi.json(SYSTEM_PROMPT)).append('}')
        append(",{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":")
        append(LyricsAi.json("Which parts of this album cover should move?"))
        append("},{\"type\":\"image_url\",\"image_url\":{\"url\":").append(LyricsAi.json(url)).append("}}]}]")
        append(",\"temperature\":0.2,\"max_tokens\":500")
        when (provider) {
            LyricsAi.Provider.OPENROUTER -> append(",\"reasoning\":{\"enabled\":false}")
            LyricsAi.Provider.NVIDIA -> append(",\"chat_template_kwargs\":{\"enable_thinking\":false}")
        }
        append('}')
    }

    /**
     * The parts in [text], boxes in [n]-pixel cover coordinates. Forgiving: "move|x0,y0,x1,y1|what"
     * lines (any separators, brackets, numbering), or a JSON list of {move/rule, box/bbox, what}.
     * Null: nothing usable (an empty list: the model said nothing moves).
     */
    fun parse(text: String, n: Int): List<CoverMotion.Part>? {
        val t = text.replace("```json", "").replace("```", "").trim()
        if (t.isEmpty()) return null
        if (Regex("^\\W*none\\W*$", RegexOption.IGNORE_CASE).matches(t)) return emptyList()
        fromJson(t, n)?.let { return it }
        val parts = ArrayList<CoverMotion.Part>()
        for (line in t.lines()) {
            partOf(line, n)?.let { parts.add(it) }
            if (parts.size >= MAX_PARTS) break
        }
        return parts.takeIf { it.isNotEmpty() }
    }

    private val WORD = Regex("[A-Za-z]+")
    private val NUMBER = Regex("-?\\d+(?:\\.\\d+)?")

    private fun partOf(line: String, n: Int): CoverMotion.Part? {
        val hit = WORD.findAll(line).firstOrNull { MotionRule.ofWord(synonym(it.value)) != null } ?: return null
        val rule = MotionRule.ofWord(synonym(hit.value)) ?: return null
        val afterRule = line.substring(hit.range.last + 1)
        val nums = NUMBER.findAll(afterRule).map { it.value.toDouble() }.take(4).toList()
        if (nums.size < 4) return null
        val what = afterRule.substringAfterLast('|', "").trim().take(40)
        return box(rule, nums, n, what)
    }

    private fun fromJson(t: String, n: Int): List<CoverMotion.Part>? {
        val start = t.indexOfFirst { it == '[' || it == '{' }
        if (start < 0) return null
        val root = try {
            MiniJson.parse(t.substring(start))
        } catch (e: IllegalArgumentException) {
            return null
        }
        val list = when (root) {
            is List<*> -> root
            is Map<*, *> -> (root["parts"] ?: root["moves"] ?: root["regions"]) as? List<*> ?: return null
            else -> return null
        }
        return list.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            val word = (m["move"] ?: m["rule"] ?: m["motion"]) as? String ?: return@mapNotNull null
            val rule = MotionRule.ofWord(synonym(word)) ?: return@mapNotNull null
            val nums = ((m["box"] ?: m["bbox"]) as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() } ?: return@mapNotNull null
            if (nums.size < 4) return@mapNotNull null
            box(rule, nums, n, ((m["what"] ?: m["label"]) as? String).orEmpty().take(40))
        }.take(MAX_PARTS)
    }

    private fun box(rule: MotionRule, nums: List<Double>, n: Int, what: String): CoverMotion.Part? {
        // 0..1 boxes (some models answer fractions) count as 0..1000
        val scale = if (nums.all { it in 0.0..1.0 }) 1000.0 else 1.0
        val v = nums.map { (it * scale).toInt() }
        val x0 = CoverMotion.scaleBox(minOf(v[0], v[2]), n)
        val x1 = CoverMotion.scaleBox(maxOf(v[0], v[2]), n)
        val y0 = CoverMotion.scaleBox(minOf(v[1], v[3]), n)
        val y1 = CoverMotion.scaleBox(maxOf(v[1], v[3]), n)
        if (x1 - x0 < 2 || y1 - y0 < 2) return null
        if ((x1 - x0) * (y1 - y0) > n * n * 9 / 10 && rule !in WHOLE_OK) return null // "everything moves": no
        return CoverMotion.Part(rule, x0, y0, x1, y1, what = what)
    }

    /** Rules whose parts may cover nearly the whole cover (the finder still picks just the lights). */
    private val WHOLE_OK = setOf(MotionRule.TWINKLE, MotionRule.RIPPLE, MotionRule.DRIFT)

    private fun synonym(word: String): String = when (word.lowercase()) {
        "rotate", "rotation", "turn", "spinning" -> "spin"
        "slide", "pan", "scrolling" -> "scroll"
        "fire", "flame", "flames", "flickering" -> "flicker"
        "sparkle", "shimmer", "twinkling" -> "twinkle"
        "flash", "flashing", "blinking" -> "blink"
        "wave", "waves", "water", "rippling" -> "ripple"
        "float", "drifting" -> "drift"
        "wave_in_wind", "swaying" -> "sway"
        "glow", "glowing", "pulsing" -> "pulse"
        else -> word
    }
}
