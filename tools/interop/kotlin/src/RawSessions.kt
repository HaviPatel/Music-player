package com.havi.musiclink.interop

import com.havi.musiclink.core.protocol.ArtMath
import com.havi.musiclink.core.protocol.ArtTransfer
import com.havi.musiclink.core.protocol.Crc32
import com.havi.musiclink.core.protocol.DeviceMessage
import com.havi.musiclink.core.protocol.FrameType
import com.havi.musiclink.core.protocol.LinkScheduler
import com.havi.musiclink.core.protocol.PacketReader
import com.havi.musiclink.core.protocol.PacketWriter
import com.havi.musiclink.core.protocol.PhoneFrames
import com.havi.musiclink.core.protocol.PlayState
import com.havi.musiclink.core.protocol.Protocol
import com.havi.musiclink.core.protocol.TrackIds
import java.io.File
import java.util.IdentityHashMap

internal data class TrackIn(val title: String, val artist: String, val album: String, val source: String, val durationMs: Long) {
    val id: Long get() = TrackIds.of(title, artist, album)

    fun frame(): ByteArray = PhoneFrames.track(id, durationMs, title, artist, album, source)

    fun json(): Map<String, Any?> =
        mapOf("title" to title, "artist" to artist, "album" to album, "source" to source, "duration" to durationMs)
}

internal data class PlaybackIn(val state: Int, val positionMs: Long, val rate: Int, val actions: Int) {
    fun frame(): ByteArray = PhoneFrames.playback(state, positionMs, rate, actions)

    fun json(): Map<String, Any?> = mapOf("state" to state, "pos" to positionMs, "rate" to rate, "actions" to actions)
}

/** What the firmware Receiver is configured with (INFO.artFormat / maxArtBytes). */
internal data class DeviceCfg(val format: Int, val width: Int, val height: Int, val maxBytes: Long) {
    fun json(): Map<String, Any?> = mapOf("format" to format, "w" to width, "h" to height, "max" to maxBytes)

    companion object {
        val JPEG_240 = DeviceCfg(1, 240, 240, 65_536)
    }
}

internal object Tracks {
    val ASCII = TrackIn("Blinding Lights", "The Weeknd", "After Hours", "Apple Music", 200_040)
    val ACCENTED = TrackIn("Café del Mar (Energy 52 Remix)", "Beyoncé & Sigur Rós", "Ágætis byrjun — Édition spéciale", "Apple Music", 312_000)
    val CJK = TrackIn("夜に駆ける", "YOASOBI", "THE BOOK", "Apple Music", 261_000)
    val EMOJI = TrackIn("🔥🎵 Fire Song 🎶", "👩🏽‍🎤 & 🧑‍🚀", "😀😃😄😁", "Spotify 🎧", 1)

    /**
     * Every field over 255 bytes, cut points chosen so the cut lands inside a code point:
     * title  "ab" + 130×é + 40×x  (302 B; byte 255 is the 2nd byte of an é  -> 254 B)
     * artist "a" + 60×日本         (361 B; byte 255 is inside a 3-byte char  -> 253 B)
     * album  254×x + 😀            (258 B; byte 255 is inside the emoji       -> 254 B)
     * source 256×s                (plain ASCII                              -> 255 B)
     * duration -1 (some players' "unknown") must reach the device as 0.
     */
    val LONG = TrackIn("ab" + "é".repeat(130) + "x".repeat(40), "a" + "日本".repeat(60), "x".repeat(254) + "😀", "s".repeat(256), -1)

    /** Exactly 255 bytes ending in a 3-byte char, and a 300-byte all-emoji string. */
    val EXACT = TrackIn("x".repeat(252) + "語", "🎵".repeat(75), "", "", 4_294_967_295L)

    /** U+0000 everywhere: §3 says senders never include it (the phone strips it, trackId included). */
    val NUL = TrackIn("Nul\u0000Title", "Art\u0000ist", "\u0000", "Src\u0000\u0000", 180_000)
}

internal object Playbacks {
    val PLAYING = PlaybackIn(PlayState.PLAYING, 61_500, 1000, 0x1F)
    val PAUSED = PlaybackIn(PlayState.PAUSED, 61_500, 0, 0x1D)
    val BUFFERING = PlaybackIn(PlayState.BUFFERING, 0, 0, 0x03)
    val FAST = PlaybackIn(PlayState.PLAYING, 12_345, 1500, 0x1F)
    val STOPPED_HUGE = PlaybackIn(PlayState.STOPPED, 5_000_000_000L, 0, 0)
    val SLOW = PlaybackIn(PlayState.PLAYING, 0, 500, 0x04)
}

