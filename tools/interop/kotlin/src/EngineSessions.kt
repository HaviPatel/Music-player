package com.havi.musiclink.interop

import android.graphics.Bitmap
import android.os.SystemClock
import com.havi.musiclink.core.CoreLog
import com.havi.musiclink.core.art.ArtworkEncoder
import com.havi.musiclink.core.art.EncodedArt
import com.havi.musiclink.core.ble.LinkSetup
import com.havi.musiclink.core.ble.LinkTransport
import com.havi.musiclink.core.link.LinkEngine
import com.havi.musiclink.core.model.AppSettings
import com.havi.musiclink.core.model.DeviceInfo
import com.havi.musiclink.core.model.MediaActions
import com.havi.musiclink.core.model.NowPlaying
import com.havi.musiclink.core.model.PlaybackStatus
import com.havi.musiclink.core.protocol.ArtMath
import com.havi.musiclink.core.protocol.Crc32
import com.havi.musiclink.core.protocol.DeviceCommand
import com.havi.musiclink.core.protocol.DeviceInfoCodec
import com.havi.musiclink.core.protocol.DeviceMessage
import com.havi.musiclink.core.protocol.FrameType
import com.havi.musiclink.core.protocol.PacketReader
import com.havi.musiclink.core.protocol.PlayState
import com.havi.musiclink.core.protocol.PlaybackSync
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
import kotlinx.coroutines.yield
import java.io.File
import java.util.IdentityHashMap
import java.util.function.LongSupplier
import kotlin.time.Duration.Companion.minutes

/**
 * The phone's real [LinkEngine] (+ CoreLog, models, protocol package) connected to the real
 * firmware receiver in device_sim, packet by packet, in both directions:
 * phone packets -> device_sim -> ART_STATUS / SYNC_REQUEST / COMMAND notifications -> engine.
 *
 * Virtual time (kotlinx-coroutines-test) drives SystemClock and the device's millis(), so
 * heartbeats, positions and the device's SYNC_REQUEST rate limit are deterministic.
 */
