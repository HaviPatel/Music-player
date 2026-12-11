package com.havi.musiclink.core.library

import com.havi.musiclink.core.model.BuildId
import com.havi.musiclink.core.model.DeviceShows
import com.havi.musiclink.core.model.InstallAction
import com.havi.musiclink.core.model.ShowEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryCatalogTest {
    // What firmware/scripts/build_library.py writes (one real item, built for the pocket board).
    private val published = """
        {
          "schema": 1,
          "repo": "havipatel/music-player",
          "commit": "28bf3c82c922820dd22d311c29b2b8e4a05580ac",
          "builtAt": "2026-12-07T04:11:19Z",
          "items": [
            {
              "id": "nowplaying-c3",
              "kind": "program",
              "name": "Music player",
              "summary": "The cover, song and artist from Apple Music, with lyrics.",
              "version": "1.2.0",
              "build": "nowplaying-c3@1.2.0+28bf3c8",
              "board": "pocket-c3",
              "boardName": "Pocket: ESP32-C3 SuperMini + 2.0\" ST7789",
              "file": "nowplaying-c3-pocket-c3.bin",
              "size": 1165072,
              "md5": "ff451f4ad442d6937a4613ba1d26b622",
              "sha256": "49833ebdae3c457a5ee17d2d5eb4caf5b9d79ac4bdec3639dfeac683185b721b",
              "preview": "nowplaying-c3.png"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parsesThePublishedList() {
        val catalog = LibraryCatalog.parse(published)
        assertEquals(1, catalog.schema)
        assertEquals("28bf3c82c922820dd22d311c29b2b8e4a05580ac", catalog.commit)
        val item = catalog.items.single()
        assertEquals("nowplaying-c3", item.id)
        assertEquals("Music player", item.name)
        assertEquals("1.2.0", item.version)
        assertEquals("nowplaying-c3@1.2.0+28bf3c8", item.build)
        assertEquals("nowplaying-c3-pocket-c3.bin", item.file)
        assertEquals(1_165_072L, item.size)
        assertEquals("nowplaying-c3.png", item.preview)
        assertEquals("Pocket: ESP32-C3 SuperMini + 2.0\" ST7789", item.boardName)
    }

    @Test
    fun leavesOutItemsItCantUse() {
        val good = """{"id":"a","kind":"program","name":"A","version":"1.0.0","build":"a@1.0.0+abc","file":"a.bin",
            "size":10,"md5":"${"0".repeat(32)}","sha256":"${"f".repeat(64)}"}"""
        fun with(change: String) = good.replace(Regex(""""${change.substringBefore('=')}":("[^"]*"|\d+)"""), change.substringAfter('='))
        fun parse(vararg items: String) = LibraryCatalog.parse("""{"schema":1,"items":[${items.joinToString(",")}]}""")
        // each broken item on its own (a duplicate id must not be what hides it)
        listOf(
            with("kind=\"kind\":\"widget\""),
            with("file=\"file\":\"../evil.bin\""),
            with("file=\"file\":\"dir/a.bin\""),
            with("md5=\"md5\":\"abc\""),
            with("sha256=\"sha256\":\"xyz\""),
            with("size=\"size\":0"),
            with("size=\"size\":99999999"),
            with("name=\"name\":\"\""),
        ).forEach { bad -> assertEquals(bad, emptyList<String>(), parse(bad).items.map { it.id }) }
        // a duplicate id: the first one stays
        val catalog = parse(good, good)
        assertEquals(listOf("a"), catalog.items.map { it.id })
        assertNull(catalog.items.single().preview)
    }

    @Test
    fun showsAreItemsToo() {
        val show = """{"id":"xm5","kind":"show","name":"XM5","summary":"Headphones","version":"1.0.0",
            "build":"xm5@1.0.0+28bf3c8","file":"xm5.show","size":150424,"md5":"${"0".repeat(32)}",
            "sha256":"${"f".repeat(64)}","preview":"xm5.webp"}"""
        val item = LibraryCatalog.parse("""{"schema":1,"items":[$show]}""").items.single()
        assertTrue(item.isShow)
        assertEquals("xm5.webp", item.preview)
        assertEquals("", item.board)
        // its id is the show's id on the display (a-z 0-9 -), and shows have their own size limit
        for (bad in listOf(show.replace("\"id\":\"xm5\"", "\"id\":\"XM5\""), show.replace("150424", "3000000"))) {
            assertEquals(bad, 0, LibraryCatalog.parse("""{"schema":1,"items":[$bad]}""").items.size)
        }
        // what the display has decides the button
        val shows = DeviceShows(1, 2, "", 60, listOf(ShowEntry("xm5", "xm5@1.0.0+28bf3c8", 150_424)))
        assertEquals(InstallAction.INSTALLED, InstallAction.ofShow(item, shows))
        assertEquals(InstallAction.UPDATE, InstallAction.ofShow(item, shows.copy(items = listOf(ShowEntry("xm5", "xm5@0.9.0+1", 1)))))
        assertEquals(InstallAction.INSTALL, InstallAction.ofShow(item, shows.copy(items = emptyList())))
        assertEquals(InstallAction.INSTALL, InstallAction.ofShow(item, null))
    }

    @Test
    fun aBrokenItemsListIsAnErrorNotAnEmptyLibrary() {
        // (refresh() keeps the previous list on this exception; an empty list is still fine)
        assertEquals(0, LibraryCatalog.parse("""{"schema":1,"items":[]}""").items.size)
        for (json in listOf("""{"schema":1}""", """{"schema":1,"items":{}}""", """{"schema":1,"items":"x"}""")) {
            try {
                LibraryCatalog.parse(json)
                throw AssertionError("accepted $json")
            } catch (expected: IllegalArgumentException) {
            }
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesNewerLayouts() {
        LibraryCatalog.parse("""{"schema":2,"items":[]}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesSomethingElse() {
        LibraryCatalog.parse("""<html>Not Found</html>""")
    }

    @Test
    fun resolvesFilesNextToTheList() {
        assertEquals(
            "https://github.com/o/r/releases/download/library/x.bin",
            LibraryCatalog.resolve("https://github.com/o/r/releases/download/library/library.json", "x.bin"),
        )
    }

    @Test
    fun buildIds() {
        val b = BuildId.from("nowplaying-c3@1.2.0+28bf3c8")!!
        assertEquals(BuildId("nowplaying-c3", "1.2.0", "28bf3c8"), b)
        assertTrue(BuildId.from("nowplaying-c3@1.2.0+local")!!.isLocal)
        for (bad in listOf("", "MusicLink ESP32 1.1.0", "a@1.0", "@1.0+x", "a@+x")) assertNull(bad, BuildId.from(bad))
    }

    @Test
    fun installActions() {
        val item = LibraryCatalog.parse(published).items.single()
        assertEquals(InstallAction.INSTALLED, InstallAction.of(item, "nowplaying-c3@1.2.0+28bf3c8"))
        assertEquals(InstallAction.UPDATE, InstallAction.of(item, "nowplaying-c3@1.1.0+5e1d2c4"))
        assertEquals(InstallAction.UPDATE, InstallAction.of(item, "nowplaying-c3@1.2.0+local"))
        assertEquals(InstallAction.INSTALL, InstallAction.of(item, ""))
        assertEquals(InstallAction.INSTALL, InstallAction.of(item, "clock-c3@1.0.0+28bf3c8"))
    }
}