/**
 * One phone -> device connection driven by the phone's real protocol package: frames from
 * [PhoneFrames], ordering/coalescing/supersession from [LinkScheduler] + [ArtTransfer],
 * packets from [PacketWriter]. Each packet goes to device_sim as soon as it is produced.
 *
 * With [autoExpect], the expected device events are derived from the frames sent and the
 * ESP32 rules of PROTOCOL.md §5 (a model of the spec, not of the firmware code).
 */
internal class RawSession(
    root: File,
    val name: String,
    val mtu: Int,
    val cfg: DeviceCfg,
    exe: String,
    private val fault: FaultPlan? = null,
    private val autoExpect: Boolean = fault == null,
) : AutoCloseable {
    val dir = File(root, name).apply {
        deleteRecursively()
        File(this, "art").mkdirs()
    }
    val maxPacket = Protocol.maxPacketSize(mtu)
    val chunkSize = ArtMath.chunkDataSize(mtu)
    private val device = DeviceSim(exe, dir, mtu, cfg.format, cfg.maxBytes)
    private val transcript = Transcript(File(dir, "transcript.txt"))
    private val writer = PacketWriter()
    private var packetIndex = 0

    val expect = ArrayList<Map<String, Any?>>()
    private val kotlinRx = PacketReader() // Kotlin's reassembler on the delivered stream (differential)
    private val kotlinFrames = ArrayList<Map<String, Any?>>()
    private val phoneRx = PacketReader() // what the phone decodes from the device's notifications
    val phoneReceived = ArrayList<DeviceMessage>()
    private val notes = ArrayList<String>()

    // The phone's state.
    private var playback: PlaybackIn? = null
    val scheduler = LinkScheduler {
        playback?.let {
            expectEv("playback", it.json())
            it.frame()
        }
    }
    private val trackFrames = IdentityHashMap<ByteArray, TrackIn>()
    private val clearFrames = IdentityHashMap<ByteArray, TrackIn>()
    private class ArtIn(val track: TrackIn, val file: String, val outcome: String)
    private val arts = IdentityHashMap<ArtTransfer, ArtIn>()
    private var nextArtId = 1L
    var noMemory = false
        set(value) {
            field = value
            device.call("NOMEM ${if (value) 1 else 0}")
        }

    // The device's state per the spec model (for autoExpect).
    private var deviceActive: ArtTransfer? = null

    fun hello() = scheduler.queueHello(PhoneFrames.hello())

    fun track(t: TrackIn) {
        val f = t.frame()
        trackFrames[f] = t
        scheduler.queueTrack(f)
    }

    fun playback(p: PlaybackIn) {
        playback = p
        scheduler.queuePlayback()
    }

    fun artClear(t: TrackIn) {
        val f = PhoneFrames.artClear(t.id)
        clearFrames[f] = t
        scheduler.queueArtClear(f)
    }

    fun sessionClear() {
        playback = null
        scheduler.queueSessionClear(PhoneFrames.sessionClear())
    }

    fun art(
        track: TrackIn,
        bytes: ByteArray,
        format: Int = cfg.format,
        width: Int = cfg.width,
        height: Int = cfg.height,
    ): ArtTransfer {
        val artId = nextArtId++
        val t = ArtTransfer(artId, track.id, format, width, height, bytes, Crc32.of(bytes), chunkSize)
        val file = "art/phone-$artId.bin"
        File(dir, file).writeBytes(bytes)
        arts[t] = ArtIn(track, file, specOutcome(format, width, height, bytes.size))
        scheduler.queueArtTransfer(t)
        return t
    }

    /** §5 ESP32 rules, in the firmware's order of checks (the spec does not order them). */
    private fun specOutcome(format: Int, width: Int, height: Int, size: Int): String = when {
        cfg.format == 0 || format != cfg.format || size == 0 || (format == 2 && width * height * 2 != size) -> "UNSUPPORTED_FORMAT"
        size > cfg.maxBytes -> "TOO_LARGE"
        noMemory -> "NO_MEMORY"
        else -> "OK"
    }

    /** Sends frames until the scheduler is idle, [maxFrames] went out, or [until] holds. */
    fun pump(maxFrames: Int = Int.MAX_VALUE, until: () -> Boolean = { false }) {
        var n = 0
        while (n < maxFrames && !until()) {
            val out = scheduler.next() ?: return
            emit(out)
            n++
        }
    }

    fun pumpChunks(transfer: ArtTransfer, chunks: Int) = pump { transfer.bytesQueued >= minOf(transfer.size, chunks * chunkSize) }

    fun note(s: String) {
        notes += s
        transcript.note(s)
    }

    private fun expectEv(ev: String, fields: Map<String, Any?> = emptyMap()) {
        if (autoExpect) expect += mapOf("ev" to ev) + fields
    }

    private fun abortActiveOnDevice() {
        deviceActive?.let { expectEv("art_status", mapOf("artId" to it.artId, "status" to "ABORTED")) }
        deviceActive = null
    }

    private fun emit(out: LinkScheduler.Outgoing) {
        when (out.kind) {
            LinkScheduler.Kind.HELLO -> expectEv("hello", mapOf("version" to 1, "flags" to 0))
            LinkScheduler.Kind.SESSION_CLEAR -> {
                abortActiveOnDevice()
                expectEv("session_cleared")
            }
            LinkScheduler.Kind.TRACK -> expectEv("track", mapOf("track" to trackFrames.getValue(out.frame).json()))
            LinkScheduler.Kind.PLAYBACK -> Unit // recorded by the playback provider
            LinkScheduler.Kind.ART_CLEAR -> {
                abortActiveOnDevice()
                expectEv("art_cleared", mapOf("track" to clearFrames.getValue(out.frame).json()))
            }
            LinkScheduler.Kind.ART_BEGIN -> {
                abortActiveOnDevice()
                val t = out.transfer!!
                val a = arts.getValue(t)
                if (a.outcome == "OK") deviceActive = t else expectEv("art_status", mapOf("artId" to t.artId, "status" to a.outcome))
            }
            LinkScheduler.Kind.ART_CHUNK -> Unit
            LinkScheduler.Kind.SET_DISPLAY, LinkScheduler.Kind.LYRICS, LinkScheduler.Kind.UPDATE_MODE,
            LinkScheduler.Kind.SHOW_CONTROL, LinkScheduler.Kind.SHOW_BEGIN, LinkScheduler.Kind.SHOW_CHUNK,
            LinkScheduler.Kind.SHOW_END, LinkScheduler.Kind.TEMPO, LinkScheduler.Kind.COLORS,
            LinkScheduler.Kind.POWER_OFF, LinkScheduler.Kind.LINE_ART, LinkScheduler.Kind.MOTION,
            -> Unit // not generated by these sessions
            LinkScheduler.Kind.ART_END -> {
                val t = out.transfer!!
                if (deviceActive === t) {
                    val a = arts.getValue(t)
                    expectEv(
                        "art_complete",
                        mapOf("artId" to t.artId, "track" to a.track.json(), "format" to t.format, "w" to t.width, "h" to t.height, "file" to a.file),
                    )
                    expectEv("art_status", mapOf("artId" to t.artId, "status" to "OK"))
                    deviceActive = null
                }
            }
        }
        for (p in writer.packetize(out.frame, maxPacket)) transmit(p)
    }

    private fun transmit(p: ByteArray) {
        val view = PacketView(packetIndex++, p)
        transcript.phone(p)
        deliver(fault?.apply(view) ?: listOf(p))
    }

    private fun deliver(packets: List<ByteArray>) {
        for (d in packets) {
            if (fault != null) transcript.delivered(d, "")
            kotlinRx.feed(d)?.let { if (it.isNotEmpty()) kotlinFrames += frameDigest(it) }
            for (n in device.packet(d)) {
                transcript.device(n)
                phoneRx.feed(n)?.let { f -> DeviceMessage.decode(f)?.let { phoneReceived += it } }
            }
        }
    }

    /** Writes intent.json for check.py. Call after the script; [expectOverride] replaces autoExpect. */
    fun finish(expectOverride: List<Map<String, Any?>>? = null) {
        fault?.let { deliver(it.flush()) }
        val intent = mapOf(
            "kind" to "raw",
            "session" to name,
            "mtu" to mtu,
            "device" to cfg.json(),
            "expect" to (expectOverride ?: expect),
            "phone_received" to phoneReceived.map(::messageJson),
            "kotlin_frames" to kotlinFrames,
            "kotlin_gaps" to kotlinRx.sequenceGaps,
            "faults" to (fault?.applied ?: emptyList<String>()),
            "faults_unapplied" to (fault?.unapplied ?: emptyList<String>()),
            "notes" to notes,
        )
        File(dir, "intent.json").writeText(Json.encode(intent))
    }

    override fun close() {
        transcript.close()
        device.close()
    }
}

