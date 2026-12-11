package com.havi.musiclink.core.link

import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.art.ArtEncoder
import com.havi.musiclink.core.ble.LinkSetup
import com.havi.musiclink.core.ble.LinkTransport
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.protocol.DeviceMessage
import com.havi.musiclink.core.protocol.FrameType
import com.havi.musiclink.core.protocol.PacketReader
import com.havi.musiclink.core.protocol.PacketWriter
import com.havi.musiclink.core.protocol.Protocol
import com.havi.musiclink.core.protocol.UpdateStatusCode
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
import org.junit.Test

/** PROTOCOL.md §10 in the link engine: UPDATE_MODE out, UPDATE_STATUS back. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkEngineV12Test {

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

    private val withUpdater = DeviceInfo(
        1, ArtFormat.JPEG, 240, 240, 32_768, true, true, 0, "t",
        supportsUpdateMode = true, buildId = "nowplaying-c3@1.2.0+3f2a1b0",
    )
    private val oldFirmware = withUpdater.copy(supportsUpdateMode = false, buildId = "")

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

    @Test
    fun updateModeGoesOutAndTheAnswerComesBack() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport, withUpdater)
        assertEquals(listOf(FrameType.HELLO, FrameType.SESSION_CLEAR), frames.take().types())

        val reply = async { engine.requestUpdateMode("Zt8sQ2mN4vXc7LpA") }
        runCurrent()
        val sent = frames.take()
        assertEquals("60105a74387351326d4e34765863374c7041", hex(sent.single())) // golden update_mode

        transport.deviceSends(DeviceMessage.UpdateStatus(0, "MusicLink-1A2B").encode())
        runCurrent()
        val answer = reply.await()
        assertEquals(UpdateStatusCode.READY, answer?.status)
        assertEquals("MusicLink-1A2B", answer?.ssid)
        stop(transport)
    }

    @Test
    fun refusalsArriveAsTheirStatus() = runTest {
        val transport = FakeTransport()
        start(transport, withUpdater)
        val reply = async { engine.requestUpdateMode("abcdefgh") }
        runCurrent()
        transport.deviceSends(DeviceMessage.UpdateStatus(2, "").encode())
        runCurrent()
        assertEquals(UpdateStatusCode.UPDATER_TOO_OLD, reply.await()?.status)
        stop(transport)
    }

    @Test
    fun oldFirmwareIsNeverAsked() = runTest {
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport, oldFirmware)
        frames.take()
        val reply = async { engine.requestUpdateMode("abcdefgh") }
        runCurrent()
        assertNull(reply.await())
        assertEquals(emptyList<Int>(), frames.take().types())
        stop(transport)
    }

    @Test
    fun noAnswerTimesOut() = runTest {
        val transport = FakeTransport()
        start(transport, withUpdater)
        val reply = async { engine.requestUpdateMode("abcdefgh", timeoutMs = 8_000) }
        advanceTimeBy(8_001)
        assertNull(reply.await())
        stop(transport)
    }

    @Test
    fun requestsFromBeforeALinkAreDropped() = runTest {
        // Asked while disconnected: times out, and the next link doesn't send it.
        val stale = async { engine.requestUpdateMode("abcdefgh", timeoutMs = 1_000) }
        advanceTimeBy(1_001)
        assertNull(stale.await())
        val transport = FakeTransport()
        val frames = Frames(transport)
        start(transport, withUpdater)
        assertEquals(listOf(FrameType.HELLO, FrameType.SESSION_CLEAR), frames.take().types())
        stop(transport)
    }
}
