package com.havi.musiclink.core.link

import android.graphics.Bitmap
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.art.ArtEncoder
import com.havi.musiclink.core.ble.LinkSetup
import com.havi.musiclink.core.ble.LinkTransport
import com.havi.musiclink.core.lyrics.LyricMoods
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.MediaActions
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PlaybackStatus
import com.havi.musiclink.core.protocol.CoverColors
import com.havi.musiclink.core.protocol.FrameType
import com.havi.musiclink.core.protocol.LyricLine
import com.havi.musiclink.core.protocol.PacketReader
import com.havi.musiclink.core.protocol.PacketWriter
import com.havi.musiclink.core.protocol.Protocol
import com.havi.musiclink.core.protocol.TrackIds
import com.havi.musiclink.core.protocol.TrackLyrics
import com.havi.musiclink.core.protocol.hex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PROTOCOL.md §13 in the link engine: COVER_COLORS once per track, LYRICS_MOODS after the lines. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkEngineV15Test {

    private class FakeTransport(override val mtu: Int = 247) : LinkTransport {
        override val phy = MutableStateFlow("2M")
        val toPhone = Channel<ByteArray>(Channel.UNLIMITED)
        override val incoming: ReceiveChannel<ByteArray> get() = toPhone
        val packets = mutableListOf<ByteArray>()
        val down = CompletableDeferred<String>()
        private val deviceWriter = PacketWriter()
        override suspend fun writePacket(packet: ByteArray) {
            packets += packet
        }
        override suspend fun readRssi(): Int? = null
        override fun setHighThroughput(enabled: Boolean) = Unit
        override suspend fun awaitDisconnect(): String = down.await()
        fun deviceSends(frame: ByteArray) {
            deviceWriter.packetize(frame, Protocol.maxPacketSize(mtu)).forEach { toPhone.trySend(it) }
        }
    }

    private class Frames(private val transport: FakeTransport) {
        private val reader = PacketReader()
        private var consumed = 0
        fun take(): List<ByteArray> {
            val frames = transport.packets.drop(consumed).mapNotNull { reader.feed(it) }
            consumed = transport.packets.size
            return frames
        }
    }

    private fun List<ByteArray>.types() = map { it[0].toInt() and 0xFF }

    private val device = DeviceInfo(
        1, ArtFormat.JPEG, 240, 240, 32_768, true, true, 0, "t",
        supportsDisplaySettings = true, supportsLyrics = true, maxLyricsBytes = 8192,
        supportsUpdateMode = true, buildId = "nowplaying-c3@1.5.0+3f2a1b0", supportsShows = true, supportsEyes = true,
        supportsColors = true,
    )

    /** A Bitmap object without the Android runtime (never drawn: the picker below is fake). */
    private fun bitmap(): Bitmap {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, Bitmap::class.java) as Bitmap
    }

    private val golden = bitmap()
    private val neon = bitmap()
    private val picks = mutableListOf<Bitmap>()
    private val picker: (Bitmap) -> CoverColors? = { b ->
        picks += b
        if (b === golden) CoverColors(0xFD803B, 0xAE2936, true) else CoverColors(0x27D4E2, 0xB7209A, true)
    }

    private fun track(title: String, art: Bitmap?) = NowPlaying(
        "com.apple.android.music", "Apple Music", title, "The Weeknd", "After Hours", 200_040,
        art, PlaybackStatus.PLAYING, 61_500, 0, 1f, MediaActions.ALL,
    )
    private val trackId = TrackIds.of("Blinding Lights", "The Weeknd", "After Hours") // 0x51319466, as in the vectors

    private val nowPlaying = MutableStateFlow<NowPlaying?>(track("Blinding Lights", golden))
    private val lyrics = MutableStateFlow<TrackLyrics?>(null)
    private val engine = LinkEngine(
        CoreLog(), nowPlaying, MutableStateFlow(AppSettings(sendArtwork = false)), ArtEncoder(), lyrics, MutableStateFlow(null), picker,
    ) { _, _ -> }

    private fun TestScope.start(transport: FakeTransport, info: DeviceInfo = device) {
        launch { engine.runSession(transport, LinkSetup(info, transport.mtu)) }
        runCurrent()
    }

    private fun TestScope.stop(transport: FakeTransport) {
        transport.down.complete("bye")
        runCurrent()
    }

    @Test
    fun colorsOncePerTrackRightAfterPlayback() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        val sent = frames.take()
        assertEquals(listOf(FrameType.HELLO, FrameType.TRACK, FrameType.PLAYBACK, FrameType.COVER_COLORS), sent.types().take(4))
        assertEquals("136694315101fd803bae2936", hex(sent[3])) // golden cover_colors
        // the same track again (a seek): nothing new, and the cover isn't looked at twice
        nowPlaying.value = nowPlaying.value!!.copy(positionMs = 90_000)
        runCurrent()
        assertFalse(FrameType.COVER_COLORS in frames.take().types())
        assertEquals(1, picks.size)
        // SYNC_REQUEST: sent again
        transport.deviceSends(byteArrayOf(FrameType.SYNC_REQUEST.toByte()))
        runCurrent()
        assertTrue(FrameType.COVER_COLORS in frames.take().types())
        // another song, another cover
        nowPlaying.value = track("Save Your Tears", neon)
        runCurrent()
        val next = frames.take()
        val i = next.types().indexOf(FrameType.COVER_COLORS)
        assertTrue(i > next.types().indexOf(FrameType.TRACK))
        assertEquals("01" + "27d4e2" + "b7209a", hex(next[i]).substring(10))
        assertEquals(2, picks.size)
        stop(transport)
    }

    @Test
    fun noArtworkOrOldFirmwareNoColors() = runTest {
        nowPlaying.value = track("Blinding Lights", null)
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        assertFalse(FrameType.COVER_COLORS in frames.take().types())
        // the artwork arrives a moment later
        nowPlaying.value = track("Blinding Lights", golden)
        runCurrent()
        assertEquals(listOf(FrameType.COVER_COLORS), frames.take().types().filter { it == FrameType.COVER_COLORS })
        stop(transport)

        val old = FakeTransport()
        val oldFrames = Frames(old)
        start(old, device.copy(supportsColors = false))
        assertFalse(FrameType.COVER_COLORS in oldFrames.take().types())
        stop(old)
    }

    @Test
    fun moodsGoAfterTheLyricLines() = runTest {
        lyrics.value = TrackLyrics(
            trackId, true,
            listOf(LyricLine(1000, "Tera pyaar", LyricMoods.LOVE), LyricLine(2000, "hai"), LyricLine(3000, "aansu", LyricMoods.SAD)),
        )
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        val sent = frames.take()
        val types = sent.types()
        val lines = types.indexOf(FrameType.LYRICS_LINES)
        assertEquals(lines + 1, types.indexOf(FrameType.LYRICS_MOODS))
        assertEquals("53669431510000030100" + "02", hex(sent[lines + 1]))
        stop(transport)
        // a device without bit7 gets the lyrics but not the moods
        val old = FakeTransport()
        val oldFrames = Frames(old)
        start(old, device.copy(supportsColors = false))
        val oldTypes = oldFrames.take().types()
        assertTrue(FrameType.LYRICS_LINES in oldTypes)
        assertFalse(FrameType.LYRICS_MOODS in oldTypes)
        stop(old)
    }
}
