package com.havi.musiclink.core.protocol

import com.havi.musiclink.core.model.DeviceShows
import com.havi.musiclink.core.model.ShowEntry

// Pure Kotlin (no android.* imports): v1.3 shows (docs/PROTOCOL.md §11), unit-tested on the JVM.

/** A show id (§11.2): 1–31 characters `a–z 0–9 -`, the Library item's id. */
object ShowIds {
    private val PATTERN = Regex("[a-z0-9-]{1,${Protocol.MAX_SHOW_ID_BYTES}}")

    fun isValid(id: String): Boolean = PATTERN.matches(id)
}

/** SHOW_STATUS.status values (§11.2). */
enum class ShowStatusCode(val wire: Int) {
    READY(0),
    PROGRESS(1),
    DONE(2),
    NO_SPACE(3),
    BAD_DATA(4),
    ABORTED(5),
    FLASH_ERROR(6),
    BAD_REQUEST(7);

    companion object {
        fun fromWire(value: Int): ShowStatusCode? = entries.firstOrNull { it.wire == value }

        fun label(value: Int): String = fromWire(value)?.name ?: "UNKNOWN($value)"
    }
}

/** Encoders for the phone → ESP32 show frames (§11.2). */
object ShowFrames {
    /** SHOW_CHUNK header: type + offset. */
    const val CHUNK_HEADER_BYTES = 5

    /** File bytes per SHOW_CHUNK so the frame fills exactly one packet: `min(MTU − 4, 511) − 5`. */
    fun chunkDataSize(mtu: Int): Int = (Protocol.maxPacketSize(mtu) - 1 - CHUNK_HEADER_BYTES).coerceAtLeast(1)

    fun begin(showId: String, build: String, size: Int, crc32: Long): ByteArray {
        require(ShowIds.isValid(showId)) { "show id must be 1-31 characters of a-z 0-9 -" }
        return FrameBuilder(FrameType.SHOW_BEGIN)
            .str(showId)
            .str(build, Protocol.MAX_SHOW_BUILD_BYTES)
            .u32(size.toLong())
            .u32(crc32)
            .build()
    }

    fun chunk(offset: Int, data: ByteArray, from: Int = 0, length: Int = data.size - from): ByteArray =
        FrameBuilder(FrameType.SHOW_CHUNK, capacity = CHUNK_HEADER_BYTES + length)
            .u32(offset.toLong())
            .bytes(data, from, length)
            .build()

    fun end(): ByteArray = FrameBuilder(FrameType.SHOW_END).build()

    fun delete(showId: String): ByteArray = FrameBuilder(FrameType.SHOW_DELETE).str(showId, Protocol.MAX_SHOW_ID_BYTES).build()

    /** [showId] "" turns the screensaver off; [delaySec] 0 keeps the device's delay. */
    fun setScreensaver(showId: String, delaySec: Int): ByteArray =
        FrameBuilder(FrameType.SET_SCREENSAVER)
            .str(showId, Protocol.MAX_SHOW_ID_BYTES)
            .u16(delaySec.coerceIn(0, 0xFFFF))
            .build()

    /** v1.9 §17: [showId] "" = no picture (picture mode then says so on the screen). */
    fun setPicture(showId: String): ByteArray =
        FrameBuilder(FrameType.SET_PICTURE).str(showId, Protocol.MAX_SHOW_ID_BYTES).build()

    /** SHOWS payload (after the type byte); null when it is cut short. */
    internal fun decodeShows(reader: ByteReader): DeviceShows? {
        if (reader.remaining < 8) return null
        val free = reader.u32()
        val total = reader.u32()
        val screensaver = reader.strOrNull() ?: return null
        if (reader.remaining < 3) return null
        val delay = reader.u16()
        val count = reader.u8()
        val items = ArrayList<ShowEntry>(count)
        repeat(count) {
            val id = reader.strOrNull() ?: return null
            val build = reader.strOrNull() ?: return null
            if (reader.remaining < 4) return null
            items += ShowEntry(id, build, reader.u32())
        }
        // v1.9: the picture, after the list (older devices end here)
        val picture = if (reader.remaining > 0) reader.strOrNull() ?: "" else ""
        return DeviceShows(free, total, screensaver, delay, items, picture)
    }

    internal fun encodeShows(shows: DeviceShows): ByteArray {
        val b = FrameBuilder(FrameType.SHOWS, capacity = 64)
            .u32(shows.freeBytes)
            .u32(shows.totalBytes)
            .str(shows.screensaver, Protocol.MAX_SHOW_ID_BYTES)
            .u16(shows.delaySec)
            .u8(shows.items.size)
        for (item in shows.items) {
            b.str(item.id, Protocol.MAX_SHOW_ID_BYTES).str(item.build, Protocol.MAX_SHOW_BUILD_BYTES).u32(item.size)
        }
        if (shows.picture.isNotEmpty()) b.str(shows.picture, Protocol.MAX_SHOW_ID_BYTES)
        return b.build()
    }
}

