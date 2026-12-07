package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.model.DeviceShows
import com.havi.musiclink.core.model.ShowEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §11 (v1.3 shows) against docs/protocol-vectors.json; hex copied verbatim from that file. */
class ProtocolV13Test {
    private object V {
        const val SHOW_BEGIN = "7003786d3511786d3540312e302e302b3366326131623048000000fd52fd70"
        const val SHOW_CHUNK_0 = "71000000004d4c534801010800080002006400010000000000000000000000000000000000300000000e000000"
        const val SHOW_CHUNK_1 = "71280000003e0000000a000000ffd80102030405060708090affd9ffd8141516171819ffd9"
        const val SHOW_END = "72"
        const val SHOW_DELETE = "7303786d35"
        const val SET_SCREENSAVER = "7403786d353c00"
        const val SET_SCREENSAVER_OFF = "74003c00"
        const val SHOW_STATUS_READY = "85000000000003786d35"
        const val SHOW_STATUS_PROGRESS = "85010010000003786d35"
        const val SHOW_STATUS_DONE = "85024800000003786d35"
        const val SHOW_STATUS_NO_SPACE = "85030000000003786d35"
        const val SHOWS = "8600e0130000e0150003786d353c000103786d3511786d3540312e302e302b3366326131623000580200"
        const val SHOWS_EMPTY = "8600e0150000e01500003c0000"
        const val INFO_V13 = "0101dc00dc00006000003f00104d757369634c696e6b20433320312e3300201b6e6f77706c6179696e672d633340312e332e302b33663261316230"
        const val FILE = "4d4c534801010800080002006400010000000000000000000000000000000000300000000e0000003e0000000a000000ffd80102030405060708090affd9ffd8141516171819ffd9"
        const val FILE_CRC = 0x70fd52fdL
        const val BUILD = "xm5@1.0.0+3f2a1b0"
    }

    private val file = bytes(V.FILE)