internal class EngineSession(
    root: File,
    val name: String,
    val mtu: Int,
    exe: String,
    /** What the firmware Receiver is configured with. */
    val receiver: DeviceCfg,
    /** What INFO announces to the phone (differs from [receiver] only to provoke TOO_LARGE). */
    announced: DeviceCfg = receiver,
) : AutoCloseable {
    val dir = File(root, name).apply {
        deleteRecursively()
        File(this, "art").mkdirs()
        SystemClock.clock = LongSupplier { 0L } // connect() runs on a fresh virtual clock starting at 0
    }
    val device = DeviceSim(exe, dir, mtu, receiver.format, receiver.maxBytes)
    val transcript = Transcript(File(dir, "transcript.txt"))

    /** INFO as the firmware encodes it, decoded by the phone (§4) — the setup the engine runs with. */
    val info: DeviceInfo = run {
        val name = hex("MusicLink interop".toByteArray())
        val lines = device.call("INFO ${announced.format} ${announced.width} ${announced.height} ${announced.maxBytes} 3 0 $name")
        DeviceInfoCodec.decode(unhex(lines.single { it.startsWith("I ") }.substring(2))) ?: error("INFO undecodable")
    }

    val nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val settings = MutableStateFlow(AppSettings())
    val commands = ArrayList<Pair<DeviceCommand, Int>>()
    private val log = CoreLog()
    private val images = IdentityHashMap<Bitmap, ByteArray>()
    private val imageFiles = IdentityHashMap<Bitmap, String>()
    private var imageCount = 0

    /** Stands in for ArtEncoder (Android graphics): bitmap -> prepared wire bytes, same contract. */
    private val encoder = ArtworkEncoder { source, inf ->
        // The real encoder never returns more than INFO.maxArtBytes (steps quality down, then gives up).
        images[source]?.takeIf { it.size <= inf.maxArtBytes }?.let {
            EncodedArt(inf.artFormat, inf.artWidth, inf.artHeight, it, Crc32.of(it), 85, Bitmap("preview"))
        }
    }
    val engine = LinkEngine(log, nowPlaying, settings, encoder) { command, arg -> commands += command to arg }
    var transport = SimTransport(this)
        private set

    private val checkpoints = ArrayList<Map<String, Any?>>()
    private val kotlinRx = PacketReader()
    private val kotlinFrames = ArrayList<Map<String, Any?>>()
    private val phoneRx = PacketReader()
    private val phoneReceived = ArrayList<Map<String, Any?>>()
    private var faultsUsed = false
    private val notes = ArrayList<String>()

    val chunkSize: Int get() = ArtMath.chunkDataSize(mtu)

    fun image(bytes: ByteArray): Bitmap {
        val label = "img${++imageCount}"
        val b = Bitmap(label)
        images[b] = bytes
        val file = "art/phone-$label.bin"
        File(dir, file).writeBytes(bytes)
        imageFiles[b] = file
        return b
    }

    fun np(
        t: TrackIn,
        art: Bitmap?,
        status: PlaybackStatus = PlaybackStatus.PLAYING,
        positionMs: Long = 61_500,
        speed: Float = 1f,
        actions: MediaActions = MediaActions.ALL,
    ) = NowPlaying(
        packageName = "com.apple.android.music",
        appLabel = t.source,
        title = t.title,
        artist = t.artist,
        album = t.album,
        durationMs = t.durationMs,
        artwork = art,
        status = status,
        positionMs = positionMs,
        positionUpdatedAt = SystemClock.elapsedRealtime(),
        playbackSpeed = speed,
        actions = actions,
    )

    fun note(s: String) {
        notes += s
        transcript.note(s)
    }

    /**
     * Marks the device event log and records what the device should show at this point.
     * [art]: a Bitmap (these exact bytes, for [track]), "cleared" (ART_CLEAR placeholder), "none".
     */
    fun checkpoint(name: String, track: TrackIn?, art: Any?, playback: Map<String, Any?>? = null) {
        transport.syncClock()
        device.mark(name)
        val now = SystemClock.elapsedRealtime()
        val m = linkedMapOf<String, Any?>("mark" to name, "now" to now, "track" to track?.json())
        m["art"] = when (art) {
            is Bitmap -> mapOf("file" to imageFiles.getValue(art), "track" to track?.json())
            is String -> art
            null -> "none"
            else -> error("bad art")
        }
        if (playback != null) m["playback"] = playback
        // The device runs PlaybackSync.LINK_LEAD_MS ahead of the phone while playing (the trip
        // over Bluetooth), so that is where its extrapolation should be.
        nowPlaying.value?.let { m["phone_position"] = PlaybackSync.sendPosition(it.livePositionMs(now), it.isPlaying) }
        checkpoints += m
    }

    // ---- wire plumbing (called by SimTransport) ----

    fun deliver(packets: List<ByteArray>, faulty: Boolean) {
        if (faulty) faultsUsed = true
        for (d in packets) {
            transcript.delivered(d, "") // always: a fault plan may be installed mid-session
            kotlinRx.feed(d)?.let { if (it.isNotEmpty()) kotlinFrames += frameDigest(it) }
            fromDevice(device.packet(d))
        }
    }

    fun fromDevice(notifications: List<ByteArray>) {
        for (n in notifications) {
            transcript.device(n)
            phoneRx.feed(n)?.let { f -> DeviceMessage.decode(f)?.let { phoneReceived += messageJson(it) } }
            transport.push(n)
        }
    }

    /** Runs one connection: [block] drives the phone's media state while the engine talks to the device. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun connect(block: suspend TestScope.(EngineSession) -> Unit) {
        runTest(timeout = 10.minutes) {
            SystemClock.clock = LongSupplier { testScheduler.currentTime }
            val session = launch { engine.runSession(transport, LinkSetup(info, mtu)) }
            runCurrent()
            this.block(this@EngineSession)
            transport.down.complete("test over")
            runCurrent()
            session.join()
        }
        // The next connection's virtual time starts at 0 again: NowPlaying built in between must agree.
        SystemClock.clock = LongSupplier { 0L }
    }

    /** Disconnect + reconnect: the device resets (onConnect), the phone starts a new session. */
    fun reconnect() {
        device.call("RESET")
        kotlinRx.reset()
        phoneRx.reset()
        note("---- reconnect ----")
        transport = SimTransport(this)
    }

    // ---- helpers for assertions ----

    val frames: List<ByteArray> get() = transport.allFrames

    fun framesOf(type: Int): List<ByteArray> = frames.filter { (it[0].toInt() and 0xFF) == type }

    fun artBeginIds(): List<Long> = framesOf(FrameType.ART_BEGIN).map { u32At(it, 1) }

    fun chunkFrames(artId: Long): Int = framesOf(FrameType.ART_CHUNK).count { u32At(it, 1) == artId }

    fun types(from: Int = 0): List<String> = frames.drop(from).map { frameName(it[0].toInt() and 0xFF) }

    fun lastArtStatus(): String? = engine.stats.value.lastArtStatus

    fun syncRequestsReceived(): Int = phoneReceived.count { it["type"] == "SYNC_REQUEST" }

    fun finish() {
        File(dir, "phone.log").writeText(
            log.entries.value.reversed().joinToString("\n") { "${it.level} ${it.tag}: ${it.message}" } + "\n",
        )
        val intent = mapOf(
            "kind" to "engine",
            "session" to name,
            "mtu" to mtu,
            "device" to receiver.json(),
            "checkpoints" to checkpoints,
            "phone_received" to phoneReceived,
            "kotlin_frames" to kotlinFrames,
            "kotlin_gaps" to kotlinRx.sequenceGaps,
            "faults" to faultsUsed,
            "notes" to notes,
        )
        File(dir, "intent.json").writeText(Json.encode(intent))
    }

    override fun close() {
        transcript.close()
        device.close()
    }
}

