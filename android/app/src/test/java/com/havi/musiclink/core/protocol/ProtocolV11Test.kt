package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.DisplaySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** §9 (v1.1) against docs/protocol-vectors.json; hex copied verbatim from that file. */
class ProtocolV11Test {
    private object V {
        const val SET_DISPLAY = "40aa4c041e001a044c04010101"
        const val DISPLAY_STATE = "83aa4c041e001a044c04000002"
        const val LYRICS_BEGIN = "5066943151030001"
        const val LYRICS_LINES = "5166943151000003e02e00001449277665206265656e207472796e612063616c6c8c3c0000006243000010436166c3a920e2989520e697a5e69cac"
        const val LYRICS_LINES_UNSYNCED = "5166943151000001ffffffff0a506c61696e206c696e65"
        const val LYRICS_NONE = "5266943151"
        const val INFO_V11 = "0101dc00dc00006000000f00104d757369634c696e6b20433320312e310020"
        const val INFO_V10 = "0101f000f000008000000300134d757369634c696e6b20455350333220312e30"
        const val TRACK_ID = 0x51319466L
    }

    private val vectorSettings = DisplaySettings(
        brightness = 170, contrast = 1.1f, blackLevel = 0.03f, gamma = 1.05f, saturation = 1.1f,
        rotation = 1, mode = DisplayMode.LYRICS, landscapeLyrics = true, showProgress = false,
    )

    private val vectorLines = listOf(
        LyricLine(12_000, "I've been tryna call"),
        LyricLine(15_500, ""),
        LyricLine(17_250, "Café ☕ 日本"),
    )

    @Test
    fun setDisplay() {
        assertEquals(V.SET_DISPLAY, hex(DisplayCodec.setDisplay(vectorSettings)))
    }

    @Test
    fun displayState() {
        val expected = vectorSettings.copy(rotation = 0, mode = DisplayMode.NOW_PLAYING, landscapeLyrics = false, showProgress = true)
        assertEquals(DeviceMessage.DisplayState(expected), DeviceMessage.decode(bytes(V.DISPLAY_STATE)))
        assertEquals(V.DISPLAY_STATE, hex(DeviceMessage.DisplayState(expected).encode()))
        // Short frame dropped; trailing bytes ignored.
        assertEquals(null, DeviceMessage.decode(bytes(V.DISPLAY_STATE.dropLast(2))))
        assertEquals(DeviceMessage.DisplayState(expected), DeviceMessage.decode(bytes(V.DISPLAY_STATE + "ff")))
    }

    @Test
    fun setDisplayClampsOutOfRange() {
        val wild = DisplaySettings(brightness = 300, contrast = 9f, blackLevel = -1f, gamma = 0.1f, saturation = 5f, rotation = 7)
        val clamped = DisplayCodec.clamp(wild)
        assertEquals(255, clamped.brightness)
        assertEquals(2f, clamped.contrast)
        assertEquals(0f, clamped.blackLevel)
        assertEquals(0.5f, clamped.gamma)
        assertEquals(2f, clamped.saturation)
        assertEquals(3, clamped.rotation)
        assertEquals(vectorSettings, DisplayCodec.clamp(vectorSettings))
    }

    @Test
    fun lyricsFrames() {
        assertEquals(V.LYRICS_BEGIN, hex(LyricsFrames.begin(V.TRACK_ID, 3, synced = true)))
        assertEquals(V.LYRICS_LINES, hex(LyricsFrames.lines(V.TRACK_ID, 0, vectorLines)))
        assertEquals(V.LYRICS_LINES_UNSYNCED, hex(LyricsFrames.lines(V.TRACK_ID, 0, listOf(LyricLine(LyricLine.UNSYNCED, "Plain line")))))
        assertEquals(V.LYRICS_NONE, hex(LyricsFrames.none(V.TRACK_ID)))
        assertEquals(
            listOf(V.LYRICS_BEGIN, V.LYRICS_LINES),
            LyricsFrames.build(TrackLyrics(V.TRACK_ID, synced = true, vectorLines), maxLyricsBytes = 8192).map(::hex),
        )
        assertEquals(listOf(V.LYRICS_NONE), LyricsFrames.build(TrackLyrics(V.TRACK_ID, true, emptyList()), 8192).map(::hex))
        assertEquals(listOf(V.LYRICS_NONE), LyricsFrames.build(TrackLyrics(V.TRACK_ID, true, vectorLines), 0).map(::hex))
    }

    @Test
    fun lyricsLimits() {
        // 500 lines of 200 bytes: lines cut to 120 B, ≤ 400 lines, total ≤ budget, frames ≤ 2048 B.
        val long = (0 until 500).map { LyricLine(it * 1000L, "é".repeat(100)) }
        val frames = LyricsFrames.build(TrackLyrics(1, true, long), maxLyricsBytes = 60_000)
        assertTrue(frames.all { it.size <= Protocol.MAX_FRAME_BYTES })
        assertEquals(400, ByteReader(frames[0], 5).u16())
        val reader = PacketlessLines(frames.drop(1))
        assertEquals(400, reader.count)
        assertTrue(reader.texts.all { it.toByteArray().size == 120 })
        assertEquals((0 until 400).toList(), reader.indices)

        // Budget: 10 lines of 120 B fit 1250 B.
        val budgeted = LyricsFrames.build(TrackLyrics(1, true, long), maxLyricsBytes = 1250)
        assertEquals(10, ByteReader(budgeted[0], 5).u16())
        assertEquals(10, PacketlessLines(budgeted.drop(1)).count)
    }

    /** Decodes LYRICS_LINES frames (what the firmware does). */
    private class PacketlessLines(frames: List<ByteArray>) {
        val texts = ArrayList<String>()
        val indices = ArrayList<Int>()

        init {
            for (frame in frames) {
                assertEquals(FrameType.LYRICS_LINES, frame[0].toInt() and 0xFF)
                val r = ByteReader(frame, 5)
                val first = r.u16()
                val n = r.u8()
                repeat(n) {
                    r.u32()
                    texts += r.strOrNull()!!
                    indices += first + it
                }
            }
        }

        val count get() = texts.size
    }

    @Test
    fun infoV11() {
        val info = DeviceInfoCodec.decode(bytes(V.INFO_V11))!!
        assertEquals(
            DeviceInfo(1, ArtFormat.JPEG, 220, 220, 24_576, true, true, 0, "MusicLink C3 1.1", true, true, 8192),
            info,
        )
        assertEquals(V.INFO_V11, hex(DeviceInfoCodec.encode(info)))
        // v1.0 INFO: no new bits, no trailing field.
        val old = DeviceInfoCodec.decode(bytes(V.INFO_V10))!!
        assertFalse(old.supportsDisplaySettings)
        assertFalse(old.supportsLyrics)
        assertEquals(0, old.maxLyricsBytes)
        assertEquals(V.INFO_V10, hex(DeviceInfoCodec.encode(old)))
        // Lyrics bit without a budget means no lyrics.
        assertFalse(DeviceInfoCodec.decode(bytes(V.INFO_V11.dropLast(4)))!!.supportsLyrics)
    }
}
