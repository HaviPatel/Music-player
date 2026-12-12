package com.havi.musiclink.core.link

import com.havi.musiclink.core.model.PlaybackStatus
import com.havi.musiclink.core.protocol.LinkScheduler

/**
 * How the display link shares the phone's radio with Bluetooth headphones while music plays.
 *
 * Bluetooth LE (the display) and Bluetooth audio (the headphones, classic or LE Audio) share one
 * radio on the phone. Sending a cover, the lyrics and the drawn lyric lines back to back, with the
 * connection asking for its fastest interval, leaves the headphones too little air time: the music
 * stutters or the headphones drop for a moment, mostly right when a song changes (that's when all
 * of it is sent).
 *
 * So while music may be playing through Bluetooth ([MusicWatch]):
 * - nothing bulky ([isPaced]) goes out for [quietAfterTrackMs] after a song change (the new title
 *   and play state go at once);
 * - bulky frames go out in packets of at most [maxPacketBytes] (one radio data packet each, so the
 *   display only ever holds the radio for about a millisecond at a time) with a pause after every
 *   packet that keeps the average at [bytesPerSecond];
 * - the connection never asks for its fastest speed.
 *
 * Paused for a while, or with no Bluetooth headphones, everything goes at full speed as before.
 * Small frames (title, play state, display settings, commands) are never held.
 */
internal data class BulkPacing(
    val bytesPerSecond: Int = 10_000,
    val quietAfterTrackMs: Long = 2_500,
    /** One LE data packet with Data Length Extension: 251 − 4 (L2CAP) − 3 (ATT) bytes. */
    val maxPacketBytes: Int = 244,
    /** How long music counts as still playing after it stops (players pass through pause and stop between songs). */
    val lingerMs: Long = 8_000,
) {
    init {
        require(bytesPerSecond > 0)
        require(maxPacketBytes >= 2)
    }

    /** How long to wait after sending [bytes] of bulk data. */
    fun pauseAfterMs(bytes: Int): Long = bytes * 1000L / bytesPerSecond

    companion object {
        /** The frames that are paced: covers, cover motion, lyrics and drawn lyric lines (not shows: installs the user started). */
        fun isPaced(kind: LinkScheduler.Kind): Boolean = when (kind) {
            LinkScheduler.Kind.ART_BEGIN,
            LinkScheduler.Kind.ART_CHUNK,
            LinkScheduler.Kind.ART_END,
            LinkScheduler.Kind.MOTION,
            LinkScheduler.Kind.LYRICS,
            LinkScheduler.Kind.LINE_ART,
            -> true
            else -> false
        }

        /**
         * Statuses during which the headphones are (or are about to be) streaming. BUFFERING counts:
         * streaming players report it while they load the next song, which is exactly when the cover
         * and lyrics go out. (Before, only PLAYING counted, so a song change that passed through
         * BUFFERING was sent at full speed on the fastest connection setting.)
         */
        fun audible(status: PlaybackStatus?): Boolean = status == PlaybackStatus.PLAYING || status == PlaybackStatus.BUFFERING
    }
}

/**
 * Remembers whether music has been playing recently. Pure: the caller passes the time
 * (elapsedRealtime) so it's testable on the JVM.
 */
internal class MusicWatch(private val lingerMs: Long) {
    private var audibleUntil = 0L
    private var wasAudible = false

    /** Feed every player state change. */
    fun onStatus(status: PlaybackStatus?, now: Long) {
        val audible = BulkPacing.audible(status)
        if (audible) {
            audibleUntil = Long.MAX_VALUE
        } else if (wasAudible) {
            audibleUntil = now + lingerMs
        }
        wasAudible = audible
    }

    /** Music is playing, loading, or stopped less than [lingerMs] ago. */
    fun active(now: Long): Boolean = now < audibleUntil
}
