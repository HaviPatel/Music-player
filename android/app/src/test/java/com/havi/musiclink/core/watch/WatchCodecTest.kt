package com.havi.musiclink.core.watch

import com.havi.musiclink.core.protocol.LyricLine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchCodecTest {
    private fun cmd(verb: String, arg: String = "") = WatchCommand.parse(WatchPaths.COMMAND_PREFIX + verb, arg)

    @Test
    fun parsesEveryVerb() {
        assertEquals(WatchCommand.Toggle, cmd("toggle"))
        assertEquals(WatchCommand.Next, cmd("next"))
        assertEquals(WatchCommand.Previous, cmd("prev"))
        assertEquals(WatchCommand.Seek(61_500), cmd("seek", "61500"))
        assertEquals(WatchCommand.Volume(2), cmd("vol", "+2"))
        assertEquals(WatchCommand.Volume(-1), cmd("vol", "-1"))
        assertEquals(WatchCommand.PlayQueueItem(42), cmd("queue", "42"))
        assertEquals(WatchCommand.PlayerAction("love"), cmd("action", "love"))
        assertEquals(WatchCommand.DisplayMode("LYRICS"), cmd("mode", "LYRICS"))
        assertEquals(WatchCommand.Nudge(-500), cmd("nudge", "-500"))
        assertEquals(WatchCommand.Nudge(0), cmd("nudge", "0"))
        assertEquals(WatchCommand.TurnOffDisplay, cmd("poweroff"))
        assertEquals(WatchCommand.Sync, cmd("sync"))
    }

    @Test
    fun rejectsBadOrForeignMessages() {
        assertNull(WatchCommand.parse("/other/toggle", ""))
        assertNull(cmd("dance"))
        assertNull(cmd("seek", "-5"))
        assertNull(cmd("seek", "soon"))
        assertNull(cmd("vol", "0"))
        assertNull(cmd("action", "  "))
        assertNull(cmd("mode", ""))
    }

    @Test
    fun clampsVolumeAndNudge() {
        assertEquals(WatchCommand.Volume(WatchCommand.MAX_VOLUME_STEPS), cmd("vol", "40"))
        assertEquals(WatchCommand.Nudge(-WatchCommand.MAX_NUDGE_MS), cmd("nudge", "-90000"))
    }

    @Test
    fun wordTimesStartAtZeroAndRise() {
        // Made-up lines.
        val lines = listOf(
            LyricLine(1_000, "paper boats on a silver lake"),
            LyricLine(5_000, "humming all the way home"),
            LyricLine(9_000, ""),
        )
        val times = WatchCodec.wordTimes(lines, synced = true, durationMs = 20_000, bpm = 0.0)
        assertEquals(3, times.size)
        assertEquals(6, times[0].size)
        assertEquals(0, times[0][0])
        for (line in times.take(2)) {
            for (i in 1 until line.size) assertTrue(line[i] > line[i - 1])
            assertTrue(line.last() < 4_000)
        }
        assertEquals(0, times[2].size)
    }

    @Test
    fun wordCharsPointAtEachWord() {
        assertArrayEquals(intArrayOf(0, 7, 13), WatchCodec.wordChars("paper  boats away"))
        assertArrayEquals(intArrayOf(2, 5), WatchCodec.wordChars("  la la"))
        assertArrayEquals(IntArray(0), WatchCodec.wordChars("   "))
    }

    @Test
    fun unsyncedLyricsHaveNoWordTimes() {
        val lines = listOf(LyricLine(LyricLine.UNSYNCED, "a quiet little tune"))
        assertTrue(WatchCodec.wordTimes(lines, synced = false, durationMs = 0, bpm = 0.0).isEmpty())
    }

    @Test
    fun intsRoundTrip() {
        val values = intArrayOf(0, 320, 700, 1_240)
        assertEquals("0,320,700,1240", WatchCodec.joinInts(values))
        assertArrayEquals(values, WatchCodec.splitInts("0,320,700,1240"))
        assertArrayEquals(IntArray(0), WatchCodec.splitInts(""))
        assertArrayEquals(intArrayOf(5, 9), WatchCodec.splitInts("5, x,9"))
    }

    @Test
    fun trackKeyIgnoresSpacesAndMilliseconds() {
        assertEquals(
            WatchCodec.trackKey("Song", "Band", "Record", 200_400),
            WatchCodec.trackKey(" Song ", "Band", "Record ", 200_900),
        )
    }

    @Test
    fun volumePercent() {
        assertEquals(50, WatchCodec.volumePercent(8, 16))
        assertEquals(0, WatchCodec.volumePercent(3, 0))
        assertEquals(100, WatchCodec.volumePercent(20, 15))
    }
}
