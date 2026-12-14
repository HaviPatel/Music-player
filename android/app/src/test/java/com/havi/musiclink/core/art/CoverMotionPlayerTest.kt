package com.havi.musiclink.core.art

import com.havi.musiclink.core.protocol.MotionRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Moving covers on the phone: the display's rules on the cover's own pixels. */
class CoverMotionPlayerTest {
    private val n = 100

    private fun cover(): IntArray = IntArray(n * n) { i ->
        val x = i % n
        val y = i / n
        (0xFF shl 24) or ((x * 2) shl 16) or ((y * 2) shl 8) or 0x40
    }

    @Test
    fun spinMovesOnlyItsCircleAndUsesTheCoversOwnPixels() {
        val base = cover()
        val regions = CoverMotion.regions(base, n, listOf(CoverMotion.Part(MotionRule.SPIN, 20, 20, 60, 60)))
        val player = CoverMotionPlayer(base, n, regions)
        assertTrue(player.patches > 0)
        val out = IntArray(n * n)
        player.render(250, out)
        val colours = base.toHashSet()
        var changed = 0
        for (i in out.indices) {
            val x = i % n
            val y = i / n
            if (out[i] != base[i]) {
                changed++
                assertTrue("only inside the wheel's box", x in 20 until 60 && y in 20 until 60)
                assertTrue("only the cover's own colours", out[i] in colours)
            }
        }
        assertTrue(changed > 100)
        assertEquals(base[0], out[0])
    }

    @Test
    fun aStillBoxStaysStillInsideRipplingWater() {
        val base = cover()
        val parts = listOf(
            CoverMotion.Part(MotionRule.RIPPLE, 0, 50, n, n, what = "made-up shiny floor"),
            CoverMotion.Part(MotionRule.PULSE, 40, 30, 60, n, what = "made-up figure", still = true),
        )
        val player = CoverMotionPlayer(base, n, CoverMotion.regions(base, n, parts))
        val out = IntArray(n * n)
        var outside = 0
        for (t in 0L until 2000L step 100) {
            player.render(t, out)
            for (i in out.indices) {
                if (out[i] == base[i]) continue
                val x = i % n
                assertTrue("the figure and a margin round it stay still", x < 40 - CoverMotion.STILL_MARGIN || x >= 60 + CoverMotion.STILL_MARGIN)
                outside++
            }
        }
        assertTrue("the rest of the floor ripples", outside > 0)
    }

    @Test
    fun twinkleChangesBrightnessOverTime() {
        val base = IntArray(n * n) { 0xFF101010.toInt() }
        for (k in 0 until 12) {
            val x = 5 + (k % 4) * 20
            val y = 5 + (k / 4) * 25
            for (yy in y until y + 3) for (xx in x until x + 3) base[yy * n + xx] = 0xFFF0E0A0.toInt()
        }
        val regions = CoverMotion.regions(base, n, listOf(CoverMotion.Part(MotionRule.TWINKLE, 0, 0, n, n)))
        val player = CoverMotionPlayer(base, n, regions)
        val a = IntArray(n * n)
        val b = IntArray(n * n)
        player.render(100, a)
        player.render(700, b)
        assertNotEquals(a.toList(), b.toList())
    }

    @Test
    fun nothingToMoveLeavesTheCoverAlone() {
        val base = cover()
        val player = CoverMotionPlayer(base, n, emptyList())
        assertEquals(0, player.patches)
        val out = IntArray(n * n)
        player.render(1234, out)
        assertEquals(base.toList(), out.toList())
    }

    @Test
    fun sineTableMatchesTheDisplay() {
        assertEquals(0, CoverMotionPlayer.sinU(0))
        assertEquals(16384, CoverMotionPlayer.sinU(64))
        assertEquals(0, CoverMotionPlayer.sinU(128))
        assertEquals(-16384, CoverMotionPlayer.sinU(192))
        assertEquals(CoverMotionPlayer.sinU(10), CoverMotionPlayer.sinU(266))
    }

    @Test
    fun aMadeUpSpaceCoverMovesEnoughToSee() {
        // A dark sky with stars, a pale figure and a planet with lights (all made up).
        val m = 360
        val rnd = java.util.Random(4)
        fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        val px = IntArray(m * m) { i -> rgb(10, 40 + i / m / 12, 50 + i / m / 10) }
        repeat(140) {
            val v = 150 + rnd.nextInt(100)
            px[rnd.nextInt(m) + rnd.nextInt(m) * m] = rgb(v, v, v)
        }
        for (y in 90 until 200) for (x in 60 until 130) {
            if ((x - 95) * (x - 95) / 1225.0 + (y - 145) * (y - 145) / 3025.0 < 1) {
                val v = 170 + (x * 7 + y * 3) % 60
                px[y * m + x] = rgb(v, v, v + 10)
            }
        }
        for (y in 200 until 350) for (x in 190 until 340) {
            val dx = x - 265
            val dy = y - 275
            if (dx * dx + dy * dy < 70 * 70) {
                px[y * m + x] = if ((x / 9 + y / 7) % 3 == 0) rgb(40, 90, 60) else rgb(20, 50, 110)
                if ((x * 31 + y * 17) % 23 == 0) px[y * m + x] = rgb(255, 220, 140)
            }
        }
        val parts = listOf(
            CoverMotion.Part(MotionRule.TWINKLE, 0, 0, m, m, what = "stars"),
            CoverMotion.Part(MotionRule.DRIFT, 55, 85, 135, 205, what = "figure"),
            CoverMotion.Part(MotionRule.SPIN, 195, 205, 335, 345, what = "planet"),
        )
        val player = CoverMotionPlayer(px, m, CoverMotion.regions(px, m, parts))
        val out = IntArray(m * m)
        player.render(1000, out)
        fun luma(c: Int) = ((c shr 16 and 255) * 2 + (c shr 8 and 255) * 5 + (c and 255)) / 8
        val clearlyChanged = out.indices.count { kotlin.math.abs(luma(out[it]) - luma(px[it])) > 25 }
        assertTrue("$clearlyChanged pixels clearly changed", clearlyChanged > m * m / 50)
    }
}