// ---------------------------------------------------------------------------------------------
// Scenarios
// ---------------------------------------------------------------------------------------------

internal val ALL_MTUS = listOf(23, 185, 247, 512, 515, 517)

internal fun rawScenarios(root: File, exe: String) {
    for (mtu in ALL_MTUS) Report.group("p2d/full mtu=$mtu") { fullSession(root, exe, mtu) }
    for (mtu in listOf(23, 247, 517)) Report.group("p2d/rgb565 mtu=$mtu") { rgb565Session(root, exe, mtu) }
    for (mtu in listOf(23, 517)) Report.group("p2d/limits mtu=$mtu") { limitsSession(root, exe, mtu) }
    faultScenarios(root, exe)
}

/** HELLO, every kind of TRACK, PLAYBACK variants, artwork of many sizes, supersession, clears. */
private fun fullSession(root: File, exe: String, mtu: Int) {
    RawSession(root, "p2d-full-mtu$mtu", mtu, DeviceCfg.JPEG_240, exe).use { s ->
        s.hello()
        s.track(Tracks.ASCII)
        s.playback(Playbacks.PLAYING)
        val a = s.art(Tracks.ASCII, fakeJpeg(30_000, 1))
        s.pumpChunks(a, a.chunkCount / 2)
        // Control frames overtake art chunks (§5); a duration-only TRACK update keeps the trackId.
        s.note("mid-transfer: PLAYBACK paused + TRACK (duration change) overtake art #1")
        s.playback(Playbacks.PAUSED)
        s.track(Tracks.ASCII.copy(durationMs = 200_041))
        s.pump()

        s.track(Tracks.ACCENTED)
        s.playback(Playbacks.FAST)
        s.art(Tracks.ACCENTED, fakeJpeg(2048, 2))
        s.pump()

        s.track(Tracks.CJK)
        s.playback(Playbacks.BUFFERING)
        s.art(Tracks.CJK, fakeJpeg(2047, 3))
        s.pump()
        s.note("same-track artwork update (players deliver art late): artwork only")
        s.art(Tracks.CJK, fakeJpeg(2049, 4))
        s.pump()

        s.track(Tracks.EMOJI)
        s.playback(Playbacks.SLOW)
        val e = s.art(Tracks.EMOJI, fakeJpeg(40_000, 5))
        s.pumpChunks(e, e.chunkCount / 3)
        s.note("mid-transfer track change: art #${e.artId} is superseded by the next ART_BEGIN")
        s.track(Tracks.LONG)
        s.playback(Playbacks.STOPPED_HUGE)
        s.art(Tracks.LONG, fakeJpeg(s.chunkSize * 7, 6)) // exact multiple of the chunk size
        s.pump()
        s.artClear(Tracks.LONG)
        s.pump()

        s.track(Tracks.EXACT)
        s.playback(Playbacks.PLAYING)
        s.art(Tracks.EXACT, fakeJpeg(1, 7)) // smallest possible image
        s.pump()
        val h = s.art(Tracks.EXACT, fakeJpeg(5_000, 8))
        s.pumpChunks(h, 2)
        s.note("ART_CLEAR while art #${h.artId} is in flight")
        s.artClear(Tracks.EXACT)
        s.pump()

        s.track(Tracks.NUL)
        s.playback(Playbacks.PAUSED)
        s.artClear(Tracks.NUL)
        s.pump()

        s.track(Tracks.ASCII)
        s.playback(Playbacks.PLAYING)
        val i = s.art(Tracks.ASCII, fakeJpeg(32_768, 9))
        s.pumpChunks(i, i.chunkCount / 2)
        s.note("SESSION_CLEAR while art #${i.artId} is in flight")
        s.sessionClear()
        s.pump()

        s.finish()
    }
}

