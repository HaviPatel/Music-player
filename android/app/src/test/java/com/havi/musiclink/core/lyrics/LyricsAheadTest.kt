package com.havi.musiclink.core.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lyrics fetched ahead for the next song in the queue (often without its length). */
class LyricsAheadTest {
    @Test
    fun songKeyIgnoresTheLength() {
        val withLength = LyricsQuery("Blinding Lights", "The Weeknd", "After Hours", 200)
        val fromQueue = LyricsQuery(" blinding lights", "THE WEEKND", "After Hours ", 0)
        assertEquals(withLength.songKey, fromQueue.songKey)
        assertNotEquals(withLength.key, fromQueue.key)
    }

    @Test
    fun pickBestFoundKeepsTheRecordingLength() {
        val results = LrcLib.parseSearch(
            """[
            {"duration":180.0,"instrumental":false,"trackName":"Song","plainLyrics":"radio edit","syncedLyrics":"[00:01.00]radio edit"},
            {"duration":240.0,"instrumental":false,"trackName":"Song","plainLyrics":"album","syncedLyrics":null}
        ]""",
        )
        val found = LrcLib.pickBestFound(results, 0, "Song")!!
        assertEquals(180.0, found.recordSec, 0.0) // unknown length: synced first
        assertEquals(240.0, LrcLib.pickBestFound(results, 241, "Song")!!.recordSec, 0.0)
        // nothing close: another version of the same song beats no lyrics (synced first)
        assertEquals(180.0, LrcLib.pickBestFound(results, 400, "Song")!!.recordSec, 0.0)
        assertNull(LrcLib.pickBestFound(results, 400, "Other Song"))
        assertNull(LrcLib.pickBestFound(emptyList(), 0))
    }

    @Test
    fun sameRecordingAllowsTheUsualTolerance() {
        assertTrue(LrcLib.sameRecording(180.0, 183))
        assertFalse(LrcLib.sameRecording(180.0, 240)) // another version: look it up again
        assertTrue(LrcLib.sameRecording(0.0, 240))
        assertTrue(LrcLib.sameRecording(180.0, 0))
    }
}
