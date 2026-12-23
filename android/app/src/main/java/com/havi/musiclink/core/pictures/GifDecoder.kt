package com.havi.musiclink.core.pictures

// Pure Kotlin (no android.* imports), unit-tested on the JVM.

/**
 * Reads an animated (or still) GIF into whole frames: each frame is the full canvas as it looks
 * at that moment (earlier frames, transparency and disposal applied), with how long it stays.
 * Android's own decoders either drop the timing (BitmapFactory) or are deprecated (Movie), so this
 * small reader keeps the timing exact for the display's picture mode (PROTOCOL.md §17).
 */
object GifDecoder {
    class Frame(val argb: IntArray, val delayMs: Int)

    class Gif(val width: Int, val height: Int, val frames: List<Frame>, val loops: Boolean) {
        val durationMs: Int get() = frames.sumOf { it.delayMs }
    }

    /**
     * Makes each finished frame [width] x [height] as it's read ([apply] gets the full canvas and its
     * size). The canvas itself stays full size; only what's kept shrinks, so a long GIF doesn't hold
     * every frame at its own size in memory (250 frames of 480 x 480 were ~230 MB).
     */
    class Shrink(val width: Int, val height: Int, val apply: (IntArray, Int, Int) -> IntArray)

    /** Null if it isn't a GIF we can read. [maxFrames] stops early (the rest is dropped). */
    fun decode(data: ByteArray, maxFrames: Int = 1000, maxPixels: Int = 4_000_000, shrink: Shrink? = null): Gif? = try {
        Reader(data, maxFrames, maxPixels, shrink).read()
    } catch (e: RuntimeException) {
        null // (a damaged or hostile file: not a GIF we can read; never an exception to the caller)
    }

    /** GIF delays under 20 ms mean "as fast as possible"; browsers show them at 100 ms. */
    fun delayOf(hundredths: Int): Int = if (hundredths <= 1) 100 else hundredths * 10

    private class Reader(val d: ByteArray, val maxFrames: Int, val maxPixels: Int, val shrink: Shrink?) {
        var p = 0

        fun u8(): Int = d[p++].toInt() and 0xFF
        fun u16(): Int = u8() or (u8() shl 8)

        fun read(): Gif? {
            if (d.size < 13) return null
            val sig = String(d, 0, 6, Charsets.US_ASCII)
            if (sig != "GIF87a" && sig != "GIF89a") return null
            p = 6
            val w = u16()
            val h = u16()
            if (w <= 0 || h <= 0 || w.toLong() * h > maxPixels) return null
            val flags = u8()
            val bgIndex = u8()
            u8() // aspect
            var global: IntArray? = null
            if (flags and 0x80 != 0) global = palette(2 shl (flags and 7))
            val canvas = IntArray(w * h) // transparent black to start
            val frames = ArrayList<Frame>()
            var delay = 100
            var transparent = -1
            var disposal = 0
            var loops = false
            loop@ while (p < d.size && frames.size < maxFrames) {
                when (u8()) {
                    0x21 -> { // extension
                        val label = u8()
                        if (label == 0xF9) {
                            val size = u8()
                            val start = p
                            val f = u8()
                            delay = delayOf(u16())
                            val t = u8()
                            transparent = if (f and 1 != 0) t else -1
                            disposal = (f shr 2) and 7
                            p = start + size
                            skipBlocks()
                        } else if (label == 0xFF) {
                            val size = u8()
                            val app = String(d, p, minOf(size, 11), Charsets.US_ASCII)
                            p += size
                            if (app.startsWith("NETSCAPE") || app.startsWith("ANIMEXTS")) loops = true
                            skipBlocks()
                        } else {
                            skipBlocks()
                        }
                    }
                    0x2C -> { // image
                        val ix = u16()
                        val iy = u16()
                        val iw = u16()
                        val ih = u16()
                        val f = u8()
                        val local = if (f and 0x80 != 0) palette(2 shl (f and 7)) else null
                        val interlaced = f and 0x40 != 0
                        val colors = local ?: global ?: grey()
                        val minCode = u8()
                        // (sizes come from the file: up to 65535 x 65535, which overflows an Int)
                        if (iw.toLong() * ih > maxPixels) break@loop
                        val indices = lzw(minCode, iw * ih)
                        val before = if (disposal == 3) canvas.copyOf() else null
                        // draw
                        for (row in 0 until ih) {
                            val srcRow = if (interlaced) interlacedRow(row, ih) else row
                            val y = iy + srcRow
                            if (y !in 0 until h) continue
                            for (col in 0 until iw) {
                                val x = ix + col
                                if (x !in 0 until w) continue
                                val idx = indices[row * iw + col].toInt() and 0xFF
                                if (idx == transparent || idx >= colors.size) continue
                                canvas[y * w + x] = colors[idx]
                            }
                        }
                        frames += Frame(shrink?.apply?.invoke(canvas, w, h) ?: canvas.copyOf(), delay)
                        // dispose for the next frame
                        when (disposal) {
                            2 -> {
                                val bg = if (transparent >= 0) 0 else (global?.getOrNull(bgIndex) ?: 0)
                                for (row in 0 until ih) {
                                    val y = iy + row
                                    if (y !in 0 until h) continue
                                    for (col in 0 until iw) {
                                        val x = ix + col
                                        if (x in 0 until w) canvas[y * w + x] = bg
                                    }
                                }
                            }
                            3 -> before?.copyInto(canvas)
                        }
                        delay = 100
                        transparent = -1
                        disposal = 0
                    }
                    0x3B -> break@loop
                    else -> break@loop // (garbage after the last image: keep what we have)
                }
            }
            if (frames.isEmpty()) return null
            return Gif(shrink?.width ?: w, shrink?.height ?: h, frames, loops || frames.size > 1)
        }

