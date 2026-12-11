package com.havi.musiclink.core.ble

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GattOperationQueueTest {

    private sealed interface Ev {
        data class Mtu(val mtu: Int) : Ev
        data class Written(val id: Int) : Ev
    }

    private val queue = GattOperationQueue<Ev>()

    @Test
    fun operationsAreSerialized() = runTest {
        val started = mutableListOf<String>()
        val first = async {
            queue.run("first", 1_000, { it is Ev.Written }) { started += "first"; StartResult.Started }
        }
        val second = async {
            queue.run("second", 1_000, { it is Ev.Mtu }) { started += "second"; StartResult.Started }
        }
        runCurrent()
        assertEquals(listOf("first"), started) // second waits for first's callback

        assertFalse(queue.onEvent(Ev.Mtu(185))) // not what "first" is waiting for
        assertTrue(queue.onEvent(Ev.Written(1)))
        runCurrent()
        assertEquals(listOf("first", "second"), started)
        assertTrue(queue.onEvent(Ev.Mtu(247)))
        assertEquals(Ev.Written(1), first.await())
        assertEquals(Ev.Mtu(247), second.await())
    }

    @Test
    fun timeoutReleasesTheQueue() = runTest {
        val first = async {
            runCatching { queue.run("mtu", 2_000, { it is Ev.Mtu }) { StartResult.Started } }
        }
        advanceTimeBy(2_001)
        val failure = first.await().exceptionOrNull()
        assertTrue(failure is GattException)
        assertTrue(failure!!.message!!.contains("timed out"))

        // A late callback for the timed-out op is ignored; the next op works.
        assertFalse(queue.onEvent(Ev.Mtu(23)))
        val next = async { queue.run("write", 1_000, { it is Ev.Written }) { StartResult.Started } }
        runCurrent()
        assertTrue(queue.onEvent(Ev.Written(2)))
        assertEquals(Ev.Written(2), next.await())
    }

    @Test
    fun cancelledCallerKeepsTheQueueUntilTheAnswer() = runTest {
        val started = mutableListOf<String>()
        // e.g. Diagnostics closing during an RSSI read: Android still has the request.
        val rssi = async { queue.run("rssi", 2_000, { it is Ev.Mtu }) { started += "rssi"; StartResult.Started } }
        runCurrent()
        rssi.cancel()
        val write = async { queue.run("write", 1_000, { it is Ev.Written }) { started += "write"; StartResult.Started } }
        runCurrent()
        assertEquals(listOf("rssi"), started) // the write waits for the RSSI answer
        assertTrue(queue.onEvent(Ev.Mtu(-60)))
        runCurrent()
        assertEquals(listOf("rssi", "write"), started)
        assertTrue(rssi.isCancelled)
        assertTrue(queue.onEvent(Ev.Written(3)))
        assertEquals(Ev.Written(3), write.await())
    }

    @Test
    fun busyIsRetriedThenFails() = runTest {
        var attempts = 0
        val result = async {
            queue.run("write", 1_000, { it is Ev.Written }, busyRetries = 3, busyDelayMs = 5) {
                attempts++
                if (attempts < 3) StartResult.Busy else StartResult.Started
            }
        }
        advanceTimeBy(100)
        assertEquals(3, attempts)
        assertTrue(queue.onEvent(Ev.Written(3)))
        assertEquals(Ev.Written(3), result.await())

        attempts = 0
        val failing = runCatching {
            queue.run("write", 1_000, { it is Ev.Written }, busyRetries = 2, busyDelayMs = 5) {
                attempts++
                StartResult.Busy
            }
        }
        assertEquals(3, attempts)
        assertTrue(failing.exceptionOrNull()!!.message!!.contains("busy"))
    }

    @Test
    fun startFailureThrows() = runTest {
        val failure = runCatching { queue.run("discover", 1_000, { true }) { StartResult.Failed("returned false") } }
        assertEquals("discover failed: returned false", failure.exceptionOrNull()!!.message)
    }

    @Test
    fun closeFailsPendingAndFutureOperations() = runTest {
        val pendingOp = async { runCatching { queue.run("read", 10_000, { true }) { StartResult.Started } } }
        runCurrent()
        queue.close(GattException("Disconnected (status 8)", 8))
        val failure = pendingOp.await().exceptionOrNull()
        assertTrue(failure is GattException)
        assertEquals(8, (failure as GattException).status)

        try {
            queue.run("write", 1_000, { true }) {
                fail("must not start after close")
                StartResult.Started
            }
            fail("expected GattException")
        } catch (expected: GattException) {
            assertTrue(queue.isClosed)
        }
    }

    @Test
    fun eventsFromOtherThreadsComplete() = runTest {
        val op = async { queue.run("write", 5_000, { it is Ev.Written }) { StartResult.Started } }
        runCurrent()
        val thread = Thread { queue.onEvent(Ev.Written(7)) }
        thread.start()
        thread.join()
        assertEquals(Ev.Written(7), op.await())
    }
}
