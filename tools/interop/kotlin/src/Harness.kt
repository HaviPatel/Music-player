package com.havi.musiclink.interop

import com.havi.musiclink.core.protocol.Crc32
import com.havi.musiclink.core.protocol.DeviceMessage
import com.havi.musiclink.core.protocol.FrameType
import com.havi.musiclink.core.protocol.PacketReader
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File

// ---------------------------------------------------------------------------------------------
// Bytes / JSON
// ---------------------------------------------------------------------------------------------

private const val HEX = "0123456789abcdef"

internal fun hex(b: ByteArray): String {
    val sb = StringBuilder(b.size * 2)
    for (x in b) {
        val v = x.toInt() and 0xFF
        sb.append(HEX[v ushr 4]).append(HEX[v and 15])
    }
    return sb.toString()
}

internal fun unhex(s: String): ByteArray =
    if (s == "-") ByteArray(0) else ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

/** Hex for the device_sim line protocol ("-" = empty). */
internal fun wireHex(b: ByteArray): String = if (b.isEmpty()) "-" else hex(b)

internal fun u32At(b: ByteArray, at: Int): Long =
    (0..3).fold(0L) { acc, i -> acc or ((b[at + i].toLong() and 0xFF) shl (8 * i)) }

internal fun crcHex(b: ByteArray): String = "%08x".format(Crc32.of(b))

internal object Json {
    fun encode(v: Any?): String = StringBuilder().also { write(it, v) }.toString()

    private fun write(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is String -> quote(sb, v)
            is Boolean, is Int, is Long -> sb.append(v.toString())
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, value) in v) {
                    if (!first) sb.append(',')
                    first = false
                    quote(sb, k.toString())
                    sb.append(':')
                    write(sb, value)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in v) {
                    if (!first) sb.append(',')
                    first = false
                    write(sb, item)
                }
                sb.append(']')
            }
            else -> error("can't encode ${v::class}")
        }
    }

    private fun quote(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c < ' ' -> sb.append("\\u%04x".format(c.code))
                else -> sb.append(c)
            }
        }
        sb.append('"')
    }
}

internal fun frameName(type: Int): String = when (type) {
    FrameType.HELLO -> "HELLO"
    FrameType.TRACK -> "TRACK"
    FrameType.PLAYBACK -> "PLAYBACK"
    FrameType.ART_BEGIN -> "ART_BEGIN"
    FrameType.ART_CHUNK -> "ART_CHUNK"
    FrameType.ART_END -> "ART_END"
    FrameType.ART_CLEAR -> "ART_CLEAR"
    FrameType.SESSION_CLEAR -> "SESSION_CLEAR"
    FrameType.COMMAND -> "COMMAND"
    FrameType.ART_STATUS -> "ART_STATUS"
    FrameType.SYNC_REQUEST -> "SYNC_REQUEST"
    FrameType.SET_DISPLAY -> "SET_DISPLAY"
    FrameType.LYRICS_BEGIN -> "LYRICS_BEGIN"
    FrameType.LYRICS_LINES -> "LYRICS_LINES"
    FrameType.LYRICS_NONE -> "LYRICS_NONE"
    FrameType.DISPLAY_STATE -> "DISPLAY_STATE"
    else -> "0x%02x".format(type)
}

/** Digest of one reassembled frame, the unit of the reassembler differential checks. */
internal fun frameDigest(f: ByteArray): Map<String, Any?> =
    mapOf("type" to (if (f.isEmpty()) -1 else f[0].toInt() and 0xFF), "len" to f.size, "crc" to crcHex(f))

internal fun messageJson(m: DeviceMessage): Map<String, Any?> = when (m) {
    is DeviceMessage.Command -> mapOf("type" to "COMMAND", "code" to m.code, "arg" to m.arg)
    is DeviceMessage.ArtStatus -> mapOf("type" to "ART_STATUS", "artId" to m.artId, "code" to m.code)
    DeviceMessage.SyncRequest -> mapOf("type" to "SYNC_REQUEST")
    is DeviceMessage.DisplayState -> mapOf("type" to "DISPLAY_STATE")
    is DeviceMessage.UpdateStatus -> mapOf("type" to "UPDATE_STATUS", "code" to m.code, "ssid" to m.ssid)
    is DeviceMessage.ShowStatus -> mapOf("type" to "SHOW_STATUS", "code" to m.code, "received" to m.received, "id" to m.showId)
    is DeviceMessage.Shows -> mapOf("type" to "SHOWS", "count" to m.shows.items.size, "screensaver" to m.shows.screensaver)
    is DeviceMessage.Memory -> mapOf(
        "type" to "MEMORY", "free" to m.memory.freeBytes, "largest" to m.memory.largestBlock,
        "lowest" to m.memory.lowestFree, "flags" to m.memory.flags,
    )
}

