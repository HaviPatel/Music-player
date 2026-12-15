package com.havi.musiclink.core.art

import kotlin.math.floor
import kotlin.math.sin

// Pure Kotlin (no android.*): unit-tested on the JVM; tools/depth-covers/preview.py draws the same curve.

/**
 * The 3D cover's beat (Now Playing): a 0..1 pulse that makes the cover zoom in a touch and its
 * nearest parts catch light. Locked to the song the way the display's eyes are (PROTOCOL.md §12):
 * beats = position x bpm / 60000 from the song's start, every other beat above [FAST_BPM]. Without
 * a tempo it breathes slowly instead of faking a beat.
 */
object LiveCoverBeat {
    const val FAST_BPM = 135.0

    /** The pulse at [positionMs] for [bpm] (0 = unknown: a breath from [timeSec]). */
    fun pulse(positionMs: Long, bpm: Double, timeSec: Double): Float {
        if (!(bpm > 0.0)) return (0.25 + 0.15 * sin(timeSec * 2.4)).toFloat()
        val perMinute = if (bpm > FAST_BPM) bpm / 2 else bpm
        val beats = positionMs.coerceAtLeast(0) * perMinute / 60_000.0
        val fall = 1.0 - (beats - floor(beats)) // 1 right on the beat, easing to 0 before the next
        return (fall * fall * fall).toFloat()
    }
}
