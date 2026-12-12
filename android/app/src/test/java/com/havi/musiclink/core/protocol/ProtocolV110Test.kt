package com.havi.musiclink.core.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** §18 (v1.10 living covers): COVER_MOTION and INFO features2 bit 4, against docs/protocol-vectors.json. */
class ProtocolV110Test {
    private val trackId = 0x51319466L
    private val artCrc = 0x0da62e3cL

    @Test
    fun coverMotionMatchesTheVector() {
        val frame = PhoneFrames.coverMotion(
            trackId, artCrc, 220,
            listOf(
                MotionRegion(MotionRule.SPIN, 16, 0, listOf(MotionPatch(45, 150, 40, 40))),
                MotionRegion(
                    MotionRule.TWINKLE, 7, 0,
                    listOf(MotionPatch(10, 20, 2, 2), MotionPatch(30, 20, 3, 2, intArrayOf(1, 4))),
                ),
            ),
        )
        assertEquals("15669431513c2ea60ddc02011000012d9628280000040700020a14020200001e14030202000104", hex(frame))
    }

    @Test
    fun coverMotionNone() {
        assertEquals("1566943151000000000000", hex(PhoneFrames.coverMotion(trackId, 0, 0, emptyList())))
        assertEquals("1566943151000000000000", hex(CoverMotionFrames.encode(trackId, 0, 0, emptyList())))
    }

    @Test
    fun infoBit4() {
        val info = DeviceInfoCodec.decode(
            bytes(
                "0101dc00dc0000600000ff00114d757369634c696e6b20433320312e313000201b6e6f77706c6179696e672d6333" +
                    "40312e392e302b33663261316230130040f0004001",
            ),
        )!!
        assertTrue(info.supportsCoverMotion)
        assertTrue(info.supportsShows)
        val back = DeviceInfoCodec.decode(DeviceInfoCodec.encode(info))!!
        assertTrue(back.supportsCoverMotion)
        assertFalse(DeviceInfoCodec.decode(DeviceInfoCodec.encode(info.copy(supportsCoverMotion = false)))!!.supportsCoverMotion)
    }

    @Test
    fun patchRunsFromAMask() {
        // 3 × 2 box: out, in in in in, out → runs 1, 4 (the last "out" is implied)
        val mask = booleanArrayOf(false, true, true, true, true, false)
        assertArrayEquals(intArrayOf(1, 4), MotionPatch.of(mask, 3, 0, 0, 3, 2).runs)
        // all of it moves: no runs
        assertEquals(0, MotionPatch.of(BooleanArray(6) { true }, 3, 0, 0, 3, 2).runs.size)
        // a run over 255 is split with an empty run of the other kind
        val wide = BooleanArray(300) { it >= 1 }
        assertArrayEquals(intArrayOf(1, 255, 0, 44), MotionPatch.of(wide, 300, 0, 0, 300, 1).runs)
    }

    @Test
    fun encodeFitsTheLimits() {
        val many = (0 until 400).map { MotionPatch(it % 200, it / 200, 1, 1) }
        val frame = CoverMotionFrames.encode(trackId, artCrc, 220, listOf(MotionRegion(MotionRule.TWINKLE, 7, 0, many)))
        assertTrue(frame.size <= Protocol.MAX_FRAME_BYTES)
        assertEquals(1, frame[10].toInt()) // one region kept
        assertEquals(CoverMotionFrames.MAX_PATCHES, frame[14].toInt() and 0xFF)
        // too many regions: the first eight are kept
        val nine = (0 until 9).map { MotionRegion(MotionRule.PULSE, 6, 0, listOf(MotionPatch(it, 0, 2, 2))) }
        assertEquals(8, CoverMotionFrames.encode(trackId, artCrc, 220, nine)[10].toInt())
    }

    @Test
    fun motionGoesAfterItsCover() {
        val s = LinkScheduler { null }
        val art = ArtTransfer(1, trackId, 1, 220, 220, ByteArray(10), 5, chunkSize = 8)
        s.queueArtTransfer(art)
        s.queueMotion(byteArrayOf(0x15))
        val kinds = generateSequence { s.next() }.map { it.kind }.toList()
        assertEquals(
            listOf(LinkScheduler.Kind.ART_BEGIN, LinkScheduler.Kind.ART_CHUNK, LinkScheduler.Kind.ART_CHUNK, LinkScheduler.Kind.ART_END, LinkScheduler.Kind.MOTION),
            kinds,
        )
        // held with the other bulk, and a new cover drops the old cover's motion
        s.queueMotion(byteArrayOf(0x15))
        assertTrue(s.hasBulk)
        assertEquals(null, s.next(allowBulk = false))
        s.queueArtClear(byteArrayOf(0x13))
        assertEquals(LinkScheduler.Kind.ART_CLEAR, s.next()!!.kind)
        assertEquals(null, s.next())
        assertTrue(s.isIdle)
    }
}
