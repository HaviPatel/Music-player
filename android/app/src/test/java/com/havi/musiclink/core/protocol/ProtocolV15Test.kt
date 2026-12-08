package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.lyrics.LyricMoods
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** §13 (v1.5 cover colours, lyric feelings) against docs/protocol-vectors.json; hex copied verbatim. */
class ProtocolV15Test {
    private object V {
        const val COVER_COLORS = "136694315101fd803bae2936"
        const val COVER_COLORS_NONE = "136694315100000000000000"
        const val LYRICS_MOODS = "536694315101000400020105"
        const val INFO_V15 = "0101dc00dc0000600000ff00104d757369634c696e6b20433320312e3500201b6e6f77706c6179696e672d633340312e352e302b33663261316230"
        const val TRACK_ID = 0x51319466L
    }

    @Test
    fun frames() {
        assertEquals(V.COVER_COLORS, hex(PhoneFrames.coverColors(V.TRACK_ID, CoverColors(0xFD803B, 0xAE2936, true))))
        assertEquals(V.COVER_COLORS_NONE, hex(PhoneFrames.coverColors(V.TRACK_ID, CoverColors.NONE)))
        assertEquals(V.LYRICS_MOODS, hex(LyricsFrames.moods(V.TRACK_ID, 1, listOf(0, 2, 1, 5))))
    }

    @Test
    fun infoWithColors() {
        val info = DeviceInfoCodec.decode(bytes(V.INFO_V15))!!
        assertTrue(info.supportsColors)
        assertTrue(info.supportsEyes)
        assertEquals(V.INFO_V15, hex(DeviceInfoCodec.encode(info)))
        assertFalse(DeviceInfoCodec.decode(DeviceInfoCodec.encode(info.copy(supportsColors = false)))!!.supportsColors)
    }

    @Test
    fun moodsFollowTheLinesTheyBelongTo() {
        val lines = listOf(LyricLine(1000, "a"), LyricLine(2000, "b", LyricMoods.SAD), LyricLine(3000, "c", LyricMoods.LOVE))
        val lyrics = TrackLyrics(V.TRACK_ID, true, lines)
        val with = LyricsFrames.build(lyrics, 6144, withMoods = true)
        assertEquals(listOf(FrameType.LYRICS_BEGIN, FrameType.LYRICS_LINES, FrameType.LYRICS_MOODS), with.map { it[0].toInt() and 0xFF })
        assertEquals("5366943151000003000201", hex(with.last()))
        // not asked, or no feelings at all: no LYRICS_MOODS
        assertEquals(2, LyricsFrames.build(lyrics, 6144).size)
        assertEquals(2, LyricsFrames.build(TrackLyrics(V.TRACK_ID, true, lines.map { it.copy(mood = 0) }), 6144, true).size)
        // only the lines that fit get moods (here 2 of 3)
        val cut = LyricsFrames.build(lyrics, 2, withMoods = true)
        assertEquals("53669431510000020002", hex(cut.last()))
        // more than 200 lines: 200 a frame
        val many = TrackLyrics(V.TRACK_ID, true, List(250) { LyricLine(it * 1000L, "x", LyricMoods.SHINE) })
        val moodFrames = LyricsFrames.build(many, 6144, true).filter { it[0].toInt() and 0xFF == FrameType.LYRICS_MOODS }
        assertEquals(2, moodFrames.size)
        assertEquals(200, moodFrames[0][7].toInt() and 0xFF)
        assertEquals(50, moodFrames[1][7].toInt() and 0xFF)
        assertEquals(200, (moodFrames[1][5].toInt() and 0xFF) or ((moodFrames[1][6].toInt() and 0xFF) shl 8))
    }

    @Test
    fun colorsGoRightAfterTempoAndAClearDropsThem() {
        val s = LinkScheduler { PhoneFrames.playback(1, 0, 1000, 0) }
        s.queueColors(PhoneFrames.coverColors(V.TRACK_ID, CoverColors(0xFD803B, 0xAE2936, true)))
        s.queueTempo(PhoneFrames.tempo(V.TRACK_ID, 118.0))
        s.queueTrack(PhoneFrames.track(V.TRACK_ID, 0, "t", "a", "b", "s"))
        s.queuePlayback()
        assertEquals(LinkScheduler.Kind.TRACK, s.next()!!.kind)
        assertEquals(LinkScheduler.Kind.PLAYBACK, s.next()!!.kind)
        assertEquals(LinkScheduler.Kind.TEMPO, s.next()!!.kind)
        assertEquals(V.COVER_COLORS, hex(s.next()!!.frame))
        assertTrue(s.isIdle)
        s.queueColors(PhoneFrames.coverColors(V.TRACK_ID, CoverColors.NONE))
        s.queueSessionClear(PhoneFrames.sessionClear())
        assertEquals(LinkScheduler.Kind.SESSION_CLEAR, s.next()!!.kind)
        assertTrue(s.isIdle)
    }
}