/** RGB565 device: valid w×h×2 image, wrong size, wrong format, then valid again. */
private fun rgb565Session(root: File, exe: String, mtu: Int) {
    val cfg = DeviceCfg(2, 64, 64, 64 * 64 * 2)
    RawSession(root, "p2d-rgb565-mtu$mtu", mtu, cfg, exe).use { s ->
        val rnd = java.util.Random(42)
        val pixels = IntArray(64 * 64) { rnd.nextInt() or (0xFF shl 24) }
        val rgb = ArtMath.packRgb565(pixels)
        s.hello()
        s.track(Tracks.CJK)
        s.playback(Playbacks.PLAYING)
        s.art(Tracks.CJK, rgb, format = 2, width = 64, height = 64)
        s.pump()
        s.note("RGB565 with size != w*h*2 -> UNSUPPORTED_FORMAT, chunks ignored")
        s.art(Tracks.CJK, rgb.copyOf(64 * 63 * 2), format = 2, width = 64, height = 64)
        s.pump()
        s.note("JPEG to an RGB565 device -> UNSUPPORTED_FORMAT")
        s.art(Tracks.CJK, fakeJpeg(3_000, 11), format = 1)
        s.pump()
        s.art(Tracks.CJK, ArtMath.packRgb565(IntArray(64 * 64) { 0xFF00FF00.toInt() }), format = 2, width = 64, height = 64)
        s.pump()
        s.finish()
    }
}

