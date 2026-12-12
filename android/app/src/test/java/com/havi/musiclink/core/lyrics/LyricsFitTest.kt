package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// Made-up lines only (never real song lyrics).
class LyricsFitTest {

    private fun synced(vararg starts: Long) = LyricsBody(
        synced = true,
        lines = starts.mapIndexed { i, ms -> LyricLine(ms, "paper lantern number $i") },
    )

    @Test
    fun theSameRecordingIsLeftAlone() {
        val body = synced(10_000, 20_000, 170_000)
        assertSame(body, LyricsFit.fit(body, recordSec = 181.0, trackSec = 180.0))
        assertSame(body, LyricsFit.fit(body, recordSec = 178.0, trackSec = 180.0))
    }

    @Test
    fun aSpedUpVersionIsScaledExactly() {
        val body = synced(10_000, 100_000)
        val fitted = LyricsFit.fit(body, recordSec = 200.0, trackSec = 160.0, titles = listOf("Glass Harbor (sped up)", null))
        assertEquals(listOf(8_000L, 80_000L), fitted.lines.map { it.startMs })
        // The lyrics' own title can say so too.
        assertTrue(LyricsFit.plan(body, 160.0, 200.0, listOf("Glass Harbor", "Glass Harbor - Slowed + Reverb")) is LyricsFit.Plan.Scale)
    }

    @Test
    fun aShorterSongWhoseLastLinesWouldNeverShowIsScaled() {
        // Lyrics for a 240 s version, last line at 230 s; the song playing is 200 s.
        val body = synced(10_000, 120_000, 230_000)
        val plan = LyricsFit.plan(body, recordSec = 240.0, trackSec = 200.0)
        assertTrue(plan is LyricsFit.Plan.Scale)
        val fitted = LyricsFit.apply(body, plan)
        assertTrue(fitted.lines.last().startMs < 200_000 - LyricsFit.END_ROOM_MS)
    }

    @Test
    fun anotherLengthThatStillFitsIsKeptAsItIs() {
        // A longer playing song (extra ending) or a shorter one whose lines all fit: no stretching,
        // the per-song nudge fixes any offset. Never dropped either.
        val body = synced(10_000, 120_000)
        assertSame(body, LyricsFit.fit(body, recordSec = 200.0, trackSec = 230.0))
        assertSame(body, LyricsFit.fit(body, recordSec = 200.0, trackSec = 180.0))
    }

    @Test
    fun plainLyricsAreNeverTouched() {
        val plain = LyricsBody(synced = false, lines = listOf(LyricLine(LyricLine.UNSYNCED, "a kite above the river")))
        assertSame(plain, LyricsFit.fit(plain, recordSec = 300.0, trackSec = 100.0, titles = listOf("Kite (sped up)")))
    }

    @Test
    fun unknownLengthsLeaveTheLyricsAlone() {
        val body = synced(10_000)
        assertSame(body, LyricsFit.fit(body, recordSec = 0.0, trackSec = 180.0))
        assertSame(body, LyricsFit.fit(body, recordSec = 180.0, trackSec = 0.0))
    }

    @Test
    fun speedEditTitles() {
        assertTrue(LyricsFit.isSpeedEdit("Moon Ferry (Sped Up Version)"))
        assertTrue(LyricsFit.isSpeedEdit("Moon Ferry - nightcore"))
        assertTrue(LyricsFit.isSpeedEdit("Moon Ferry (super slowed)"))
        assertEquals(false, LyricsFit.isSpeedEdit("Moon Ferry (Live)"))
        assertEquals(false, LyricsFit.isSpeedEdit("Speedway Lights"))
    }

    @Test
    fun theNudgeMovesEveryTimedLineAndNeverGoesBelowZero() {
        val lines = listOf(LyricLine(300, "a"), LyricLine(5_000, "b"), LyricLine(LyricLine.UNSYNCED, "c"))
        assertEquals(listOf(800L, 5_500L, LyricLine.UNSYNCED), LyricsNudge.shift(lines, 500).map { it.startMs })
        assertEquals(listOf(0L, 4_500L, LyricLine.UNSYNCED), LyricsNudge.shift(lines, -500).map { it.startMs })
        assertSame(lines, LyricsNudge.shift(lines, 0))
    }

    @Test
    fun theNudgeIsClampedAndLabelled() {
        assertEquals(LyricsNudge.MAX_MS, LyricsNudge.clamp(99_000))
        assertEquals(-LyricsNudge.MAX_MS, LyricsNudge.clamp(-99_000))
        assertEquals("+1.5 s", LyricsNudge.label(1_500))
        assertEquals("−0.5 s", LyricsNudge.label(-500))
        assertEquals("0.0 s", LyricsNudge.label(0))
    }
}