/** LinkTransport whose other end is device_sim. Frames the phone writes are also kept for assertions. */
internal class SimTransport(private val s: EngineSession) : LinkTransport {
    override val mtu: Int get() = s.mtu
    override val phy = MutableStateFlow("2M")
    private val toPhone = Channel<ByteArray>(Channel.UNLIMITED)
    override val incoming: ReceiveChannel<ByteArray> get() = toPhone
    val down = CompletableDeferred<String>()

    /** When gated, each packet write waits for a credit from [allow] (to change things mid-transfer). */
    var gated = false
    private val credits = Channel<Unit>(Channel.UNLIMITED)
    var fault: FaultPlan? = null
    private var index = 0
    private val ownFrames = PacketReader()
    val allFrames = ArrayList<ByteArray>()
    private var lastClock = -1L

    /** artId -> number of phone frames already written when the device's final non-OK status reached the phone. */
    val refusedAt = HashMap<Long, Int>()
    private val statusReader = PacketReader()

    fun allow(packets: Int) = repeat(packets) { credits.trySend(Unit) }

    fun ungate() {
        gated = false
        allow(1)
    }

    fun push(p: ByteArray) {
        statusReader.feed(p)?.let { f ->
            val m = DeviceMessage.decode(f)
            if (m is DeviceMessage.ArtStatus && m.code != 0 && m.code != 1) refusedAt.putIfAbsent(m.artId, allFrames.size)
        }
        toPhone.trySend(p)
    }

    fun syncClock() {
        val now = SystemClock.elapsedRealtime()
        if (now != lastClock) {
            lastClock = now
            s.fromDevice(s.device.time(now))
        }
    }

    /** The device sends something (COMMAND, ART_STATUS, SYNC_REQUEST) on its own. */
    fun deviceSends(line: String) {
        syncClock()
        s.fromDevice(s.device.notifications(s.device.call(line)))
    }

    override suspend fun writePacket(packet: ByteArray) {
        if (gated) credits.receive()
        s.transcript.phone(packet)
        ownFrames.feed(packet)?.let { allFrames += it }
        syncClock()
        val plan = fault
        s.deliver(plan?.apply(PacketView(index, packet)) ?: listOf(packet), plan != null)
        index++
        // A real write suspends until the stack takes the packet: let notifications be handled meanwhile.
        yield()
    }

    override suspend fun readRssi(): Int = -55

    override fun setHighThroughput(enabled: Boolean) = Unit

    override suspend fun awaitDisconnect(): String = down.await()
}

// ---------------------------------------------------------------------------------------------
// Scenarios
// ---------------------------------------------------------------------------------------------

private val JPEG_32K = DeviceCfg(1, 240, 240, 32_768)

/**
 * Expected device PLAYBACK; [sync]: the device's extrapolated position must equal the phone's live one.
 * [pos] and [posBase] are the phone's position; a playing one arrives PlaybackSync.LINK_LEAD_MS ahead.
 */
private fun pb(
    state: Int,
    rate: Int,
    actions: Int = 0x1F,
    pos: Long? = null,
    posBase: Long? = null,
    posSince: Long? = null,
    minAt: Long? = null,
    sync: Boolean = true,
) = mapOf(
    "state" to state, "rate" to rate, "actions" to actions,
    "pos" to pos?.let { PlaybackSync.sendPosition(it, state == PlayState.PLAYING) },
    "pos_base" to posBase?.let { PlaybackSync.sendPosition(it, state == PlayState.PLAYING) }, "pos_since" to posSince, "min_at" to minAt, "sync" to sync,
)