/** TOO_LARGE at maxArtBytes + 1, OK at exactly maxArtBytes, NO_MEMORY, then OK again. */
private fun limitsSession(root: File, exe: String, mtu: Int) {
    val cfg = DeviceCfg(1, 240, 240, 32_768)
    RawSession(root, "p2d-limits-mtu$mtu", mtu, cfg, exe).use { s ->
        s.hello()
        s.track(Tracks.ASCII)
        s.playback(Playbacks.PLAYING)
        s.art(Tracks.ASCII, fakeJpeg(32_769, 21))
        s.pump()
        s.art(Tracks.ASCII, fakeJpeg(32_768, 22))
        s.pump()
        s.noMemory = true
        s.art(Tracks.ASCII, fakeJpeg(1_000, 23))
        s.pump()
        s.noMemory = false
        s.art(Tracks.ASCII, fakeJpeg(1_000, 24))
        s.pump()
        s.finish()
    }
}

// ---------------------------------------------------------------------------------------------
// Fault injection (hand-written expectations: the ESP32 rules of §2/§5 applied by hand)
// ---------------------------------------------------------------------------------------------

private fun ev(ev: String, vararg fields: Pair<String, Any?>): Map<String, Any?> = mapOf("ev" to ev) + fields
private fun trackEv(t: TrackIn) = ev("track", "track" to t.json())
private fun playbackEv(p: PlaybackIn) = ev("playback", *p.json().toList().toTypedArray())
private fun statusEv(artId: Long, status: String) = ev("art_status", "artId" to artId, "status" to status)
private val GAP = ev("gap")
private val HELLO = ev("hello", "version" to 1, "flags" to 0)

private fun completeEv(artId: Long, t: TrackIn, cfg: DeviceCfg) =
    ev("art_complete", "artId" to artId, "track" to t.json(), "format" to cfg.format, "w" to cfg.width, "h" to cfg.height, "file" to "art/phone-$artId.bin")

/** HELLO, TRACK, PLAYBACK, TRACK, PLAYBACK — faults on control frames. */
private fun controlFault(root: File, exe: String, name: String, mtu: Int, fault: Fault, expect: List<Map<String, Any?>>) {
    Report.group("fault/$name mtu=$mtu") {
        RawSession(root, "fault-$name-mtu$mtu", mtu, DeviceCfg.JPEG_240, exe, FaultPlan(fault)).use { s ->
            s.hello()
            s.track(Tracks.ASCII)
            s.playback(Playbacks.PLAYING)
            s.pump()
            s.track(Tracks.ACCENTED)
            s.playback(Playbacks.PAUSED)
            s.pump()
            s.finish(expect)
        }
    }
}

/** HELLO, TRACK, PLAYBACK, art #1 (3000 B), TRACK, PLAYBACK, art #2 (2000 B) — faults on art #1. */
private fun artFault(root: File, exe: String, name: String, mtu: Int, fault: Fault, expectMiddle: List<Map<String, Any?>>, art1Ok: Boolean = false) {
    Report.group("fault/$name mtu=$mtu") {
        val cfg = DeviceCfg.JPEG_240
        RawSession(root, "fault-$name-mtu$mtu", mtu, cfg, exe, FaultPlan(fault)).use { s ->
            s.hello()
            s.track(Tracks.ASCII)
            s.playback(Playbacks.PLAYING)
            s.art(Tracks.ASCII, fakeJpeg(3_000, 31))
            s.pump()
            s.track(Tracks.ACCENTED)
            s.playback(Playbacks.PAUSED)
            s.art(Tracks.ACCENTED, fakeJpeg(2_000, 32))
            s.pump()
            val head = listOf(HELLO, trackEv(Tracks.ASCII), playbackEv(Playbacks.PLAYING))
            val art1 = if (art1Ok) listOf(completeEv(1, Tracks.ASCII, cfg), statusEv(1, "OK")) else emptyList()
            val tail = listOf(completeEv(2, Tracks.ACCENTED, cfg), statusEv(2, "OK"))
            s.finish(head + art1 + expectMiddle + tail)
        }
    }
}