// ---------------------------------------------------------------------------------------------
// Results
// ---------------------------------------------------------------------------------------------

internal object Report {
    private var checks = 0
    val failures = ArrayList<String>()
    private var group = ""
    private var groupChecks = 0
    private var groupFailures = 0

    fun group(name: String, block: () -> Unit) {
        group = name
        groupChecks = 0
        groupFailures = 0
        try {
            block()
        } catch (e: Throwable) {
            fail("$name crashed: $e")
            e.printStackTrace()
        }
        println(if (groupFailures == 0) "  PASS  $name ($groupChecks checks)" else "  FAIL  $name ($groupFailures of $groupChecks checks failed)")
    }

    fun check(what: String, ok: Boolean, detail: () -> String = { "" }): Boolean {
        checks++
        groupChecks++
        if (!ok) fail("$what${detail().let { if (it.isEmpty()) "" else ": $it" }}")
        return ok
    }

    fun <T> eq(what: String, expected: T, actual: T): Boolean =
        check(what, expected == actual) { "expected <$expected> but was <$actual>" }

    private fun fail(message: String) {
        groupFailures++
        val line = "[$group] $message"
        failures += line
        println("        FAIL $line")
    }

    fun summary(): Int {
        println("kotlin side: $checks checks, ${failures.size} failed")
        return failures.size
    }
}

// ---------------------------------------------------------------------------------------------
// The ESP32 stand-in: tools/interop/device_sim (real MusicLinkProtocol.cpp) as a subprocess
// ---------------------------------------------------------------------------------------------

internal class DeviceSim(exe: String, val dir: File, mtu: Int, format: Int, maxBytes: Long) : AutoCloseable {
    val eventsFile = File(dir, "events.jsonl")
    private val process: Process
    private val toDevice: BufferedWriter
    private val fromDevice: BufferedReader
    private var closed = false

    init {
        File(dir, "art").mkdirs()
        process = ProcessBuilder(
            exe, "--events", eventsFile.path, "--art-dir", File(dir, "art").path,
            "--mtu", "$mtu", "--format", "$format", "--max", "$maxBytes",
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        toDevice = process.outputStream.bufferedWriter()
        fromDevice = process.inputStream.bufferedReader()
    }

    /** One command, answered in lock step (lines up to the "." terminator). */
    fun call(line: String): List<String> {
        toDevice.write(line)
        toDevice.write("\n")
        toDevice.flush()
        val lines = ArrayList<String>()
        while (true) {
            val l = fromDevice.readLine() ?: error("device_sim exited (${process.waitFor()}) after '${line.take(60)}'")
            if (l == ".") return lines
            if (l.startsWith("E ")) error("device_sim: $l")
            lines += l
        }
    }

    fun notifications(lines: List<String>): List<ByteArray> =
        lines.filter { it.startsWith("N ") }.map { unhex(it.substring(2)) }

    /** A GATT write to RX; returns the TX notifications the device sent in response. */
    fun packet(p: ByteArray): List<ByteArray> = notifications(call("P ${wireHex(p)}"))

    /** Advances millis() and runs loop(); may produce a (rate-limited) SYNC_REQUEST. */
    fun time(ms: Long): List<ByteArray> = notifications(call("T $ms"))

    fun mark(name: String) {
        call("MARK $name")
    }

    override fun close() {
        if (closed) return
        closed = true
        call("QUIT")
        // a crash while shutting down (a sanitizer report) must fail the run, even after "."
        val status = process.waitFor()
        check(status == 0) { "device_sim exited with status $status" }
    }
}

// ---------------------------------------------------------------------------------------------
// Transcript: every packet on the air, both directions
//   W <hex>  written by the phone (before fault injection)
//   D <hex>  delivered to the device (only in sessions with fault injection)
//   N <hex>  notified by the device
// ---------------------------------------------------------------------------------------------

internal class Transcript(file: File) : AutoCloseable {
    private val out = file.bufferedWriter()
    private val deviceReader = PacketReader()

