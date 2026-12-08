package com.havi.musiclink.core.tempo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeezerTest {
    private val search = """
        {"data":[
          {"id":3135556,"title":"Blinding Lights (Chromatics Remix)","duration":285,"artist":{"name":"The Weeknd"}},
          {"id":908604612,"title":"Blinding Lights","duration":200,"artist":{"name":"The Weeknd"}},
          {"id":77,"title":"Blinding Lights","duration":201,"artist":{"name":"Some Cover Band"}},
          {"id":78,"title":"Blinding Lights","duration":260,"artist":{"name":"The Weeknd"}},
          {"id":79,"title":"Save Your Tears","duration":215,"artist":{"name":"The Weeknd"}},
          {"title":"no id"}
        ],"total":5}
    """.trimIndent()

    @Test
    fun parsesSearchResults() {
        val hits = Deezer.parseSearch(search)
        assertEquals(5, hits.size)
        assertEquals(Deezer.Hit(908604612, "Blinding Lights", "The Weeknd", 200), hits[1])
        assertEquals(emptyList<Deezer.Hit>(), Deezer.parseSearch("""{"error":{"type":"Exception","code":4}}"""))
        assertEquals(emptyList<Deezer.Hit>(), Deezer.parseSearch("not json"))
    }

    @Test
    fun ranksTheSameSongFirst() {
        val ranked = Deezer.rank(Deezer.parseSearch(search), "Blinding Lights", "The Weeknd", 200)
        // the remix and the long version have the same cleaned title but the wrong length; the cover comes last
        assertEquals(listOf(908604612L, 77L), ranked.map { it.id })
        // unknown length: every same-title hit, the right artist first
        val loose = Deezer.rank(Deezer.parseSearch(search), "Blinding Lights", "The Weeknd", 0)
        assertEquals(listOf(3135556L, 908604612L, 78L, 77L), loose.map { it.id })
    }

    @Test
    fun cleansTitles() {
        assertEquals("blinding lights", Deezer.clean("Blinding Lights"))
        assertEquals("hey jude", Deezer.clean("Hey Jude - Remastered 2015"))
        assertEquals("stay", Deezer.clean("STAY (with Justin Bieber)"))
        assertEquals("peaches", Deezer.clean("Peaches feat. Daniel Caesar"))
        assertEquals("don t stop me now", Deezer.clean("Don't Stop Me Now [Live]"))
        assertEquals("café 日本", Deezer.clean("Café — 日本!"))
    }

    @Test
    fun readsPlausibleTempos() {
        assertEquals(171.0, Deezer.parseBpm("""{"id":908604612,"bpm":171,"title":"Blinding Lights"}""")!!, 0.0)
        assertEquals(118.5, Deezer.parseBpm("""{"bpm":118.5}""")!!, 0.0)
        assertNull("Deezer doesn't know", Deezer.parseBpm("""{"bpm":0}"""))
        assertNull(Deezer.parseBpm("""{"bpm":400}"""))
        assertNull(Deezer.parseBpm("""{"error":{"code":800}}"""))
        assertNull(Deezer.parseBpm("<html>"))
    }

    @Test
    fun errorAnswersAreFailuresNotUnknownTempos() {
        assertTrue(Deezer.isError("""{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}"""))
        assertTrue(Deezer.isError("<html>busy</html>"))
        assertTrue(Deezer.isError("{\"data\":[")) // cut off
        assertFalse(Deezer.isError(search))
        assertFalse(Deezer.isError("""{"id":1,"bpm":0}"""))
    }

    @Test
    fun buildsUrls() {
        assertEquals(
            "https://api.deezer.com/search?limit=15&q=artist%3A%22The+Weeknd%22+track%3A%22Blinding+Lights%22",
            Deezer.searchUrl("Blinding Lights", "The Weeknd"),
        )
        assertEquals("https://api.deezer.com/track/908604612", Deezer.trackUrl(908604612))
        // quotes can't break out of the query
        assertEquals("https://api.deezer.com/search?limit=15&q=artist%3A%22A%22+track%3A%22Say++Hi+%22", Deezer.searchUrl("Say \"Hi\"", "A"))
    }
}
