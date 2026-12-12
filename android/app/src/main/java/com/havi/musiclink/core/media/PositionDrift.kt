package com.havi.musiclink.core.media

import kotlin.math.abs

/**
 * Catches a player whose position quietly drifts from what its last callback said. Some players
 * only send a new PlaybackState on play, pause and seek, and their clock then runs a little
 * fast or slow (or skips after buffering) without telling anyone. Once a second while playing
 * the monitor reads the player's state again and compares where both copies put the song now;
 * past [RESYNC_MS] apart, the fresh copy wins and the display gets the corrected position.
 * See docs/LYRICS-SYNC.md.
 */
internal object PositionDrift {
    /** How often the monitor re-reads the player's position while a song plays. */
    const val CHECK_MS = 1_000L

    /** Smaller than this is clock noise; the display already allows for it. */
    const val RESYNC_MS = 150L

    /** Where a position read at [updatedAt] (elapsed-realtime ms) puts the song at [now]. */
    fun positionAt(positionMs: Long, updatedAt: Long, speed: Float, now: Long): Long =
        positionMs + ((now - updatedAt).coerceAtLeast(0L) * speed.coerceAtLeast(0f)).toLong()

    /**
     * True when the fresh read disagrees with the cached one by [RESYNC_MS] or more. A fresh read
     * with no timestamp can't be compared, so it never forces a resync.
     */
    fun needsResync(
        cachedPositionMs: Long,
        cachedUpdatedAt: Long,
        cachedSpeed: Float,
        freshPositionMs: Long,
        freshUpdatedAt: Long,
        freshSpeed: Float,
        now: Long,
    ): Boolean {
        if (freshUpdatedAt <= 0L) return false
        val cached = positionAt(cachedPositionMs, cachedUpdatedAt, cachedSpeed, now)
        val fresh = positionAt(freshPositionMs, freshUpdatedAt, freshSpeed, now)
        return abs(fresh - cached) >= RESYNC_MS
    }
}
