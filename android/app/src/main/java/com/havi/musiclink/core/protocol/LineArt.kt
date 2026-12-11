package com.havi.musiclink.core.protocol

// Pure Kotlin (no android.* imports): the v1.6 §14 drawn lyrics on the wire, unit-tested on the JVM.

/** One word of a drawn lyric line (§14.3): where it sits on the screen it was laid out for, and when it is sung. */
data class LineArtWord(
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    /** Sung at this 1/1000 of the line. */
    val at: Int,
)

/**
 * A lyric line drawn on the phone (§14): the words' alpha pictures at [bpp] bits per pixel, one
 * after the other, each row padded to a whole byte, first pixel in the high bits.
 */
class LineArt(
    val trackId: Long,
    val index: Int,
    /** CRC-32 of the line's text as LYRICS_LINES sent it ([LineArtFrames.textCrc]). */
    val textCrc: Long,
    /** The screen it was laid out for (the device's current rotation). */
    val width: Int,
    val height: Int,
    val bpp: Int,
    val words: List<LineArtWord>,
    val pixels: ByteArray,
) {
    /** Which picture this is: a slot already holding it needs nothing sent. */
    val key: String get() = "$trackId:$index:$textCrc:${width}x$height"
}

/** Draws line [index] of [trackId] for a [width]×[height] screen in at most [maxBytes]; null when it can't. */
fun interface LineArtPainter {
    fun paint(trackId: Long, index: Int, text: String, width: Int, height: Int, maxBytes: Int): LineArt?
}

/** LINE_ART_BEGIN / LINE_ART_DATA (§14.3). */
object LineArtFrames {
    const val MAX_WORDS = 24
    const val MAX_WORD_HEIGHT = 160
    const val SLOTS = 3

    /** LINE_ART_DATA header: type + trackId + index + offset. */
    private const val DATA_HEADER_BYTES = 11

    fun wordBytes(w: Int, h: Int, bpp: Int): Int = (w * bpp + 7) / 8 * h

    /** CRC-32 of a line's text exactly as LYRICS_LINES sends it (cut to 120 bytes on a code point). */
    fun textCrc(text: String): Long = Crc32.of(Utf8.truncate(Utf8.withoutNul(text), LyricsFrames.MAX_LINE_BYTES))

    /** The line's text as the device has it. */
    fun sentText(text: String): String =
        String(Utf8.truncate(Utf8.withoutNul(text), LyricsFrames.MAX_LINE_BYTES), Charsets.UTF_8)

    fun begin(art: LineArt): ByteArray {
        require(art.words.size in 1..MAX_WORDS) { "1..$MAX_WORDS words" }
        val b = FrameBuilder(FrameType.LINE_ART_BEGIN, capacity = 21 + 10 * art.words.size)
            .u32(art.trackId)
            .u16(art.index)
            .u32(art.textCrc)
            .u16(art.width)
            .u16(art.height)
            .u8(art.bpp)
            .u32(art.pixels.size.toLong())
            .u8(art.words.size)
        for (w in art.words) b.u16(w.x and 0xFFFF).u16(w.y and 0xFFFF).u16(w.w).u16(w.h).u16(w.at)
        return b.build()
    }

    fun data(trackId: Long, index: Int, offset: Int, data: ByteArray, from: Int, length: Int): ByteArray =
        FrameBuilder(FrameType.LINE_ART_DATA, capacity = DATA_HEADER_BYTES + length)
            .u32(trackId)
            .u16(index)
            .u32(offset.toLong())
            .bytes(data, from, length)
            .build()

    /** Picture bytes per LINE_ART_DATA so the frame fills one packet at [mtu]. */
    fun dataChunk(mtu: Int): Int = (Protocol.maxPacketSize(mtu) - 1 - DATA_HEADER_BYTES).coerceAtLeast(1)

    /** LINE_ART_BEGIN, then the picture in LINE_ART_DATA frames of up to [chunk] bytes. */
    fun frames(art: LineArt, chunk: Int): List<ByteArray> {
        val out = ArrayList<ByteArray>(1 + (art.pixels.size + chunk - 1) / chunk)
        out += begin(art)
        var offset = 0
        while (offset < art.pixels.size) {
            val n = minOf(chunk, art.pixels.size - offset)
            out += data(art.trackId, art.index, offset, art.pixels, offset, n)
            offset += n
        }
        return out
    }

    /**
     * Packs 8-bit coverage ([alpha], row-major, [w]×[h], 0 = clear) into [bpp]-bit levels (4 or 2),
     * rows padded to a whole byte, first pixel in the high bits.
     */
    fun pack(alpha: ByteArray, w: Int, h: Int, bpp: Int): ByteArray {
        require(bpp == 2 || bpp == 4) { "bpp must be 2 or 4" }
        require(alpha.size >= w * h)
        val stride = (w * bpp + 7) / 8
        val out = ByteArray(stride * h)
        val max = (1 shl bpp) - 1
        for (y in 0 until h) {
            for (x in 0 until w) {
                val a = alpha[y * w + x].toInt() and 0xFF
                val v = (a * max + 127) / 255
                if (v == 0) continue
                val bit = x * bpp
                val i = y * stride + (bit shr 3)
                out[i] = (out[i].toInt() or (v shl (8 - bpp - (bit and 7)))).toByte()
            }
        }
        return out
    }
}
