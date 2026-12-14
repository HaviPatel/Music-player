package com.havi.musiclink.core.media

// Pure Kotlin (no android.*): unit-tested on the JVM.

/** The song after the current one in the player's queue (what the lyrics are fetched ahead for). */
data class UpNextTrack(val title: String, val artist: String, val album: String, val durationMs: Long = 0)

/** One entry of the player's queue, as read from its MediaSession. */
data class QueueEntry(val id: Long, val track: UpNextTrack)

/** The player's whole queue and its playing entry ([UpNext.NO_ID] when the player doesn't say). */
data class PlayerQueue(val entries: List<QueueEntry>, val activeId: Long) {
    companion object {
        val EMPTY = PlayerQueue(emptyList(), UpNext.NO_ID)
    }
}

/** One of the player's own extra buttons from its PlaybackState (love, shuffle, repeat…). */
data class PlayerAction(val action: String, val name: String)

object UpNext {
    /** MediaSession's "no active queue item". */
    const val NO_ID = -1L

    /**
     * The entry after the one playing: found by the player's active queue id, or (players that
     * don't report one) by the current song's title and artist. Null at the end of the queue,
     * when the current song isn't in it, or when the next entry has no title.
     */
    fun pick(queue: List<QueueEntry>, activeId: Long, currentTitle: String, currentArtist: String): UpNextTrack? {
        if (queue.size < 2) return null
        val index = indexOfCurrent(queue, activeId, currentTitle, currentArtist)
        if (index < 0) return null
        val next = queue.getOrNull(index + 1)?.track ?: return null
        if (next.title.isBlank()) return null
        // (the same song again, e.g. repeat one: its lyrics are already there)
        if (next.title.trim().equals(currentTitle.trim(), ignoreCase = true) && next.artist.trim().equals(currentArtist.trim(), ignoreCase = true)) return null
        return next
    }

    /**
     * Where the playing song sits in [queue]: by the player's active queue id, else by title and
     * artist. -1 when it can't be found.
     */
    fun indexOfCurrent(queue: List<QueueEntry>, activeId: Long, currentTitle: String, currentArtist: String): Int {
        var index = if (activeId != NO_ID) queue.indexOfFirst { it.id == activeId } else -1
        if (index < 0) {
            val title = currentTitle.trim()
            if (title.isEmpty()) return -1
            index = queue.indexOfFirst {
                it.track.title.trim().equals(title, ignoreCase = true) &&
                    (currentArtist.isBlank() || it.track.artist.isBlank() || it.track.artist.trim().equals(currentArtist.trim(), ignoreCase = true))
            }
        }
        return index
    }

    /**
     * The songs after the playing one, at most [max] (the watch's Up Next). When the playing song
     * can't be found, the start of the queue.
     */
    fun upcoming(queue: List<QueueEntry>, activeId: Long, currentTitle: String, currentArtist: String, max: Int): List<QueueEntry> {
        val index = indexOfCurrent(queue, activeId, currentTitle, currentArtist)
        return queue.drop(index + 1).filter { it.track.title.isNotBlank() }.take(max)
    }
}
