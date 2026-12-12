package com.havi.musiclink.core.art

import com.havi.musiclink.core.protocol.MotionRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Living covers: from rough parts to the exact pixels that move (PROTOCOL §18). */
class CoverMotionTest {
    private val n = 100

    private fun cover(fill: Int = 0xFF202020.toInt(), paint: (IntArray) -> Unit = {}): IntArray =
        IntArray(n * n) { fill }.also(paint)

    private fun rect(a: IntArray, x0: Int, y0: Int, x1: Int, y1: Int, c: Int) {
        for (y in y0 until y1) for (x in x0 until x1) a[y * n + x] = c
    }

    @Test
    fun spinIsTheCircleInItsBox() {
        val regions = CoverMotion.regions(cover(), n, listOf(CoverMotion.Part(MotionRule.SPIN, 10, 10, 50, 50)))
        assertEquals(1, regions.size)
        val r = regions.single()
        assertEquals(MotionRule.SPIN, r.rule)
        assertEquals(CoverMotion.usualSpeed(MotionRule.SPIN), r.speed)
        val p = r.patches.single()
        assertTrue(p.x >= 10 && p.y >= 10 && p.x + p.w <= 50 && p.y + p.h <= 50)
        assertTrue(p.runs.isNotEmpty()) // the corners of the box stay still
    }

    @Test
    fun flickerTakesOnlyWarmBrightPixels() {
        val a = cover { rect(it, 40, 40, 60, 70, 0xFFFF8020.toInt()) } // orange flames on dark grey
        val r = CoverMotion.regions(a, n, listOf(CoverMotion.Part(MotionRule.FLICKER, 20, 20, 80, 90))).single()
        val p = r.patches.single()
        // the flames (grown a pixel), not the whole box
        assertTrue(p.x in 38..40 && p.x + p.w in 60..62)
        assertTrue(p.y in 38..40 && p.y + p.h in 70..72)
    }

    @Test
    fun twinkleGetsAPatchPerLight() {
        val a = cover(0xFF101018.toInt()) {
            for (i in 0 until 10) rect(it, 5 + i * 9, 30, 8 + i * 9, 33, 0xFFFFE080.toInt())
        }
        val r = CoverMotion.regions(a, n, listOf(CoverMotion.Part(MotionRule.TWINKLE, 0, 0, n, n))).single()
        assertEquals(10, r.patches.size)
    }

    @Test
    fun aPixelMovesOneWayOnly() {
        val regions = CoverMotion.regions(
            cover(), n,
            listOf(CoverMotion.Part(MotionRule.RIPPLE, 0, 50, 100, 100), CoverMotion.Part(MotionRule.SPIN, 40, 40, 80, 80)),
        )
        val ripple = regions.first { it.rule == MotionRule.RIPPLE }.patches.single()
        assertEquals(50, ripple.y)
        // the wheel only keeps its part above the water
        val spin = regions.first { it.rule == MotionRule.SPIN }.patches.single()
        assertTrue(spin.y + spin.h <= 50)
    }

    @Test
    fun tinyOrOutsidePartsAreDropped() {
        val parts = listOf(CoverMotion.Part(MotionRule.SPIN, 10, 10, 11, 40), CoverMotion.Part(MotionRule.SPIN, 200, 200, 300, 300))
        assertTrue(CoverMotion.regions(cover(), n, parts).isEmpty())
    }

    @Test
    fun fallbackOnlyForANightOfLights() {
        val night = cover(0xFF0A0A14.toInt()) {
            for (i in 0 until 12) rect(it, 4 + (i % 6) * 15, 20 + (i / 6) * 30, 7 + (i % 6) * 15, 23 + (i / 6) * 30, 0xFFFFFFC0.toInt())
        }
        assertEquals(listOf(MotionRule.TWINKLE), CoverMotion.fallback(night, n).map { it.rule })
        assertTrue(CoverMotion.fallback(cover(0xFFC0C0C0.toInt()), n).isEmpty()) // a light cover
        assertTrue(CoverMotion.fallback(cover(), n).isEmpty()) // dark with no lights
    }
}
