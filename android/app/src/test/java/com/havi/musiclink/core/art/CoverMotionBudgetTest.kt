package com.havi.musiclink.core.art

import com.havi.musiclink.core.art.CoverMotionAi.Service
import com.havi.musiclink.core.protocol.MotionRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime
import java.time.ZoneId

/** Daily allowances per AI service, and the saved answer per cover. */
class CoverMotionBudgetTest {
    private val store = HashMap<String, String>()
    private var clock = ZonedDateTime.of(2026, 12, 12, 10, 0, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
    private val budget = CoverMotionBudget({ store[it] }, { k, v -> store[k] = v }, { clock })

    @Test
    fun dailyAllowanceAndGap() {
        val limits = CoverMotionBudget.limitsFor(Service.OPENROUTER, free = true)
        repeat(limits.perDay) {
            assertTrue(budget.canAsk(Service.OPENROUTER, limits))
            budget.spend(Service.OPENROUTER, limits)
            assertFalse(budget.canAsk(Service.OPENROUTER, limits)) // too soon after the last one
            clock += limits.minGapMs
        }
        assertFalse(budget.canAsk(Service.OPENROUTER, limits)) // today's share is used
        assertTrue(budget.canAsk(Service.GEMINI, CoverMotionBudget.limitsFor(Service.GEMINI, true))) // its own count
        clock += 24 * 3_600_000L // a new day (UTC)
        assertTrue(budget.canAsk(Service.OPENROUTER, limits))
        assertEquals(0, budget.usedToday(Service.OPENROUTER, limits))
    }

    @Test
    fun geminiDayIsPacific() {
        val limits = CoverMotionBudget.limitsFor(Service.GEMINI, free = true)
        // 07:30 UTC on the 13th is still the 12th in California
        clock = ZonedDateTime.of(2026, 12, 13, 7, 30, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        budget.spend(Service.GEMINI, limits)
        clock += 20 * 60_000L // 07:50 UTC: still the 12th there
        assertEquals(1, budget.usedToday(Service.GEMINI, limits))
        clock += 20 * 60_000L // 08:10 UTC: midnight has passed in California
        assertEquals(0, budget.usedToday(Service.GEMINI, limits))
    }

    @Test
    fun pauseAfterARefusal() {
        val limits = CoverMotionBudget.limitsFor(Service.NVIDIA, free = false)
        budget.pause(Service.NVIDIA, limits, 60_000)
        assertFalse(budget.canAsk(Service.NVIDIA, limits))
        clock += 60_000
        assertTrue(budget.canAsk(Service.NVIDIA, limits))
    }

    @Test
    fun savedAnswerRoundTrip() {
        val saved = CoverMotionFile.Saved(
            220, "Super VL 3.5",
            listOf(CoverMotion.Part(MotionRule.SPIN, 22, 132, 62, 176, what = "front wheel"), CoverMotion.Part(MotionRule.FLICKER, 1, 2, 30, 40, 0, 25), CoverMotion.Part(MotionRule.PULSE, 50, 60, 90, 210, what = "made-up dancer", still = true)),
        )
        val back = CoverMotionFile.decode(CoverMotionFile.encode(saved))!!
        assertEquals(220, back.n)
        assertEquals("Super VL 3.5", back.source)
        assertEquals(saved.parts, back.parts)
        // "nothing moves" is an answer too
        assertEquals(emptyList<CoverMotion.Part>(), CoverMotionFile.decode(CoverMotionFile.encode(CoverMotionFile.Saved(220, "Gemini", emptyList())))!!.parts)
        // an answer from an older prompt is asked again
        assertNull(CoverMotionFile.decode(listOf("cover-motion 0 220 Gemini")))
        assertNull(CoverMotionFile.decode(listOf("something else")))
        assertNull(CoverMotionFile.decode(listOf("cover-motion ${CoverMotionAi.PROMPT_VERSION} 220 x", "teleport 1 2 3 4 0 0")))
    }
}
