package com.havi.musiclink.core.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's poster layout for drawn lines (made-up lines, fixed-width stand-in fonts). */
class LineArtLayoutTest {
    private object Fonts : LineArtFonts {
        private val h = intArrayOf(48, 36, 28, 20)
        private val adv = intArrayOf(26, 20, 15, 11)
        override fun height(font: Int) = h[font]
        override fun width(font: Int, text: String) = text.codePointCount(0, text.length) * adv[font]
    }

    @Test
    fun everyWordFitsTheScreenAndSingsInOrder() {
        val lines = listOf("Paper boats drift on the morning tide", "Hum along", "Lanterns sway above the quiet harbour wall tonight", "Go")
        for ((w, h) in listOf(240 to 320, 320 to 240)) {
            for ((i, line) in lines.withIndex()) {
                val words = LineArtLayout.layout(line, i, w, h, Fonts)
                assertEquals(line.split(' ').size, words.size)
                assertEquals(line.split(' '), words.map { it.text })
                for (p in words) {
                    assertTrue("$p in ${w}x$h", p.x >= 2 && p.x + p.w <= w)
                    assertTrue("$p in ${w}x$h", p.y + p.h >= 0 && p.y < h)
                }
                assertEquals(0, words.first().at)
                assertTrue(words.zipWithNext().all { (a, b) -> a.at < b.at })
                assertTrue(words.last().at <= 900)
            }
        }
    }

    @Test
    fun shortLinesUseTheBiggestSize() {
        val words = LineArtLayout.layout("Go", 0, 240, 320, Fonts)
        assertEquals(0, words.single().font)
        assertEquals(14, words.single().x) // style 0: left stack
        assertEquals((240 - 52) / 2, LineArtLayout.layout("Go", 1, 240, 320, Fonts).single().x) // style 1: centred
    }

    @Test
    fun spacesAndTooManyWords() {
        assertTrue(LineArtLayout.layout("   ", 0, 240, 320, Fonts).isEmpty())
        assertEquals(listOf("a", "b"), LineArtLayout.layout(" a  b\t", 0, 240, 320, Fonts).map { it.text })
        val many = LineArtLayout.layout(List(30) { "w$it" }.joinToString(" "), 1, 240, 320, Fonts)
        assertEquals(LineArtLayout.MAX_WORDS, many.size)
        assertTrue(many.last().text.startsWith("w23 ") && many.last().text.endsWith("w29"))
    }
}
