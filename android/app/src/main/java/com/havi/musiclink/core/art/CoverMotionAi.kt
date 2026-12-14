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
/**
 * Asks a vision model which parts of a cover could move and how. First NVIDIA's Nemotron 3.5 Super
 * VL (with the user's own OpenRouter or NVIDIA key, the one AI lyrics use); as a backup Google's
 * Gemini Flash (its own key, through Google's own generateContent endpoint, which takes both the
 * older "AIza…" keys and the newer "AQ.…" auth keys; the OpenAI-style endpoint turns "AQ." keys away). It answers rough boxes;
 * [CoverMotion.regions] finds the exact pixels. The model never draws anything.
 */
object CoverMotionAi {
    /** Bump when the prompt or the parsing changes, so saved answers are asked again. */
    const val PROMPT_VERSION = 3

    /** OpenRouter's name (":free" = the free copy, which NVIDIA logs); NVIDIA's own API names it differently. */
    const val OPENROUTER_MODEL = "nvidia/nemotron-3.5-super-vl"
    const val NVIDIA_MODEL = "nvidia/nemotron-3.5-super-vl-120b-a12b"

    /** Google AI Studio's Flash model (its free tier keeps what is sent to improve Google's products). */
    const val GEMINI_MODEL = "gemini-3.8-flash"

    const val MAX_PARTS = 8
    private const val TIMEOUT_MS = 60_000

    /** Where a cover is sent. */
    enum class Service(val url: String, val label: String) {
        OPENROUTER(LyricsAi.Provider.OPENROUTER.url, "Super VL 3.5"),
        NVIDIA(LyricsAi.Provider.NVIDIA.url, "Super VL 3.5"),
        GEMINI("https://generativelanguage.googleapis.com/v1beta/models/$GEMINI_MODEL:generateContent", "Gemini"),
        ;

        companion object {
            /** The service the AI lyrics key [key] belongs to (OpenRouter or NVIDIA), if any. */
            fun forLyricsKey(key: String): Service? = when {
                !LyricsAi.looksLikeKey(key) -> null
                LyricsAi.providerFor(key) == LyricsAi.Provider.OPENROUTER -> OPENROUTER
                LyricsAi.providerFor(key) == LyricsAi.Provider.NVIDIA -> NVIDIA
                else -> null
            }
        }
    }

    /**
     * A Google AI Studio key: an auth key, "AQ." and a long run of letters, digits, dots, - and _
     * (what AI Studio makes since May 2026), or an older standard key, "AIza" and about 35 more.
     */
    fun looksLikeGeminiKey(key: String): Boolean {
        val k = key.trim()
        return when {
            k.startsWith("AQ.") -> k.length in 30..400 && k.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
            k.startsWith("AIza") -> k.length in 30..80 && k.all { it.isLetterOrDigit() || it == '-' || it == '_' }
            else -> false
        }
    }

    /**
     * The Google AI Studio key in [text], wherever it sits: copied with quotes, a label
     * ("GEMINI_API_KEY=…"), spaces or a line break round it. Null when there's none.
     */
    fun findGeminiKey(text: String): String? =
        GEMINI_KEY_IN_TEXT.find(text)?.value?.trimEnd('.')?.takeIf(::looksLikeGeminiKey)

    private val GEMINI_KEY_IN_TEXT = Regex("AQ\\.[0-9A-Za-z_.-]{27,397}|AIza[0-9A-Za-z_-]{26,76}")

    fun model(service: Service, free: Boolean): String = when (service) {
        Service.OPENROUTER -> if (free) "$OPENROUTER_MODEL:free" else OPENROUTER_MODEL
        Service.NVIDIA -> NVIDIA_MODEL
        Service.GEMINI -> GEMINI_MODEL
    }

    sealed interface Outcome {
        /** [parts]: what moves (maybe none: the model said keep it still). */
        class Done(val parts: List<CoverMotion.Part>, val model: String, val millis: Long) : Outcome

        /**
         * [why]: for the log. [busy]: refused for now (429, 5xx, offline): worth trying the backup
         * and asking again later. Otherwise the key or the answer was wrong.
         */
        class Failed(val why: String, val busy: Boolean) : Outcome
    }

    /**
     * Blocking: call it off the main thread. [jpeg] is the cover as the display gets it, [n] its
     * edge in pixels (the boxes come back in those pixels).
     */
    fun ask(transport: LyricsAiClient.Transport, service: Service, key: String, free: Boolean, jpeg: ByteArray, n: Int): Outcome {
        val ok = if (service == Service.GEMINI) looksLikeGeminiKey(key) else Service.forLyricsKey(key) == service
        if (!ok) return Outcome.Failed("no key", busy = false)
        val model = model(service, free)
        val started = System.nanoTime()
        val response = try {
            transport.post(service.url, headers(service, key), requestBody(service, model, jpeg), TIMEOUT_MS)
        } catch (e: IOException) {
            return Outcome.Failed("unreachable: ${e.message ?: e.javaClass.simpleName}", busy = true)
        }
        val (content, error) = if (service == Service.GEMINI) {
            geminiReply(response.body)
        } else {
            LyricsAi.reply(response.body).let { it?.content to it?.error }
        }
        if (response.code != 200 || content == null) {
            val busy = response.code == 429 || response.code >= 500 || response.code == 200
            return Outcome.Failed("HTTP ${response.code}: ${error ?: "no answer"}", busy = busy)
        }
        val parts = parse(content, n, yFirst = service == Service.GEMINI)
            ?: return Outcome.Failed("no usable answer", busy = false)
        return Outcome.Done(parts, model, (System.nanoTime() - started) / 1_000_000)
    }

