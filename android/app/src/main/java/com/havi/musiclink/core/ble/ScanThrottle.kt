package com.havi.musiclink.core.ble

// Pure Kotlin (no android.*): unit-tested on the JVM.

/**
 * Android silently returns no results for the 6th scan started within 30 s (it doesn't even call
 * onScanFailed on most versions). Keeping to [maxStarts] per [windowMs] leaves headroom.
 */
class ScanThrottle(private val maxStarts: Int = 4, private val windowMs: Long = 30_000) {
    private val starts = ArrayDeque<Long>()

    /** How long a scan start at [nowMs] must wait (0 = may start now). */
    fun delayBeforeStart(nowMs: Long): Long {
        while (starts.isNotEmpty() && nowMs - starts.first() >= windowMs) starts.removeFirst()
        return if (starts.size < maxStarts) 0 else starts.first() + windowMs - nowMs
    }

    fun recordStart(nowMs: Long) {
        starts.addLast(nowMs)
    }
}
