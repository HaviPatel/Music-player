package com.havi.musiclink.core.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** §14 (v1.6 power off, drawn lyric lines) against docs/protocol-vectors.json; hex copied verbatim. */
class ProtocolV16Test {
    private object V {
        const val POWER_OFF = "41"
        const val LINE_ART_BEGIN = "54669431510200e958cb3bf00040010406000000020e007800030002000000feffa00002000200c201"
        const val LINE_ART_DATA = "55669431510200000000000f80fff07ff7"
        const val INFO_V16 = "0101dc00dc0000600000ff00104d757369634c696e6b20433320312e3600201b6e6f77706c6179696e672d633340312e362e302b33663261316230030040f0004001"
        const val TRACK_ID = 0x51319466L
    }

    /** The vector's two words, drawn as 4-bit levels (level v = coverage v*17). */
    private fun vectorArt(): LineArt {
        fun levels(vararg v: Int) = ByteArray(v.size) { (v[it] * 17).toByte() }
        val pixels = LineArtFrames.pack(levels(0, 15, 8, 15, 15, 15), 3, 2, 4) + LineArtFrames.pack(levels(7, 15, 15, 7), 2, 2, 4)
        return LineArt(
            V.TRACK_ID, 2, LineArtFrames.textCrc("Café ☕ 日本"), 240, 320, 4,
            listOf(LineArtWord(14, 120, 3, 2, 0), LineArtWord(-2, 160, 2, 2, 450)),
            pixels,
        )
    }

    @Test
    fun frames() {
        assertEquals(V.POWER_OFF, hex(PhoneFrames.powerOff()))
        val art = vectorArt()
        assertEquals(V.LINE_ART_BEGIN, hex(LineArtFrames.begin(art)))
        assertEquals(V.LINE_ART_DATA, hex(LineArtFrames.data(art.trackId, art.index, 0, art.pixels, 0, art.pixels.size)))
        // split into chunks: same bytes, offsets follow on
        val parts = LineArtFrames.frames(art, 4)
        assertEquals(3, parts.size)
        assertEquals(V.LINE_ART_BEGIN, hex(parts[0]))
        assertEquals("55669431510200000000000f80fff0", hex(parts[1]))
        assertEquals("55669431510200040000007ff7", hex(parts[2]))
    }

    @Test
    fun packing() {
        // 2 bpp: four pixels a byte, high bits first, rows padded
        val a = byteArrayOf(0, 85.toByte(), 170.toByte(), 255.toByte(), 255.toByte())
        assertArrayEquals(byteArrayOf(0x1B, 0xC0.toByte()), LineArtFrames.pack(a, 5, 1, 2))
        assertEquals(2, LineArtFrames.wordBytes(5, 1, 2))
        assertEquals(3 * 7, LineArtFrames.wordBytes(5, 7, 4))
        // rounding: barely-there coverage is clear, nearly-full is full
        assertArrayEquals(byteArrayOf(0x0F), LineArtFrames.pack(byteArrayOf(8, 250.toByte()), 2, 1, 4))
    }

    @Test
    fun chunksFillOnePacket() {
        for (mtu in listOf(23, 185, 517)) {
            val art = LineArt(1, 0, 0, 240, 320, 4, listOf(LineArtWord(0, 0, 100, 40, 0)), ByteArray(2000))
            for (f in LineArtFrames.frames(art, LineArtFrames.dataChunk(mtu)).drop(1)) {
                assertTrue(f.size + 1 <= Protocol.maxPacketSize(mtu))
            }
        }
    }

    @Test
    fun textCrcMatchesWhatLyricsSent() {
        val long = "word ".repeat(40)
        assertEquals(Crc32.of(LineArtFrames.sentText(long).toByteArray(Charsets.UTF_8)), LineArtFrames.textCrc(long))
        assertTrue(LineArtFrames.sentText(long).toByteArray(Charsets.UTF_8).size <= LyricsFrames.MAX_LINE_BYTES)
    }

    @Test
    fun infoWithPowerOffAndDrawnLyrics() {
        val info = DeviceInfoCodec.decode(bytes(V.INFO_V16))!!
        assertTrue(info.supportsPowerOff)
        assertTrue(info.supportsDrawnLyrics)
        assertEquals(16384, info.lineArtBytes)
        assertEquals(240, info.screenWidth)
        assertEquals(320, info.screenHeight)
        assertTrue(info.canDrawLyrics)
        assertEquals(V.INFO_V16, hex(DeviceInfoCodec.encode(info)))
        val off = info.copy(supportsDrawnLyrics = false, lineArtBytes = 0)
        assertFalse(DeviceInfoCodec.decode(DeviceInfoCodec.encode(off))!!.canDrawLyrics)
        assertTrue(DeviceInfoCodec.decode(DeviceInfoCodec.encode(off))!!.supportsPowerOff)
    }

    @Test
    fun schedulerOrder() {
        val s = LinkScheduler { PhoneFrames.playback(1, 0, 1000, 0) }
        s.queueLineArt(listOf(byteArrayOf(0x54), byteArrayOf(0x55)))
        s.queueTrack(PhoneFrames.track(V.TRACK_ID, 0, "t", "a", "b", "s"))
        s.queuePowerOff(PhoneFrames.powerOff())
        assertEquals(LinkScheduler.Kind.POWER_OFF, s.next()!!.kind)
        assertEquals(LinkScheduler.Kind.TRACK, s.next()!!.kind)
        assertEquals(LinkScheduler.Kind.LINE_ART, s.next()!!.kind)
        assertFalse(s.isIdle)
        s.cancelLineArt()
        assertTrue(s.isIdle)
        s.queueLineArt(listOf(byteArrayOf(0x54)))
        s.queueSessionClear(PhoneFrames.sessionClear())
        assertEquals(LinkScheduler.Kind.SESSION_CLEAR, s.next()!!.kind)
        assertTrue(s.isIdle)
    }
}
