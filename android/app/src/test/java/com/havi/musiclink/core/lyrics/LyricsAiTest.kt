package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsAiTest {
    private fun body(vararg lines: String) = LyricsBody(synced = true, lines = lines.mapIndexed { i, t -> LyricLine(i * 1000L, t) })

    private val song = body(
        "तेरी यादों में खोया हूँ", // 0
        "Chalo sab milke naacho", // 1
        "", // 2: a gap
        "तेरी यादों में खोया हूँ", // 3: the chorus again
        "میں گھر سے نکلا", // 4
    )

    @Test
    fun planAsksEachDistinctLineOnce() {
        val plan = LyricsAi.plan(song.lines)
        assertEquals(3, plan.size)
        assertEquals(listOf(0, 1, -1, 0, 2), plan.indexOf.toList())
        assertEquals(listOf(true, false, true), plan.needsRoman.toList())
        assertEquals(listOf(LyricsAi.Chunk(0, 3)), LyricsAi.chunks(plan))
    }

    @Test
    fun longSongsSplitEvenly() {
        val many = (1..200).map { LyricLine(0, "Line number $it here") }
        val chunks = LyricsAi.chunks(LyricsAi.plan(many))
        assertEquals(2, chunks.size) // 180 asked at most, in two even parts
        assertEquals(LyricsAi.Chunk(0, 90), chunks[0])
        assertEquals(LyricsAi.Chunk(90, 90), chunks[1])
    }

    @Test
    fun requestHasThePromptTheLinesAndThinkingOff() {
        val plan = LyricsAi.plan(song.lines)
        val or = LyricsAi.requestBody(LyricsAi.Provider.OPENROUTER, LyricsAi.model(LyricsAi.Provider.OPENROUTER, true), plan, LyricsAi.chunks(plan)[0], "Song \"A\"", "Me")
        assertTrue(or.contains("\"model\":\"nvidia/nemotron-3-ultra-550b-a55b:free\""))
        assertTrue(or.contains("\"reasoning\":{\"enabled\":false}"))
        assertTrue(or.contains("Song: Song \\\"A\\\" by Me\\n\\n1. तेरी यादों में खोया हूँ\\n2. Chalo sab milke naacho\\n3. میں گھر سے نکلا\\n"))
        val nv = LyricsAi.requestBody(LyricsAi.Provider.NVIDIA, LyricsAi.model(LyricsAi.Provider.NVIDIA, true), plan, LyricsAi.chunks(plan)[0], "", "")
        assertTrue(nv.contains("\"model\":\"nvidia/nemotron-3-ultra-550b-a55b\""))
        assertTrue(nv.contains("\"chat_template_kwargs\":{\"enable_thinking\":false}"))
        // the request is valid JSON
        val parsed = MiniJson.parse(or) as Map<*, *>
        assertEquals(2, (parsed["messages"] as List<*>).size)
    }

    @Test
    fun keys() {
        assertEquals(LyricsAi.Provider.OPENROUTER, LyricsAi.providerFor(" sk-or-v1-abcdef0123456789abcdef "))
        assertEquals(LyricsAi.Provider.NVIDIA, LyricsAi.providerFor("nvapi-abcdef0123456789abcdef"))
        assertNull(LyricsAi.providerFor("sk-ant-123"))
        assertTrue(LyricsAi.looksLikeKey("sk-or-v1-abcdef0123456789abcdef"))
        assertFalse(LyricsAi.looksLikeKey("sk-or-v1-abc def0123456789abcdef"))
        assertFalse(LyricsAi.looksLikeKey("sk-or-1"))
        assertEquals("sk-or-v1-a…cdef", LyricsAi.maskKey("sk-or-v1-abcdef0123456789abcdef"))
    }

    @Test
    fun parsesForgivingly() {
        val plan = LyricsAi.plan(song.lines)
        val chunk = LyricsAi.chunks(plan)[0]
        val answer = LyricsAi.Answer(plan.size)
        val text = """
            <think>let me see</think>
            ```
            **1|Sad|teri yaadon mein khoya hoon**
            2 | party |
            3. | none | "main ghar se nikla"
            4|love|out of range
            ```
        """.trimIndent()
        assertEquals(3, LyricsAi.parse(text, plan, chunk, answer))
        assertEquals(listOf(LyricMoods.SAD, LyricMoods.PARTY, LyricMoods.NONE), answer.moods.toList())
        assertEquals(listOf("teri yaadon mein khoya hoon", null, "main ghar se nikla"), answer.romans.toList())
    }

    @Test
    fun readsTheEnergyDigit() {
        val plan = LyricsAi.plan(song.lines)
        val chunk = LyricsAi.chunks(plan)[0]
        val answer = LyricsAi.Answer(plan.size)
        // the new four fields, a name for the digit, and an old three-field answer
        LyricsAi.parse("1|sad|1|teri yaadon mein khoya hoon\n2|party| peak |\n3|none|main ghar se nikla", plan, chunk, answer)
        assertEquals(listOf(SongEnergy.STEADY, SongEnergy.PEAK, -1), answer.energies.toList())
        assertEquals(listOf("teri yaadon mein khoya hoon", null, "main ghar se nikla"), answer.romans.toList())
        // the romanization left out entirely: the lone field is the digit
        val b = LyricsAi.Answer(plan.size)
        LyricsAi.parse("1|love|2\n2|happy|x|", plan, chunk, b)
        assertEquals(SongEnergy.BUILDING, b.energies[0])
        assertNull(b.romans[0])
        assertEquals(-1, b.energies[1]) // not a level
        assertEquals(LyricMoods.HAPPY, b.moods[1])
    }

    @Test
    fun mergeKeepsTheEnergyForEveryCopyOfALine() {
        val prepared = Romanizer.prepare(song) { _, _ -> null }
        val plan = LyricsAi.plan(song.lines)
        val answer = LyricsAi.Answer(plan.size)
        LyricsAi.parse("1|sad|3|teri yaadon mein khoya hoon\n2|party|0|\n3|none|1|main ghar se nikla", plan, LyricsAi.chunks(plan)[0], answer)
        val merged = LyricsAi.merge(song, prepared, plan, answer)
        assertEquals(listOf(3, 0, -1, 3, 1), merged.lines.map { it.energy })
    }

    @Test
    fun energyNames() {
        assertEquals(SongEnergy.PEAK, LyricsAi.energyOf("Chorus"))
        assertEquals(SongEnergy.CALM, LyricsAi.energyOf(" 0 "))
        assertNull(LyricsAi.energyOf("4"))
        assertNull(LyricsAi.energyOf(""))
    }

    @Test
    fun unknownFeelingsAndBadRomanizationsAreSkipped() {
        val plan = LyricsAi.plan(song.lines)
        val chunk = LyricsAi.chunks(plan)[0]
        val answer = LyricsAi.Answer(plan.size)
        LyricsAi.parse("1|bittersweet|teri yaadon\n2|party|\n3|none|میں گھر", plan, chunk, answer)
        assertEquals(-1, answer.moods[0]) // an unknown feeling: no answer
        assertEquals(LyricMoods.NONE, answer.moods[2])
        assertNull(answer.romans[2]) // still Urdu letters: not a romanization
        assertEquals(LyricMoods.PARTY, answer.moods[1])
        // a later line with the same number fills a gap the first left, but never overwrites
        LyricsAi.parse("1|sad|teri yaadon mein\n2|sad|", plan, chunk, answer)
        assertEquals(LyricMoods.SAD, answer.moods[0])
        assertEquals(LyricMoods.PARTY, answer.moods[1])
    }

    @Test
    fun romanizationMustBePlausible() {
        assertEquals("tere bina", LyricsAi.acceptRoman("तेरे बिना", " “tere  bina” "))
        assertNull(LyricsAi.acceptRoman("तेरे बिना जिया जाए ना", "t")) // far too short
        assertNull(LyricsAi.acceptRoman("तेरे बिना", "tere bina ".repeat(10))) // far too long
        assertNull(LyricsAi.acceptRoman("तेरे बिना", ""))
    }

    @Test
    fun synonyms() {
        assertEquals(LyricMoods.LOVE, LyricsAi.moodOf("Romantic"))
        assertEquals(LyricMoods.NONE, LyricsAi.moodOf(""))
        assertNull(LyricsAi.moodOf("nostalgic"))
    }

    @Test
    fun mergeFillsGapsFromTheWordListVersion() {
        val prepared = Romanizer.prepare(song) { _, _ -> "teri yaadom mem khoya hum" } // (ICU faked)
        val plan = LyricsAi.plan(song.lines)
        val answer = LyricsAi.Answer(plan.size)
        answer.moods[0] = LyricMoods.SAD
        answer.romans[0] = "teri yaadon mein khoya hoon"
        // line 1 (Latin): no answer, keeps its word-list feeling; line 4 (Urdu): feeling but no romanization
        answer.moods[2] = LyricMoods.NONE
        val merged = LyricsAi.merge(song, prepared, plan, answer)
        assertEquals(5, merged.lines.size)
        assertEquals("teri yaadon mein khoya hoon", merged.lines[0].text)
        assertEquals("teri yaadon mein khoya hoon", merged.lines[3].text) // the chorus too
        assertEquals(LyricMoods.SAD, merged.lines[3].mood)
        assertEquals(prepared.lines[1], merged.lines[1])
        assertEquals("", merged.lines[2].text)
        assertEquals(UrduRoman.romanize("میں گھر سے نکلا"), merged.lines[4].text) // today's romanization
        assertEquals(1000L, merged.lines[1].startMs)
        assertTrue(merged.converted)
    }

    @Test
    fun mergeRescuesLyricsTheDeviceCouldNotDraw() {
        val punjabi = body("ਤੇਰੇ ਨਾਲ ਨੱਚਣਾ ਸਾਰੀ ਰਾਤ", "ਢੋਲ ਵੱਜਦਾ")
        val prepared = Romanizer.prepare(punjabi) { _, _ -> null }
        assertFalse(prepared.found) // Gurmukhi: nothing drawable today
        val plan = LyricsAi.plan(punjabi.lines)
        val answer = LyricsAi.Answer(plan.size)
        LyricsAi.parse("1|party|tere naal nachna saari raat\n2|party|dhol vajda", plan, LyricsAi.chunks(plan)[0], answer)
        val merged = LyricsAi.merge(punjabi, prepared, plan, answer)
        assertEquals(listOf("tere naal nachna saari raat", "dhol vajda"), merged.lines.map { it.text })
        assertEquals(listOf(LyricMoods.PARTY, LyricMoods.PARTY), merged.lines.map { it.mood })
    }

    @Test
    fun goodEnoughNeedsMostLines() {
        val plan = LyricsAi.plan(body("a b", "c d", "e f", "g h", "i j").lines)
        val answer = LyricsAi.Answer(plan.size)
        repeat(3) { answer.moods[it] = 0 }
        assertFalse(LyricsAi.goodEnough(plan, answer))
        answer.moods[3] = 0
        assertTrue(LyricsAi.goodEnough(plan, answer))
    }

    @Test
    fun readsAnswersAndErrors() {
        val ok = LyricsAi.reply(
            """{"provider":"Nvidia","choices":[{"message":{"role":"assistant","content":"1|sad|"},"finish_reason":"stop"}],"usage":{"prompt_tokens":600,"completion_tokens":40}}""",
        )!!
        assertEquals("1|sad|", ok.content)
        assertEquals(600, ok.promptTokens)
        assertEquals("Nvidia", ok.servedBy)
        val err = LyricsAi.reply("""{"error":{"code":429,"message":"Rate limit exceeded: free-models-per-day"}}""")!!
        assertEquals("Rate limit exceeded: free-models-per-day", err.error)
        assertNull(err.content)
        assertNull(LyricsAi.reply("<html>bad gateway</html>"))
        assertNull(LyricsAi.reply("""{"id":"x"}"""))
    }
}
