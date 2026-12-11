package com.havi.musiclink.core.ble

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

// Pure Kotlin + coroutines (no android.*): unit-tested on the JVM.

/** A GATT failure worth retrying (link loss, timeout, stack hiccup such as status 133). */
open class GattException(message: String, val status: Int? = null) : Exception(message)

/** A failure that reconnecting won't fix (wrong device, incompatible firmware, missing permission). */
class PermanentLinkException(message: String) : GattException(message)

/** How an operation's start call went. */
sealed interface StartResult {
    data object Started : StartResult

    /** The stack is busy with something else; try again shortly. */
    data object Busy : StartResult

    data class Failed(val reason: String) : StartResult
}

/**
 * Serializes GATT operations. Android allows one outstanding operation per `BluetoothGatt`:
 * starting another before the previous callback arrives silently fails or is dropped.
 *
 * [run] holds the queue until a callback event accepted by the operation arrives through
 * [onEvent] (from any thread, e.g. a binder thread) or the timeout expires.
 */
class GattOperationQueue<E : Any> {
    private class Pending<E : Any>(val accepts: (E) -> Boolean) {
        val result = CompletableDeferred<E>()
    }

    private val mutex = Mutex()
    private val pending = AtomicReference<Pending<E>?>(null)

    @Volatile
    private var closedCause: GattException? = null

    val isClosed: Boolean get() = closedCause != null

    /**
     * Runs one operation: [start] issues it (returning [StartResult.Busy] makes us retry up to
     * [busyRetries] times, [busyDelayMs] apart), then we wait up to [timeoutMs] for an event
     * matching [accepts].
     */
    suspend fun run(
        name: String,
        timeoutMs: Long,
        accepts: (E) -> Boolean,
        busyRetries: Int = 20,
        busyDelayMs: Long = 10,
        start: () -> StartResult,
    ): E = mutex.withLock { runLocked(name, timeoutMs, accepts, busyRetries, busyDelayMs, start) }

    private suspend fun runLocked(
        name: String,
        timeoutMs: Long,
        accepts: (E) -> Boolean,
        busyRetries: Int,
        busyDelayMs: Long,
        start: () -> StartResult,
    ): E {
        var busyCount = 0
        while (true) {
            ensureOpen()
            val op = Pending(accepts)
            pending.set(op)
            try {
                // close() may have run between ensureOpen() and set(): it would have missed `op`.
                ensureOpen()
                when (val started = start()) {
                    StartResult.Started -> {
                        // Android has the request now: keep the queue until its answer (or the
                        // timeout) even if the caller is cancelled (e.g. Diagnostics closing during
                        // an RSSI read), or the next operation would start while this one is still
                        // outstanding and fail as "busy". close() still ends the wait at once.
                        val event = withContext(NonCancellable) { withTimeoutOrNull(timeoutMs) { op.result.await() } }
                        currentCoroutineContext().ensureActive()
                        return event ?: throw GattException("$name timed out after $timeoutMs ms")
                    }
                    StartResult.Busy -> {
                        if (++busyCount > busyRetries) throw GattException("$name: Bluetooth stack busy")
                    }
                    is StartResult.Failed -> throw GattException("$name failed: ${started.reason}")
                }
            } finally {
                pending.compareAndSet(op, null)
            }
            delay(busyDelayMs)
        }
    }

    /** Delivers a callback event; returns true if it completed the pending operation. Thread-safe. */
    fun onEvent(event: E): Boolean {
        val op = pending.get() ?: return false
        if (!op.accepts(event)) return false
        return op.result.complete(event)
    }

    /** Fails the pending operation and every later one (link lost / client closed). */
    fun close(cause: GattException) {
        if (closedCause == null) closedCause = cause
        pending.getAndSet(null)?.result?.completeExceptionally(cause)
    }

    private fun ensureOpen() {
        closedCause?.let { throw GattException(it.message ?: "GATT closed", it.status) }
    }
}
