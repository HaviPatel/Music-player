package com.havi.musiclink.core.link

import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.protocol.LyricLine
import com.havi.musiclink.core.protocol.TrackLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoModeTest {

    private val song = 41L
    private val withWords = TrackLyrics(song, synced = true, lines = listOf(LyricLine(0, "Paper boats drift on the morning tide")))
    private val none = TrackLyrics(song, synced = false, lines = emptyList())

    @Test
    fun aSongWithoutLyricsShowsTheCover() {
        assertEquals(
            DisplayMode.NOW_PLAYING,
            AutoMode.decide(auto = true, mode = DisplayMode.LYRICS, trackId = song, lyrics = none, sendLyrics = true),
        )
    }

    @Test
    fun theNextSongWithLyricsShowsThemAgain() {
        assertEquals(
            DisplayMode.LYRICS,
            AutoMode.decide(auto = true, mode = DisplayMode.NOW_PLAYING, trackId = song, lyrics = withWords, sendLyrics = true),
        )
    }

    @Test
    fun pickingAlbumHoldsIt() {
        // Picking Album (or Eyes) turns the switching off until Lyrics is picked again.
        assertFalse(AutoMode.keepsAutoOn(DisplayMode.NOW_PLAYING))
        assertFalse(AutoMode.keepsAutoOn(DisplayMode.EYES))
        assertTrue(AutoMode.keepsAutoOn(DisplayMode.LYRICS))
        assertNull(AutoMode.decide(auto = false, mode = DisplayMode.NOW_PLAYING, trackId = song, lyrics = withWords, sendLyrics = true))
        assertNull(AutoMode.decide(auto = false, mode = DisplayMode.LYRICS, trackId = song, lyrics = none, sendLyrics = true))
    }

    @Test
    fun albumThatWasntSwitchedByItselfStays() {
        assertNull(
            AutoMode.decide(
                auto = true, mode = DisplayMode.NOW_PLAYING, trackId = song, lyrics = withWords, sendLyrics = true,
                albumWasAuto = false,
            ),
        )
    }

    @Test
    fun eyesAreNeverTouched() {
        assertNull(AutoMode.decide(auto = true, mode = DisplayMode.EYES, trackId = song, lyrics = none, sendLyrics = true))
        assertNull(AutoMode.decide(auto = true, mode = DisplayMode.EYES, trackId = song, lyrics = withWords, sendLyrics = true))
    }

    @Test
    fun lyricsPickedOnThisSongStayEvenWithoutAny() {
        assertNull(
            AutoMode.decide(
                auto = true, mode = DisplayMode.LYRICS, trackId = song, lyrics = none, sendLyrics = true,
                pickedLyricsFor = song,
            ),
        )
    }

    @Test
    fun waitsForTheAnswerForThisSong() {
        // Still looking (null), or the answer is for the song before: leave it.
        assertNull(AutoMode.decide(auto = true, mode = DisplayMode.LYRICS, trackId = song, lyrics = null, sendLyrics = true))
        assertNull(
            AutoMode.decide(auto = true, mode = DisplayMode.LYRICS, trackId = song + 1, lyrics = none, sendLyrics = true),
        )
    }

    @Test
    fun lyricsTurnedOffInSettingsLeavesItAlone() {
        assertNull(AutoMode.decide(auto = true, mode = DisplayMode.LYRICS, trackId = song, lyrics = none, sendLyrics = false))
    }
}
