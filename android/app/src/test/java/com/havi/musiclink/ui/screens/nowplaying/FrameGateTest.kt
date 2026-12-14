package com.havi.musiclink.ui.screens.nowplaying

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The moving cover's frame pacing: frames must actually come (the 1.2.153 to 1.2.159 bug: none did). */
class FrameGateTest {
    @Test
    fun theFirstFrameIsDueAndThenAboutThirtyASecond() {
        val gate = FrameGate(33)
        val start = 1_234_567_890L // a real frame clock is far from 0
        assertTrue(gate.due(start))
        assertFalse(gate.due(start + 16))
        assertTrue(gate.due(start + 33))
        var frames = 0
        var t = start + 33
        repeat(60) { // one second of 60 Hz frames
            t += 16
            if (gate.due(t)) frames++
        }
        assertTrue("$frames frames in a second", frames in 25..32)
    }

    @Test
    fun theOldGateNeverLetAFrameThrough() {
        // what 1.2.153 did: last = Long.MIN_VALUE, then now - last >= 33
        val now = 1_234_567_890L
        assertFalse(now - Long.MIN_VALUE >= 33)
        assertEquals(true, FrameGate(33).due(now))
    }
}
