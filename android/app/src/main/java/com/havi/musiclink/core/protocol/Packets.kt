package com.havi.musiclink.core.protocol

import java.io.ByteArrayOutputStream

private const val START = 0x80
private const val END = 0x40
private const val SEQ_MASK = 0x3F

/**
 * Splits frames into packets (§2). One instance per connection and direction: the 6-bit
 * sequence number starts at 0 and increments for every packet, across frames.
 */
class PacketWriter(initialSeq: Int = 0) {
    var nextSeq: Int = initialSeq and SEQ_MASK
        private set

    fun reset(seq: Int = 0) {
        nextSeq = seq and SEQ_MASK
    }

    /** Packets for one [frame]; each is at most [maxPacketSize] bytes (`min(MTU − 3, 512)`). */
    fun packetize(frame: ByteArray, maxPacketSize: Int): List<ByteArray> {
        require(maxPacketSize >= 2) { "maxPacketSize must leave room for a fragment" }
        val maxFragment = maxPacketSize - 1
        val packets = ArrayList<ByteArray>((frame.size + maxFragment - 1) / maxFragment + 1)
        var position = 0
        do {
            val length = minOf(maxFragment, frame.size - position)
            var header = nextSeq
            if (position == 0) header = header or START
            if (position + length >= frame.size) header = header or END
            val packet = ByteArray(length + 1)
            packet[0] = header.toByte()
            System.arraycopy(frame, position, packet, 1, length)
            packets += packet
            position += length
            nextSeq = (nextSeq + 1) and SEQ_MASK
        } while (position < frame.size)
        return packets
    }
}

/**
 * Reassembles packets into frames following §2 exactly:
 * - START discards any partial frame and begins a new one;
 * - a continuation packet with no frame in progress is dropped;
 * - a SEQ other than `last + 1 (mod 64)` drops the partial frame; if that packet has START
 *   it is accepted and its SEQ becomes the new baseline;
 * - a frame growing beyond [maxFrameBytes] is dropped;
 * - END completes the frame.
 */
class PacketReader(private val maxFrameBytes: Int = Protocol.MAX_FRAME_BYTES) {
    private val buffer = ByteArrayOutputStream(64)
    private var inFrame = false
    private var expectedSeq = 0

    /** Packets ignored (orphan continuations, packets of an oversized frame, empty packets). */
    var droppedPackets: Long = 0
        private set

    /** Partial frames thrown away (sequence gap, superseded by START, oversized). */
    var droppedFrames: Long = 0
        private set

    var sequenceGaps: Long = 0
        private set

    fun reset() {
        buffer.reset()
        inFrame = false
        expectedSeq = 0
        droppedPackets = 0
        droppedFrames = 0
        sequenceGaps = 0
    }

    /** Feeds one packet; returns the completed frame when this packet ends one, else null. */
    fun feed(packet: ByteArray): ByteArray? {
        if (packet.isEmpty()) {
            droppedPackets++
            return null
        }
        val header = packet[0].toInt() and 0xFF
        val start = header and START != 0
        val end = header and END != 0
        val seq = header and SEQ_MASK

        if (seq != expectedSeq) {
            sequenceGaps++
            if (inFrame) discardPartial()
        }
        expectedSeq = (seq + 1) and SEQ_MASK

        if (start) {
            if (inFrame) discardPartial()
            inFrame = true
        } else if (!inFrame) {
            droppedPackets++
            return null
        }

        val fragmentLength = packet.size - 1
        if (buffer.size() + fragmentLength > maxFrameBytes) {
            discardPartial()
            droppedPackets++
            return null
        }
        buffer.write(packet, 1, fragmentLength)

        if (!end) return null
        val frame = buffer.toByteArray()
        buffer.reset()
        inFrame = false
        return frame
    }

    private fun discardPartial() {
        buffer.reset()
        inFrame = false
        droppedFrames++
    }
}
