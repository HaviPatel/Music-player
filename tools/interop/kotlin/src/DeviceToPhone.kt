package com.havi.musiclink.interop

import com.havi.musiclink.core.model.ArtFormat
import com.havi.musiclink.core.protocol.ArtStatusCode
import com.havi.musiclink.core.protocol.Crc32
import com.havi.musiclink.core.protocol.DeviceCommand
import com.havi.musiclink.core.protocol.DeviceInfoCodec
import com.havi.musiclink.core.protocol.DeviceMessage
import com.havi.musiclink.core.protocol.PacketReader
import com.havi.musiclink.core.protocol.PacketWriter
import com.havi.musiclink.core.protocol.PlayState
import com.havi.musiclink.core.protocol.PlaybackWire
import com.havi.musiclink.core.protocol.Protocol
import com.havi.musiclink.core.protocol.TrackIds
import com.havi.musiclink.core.protocol.Utf8
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Random

internal fun deviceToPhone(root: File, exe: String) {
    for (mtu in listOf(23, 24, 185, 247, 512, 515, 517)) Report.group("d2p/decode mtu=$mtu") { decodeAll(root, exe, mtu) }
    Report.group("d2p/info") { infoDecode(root, exe) }
    val diff = File(root, "diff").apply { mkdirs() }
    DeviceSim(exe, diff, 23, 1, 32_768).use { d ->
        Report.group("diff/packetizer (C++ Packetizer vs Kotlin PacketWriter)") { packetizer(d, diff) }
        Report.group("diff/reassembler (C++ Reassembler vs Kotlin PacketReader)") { reassembler(d, diff) }
        Report.group("diff/strings (utf8 truncation, trackId, CRC-32)") { strings(d, diff) }
        Report.group("diff/extrapolation (C++ vs Kotlin PlaybackWire vs §3.1)") { extrapolation(d) }
    }
}

private fun strictUtf8(b: ByteArray): Boolean = try {
    Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b))
    true
} catch (e: CharacterCodingException) {
    false
}

/** Every device -> phone frame, encoded + packetized by the firmware, decoded by the phone. */
private fun decodeAll(root: File, exe: String, mtu: Int) {
    val dir = File(root, "d2p-mtu$mtu").apply {
        deleteRecursively()
        mkdirs()
    }
    DeviceSim(exe, dir, mtu, 1, 32_768).use { d ->
        val reader = PacketReader()
        val max = Protocol.maxPacketSize(mtu)
        var packets = 0
        fun receive(lines: List<String>): List<DeviceMessage?> {
            val out = ArrayList<DeviceMessage?>()
            for (p in d.notifications(lines)) {
                packets++
                Report.check("notification fits min(MTU-3, 512)", p.size <= max) { "${p.size} > $max" }
                reader.feed(p)?.let { out += DeviceMessage.decode(it) }
            }
            return out
        }
        fun cppName(lines: List<String>) = lines.first { it.startsWith("C ") }.substring(2)

        val args = listOf(0, 1, -1, 90_000, Int.MAX_VALUE, Int.MIN_VALUE)
        for (code in 1..6) {
            for (arg in if (code == 6) args else listOf(0)) {
                val lines = d.call("CMD $code $arg")
                Report.eq("COMMAND($code, $arg)", listOf<DeviceMessage?>(DeviceMessage.Command(code, arg)), receive(lines))
                Report.eq("command $code name (C++ vs Kotlin)", cppName(lines), DeviceCommand.fromWire(code)?.name)
            }
        }
        val unknown = receive(d.call("CMD 9 5")).single() as? DeviceMessage.Command
        Report.check("unknown command decodes and is flagged", unknown?.code == 9 && unknown.arg == 5 && unknown.command == null) { "$unknown" }

        for (status in 0..5) {
            for (artId in listOf(0L, 1L, 7L, 0x8000_0000L, 0xFFFF_FFFFL)) {
                val lines = d.call("STATUS $artId $status")
                Report.eq("ART_STATUS($artId, $status)", listOf<DeviceMessage?>(DeviceMessage.ArtStatus(artId, status)), receive(lines))
                Report.eq("status $status name (C++ vs Kotlin)", cppName(lines), ArtStatusCode.fromWire(status)?.name)
            }
        }
        val future = receive(d.call("STATUS 3 9")).single() as? DeviceMessage.ArtStatus
        Report.check("unknown status decodes and is flagged", future?.artId == 3L && future.status == null && ArtStatusCode.label(9) == "UNKNOWN(9)") { "$future" }

        Report.eq("SYNC_REQUEST", listOf<DeviceMessage?>(DeviceMessage.SyncRequest), receive(d.call("SYNC")))
        repeat(150) { receive(d.call("CMD 4 0")) } // SEQ wraps 63 -> 0 several times
        Report.check("SEQ wrapped", packets > 128) { "$packets packets" }
        Report.eq("no sequence gaps on TX", 0L, reader.sequenceGaps)
        Report.eq("no dropped frames on TX", 0L, reader.droppedFrames)
    }
}

