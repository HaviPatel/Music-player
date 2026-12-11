package com.havi.musiclink.core.lyrics

import com.havi.musiclink.core.protocol.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsParsingTest {

    @Test
    fun lrcWithMultipleTimestampsOffsetAndTags() {
        val lrc = """
            [ar:The Weeknd]
            [offset:+500]
            [00:12.34]I've been tryna call
            [00:15.5]
            [00:20.00][01:05.123]Chorus <00:20.50>word
            not a lyric line
        """.trimIndent()
        assertEquals(
            listOf(
                LyricLine(11_840, "I've been tryna call"),
                LyricLine(15_000, ""),
                LyricLine(19_500, "Chorus word"),
                LyricLine(64_623, "Chorus word"),
            ),
            Lrc.parseSynced(lrc),
        )
    }

    @Test
    fun lrcNegativeOffsetAndClampAtZero() {
        assertEquals(listOf(LyricLine(1_200, "a")), Lrc.parseSynced("[offset:-200]\n[00:01.00]a"))
        assertEquals(listOf(LyricLine(0, "b")), Lrc.parseSynced("[offset:5000]\n[00:01.00]b"))
    }

    @Test
    fun plainLyricsCollapseBlankRuns() {
        val lines = Lrc.parsePlain("\n\n Line one \nLine two\n\n\n\nLine three\n\n")
        assertEquals(listOf("Line one", "Line two", "", "Line three"), lines.map { it.text })
        assertTrue(lines.all { it.startMs == LyricLine.UNSYNCED })
    }

    @Test
    fun miniJson() {
        val v = MiniJson.parse("""{"a":[1,2.5,-3e2],"b":"x\"y\\\né😀","c":null,"d":true,"e":{}}""") as Map<*, *>
        assertEquals(listOf(1.0, 2.5, -300.0), v["a"])
        assertEquals("x\"y\\\né😀", v["b"])
        assertEquals(null, v["c"])
        assertEquals(true, v["d"])
        assertEquals(emptyMap<String, Any?>(), v["e"])
        assertTrue(runCatching { MiniJson.parse("{\"a\":}") }.isFailure)
        assertTrue(runCatching { MiniJson.parse("[1] x") }.isFailure)
    }

    @Test
    fun lrclibRecordPrefersSyncedAndHandlesInstrumental() {
        val rec = LrcLib.parseRecord(
            """{"id":1,"trackName":"T","duration":200.0,"instrumental":false,
               "plainLyrics":"a\nb","syncedLyrics":"[00:01.00]a\n[00:02.00]b"}""",
        )!!
        assertTrue(rec.body.synced)
        assertEquals(2, rec.body.lines.size)
        val plainOnly = rec.copy(syncedLyrics = null)
        assertFalse(plainOnly.body.synced)
        assertEquals(listOf("a", "b"), plainOnly.body.lines.map { it.text })
        assertFalse(rec.copy(instrumental = true).body.found)
    }

    @Test
    fun searchPicksBestByDuration() {
        val json = """[
            {"duration":180.0,"instrumental":false,"plainLyrics":"wrong version","syncedLyrics":"[00:01.00]wrong"},
            {"duration":201.0,"instrumental":false,"plainLyrics":"plain close","syncedLyrics":null},
            {"duration":203.0,"instrumental":false,"plainLyrics":"x","syncedLyrics":"[00:01.00]synced close"},
            {"duration":200.0,"instrumental":true,"plainLyrics":null,"syncedLyrics":null}
        ]"""
        val results = LrcLib.parseSearch(json)
        assertEquals(4, results.size)
        assertEquals("synced close", LrcLib.pickBest(results, 200).lines.single().text)
        assertFalse(LrcLib.pickBest(results, 400).found) // nothing within 5 s
        assertTrue(LrcLib.pickBest(results, 0).synced) // unknown duration: any synced
        assertFalse(LrcLib.pickBest(emptyList(), 200).found)
    }

    @Test
    fun urls() {
        val q = LyricsQuery("Blinding Lights", "The Weeknd", "After Hours", 200)
        assertEquals(
            "https://lrclib.net/api/get?track_name=Blinding%20Lights&artist_name=The%20Weeknd&album_name=After%20Hours&duration=200",
            LrcLib.getUrl(q),
        )
        assertEquals(null, LrcLib.getUrl(q.copy(durationSec = 0)))
        assertEquals("https://lrclib.net/api/search?track_name=Caf%C3%A9&artist_name=A%26B", LrcLib.searchUrl(LyricsQuery("Café", "A&B", "", 0)))
        assertEquals(200, LrcLib.durationSec(200_040))
        assertEquals(LyricsQuery("t", "A", "x", 1).key, LyricsQuery(" T ", "a", "X", 1).key)
    }

    @Test
    fun searchPrefersTheSameTitle() {
        // LRCLIB's search matches keywords: "Love" also finds "Love Again" (same length here)
        val other = LrcLib.Record(200.0, false, "[00:01.00]wrong song", null, trackName = "Love Again")
        val same = LrcLib.Record(201.0, false, null, "right song", trackName = "Love (Remastered 2011)")
        assertEquals("right song", LrcLib.pickBest(listOf(other, same), 200, "Love").lines.single().text)
        // without a title the old order (synced first) still applies
        assertEquals("wrong song", LrcLib.pickBest(listOf(other, same), 200).lines.single().text)
        assertEquals("love", LrcLib.titleKey("Love - 2011 Remaster"))
        assertEquals("tumhiho", LrcLib.titleKey("Tum Hi Ho [From \"Aashiqui 2\"]"))
    }

    @Test
    fun deepNestingIsAnErrorNotAStackOverflow() {
        val ok = "[".repeat(MiniJson.MAX_DEPTH) + "]".repeat(MiniJson.MAX_DEPTH)
        MiniJson.parse(ok)
        val deep = "[".repeat(100_000) + "]".repeat(100_000)
        try {
            MiniJson.parse(deep)
            throw AssertionError("accepted 100000 levels")
        } catch (expected: IllegalArgumentException) {
        }
    }
}
