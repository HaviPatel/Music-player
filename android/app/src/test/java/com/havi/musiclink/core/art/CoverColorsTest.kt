package com.havi.musiclink.core.art

import com.havi.musiclink.core.protocol.CoverColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverColorsTest {
    private fun hue(rgb: Int) = CoverColorPicker.rgbToHls(rgb)[0] * 360

    /** A 64 x 64 "cover": rows from [top] to [bottom], plus optional spots. */
    private fun cover(top: Int, bottom: Int, spots: List<Pair<Int, Int>> = emptyList()): IntArray {
        val px = IntArray(64 * 64)
        for (y in 0 until 64) {
            val t = y / 63.0
            fun ch(sh: Int) = ((top shr sh and 0xFF) * (1 - t) + (bottom shr sh and 0xFF) * t).toInt()
            for (x in 0 until 64) px[y * 64 + x] = (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
        for ((rgb, n) in spots) for (i in 0 until n) px[i * 7 % px.size] = (0xFF shl 24) or rgb
        return px
    }

    @Test
    fun aWarmCoverGivesAWarmGlow() {
        val c = CoverColorPicker.pick(cover(0xFF5E3A, 0xFFC93C))
        assertTrue(c.hasColors)
        assertTrue("orange-ish, got ${hue(c.main)}", hue(c.main) in 10.0..50.0)
        // bright enough to glow on black
        val l = CoverColorPicker.rgbToHls(c.main)[1]
        assertTrue("lightness $l", l in 0.5..0.8)
    }

    @Test
    fun aDarkNeonCoverPicksItsLightsNotTheNight() {
        val c = CoverColorPicker.pick(cover(0x0B0B2A, 0x0B0B2A, listOf(0x23F0FF to 900, 0xFF2BD6 to 500)))
        assertTrue(c.hasColors)
        assertTrue("cyan, got ${hue(c.main)}", hue(c.main) in 170.0..200.0)
        assertTrue("magenta, got ${hue(c.second)}", hue(c.second) in 290.0..330.0)
    }

    @Test
    fun blackAndWhiteHasNoColor() {
        assertEquals(CoverColors.NONE, CoverColorPicker.pick(cover(0xE1E1E1, 0x191919)))
        assertEquals(CoverColors.NONE, CoverColorPicker.pick(IntArray(16))) // all transparent
    }

    @Test
    fun deepBlueIsLiftedSoItDoesntLookDim() {
        val c = CoverColorPicker.pick(cover(0x00106A, 0x001A9C))
        val rgb = c.main
        val lum = 0.2126 * (rgb shr 16 and 0xFF) / 255 + 0.7152 * (rgb shr 8 and 0xFF) / 255 + 0.0722 * (rgb and 0xFF) / 255
        assertTrue("luminance $lum", lum >= 0.35)
    }
}