/** INFO (§4) as encodeInfo() writes it, read by DeviceInfoCodec. */
private fun infoDecode(root: File, exe: String) {
    val dir = File(root, "d2p-info").apply {
        deleteRecursively()
        mkdirs()
    }
    data class Info(val format: Int, val w: Int, val h: Int, val max: Long, val features: Int, val q: Int, val name: String, val glue: Boolean = false)
    val cases = listOf(
        Info(1, 240, 240, 32_768, 3, 0, "MusicLink ESP32 1.0.0"),
        Info(2, 320, 240, 153_600, 1, 0, "Küchen-Display ☕"),
        Info(0, 0, 0, 0, 2, 0, "Controls only"),
        Info(1, 128, 160, 16_384, 3, 75, "Ω".repeat(150)), // 300 B: encodeInfo cuts to 254 B
        Info(1, 240, 240, 65_535, 0, 100, ""),
        Info(1, 240, 240, 4_294_967_295L, 3, 101, "q>100 means 'phone decides'"),
        Info(3, 240, 240, 32_768, 3, 0, "future art format"),
        // As MusicLink::begin() stores MusicLinkConfig::firmwareName (utf8TruncatedLength into fwName[256]):
        // 51 B that the old snprintf(fwName[48]) cut inside "ô", and a 300 B name cut inside a 2-byte char.
        Info(1, 240, 240, 32_768, 3, 0, "Écran de la cuisine ESP32-S3 — lecteur à côté", glue = true),
        Info(1, 240, 240, 32_768, 3, 0, "x" + "é".repeat(150), glue = true),
    )
    DeviceSim(exe, dir, 23, 1, 32_768).use { d ->
        for (c in cases) {
            val value = unhex(d.call("INFO ${c.format} ${c.w} ${c.h} ${c.max} ${c.features} ${c.q} ${wireHex(c.name.toByteArray())}${if (c.glue) " glue" else ""}").single().substring(2))
            val info = DeviceInfoCodec.decode(value)
            val tag = if (c.glue) "INFO via MusicLink::begin() \"${c.name.take(48)}\"" else "INFO \"${c.name.take(24)}\""
            if (!Report.check("$tag decodes", info != null)) continue
            info!!
            Report.eq("$tag version", 1, info.protocolVersion)
            Report.eq("$tag format", ArtFormat.fromWire(c.format), info.artFormat)
            Report.eq("$tag size", c.w to c.h, info.artWidth to info.artHeight)
            Report.eq("$tag maxArtBytes", minOf(c.max, Int.MAX_VALUE.toLong()).toInt(), info.maxArtBytes)
            Report.eq("$tag features", (c.features and 1 != 0) to (c.features and 2 != 0), info.hasDisplay to info.hasControls)
            Report.eq("$tag jpegQuality", if (c.q in 1..100) c.q else 0, info.jpegQuality)
            val nameBytes = info.firmwareName.toByteArray()
            Report.check("$tag firmwareName is valid UTF-8 (no U+FFFD: §3 'truncate on a code-point boundary')", '�' !in info.firmwareName && strictUtf8(nameBytes)) {
                "decoded ${hex(nameBytes.takeLast(6).toByteArray())} (tail) = \"${info.firmwareName}\""
            }
            val expected = String(Utf8.truncate(c.name, 255))
            Report.eq("$tag firmwareName", expected, info.firmwareName)
        }
    }
}