internal fun engineScenarios(root: File, exe: String) {
    for (mtu in listOf(23, 185, 247, 517)) Report.group("engine/session mtu=$mtu") { session(root, exe, mtu) }
    for (mtu in listOf(23, 185, 517)) {
        for (how in listOf("new-track", "no-art", "player-closed")) {
            Report.group("engine/supersede-$how mtu=$mtu") { supersede(root, exe, mtu, how) }
        }
    }
    for (mtu in listOf(23, 247)) Report.group("engine/crc-retry mtu=$mtu") { crcRetry(root, exe, mtu, corruptBoth = false) }
    Report.group("engine/crc-give-up mtu=185") { crcRetry(root, exe, 185, corruptBoth = true) }
    for (mtu in listOf(23, 185, 517)) {
        for (kind in listOf(FaultKind.DROP, FaultKind.DUPLICATE, FaultKind.SWAP_WITH_NEXT)) {
            Report.group("engine/${kind.name.lowercase()}-chunk-recovers mtu=$mtu") { faultRecovers(root, exe, mtu, kind) }
        }
    }
    for (mtu in listOf(23, 517)) Report.group("engine/player-reopened mtu=$mtu") { playerReopened(root, exe, mtu) }
    Report.group("engine/reorder-then-1s mtu=185") { reorderThenTime(root, exe, 185) }
    Report.group("engine/lost-playback-recovers mtu=185") { lostPlayback(root, exe, 185) }
    for (mtu in listOf(23, 517)) Report.group("engine/device-commands mtu=$mtu") { deviceCommands(root, exe, mtu) }
    for (mtu in listOf(23, 517)) Report.group("engine/rgb565 mtu=$mtu") { rgb565(root, exe, mtu) }
    Report.group("engine/too-large mtu=247") { tooLarge(root, exe, 247) }
    Report.group("engine/no-memory mtu=185") { noMemory(root, exe, 185) }
    Report.group("engine/no-artwork-device mtu=185") { noArtDevice(root, exe, 185) }
    Report.group("engine/reconnect mtu=185") { reconnect(root, exe, 185) }
}

