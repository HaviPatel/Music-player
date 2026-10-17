package com.havi.musiclink.core.protocol

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/** IEEE 802.3 / zlib CRC-32 (§7), returned as an unsigned 32-bit value. */
object Crc32 {
    fun of(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Long =
        CRC32().apply { update(bytes, offset, length) }.value
}

/**
 * `trackId` = CRC-32 of `title + "\0" + artist + "\0" + album` (untruncated, UTF-8), computed from
 * the strings as sent, i.e. without U+0000 (see [Utf8.withoutNul]).
 */
object TrackIds {
    fun of(title: String, artist: String, album: String): Long {
        val key = "${Utf8.withoutNul(title)}\u0000${Utf8.withoutNul(artist)}\u0000${Utf8.withoutNul(album)}"
        return Crc32.of(key.toByteArray(Charsets.UTF_8))
    }
}

object Utf8 {
    /** [text] without U+0000: §3 forbids it (devices use C strings, and it separates trackId fields). */
    fun withoutNul(text: String): String = if (text.indexOf('\u0000') < 0) text else text.replace("\u0000", "")

    /** UTF-8 encoding of [text], cut on a code-point boundary so it is at most [maxBytes] long. */
    fun truncate(text: String, maxBytes: Int = Protocol.MAX_STRING_BYTES): ByteArray {
        val full = text.toByteArray(Charsets.UTF_8)
        if (full.size <= maxBytes) return full
        var end = maxBytes
        // full[end] is the first byte we drop; while it is a continuation byte (10xxxxxx) we
        // would be splitting a multi-byte sequence, so back up to that sequence's lead byte.
        while (end > 0 && (full[end].toInt() and 0xC0) == 0x80) end--
        return full.copyOf(end)
    }
}

/** Little-endian frame builder. The first byte is the frame type. */
internal class FrameBuilder(type: Int, capacity: Int = 32) {
    private val out = ByteArrayOutputStream(capacity)

    init {
        u8(type)
    }

    fun u8(value: Int): FrameBuilder = apply { out.write(value and 0xFF) }

    fun u16(value: Int): FrameBuilder = apply {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    /** Writes the low 32 bits of [value]. */
    fun u32(value: Long): FrameBuilder = apply {
        out.write((value and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 24) and 0xFF).toInt())
    }

    fun i32(value: Int): FrameBuilder = u32(value.toLong())

    /** `u8 length` + UTF-8 without U+0000, truncated on a code-point boundary to [maxBytes] (≤ 255). */
    fun str(value: String, maxBytes: Int = Protocol.MAX_STRING_BYTES): FrameBuilder = apply {
        val bytes = Utf8.truncate(Utf8.withoutNul(value), maxBytes.coerceAtMost(Protocol.MAX_STRING_BYTES))
        out.write(bytes.size)
        out.write(bytes, 0, bytes.size)
    }

    fun bytes(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): FrameBuilder = apply {
        out.write(data, offset, length)
    }

    fun build(): ByteArray = out.toByteArray()
}

/** Little-endian reader over a frame or characteristic value. Reads past the end throw. */
internal class ByteReader(private val data: ByteArray, private var position: Int = 0) {
    val remaining: Int get() = data.size - position

    fun u8(): Int {
        if (remaining < 1) throw IndexOutOfBoundsException("u8 at $position")
        return data[position++].toInt() and 0xFF
    }

    fun u16(): Int {
        if (remaining < 2) throw IndexOutOfBoundsException("u16 at $position")
        return u8() or (u8() shl 8)
    }

    fun u32(): Long {
        if (remaining < 4) throw IndexOutOfBoundsException("u32 at $position")
        return u16().toLong() or (u16().toLong() shl 16)
    }

    fun i32(): Int = u32().toInt()

    /** A `str` field; returns null when the declared length runs past the end. */
    fun strOrNull(): String? {
        if (remaining < 1) return null
        val length = u8()
        if (remaining < length) return null
        val text = String(data, position, length, Charsets.UTF_8)
        position += length
        return text
    }
}

internal fun Long.clampU32(): Long = coerceIn(0L, 0xFFFF_FFFFL)