    fun note(s: String) = out.write("# $s\n")

    fun phone(p: ByteArray) = out.write("W ${hex(p)}  # ${describe(p)}\n")

    fun delivered(p: ByteArray, why: String) = out.write("D ${hex(p)}  # ${describe(p)}$why\n")

    fun device(p: ByteArray) {
        val decoded = deviceReader.feed(p)?.let { f -> DeviceMessage.decode(f)?.let { messageJson(it).toString() } ?: "undecodable ${hex(f)}" }
        out.write("N ${hex(p)}  # ${describe(p)}${decoded?.let { " -> $it" } ?: ""}\n")
    }

    private fun describe(p: ByteArray): String {
        if (p.isEmpty()) return "empty"
        val h = p[0].toInt() and 0xFF
        val sb = StringBuilder("seq=${h and 0x3F}")
        if (h and 0x80 != 0) sb.append(" S")
        if (h and 0x40 != 0) sb.append(" E")
        if (h and 0x80 != 0 && p.size > 1) {
            val type = p[1].toInt() and 0xFF
            sb.append(' ').append(frameName(type))
            if (type == FrameType.ART_CHUNK && p.size >= 10) sb.append(" art=${u32At(p, 2)} off=${u32At(p, 6)} n=${p.size - 10}")
        }
        return sb.toString()
    }

    override fun close() = out.close()
}

// ---------------------------------------------------------------------------------------------
// Fault injection on the phone -> device packet stream
// ---------------------------------------------------------------------------------------------

/** What the phone wrote, as seen by a fault selector. */
internal class PacketView(val index: Int, val packet: ByteArray) {
    val seq: Int get() = packet[0].toInt() and 0x3F
    val isStart: Boolean get() = packet[0].toInt() and 0x80 != 0
    val type: Int get() = if (isStart && packet.size > 1) packet[1].toInt() and 0xFF else -1

    /** For a single-packet ART_CHUNK: (artId, offset). */
    val chunk: Pair<Long, Long>? get() = if (type == FrameType.ART_CHUNK && packet.size >= 10) u32At(packet, 2) to u32At(packet, 6) else null
}

internal enum class FaultKind { DROP, DUPLICATE, SWAP_WITH_NEXT, CORRUPT_PAYLOAD }

internal class Fault(val kind: FaultKind, val label: String, val select: (PacketView) -> Boolean)

/** Applies each fault once, to the first packet its selector matches. */
internal class FaultPlan(vararg faults: Fault) {
    private val pending = faults.toMutableList()
    private var held: ByteArray? = null
    val applied = ArrayList<String>()

    fun apply(view: PacketView): List<ByteArray> {
        held?.let { h ->
            held = null
            return listOf(view.packet, h)
        }
        val fault = pending.firstOrNull { it.select(view) } ?: return listOf(view.packet)
        pending.remove(fault)
        applied += "${fault.kind} ${fault.label} (packet #${view.index}, seq ${view.seq})"
        return when (fault.kind) {
            FaultKind.DROP -> emptyList()
            FaultKind.DUPLICATE -> listOf(view.packet, view.packet)
            FaultKind.SWAP_WITH_NEXT -> {
                held = view.packet
                emptyList()
            }
            FaultKind.CORRUPT_PAYLOAD -> {
                val copy = view.packet.copyOf()
                copy[copy.size - 1] = (copy[copy.size - 1].toInt() xor 0x5A).toByte()
                listOf(copy)
            }
        }
    }

    /** A swapped packet still held back at the end of the stream. */
    fun flush(): List<ByteArray> = listOfNotNull(held).also { held = null }

    val unapplied: List<String> get() = pending.map { "${it.kind} ${it.label}" }
}

// ---------------------------------------------------------------------------------------------
// Deterministic test data
// ---------------------------------------------------------------------------------------------

internal fun randomBytes(size: Int, seed: Long): ByteArray {
    val r = java.util.Random(seed)
    return ByteArray(size).also { r.nextBytes(it) }
}

/** Looks like a baseline JPEG to a human reading a hexdump (SOI ... EOI); the device doesn't care. */
internal fun fakeJpeg(size: Int, seed: Long): ByteArray {
    val b = randomBytes(size, seed)
    if (size >= 4) {
        b[0] = 0xFF.toByte(); b[1] = 0xD8.toByte()
        b[size - 2] = 0xFF.toByte(); b[size - 1] = 0xD9.toByte()
    }
    return b
}