private fun faultScenarios(root: File, exe: String) {
    fun chunk(artId: Long, index: Int, mtu: Int): (PacketView) -> Boolean =
        { v -> v.chunk == artId to (index.toLong() * ArtMath.chunkDataSize(mtu)) }
    val tr2 = listOf(trackEv(Tracks.ACCENTED), playbackEv(Playbacks.PAUSED))
    val head = listOf(HELLO)

    // --- control frames (MTU 23: the TRACK frame is 60 B = 4 packets, indices 1..4) ---
    controlFault(
        root, exe, "drop-track-middle", 23, Fault(FaultKind.DROP, "2nd packet of TRACK") { it.index == 2 },
        head + listOf(GAP, playbackEv(Playbacks.PLAYING)) + tr2,
    )
    controlFault(
        root, exe, "drop-track-end", 23, Fault(FaultKind.DROP, "END packet of TRACK") { it.index == 4 },
        head + listOf(GAP, playbackEv(Playbacks.PLAYING)) + tr2,
    )
    controlFault(
        root, exe, "dup-track-start", 23, Fault(FaultKind.DUPLICATE, "START packet of TRACK") { it.index == 1 },
        head + listOf(GAP, trackEv(Tracks.ASCII), playbackEv(Playbacks.PLAYING)) + tr2,
    )
    controlFault(
        root, exe, "swap-track", 23, Fault(FaultKind.SWAP_WITH_NEXT, "TRACK packets 2<->3") { it.index == 2 },
        head + listOf(GAP, GAP, GAP, playbackEv(Playbacks.PLAYING)) + tr2,
    )
    controlFault(
        root, exe, "dup-playback", 185, Fault(FaultKind.DUPLICATE, "PLAYBACK") { it.type == 0x11 },
        head + listOf(trackEv(Tracks.ASCII), playbackEv(Playbacks.PLAYING), GAP, playbackEv(Playbacks.PLAYING)) + tr2,
    )

    // --- artwork (art #1 is lost or corrupted, art #2 must still arrive intact) ---
    for (mtu in listOf(23, 185, 517)) {
        val aborted = listOf(GAP, statusEv(1, "ABORTED"))
        artFault(root, exe, "drop-chunk", mtu, Fault(FaultKind.DROP, "chunk 3 of art #1", chunk(1, 3, mtu)), aborted + tr2)
        artFault(root, exe, "dup-chunk", mtu, Fault(FaultKind.DUPLICATE, "chunk 3 of art #1", chunk(1, 3, mtu)), aborted + tr2)
        artFault(
            root, exe, "swap-chunks", mtu, Fault(FaultKind.SWAP_WITH_NEXT, "chunks 3<->4 of art #1", chunk(1, 3, mtu)),
            listOf(GAP, statusEv(1, "ABORTED"), GAP, GAP) + tr2,
        )
        artFault(
            root, exe, "drop-begin", mtu, Fault(FaultKind.DROP, "first packet of ART_BEGIN #1") { it.type == 0x20 },
            aborted + tr2,
        )
        artFault(
            root, exe, "drop-end", mtu, Fault(FaultKind.DROP, "ART_END #1") { it.type == 0x22 },
            listOf(GAP) + tr2 + statusEv(1, "ABORTED"),
        )
        artFault(
            root, exe, "corrupt-chunk", mtu, Fault(FaultKind.CORRUPT_PAYLOAD, "last byte of chunk 2 of art #1", chunk(1, 2, mtu)),
            listOf(statusEv(1, "CRC_MISMATCH")) + tr2,
        )
    }
    // SEQ wrap 63 -> 0: losing the packet with SEQ 63 is detected on the packet with SEQ 0.
    artFault(root, exe, "drop-seq63", 23, Fault(FaultKind.DROP, "the packet with SEQ 63 (an art #1 chunk)") { it.index == 63 }, listOf(GAP, statusEv(1, "ABORTED")) + tr2)
}