/** C++ Packetizer and Kotlin PacketWriter must produce identical packets for any frame / MTU / SEQ. */
private fun packetizer(d: DeviceSim, dir: File) {
    val sizes = listOf(0, 1, 2, 18, 19, 20, 21, 38, 39, 40, 100, 499, 500, 501, 510, 511, 512, 513, 1022, 1023, 1024, 2047, 2048, 2100)
    val mtus = listOf(23, 24, 25, 100, 185, 247, 251, 512, 513, 514, 515, 516, 517, 1000)
    val out = File(dir, "packetize.jsonl").bufferedWriter()
    var cases = 0
    for (mtu in mtus) for (seq in listOf(0, 5, 62, 63)) for (size in sizes) {
        val frame = randomBytes(size, (mtu * 7919L + seq) * 104729L + size)
        val cpp = d.notifications(d.call("PKT $mtu $seq ${wireHex(frame)}")).map(::hex)
        val kotlin = PacketWriter(seq).packetize(frame, Protocol.maxPacketSize(mtu)).map(::hex)
        cases++
        Report.check("PKT mtu=$mtu seq=$seq size=$size", cpp == kotlin) { "C++ ${cpp.map { it.length / 2 }} vs Kotlin ${kotlin.map { it.length / 2 }}" }
        Report.check("PKT mtu=$mtu size=$size within min(MTU-3,512)", kotlin.all { it.length / 2 <= minOf(mtu - 3, 512) })
        out.write(Json.encode(mapOf("mtu" to mtu, "seq" to seq, "frame" to hex(frame), "packets" to kotlin)))
        out.write("\n")
    }
    out.close()
}

/** Random packet streams with faults: both reassemblers must agree packet by packet (frames + gaps). */
private fun reassembler(d: DeviceSim, dir: File) {
    val r = Random(2026)
    val out = File(dir, "reassembly.jsonl").bufferedWriter()
    repeat(400) { n ->
        val stream = randomStream(r)
        d.call("REASM_RESET")
        val kotlin = PacketReader()
        val kFrames = ArrayList<String?>()
        val kGaps = ArrayList<Int>()
        val cFrames = ArrayList<String?>()
        val cGaps = ArrayList<Int>()
        for (p in stream) {
            val gapsBefore = kotlin.sequenceGaps
            val f = kotlin.feed(p)
            kFrames += f?.takeIf { it.isNotEmpty() }?.let(::hex) // an empty frame is never valid in v1
            kGaps += (kotlin.sequenceGaps - gapsBefore).toInt()
            val (result, gap, frame) = d.call("REASM ${wireHex(p)}").single().removePrefix("R ").split(" ")
            cFrames += if (result == "frame") frame else null
            cGaps += gap.toInt()
        }
        Report.check("stream #$n frames", kFrames == cFrames) { "Kotlin $kFrames vs C++ $cFrames" }
        Report.check("stream #$n gaps", kGaps == cGaps) { "Kotlin $kGaps vs C++ $cGaps" }
        out.write(Json.encode(mapOf("packets" to stream.map(::hex), "frames" to kFrames, "gaps" to kGaps)))
        out.write("\n")
    }
    out.close()
}

private fun randomStream(r: Random): MutableList<ByteArray> {
    val writer = PacketWriter(if (r.nextInt(4) == 0) r.nextInt(64) else 0)
    val mtu = listOf(23, 24, 30, 185, 517)[r.nextInt(5)]
    val packets = ArrayList<ByteArray>()
    repeat(1 + r.nextInt(10)) {
        val size = when (r.nextInt(12)) {
            0 -> 0
            1 -> 2048
            2 -> 2049
            3 -> 2047 + r.nextInt(600)
            4 -> r.nextInt(5_000)
            else -> 1 + r.nextInt(300)
        }
        packets += writer.packetize(randomBytes(size, r.nextLong()), Protocol.maxPacketSize(mtu))
    }
    repeat(r.nextInt(5)) {
        if (packets.isEmpty()) return@repeat
        val i = r.nextInt(packets.size)
        fun header(f: (Int) -> Int) {
            packets[i] = packets[i].copyOf().also { if (it.isNotEmpty()) it[0] = f(it[0].toInt() and 0xFF).toByte() }
        }
        when (r.nextInt(8)) {
            0 -> packets.removeAt(i)
            1 -> packets.add(i, packets[i])
            2 -> if (i + 1 < packets.size) packets[i] = packets.set(i + 1, packets[i])
            3 -> header { it xor 0x80 } // START flipped
            4 -> header { it xor 0x40 } // END flipped
            5 -> header { (it and 0xC0) or r.nextInt(64) } // random SEQ
            6 -> packets.add(i, ByteArray(0)) // empty write
            7 -> packets[i] = packets[i].copyOf(1) // header only
        }
    }
    return packets
}