/** A normal session: full sync, pause, heartbeat, seek, next track, identical image, late art, player closed. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun session(root: File, exe: String, mtu: Int) {
    EngineSession(root, "engine-session-mtu$mtu", mtu, exe, JPEG_32K).use { s ->
        val art1 = s.image(fakeJpeg(30_000, 101))
        s.nowPlaying.value = s.np(Tracks.ASCII, art1)
        s.connect {
            Report.eq("full sync order", listOf("HELLO", "TRACK", "PLAYBACK", "ART_BEGIN"), s.types().take(4))
            Report.eq("art #1 acknowledged", "OK", s.lastArtStatus())
            s.checkpoint("synced", Tracks.ASCII, art1, pb(PlayState.PLAYING, 1000, pos = 61_500))

            advanceTimeBy(2_000)
            s.nowPlaying.value = s.np(Tracks.ASCII, art1, PlaybackStatus.PAUSED, 63_500)
            runCurrent()
            s.checkpoint("paused", Tracks.ASCII, art1, pb(PlayState.PAUSED, 0, pos = 63_500))

            val resumedAt = testScheduler.currentTime
            s.nowPlaying.value = s.np(Tracks.ASCII, art1, PlaybackStatus.PLAYING, 63_500, speed = 1.25f)
            runCurrent()
            val before = s.framesOf(FrameType.PLAYBACK).size
            advanceTimeBy(5_600) // §6: PLAYBACK heartbeat every 5 s while playing
            runCurrent()
            Report.check("heartbeat PLAYBACK sent", s.framesOf(FrameType.PLAYBACK).size > before)
            s.checkpoint("heartbeat", Tracks.ASCII, art1, pb(PlayState.PLAYING, 1250, posBase = 63_500, posSince = resumedAt, minAt = resumedAt + 5_000))

            s.nowPlaying.value = s.np(Tracks.ASCII, art1, PlaybackStatus.PLAYING, 150_000)
            runCurrent()
            s.checkpoint("seek", Tracks.ASCII, art1, pb(PlayState.PLAYING, 1000, pos = 150_000))

            val art2Bytes = fakeJpeg(12_000, 102)
            val art2 = s.image(art2Bytes)
            val n0 = s.frames.size
            s.nowPlaying.value = s.np(Tracks.CJK, art2, positionMs = 0)
            runCurrent()
            Report.eq("next track order", listOf("TRACK", "PLAYBACK", "ART_BEGIN"), s.types(n0).take(3))
            s.checkpoint("next-track", Tracks.CJK, art2, pb(PlayState.PLAYING, 1000, pos = 0))

            val n1 = s.frames.size
            s.nowPlaying.value = s.np(Tracks.CJK, s.image(art2Bytes.copyOf()), positionMs = 0)
            runCurrent()
            Report.eq("identical image for the same track is not re-sent (§5)", emptyList<String>(), s.types(n1))

            val n2 = s.frames.size
            s.nowPlaying.value = s.np(Tracks.EMOJI, null, positionMs = 0)
            runCurrent()
            Report.eq("track without art", listOf("TRACK", "PLAYBACK", "ART_CLEAR"), s.types(n2))
            s.checkpoint("no-art", Tracks.EMOJI, "cleared")

            val art3 = s.image(fakeJpeg(9_000, 103))
            val n3 = s.frames.size
            s.nowPlaying.value = s.np(Tracks.EMOJI, art3, positionMs = 0)
            runCurrent()
            Report.eq("late art: artwork only (§6)", "ART_BEGIN", s.types(n3).firstOrNull())
            Report.check("late art: no TRACK/PLAYBACK", s.types(n3).none { it == "TRACK" || it == "PLAYBACK" })
            s.checkpoint("late-art", Tracks.EMOJI, art3)

            s.nowPlaying.value = null
            runCurrent()
            Report.eq("player closed", "SESSION_CLEAR", s.types().last())
            s.checkpoint("closed", null, "none")
        }
        s.finish()
    }
}

/** Art #1 is mid-transfer (after a PAUSE overtook it) when the track changes / loses art / the player closes. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun supersede(root: File, exe: String, mtu: Int, how: String) {
    EngineSession(root, "engine-supersede-$how-mtu$mtu", mtu, exe, JPEG_32K).use { s ->
        val art1 = s.image(fakeJpeg(30_000, 201))
        val art2 = s.image(fakeJpeg(25_000, 202))
        s.nowPlaying.value = s.np(Tracks.ASCII, art1)
        s.transport.gated = true
        s.connect {
            val total = (30_000 + s.chunkSize - 1) / s.chunkSize
            fun allowWhile(cond: () -> Boolean) {
                while (cond()) {
                    s.transport.allow(1)
                    runCurrent()
                }
            }
            allowWhile { s.chunkFrames(1) < total / 4 }
            s.nowPlaying.value = s.np(Tracks.ASCII, art1, PlaybackStatus.PAUSED, 61_500)
            runCurrent()
            allowWhile { s.framesOf(FrameType.PLAYBACK).size < 2 }
            Report.check("PLAYBACK(paused) overtook the remaining art chunks (§5)", s.chunkFrames(1) < total)
            allowWhile { s.chunkFrames(1) < total / 3 }
            s.note("supersede art #1 by: $how")
            when (how) {
                "new-track" -> s.nowPlaying.value = s.np(Tracks.EMOJI, art2, positionMs = 0)
                "no-art" -> s.nowPlaying.value = s.np(Tracks.EMOJI, null, positionMs = 0)
                "player-closed" -> s.nowPlaying.value = null
            }
            runCurrent()
            s.transport.ungate()
            runCurrent()
            Report.check("art #1 abandoned mid-transfer", s.chunkFrames(1) < total)
            Report.check("no ART_END for art #1", s.framesOf(FrameType.ART_END).none { u32At(it, 1) == 1L })
            when (how) {
                "new-track" -> {
                    Report.eq("art #2 acknowledged", "OK", s.lastArtStatus())
                    s.checkpoint("superseded", Tracks.EMOJI, art2)
                }
                "no-art" -> s.checkpoint("superseded", Tracks.EMOJI, "cleared")
                "player-closed" -> s.checkpoint("superseded", null, "none")
            }
        }
        s.finish()
    }
}

/** A chunk arrives corrupted: CRC_MISMATCH, the phone retries once with a new artId (§5). */
@OptIn(ExperimentalCoroutinesApi::class)
private fun crcRetry(root: File, exe: String, mtu: Int, corruptBoth: Boolean) {
    val name = if (corruptBoth) "engine-crc-give-up-mtu$mtu" else "engine-crc-retry-mtu$mtu"
    EngineSession(root, name, mtu, exe, JPEG_32K).use { s ->
        val art = s.image(fakeJpeg(6_000, 301))
        val cs = s.chunkSize.toLong()
        val faults = mutableListOf(Fault(FaultKind.CORRUPT_PAYLOAD, "chunk 1 of art #1") { it.chunk == 1L to cs })
        if (corruptBoth) faults += Fault(FaultKind.CORRUPT_PAYLOAD, "chunk 1 of art #2") { it.chunk == 2L to cs }
        s.transport.fault = FaultPlan(*faults.toTypedArray())
        s.nowPlaying.value = s.np(Tracks.ACCENTED, art)
        s.connect {
            Report.eq("ART_BEGIN artIds (one retry, new artId)", listOf(1L, 2L), s.artBeginIds())
            if (corruptBoth) {
                Report.eq("gave up after the retry", "CRC_MISMATCH", s.lastArtStatus())
                s.checkpoint("gave-up", Tracks.ACCENTED, "none")
            } else {
                Report.eq("retry acknowledged", "OK", s.lastArtStatus())
                s.checkpoint("retried", Tracks.ACCENTED, art)
            }
        }
        s.finish()
    }
}

