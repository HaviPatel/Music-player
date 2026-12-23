package com.havi.musiclink.core.art

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiveCoverTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun inputIsNormalisedChannelsFirst() {
        val side = 2
        val argb = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFF000000.toInt())
        val x = DepthMap.input(argb, side)
        assertEquals(12, x.size)
        assertEquals((1f - 0.485f) / 0.229f, x[0], 1e-5f) // red plane, first pixel
        assertEquals((0f - 0.456f) / 0.224f, x[4], 1e-5f) // green plane, first pixel
        assertEquals((1f - 0.456f) / 0.224f, x[5], 1e-5f) // green plane, second pixel
        assertEquals((1f - 0.406f) / 0.225f, x[10], 1e-5f) // blue plane, third pixel
    }

    @Test
    fun finishStretchesAndKeepsNearBright() {
        // a near square (big values) in the middle of a far background
        val w = 40
        val raw = FloatArray(w * w) { i -> if (i % w in 15..25 && i / w in 15..25) 9f else 1f }
        val map = DepthMap.finish(raw, w, w)
        assertEquals(DepthMap.SIZE * DepthMap.SIZE, map.size)
        val centre = map[(DepthMap.SIZE / 2) * DepthMap.SIZE + DepthMap.SIZE / 2].toInt() and 0xFF
        val corner = map[0].toInt() and 0xFF
        assertTrue("near is bright: $centre", centre > 230)
        assertTrue("far is dark: $corner", corner < 20)
    }

    @Test
    fun flatOrBrokenDepthIsMidGrey() {
        val flat = DepthMap.finish(FloatArray(16) { 3f }, 4, 4)
        assertTrue(flat.all { (it.toInt() and 0xFF) == 128 })
        val nan = DepthMap.finish(FloatArray(16) { Float.NaN }, 4, 4)
        assertTrue(nan.all { (it.toInt() and 0xFF) == 128 })
    }

    @Test
    fun brokenNumbersFromTheModelDontCrash() {
        // a few NaN / infinite spots among good values: they count as far, the rest still maps
        val w = 20
        val raw = FloatArray(w * w) { i -> if (i % w >= 10) 5f else 1f }
        raw[3] = Float.NaN
        raw[50] = Float.POSITIVE_INFINITY
        raw[77] = Float.NEGATIVE_INFINITY
        val map = DepthMap.finish(raw, w, w)
        val right = map[(DepthMap.SIZE / 2) * DepthMap.SIZE + DepthMap.SIZE - 1].toInt() and 0xFF
        val left = map[(DepthMap.SIZE / 2) * DepthMap.SIZE].toInt() and 0xFF
        assertTrue("near side bright: $right", right > 200)
        assertTrue("far side dark: $left", left < 60)
        // mostly broken: flat
        val broken = FloatArray(16) { if (it < 12) Float.NaN else 2f }
        assertTrue(DepthMap.finish(broken, 4, 4).all { (it.toInt() and 0xFF) == 128 })
    }

    @Test
    fun keyIgnoresTinyColourChanges() {
        val a = IntArray(DepthMap.KEY_SIDE * DepthMap.KEY_SIDE) { 0xFF102030.toInt() + it }
        val b = IntArray(a.size) { a[it] xor 0x00010101 } // re-encoded: the lowest bits differ
        val c = IntArray(a.size) { a[it] xor 0x00800000 } // another cover
        assertEquals(DepthMap.key(a), DepthMap.key(b))
        assertNotEquals(DepthMap.key(a), DepthMap.key(c))
    }

    @Test
    fun beatLocksToTheSongPosition() {
        assertEquals(1f, LiveCoverBeat.pulse(0, 120.0, 0.0), 1e-6f)
        assertEquals(1f, LiveCoverBeat.pulse(500, 120.0, 0.0), 1e-4f) // the next beat at 120 BPM
        assertEquals(0.125f, LiveCoverBeat.pulse(250, 120.0, 0.0), 1e-4f) // half way: (1 - 0.5)^3
        assertEquals(1f, LiveCoverBeat.pulse(800, 150.0, 0.0), 1e-4f) // fast songs: every other beat
        val breath = LiveCoverBeat.pulse(12_345, 0.0, 1.0)
        assertTrue(breath in 0.1f..0.4f) // no tempo: a slow breath, never a fake beat
    }

    @Test
    fun cacheRoundTripAndEviction() {
        val dir = tmp.newFolder("depth_maps")
        val cache = DepthMapCache(dir)
        val map = ByteArray(DepthMap.SIZE * DepthMap.SIZE) { (it / DepthMap.SIZE).toByte() }
        cache.write("abc", map)
        assertArrayEquals(map, cache.read("abc"))
        assertNull(cache.read("nope"))
        dir.resolve("bad.depth").writeText("junk")
        assertNull(cache.read("bad"))

        val entries = listOf(
            DepthMapCache.Entry("old", 40, 1),
            DepthMapCache.Entry("mid", 40, 2),
            DepthMapCache.Entry("new", 40, 3),
        )
        assertEquals(listOf("old", "mid"), DepthMapCache.toEvict(entries, 50))
        assertEquals(emptyList<String>(), DepthMapCache.toEvict(entries, 120))
    }
}
