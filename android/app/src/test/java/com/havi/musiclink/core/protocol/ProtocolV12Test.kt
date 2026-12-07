package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** §10 (v1.2) against docs/protocol-vectors.json; hex copied verbatim from that file. */
class ProtocolV12Test {
    private object V {
        const val UPDATE_MODE = "60105a74387351326d4e34765863374c7041"
        const val UPDATE_STATUS_READY = "84000e4d757369634c696e6b2d31413242"
        const val UPDATE_STATUS_NO_UPDATER = "840100"
        const val INFO_V12 = "0101dc00dc00006000001f00104d757369634c696e6b20433320312e3200201b6e6f77706c6179696e672d633340312e322e302b33663261316230"
        const val INFO_V12_NO_LYRICS = "0101dc00dc00006000001300104d757369634c696e6b20433320312e3200001b6e6f77706c6179696e672d633340312e322e302b33663261316230"
        const val INFO_V11 = "0101dc00dc00006000000f00104d757369634c696e6b20433320312e310020"
        const val BUILD = "nowplaying-c3@1.2.0+3f2a1b0"
    }

    @Test
    fun updateModeMatchesTheVector() {
        assertEquals(V.UPDATE_MODE, hex(PhoneFrames.updateMode("Zt8sQ2mN4vXc7LpA")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun updateModeRefusesBadSecrets() {
        PhoneFrames.updateMode("short")
    }

    @Test
    fun secrets() {
        assertTrue(UpdateSecrets.isValid("abcdefgh"))
        assertTrue(UpdateSecrets.isValid("Z".repeat(63)))
        for (bad in listOf("", "abc1234", "a".repeat(64), "has space1", "dash-dash-1", "café1234")) {
            assertFalse(bad, UpdateSecrets.isValid(bad))
        }
        val random = Random(42)
        val seen = HashSet<String>()
        repeat(200) {
            val s = UpdateSecrets.generate(random)
            assertEquals(20, s.length)
            assertTrue(s, UpdateSecrets.isValid(s))
            seen += s
        }
        assertEquals("secrets don't repeat", 200, seen.size)
        assertEquals(8, UpdateSecrets.generate(random, 8).length)
    }

    @Test
    fun updateStatusDecodes() {
        val ready = DeviceMessage.decode(bytes(V.UPDATE_STATUS_READY)) as DeviceMessage.UpdateStatus
        assertEquals(UpdateStatusCode.READY, ready.status)
        assertEquals("MusicLink-1A2B", ready.ssid)
        assertEquals(V.UPDATE_STATUS_READY, hex(ready.encode()))
        val none = DeviceMessage.decode(bytes(V.UPDATE_STATUS_NO_UPDATER)) as DeviceMessage.UpdateStatus
        assertEquals(UpdateStatusCode.NO_UPDATER, none.status)
        assertEquals("", none.ssid)
        // unknown status: kept, readable as null; trailing bytes ignored; truncated: dropped
        val odd = DeviceMessage.decode(bytes("840900ff")) as DeviceMessage.UpdateStatus
        assertNull(odd.status)
        assertEquals(9, odd.code)
        assertNull(DeviceMessage.decode(bytes("8400")))
        assertNull(DeviceMessage.decode(bytes("84000e4d75")))
    }

    @Test
    fun infoWithBuildId() {
        val info = DeviceInfoCodec.decode(bytes(V.INFO_V12))!!
        assertTrue(info.supportsUpdateMode)
        assertTrue(info.supportsLyrics)
        assertEquals(8192, info.maxLyricsBytes)
        assertEquals(V.BUILD, info.buildId)
        assertEquals("MusicLink C3 1.2", info.firmwareName)
        assertEquals(V.INFO_V12, hex(DeviceInfoCodec.encode(info)))

        val noLyrics = DeviceInfoCodec.decode(bytes(V.INFO_V12_NO_LYRICS))!!
        assertTrue(noLyrics.supportsUpdateMode)
        assertFalse(noLyrics.supportsLyrics)
        assertEquals(0, noLyrics.maxLyricsBytes)
        assertEquals(V.BUILD, noLyrics.buildId)
        assertEquals(V.INFO_V12_NO_LYRICS, hex(DeviceInfoCodec.encode(noLyrics)))

        // v1.1 firmware: no bit 4, no build id, and the encoding stays the v1.1 one
        val old = DeviceInfoCodec.decode(bytes(V.INFO_V11))!!
        assertFalse(old.supportsUpdateMode)
        assertEquals("", old.buildId)
        assertEquals(V.INFO_V11, hex(DeviceInfoCodec.encode(old)))
    }

    @Test
    fun cutOffNameStopsTheOptionalFields() {
        // The name says 16 bytes but only "ABCD" follows: those bytes must not become maxLyricsBytes.
        val fixed = DeviceInfoCodec.encode(DeviceInfo(1, ArtFormat.JPEG, 220, 220, 24576, true, true, 0, "x")).copyOf(12)
        val info = DeviceInfoCodec.decode(fixed + byteArrayOf(16) + "ABCD".toByteArray())!!
        assertEquals("", info.firmwareName)
        assertEquals(0, info.maxLyricsBytes)
        assertFalse(info.supportsLyrics)
        assertEquals("", info.buildId)
        // A complete empty name is still fine, with what follows it.
        val empty = DeviceInfoCodec.decode(fixed + byteArrayOf(0, 0x00, 0x20))!! // u16 little-endian: 8192
        assertEquals(8192, empty.maxLyricsBytes)
    }

    @Test
    fun longBuildIdsAreCut() {
        val info = DeviceInfo(1, ArtFormat.JPEG, 220, 220, 24576, true, true, 0, "x", buildId = "b".repeat(100))
        val decoded = DeviceInfoCodec.decode(DeviceInfoCodec.encode(info))!!
        assertEquals("b".repeat(Protocol.MAX_BUILD_ID_BYTES), decoded.buildId)
    }

    @Test
    fun updateModeGoesRightAfterHello() {
        val scheduler = LinkScheduler { PhoneFrames.playback(1, 0, 1000, 0) }
        scheduler.queuePlayback()
        scheduler.queueTrack(PhoneFrames.track(1, 1000, "t", "a", "", ""))
        scheduler.queueUpdateMode(PhoneFrames.updateMode("abcdefgh"))
        scheduler.queueHello(PhoneFrames.hello())
        val kinds = generateSequence { scheduler.next() }.map { it.kind }.toList()
        assertEquals(
            listOf(LinkScheduler.Kind.HELLO, LinkScheduler.Kind.UPDATE_MODE, LinkScheduler.Kind.TRACK, LinkScheduler.Kind.PLAYBACK),
            kinds,
        )
        assertTrue(scheduler.isIdle)
        scheduler.queueUpdateMode(PhoneFrames.updateMode("abcdefgh"))
        assertFalse(scheduler.isIdle)
        scheduler.clear()
        assertTrue(scheduler.isIdle)
    }
}
