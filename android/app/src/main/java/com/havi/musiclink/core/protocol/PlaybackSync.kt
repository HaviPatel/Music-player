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

    /** The ESP32's extrapolation of this frame [elapsedMs] after receiving it (§3.1). */
    fun positionAfter(elapsedMs: Long): Long =
        if (state == PlayState.PLAYING) positionMs + elapsedMs * rate / 1000 else positionMs

    companion object {
        fun rateFor(playing: Boolean, speed: Float): Int =
            if (playing) (speed * 1000f).roundToInt().coerceIn(0, 0xFFFF) else 0
    }
}

/** When does a PLAYBACK update need to go out (besides the 5 s heartbeat)? */
object PlaybackSync {
    /** Position disagreement that counts as a seek rather than clock jitter. */
    const val DRIFT_TOLERANCE_MS = 750L

    /**
     * True when the device's picture ([sent] at [sentAtMs]) differs from [current] (sampled at
     * [nowMs]) in state, rate or actions, or its extrapolated position is off by more than
     * [DRIFT_TOLERANCE_MS].
     */
    fun needsUpdate(sent: PlaybackWire?, sentAtMs: Long, current: PlaybackWire, nowMs: Long): Boolean {
        if (sent == null) return true
        if (sent.state != current.state || sent.rate != current.rate || sent.actions != current.actions) return true
        val expected = sent.positionAfter((nowMs - sentAtMs).coerceAtLeast(0))
        return abs(expected - current.positionMs) > DRIFT_TOLERANCE_MS
    }

    /** True when the periodic PLAYBACK heartbeat (§6) is due. */
    fun heartbeatDue(lastSentAtMs: Long, nowMs: Long, playing: Boolean): Boolean =
        playing && nowMs - lastSentAtMs >= Protocol.PLAYBACK_HEARTBEAT_MS
}
