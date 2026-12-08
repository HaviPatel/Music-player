package com.havi.musiclink.core.link

import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.art.ArtEncoder
import com.havi.musiclink.core.ble.LinkSetup
import com.havi.musiclink.core.ble.LinkTransport
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.MediaActions
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PlaybackStatus
import com.havi.musiclink.core.protocol.FrameType
import com.havi.musiclink.core.protocol.PacketReader
import com.havi.musiclink.core.protocol.PacketWriter
import com.havi.musiclink.core.protocol.Protocol
import com.havi.musiclink.core.protocol.TrackIds
import com.havi.musiclink.core.protocol.TrackLyrics
import com.havi.musiclink.core.protocol.TrackTempo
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
import org.junit.Test

/** PROTOCOL.md §12 in the link engine: the track's TEMPO goes to displays with eyes, once per track. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkEngineV14Test {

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

    private val withEyes = DeviceInfo(
        1, ArtFormat.JPEG, 240, 240, 32_768, true, true, 0, "t",
        supportsDisplaySettings = true, supportsLyrics = true, maxLyricsBytes = 8192,
        supportsUpdateMode = true, buildId = "nowplaying-c3@1.4.0+3f2a1b0", supportsShows = true, supportsEyes = true,
    )
    private val track = NowPlaying(
        "com.apple.android.music", "Apple Music", "Blinding Lights", "The Weeknd", "After Hours", 200_040,
        null, PlaybackStatus.PLAYING, 61_500, 0, 1f, MediaActions.ALL,
    )
    private val trackId = TrackIds.of("Blinding Lights", "The Weeknd", "After Hours") // 0x51319466, as in the vectors

    private val nowPlaying = MutableStateFlow<NowPlaying?>(track)
    private val tempo = MutableStateFlow<TrackTempo?>(null)
    private val engine = LinkEngine(
        CoreLog(), nowPlaying, MutableStateFlow(AppSettings(sendLyrics = false)), ArtEncoder(),
        MutableStateFlow<TrackLyrics?>(null), tempo,
    ) { _, _ -> }

    private fun TestScope.start(transport: FakeTransport, info: DeviceInfo = withEyes) {
        launch { engine.runSession(transport, LinkSetup(info, transport.mtu)) }
        runCurrent()
    }

    private fun TestScope.stop(transport: FakeTransport) {
        transport.down.complete("bye")
        runCurrent()
    }

    @Test
    fun tempoFollowsPlaybackAndMatchesTheVector() = runTest {
        tempo.value = TrackTempo(trackId, 118.0)
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        val sent = frames.take()
        val types = sent.types()
        assertEquals(listOf(FrameType.HELLO, FrameType.TRACK, FrameType.PLAYBACK, FrameType.TEMPO), types.take(4))
        assertEquals("1266943151182e", hex(sent[3])) // golden tempo
        assertEquals(1, types.count { it == FrameType.TEMPO })
        // SYNC_REQUEST re-sends it with the rest
        transport.deviceSends(byteArrayOf(FrameType.SYNC_REQUEST.toByte()))
        runCurrent()
        assertEquals(listOf(FrameType.TRACK, FrameType.PLAYBACK, FrameType.TEMPO), frames.take().types().take(3))
        stop(transport)
    }

    @Test
    fun aLateTempoOnlyForTheCurrentTrackAndOnlyOnce() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        assertFalse("nothing to send until it's looked up", FrameType.TEMPO in frames.take().types())
        tempo.value = TrackTempo(1234, 90.0) // the previous track's answer, arriving late
        runCurrent()
        assertEquals(emptyList<Int>(), frames.take().types())
        tempo.value = TrackTempo(trackId, 0.0) // looked up: unknown
        runCurrent()
        assertEquals("12669431510000", hex(frames.take().single()))
        tempo.value = TrackTempo(trackId, 0.0) // the same answer again: nothing new
        nowPlaying.value = track.copy(positionMs = 70_000) // a seek re-sends PLAYBACK, not TEMPO
        runCurrent()
        assertFalse(FrameType.TEMPO in frames.take().types())
        tempo.value = TrackTempo(trackId, 118.0) // found after all
        runCurrent()
        assertEquals("1266943151182e", hex(frames.take().single()))
        // the next song: the old tempo isn't sent under it
        nowPlaying.value = track.copy(title = "Save Your Tears", durationMs = 215_000)
        runCurrent()
        assertFalse(FrameType.TEMPO in frames.take().types())
        val next = TrackIds.of("Save Your Tears", "The Weeknd", "After Hours")
        tempo.value = TrackTempo(next, 118.0)
        runCurrent()
        assertEquals(listOf(FrameType.TEMPO), frames.take().types())
        stop(transport)
    }

    @Test
    fun noTempoForDisplaysWithoutEyes() = runTest {
        tempo.value = TrackTempo(trackId, 118.0)
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport, withEyes.copy(supportsEyes = false))
        assertFalse(FrameType.TEMPO in frames.take().types())
        tempo.value = TrackTempo(trackId, 120.0)
        runCurrent()
        assertEquals(emptyList<Int>(), frames.take().types())
        stop(transport)
    }

    @Test
    fun aClearedSessionGetsNoTempo() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        frames.take()
        nowPlaying.value = null
        runCurrent()
        assertEquals(listOf(FrameType.SESSION_CLEAR), frames.take().types())
        tempo.value = TrackTempo(trackId, 118.0)
        runCurrent()
        assertEquals(emptyList<Int>(), frames.take().types())
        stop(transport)
    }
}