/** A lost / duplicated / reordered art packet: gap -> SYNC_REQUEST (+ ABORTED) -> full sync -> art OK. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun faultRecovers(root: File, exe: String, mtu: Int, kind: FaultKind) {
    EngineSession(root, "engine-${kind.name.lowercase()}-chunk-mtu$mtu", mtu, exe, JPEG_32K).use { s ->
        val art = s.image(fakeJpeg(8_000, 401))
        val cs = s.chunkSize.toLong()
        s.transport.fault = FaultPlan(Fault(kind, "chunk 2 of art #1") { it.chunk == 1L to 2 * cs })
        s.nowPlaying.value = s.np(Tracks.CJK, art)
        s.connect {
            Report.eq("art re-sent after SYNC_REQUEST", "OK", s.lastArtStatus())
            Report.eq("ART_BEGIN artIds", listOf(1L, 2L), s.artBeginIds())
            Report.eq("phone stopped art #1 once the device aborted it", 0, chunksAfterRefusal(s, 1))
            s.checkpoint("recovered", Tracks.CJK, art, pb(PlayState.PLAYING, 1000, pos = 61_500))
        }
        s.finish()
    }
}

/**
 * The player closes (SESSION_CLEAR: the device shows its idle screen and drops its artwork,
 * MusicLink.cpp onSessionCleared) and reopens on the same track: the device must get the
 * artwork again (or ART_CLEAR again for a track without art).
 */
@OptIn(ExperimentalCoroutinesApi::class)
private fun playerReopened(root: File, exe: String, mtu: Int) {
    EngineSession(root, "engine-player-reopened-mtu$mtu", mtu, exe, JPEG_32K).use { s ->
        val bytes = fakeJpeg(6_000, 461)
        val art = s.image(bytes)
        s.nowPlaying.value = s.np(Tracks.ASCII, art)
        s.connect {
            Report.eq("art acknowledged", "OK", s.lastArtStatus())
            s.checkpoint("playing", Tracks.ASCII, art)
            s.nowPlaying.value = null
            runCurrent()
            s.checkpoint("closed", null, "none")
            val n0 = s.frames.size
            val again = s.image(bytes.copyOf()) // the player hands out a new Bitmap with the same image
            s.nowPlaying.value = s.np(Tracks.ASCII, again)
            runCurrent()
            Report.check("same track after SESSION_CLEAR: artwork sent again", "ART_BEGIN" in s.types(n0)) {
                "phone sent only ${s.types(n0)} — it still believes the device shows the image it acknowledged before SESSION_CLEAR"
            }
            s.checkpoint("reopened", Tracks.ASCII, again)

            s.nowPlaying.value = s.np(Tracks.CJK, null, positionMs = 0)
            runCurrent()
            s.checkpoint("no-art-track", Tracks.CJK, "cleared")
            s.nowPlaying.value = null
            runCurrent()
            val n1 = s.frames.size
            s.nowPlaying.value = s.np(Tracks.CJK, null, positionMs = 0)
            runCurrent()
            Report.check("same art-less track after SESSION_CLEAR: ART_CLEAR sent again", "ART_CLEAR" in s.types(n1)) {
                "phone sent only ${s.types(n1)}"
            }
            s.checkpoint("reopened-no-art", Tracks.CJK, "cleared")
        }
        s.finish()
    }
}

