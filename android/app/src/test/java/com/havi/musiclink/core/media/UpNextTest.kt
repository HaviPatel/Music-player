package com.havi.musiclink.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpNextTest {
    private fun entry(id: Long, title: String, artist: String = "Artist") = QueueEntry(id, UpNextTrack(title, artist, "Album"))

    private val queue = listOf(entry(10, "One"), entry(11, "Two"), entry(12, "Three"))

    @Test
    fun followsTheActiveQueueId() {
        assertEquals("Two", UpNext.pick(queue, 10, "One", "Artist")?.title)
        assertEquals("Three", UpNext.pick(queue, 11, "whatever", "")?.title)
    }

    @Test
    fun endOfQueueHasNoNext() {
        assertNull(UpNext.pick(queue, 12, "Three", "Artist"))
        assertNull(UpNext.pick(listOf(entry(1, "Only")), 1, "Only", "Artist"))
    }

    @Test
    fun withoutAnActiveIdMatchesTheCurrentSong() {
        assertEquals("Three", UpNext.pick(queue, UpNext.NO_ID, " two ", "artist")?.title)
        assertNull(UpNext.pick(queue, UpNext.NO_ID, "Not in queue", "Artist"))
        assertNull(UpNext.pick(queue, UpNext.NO_ID, "Two", "Someone else"))
    }

    @Test
    fun unknownActiveIdFallsBackToTheTitle() {
        assertEquals("Two", UpNext.pick(queue, 99, "One", "Artist")?.title)
    }

    @Test
    fun skipsBlankAndRepeatedSongs() {
        val q = listOf(entry(1, "One"), entry(2, " "), entry(3, "One"))
        assertNull(UpNext.pick(q, 1, "One", "Artist"))
        assertNull(UpNext.pick(listOf(entry(1, "One"), entry(2, "One")), 1, "One", "Artist"))
    }
}