        fun palette(n: Int): IntArray = IntArray(n) {
            val r = u8()
            val g = u8()
            val b = u8()
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        fun grey(): IntArray = IntArray(256) { (0xFF shl 24) or (it * 0x010101) }

        fun skipBlocks() {
            while (p < d.size) {
                val n = u8()
                if (n == 0) return
                p += n
            }
        }

        /** Row [i] of the stored (interlaced) order is image row interlacedRow(i). */
        fun interlacedRow(i: Int, h: Int): Int {
            val pass1 = (h + 7) / 8
            val pass2 = (h + 3) / 8
            val pass3 = (h + 1) / 4
            return when {
                i < pass1 -> i * 8
                i < pass1 + pass2 -> (i - pass1) * 8 + 4
                i < pass1 + pass2 + pass3 -> (i - pass1 - pass2) * 4 + 2
                else -> (i - pass1 - pass2 - pass3) * 2 + 1
            }
        }

        fun lzw(minCode: Int, pixels: Int): ByteArray {
            check(minCode in 1..11) { "bad LZW size" }
            val out = ByteArray(pixels)
            var outPos = 0
            val clear = 1 shl minCode
            val eoi = clear + 1
            val prefix = IntArray(4096)
            val suffix = ByteArray(4096)
            val stack = ByteArray(4097)
            var codeSize = minCode + 1
            var next = clear + 2
            var old = -1
            var first = 0
            var bits = 0
            var acc = 0
            var blockLeft = 0
            var done = false
            for (i in 0 until clear) suffix[i] = i.toByte()
            while (!done) {
                // refill
                while (bits < codeSize) {
                    if (p >= d.size) { // (cut off: keep what came)
                        done = true
                        break
                    }
                    if (blockLeft == 0) {
                        blockLeft = u8()
                        if (blockLeft == 0) {
                            done = true
                            break
                        }
                    }
                    acc = acc or (u8() shl bits)
                    bits += 8
                    blockLeft--
                }
                if (done) break
                val code = acc and ((1 shl codeSize) - 1)
                acc = acc ushr codeSize
                bits -= codeSize
                if (code == clear) {
                    codeSize = minCode + 1
                    next = clear + 2
                    old = -1
                    continue
                }
                if (code == eoi) break
                var sp = 0
                var c = code
                if (old == -1) {
                    if (outPos < pixels) out[outPos++] = suffix[c]
                    old = c
                    first = c
                    continue
                }
                if (c >= next) { // KwKwK
                    stack[sp++] = first.toByte()
                    c = old
                }
                while (c >= clear) {
                    if (c >= 4096 || sp >= 4096) error("bad LZW code")
                    stack[sp++] = suffix[c]
                    c = prefix[c]
                }
                first = suffix[c].toInt() and 0xFF
                stack[sp++] = first.toByte()
                if (next < 4096) {
                    prefix[next] = old
                    suffix[next] = first.toByte()
                    next++
                    if (next == (1 shl codeSize) && codeSize < 12) codeSize++
                }
                old = code
                while (sp > 0 && outPos < pixels) out[outPos++] = stack[--sp]
            }
            // skip whatever is left of the data blocks
            if (blockLeft > 0) p = minOf(d.size, p + blockLeft)
            if (!done) skipBlocks()
            return out
        }
    }
}
