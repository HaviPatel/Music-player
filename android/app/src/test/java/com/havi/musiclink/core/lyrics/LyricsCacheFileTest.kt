package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricsCacheFileTest {
    @Test
    fun roundTrip() {
        val body = LyricsBody(
            synced = true,
            converted = true,
            lines = listOf(LyricLine(0, "tere bina", LyricMoods.SAD), LyricLine(4000, ""), LyricLine(8000, "two\nlines", LyricMoods.LOVE)),
        )
        val text = LyricsCacheFile.encode(body, 1234)
        assertEquals("SYNCED 1234 R\n0\t2\ttere bina\n4000\t0\t\n8000\t1\ttwo lines\n", text)
        val back = LyricsCacheFile.decode(text.lines().dropLast(1), 5000, 1000)
        assertEquals(body.copy(lines = body.lines.mapIndexed { i, l -> if (i == 2) l.copy(text = "two lines") else l }), back)
    }

    @Test
    fun noneExpiresAndJunkIsIgnored() {
        assertEquals(LyricsBody.NONE, LyricsCacheFile.decode(listOf("NONE 1000"), 1500, 1000))
        assertNull(LyricsCacheFile.decode(listOf("NONE 1000"), 2500, 1000))
        assertNull(LyricsCacheFile.decode(listOf("PLAIN 1000", "not a line"), 0, 0))
        assertNull(LyricsCacheFile.decode(emptyList(), 0, 0))
    }
}
