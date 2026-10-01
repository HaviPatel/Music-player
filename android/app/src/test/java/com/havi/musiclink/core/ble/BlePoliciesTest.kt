package com.havi.musiclink.core.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlePoliciesTest {

    @Test
    fun backoffDoublesUpTo30sAndSwitchesToAutoConnect() {
        val policy = ReconnectPolicy()
        assertEquals(1, policy.attempt)
        assertEquals(1_000, policy.backoffMs())
        val waits = (1..7).map {
            policy.onConnectFailed()
            policy.backoffMs()
        }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), waits)
        assertEquals(8, policy.attempt)
        assertTrue(policy.useAutoConnect)
        policy.reset()
        assertFalse(policy.useAutoConnect)
    }

    @Test
    fun shortLivedLinksCountAsFailures() {
        val policy = ReconnectPolicy(stableLinkMs = 30_000)
        // A device that drops the link 2 s after every connect: backoff keeps growing.
        repeat(4) { policy.onLinkEnded(upMillis = 2_000) }
        assertEquals(4, policy.failures)
        assertEquals(8_000, policy.backoffMs())
        assertTrue(policy.useAutoConnect)

        // A link that stayed up long enough resets everything: reconnect after 1 s.
        policy.onLinkEnded(upMillis = 45_000)
        assertEquals(0, policy.failures)
        assertEquals(1, policy.attempt)
        assertEquals(1_000, policy.backoffMs())
        assertFalse(policy.useAutoConnect)
    }

    @Test
    fun scanStartsAreRationedPer30Seconds() {
        val throttle = ScanThrottle(maxStarts = 4, windowMs = 30_000)
        for (t in listOf(0L, 1_000L, 2_000L, 3_000L)) {
            assertEquals(0, throttle.delayBeforeStart(t))
            throttle.recordStart(t)
        }
        // 5th start at 4 s must wait until the 1st falls out of the window (30 s).
        assertEquals(26_000, throttle.delayBeforeStart(4_000))
        assertEquals(1, throttle.delayBeforeStart(29_999))
        assertEquals(0, throttle.delayBeforeStart(30_000))
        throttle.recordStart(30_000)
        // Window now holds 1 s, 2 s, 3 s, 30 s: the next start waits for the 1 s one to expire.
        assertEquals(1_000, throttle.delayBeforeStart(30_000))
    }

    @Test
    fun congestedWritesAreAcceptedOthersAreNot() {
        assertTrue(GattStatus.writeAccepted(0x00))
        assertTrue(GattStatus.writeAccepted(0x8F)) // GATT_CONNECTION_CONGESTED: queued, must not be re-sent
        assertFalse(GattStatus.writeAccepted(0x85))
        assertFalse(GattStatus.writeAccepted(0x101))
        assertEquals("connection congested", GattStatus.describe(0x8F))
    }
}
