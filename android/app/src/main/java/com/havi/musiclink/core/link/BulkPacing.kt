package com.havi.musiclink.core.link

import com.havi.musiclink.core.protocol.LinkScheduler

/**
 * How the display link shares the phone's radio with Bluetooth headphones while music plays.
 *
 * Bluetooth LE (the display) and Bluetooth audio (the headphones) share one radio on the phone.
 * Sending a cover, the lyrics and the drawn lyric lines back to back, with the connection asking
 * for its fastest interval, leaves the headphones too little air time: the music stutters or the
 * headphones drop for a moment, mostly right when a song changes (that's when all of it is sent).
 *
 * So while music plays, the bulky frames ([isPaced]) go out at most [bytesPerSecond], nothing
 * bulky goes out for [quietAfterTrackMs] after a song change (the new title and play state go at
 * once), and the connection stays at its normal speed. Paused, everything goes at full speed as
 * before. Small frames (title, play state, display settings, commands) are never held.
 */
internal data class BulkPacing(
    val bytesPerSecond: Int = 12_000,
    val quietAfterTrackMs: Long = 1_500,
) {
    init {
        require(bytesPerSecond > 0)
    }

    /** How long to wait after sending [bytes] of bulk data. */
    fun pauseAfterMs(bytes: Int): Long = bytes * 1000L / bytesPerSecond

    companion object {
        /** The frames that are paced: covers, lyrics and drawn lyric lines (not shows: installs the user started). */
        fun isPaced(kind: LinkScheduler.Kind): Boolean = when (kind) {
            LinkScheduler.Kind.ART_BEGIN,
            LinkScheduler.Kind.ART_CHUNK,
            LinkScheduler.Kind.ART_END,
            LinkScheduler.Kind.LYRICS,
            LinkScheduler.Kind.LINE_ART,
            -> true
            else -> false
        }
    }
}
