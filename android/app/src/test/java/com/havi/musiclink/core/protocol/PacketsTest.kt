package com.havi.musiclink.core.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PacketsTest {

    private fun packet(start: Boolean, end: Boolean, seq: Int, vararg payload: Int): ByteArray {
        val header = (if (start) 0x80 else 0) or (if (end) 0x40 else 0) or (seq and 0x3F)
        return byteArrayOf(header.toByte()) + ByteArray(payload.size) { payload[it].toByte() }
    }

    @Test
    fun sequenceWrapsAcrossFrames() {
        val writer = PacketWriter(initialSeq = 62)
        val packets = writer.packetize(ByteArray(30) { it.toByte() }, maxPacketSize = 11)
        assertEquals(listOf(0x80 or 62, 63, 0x40 or 0), packets.map { it[0].toInt() and 0xFF })
        assertEquals(1, writer.nextSeq)
    }

    @Test
    fun fragmentsRespectMaxPacketSize() {
        val frame = ByteArray(1000) { it.toByte() }
        val packets = PacketWriter().packetize(frame, Protocol.maxPacketSize(185))
        assertTrue(packets.all { it.size <= 182 })
        val reader = PacketReader()
        val frames = packets.mapNotNull { reader.feed(it) }
        assertEquals(1, frames.size)
        assertArrayEquals(frame, frames[0])
    }

    @Test
    fun orphanContinuationIsDropped() {
        val reader = PacketReader()
        assertNull(reader.feed(packet(start = false, end = true, seq = 0, 0x82)))
        assertEquals(1L, reader.droppedPackets)
        // The next frame is still accepted.
        assertArrayEquals(byteArrayOf(0x82.toByte()), reader.feed(packet(start = true, end = true, seq = 1, 0x82)))
    }

    @Test
    fun startDiscardsPartialFrame() {
        val reader = PacketReader()
        assertNull(reader.feed(packet(start = true, end = false, seq = 0, 0x80, 0x01)))
        val frame = reader.feed(packet(start = true, end = true, seq = 1, 0x82))
        assertArrayEquals(byteArrayOf(0x82.toByte()), frame)
        assertEquals(1L, reader.droppedFrames)
    }

    @Test
    fun sequenceGapDropsPartialFrameAndContinuations() {
        val reader = PacketReader()
        assertNull(reader.feed(packet(start = true, end = false, seq = 0, 0x80, 0x03)))
        // seq 1 lost; seq 2 is a continuation -> partial frame and this packet are dropped.
        assertNull(reader.feed(packet(start = false, end = true, seq = 2, 0, 0, 0, 0)))
        assertEquals(1L, reader.sequenceGaps)
        assertEquals(1L, reader.droppedFrames)
        assertEquals(1L, reader.droppedPackets)
        // Following in-sequence continuation has no frame in progress -> dropped as well.
        assertNull(reader.feed(packet(start = false, end = true, seq = 3, 0)))
        assertEquals(2L, reader.droppedPackets)
    }

    @Test
    fun sequenceGapWithStartAdoptsNewBaseline() {
        val reader = PacketReader()
        assertNull(reader.feed(packet(start = true, end = false, seq = 0, 0x80, 0x04)))
        // Gap (expected 1, got 40) but START: partial dropped, this frame accepted, baseline = 40.
        assertNull(reader.feed(packet(start = true, end = false, seq = 40, 0x80, 0x06)))
        val frame = reader.feed(packet(start = false, end = true, seq = 41, 0x90, 0x5f, 0x01, 0x00))
        assertArrayEquals(bytes("8006905f0100"), frame)
        assertEquals(DeviceMessage.Command(6, 90_000), DeviceMessage.decode(frame!!))
        assertEquals(1L, reader.sequenceGaps)
        assertEquals(1L, reader.droppedFrames)
    }

    @Test
    fun sequenceWrapIsNotAGap() {
        val reader = PacketReader()
        // Bring the reader to seq 63 with single-packet frames, then wrap to 0.
        for (seq in 0..63) assertArrayEquals(byteArrayOf(0x82.toByte()), reader.feed(packet(true, true, seq, 0x82)))
        assertNull(reader.feed(packet(start = true, end = false, seq = 0, 0x81, 7)))
        val frame = reader.feed(packet(start = false, end = true, seq = 1, 0, 0, 0, 0))
        assertEquals(DeviceMessage.ArtStatus(7, 0), DeviceMessage.decode(frame!!))
        assertEquals(0L, reader.sequenceGaps)
    }

    @Test
    fun oversizedFrameIsDropped() {
        val reader = PacketReader()
        val writer = PacketWriter()
        val tooBig = ByteArray(Protocol.MAX_FRAME_BYTES + 1) { 0x21 }
        val packets = writer.packetize(tooBig, Protocol.maxPacketSize(517))
        assertTrue(packets.mapNotNull { reader.feed(it) }.isEmpty())
        assertEquals(1L, reader.droppedFrames)

        // Exactly 2048 bytes is fine, and the reader recovers for the next frame.
        val maxSize = ByteArray(Protocol.MAX_FRAME_BYTES) { 0x21 }
        val frames = writer.packetize(maxSize, Protocol.maxPacketSize(517)).mapNotNull { reader.feed(it) }
        assertEquals(1, frames.size)
        assertArrayEquals(maxSize, frames[0])
    }

    @Test
    fun packetsNeverExceedMaxAttributeLength() {
        // BLE caps attribute values at 512 bytes even when the negotiated MTU is 517.
        assertEquals(512, Protocol.maxPacketSize(517))
        assertEquals(512, Protocol.maxPacketSize(515))
        assertEquals(511, Protocol.maxPacketSize(514))
        val packets = PacketWriter().packetize(ByteArray(Protocol.MAX_FRAME_BYTES) { 1 }, Protocol.maxPacketSize(517))
        assertTrue(packets.all { it.size <= Protocol.MAX_ATTRIBUTE_BYTES })
    }

    @Test
    fun emptyPacketIsIgnored() {
        val reader = PacketReader()
        assertNull(reader.feed(ByteArray(0)))
        assertEquals(1L, reader.droppedPackets)
    }

    @Test
    fun chunkDataSizeFillsOnePacket() {
        assertEquals(502, ArtMath.chunkDataSize(517))
        assertEquals(502, ArtMath.chunkDataSize(515))
        assertEquals(10, ArtMath.chunkDataSize(23))
        for (mtu in listOf(23, 64, 185, 247, 512, 515, 517)) {
            val size = ArtMath.chunkDataSize(mtu)
            val frame = PhoneFrames.artChunk(1, 0, ByteArray(size))
            val packets = PacketWriter().packetize(frame, Protocol.maxPacketSize(mtu))
            assertEquals("mtu $mtu", 1, packets.size)
            assertEquals("mtu $mtu", minOf(mtu - 3, Protocol.MAX_ATTRIBUTE_BYTES), packets[0].size)
        }
    }
}
