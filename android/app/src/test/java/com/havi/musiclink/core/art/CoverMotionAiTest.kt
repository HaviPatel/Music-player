package com.havi.musiclink.core.art

import com.havi.musiclink.core.lyrics.LyricsAi
import com.havi.musiclink.core.lyrics.LyricsAiClient
import com.havi.musiclink.core.protocol.MotionRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The vision model's answer about which parts of a cover move (made-up covers and answers). */
class CoverMotionAiTest {
    private val n = 220

    @Test
    fun linesBecomeParts() {
        val parts = CoverMotionAi.parse(
            """
            spin|100,600,280,800|front wheel
            2. Spin | 700,600,880,800 | back wheel
            flames: 400,100,600,500
            nonsense line
            """.trimIndent(),
            n,
        )!!
        assertEquals(listOf(MotionRule.SPIN, MotionRule.SPIN, MotionRule.FLICKER), parts.map { it.rule })
        assertEquals(CoverMotion.Part(MotionRule.SPIN, 22, 132, 62, 176, what = "front wheel"), parts[0])
        assertEquals("back wheel", parts[1].what)
    }

    @Test
    fun noneMeansNothingMoves() {
        assertEquals(emptyList<CoverMotion.Part>(), CoverMotionAi.parse("NONE", n))
        assertEquals(emptyList<CoverMotion.Part>(), CoverMotionAi.parse("  none. ", n))
        assertNull(CoverMotionAi.parse("I can't tell.", n))
        assertNull(CoverMotionAi.parse("", n))
    }

    @Test
    fun jsonAndFractionsWork() {
        val parts = CoverMotionAi.parse(
            "```json\n{\"parts\":[{\"move\":\"glow\",\"box\":[0.1,0.1,0.3,0.3],\"what\":\"moon\"},{\"rule\":\"teleport\",\"box\":[1,2,3,4]}]}\n```",
            n,
        )!!
        assertEquals(1, parts.size)
        assertEquals(MotionRule.PULSE, parts[0].rule)
        assertEquals(22, parts[0].x0)
        assertEquals(66, parts[0].x1)
    }

    @Test
    fun wholeCoverOnlyForSpreadOutThings() {
        assertNull(CoverMotionAi.parse("spin|0,0,1000,1000|everything", n))
        assertEquals(MotionRule.TWINKLE, CoverMotionAi.parse("twinkle|0,0,1000,1000|stars", n)!!.single().rule)
    }

    @Test
    fun requestAsksWithoutThinking() {
        val or = CoverMotionAi.requestBody(LyricsAi.Provider.OPENROUTER, CoverMotionAi.OPENROUTER_MODEL + ":free", byteArrayOf(1, 2, 3))
        assertTrue(or.contains("\"model\":\"nvidia/nemotron-3.5-super-vl:free\""))
        assertTrue(or.contains("data:image/jpeg;base64,AQID"))
        assertTrue(or.contains("\"reasoning\":{\"enabled\":false}"))
        val nv = CoverMotionAi.requestBody(LyricsAi.Provider.NVIDIA, CoverMotionAi.NVIDIA_MODEL, byteArrayOf(1))
        assertTrue(nv.contains("\"enable_thinking\":false"))
        assertFalse(nv.contains("reasoning"))
    }

    @Test
    fun askReadsTheReply() {
        var sentTo = ""
        val transport = LyricsAiClient.Transport { url, _, _, _ ->
            sentTo = url
            LyricsAiClient.Response(200, "{\"choices\":[{\"message\":{\"content\":\"blink|480,40,520,80|beacon\"}}]}")
        }
        val outcome = CoverMotionAi.ask(transport, KEY, free = true, jpeg = byteArrayOf(1), n = n)
        assertTrue(outcome is CoverMotionAi.Outcome.Done)
        outcome as CoverMotionAi.Outcome.Done
        assertEquals(MotionRule.BLINK, outcome.parts.single().rule)
        assertEquals(CoverMotionAi.OPENROUTER_MODEL + ":free", outcome.model)
        assertTrue(sentTo.contains("openrouter"))
    }

    @Test
    fun askFailures() {
        val refused = LyricsAiClient.Transport { _, _, _, _ -> LyricsAiClient.Response(401, "{\"error\":{\"message\":\"bad key\"}}") }
        val failed = CoverMotionAi.ask(refused, KEY, true, byteArrayOf(1), n) as CoverMotionAi.Outcome.Failed
        assertFalse(failed.retryLater)
        assertFalse(failed.why.contains(KEY))
        val offline = LyricsAiClient.Transport { _, _, _, _ -> throw IOException("offline") }
        assertTrue((CoverMotionAi.ask(offline, KEY, true, byteArrayOf(1), n) as CoverMotionAi.Outcome.Failed).retryLater)
        val noKey = CoverMotionAi.ask(refused, "", true, byteArrayOf(1), n) as CoverMotionAi.Outcome.Failed
        assertEquals("no key", noKey.why)
    }

    private companion object {
        // Made up, shaped like an OpenRouter key.
        const val KEY = "sk-or-v1-made-up-test-key"
    }
}
