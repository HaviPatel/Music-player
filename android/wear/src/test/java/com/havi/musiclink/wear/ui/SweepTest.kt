package com.havi.musiclink.wear.ui

import com.havi.musiclink.wear.Line
import com.havi.musiclink.wear.splitInts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SweepTest {
    // Made-up line: "paper boats away", words at 0 / 400 / 900 ms.
    private val line = Line(10_000, "paper boats away", intArrayOf(0, 400, 900), intArrayOf(0, 6, 12))

    @Test
    fun sweepReachesEachWordAsItsSung() {
        assertEquals(0f, sungChars(line, 16, 0, 3_000), 0.01f)
        assertEquals(3f, sungChars(line, 16, 200, 3_000), 0.01f)
        assertEquals(6f, sungChars(line, 16, 400, 3_000), 0.01f)
        assertEquals(12f, sungChars(line, 16, 900, 3_000), 0.01f)
        // The last word is held 0.7 s at most.
        assertEquals(16f, sungChars(line, 16, 1_600, 3_000), 0.01f)
        assertEquals(16f, sungChars(line, 16, 10_000, 3_000), 0.01f)
    }

    @Test
    fun withoutWordTimesTheLineFillsEvenly() {
        val plain = Line(0, "humming home", IntArray(0), IntArray(0))
        assertEquals(6f, sungChars(plain, 12, 900, 2_000), 0.01f)
        assertEquals(12f, sungChars(plain, 12, 5_000, 2_000), 0.01f)
    }

    @Test
    fun splitsTheirCommaLists() {
        assertArrayEquals(intArrayOf(0, 320, 700), splitInts("0,320,700"))
        assertArrayEquals(IntArray(0), splitInts(""))
    }
}
