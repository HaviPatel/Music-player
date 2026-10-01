package com.havi.musiclink.core.link

import android.graphics.Bitmap
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.art.ArtworkEncoder
import com.havi.musiclink.core.art.EncodedArt
import com.havi.musiclink.core.ble.LinkSetup
import com.havi.musiclink.core.ble.LinkTransport
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.MediaActions
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PlaybackStatus
import com.havi.musiclink.core.protocol.ArtMath
import com.havi.musiclink.core.protocol.Crc32
import com.havi.musiclink.core.protocol.FrameType
import com.havi.musiclink.core.protocol.PacketReader
import com.havi.musiclink.core.protocol.PacketWriter
import com.havi.musiclink.core.protocol.Protocol
import com.havi.musiclink.core.protocol.TrackIds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.IdentityHashMap

/** Artwork side of the link engine (PROTOCOL.md §5) with a fake encoder and a credit-gated transport. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkEngineArtTest {

    /** Phone frame as seen by the device. */
    private class Frame(val type: Int, val bytes: ByteArray) {
        private fun u32(at: Int): Long =
            (0..3).fold(0L) { acc, i -> acc or ((bytes[at + i].toLong() and 0xFF) shl (8 * i)) }

        val artId: Long get() = u32(1)
        val beginTrackId: Long get() = u32(5)
        val beginSize: Long get() = u32(14)
        val beginCrc: Long get() = u32(18)
        val chunkOffset: Long get() = u32(5)
        val chunkData: ByteArray get() = bytes.copyOfRange(9, bytes.size)
    }

    private class GatedTransport(override val mtu: Int) : LinkTransport {
        override val phy = MutableStateFlow("1M")
        val toPhone = Channel<ByteArray>(Channel.UNLIMITED)
        override val incoming: ReceiveChannel<ByteArray> get() = toPhone
        val down = CompletableDeferred<String>()
        val packets = mutableListOf<ByteArray>()
        val priorityChanges = mutableListOf<Boolean>()
        private var highThroughput = false
        private val credits = Channel<Unit>(Channel.UNLIMITED)
        private val deviceWriter = PacketWriter()

        /** When true, each packet write waits for a credit from [allow]. */
        var gated = false

        fun allow(packets: Int) = repeat(packets) { credits.trySend(Unit) }

        override suspend fun writePacket(packet: ByteArray) {
            if (gated) credits.receive()
            packets += packet
        }

        override suspend fun readRssi(): Int? = null

        override fun setHighThroughput(enabled: Boolean) {
            if (enabled != highThroughput) priorityChanges += enabled
            highThroughput = enabled
        }

        override suspend fun awaitDisconnect(): String = down.await()

        fun artStatus(artId: Int, status: Int) {
            val frame = byteArrayOf(FrameType.ART_STATUS.toByte(), artId.toByte(), 0, 0, 0, status.toByte())
            deviceWriter.packetize(frame, Protocol.maxPacketSize(mtu)).forEach { toPhone.trySend(it) }
        }
    }

    private val device = DeviceInfo(1, ArtFormat.JPEG, 240, 240, 32_768, hasDisplay = true, hasControls = true, jpegQuality = 0, firmwareName = "t")

    // Only bitmap identity matters to the engine; the fake encoder maps each bitmap to image bytes.
    private val images = IdentityHashMap<Bitmap, ByteArray>()
    private var encodeCalls = 0
    private val encoder = ArtworkEncoder { source, info, _ ->
        encodeCalls++
        images[source]?.let { EncodedArt(info.artFormat, info.artWidth, info.artHeight, it, Crc32.of(it), 85, source) }
    }

    private val nowPlaying = MutableStateFlow<NowPlaying?>(null)
    private val settings = MutableStateFlow(AppSettings())
    private val engine = LinkEngine(CoreLog(), nowPlaying, settings, encoder) { _, _ -> }

    /** A Bitmap object without the Android runtime (never drawn: the encoder is fake). */
    private fun bitmap(imageBytes: ByteArray?): Bitmap {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val bitmap = unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, Bitmap::class.java) as Bitmap
        if (imageBytes != null) images[bitmap] = imageBytes
        return bitmap
    }

    private fun image(size: Int, seed: Int) = ByteArray(size) { (it * 31 + seed).toByte() }

    private fun track(title: String, art: Bitmap?, status: PlaybackStatus = PlaybackStatus.PLAYING) = NowPlaying(
        packageName = "com.apple.android.music",
        appLabel = "Apple Music",
        title = title,
        artist = "The Weeknd",
        album = "After Hours",
        durationMs = 200_040,
        artwork = art,
        status = status,
        positionMs = 1_000,
        positionUpdatedAt = 0,
        playbackSpeed = 1f,
        actions = MediaActions.ALL,
    )

    private class Frames(private val transport: GatedTransport) {
        private val reader = PacketReader()
        private var consumed = 0

        fun take(): List<Frame> {
            val frames = transport.packets.drop(consumed).mapNotNull { reader.feed(it) }
            consumed = transport.packets.size
            return frames.map { Frame(it[0].toInt() and 0xFF, it) }
        }
    }

    private fun TestScope.start(transport: GatedTransport) {
        launch { engine.runSession(transport, LinkSetup(device, transport.mtu)) }
        runCurrent()
    }

    private fun TestScope.stop(transport: GatedTransport) {
        transport.down.complete("bye")
        runCurrent()
    }

    private fun List<Frame>.types() = map { it.type }

    private fun reassemble(chunks: List<Frame>): ByteArray {
        val out = ByteArrayOutputStream()
        var expected = 0L
        for (chunk in chunks) {
            assertEquals("offsets strictly sequential", expected, chunk.chunkOffset)
            out.write(chunk.chunkData)
            expected += chunk.chunkData.size
        }
        return out.toByteArray()
    }

    @Test
    fun artworkFollowsTrackAndPlaybackInOnePacketChunks() = runTest {
        val img = image(1_000, seed = 1)
        nowPlaying.value = track("Blinding Lights", bitmap(img))
        val transport = GatedTransport(mtu = 185)
        val frames = Frames(transport)
        start(transport)

        val sent = frames.take()
        val chunkSize = ArtMath.chunkDataSize(185)
        val chunkCount = (img.size + chunkSize - 1) / chunkSize
        assertEquals(
            listOf(FrameType.HELLO, FrameType.TRACK, FrameType.PLAYBACK, FrameType.ART_BEGIN) +
                List(chunkCount) { FrameType.ART_CHUNK } + FrameType.ART_END,
            sent.types(),
        )
        val begin = sent[3]
        assertEquals(1L, begin.artId)
        assertEquals(TrackIds.of("Blinding Lights", "The Weeknd", "After Hours"), begin.beginTrackId)
        assertEquals(img.size.toLong(), begin.beginSize)
        assertEquals(Crc32.of(img), begin.beginCrc)
        val chunks = sent.filter { it.type == FrameType.ART_CHUNK }
        assertArrayEquals(img, reassemble(chunks))
        assertTrue(chunks.dropLast(1).all { it.chunkData.size == chunkSize })
        // Every chunk frame filled exactly one packet: total packets = 1 + 1 + 1 + 1 + chunks + 1.
        assertEquals(5 + chunkCount, transport.packets.size)
        assertEquals(listOf(true, false), transport.priorityChanges) // HIGH during the transfer only
        assertEquals(img.size, engine.stats.value.lastArtBytes)
        assertEquals(1f, engine.stats.value.artTransferProgress)

        transport.artStatus(artId = 1, status = 0)
        runCurrent()
        assertEquals("OK", engine.stats.value.lastArtStatus)
        assertNull(engine.stats.value.artTransferProgress)

        // Same image again (new bitmap object, identical bytes) for the same track: not re-sent.
        nowPlaying.value = track("Blinding Lights", bitmap(img.copyOf()))
        runCurrent()
        assertEquals(emptyList<Int>(), frames.take().types())
        stop(transport)
    }

    @Test
    fun crcMismatchIsRetriedOnceWithANewArtId() = runTest {
        val img = image(300, seed = 2)
        nowPlaying.value = track("Blinding Lights", bitmap(img))
        val transport = GatedTransport(mtu = 247)
        val frames = Frames(transport)
        start(transport)
        frames.take()

        transport.artStatus(artId = 1, status = 1) // CRC_MISMATCH
        runCurrent()
        val retry = frames.take()
        assertEquals(FrameType.ART_BEGIN, retry.first().type)
        assertEquals(2L, retry.first().artId)
        assertArrayEquals(img, reassemble(retry.filter { it.type == FrameType.ART_CHUNK }))

        transport.artStatus(artId = 2, status = 1) // corrupted again: give up
        runCurrent()
        assertEquals(emptyList<Int>(), frames.take().types())
        assertEquals("CRC_MISMATCH", engine.stats.value.lastArtStatus)

        // A status for a superseded transfer is ignored.
        transport.artStatus(artId = 1, status = 0)
        runCurrent()
        assertEquals("CRC_MISMATCH", engine.stats.value.lastArtStatus)
        stop(transport)
    }

    @Test
    fun controlFramesOvertakeChunksAndANewTrackAbandonsTheOldArtwork() = runTest {
        nowPlaying.value = track("Blinding Lights", bitmap(image(200, seed = 3)))
        val transport = GatedTransport(mtu = 23).apply { gated = true }
        val frames = Frames(transport)
        start(transport)

        // HELLO (1 packet) + TRACK (4) + PLAYBACK (1) + ART_BEGIN (2) + 3 chunks (1 each).
        transport.allow(11)
        runCurrent()
        assertEquals(
            listOf(FrameType.HELLO, FrameType.TRACK, FrameType.PLAYBACK, FrameType.ART_BEGIN) + List(3) { FrameType.ART_CHUNK },
            frames.take().types(),
        )

        // Pause mid-transfer: the chunk already being written finishes, then PLAYBACK jumps the queue.
        nowPlaying.value = track("Blinding Lights", nowPlaying.value!!.artwork, PlaybackStatus.PAUSED)
        runCurrent()
        transport.allow(2)
        runCurrent()
        assertEquals(listOf(FrameType.ART_CHUNK, FrameType.PLAYBACK), frames.take().types())

        // New track with its own artwork: the rest of transfer #1 is dropped.
        val nextImage = image(50, seed = 4)
        nowPlaying.value = track("Save Your Tears", bitmap(nextImage))
        runCurrent()
        transport.allow(1_000)
        runCurrent()
        val rest = frames.take()
        assertEquals(
            listOf(FrameType.ART_CHUNK, FrameType.TRACK, FrameType.PLAYBACK, FrameType.ART_BEGIN) +
                List(5) { FrameType.ART_CHUNK } + FrameType.ART_END,
            rest.types(),
        )
        assertEquals(1L, rest[0].artId) // the chunk that was already in flight
        assertEquals(40L, rest[0].chunkOffset)
        val begin = rest[3]
        assertEquals(2L, begin.artId)
        assertEquals(TrackIds.of("Save Your Tears", "The Weeknd", "After Hours"), begin.beginTrackId)
        assertArrayEquals(nextImage, reassemble(rest.filter { it.type == FrameType.ART_CHUNK && it.artId == 2L }))
        stop(transport)
    }

    @Test
    fun refusedArtworkStopsStreaming() = runTest {
        nowPlaying.value = track("Blinding Lights", bitmap(image(200, seed = 7)))
        val transport = GatedTransport(mtu = 23).apply { gated = true }
        val frames = Frames(transport)
        start(transport)
        // HELLO + TRACK + PLAYBACK + ART_BEGIN + 2 of 20 chunks.
        transport.allow(10)
        runCurrent()
        assertEquals(2, frames.take().count { it.type == FrameType.ART_CHUNK })

        transport.artStatus(artId = 1, status = 2) // TOO_LARGE
        runCurrent()
        transport.allow(1_000)
        runCurrent()
        // Only the chunk that was already being written goes out; no more chunks, no ART_END.
        val after = frames.take()
        assertEquals(listOf(FrameType.ART_CHUNK), after.types())
        assertEquals("TOO_LARGE", engine.stats.value.lastArtStatus)
        assertNull(engine.stats.value.artTransferProgress)
        stop(transport)
    }

    @Test
    fun artworkIsResentWhenThePlayerComesBackAfterSessionClear() = runTest {
        val art = bitmap(image(300, seed = 8))
        nowPlaying.value = track("Blinding Lights", art)
        val transport = GatedTransport(mtu = 247)
        val frames = Frames(transport)
        start(transport)
        frames.take()
        transport.artStatus(artId = 1, status = 0)
        runCurrent()
        assertEquals("OK", engine.stats.value.lastArtStatus)

        nowPlaying.value = null // Apple Music closed: the device drops its artwork
        runCurrent()
        assertEquals(listOf(FrameType.SESSION_CLEAR), frames.take().types())

        nowPlaying.value = track("Blinding Lights", art) // reopened on the same song
        runCurrent()
        val again = frames.take()
        assertEquals(
            listOf(FrameType.TRACK, FrameType.PLAYBACK, FrameType.ART_BEGIN, FrameType.ART_CHUNK, FrameType.ART_CHUNK, FrameType.ART_END),
            again.types(),
        )
        assertEquals(2L, again[2].artId)
        stop(transport)
    }

    @Test
    fun encoderFailureFallsBackToArtClear() = runTest {
        val failing = LinkEngine(CoreLog(), nowPlaying, settings, { _, _, _ -> throw IllegalStateException("boom") }) { _, _ -> }
        nowPlaying.value = track("Blinding Lights", bitmap(image(100, seed = 9)))
        val transport = GatedTransport(mtu = 247)
        val frames = Frames(transport)
        launch { failing.runSession(transport, LinkSetup(device, transport.mtu)) }
        runCurrent()
        assertEquals(
            listOf(FrameType.HELLO, FrameType.TRACK, FrameType.PLAYBACK, FrameType.ART_CLEAR),
            frames.take().types(),
        )
        stop(transport)
    }

    @Test
    fun implausibleInfoMeansNoArtwork() = runTest {
        nowPlaying.value = track("Blinding Lights", bitmap(image(100, seed = 10)))
        val transport = GatedTransport(mtu = 247)
        val frames = Frames(transport)
        launch { engine.runSession(transport, LinkSetup(device.copy(artWidth = 4096), transport.mtu)) }
        runCurrent()
        assertEquals(listOf(FrameType.HELLO, FrameType.TRACK, FrameType.PLAYBACK), frames.take().types())
        assertEquals(0, encodeCalls)
        stop(transport)
    }

    @Test
    fun lateArtworkForTheSameTrackSendsOnlyArtwork() = runTest {
        nowPlaying.value = track("Blinding Lights", art = null)
        val transport = GatedTransport(mtu = 247)
        val frames = Frames(transport)
        start(transport)
        assertEquals(
            listOf(FrameType.HELLO, FrameType.TRACK, FrameType.PLAYBACK, FrameType.ART_CLEAR),
            frames.take().types(),
        )

        nowPlaying.value = track("Blinding Lights", bitmap(image(100, seed = 5)))
        runCurrent()
        assertEquals(listOf(FrameType.ART_BEGIN, FrameType.ART_CHUNK, FrameType.ART_END), frames.take().types())
        stop(transport)
    }

    @Test
    fun artThatDoesNotFitOrIsDisabledBecomesArtClear() = runTest {
        nowPlaying.value = track("Blinding Lights", bitmap(imageBytes = null)) // encoder: doesn't fit
        val transport = GatedTransport(mtu = 247)
        val frames = Frames(transport)
        start(transport)
        assertEquals(FrameType.ART_CLEAR, frames.take().last().type)

        nowPlaying.value = track("Save Your Tears", bitmap(image(400, seed = 6)))
        runCurrent()
        assertEquals(FrameType.ART_END, frames.take().last().type)

        val callsBefore = encodeCalls
        settings.value = settings.value.copy(sendArtwork = false)
        runCurrent()
        assertEquals(listOf(FrameType.ART_CLEAR), frames.take().types())
        assertEquals(callsBefore, encodeCalls)

        // Turning it back on re-sends the artwork (the device was told to show a placeholder).
        settings.value = settings.value.copy(sendArtwork = true)
        runCurrent()
        assertEquals(FrameType.ART_BEGIN, frames.take().first().type)
        stop(transport)
    }
}