    private fun headers(service: Service, key: String): Map<String, String> = when (service) {
        Service.OPENROUTER -> LyricsAi.headers(LyricsAi.Provider.OPENROUTER, key)
        Service.NVIDIA -> LyricsAi.headers(LyricsAi.Provider.NVIDIA, key)
        // One credential only: Google refuses a request that also carries a Bearer token.
        Service.GEMINI -> mapOf(
            "x-goog-api-key" to key.trim(),
            "Content-Type" to "application/json",
            "Accept" to "application/json",
        )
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
        still = a person, statue or bust that stands in or in front of a moving part (it is kept still)
        Never make text, logos, faces, heads, statues, busts or people's bodies move.
        When a person or statue is inside a moving part's box (legs standing on a shiny floor), add a still line for them.
        Answer one part per line, nothing else:
        move|x0,y0,x1,y1|what
        The box is the part's corners, from 0,0 at the top left to 1000,1000 at the bottom right. Keep boxes tight.
        Give each wheel its own line. At most 8 moving lines, plus still lines. If nothing should move, answer NONE.
    """.trimIndent()

    /** Gemini is trained on boxes as [ymin, xmin, ymax, xmax]: asking in its own order avoids mix-ups. */
    val GEMINI_PROMPT = SYSTEM_PROMPT
        .replace("move|x0,y0,x1,y1|what", "move|ymin,xmin,ymax,xmax|what")
        .replace(
            "The box is the part's corners, from 0,0 at the top left to 1000,1000 at the bottom right.",
            "The box is ymin,xmin,ymax,xmax on a 0 to 1000 scale, 0,0 at the top left.",
        )

    fun requestBody(service: Service, model: String, jpeg: ByteArray): String =
        if (service == Service.GEMINI) geminiBody(jpeg) else chatBody(service, model, jpeg)

    /** Google's own request: the instructions, then the question and the cover as inline data. */
    private fun geminiBody(jpeg: ByteArray): String = buildString {
        append("{\"systemInstruction\":{\"parts\":[{\"text\":").append(LyricsAi.json(GEMINI_PROMPT)).append("}]}")
        append(",\"contents\":[{\"role\":\"user\",\"parts\":[{\"text\":")
        append(LyricsAi.json("Which parts of this album cover should move?"))
        append("},{\"inlineData\":{\"mimeType\":\"image/jpeg\",\"data\":")
        append(LyricsAi.json(Base64.getEncoder().encodeToString(jpeg))).append("}}]}]")
        // Gemini 3 models can't switch thinking off: "low" keeps it short.
        append(",\"generationConfig\":{\"temperature\":0.2,\"maxOutputTokens\":2000,\"thinkingConfig\":{\"thinkingLevel\":\"low\"}}}")
    }

    /**
     * Google's answer: the text of the first candidate (thought summaries left out), or the error's
     * message. Either may be null.
     */
    fun geminiReply(responseJson: String): Pair<String?, String?> {
        val root = try {
            MiniJson.parse(responseJson) as? Map<*, *>
        } catch (e: IllegalArgumentException) {
            null
        } ?: return null to null
        val error = (root["error"] as? Map<*, *>)?.let { (it["message"] as? String) ?: "error ${it["code"]}" }
        val candidate = (root["candidates"] as? List<*>)?.firstOrNull() as? Map<*, *>
        val parts = ((candidate?.get("content") as? Map<*, *>)?.get("parts") as? List<*>).orEmpty()
        val text = parts.mapNotNull { p ->
            (p as? Map<*, *>)?.takeIf { it["thought"] != true }?.get("text") as? String
        }.joinToString("").takeIf { it.isNotBlank() }
        val blocked = ((root["promptFeedback"] as? Map<*, *>)?.get("blockReason") as? String)?.let { "blocked: $it" }
        return text to (error ?: blocked ?: (candidate?.get("finishReason") as? String)?.takeIf { text == null })
    }

    private fun chatBody(service: Service, model: String, jpeg: ByteArray): String = buildString {
        val url = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg)
        val prompt = if (service == Service.GEMINI) GEMINI_PROMPT else SYSTEM_PROMPT
        append("{\"model\":").append(LyricsAi.json(model))
        append(",\"messages\":[{\"role\":\"system\",\"content\":").append(LyricsAi.json(prompt)).append('}')
        append(",{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":")
        append(LyricsAi.json("Which parts of this album cover should move?"))
        append("},{\"type\":\"image_url\",\"image_url\":{\"url\":").append(LyricsAi.json(url)).append("}}]}]")
        append(",\"temperature\":0.2,\"max_tokens\":").append(if (service == Service.GEMINI) 2000 else 500)
        when (service) {
            Service.OPENROUTER -> append(",\"reasoning\":{\"enabled\":false}")
            Service.NVIDIA -> append(",\"chat_template_kwargs\":{\"enable_thinking\":false}")
            // Gemini 3 models can't switch thinking off: "low" keeps it short.
            Service.GEMINI -> append(",\"reasoning_effort\":\"low\"")
        }
        append('}')
    }

    /**
     * The parts in [text], boxes in [n]-pixel cover coordinates. Forgiving: "move|x0,y0,x1,y1|what"
     * lines (any separators, brackets, numbering), or a JSON list of {move/rule, box/bbox, what}.
     * Null: nothing usable (an empty list: the model said nothing moves). [yFirst]: line boxes are
     * ymin,xmin,ymax,xmax (Gemini's order); a JSON "box_2d" always is.
     */
    fun parse(text: String, n: Int, yFirst: Boolean = false): List<CoverMotion.Part>? {
        val t = text.replace("```json", "").replace("```", "").trim()
        if (t.isEmpty()) return null
        if (Regex("^\\W*none\\W*$", RegexOption.IGNORE_CASE).matches(t)) return emptyList()
        fromJson(t, n, yFirst)?.let { return it }
        val parts = ArrayList<CoverMotion.Part>()
        for (line in t.lines()) partOf(line, n, yFirst)?.let { parts.add(it) }
        return capMoving(parts).takeIf { it.isNotEmpty() }
    }

    private val WORD = Regex("[A-Za-z]+")
    private val NUMBER = Regex("-?\\d+(?:\\.\\d+)?")

    private fun partOf(line: String, n: Int, yFirst: Boolean): CoverMotion.Part? {
        val hit = WORD.findAll(line).firstOrNull { isStill(it.value) || MotionRule.ofWord(synonym(it.value)) != null } ?: return null
        val still = isStill(hit.value)
        val rule = if (still) MotionRule.PULSE else MotionRule.ofWord(synonym(hit.value)) ?: return null
        val afterRule = line.substring(hit.range.last + 1)
        val nums = NUMBER.findAll(afterRule).map { it.value.toDouble() }.take(4).toList()
        if (nums.size < 4) return null
        val what = afterRule.substringAfterLast('|', "").trim().take(40)
        return box(rule, if (yFirst) xFirst(nums) else nums, n, what, still)
    }

    /** "still" lines: what must stay still (a person in the water). */
    private fun isStill(word: String): Boolean = word.lowercase() in STILL_WORDS
    private val STILL_WORDS = setOf("still", "keep", "static", "freeze", "frozen")

    private fun fromJson(t: String, n: Int, yFirst: Boolean): List<CoverMotion.Part>? {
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
            val still = isStill(word)
            val rule = if (still) MotionRule.PULSE else MotionRule.ofWord(synonym(word)) ?: return@mapNotNull null
            val box2d = m["box_2d"] as? List<*>
            val raw = (box2d ?: m["box"] ?: m["bbox"]) as? List<*> ?: return@mapNotNull null
            val nums = raw.mapNotNull { (it as? Number)?.toDouble() }
            if (nums.size < 4) return@mapNotNull null
            val xy = if (box2d != null || yFirst) xFirst(nums) else nums
            box(rule, xy, n, ((m["what"] ?: m["label"]) as? String).orEmpty().take(40), still)
        }.let(::capMoving)
    }

    /** [ymin, xmin, ymax, xmax] → [xmin, ymin, xmax, ymax]. */
    fun xFirst(nums: List<Double>): List<Double> = listOf(nums[1], nums[0], nums[3], nums[2])

    /** At most [MAX_PARTS] moving parts, and as many still boxes (only kept with something moving). */
    private fun capMoving(parts: List<CoverMotion.Part>): List<CoverMotion.Part> {
        val moving = parts.filter { !it.still }.take(MAX_PARTS)
        if (moving.isEmpty()) return emptyList()
        return moving + parts.filter { it.still }.take(MAX_PARTS)
    }

    private fun box(rule: MotionRule, nums: List<Double>, n: Int, what: String, still: Boolean = false): CoverMotion.Part? {
        // 0..1 boxes (some models answer fractions) count as 0..1000
        val scale = if (nums.all { it in 0.0..1.0 }) 1000.0 else 1.0
        val v = nums.map { (it * scale).toInt() }
        val x0 = CoverMotion.scaleBox(minOf(v[0], v[2]), n)
        val x1 = CoverMotion.scaleBox(maxOf(v[0], v[2]), n)
        val y0 = CoverMotion.scaleBox(minOf(v[1], v[3]), n)
        val y1 = CoverMotion.scaleBox(maxOf(v[1], v[3]), n)
        if (x1 - x0 < 2 || y1 - y0 < 2) return null
        if (!still && (x1 - x0) * (y1 - y0) > n * n * 9 / 10 && rule !in WHOLE_OK) return null // "everything moves": no
        return CoverMotion.Part(rule, x0, y0, x1, y1, what = what, still = still)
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
