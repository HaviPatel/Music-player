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
import com.havi.musiclink.core.protocol.DeviceCommand
import com.havi.musiclink.core.protocol.PacketReader
import com.havi.musiclink.core.protocol.PacketWriter
import com.havi.musiclink.core.protocol.PlaybackSync
import com.havi.musiclink.core.protocol.Protocol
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

/**
 * Drives a whole link session over a fake transport. Android calls only need default return
 * values (unitTests.isReturnDefaultValues): SystemClock reads 0, so positions don't advance.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkEngineTest {

    private class FakeTransport(override val mtu: Int) : LinkTransport {
        override val phy = MutableStateFlow("2M")
        val toPhone = Channel<ByteArray>(Channel.UNLIMITED)
        override val incoming: ReceiveChannel<ByteArray> get() = toPhone
        val packets = mutableListOf<ByteArray>()
        val down = CompletableDeferred<String>()
        private val deviceWriter = PacketWriter()

        override suspend fun writePacket(packet: ByteArray) {
            packets += packet
        }

        var rssiReads = 0

        override suspend fun readRssi(): Int {
            rssiReads++
            return -61
        }

        override fun setHighThroughput(enabled: Boolean) = Unit

        override suspend fun awaitDisconnect(): String = down.await()

        /** Sends one device frame as the ESP32 would (with its own sequence numbers). */
        fun deviceSends(frameHex: String) {
            val frame = ByteArray(frameHex.length / 2) { frameHex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
            deviceWriter.packetize(frame, Protocol.maxPacketSize(mtu)).forEach { toPhone.trySend(it) }
        }
    }

    private val jpegDevice = DeviceInfo(1, ArtFormat.JPEG, 240, 240, 32_768, hasDisplay = true, hasControls = true, jpegQuality = 0, firmwareName = "test")
    private val noArtDevice = jpegDevice.copy(artFormat = ArtFormat.NONE)

    private val nowPlaying = MutableStateFlow<NowPlaying?>(track())
    private val settings = MutableStateFlow(AppSettings())
    private val commands = mutableListOf<Pair<DeviceCommand, Int>>()
    private val engine = LinkEngine(CoreLog(), nowPlaying, settings, ArtEncoder()) { command, arg -> commands += command to arg }

    private fun track(
        title: String = "Blinding Lights",
        status: PlaybackStatus = PlaybackStatus.PLAYING,
        // A playing position goes out PlaybackSync.LINK_LEAD_MS ahead: start that much earlier so
        // the PLAYBACK on the wire is the golden one at 61 500 ms.
        positionMs: Long = if (status == PlaybackStatus.PLAYING) 61_500 - PlaybackSync.LINK_LEAD_MS else 61_500,
    ) = NowPlaying(
        packageName = "com.apple.android.music",
        appLabel = "Apple Music",
        title = title,
        artist = "The Weeknd",
        album = "After Hours",
        durationMs = 200_040,
        artwork = null,
        status = status,
        positionMs = positionMs,
        positionUpdatedAt = 0,
        playbackSpeed = 1f,
        actions = MediaActions.ALL,
    )

    /** Frames the phone wrote since the last call (reassembled from packets). */
    private class FrameLog(private val transport: FakeTransport) {
        private val reader = PacketReader()
        private var consumed = 0

        fun take(): List<String> {
            val frames = transport.packets.drop(consumed).mapNotNull { reader.feed(it) }.map(::hex)
            consumed = transport.packets.size
            return frames
        }
    }

    private fun TestScope.startSession(transport: FakeTransport, info: DeviceInfo): CompletableDeferred<String> {
        val result = CompletableDeferred<String>()
        launch { result.complete(engine.runSession(transport, LinkSetup(info, transport.mtu))) }
        runCurrent()
        return result
    }

    // Golden frames from docs/protocol-vectors.json.
    private val hello = "010100"
    private val trackFrame = "1066943151680d03000f426c696e64696e67204c69676874730a546865205765656b6e640b416674657220486f7572730b4170706c65204d75736963"
    private val playbackPlaying = "11013cf00000e8031f"
    private val artClear = "2366943151"
    private val sessionClear = "30"

    @Test
    fun fullSyncAtMtu23MatchesTheGoldenSessionStart() = runTest {
        val transport = FakeTransport(mtu = 23)
        val result = startSession(transport, jpegDevice)

        // No artwork from the player: HELLO, TRACK, PLAYBACK, ART_CLEAR (§6 full sync).
        assertEquals(listOf(hello, trackFrame, playbackPlaying, artClear), FrameLog(transport).take())
        // Same packets as the first 6 of the session_mtu23 vector.
        assertEquals(
            listOf(
                "c0010100",
                "811066943151680d03000f426c696e64696e6720",
                "024c69676874730a546865205765656b6e640b41",
                "036674657220486f7572730b4170706c65204d75",
                "44736963",
                "c511013cf00000e8031f",
            ),
            transport.packets.take(6).map(::hex),
        )
        assertEquals(23, engine.stats.value.mtu)
        assertEquals("2M", engine.stats.value.phy)
        // RSSI is only polled while someone (the diagnostics screen) observes the stats.
        assertNull(engine.stats.value.rssi)
        assertEquals(0, transport.rssiReads)
        // The player's cover ring watches artProgress only: that reads no RSSI either.
        val player = launch { engine.artProgress.collect { } }
        runCurrent()
        assertEquals(0, transport.rssiReads)
        player.cancel()
        val observer = launch { engine.stats.collect { } }
        runCurrent()
        assertEquals(-61, engine.stats.value.rssi)
        assertEquals(1, transport.rssiReads)
        observer.cancel()
        runCurrent()
        advanceTimeBy(60_000)
        assertEquals(1, transport.rssiReads)

        transport.down.complete("Disconnected (connection timeout)")
        runCurrent()
        assertEquals("Disconnected (connection timeout)", result.await())
        assertNull(engine.stats.value.connectedSince)
        assertNull(engine.stats.value.rssi)
    }

    @Test
    fun deviceWithoutArtworkGetsNoArtFrames() = runTest {
        val transport = FakeTransport(mtu = 247)
        startSession(transport, noArtDevice)
        assertEquals(listOf(hello, trackFrame, playbackPlaying), FrameLog(transport).take())
        transport.down.complete("bye")
        runCurrent()
    }

    @Test
    fun incrementalUpdates() = runTest {
        val transport = FakeTransport(mtu = 247)
        val frames = FrameLog(transport)
        startSession(transport, jpegDevice)
        frames.take()

        // Pause: PLAYBACK only (state 2, rate 0).
        nowPlaying.value = track(status = PlaybackStatus.PAUSED)
        runCurrent()
        assertEquals(listOf("11023cf0000000001f"), frames.take())

        // Same state again: nothing.
        nowPlaying.value = track(status = PlaybackStatus.PAUSED)
        runCurrent()
        assertEquals(emptyList<String>(), frames.take())

        // Seek while paused: PLAYBACK with the new position.
        nowPlaying.value = track(status = PlaybackStatus.PAUSED, positionMs = 90_000)
        runCurrent()
        assertEquals(listOf("1102905f010000001f"), frames.take())

        // New track: TRACK, PLAYBACK, then artwork (placeholder: no art yet).
        nowPlaying.value = track(title = "Save Your Tears", status = PlaybackStatus.PLAYING, positionMs = 0)
        runCurrent()
        val newTrack = frames.take()
        assertEquals(listOf("10", "11", "23"), newTrack.map { it.take(2) })

        // Player closed: SESSION_CLEAR.
        nowPlaying.value = null
        runCurrent()
        assertEquals(listOf(sessionClear), frames.take())

        transport.down.complete("bye")
        runCurrent()
    }

    @Test
    fun commandsReachTheMediaLayer() = runTest {
        val transport = FakeTransport(mtu = 23)
        startSession(transport, jpegDevice)

        transport.deviceSends("800400000000") // NEXT
        transport.deviceSends("8006905f0100") // SEEK_TO 90000
        transport.deviceSends("800300000000") // TOGGLE
        transport.deviceSends("80ff00000000") // unknown command: ignored but counted
        runCurrent()

        assertEquals(
            listOf(DeviceCommand.NEXT to 0, DeviceCommand.SEEK_TO to 90_000, DeviceCommand.TOGGLE to 0),
            commands,
        )
        assertEquals(4L, engine.stats.value.commandsReceived)
        transport.down.complete("bye")
        runCurrent()
    }

    @Test
    fun syncRequestAndResyncResendEverything() = runTest {
        val transport = FakeTransport(mtu = 185)
        val frames = FrameLog(transport)
        startSession(transport, jpegDevice)
        assertEquals(4, frames.take().size)

        transport.deviceSends("82")
        runCurrent()
        assertEquals(listOf(trackFrame, playbackPlaying, artClear), frames.take())

        engine.requestResync()
        runCurrent()
        assertEquals(listOf(trackFrame, playbackPlaying, artClear), frames.take())

        transport.down.complete("bye")
        runCurrent()
    }

    @Test
    fun noSessionAtConnectSendsSessionClear() = runTest {
        nowPlaying.value = null
        val transport = FakeTransport(mtu = 23)
        startSession(transport, jpegDevice)
        assertEquals(listOf(hello, sessionClear), FrameLog(transport).take())
        transport.down.complete("bye")
        runCurrent()
    }

    @Test
    fun nulCharactersAreStrippedFromStringsAndTrackId() = runTest {
        nowPlaying.value = track(title = "Blinding\u0000 Lights").copy(artist = "The\u0000 Weeknd")
        val transport = FakeTransport(mtu = 247)
        startSession(transport, noArtDevice)
        // Byte-identical to the golden TRACK of "Blinding Lights" / "The Weeknd".
        assertEquals(listOf(hello, trackFrame, playbackPlaying), FrameLog(transport).take())
        transport.down.complete("bye")
        runCurrent()
    }

    @Test
    fun playerReopenedOnTheSameArtlessTrackGetsArtClearAgain() = runTest {
        val transport = FakeTransport(mtu = 185)
        val frames = FrameLog(transport)
        startSession(transport, jpegDevice)
        assertEquals(listOf(hello, trackFrame, playbackPlaying, artClear), frames.take())

        nowPlaying.value = null
        runCurrent()
        assertEquals(listOf(sessionClear), frames.take())

        // The device dropped everything on SESSION_CLEAR: the placeholder must be sent again.
        nowPlaying.value = track()
        runCurrent()
        assertEquals(listOf(trackFrame, playbackPlaying, artClear), frames.take())
        transport.down.complete("bye")
        runCurrent()
    }

    @Test
    fun disablingArtworkSendsArtClearOncePerTrack() = runTest {
        val transport = FakeTransport(mtu = 185)
        val frames = FrameLog(transport)
        startSession(transport, jpegDevice)
        frames.take()

        settings.value = settings.value.copy(sendArtwork = false)
        runCurrent()
        // Already cleared for this track (no art): nothing new to send.
        assertEquals(emptyList<String>(), frames.take())

        nowPlaying.value = track(title = "In Your Eyes")
        runCurrent()
        assertEquals(listOf("10", "11", "23"), frames.take().map { it.take(2) })

        transport.down.complete("bye")
        runCurrent()
    }
}
