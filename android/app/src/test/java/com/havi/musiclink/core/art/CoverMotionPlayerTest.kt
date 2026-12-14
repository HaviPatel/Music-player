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
}
