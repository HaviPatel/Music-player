package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class CodecTest {

    @Test
    fun truncationKeepsShortStrings() {
        assertArrayEquals("Café".toByteArray(Charsets.UTF_8), Utf8.truncate("Café"))
        assertEquals(255, Utf8.truncate("a".repeat(255)).size)
        assertEquals(255, Utf8.truncate("a".repeat(256)).size)
    }

    @Test
    fun truncationRespectsCodePointBoundaries() {
        // Expected sizes from tools/protocol_vectors.py string().
        assertEquals(254, Utf8.truncate("é".repeat(200)).size) // 2-byte sequences
        assertEquals(253, Utf8.truncate("a" + "日".repeat(100)).size) // 3-byte sequences
        assertEquals(252, Utf8.truncate("😀".repeat(70)).size) // 4-byte sequences (surrogate pairs in Java)
        assertEquals(254, Utf8.truncate("a".repeat(254) + "é").size)

        for (text in listOf("é".repeat(200), "a" + "日".repeat(100), "😀".repeat(70), "a".repeat(254) + "é")) {
            val cut = Utf8.truncate(text)
            val decoded = String(cut, Charsets.UTF_8)
            // Decodes cleanly (no replacement char) and is a prefix of the original.
            assertFalse(decoded.contains('�'))
            assertEquals(text.substring(0, decoded.length), decoded)
        }
    }

    @Test
    fun trackFrameTruncatesButTrackIdUsesFullStrings() {
        val title = "Ü".repeat(300)
        val trackId = TrackIds.of(title, "A", "B")
        assertEquals(0x75c5d5b8L, trackId) // tools/protocol_vectors.py track_id()
        val frame = PhoneFrames.track(trackId, 5000, title, "A", "B", "Apple Music")
        assertEquals(280, frame.size)
        assertEquals("10b8d5c57588130000fec39cc39cc39cc39cc39c", hex(frame.copyOf(20)))
    }

    @Test
    fun nulIsStrippedFromStringsAndTrackId() {
        // §3: strings never contain U+0000; trackId is computed from the strings as sent.
        assertEquals(
            TrackIds.of("Blinding Lights", "The Weeknd", "After Hours"),
            TrackIds.of("Blinding\u0000 Lights", "The Weeknd\u0000", "\u0000After Hours"),
        )
        val clean = PhoneFrames.track(TrackIds.of("ab", "c", "d"), 1, "ab", "c", "d", "src")
        val dirty = PhoneFrames.track(TrackIds.of("a\u0000b", "c", "d"), 1, "a\u0000b", "c", "d\u0000", "s\u0000rc")
        assertEquals(hex(clean), hex(dirty)) // "02 61 62", not "03 61 00 62"
        // A string of 300 NULs + text truncates after stripping (only the text remains).
        assertEquals("xyz", String(Utf8.truncate(Utf8.withoutNul("\u0000".repeat(300) + "xyz")), Charsets.UTF_8))
    }

    @Test
    fun u32FieldsClampAndWrap() {
        // Durations/positions beyond u32 are clamped, ids use their low 32 bits.
        val playback = PhoneFrames.playback(PlayState.PLAYING, -5, 70_000, 0)
        assertEquals("110100000000ffff00", hex(playback))
        assertEquals("2378563412", hex(PhoneFrames.artClear(0x1_12345678L)))
    }

    @Test
    fun infoIgnoresTrailingBytes() {
        val info = bytes("0101f000f000008000000300134d757369634c696e6b20455350333220312e30") +
            byteArrayOf(0x7f, 0x01, 0x02, 0x03)
        val parsed = DeviceInfoCodec.decode(info)!!
        assertEquals("MusicLink ESP32 1.0", parsed.firmwareName)
        assertEquals(32_768, parsed.maxArtBytes)
    }

    @Test
    fun infoParsesFormatsAndFeatures() {
        // RGB565 160x128, 40960 bytes, controls only, quality 70, empty name.
        val parsed = DeviceInfoCodec.decode(bytes("0102a0008000" + "00a00000" + "02" + "46" + "00"))!!
        assertEquals(
            DeviceInfo(1, ArtFormat.RGB565, 160, 128, 40_960, hasDisplay = false, hasControls = true, jpegQuality = 70, firmwareName = ""),
            parsed,
        )
        val noArt = DeviceInfoCodec.decode(bytes("010000000000" + "00000000" + "02" + "00"))!!
        assertEquals(ArtFormat.NONE, noArt.artFormat)
        assertFalse(noArt.wantsArtwork)
        assertEquals("", noArt.firmwareName) // name missing entirely: tolerated
    }

    @Test
    fun infoTooShortIsRejected() {
        assertNull(DeviceInfoCodec.decode(bytes("0101f000f00000800000")))
        assertNull(DeviceInfoCodec.decode(ByteArray(0)))
    }

    @Test
    fun infoWithFutureVersionStillParses() {
        val parsed = DeviceInfoCodec.decode(bytes("0201f000f000008000000300"))!!
        assertEquals(2, parsed.protocolVersion)
    }

    @Test
    fun deviceMessageDecodingIsForwardCompatible() {
        // Trailing bytes ignored.
        assertEquals(DeviceMessage.Command(4, 0), DeviceMessage.decode(bytes("800400000000ffee")))
        assertEquals(DeviceMessage.SyncRequest, DeviceMessage.decode(bytes("8201")))
        // Unknown types and short frames dropped.
        assertNull(DeviceMessage.decode(bytes("8f00")))
        assertNull(DeviceMessage.decode(bytes("80030000")))
        assertNull(DeviceMessage.decode(bytes("8107000000")))
        assertNull(DeviceMessage.decode(ByteArray(0)))
        // Unknown command code decodes but maps to no command.
        assertNull((DeviceMessage.decode(bytes("800900000000")) as DeviceMessage.Command).command)
        // Negative seek argument is a signed i32.
        assertEquals(DeviceMessage.Command(6, -1), DeviceMessage.decode(bytes("8006ffffffff")))
        assertEquals("UNKNOWN(9)", ArtStatusCode.label(9))
        assertEquals("CRC_MISMATCH", ArtStatusCode.label(1))
    }
}
