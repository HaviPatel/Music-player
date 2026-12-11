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
import com.havi.musiclink.core.protocol.LyricLine
import com.havi.musiclink.core.protocol.PacketReader
import com.havi.musiclink.core.protocol.PacketWriter
import com.havi.musiclink.core.protocol.Protocol
import com.havi.musiclink.core.protocol.TrackIds
import com.havi.musiclink.core.protocol.TrackLyrics
import com.havi.musiclink.core.protocol.TrackTempo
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
import org.junit.Assert.assertTrue
import org.junit.Test

/** PROTOCOL.md §15 in the link engine: SONG_ENERGY once per song, a few seconds in. Made-up songs only. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkEngineV17Test {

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

    private fun List<ByteArray>.energy() = filter { (it[0].toInt() and 0xFF) == FrameType.SONG_ENERGY }

    private val device = DeviceInfo(
        1, ArtFormat.JPEG, 240, 240, 32_768, true, true, 0, "t",
        supportsDisplaySettings = true, supportsLyrics = true, maxLyricsBytes = 8192,
        supportsUpdateMode = true, buildId = "nowplaying-c3@1.7.0+3f2a1b0", supportsShows = true, supportsEyes = true,
        supportsColors = true, supportsEnergy = true,
    )

    private fun track(title: String) = NowPlaying(
        "com.apple.android.music", "Apple Music", title, "The Test Band", "Made Up", 200_040,
        null, PlaybackStatus.PLAYING, 0, 0, 1f, MediaActions.ALL,
    )
    private val firstId = TrackIds.of("Paper Lanterns", "The Test Band", "Made Up")

    private val song = listOf(
        "Paper lanterns on the river", "Counting stars along the pier", "Hold the rope and pull it closer",
        "Here it comes", "Light it up, light it up", "", "Quiet now the water settles", "Here it comes",
        "Light it up, light it up",
    ).mapIndexed { i, t -> LyricLine(8_000L + i * 4_000L, t) }

    private val nowPlaying = MutableStateFlow<NowPlaying?>(track("Paper Lanterns"))
    private val lyrics = MutableStateFlow<TrackLyrics?>(null)
    private val tempo = MutableStateFlow<TrackTempo?>(null)
    private val engine = LinkEngine(
        CoreLog(), nowPlaying, MutableStateFlow(AppSettings(sendArtwork = false)), ArtEncoder(), lyrics, tempo,
    ) { _, _ -> }

    private fun TestScope.start(transport: FakeTransport, info: DeviceInfo = device) {
        launch { engine.runSession(transport, LinkSetup(info, transport.mtu)) }
        runCurrent()
    }

    private fun TestScope.stop(transport: FakeTransport) {
        transport.down.complete("bye")
        runCurrent()
    }

    private fun TestScope.wait(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun sentOnceAFewSecondsIntoTheSong() = runTest {
        lyrics.value = TrackLyrics(firstId, true, song)
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        assertTrue(frames.take().energy().isEmpty()) // not with the song change
        wait(2_000)
        assertTrue(frames.take().energy().isEmpty())
        wait(2_000)
        val sent = frames.take().energy()
        assertEquals(1, sent.size)
        assertEquals(FrameType.SONG_ENERGY, sent[0][0].toInt())
        assertEquals(0x01, sent[0][5].toInt()) // from the lyrics, no AI scores
        assertTrue(sent[0][6] > 2)
        wait(30_000)
        assertTrue(frames.take().energy().isEmpty()) // once
        // the AI's scores arrive: it changes, so it goes again
        lyrics.value = TrackLyrics(firstId, true, song.map { it.copy(energy = if (it.text.startsWith("Light")) 3 else 1) })
        wait(1_000)
        assertEquals(0x03, frames.take().energy().single()[5].toInt())
        // after a SYNC_REQUEST (a reconnect's full sync) it is sent again
        transport.deviceSends(byteArrayOf(FrameType.SYNC_REQUEST.toByte()))
        runCurrent()
        wait(1_000)
        assertEquals(1, frames.take().energy().size)
        stop(transport)
    }

    @Test
    fun noLyricsGetsTheDefaultAfterWaitingForThem() = runTest {
        tempo.value = TrackTempo(firstId, 128.0)
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        wait(5_000)
        assertTrue(frames.take().energy().isEmpty()) // lyrics may still come
        wait(4_000)
        val sent = frames.take().energy().single()
        assertEquals(0x00, sent[5].toInt())
        assertEquals(4, sent[6].toInt())
        assertEquals(58, sent[12].toInt()) // the second part: a fast song is livelier
        // the next song starts the wait again
        nowPlaying.value = track("Glass Harbour")
        runCurrent()
        wait(2_000)
        assertTrue(frames.take().energy().isEmpty())
        wait(8_000)
        assertEquals(1, frames.take().energy().size)
        stop(transport)
    }

    @Test
    fun olderDisplaysGetNone() = runTest {
        lyrics.value = TrackLyrics(firstId, true, song)
        val old = FakeTransport()
        val frames = Frames(old)
        start(old, device.copy(supportsEnergy = false))
        wait(20_000)
        assertTrue(frames.take().energy().isEmpty())
        stop(old)
    }
}
