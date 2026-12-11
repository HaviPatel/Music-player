package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.EnergySection
import com.havi.musiclink.core.protocol.LyricLine
import com.havi.musiclink.core.protocol.TrackLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/SONG-ENERGY.md: the map from lyrics (AI scores, else a guess) or from the tempo. Made-up lines only. */
class SongEnergyTest {
    private val id = 0x1234L

    /** A made-up song: intro, verse, a build, the chorus twice, an outro. */
    private fun song(energy: (Int) -> Int = { -1 }): List<LyricLine> {
        val texts = listOf(
            "Paper boats along the gutter", // 0  12 s
            "Street lamps humming in the rain", // 1
            "Counting buses to the corner", // 2
            "Every window holds a light", // 3
            "Something's rising in the static", // 4  build
            "Hold your breath and wait for it", // 5  build
            "We are the spark, we are the wire", // 6  chorus 36 s
            "Turn it up and let it fire", // 7
            "", // 8  break 44 s
            "Quiet street and empty station", // 9  60 s
            "Neon fading out of sight", // 10
            "Feel the floor begin to tremble", // 11 build
            "Here it comes again tonight", // 12 build
            "We are the spark, we are the wire", // 13 chorus 76 s
            "Turn it up and let it fire", // 14
        )
        val starts = longArrayOf(12_000, 16_000, 20_000, 24_000, 28_000, 32_000, 36_000, 40_000, 44_000, 60_000, 64_000, 68_000, 72_000, 76_000, 80_000)
        return texts.indices.map { LyricLine(starts[it], texts[it], energy = energy(it)) }
    }

    private fun lyrics(lines: List<LyricLine>, synced: Boolean = true) = TrackLyrics(id, synced, lines)

    @Test
    fun guessFindsTheChorusAndTheBuild() {
        val g = SongEnergy.guess(song())
        assertEquals(SongEnergy.CALM, g[0])
        assertEquals(SongEnergy.CALM, g[3])
        assertEquals(SongEnergy.BUILDING, g[4])
        assertEquals(SongEnergy.BUILDING, g[5])
        assertEquals(SongEnergy.PEAK, g[6])
        assertEquals(SongEnergy.PEAK, g[7])
        assertEquals(-1, g[8])
        assertEquals(SongEnergy.STEADY, g[9])
        assertEquals(SongEnergy.BUILDING, g[12])
        assertEquals(SongEnergy.PEAK, g[14])
    }

    @Test
    fun mapFromTheGuess() {
        val map = SongEnergy.build(id, lyrics(song()), 120_000, 100.0)
        assertTrue(map.fromLyrics)
        assertFalse(map.fromAi)
        assertEquals(
            listOf(
                EnergySection(0, 15), // intro + first lines
                EnergySection(28_000, 45, ramp = true),
                EnergySection(36_000, 100),
                EnergySection(60_000, 45), // the break keeps the peak's feel until the verse
                EnergySection(68_000, 45, ramp = true),
                EnergySection(76_000, 100),
                EnergySection(86_000, 15), // the outro
            ),
            map.sections,
        )
    }

    @Test
    fun aiScoresWinWhenMostLinesHaveThem() {
        // the AI says line 9-10 are calm and the first lines steady
        val scores = intArrayOf(1, 1, 1, 1, 2, 2, 3, 3, -1, 0, 0, 2, 2, 3, 3)
        val map = SongEnergy.build(id, lyrics(song { scores[it] }), 120_000, 100.0)
        assertTrue(map.fromAi)
        assertEquals(EnergySection(0, 15), map.sections[0]) // the intro before the first line
        assertEquals(EnergySection(12_000, 45), map.sections[1])
        assertTrue(EnergySection(60_000, 15) in map.sections)
        // too few scores: the guess
        val few = SongEnergy.build(id, lyrics(song { if (it < 3) 3 else -1 }), 120_000, 100.0)
        assertFalse(few.fromAi)
        assertEquals(15, few.sections[0].level)
    }

    @Test
    fun noLyricsOrTooFewGetTheDefault() {
        val none = SongEnergy.build(id, null, 200_000, 90.0)
        assertFalse(none.fromLyrics)
        assertEquals(
            listOf(EnergySection(0, 15, true), EnergySection(10_000, 45), EnergySection(188_000, 45, true), EnergySection(198_000, 15)),
            none.sections,
        )
        assertEquals(58, SongEnergy.build(id, null, 0, 128.0).sections[1].level) // fast: livelier
        assertEquals(2, SongEnergy.build(id, null, 0, 0.0).sections.size) // length unknown: no ending
        assertFalse(SongEnergy.build(id, lyrics(song().take(3)), 120_000, 0.0).fromLyrics)
        // another track's lyrics are not used
        assertFalse(SongEnergy.build(0x9999, lyrics(song()), 120_000, 0.0).fromLyrics)
    }

    @Test
    fun plainLyricsAreSpreadOverTheSong() {
        val plain = song().map { it.copy(startMs = LyricLine.UNSYNCED) }
        val map = SongEnergy.build(id, lyrics(plain, synced = false), 150_000, 0.0)
        assertTrue(map.fromLyrics)
        assertTrue(map.sections.any { it.level == 100 })
        assertFalse(SongEnergy.build(id, lyrics(plain, synced = false), 0, 0.0).fromLyrics) // no length: can't place them
    }

    @Test
    fun aSongThatRepeatsEverythingHasNoFakeChorus() {
        val lines = (0 until 12).map { LyricLine(it * 4_000L, if (it % 2 == 0) "Round and round we go" else "Up and down we go") }
        val g = SongEnergy.guess(lines)
        assertFalse(g.any { it == SongEnergy.PEAK })
    }

    @Test
    fun atMost48Parts() {
        // alternating calm and peak every 4 s for 10 minutes
        val lines = (0 until 150).map { LyricLine(it * 4_000L, "line $it", energy = if (it % 2 == 0) 0 else 3) }
        val map = SongEnergy.build(id, lyrics(lines), 600_000, 0.0)
        assertEquals(48, map.sections.size)
        assertEquals(map.sections, map.sections.sortedBy { it.startMs })
    }
}
