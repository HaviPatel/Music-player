package com.havi.musiclink.core.art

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
        val or = CoverMotionAi.requestBody(CoverMotionAi.Service.OPENROUTER, CoverMotionAi.OPENROUTER_MODEL + ":free", byteArrayOf(1, 2, 3))
        assertTrue(or.contains("\"model\":\"nvidia/nemotron-3.5-super-vl:free\""))
        assertTrue(or.contains("data:image/jpeg;base64,AQID"))
        assertTrue(or.contains("\"reasoning\":{\"enabled\":false}"))
        val nv = CoverMotionAi.requestBody(CoverMotionAi.Service.NVIDIA, CoverMotionAi.NVIDIA_MODEL, byteArrayOf(1))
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
        val outcome = CoverMotionAi.ask(transport, CoverMotionAi.Service.OPENROUTER, KEY, free = true, jpeg = byteArrayOf(1), n = n)
        assertTrue(outcome is CoverMotionAi.Outcome.Done)
        outcome as CoverMotionAi.Outcome.Done
        assertEquals(MotionRule.BLINK, outcome.parts.single().rule)
        assertEquals(CoverMotionAi.OPENROUTER_MODEL + ":free", outcome.model)
        assertTrue(sentTo.contains("openrouter"))
    }

    @Test
    fun askFailures() {
        val refused = LyricsAiClient.Transport { _, _, _, _ -> LyricsAiClient.Response(401, "{\"error\":{\"message\":\"bad key\"}}") }
        val failed = CoverMotionAi.ask(refused, CoverMotionAi.Service.OPENROUTER, KEY, true, byteArrayOf(1), n) as CoverMotionAi.Outcome.Failed
        assertFalse(failed.busy)
        assertFalse(failed.why.contains(KEY))
        val offline = LyricsAiClient.Transport { _, _, _, _ -> throw IOException("offline") }
        assertTrue((CoverMotionAi.ask(offline, CoverMotionAi.Service.OPENROUTER, KEY, true, byteArrayOf(1), n) as CoverMotionAi.Outcome.Failed).busy)
        val noKey = CoverMotionAi.ask(refused, CoverMotionAi.Service.OPENROUTER, "", true, byteArrayOf(1), n) as CoverMotionAi.Outcome.Failed
        assertEquals("no key", noKey.why)
    }

    @Test
    fun geminiBoxesComeYFirst() {
        // Gemini's own order: ymin, xmin, ymax, xmax
        val line = CoverMotionAi.parse("spin|600,100,800,280|front wheel", n, yFirst = true)!!.single()
        assertEquals(CoverMotion.Part(MotionRule.SPIN, 22, 132, 62, 176, what = "front wheel"), line)
        // JSON box_2d is always y first, whoever answers
        val json = CoverMotionAi.parse("[{\"move\":\"spin\",\"box_2d\":[600,100,800,280]}]", n)!!.single()
        assertEquals(22, json.x0)
        assertEquals(132, json.y0)
        assertEquals(62, json.x1)
        assertEquals(176, json.y1)
    }

    @Test
    fun geminiRequest() {
        val body = CoverMotionAi.requestBody(CoverMotionAi.Service.GEMINI, CoverMotionAi.GEMINI_MODEL, byteArrayOf(1))
        assertTrue(body.contains("\"inlineData\":{\"mimeType\":\"image/jpeg\""))
        assertTrue(body.contains("\"thinkingLevel\":\"low\""))
        assertTrue(body.contains("ymin,xmin,ymax,xmax"))
        for (key in listOf(GEMINI_KEY, NEW_GEMINI_KEY)) {
            var url = ""
            var headers = emptyMap<String, String>()
            val transport = LyricsAiClient.Transport { u, h, _, _ ->
                url = u
                headers = h
                LyricsAiClient.Response(200, "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"thinking\",\"thought\":true},{\"text\":\"NONE\"}]}}]}")
            }
            val done = CoverMotionAi.ask(transport, CoverMotionAi.Service.GEMINI, key, true, byteArrayOf(1), n)
            assertTrue(done is CoverMotionAi.Outcome.Done && done.parts.isEmpty())
            assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent", url)
            // the key goes in Google's own header, and only there
            assertEquals(key, headers["x-goog-api-key"])
            assertNull(headers["Authorization"])
        }
        // the AI lyrics key is no Gemini key, and the other way round
        val transport = LyricsAiClient.Transport { _, _, _, _ -> LyricsAiClient.Response(200, "{}") }
        assertEquals("no key", (CoverMotionAi.ask(transport, CoverMotionAi.Service.GEMINI, KEY, true, byteArrayOf(1), n) as CoverMotionAi.Outcome.Failed).why)
        assertEquals("no key", (CoverMotionAi.ask(transport, CoverMotionAi.Service.OPENROUTER, GEMINI_KEY, true, byteArrayOf(1), n) as CoverMotionAi.Outcome.Failed).why)
        val busy = LyricsAiClient.Transport { _, _, _, _ -> LyricsAiClient.Response(429, "{}") }
        assertTrue((CoverMotionAi.ask(busy, CoverMotionAi.Service.GEMINI, GEMINI_KEY, true, byteArrayOf(1), n) as CoverMotionAi.Outcome.Failed).busy)
        val refused = LyricsAiClient.Transport { _, _, _, _ ->
            LyricsAiClient.Response(401, "{\"error\":{\"code\":401,\"message\":\"made-up refusal\"}}")
        }
        val failed = CoverMotionAi.ask(refused, CoverMotionAi.Service.GEMINI, NEW_GEMINI_KEY, true, byteArrayOf(1), n) as CoverMotionAi.Outcome.Failed
        assertEquals("HTTP 401: made-up refusal", failed.why)
        assertFalse(failed.busy)
    }

    @Test
    fun googleKeyIsFoundWhereverItSitsOnTheClipboard() {
        assertEquals(GEMINI_KEY, CoverMotionAi.findGeminiKey(GEMINI_KEY))
        assertEquals(GEMINI_KEY, CoverMotionAi.findGeminiKey("  \"$GEMINI_KEY\"\n"))
        assertEquals(GEMINI_KEY, CoverMotionAi.findGeminiKey("GEMINI_API_KEY=$GEMINI_KEY"))
        assertEquals(GEMINI_KEY, CoverMotionAi.findGeminiKey("Your API key: $GEMINI_KEY (keep it secret)"))
        assertNull(CoverMotionAi.findGeminiKey(""))
        assertNull(CoverMotionAi.findGeminiKey(KEY))
        assertNull(CoverMotionAi.findGeminiKey("AIza-too-short"))
        // AI Studio's newer auth keys: "AQ." with dots in them
        assertTrue(CoverMotionAi.looksLikeGeminiKey(NEW_GEMINI_KEY))
        assertEquals(NEW_GEMINI_KEY, CoverMotionAi.findGeminiKey(NEW_GEMINI_KEY))
        assertEquals(NEW_GEMINI_KEY, CoverMotionAi.findGeminiKey("My key is $NEW_GEMINI_KEY."))
        assertEquals(NEW_GEMINI_KEY, CoverMotionAi.findGeminiKey("\"$NEW_GEMINI_KEY\"\n"))
        assertNull(CoverMotionAi.findGeminiKey("AQ.short"))
    }

    @Test
    fun stillLinesKeepPeopleOutOfMovingParts() {
        val parts = CoverMotionAi.parse(
            "ripple|0,700,1000,1000|made-up shiny floor\nstill|600,400,800,1000|made-up dancer",
            1000,
        )!!
        assertEquals(2, parts.size)
        assertFalse(parts[0].still)
        assertEquals(MotionRule.RIPPLE, parts[0].rule)
        assertTrue(parts[1].still)
        assertEquals(600, parts[1].x0)
        // still boxes alone move nothing
        assertNull(CoverMotionAi.parse("still|600,400,800,1000|made-up dancer", 1000))
    }

    private companion object {
        // Made up, shaped like an OpenRouter key.
        const val KEY = "sk-or-v1-made-up-test-key"
        const val GEMINI_KEY = "AIza-made-up-test-key-for-covers"
        // Made up, shaped like AI Studio's newer auth keys.
        const val NEW_GEMINI_KEY = "AQ.Ab-made-up.test-key_for-moving-covers-0123456789"
    }
}
