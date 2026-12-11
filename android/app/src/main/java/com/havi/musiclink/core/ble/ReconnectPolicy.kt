package com.havi.musiclink.core.ble

// Pure Kotlin (no android.*): unit-tested on the JVM.

/**
 * Reconnect bookkeeping for [ConnectionManager]: exponential backoff (1, 2, 4 … 30 s) and the
 * switch to `autoConnect` after repeated failures. A link that dropped soon after coming up
 * counts as a failure, so a device that disconnects right after every connect doesn't make us
 * reconnect in a tight 1 s loop.
 */
class ReconnectPolicy(
    private val stableLinkMs: Long = 30_000,
    private val autoConnectAfterFailures: Int = 3,
    private val maxBackoffMs: Long = 30_000,
) {
    /** Consecutive failures since the last stable link. */
    var failures: Int = 0
        private set

    /** The upcoming attempt, starting at 1 (shown in ConnectionState.Connecting). */
    val attempt: Int get() = failures + 1

    /** After a few failed direct connects, let the controller wait for the device instead. */
    val useAutoConnect: Boolean get() = failures >= autoConnectAfterFailures

    fun onConnectFailed() {
        failures++
    }

    /** The link was up for [upMillis] and went down. */
    fun onLinkEnded(upMillis: Long) {
        failures = if (upMillis >= stableLinkMs) 0 else failures + 1
    }

    fun reset() {
        failures = 0
    }

    /** Wait before the next attempt: 1 s after a stable link or a first failure, doubling up to the cap. */
    fun backoffMs(): Long = (1_000L shl (failures - 1).coerceIn(0, 5)).coerceAtMost(maxBackoffMs)
}