/**
 * One reordered pair = 3 SEQ gaps = one burst: the device sends ONE SYNC_REQUEST (gaps within
 * 1 s of the previous SYNC_REQUEST are ignored, not deferred: spec §6), so the phone re-syncs
 * (and re-sends the artwork) exactly once. A new gap after the quiet window is reported again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private fun reorderThenTime(root: File, exe: String, mtu: Int) {
    EngineSession(root, "engine-reorder-then-1s-mtu$mtu", mtu, exe, JPEG_32K).use { s ->
        val art = s.image(fakeJpeg(20_000, 451))
        val cs = s.chunkSize.toLong()
        s.transport.fault = FaultPlan(Fault(FaultKind.SWAP_WITH_NEXT, "chunks 2<->3 of art #1") { it.chunk == 1L to 2 * cs })
        s.nowPlaying.value = s.np(Tracks.CJK, art)
        s.connect {
            Report.eq("one SYNC_REQUEST for the 3 gaps of one reordered pair", 1, s.syncRequestsReceived())
            Report.eq("full sync re-sends the artwork once", listOf(1L, 2L), s.artBeginIds())
            advanceTimeBy(1_500) // past the device's 1 s quiet window
            s.transport.syncClock()
            runCurrent()
            Report.eq("no deferred SYNC_REQUEST after the quiet window", 1, s.syncRequestsReceived())
            Report.eq("no second re-sync", listOf(1L, 2L), s.artBeginIds())
            s.checkpoint("settled", Tracks.CJK, art)

            s.note("a new burst after the quiet window: chunk 2 of art #3 is lost")
            val art2 = s.image(fakeJpeg(20_000, 452))
            s.transport.fault = FaultPlan(Fault(FaultKind.DROP, "chunk 2 of art #3") { it.chunk == 3L to 2 * cs })
            s.nowPlaying.value = s.np(Tracks.CJK, art2) // same track, new image
            runCurrent()
            Report.eq("a later gap gets its own SYNC_REQUEST", 2, s.syncRequestsReceived())
            Report.eq("art #3 lost, re-sent as #4 by the full sync", listOf(1L, 2L, 3L, 4L), s.artBeginIds())
            Report.eq("art acknowledged", "OK", s.lastArtStatus())
            s.checkpoint("second-burst", Tracks.CJK, art2)
        }
        s.finish()
    }
}

/** A PLAYBACK(paused) is lost; the gap is noticed on the next packet, the device asks for a full sync. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun lostPlayback(root: File, exe: String, mtu: Int) {
    EngineSession(root, "engine-lost-playback-mtu$mtu", mtu, exe, JPEG_32K).use { s ->
        val art = s.image(fakeJpeg(3_000, 501))
        s.nowPlaying.value = s.np(Tracks.ASCII, art)
        s.connect {
            s.transport.fault = FaultPlan(Fault(FaultKind.DROP, "PLAYBACK(paused)") { it.type == FrameType.PLAYBACK })
            s.nowPlaying.value = s.np(Tracks.ASCII, art, PlaybackStatus.PAUSED, 62_000)
            runCurrent()
            s.note("the device missed the pause and can't know it yet (nothing else was sent)")
            s.checkpoint("missed-pause", Tracks.ASCII, art, pb(PlayState.PLAYING, 1000, pos = 61_500, sync = false))
            advanceTimeBy(1_500)
            s.nowPlaying.value = s.np(Tracks.ASCII, art, PlaybackStatus.PAUSED, 62_000, actions = MediaActions.ALL.copy(seek = false))
            runCurrent()
            s.checkpoint("resynced", Tracks.ASCII, art, pb(PlayState.PAUSED, 0, actions = 0x0F, pos = 62_000))
        }
        s.finish()
    }
}

/** Device -> phone through the engine: every COMMAND, an unknown one, a stray ART_STATUS, SYNC_REQUEST. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun deviceCommands(root: File, exe: String, mtu: Int) {
    EngineSession(root, "engine-commands-mtu$mtu", mtu, exe, JPEG_32K).use { s ->
        s.nowPlaying.value = s.np(Tracks.ASCII, null)
        s.connect {
            for (line in listOf("CMD 1 0", "CMD 2 0", "CMD 3 0", "CMD 4 0", "CMD 5 0", "CMD 6 90000", "CMD 6 2147483647", "CMD 9 0", "STATUS 77 0")) {
                s.transport.deviceSends(line)
            }
            runCurrent()
            Report.eq(
                "commands reached the media layer",
                listOf(
                    DeviceCommand.PLAY to 0, DeviceCommand.PAUSE to 0, DeviceCommand.TOGGLE to 0, DeviceCommand.NEXT to 0,
                    DeviceCommand.PREVIOUS to 0, DeviceCommand.SEEK_TO to 90_000, DeviceCommand.SEEK_TO to Int.MAX_VALUE,
                ),
                s.commands,
            )
            Report.eq("commandsReceived counts the unknown one", 8L, s.engine.stats.value.commandsReceived)
            val n0 = s.frames.size
            s.transport.deviceSends("SYNC")
            runCurrent()
            Report.eq("SYNC_REQUEST -> full sync", listOf("TRACK", "PLAYBACK", "ART_CLEAR"), s.types(n0))
            s.checkpoint("after-sync", Tracks.ASCII, "cleared")
        }
        s.finish()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun rgb565(root: File, exe: String, mtu: Int) {
    val cfg = DeviceCfg(2, 80, 60, 80 * 60 * 2)
    EngineSession(root, "engine-rgb565-mtu$mtu", mtu, exe, cfg).use { s ->
        val rnd = java.util.Random(7)
        val art = s.image(ArtMath.packRgb565(IntArray(80 * 60) { rnd.nextInt() }))
        s.nowPlaying.value = s.np(Tracks.CJK, art)
        s.connect {
            Report.eq("RGB565 acknowledged", "OK", s.lastArtStatus())
            Report.eq("ART_BEGIN format", 2, s.framesOf(FrameType.ART_BEGIN).single()[9].toInt())
            s.checkpoint("shown", Tracks.CJK, art)
        }
        s.finish()
    }
}

/** INFO says 64 KB but the receiver holds 32 KB: TOO_LARGE, the phone gives up (§5). */
@OptIn(ExperimentalCoroutinesApi::class)
private fun tooLarge(root: File, exe: String, mtu: Int) {
    EngineSession(root, "engine-too-large-mtu$mtu", mtu, exe, JPEG_32K, announced = JPEG_32K.copy(maxBytes = 65_536)).use { s ->
        val big = s.image(fakeJpeg(40_000, 601))
        val small = s.image(fakeJpeg(10_000, 602))
        s.nowPlaying.value = s.np(Tracks.ASCII, big)
        s.connect {
            Report.eq("device refused", "TOO_LARGE", s.lastArtStatus())
            Report.eq("no retry for TOO_LARGE", listOf(1L), s.artBeginIds())
            val wasted = chunksAfterRefusal(s, 1)
            Report.check("phone stops sending art #1 after TOO_LARGE (\"give up\", §5)", wasted == 0) {
                "$wasted ART_CHUNK/ART_END frames of art #1 (${s.chunkFrames(1)} chunks in total) were still sent after the phone had received TOO_LARGE"
            }
            s.nowPlaying.value = s.np(Tracks.CJK, small, positionMs = 0)
            runCurrent()
            Report.eq("next track's art", "OK", s.lastArtStatus())
            s.checkpoint("next", Tracks.CJK, small)
        }
        s.finish()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun noMemory(root: File, exe: String, mtu: Int) {
    EngineSession(root, "engine-no-memory-mtu$mtu", mtu, exe, JPEG_32K).use { s ->
        val a = s.image(fakeJpeg(5_000, 701))
        val b = s.image(fakeJpeg(5_000, 702))
        s.device.call("NOMEM 1")
        s.nowPlaying.value = s.np(Tracks.ASCII, a)
        s.connect {
            Report.eq("device out of buffers", "NO_MEMORY", s.lastArtStatus())
            Report.eq("phone stops sending art #1 after NO_MEMORY", 0, chunksAfterRefusal(s, 1))
            s.device.call("NOMEM 0")
            s.nowPlaying.value = s.np(Tracks.CJK, b, positionMs = 0)
            runCurrent()
            Report.eq("next art", "OK", s.lastArtStatus())
            s.checkpoint("next", Tracks.CJK, b)
        }
        s.finish()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun noArtDevice(root: File, exe: String, mtu: Int) {
    EngineSession(root, "engine-no-artwork-mtu$mtu", mtu, exe, DeviceCfg(0, 0, 0, 0)).use { s ->
        s.nowPlaying.value = s.np(Tracks.ACCENTED, s.image(fakeJpeg(4_000, 801)))
        s.connect {
            Report.check("no ART_* frames for a device without artwork", s.types().none { it.startsWith("ART_") }) { s.types().toString() }
            s.checkpoint("synced", Tracks.ACCENTED, "none", pb(PlayState.PLAYING, 1000, pos = 61_500))
        }
        s.finish()
    }
}

/** Two connections to the same device: SEQ restarts at 0 on both sides, artIds restart. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun reconnect(root: File, exe: String, mtu: Int) {
    EngineSession(root, "engine-reconnect-mtu$mtu", mtu, exe, JPEG_32K).use { s ->
        val a = s.image(fakeJpeg(7_000, 901))
        s.nowPlaying.value = s.np(Tracks.ASCII, a)
        s.connect {
            Report.eq("first connection art", "OK", s.lastArtStatus())
            s.checkpoint("first", Tracks.ASCII, a)
        }
        s.reconnect()
        val b = s.image(fakeJpeg(7_000, 902))
        s.nowPlaying.value = s.np(Tracks.CJK, b)
        s.connect {
            Report.eq("second connection art", "OK", s.lastArtStatus())
            Report.eq("artIds restart per connection", listOf(1L), s.artBeginIds())
            s.checkpoint("second", Tracks.CJK, b)
        }
        s.finish()
    }
}

/** ART_CHUNK / ART_END frames for [artId] written after the phone had received a final refusal for it. */
private fun chunksAfterRefusal(s: EngineSession, artId: Long): Int {
    val at = s.transport.refusedAt[artId] ?: return 0
    return s.frames.drop(at).count {
        val t = it[0].toInt() and 0xFF
        (t == FrameType.ART_CHUNK || t == FrameType.ART_END) && u32At(it, 1) == artId
    }
}