/** What a .show file (§11.3) says about itself. */
data class ShowFileInfo(val width: Int, val height: Int, val frameCount: Int, val frameMs: Int, val loops: Boolean)

/** The device's checks on a .show file (§11.3), so a broken download never goes out. */
object ShowFile {
    const val HEADER_BYTES = 32
    const val MAX_FRAMES = 1024
    const val MAX_SIDE = 320
    private val MAGIC = byteArrayOf('M'.code.toByte(), 'L'.code.toByte(), 'S'.code.toByte(), 'H'.code.toByte())

    /** Null for anything the device would refuse. */
    fun parse(file: ByteArray): ShowFileInfo? {
        if (file.size < HEADER_BYTES || !file.copyOfRange(0, 4).contentEquals(MAGIC)) return null
        val r = ByteReader(file, position = 4)
        val version = r.u8()
        val format = r.u8()
        val width = r.u16()
        val height = r.u16()
        val count = r.u16()
        val frameMs = r.u16()
        val flags = r.u16()
        if (version != 1 || format != 1) return null
        if (width !in 1..MAX_SIDE || height !in 1..MAX_SIDE || count !in 1..MAX_FRAMES || frameMs !in 20..10_000) return null
        val tableEnd = HEADER_BYTES + 8L * count
        if (tableEnd > file.size) return null
        val table = ByteReader(file, position = HEADER_BYTES)
        repeat(count) {
            val offset = table.u32()
            val size = table.u32()
            if (offset < tableEnd || size < 4 || offset + size > file.size) return null
            val at = offset.toInt()
            if (file[at] != 0xFF.toByte() || file[at + 1] != 0xD8.toByte()) return null
        }
        return ShowFileInfo(width, height, count, frameMs, loops = flags and 1 != 0)
    }
}

/**
 * One show transfer (§11.2): SHOW_BEGIN, then — once the device said READY — SHOW_CHUNKs with
 * sequential offsets, never more than [window] bytes past what it acknowledged, then SHOW_END.
 * [nextFrame] returns null while it has to wait for the device. Not thread-safe (the link thread).
 */
class ShowTransfer(
    val showId: String,
    val build: String,
    val data: ByteArray,
    val crc32: Long,
    val chunkSize: Int,
    val window: Int = Protocol.SHOW_WINDOW,
) {
    init {
        require(chunkSize in 1..window) { "chunkSize must be 1..window" }
        require(data.isNotEmpty()) { "a show has at least one byte" }
    }

    private enum class State { BEGIN, AWAIT_READY, SENDING, END_SENT }

    private var state = State.BEGIN

    /** File bytes handed out in SHOW_CHUNK frames. */
    var bytesSent: Int = 0
        private set

    /** File bytes the device has stored (its last PROGRESS). */
    var bytesAcked: Int = 0
        private set

    val size: Int get() = data.size
    val isStarted: Boolean get() = state != State.BEGIN

    /** SHOW_END is out: nothing more to send (the DONE is still to come). */
    val isComplete: Boolean get() = state == State.END_SENT
    val progress: Float get() = bytesAcked.toFloat() / data.size

    /** True if [nextFrame] has something to send right now. */
    val hasFrame: Boolean
        get() = when (state) {
            State.BEGIN -> true
            State.AWAIT_READY, State.END_SENT -> false
            State.SENDING -> bytesSent == data.size || bytesSent + minOf(chunkSize, data.size - bytesSent) <= bytesAcked + window
        }

    /** READY: chunks may go. */
    fun onReady() {
        if (state == State.AWAIT_READY) state = State.SENDING
    }

    /** PROGRESS(received): the window moves on. */
    fun onProgress(received: Long) {
        val r = received.coerceIn(0L, bytesSent.toLong()).toInt()
        if (r > bytesAcked) bytesAcked = r
    }

    internal fun nextFrame(): LinkScheduler.Outgoing? {
        if (!hasFrame) return null
        if (state == State.BEGIN) {
            state = State.AWAIT_READY
            return LinkScheduler.Outgoing(LinkScheduler.Kind.SHOW_BEGIN, ShowFrames.begin(showId, build, data.size, crc32), show = this)
        }
        if (bytesSent < data.size) {
            val offset = bytesSent
            val length = minOf(chunkSize, data.size - offset)
            bytesSent += length
            return LinkScheduler.Outgoing(LinkScheduler.Kind.SHOW_CHUNK, ShowFrames.chunk(offset, data, offset, length), show = this)
        }
        state = State.END_SENT
        return LinkScheduler.Outgoing(LinkScheduler.Kind.SHOW_END, ShowFrames.end(), show = this)
    }
}
