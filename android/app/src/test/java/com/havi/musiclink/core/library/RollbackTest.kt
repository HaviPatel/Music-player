package com.havi.musiclink.core.library

import com.havi.musiclink.core.model.DisplayProgram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RollbackTest {
    private fun build(version: String, commit: String) =
        """{"version":"$version","build":"nowplaying-c3@$version+$commit","file":"np-$commit.bin","size":1000,
            "md5":"${"a".repeat(32)}","sha256":"${"b".repeat(64)}"}"""

    // What build_library.py publishes: the newest build plus earlier versions, newest first.
    private fun list(older: String) = """
        {"schema":1,"items":[{"id":"nowplaying-c3","kind":"program","name":"Music player","summary":"s",
          "version":"1.6.1","build":"nowplaying-c3@1.6.1+ccccccc","board":"pocket-c3","file":"np-ccccccc.bin",
          "size":1200,"md5":"${"0".repeat(32)}","sha256":"${"f".repeat(64)}","preview":"nowplaying-c3.png",
          "older":[$older]}]}
    """.trimIndent()

    @Test
    fun readsEarlierVersions() {
        val item = LibraryCatalog.parse(list(build("1.5.0", "b7ef232") + "," + build("1.4.1", "6625020"))).items.single()
        assertEquals(listOf("1.5.0", "1.4.1"), item.older.map { it.version })
        val older = item.older.first()
        assertEquals("nowplaying-c3@1.5.0+b7ef232", older.build)
        assertEquals("np-b7ef232.bin", older.file)
        assertEquals(1000L, older.size)
        // the card's name, summary, board and picture come from the program
        assertEquals("Music player", older.name)
        assertEquals("nowplaying-c3.png", older.preview)
        assertEquals(older, item.build("nowplaying-c3@1.5.0+b7ef232"))
        assertEquals(item, item.build(item.build))
        assertNull(item.build("nowplaying-c3@9.9.9+0000000"))
    }

    @Test
    fun leavesOutEarlierVersionsItCantUse() {
        val bad = listOf(
            build("1.5.0", "b7ef232").replace("np-b7ef232.bin", "../x.bin"),
            build("1.5.0", "b7ef232").replace("\"size\":1000", "\"size\":0"),
            build("1.5.0", "b7ef232").replace("a".repeat(32), "abc"),
            build("1.5.0", "b7ef232").replace("nowplaying-c3@", "other@"), // another program's build
            build("1.6.1", "ddddddd"), // the current version again
        )
        bad.forEach { assertEquals(it, emptyList<String>(), LibraryCatalog.parse(list(it)).items.single().older.map { o -> o.version }) }
        // an old list without "older" still parses
        assertEquals(emptyList<String>(), LibraryCatalog.parse(list("")).items.single().older.map { it.version })
    }

    @Test
    fun picksWhatTheDisplayRanBefore() {
        val item = LibraryCatalog.parse(
            list(listOf(build("1.6.0", "eeeeeee"), build("1.5.0", "b7ef232"), build("1.4.1", "6625020")).joinToString(",")),
        ).items.single()
        // never ran any: the newest earlier version
        assertEquals("1.6.0", Rollback.target(item, "", emptySet())?.version)
        // it ran 1.5.0 (an earlier build of it: versions count, not commits)
        assertEquals("1.5.0", Rollback.target(item, "nowplaying-c3@1.6.1+ccccccc", setOf("1.5.0", "1.6.1"))?.version)
        // the one it runs now is never the way back
        assertEquals("1.4.1", Rollback.target(item, "nowplaying-c3@1.5.0+1234567", setOf("1.5.0", "1.4.1"))?.version)
        assertEquals(listOf("1.6.0", "1.4.1"), Rollback.others(item, "nowplaying-c3@1.5.0+1234567").map { it.version })
        // another program on the display: all earlier versions are choices
        assertEquals(3, Rollback.others(item, "eyes@1.0.0+abc").size)
        val single = LibraryCatalog.parse(list(build("1.5.0", "b7ef232"))).items.single()
        assertNull(Rollback.target(single, "nowplaying-c3@1.5.0+b7ef232", emptySet()))
    }

    @Test
    fun versionsADisplayRan() {
        val seen = DisplayProgram("nowplaying-c3@1.6.1+ccccccc", 1L, setOf("nowplaying-c3@1.5.0", "nowplaying-c3@1.6.1", "eyes@1.0.0"), null)
        assertEquals(setOf("1.5.0", "1.6.1"), seen.versionsOf("nowplaying-c3"))
        assertEquals(setOf("1.0.0"), seen.versionsOf("eyes"))
        assertEquals(emptySet<String>(), seen.versionsOf("other"))
    }
}
