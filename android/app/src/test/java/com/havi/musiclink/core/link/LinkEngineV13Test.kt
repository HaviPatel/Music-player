package com.havi.musiclink.core.link

import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.art.ArtEncoder
import com.havi.musiclink.core.ble.LinkSetup
import com.havi.musiclink.core.ble.LinkTransport
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.DeviceShows
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.ShowEntry
import com.havi.musiclink.core.protocol.Crc32
import com.havi.musiclink.core.protocol.DeviceMessage
import com.havi.musiclink.core.protocol.FrameType
import com.havi.musiclink.core.protocol.PacketReader
import com.havi.musiclink.core.protocol.PacketWriter
import com.havi.musiclink.core.protocol.Protocol
import com.havi.musiclink.core.protocol.ShowStatusCode
import com.havi.musiclink.core.protocol.hex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** PROTOCOL.md §11 in the link engine: a show goes out with the device's flow control, SHOWS comes back. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkEngineV13Test {

    private class FakeTransport(override val mtu: Int = 517) : LinkTransport {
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
        fun deviceSends(message: DeviceMessage) {
            deviceWriter.packetize(message.encode(), Protocol.maxPacketSize(mtu)).forEach { toPhone.trySend(it) }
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

    private val withShows = DeviceInfo(
        1, ArtFormat.JPEG, 240, 240, 32_768, true, true, 0, "t",
        supportsUpdateMode = true, buildId = "nowplaying-c3@1.3.0+3f2a1b0", supportsShows = true,
    )
    private val oldFirmware = withShows.copy(supportsShows = false)

    private val nowPlaying = MutableStateFlow<NowPlaying?>(null)
    private val engine = LinkEngine(CoreLog(), nowPlaying, MutableStateFlow(AppSettings()), ArtEncoder()) { _, _ -> }

    private fun TestScope.start(transport: FakeTransport, info: DeviceInfo) {
        launch { engine.runSession(transport, LinkSetup(info, transport.mtu)) }
        runCurrent()
    }

    private fun TestScope.stop(transport: FakeTransport) {
        transport.down.complete("bye")
        runCurrent()
    }

    /** The device's side: collects chunks, acks every 2048 bytes like the firmware's receiver. */
    private class Device(val transport: FakeTransport, val frames: Frames) {
        val stored = ByteArrayOutputStream()
        var acked = 0
        fun process(id: String): List<Int> {
            val types = mutableListOf<Int>()
            for (f in frames.take()) {
                val type = f[0].toInt() and 0xFF
                types += type
                when (type) {
                    FrameType.SHOW_BEGIN -> transport.deviceSends(DeviceMessage.ShowStatus(ShowStatusCode.READY.wire, 0, id))
                    FrameType.SHOW_CHUNK -> {
                        val offset = (f[1].toInt() and 0xFF) or ((f[2].toInt() and 0xFF) shl 8) or ((f[3].toInt() and 0xFF) shl 16)
                        assertEquals("sequential offsets", stored.size(), offset)
                        assertTrue("window kept", offset + f.size - 5 <= acked + Protocol.SHOW_WINDOW)
                        stored.write(f, 5, f.size - 5)
                        if (stored.size() - acked >= 2048) {
                            acked = stored.size()
                            transport.deviceSends(DeviceMessage.ShowStatus(ShowStatusCode.PROGRESS.wire, acked.toLong(), id))
                        }
                    }
                }
            }
            return types
        }
    }

    @Test
    fun aShowGoesOutWithFlowControlAndDone() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport, withShows)
        frames.take()
        val shows = DeviceShows(1_433_600, 1_433_600, "", 60, emptyList())
        transport.deviceSends(DeviceMessage.Shows(shows))
        runCurrent()
        assertEquals(shows, engine.shows.value)

        val data = ByteArray(20_000) { (it * 7).toByte() }
        val progress = mutableListOf<Float>()
        val result = async { engine.installShow("xm5", "xm5@1.0.0+3f2a1b0", data) { progress += it } }
        runCurrent()
        val device = Device(transport, frames)
        val first = device.process("xm5")
        assertEquals("BEGIN, then nothing until READY", listOf(FrameType.SHOW_BEGIN), first)
        var rounds = 0
        val types = mutableListOf<Int>()
        while (FrameType.SHOW_END !in types && rounds++ < 100) {
            runCurrent()
            types += device.process("xm5")
        }
        assertEquals(FrameType.SHOW_END, types.last())
        assertTrue(device.stored.toByteArray().contentEquals(data))
        assertEquals(Crc32.of(data), Crc32.of(device.stored.toByteArray()))
        transport.deviceSends(DeviceMessage.ShowStatus(ShowStatusCode.DONE.wire, data.size.toLong(), "xm5"))
        runCurrent()
        assertEquals(LinkEngine.ShowResult.Done, result.await())
        assertTrue(progress.isNotEmpty() && progress.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(1f, progress.last())

        // the new list
        val after = shows.copy(freeBytes = 1_413_120, screensaver = "xm5", items = listOf(ShowEntry("xm5", "xm5@1.0.0+3f2a1b0", 20_000)))
        transport.deviceSends(DeviceMessage.Shows(after))
        runCurrent()
        assertEquals(after, engine.shows.value)
        stop(transport)
        assertNull("no list without a session", engine.shows.value)
    }

    @Test
    fun aRefusalEndsTheInstall() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport, withShows)
        frames.take()
        val result = async { engine.installShow("xm5", "b", ByteArray(5000)) {} }
        runCurrent()
        assertEquals(listOf(FrameType.SHOW_BEGIN), frames.take().types())
        transport.deviceSends(DeviceMessage.ShowStatus(ShowStatusCode.NO_SPACE.wire, 0, "xm5"))
        runCurrent()
        val r = result.await() as LinkEngine.ShowResult.Refused
        assertEquals(ShowStatusCode.NO_SPACE, r.status)
        assertEquals("nothing more goes out", emptyList<Int>(), frames.take().types())
        stop(transport)
    }

    @Test
    fun silenceTimesOutAndTheDisplayIsToldToDropIt() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport, withShows)
        frames.take()
        val result = async { engine.installShow("xm5", "b", ByteArray(50_000)) {} }
        runCurrent()
        transport.deviceSends(DeviceMessage.ShowStatus(ShowStatusCode.READY.wire, 0, "xm5"))
        runCurrent()
        val sent = frames.take().types()
        assertEquals(FrameType.SHOW_BEGIN, sent.first())
        assertTrue(sent.drop(1).all { it == FrameType.SHOW_CHUNK })
        advanceTimeBy(Protocol.SHOW_STATUS_TIMEOUT_MS + 1_000)
        runCurrent()
        assertEquals(LinkEngine.ShowResult.NoAnswer, result.await())
        assertEquals("an early SHOW_END aborts it on the display", listOf(FrameType.SHOW_END), frames.take().types())
        stop(transport)
    }

    @Test
    fun aDisconnectLosesTheInstall() = runTest {
        val transport = FakeTransport()
        start(transport, withShows)
        val result = async { engine.installShow("xm5", "b", ByteArray(5000)) {} }
        runCurrent()
        stop(transport)
        assertEquals(LinkEngine.ShowResult.LinkLost, result.await())
    }

    @Test
    fun oldFirmwareGetsNoShowFrames() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport, oldFirmware)
        frames.take()
        val result = async { engine.installShow("xm5", "b", ByteArray(100)) {} }
        engine.deleteShow("xm5")
        engine.setScreensaver("xm5")
        runCurrent()
        assertEquals(LinkEngine.ShowResult.NotSupported, result.await())
        assertEquals(emptyList<Int>(), frames.take().types())
        transport.deviceSends(DeviceMessage.Shows(DeviceShows(1, 1, "", 60, emptyList())))
        runCurrent()
        assertNull(engine.shows.value)
        stop(transport)
    }

    @Test
    fun deleteAndScreensaverGoOutAsTheyAre() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport, withShows)
        frames.take()
        engine.setScreensaver("xm5", 120)
        engine.deleteShow("old")
        engine.setScreensaver("")
        runCurrent()
        assertEquals(listOf("7403786d357800", "73036f6c64", "74000000"), frames.take().map { hex(it) })
        stop(transport)
    }

    @Test
    fun noSessionMeansLinkLost() = runTest {
        val result = async { engine.installShow("xm5", "b", ByteArray(10)) {} }
        advanceTimeBy(6_000)
        assertEquals(LinkEngine.ShowResult.LinkLost, result.await())
    }
}