private val CODE_POINTS = intArrayOf(
    'a'.code, 'Z'.code, ' '.code, '~'.code, 0x7F, 0x80, 0xE9, 0x7FF, 0x800, 0x65E5, 0x20AC, 0xFFFD, 0xFFFF,
    0x10000, 0x1F600, 0x1F3B5, 0x10FFFF,
)

private fun randomText(r: Random): String {
    val sb = StringBuilder()
    repeat(r.nextInt(140)) { sb.appendCodePoint(CODE_POINTS[r.nextInt(CODE_POINTS.size)]) }
    return sb.toString()
}

/** UTF-8 truncation, trackId and CRC-32: Kotlin vs C++ here, both vs the Python reference in check.py. */
private fun strings(d: DeviceSim, dir: File) {
    val r = Random(77)
    val utf8 = File(dir, "utf8.jsonl").bufferedWriter()
    repeat(600) { n ->
        val s = randomText(r)
        val max = listOf(0, 1, 2, 3, 4, 29, 254, 255, r.nextInt(256))[r.nextInt(9)] // str limit 255, device name 29
        val k = Utf8.truncate(s, max)
        val c = d.call("UTF8 $max ${wireHex(s.toByteArray())}").single().removePrefix("U ").toInt()
        Report.eq("utf8 #$n (max $max)", k.size, c)
        Report.check("utf8 #$n Kotlin cut is valid UTF-8", strictUtf8(k))
        utf8.write(Json.encode(mapOf("s" to s, "max" to max, "kotlin" to k.size, "cpp" to c)))
        utf8.write("\n")
    }
    utf8.close()
    val ids = File(dir, "trackid.jsonl").bufferedWriter()
    repeat(300) { n ->
        val (t, a, al) = Triple(randomText(r), randomText(r), randomText(r))
        val k = "%08x".format(TrackIds.of(t, a, al))
        val c = d.call("TRACKID ${wireHex(t.toByteArray())} ${wireHex(a.toByteArray())} ${wireHex(al.toByteArray())}").single().removePrefix("K ")
        Report.eq("trackId #$n", k, c)
        val bytes = randomBytes(r.nextInt(3000), r.nextLong())
        val crcK = "%08x".format(Crc32.of(bytes))
        Report.eq("crc32 #$n", crcK, d.call("CRC ${wireHex(bytes)}").single().removePrefix("K "))
        ids.write(Json.encode(mapOf("title" to t, "artist" to a, "album" to al, "kotlin" to k, "cpp" to c, "bytes" to hex(bytes), "crc" to crcK)))
        ids.write("\n")
    }
    ids.close()
}

/** §3.1: positionMs + (now − receivedAt) × rate / 1000 while PLAYING, clamped to [0, durationMs] when durationMs > 0. */
private fun extrapolation(d: DeviceSim) {
    val r = Random(31)
    repeat(500) { n ->
        val state = r.nextInt(4)
        val pos = r.nextInt(Int.MAX_VALUE).toLong()
        val rate = listOf(0, 500, 1000, 1250, 2000, 65_535)[r.nextInt(6)]
        val elapsed = r.nextInt(10_000_000).toLong()
        val receivedAt = r.nextInt(Int.MAX_VALUE).toLong() * 2 // exercises millis() wrap in C++
        val now = (receivedAt + elapsed) and 0xFFFF_FFFFL
        val duration = if (r.nextBoolean()) 0L else r.nextInt(Int.MAX_VALUE).toLong()
        val cpp = d.call("EXTRAP $state $pos $rate $receivedAt $now $duration").single().removePrefix("X ").toLong()
        val kotlin = PlaybackWire(state, pos, rate, 0).positionAfter(elapsed, duration) // the phone's model of the ESP32
        val spec = (if (state == PlayState.PLAYING) pos + elapsed * rate / 1000 else pos).let { if (duration > 0) minOf(it, duration) else it }.coerceAtMost(0xFFFF_FFFFL)
        Report.eq("extrapolation #$n C++ vs §3.1", spec, cpp)
        Report.eq("extrapolation #$n Kotlin PlaybackWire.positionAfter vs C++ (duration ${if (duration > 0) "known" else "unknown"})", cpp, kotlin)
    }
}
