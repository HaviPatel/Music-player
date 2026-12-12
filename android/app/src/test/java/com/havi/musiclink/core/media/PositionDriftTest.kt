package com.havi.musiclink.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PositionDriftTest {

    @Test
    fun positionRunsOnFromItsRead() {
        assertEquals(12_000, PositionDrift.positionAt(10_000, updatedAt = 1_000, speed = 1f, now = 3_000))
        assertEquals(13_000, PositionDrift.positionAt(10_000, updatedAt = 1_000, speed = 1.5f, now = 3_000))
        // A read stamped after "now" never moves the song backwards.
        assertEquals(10_000, PositionDrift.positionAt(10_000, updatedAt = 5_000, speed = 1f, now = 3_000))
    }

    @Test
    fun theSameStoryTwiceIsNoDrift() {
        // The player re-stamped its position a second later: both copies agree on "now".
        assertFalse(PositionDrift.needsResync(10_000, 1_000, 1f, 11_000, 2_000, 1f, now = 3_000))
        // Small clock noise is ignored.
        assertFalse(PositionDrift.needsResync(10_000, 1_000, 1f, 11_100, 2_000, 1f, now = 3_000))
    }

    @Test
    fun aPlayerThatSlippedIsCaught() {
        // The player fell 400 ms behind its last callback (buffering it didn't report).
        assertTrue(PositionDrift.needsResync(10_000, 1_000, 1f, 10_600, 2_000, 1f, now = 3_000))
        // Or ran ahead.
        assertTrue(PositionDrift.needsResync(10_000, 1_000, 1f, 11_200, 2_000, 1f, now = 3_000))
    }

    @Test
    fun aReadWithoutATimestampCannotBeCompared() {
        assertFalse(PositionDrift.needsResync(10_000, 1_000, 1f, 50_000, 0, 1f, now = 3_000))
    }
}
