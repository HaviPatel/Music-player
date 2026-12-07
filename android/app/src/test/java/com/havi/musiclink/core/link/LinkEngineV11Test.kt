package com.havi.musiclink.core.link

import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.art.ArtEncoder
import com.havi.musiclink.core.ble.LinkSetup
import com.havi.musiclink.core.ble.LinkTransport
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.DisplayMode
import com.havi.musiclink.core.model.DisplaySettings
import com.havi.musiclink.core.model.MediaActions
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PlaybackStatus
import com.havi.musiclink.core.protocol.DeviceMessage
import com.havi.musiclink.core.protocol.DisplayCodec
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
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** PROTOCOL.md §9 in the link engine: lyrics sending and display settings. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkEngineV11Test {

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
    )
    private val track = NowPlaying(
        "com.apple.android.music", "Apple Music", "Blinding Lights", "The Weeknd", "After Hours", 200_040,
        null, PlaybackStatus.PLAYING, 61_500, 0, 1f, MediaActions.ALL,
    )
    private val trackId = TrackIds.of("Blinding Lights", "The Weeknd", "After Hours")
    private val vectorLyrics = TrackLyrics(
        trackId,
        synced = true,
        lines = listOf(LyricLine(12_000, "I've been tryna call"), LyricLine(15_500, ""), LyricLine(17_250, "Café ☕ 日本")),
    )

    private val nowPlaying = MutableStateFlow<NowPlaying?>(track)
    private val settings = MutableStateFlow(AppSettings())
    private val lyrics = MutableStateFlow<TrackLyrics?>(null)
    private val engine = LinkEngine(CoreLog(), nowPlaying, settings, ArtEncoder(), lyrics) { _, _ -> }

    private fun TestScope.start(transport: FakeTransport, info: DeviceInfo = device) {
        launch { engine.runSession(transport, LinkSetup(info, transport.mtu)) }
        runCurrent()
    }

    private fun TestScope.stop(transport: FakeTransport) {
        transport.down.complete("bye")
        runCurrent()
    }

    @Test
    fun lyricsFollowTheFullSyncAndMatchTheVectors() = runTest {
        lyrics.value = vectorLyrics
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        val sent = frames.take()
        assertEquals(
            listOf(FrameType.HELLO, FrameType.TRACK, FrameType.PLAYBACK, FrameType.ART_CLEAR, FrameType.LYRICS_BEGIN, FrameType.LYRICS_LINES),
            sent.types(),
        )
        assertEquals("5066943151030001", hex(sent[4])) // golden lyrics_begin
        assertEquals(
            "5166943151000003e02e00001449277665206265656e207472796e612063616c6c8c3c0000006243000010436166c3a920e2989520e697a5e69cac",
            hex(sent[5]),
        )
        // SYNC_REQUEST re-sends them.
        transport.deviceSends(byteArrayOf(FrameType.SYNC_REQUEST.toByte()))
        runCurrent()
        assertEquals(listOf(FrameType.TRACK, FrameType.PLAYBACK, FrameType.ART_CLEAR, FrameType.LYRICS_BEGIN, FrameType.LYRICS_LINES), frames.take().types())
        stop(transport)
    }

    @Test
    fun lateLyricsOnlyForTheCurrentTrackAndNoneWhenOff() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        frames.take()
        lyrics.value = vectorLyrics.copy(trackId = 1234) // another track: ignored
        runCurrent()
        assertEquals(emptyList<Int>(), frames.take().types())
        lyrics.value = vectorLyrics.copy(lines = emptyList()) // looked up: none
        runCurrent()
        assertEquals("5266943151", hex(frames.take().single()))
        lyrics.value = vectorLyrics // found after all (e.g. network back)
        runCurrent()
        assertEquals(listOf(FrameType.LYRICS_BEGIN, FrameType.LYRICS_LINES), frames.take().types())
        settings.value = settings.value.copy(sendLyrics = false)
        runCurrent()
        assertEquals(listOf(FrameType.LYRICS_NONE), frames.take().types())
        stop(transport)
    }

    @Test
    fun noLyricsOrDisplayFramesForOldFirmware() = runTest {
        lyrics.value = vectorLyrics
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport, device.copy(supportsLyrics = false, supportsDisplaySettings = false, maxLyricsBytes = 0))
        assertEquals(listOf(FrameType.HELLO, FrameType.TRACK, FrameType.PLAYBACK, FrameType.ART_CLEAR), frames.take().types())
        transport.deviceSends(DeviceMessage.DisplayState(DisplaySettings()).encode())
        runCurrent()
        assertNull(engine.display.value)
        stop(transport)
    }

    @Test
    fun displayStateIsMirroredAndEditsAreCoalesced() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        frames.take()
        assertNull(engine.display.value)
        engine.updateDisplay { it.copy(brightness = 10) } // nothing reported yet: ignored
        val reported = DisplaySettings(brightness = 170, rotation = 0)
        transport.deviceSends(DeviceMessage.DisplayState(reported).encode())
        runCurrent()
        assertEquals(DisplayCodec.clamp(reported), engine.display.value)

        // A slider drag: three edits, applied at once, one SET_DISPLAY with the newest value.
        engine.updateDisplay { it.copy(brightness = 100) }
        engine.updateDisplay { it.copy(brightness = 120) }
        engine.updateDisplay { it.copy(brightness = 140, mode = DisplayMode.LYRICS) }
        assertEquals(140, engine.display.value!!.brightness)
        runCurrent()
        assertEquals(emptyList<Int>(), frames.take().types())
        advanceTimeBy(101)
        runCurrent()
        val sent = frames.take()
        assertEquals(listOf(FrameType.SET_DISPLAY), sent.types())
        assertEquals(hex(DisplayCodec.setDisplay(engine.display.value!!)), hex(sent.single()))

        // Further edit before the echo: the echo of the older value must not snap back.
        engine.updateDisplay { it.copy(brightness = 200) }
        transport.deviceSends(DeviceMessage.DisplayState(DisplayCodec.clamp(engine.display.value!!.copy(brightness = 140))).encode())
        runCurrent()
        assertEquals(200, engine.display.value!!.brightness)
        advanceTimeBy(101)
        runCurrent()
        assertEquals(listOf(FrameType.SET_DISPLAY), frames.take().types())
        // The device answers with what it applied (clamped/adjusted): that wins.
        transport.deviceSends(DeviceMessage.DisplayState(DisplayCodec.clamp(engine.display.value!!.copy(brightness = 199))).encode())
        runCurrent()
        assertEquals(199, engine.display.value!!.brightness)

        // Settings changed on the device itself (buttons): mirrored.
        transport.deviceSends(DeviceMessage.DisplayState(DisplayCodec.clamp(reported.copy(rotation = 1))).encode())
        runCurrent()
        assertEquals(1, engine.display.value!!.rotation)
        stop(transport)
        assertNull(engine.display.value)
    }
}
