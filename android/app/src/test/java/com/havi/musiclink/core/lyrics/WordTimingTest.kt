package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LineArt
import com.havi.musiclink.core.protocol.LineArtWord
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Word sing times for drawn lines (made-up lines, never real lyrics). */
class WordTimingTest {
    private object Fonts : LineArtFonts {
        override fun height(font: Int) = 20
        override fun width(font: Int, text: String) = text.length * 10
    }

    @Test
    fun splitsLikeTheLayout() {
        val lines = listOf(
            "Paper boats drift on the morning tide",
            "  two spaces\tand tabs  ",
            (1..30).joinToString(" ") { "w$it" },
        )
        for (line in lines) {
            assertEquals(LineArtLayout.layout(line, 0, 240, 320, Fonts).map { it.text }, WordTiming.words(line))
        }
        assertEquals(24, WordTiming.words(lines[2]).size)
    }

    @Test
    fun countsSyllables() {
        val cases = mapOf(
            "love" to 1.0, "little" to 2.0, "the" to 1.0, "smile" to 1.0, "yeah" to 1.0, "you" to 1.0,
            "loved" to 1.0, "wanted" to 2.0, "hopes" to 1.0, "kisses" to 2.0, "lazily" to 3.0,
            "strengths" to 1.0, "lanterns" to 2.0, "harbour" to 2.0, "café" to 2.0, "don't" to 1.0,
            "mein" to 1.0, "judaai" to 2.0, "24" to 2.0, "&" to 0.5, "星空" to 2.0,
        )
        for ((word, want) in cases) assertEquals(word, want, WordTiming.syllables(word), 0.0)
    }

    @Test
    fun tempoSetsThePace() {
        assertEquals(WordTiming.DEFAULT_SYLLABLE_MS, WordTiming.syllableMs(0.0), 0.0)
        assertEquals(250.0, WordTiming.syllableMs(120.0), 0.01)
        assertEquals(250.0, WordTiming.syllableMs(240.0), 0.01) // double time folded
        assertEquals(375.0, WordTiming.syllableMs(80.0), 0.01)
        assertEquals(375.0, WordTiming.syllableMs(40.0), 0.01) // half time folded
        assertEquals(200.0, WordTiming.syllableMs(159.0), 0.01) // clamped
    }

    @Test
    fun aPackedLineFillsItsSlot() {
        val words = WordTiming.words("Lanterns sway above the quiet harbour wall")
        val at = WordTiming.at(words, slotMs = 2500, bpm = 120.0)
        assertEquals(0, at.first())
        assertTrue(at.toList().zipWithNext().all { (a, b) -> a < b })
        // 10 syllables ("quiet" counts as one) + the held last word = 11: "sway" starts at 2/11 of 90%
        assertEquals(164, at[1])
        assertTrue(at.last() <= 900)
    }

    @Test
    fun aLineBeforeABreakIsSungAtAPaceThenWaits() {
        val words = WordTiming.words("Hum along with me") // 1 + 2 + 1 + 1 (+1 held) = 6 syllables
        val at = WordTiming.at(words, slotMs = 20_000, bpm = 120.0)
        // sung part = 1.3 x 6 x 250 ms = 1950 ms, not 18 s: "me" starts at 4/6 of it = 1300 ms
        assertEquals(65, at.last()) // 1300 / 20000
        val old = 900 * (3 + 1 + 5 + 1 + 4 + 1) / (3 + 1 + 5 + 1 + 4 + 1 + 2 + 1)
        assertTrue(at.last() < old / 5)
    }

    @Test
    fun unsyncedLinesSpreadOverTheirSlot() {
        val at = WordTiming.at(WordTiming.words("Hum along with me"), slotMs = 20_000, bpm = 120.0, synced = false)
        assertEquals(600, at.last()) // 4/6 of 90%
    }

    @Test
    fun slotsMatchTheDisplay() {
        val starts = listOf(1000L, 3500L, 3500L, 9000L)
        assertEquals(2500, WordTiming.slotMs(starts, 0, synced = true, durationMs = 0))
        assertEquals(1500, WordTiming.slotMs(starts, 1, synced = true, durationMs = 0)) // same start
        assertEquals(4000, WordTiming.slotMs(starts, 3, synced = true, durationMs = 0)) // last line
        assertEquals(50_000, WordTiming.slotMs(starts, 1, synced = false, durationMs = 200_000))
        assertEquals(4000, WordTiming.slotMs(starts, 2, synced = false, durationMs = 0))
    }

    @Test
    fun retimesOnlyWhenTheWordsMatch() {
        val text = "Paper boats drift"
        val art = LineArt(1, 0, 0, 240, 320, 4, List(3) { LineArtWord(it * 60, 100, 50, 40, it * 300) }, ByteArray(0))
        val timed = WordTiming.retime(art, text, 3000, 0.0, synced = true)
        assertArrayEquals(WordTiming.at(WordTiming.words(text), 3000, 0.0), timed.words.map { it.at }.toIntArray())
        assertEquals(art.words.map { it.x }, timed.words.map { it.x })
        assertSame(art, WordTiming.retime(art, "Paper boats", 3000, 0.0, synced = true))
    }
}
