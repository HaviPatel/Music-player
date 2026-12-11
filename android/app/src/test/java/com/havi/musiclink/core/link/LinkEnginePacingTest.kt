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
import com.havi.musiclink.core.protocol.TrackIds
import com.havi.musiclink.core.protocol.TrackLyrics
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [BulkPacing]: the display link leaves the headphones room while music plays. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkEnginePacingTest {

    private class FakeTransport(override val mtu: Int = 247) : LinkTransport {
        override val phy = MutableStateFlow("2M")
        val toPhone = Channel<ByteArray>(Channel.UNLIMITED)
        override val incoming: ReceiveChannel<ByteArray> get() = toPhone
        val packets = mutableListOf<ByteArray>()
        val down = CompletableDeferred<String>()
        val highThroughput = mutableListOf<Boolean>()
        override suspend fun writePacket(packet: ByteArray) {
            packets += packet
        }
        override suspend fun readRssi(): Int? = null
        override fun setHighThroughput(enabled: Boolean) {
            highThroughput += enabled
        }
        override suspend fun awaitDisconnect(): String = down.await()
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
        supportsUpdateMode = true, buildId = "nowplaying-c3@1.6.1+0000000", supportsColors = true,
    )

    // (made-up songs and lines)
    private fun song(title: String, status: PlaybackStatus = PlaybackStatus.PLAYING) = NowPlaying(
        "com.apple.android.music", "Apple Music", title, "Paper Lanterns", "Harbour Lights", 200_000,
        null, status, 10_000, 0, 1f, MediaActions.ALL,
    )
    private fun idOf(title: String) = TrackIds.of(title, "Paper Lanterns", "Harbour Lights")
    private fun linesFor(title: String, mood: Int = 0) = TrackLyrics(
        idOf(title), true,
        listOf(
            LyricLine(1_000, "Paper boats drift on the morning tide", mood),
            LyricLine(5_000, "Lanterns hum along the harbour wall", mood),
            LyricLine(9_000, "Café lights blink out one by one", mood),
        ),
    )

    private val nowPlaying = MutableStateFlow<NowPlaying?>(song("Morning Tide"))
    private val lyrics = MutableStateFlow<TrackLyrics?>(linesFor("Morning Tide"))
    private val pacing = BulkPacing(bytesPerSecond = 1_000, quietAfterTrackMs = 1_500)
    private val engine = LinkEngine(
        log = CoreLog(),
        nowPlaying = nowPlaying,
        settings = MutableStateFlow(AppSettings(sendArtwork = false)),
        artEncoder = ArtEncoder(),
        lyrics = lyrics,
        pacing = pacing,
    ) { _, _ -> }

    private fun TestScope.start(transport: FakeTransport) {
        launch { engine.runSession(transport, LinkSetup(device, transport.mtu)) }
        runCurrent()
    }

    private fun TestScope.stop(transport: FakeTransport) {
        transport.down.complete("bye")
        runCurrent()
    }

    @Test
    fun aSongChangeSendsTheTitleNowAndTheLyricsAfterAQuietMoment() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(FrameType.LYRICS_LINES in frames.take().types()) // (on connect: no quiet time)

        nowPlaying.value = song("Harbour Wall")
        lyrics.value = linesFor("Harbour Wall")
        runCurrent()
        val now = frames.take().types()
        assertEquals(listOf(FrameType.TRACK, FrameType.PLAYBACK), now.take(2))
        assertFalse(FrameType.LYRICS_BEGIN in now)
        advanceTimeBy(1_400)
        runCurrent()
        assertFalse(FrameType.LYRICS_BEGIN in frames.take().types())
        advanceTimeBy(200)
        runCurrent()
        assertTrue(FrameType.LYRICS_BEGIN in frames.take().types())
        advanceTimeBy(2_000)
        runCurrent()
        frames.take()
        assertFalse(true in transport.highThroughput) // never the fastest connection speed while playing
        stop(transport)
    }

    @Test
    fun bulkyFramesAreSpreadOut() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        // LYRICS_BEGIN is 8 bytes: at 1000 B/s the lines may follow 8 ms later, not sooner
        val first = frames.take().types()
        assertTrue(FrameType.LYRICS_BEGIN in first)
        assertFalse(FrameType.LYRICS_LINES in first)
        advanceTimeBy(9)
        runCurrent()
        assertTrue(FrameType.LYRICS_LINES in frames.take().types())
        stop(transport)
    }

    @Test
    fun pausedNothingWaits() = runTest {
        nowPlaying.value = song("Morning Tide", PlaybackStatus.PAUSED)
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        assertTrue(FrameType.LYRICS_LINES in frames.take().types())
        nowPlaying.value = song("Harbour Wall", PlaybackStatus.PAUSED)
        lyrics.value = linesFor("Harbour Wall")
        runCurrent()
        val types = frames.take().types()
        assertTrue(FrameType.TRACK in types)
        assertTrue(FrameType.LYRICS_LINES in types)
        stop(transport)
    }

    @Test
    fun aNewVersionWithTheSameLinesSendsOnlyTheFeelings() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport)
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(FrameType.LYRICS_LINES in frames.take().types())
        lyrics.value = linesFor("Morning Tide", mood = 3) // the AI's version: same lines, new feelings
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf(FrameType.LYRICS_MOODS), frames.take().types().filter { it in FrameType.LYRICS_BEGIN..FrameType.LYRICS_MOODS })
        stop(transport)
    }
}
