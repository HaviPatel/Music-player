package com.havi.musiclink.core.protocol

import kotlin.math.abs
import kotlin.math.roundToInt

/** The content of a PLAYBACK frame, i.e. what the ESP32 believes after receiving it. */
data class PlaybackWire(
    val state: Int,
    val positionMs: Long,
    /** Speed × 1000; 0 when not playing. */
    val rate: Int,
    val actions: Int,
) {
    fun toFrame(): ByteArray = PhoneFrames.playback(state, positionMs, rate, actions)

    /**
     * The ESP32's extrapolation of this frame [elapsedMs] after receiving it (§3.1): clamped to
     * `[0, durationMs]` when the track's [durationMs] is known (> 0).
     */
    fun positionAfter(elapsedMs: Long, durationMs: Long = 0): Long {
        val position = if (state == PlayState.PLAYING) positionMs + elapsedMs * rate / 1000 else positionMs
        return if (durationMs > 0) position.coerceIn(0, durationMs) else position.coerceAtLeast(0)
    }

    companion object {
        fun rateFor(playing: Boolean, speed: Float): Int = when {
            !playing -> 0
            speed.isNaN() -> 1000 // a player reporting nonsense: assume normal speed (roundToInt throws on NaN)
            else -> (speed * 1000f).roundToInt().coerceIn(0, 0xFFFF)
        }
    }
}

/** When does a PLAYBACK update need to go out (besides the 5 s heartbeat)? */
object PlaybackSync {
    /**
     * Position disagreement worth a fresh PLAYBACK. Small enough that lyrics never run a third of
     * a second off the music, big enough that clock jitter doesn't send one every second. Was
     * 750 ms before lyrics sync work (docs/LYRICS-SYNC.md).
     */
    const val DRIFT_TOLERANCE_MS = 300L

    /**
     * How long a PLAYBACK frame takes to reach the display and be read: queue, a Bluetooth
     * connection interval or two, and the display's loop. A playing position goes out this far
     * ahead so the display's lyrics line up with what the phone plays now. Not the delay of
     * Bluetooth headphones: that one differs per pair, so the per-song lyrics nudge covers it.
     */
    const val LINK_LEAD_MS = 60L

    /** The position to send: [positionMs] plus [LINK_LEAD_MS] while [playing]. */
    fun sendPosition(positionMs: Long, playing: Boolean): Long =
        if (playing) positionMs + LINK_LEAD_MS else positionMs

    /**
     * True when the device's picture ([sent] at [sentAtMs]) differs from [current] (sampled at
     * [nowMs]) in state, rate or actions, or its extrapolated position (clamped to the track's
     * [durationMs] like the device does) is off by more than [DRIFT_TOLERANCE_MS].
     */
    fun needsUpdate(
        sent: PlaybackWire?,
        sentAtMs: Long,
        current: PlaybackWire,
        nowMs: Long,
        durationMs: Long = 0,
    ): Boolean {
        if (sent == null) return true
        if (sent.state != current.state || sent.rate != current.rate || sent.actions != current.actions) return true
        val expected = sent.positionAfter((nowMs - sentAtMs).coerceAtLeast(0), durationMs)
        return abs(expected - current.positionMs) > DRIFT_TOLERANCE_MS
    }

    /** True when the periodic PLAYBACK heartbeat (§6) is due. */
    fun heartbeatDue(lastSentAtMs: Long, nowMs: Long, playing: Boolean): Boolean =
        playing && nowMs - lastSentAtMs >= Protocol.PLAYBACK_HEARTBEAT_MS
}