    @Test
    fun phoneFramesMatchTheVectors() {
        assertEquals(V.FILE_CRC, Crc32.of(file))
        assertEquals(V.SHOW_BEGIN, hex(ShowFrames.begin("xm5", V.BUILD, file.size, V.FILE_CRC)))
        assertEquals(V.SHOW_CHUNK_0, hex(ShowFrames.chunk(0, file, 0, 40)))
        assertEquals(V.SHOW_CHUNK_1, hex(ShowFrames.chunk(40, file, 40, file.size - 40)))
        assertEquals(V.SHOW_END, hex(ShowFrames.end()))
        assertEquals(V.SHOW_DELETE, hex(ShowFrames.delete("xm5")))
        assertEquals(V.SET_SCREENSAVER, hex(ShowFrames.setScreensaver("xm5", 60)))
        assertEquals(V.SET_SCREENSAVER_OFF, hex(ShowFrames.setScreensaver("", 60)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun beginRefusesBadIds() {
        ShowFrames.begin("XM5", V.BUILD, 10, 0)
    }

    @Test
    fun showIds() {
        for (good in listOf("xm5", "a", "a-b-0", "z".repeat(31))) assertTrue(good, ShowIds.isValid(good))
        for (bad in listOf("", "XM5", "x m", "z".repeat(32), "café", "a_b")) assertFalse(bad, ShowIds.isValid(bad))
    }

    @Test
    fun statusesDecode() {
        val ready = DeviceMessage.decode(bytes(V.SHOW_STATUS_READY)) as DeviceMessage.ShowStatus
        assertEquals(ShowStatusCode.READY, ready.status)
        assertEquals(0L, ready.received)
        assertEquals("xm5", ready.showId)
        assertEquals(V.SHOW_STATUS_READY, hex(ready.encode()))
        val progress = DeviceMessage.decode(bytes(V.SHOW_STATUS_PROGRESS)) as DeviceMessage.ShowStatus
        assertEquals(ShowStatusCode.PROGRESS, progress.status)
        assertEquals(4096L, progress.received)
        assertEquals(V.SHOW_STATUS_PROGRESS, hex(progress.encode()))
        val done = DeviceMessage.decode(bytes(V.SHOW_STATUS_DONE)) as DeviceMessage.ShowStatus
        assertEquals(ShowStatusCode.DONE, done.status)
        assertEquals(file.size.toLong(), done.received)
        val noSpace = DeviceMessage.decode(bytes(V.SHOW_STATUS_NO_SPACE)) as DeviceMessage.ShowStatus
        assertEquals(ShowStatusCode.NO_SPACE, noSpace.status)
        // unknown status kept; cut short: dropped
        assertNull((DeviceMessage.decode(bytes("85090000000000")) as DeviceMessage.ShowStatus).status)
        assertNull(DeviceMessage.decode(bytes("8500000000")))
        assertNull(DeviceMessage.decode(bytes("85000000000003786d")))
        assertEquals("UNKNOWN(9)", ShowStatusCode.label(9))
    }

    @Test
    fun showsDecodes() {
        val shows = (DeviceMessage.decode(bytes(V.SHOWS)) as DeviceMessage.Shows).shows
        assertEquals(DeviceShows(1_302_528, 1_433_600, "xm5", 60, listOf(ShowEntry("xm5", V.BUILD, 153_600))), shows)
        assertEquals(V.SHOWS, hex(DeviceMessage.Shows(shows).encode()))
        val empty = (DeviceMessage.decode(bytes(V.SHOWS_EMPTY)) as DeviceMessage.Shows).shows
        assertEquals(DeviceShows(1_433_600, 1_433_600, "", 60, emptyList()), empty)
        assertEquals(V.SHOWS_EMPTY, hex(DeviceMessage.Shows(empty).encode()))
        // every cut-off prefix is dropped, not misread
        val full = bytes(V.SHOWS)
        for (n in 1 until full.size) assertNull("prefix $n", DeviceMessage.decode(full.copyOf(n)))
    }

    @Test
    fun infoWithShows() {
        val info = DeviceInfoCodec.decode(bytes(V.INFO_V13))!!
        assertTrue(info.supportsShows)
        assertTrue(info.supportsUpdateMode)
        assertEquals("nowplaying-c3@1.3.0+3f2a1b0", info.buildId)
        assertEquals(V.INFO_V13, hex(DeviceInfoCodec.encode(info)))
        assertFalse(DeviceInfoCodec.decode(DeviceInfoCodec.encode(info.copy(supportsShows = false)))!!.supportsShows)
    }

    @Test
    fun showFileChecks() {
        val info = ShowFile.parse(file)
        assertEquals(ShowFileInfo(8, 8, 2, 100, loops = true), info)
        fun bad(at: Int, value: Int): Boolean = ShowFile.parse(file.copyOf().also { it[at] = value.toByte() }) == null
        assertTrue(bad(0, 'X'.code)) // magic
        assertTrue(bad(4, 2)) // version
        assertTrue(bad(5, 2)) // format
        assertTrue(bad(6, 0)) // width 0
        assertTrue(bad(10, 0)) // no frames
        assertTrue(bad(12, 10)) // 10 ms
        assertTrue(bad(32, 0x10)) // frame 0 inside the table
        assertTrue(bad(36, 0xF0)) // frame 0 past the end
        assertTrue(bad(48, 0)) // not FF D8
        assertNull(ShowFile.parse(file.copyOf(file.size - 1)))
        assertNull(ShowFile.parse(file.copyOf(40)))
        assertNull(ShowFile.parse(ByteArray(0)))
    }

    @Test
    fun chunksFillOnePacket() {
        assertEquals(506, ShowFrames.chunkDataSize(517))
        assertEquals(14, ShowFrames.chunkDataSize(23))
        for (mtu in listOf(23, 185, 247, 517)) {
            val frame = ShowFrames.chunk(0, ByteArray(ShowFrames.chunkDataSize(mtu)))
            assertEquals(1, PacketWriter().packetize(frame, Protocol.maxPacketSize(mtu)).size)
        }
    }

    @Test
    fun transferWaitsForReadyAndKeepsToTheWindow() {
        val data = ByteArray(10_000) { it.toByte() }
        val t = ShowTransfer("big", "b", data, Crc32.of(data), chunkSize = 500)
        val begin = t.nextFrame()!!
        assertEquals(LinkScheduler.Kind.SHOW_BEGIN, begin.kind)
        assertNull("no chunk before READY", t.nextFrame())
        t.onReady()
        var sent = 0
        while (true) {
            val out = t.nextFrame() ?: break
            assertEquals(LinkScheduler.Kind.SHOW_CHUNK, out.kind)
            sent += out.frame.size - ShowFrames.CHUNK_HEADER_BYTES
        }
        assertEquals("8 chunks of 500 fit the 4096-byte window", 4000, sent)
        t.onProgress(2500)
        assertEquals(0.25f, t.progress)
        while (t.nextFrame()?.also { sent += it.frame.size - ShowFrames.CHUNK_HEADER_BYTES } != null) Unit
        assertEquals(6500, sent) // up to 2500 + 4096
        t.onProgress(99_999) // more than was sent: capped
        assertEquals(6500, t.bytesAcked)
        while (true) {
            val out = t.nextFrame() ?: break
            if (out.kind == LinkScheduler.Kind.SHOW_END) break
            sent += out.frame.size - ShowFrames.CHUNK_HEADER_BYTES
        }
        assertEquals(10_000, sent)
        assertTrue(t.isComplete)
        assertNull(t.nextFrame())
    }

    @Test
    fun schedulerGivesShowsTheLinkLast() {
        val s = LinkScheduler { PhoneFrames.playback(1, 0, 1000, 0) }
        val data = ByteArray(1000)
        val t = ShowTransfer("xm5", "b", data, Crc32.of(data), chunkSize = 400)
        s.queueShowTransfer(t)
        s.queueTrack(PhoneFrames.track(1, 0, "t", "a", "b", "s"))
        s.queueShowControl(ShowFrames.setScreensaver("xm5", 0))
        assertEquals(LinkScheduler.Kind.TRACK, s.next()!!.kind)
        assertEquals(LinkScheduler.Kind.SHOW_CONTROL, s.next()!!.kind)
        assertEquals(LinkScheduler.Kind.SHOW_BEGIN, s.next()!!.kind)
        assertNull("waiting for READY", s.next())
        assertNotNull(s.activeShow)
        t.onReady()
        s.queuePlayback()
        assertEquals("control frames still go first", LinkScheduler.Kind.PLAYBACK, s.next()!!.kind)
        assertEquals(LinkScheduler.Kind.SHOW_CHUNK, s.next()!!.kind)
        assertEquals(LinkScheduler.Kind.SHOW_CHUNK, s.next()!!.kind)
        assertEquals(LinkScheduler.Kind.SHOW_CHUNK, s.next()!!.kind)
        assertEquals(LinkScheduler.Kind.SHOW_END, s.next()!!.kind)
        assertNull(s.activeShow)
        assertTrue(s.isIdle)
        // a session clear doesn't touch a show transfer
        s.queueShowTransfer(ShowTransfer("xm5", "b", data, 0, chunkSize = 400))
        s.queueSessionClear(PhoneFrames.sessionClear())
        assertEquals(LinkScheduler.Kind.SESSION_CLEAR, s.next()!!.kind)
        assertEquals(LinkScheduler.Kind.SHOW_BEGIN, s.next()!!.kind)
    }
}
