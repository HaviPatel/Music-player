package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LyricsAiClientTest {
    private val key = "sk-or-v1-0123456789abcdef0123456789abcdef"
    private val song = LyricsBody(
        synced = true,
        lines = listOf(LyricLine(0, "तेरे बिना जिया जाए ना"), LyricLine(1000, "Chalo sab milke naacho")),
    )
    private val prepared = Romanizer.prepare(song) { _, _ -> "tere bina jiya jae na" } // (ICU faked)

    private fun ok(content: String) = LyricsAiClient.Response(
        200,
        """{"choices":[{"message":{"content":${LyricsAi.json(content)}},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":5}}""",
    )

    private class Fake(vararg responses: Any) : LyricsAiClient.Transport {
        val queue = ArrayDeque(responses.toList())
        val requests = ArrayList<Pair<String, String>>()
        override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): LyricsAiClient.Response {
            requests += url to body
            assertEquals("Bearer sk-or-v1-0123456789abcdef0123456789abcdef", headers["Authorization"])
            return when (val r = queue.removeFirst()) {
                is IOException -> throw r
                else -> r as LyricsAiClient.Response
            }
        }
    }

    private fun improve(fake: Fake, k: String = key) = LyricsAiClient(fake).improve(song, prepared, "T", "A", k)

    @Test
    fun improvesASong() {
        val fake = Fake(ok("1|sad|tere bina jiya jaye na\n2|party|"))
        val out = improve(fake) as LyricsAiClient.Outcome.Done
        assertEquals("https://openrouter.ai/api/v1/chat/completions", fake.requests.single().first)
        assertEquals(listOf("tere bina jiya jaye na", "Chalo sab milke naacho"), out.lyrics.lines.map { it.text })
        assertEquals(listOf(LyricMoods.SAD, LyricMoods.PARTY), out.lyrics.lines.map { it.mood })
        assertEquals(1, out.stats.requests)
        assertEquals(1, out.stats.romanized)
        assertEquals("nvidia/nemotron-3-ultra-550b-a55b:free", out.stats.model)
    }

    @Test
    fun noKeyNoRequest() {
        val fake = Fake()
        val out = improve(fake, "hello") as LyricsAiClient.Outcome.Failed
        assertEquals(LyricsAiClient.Failure.NO_KEY, out.kind)
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun badKeyAndNoCreditStopAtOnce() {
        val bad = improve(Fake(LyricsAiClient.Response(401, """{"error":{"code":401,"message":"No auth credentials found"}}"""))) as LyricsAiClient.Outcome.Failed
        assertEquals(LyricsAiClient.Failure.BAD_KEY, bad.kind)
        assertEquals("No auth credentials found", bad.message)
        val broke = improve(Fake(LyricsAiClient.Response(402, "{}"))) as LyricsAiClient.Outcome.Failed
        assertEquals(LyricsAiClient.Failure.NO_CREDIT, broke.kind)
    }

    @Test
    fun rateLimitWithoutRetryAfterPausesForMinutes() {
        val fake = Fake(LyricsAiClient.Response(429, """{"error":{"code":429,"message":"free-models-per-day"}}"""))
        val out = improve(fake) as LyricsAiClient.Outcome.Failed
        assertEquals(LyricsAiClient.Failure.RATE_LIMITED, out.kind)
        assertEquals(1, fake.requests.size)
        assertTrue(out.retryAfterMs >= LyricsAiClient.RATE_LIMIT_PAUSE_MS)
    }

    @Test
    fun serverTroubleIsRetriedOnce() {
        val fake = Fake(LyricsAiClient.Response(502, "bad gateway"), ok("1|sad|tere bina jiya jaye na\n2|party|"))
        assertTrue(improve(fake) is LyricsAiClient.Outcome.Done)
        assertEquals(2, fake.requests.size)
        val twice = Fake(IOException("timeout"), IOException("timeout"))
        val out = improve(twice) as LyricsAiClient.Outcome.Failed
        assertEquals(LyricsAiClient.Failure.UNREACHABLE, out.kind)
        assertEquals(2, twice.requests.size)
    }

    @Test
    fun tooLittleAnsweredIsABadAnswer() {
        val out = improve(Fake(ok("Sorry, I can't help with that."))) as LyricsAiClient.Outcome.Failed
        assertEquals(LyricsAiClient.Failure.BAD_ANSWER, out.kind)
    }
}
