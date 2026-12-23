package com.havi.musiclink.core.pictures

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

// Pure Kotlin (no android.* imports): v1.9 picture mode (docs/PROTOCOL.md §17), unit-tested on the JVM.

/** Writes a .show file (PROTOCOL.md §11.3): header, frame table, JPEG frames. */
object ShowFileWriter {
    const val FLAG_LOOP = 0x0001

    /** v1.9: pixel art; the display draws it bigger by whole steps, every pixel a sharp square. */
    const val FLAG_PIXELS = 0x0002

    /**
     * [jpegs]: the distinct frames; [order]: which of them each table entry shows (a frame shown
     * twice in a row costs 8 bytes, not a second JPEG). Plays [frameMs] per entry.
     */
    fun build(width: Int, height: Int, frameMs: Int, flags: Int, jpegs: List<ByteArray>, order: IntArray): ByteArray {
        require(width in 1..320 && height in 1..320) { "frames are at most 320 x 320" }
        require(order.size in 1..1024 && frameMs in 20..10_000) { "1..1024 frames of 20..10000 ms" }
        require(order.all { it in jpegs.indices }) { "order points past the frames" }
        val tableEnd = 32 + 8 * order.size
        val offsets = IntArray(jpegs.size)
        var at = tableEnd
        for ((i, j) in jpegs.withIndex()) {
            offsets[i] = at
            at += j.size
        }
        val out = ByteArrayOutputStream(at)
        fun u16(v: Int) {
            out.write(v and 0xFF)
            out.write(v shr 8 and 0xFF)
        }
        fun u32(v: Int) {
            u16(v and 0xFFFF)
            u16(v ushr 16)
        }
        out.write("MLSH".toByteArray(Charsets.US_ASCII))
        out.write(1) // version
        out.write(1) // baseline JPEG frames
        u16(width)
        u16(height)
        u16(order.size)
        u16(frameMs)
        u16(flags)
        repeat(16) { out.write(0) }
        for (k in order) {
            u32(offsets[k])
            u32(jpegs[k].size)
        }
        for (j in jpegs) out.write(j)
        return out.toByteArray()
    }

    fun crc32(data: ByteArray): Long = CRC32().apply { update(data) }.value
}

/** Resizing pixels (no android.*): smooth for photos and GIFs, sharp for pixel art. */
object PixelScale {
    enum class Fit {
        /** Fill the whole screen; the edges that don't fit are cut off. */
        FILL,

        /** The whole picture, with black bars where it doesn't fill the screen. */
        FIT,
    }

    /**
     * [src] ([sw] x [sh]) into [dw] x [dh]: area-averaged (sharp and alias-free when shrinking,
     * bilinear when growing). [centerX]/[centerY] (0..1) choose which part FILL keeps.
     */
    fun resize(src: IntArray, sw: Int, sh: Int, dw: Int, dh: Int, fit: Fit, centerX: Float = 0.5f, centerY: Float = 0.5f): IntArray {
        val out = IntArray(dw * dh) { OPAQUE_BLACK }
        val scale = when (fit) {
            Fit.FILL -> maxOf(dw.toFloat() / sw, dh.toFloat() / sh)
            Fit.FIT -> minOf(dw.toFloat() / sw, dh.toFloat() / sh)
        }
        // the part of the source shown, in source pixels
        val viewW = dw / scale
        val viewH = dh / scale
        val x0 = ((sw - viewW) * centerX).coerceIn(minOf(0f, sw - viewW), maxOf(0f, sw - viewW))
        val y0 = ((sh - viewH) * centerY).coerceIn(minOf(0f, sh - viewH), maxOf(0f, sh - viewH))
        val inv = 1f / scale
        for (y in 0 until dh) {
            val sy0 = y0 + y * inv
            val sy1 = sy0 + inv
            for (x in 0 until dw) {
                val sx0 = x0 + x * inv
                val sx1 = sx0 + inv
                if (sx1 <= 0f || sy1 <= 0f || sx0 >= sw || sy0 >= sh) continue // (a bar)
                out[y * dw + x] = if (inv <= 1f) bilinear(src, sw, sh, (sx0 + sx1) / 2 - 0.5f, (sy0 + sy1) / 2 - 0.5f)
                else area(src, sw, sh, sx0, sy0, sx1, sy1)
            }
        }
        return out
    }

    /** Each source pixel becomes a [k] x [k] square. */
    fun nearest(src: IntArray, sw: Int, sh: Int, k: Int): IntArray {
        val dw = sw * k
        val out = IntArray(dw * sh * k)
        for (y in 0 until sh * k) {
            val row = (y / k) * sw
            for (x in 0 until dw) out[y * dw + x] = src[row + x / k]
        }
        return out
    }

    private const val OPAQUE_BLACK = 0xFF000000.toInt()

    private fun bilinear(src: IntArray, w: Int, h: Int, fx: Float, fy: Float): Int {
        val x = fx.coerceIn(0f, (w - 1).toFloat())
        val y = fy.coerceIn(0f, (h - 1).toFloat())
        val xa = x.toInt()
        val ya = y.toInt()
        val xb = minOf(xa + 1, w - 1)
        val yb = minOf(ya + 1, h - 1)
        val tx = x - xa
        val ty = y - ya
        var r = 0f
        var g = 0f
        var b = 0f
        fun add(p: Int, wgt: Float) {
            r += (p shr 16 and 0xFF) * wgt
            g += (p shr 8 and 0xFF) * wgt
            b += (p and 0xFF) * wgt
        }
        add(src[ya * w + xa], (1 - tx) * (1 - ty))
        add(src[ya * w + xb], tx * (1 - ty))
        add(src[yb * w + xa], (1 - tx) * ty)
        add(src[yb * w + xb], tx * ty)
        return pack(r, g, b)
    }

    private fun area(src: IntArray, w: Int, h: Int, ax0: Float, ay0: Float, ax1: Float, ay1: Float): Int {
        val x0 = ax0.coerceAtLeast(0f)
        val y0 = ay0.coerceAtLeast(0f)
        val x1 = ax1.coerceAtMost(w.toFloat())
        val y1 = ay1.coerceAtMost(h.toFloat())
        var r = 0f
        var g = 0f
        var b = 0f
        var total = 0f
        var yy = y0.toInt()
        while (yy < y1) {
            val wy = minOf(y1, yy + 1f) - maxOf(y0, yy.toFloat())
            var xx = x0.toInt()
            while (xx < x1) {
                val wx = minOf(x1, xx + 1f) - maxOf(x0, xx.toFloat())
                val wgt = wx * wy
                val p = src[yy * w + xx]
                r += (p shr 16 and 0xFF) * wgt
                g += (p shr 8 and 0xFF) * wgt
                b += (p and 0xFF) * wgt
                total += wgt
                xx++
            }
            yy++
        }
        if (total <= 0f) return OPAQUE_BLACK
        return pack(r / total, g / total, b / total)
    }

    private fun pack(r: Float, g: Float, b: Float): Int =
        OPAQUE_BLACK or ((r + 0.5f).toInt().coerceIn(0, 255) shl 16) or ((g + 0.5f).toInt().coerceIn(0, 255) shl 8) or
            (b + 0.5f).toInt().coerceIn(0, 255)
}

/**
 * Makes a picture show from a photo or GIF that fits the display: frames at exactly the screen's
 * size, the best JPEG quality the space allows, GIFs at no more frames a second than the display
 * can draw. Says what had to give.
 */
object PictureShowMaker {
    /** The C3 draws a full-screen JPEG in about 90 ms: faster frames would only be skipped. */
    const val MIN_FRAME_MS = 100

    /** One picture is never more than this, so a few fit beside the screensaver shows. */
    const val MAX_SHOW_BYTES = 1_000_000

    const val BEST_QUALITY = 95
    const val LOWEST_QUALITY = 60

    class Source(val width: Int, val height: Int, val frames: List<IntArray>, val delaysMs: List<Int>, val loops: Boolean) {
        init {
            require(frames.isNotEmpty() && frames.size == delaysMs.size) { "one delay per frame" }
        }

        companion object {
            fun still(width: Int, height: Int, argb: IntArray) = Source(width, height, listOf(argb), listOf(1000), loops = false)

            fun of(gif: GifDecoder.Gif) = Source(gif.width, gif.height, gif.frames.map { it.argb }, gif.frames.map { it.delayMs }, gif.loops)
        }
    }

    class Result(
        val file: ByteArray,
        val width: Int,
        val height: Int,
        val frameCount: Int,
        val frameMs: Int,
        val quality: Int,
        /** Seconds of the GIF kept (it was cut short if this is below [sourceSeconds]). */
        val seconds: Float,
        val sourceSeconds: Float,
        /** Frames a second of the GIF and on the display. */
        val sourceFps: Float,
        val fps: Float,
    ) {
        val isAnimated: Boolean get() = frameCount > 1
        val qualityLowered: Boolean get() = quality < BEST_QUALITY
        val slowed: Boolean get() = fps + 0.05f < sourceFps
        val shortened: Boolean get() = seconds + 0.05f < sourceSeconds
    }

    /**
     * [screenW] x [screenH]: the screen as it's turned now. [budget]: bytes the device has room
     * for. Null if even the smallest version doesn't fit.
     */
    fun make(
        source: Source,
        screenW: Int,
        screenH: Int,
        fit: PixelScale.Fit,
        budget: Int,
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
    ): Result? {
        val room = minOf(budget, MAX_SHOW_BYTES)
        val resized = HashMap<Int, IntArray>()
        val atScreenSize = source.width == screenW && source.height == screenH
        fun frame(i: Int) = if (atScreenSize) {
            source.frames[i] // (already made to fit as they were read: no second copy of every frame)
        } else {
            resized.getOrPut(i) { PixelScale.resize(source.frames[i], source.width, source.height, screenW, screenH, fit, centerX, centerY) }
        }
        val total = source.delaysMs.sum().coerceAtLeast(1)
        val shortest = source.delaysMs.minOrNull() ?: 100
        val srcFps = if (source.frames.size > 1) 1000f * source.frames.size / total else 0f
        var frameMs = if (source.frames.size > 1) maxOf(MIN_FRAME_MS, (shortest + 5) / 10 * 10) else 1000
        var lengthMs = total
        while (true) {
            val order = timeline(source.delaysMs, frameMs, lengthMs)
            val distinct = order.distinct()
            for (quality in BEST_QUALITY downTo LOWEST_QUALITY step 5) {
                val jpegs = HashMap<Int, ByteArray>()
                var bytes = 32 + 8 * order.size
                var over = false
                for (i in distinct) {
                    val j = JpegEncoder.encode(frame(i), screenW, screenH, quality)
                    jpegs[i] = j
                    bytes += j.size
                    if (bytes > room) {
                        over = true
                        break
                    }
                }
                if (over) continue
                val index = distinct.withIndex().associate { (k, v) -> v to k }
                val file = ShowFileWriter.build(
                    screenW, screenH, frameMs,
                    if (source.frames.size > 1 && source.loops) ShowFileWriter.FLAG_LOOP else 0,
                    distinct.map { jpegs.getValue(it) },
                    IntArray(order.size) { index.getValue(order[it]) },
                )
                val shownMs = order.size * frameMs
                return Result(
                    file, screenW, screenH, order.size, frameMs, quality,
                    seconds = if (source.frames.size > 1) shownMs / 1000f else 0f,
                    sourceSeconds = if (source.frames.size > 1) total / 1000f else 0f,
                    sourceFps = srcFps,
                    fps = if (order.size > 1) 1000f * distinctRuns(order) / shownMs else 0f,
                )
            }
            if (source.frames.size == 1) return null
            // fewer frames a second first (down to 4), then a shorter clip (down to 1 s)
            when {
                frameMs < 250 -> frameMs = minOf(250, frameMs * 3 / 2 / 10 * 10)
                lengthMs > 1000 -> lengthMs = maxOf(1000, lengthMs * 2 / 3)
                else -> return null
            }
        }
    }

    /** Which source frame shows at each step of [frameMs], for the first [lengthMs]. */
    internal fun timeline(delays: List<Int>, frameMs: Int, lengthMs: Int): IntArray {
        if (delays.size == 1) return intArrayOf(0)
        val total = delays.sum()
        val steps = (minOf(lengthMs, total) + frameMs / 2) / frameMs
        val out = IntArray(steps.coerceIn(1, 1024))
        var frame = 0
        var frameEnd = delays[0]
        for (s in out.indices) {
            val t = s * frameMs
            while (t >= frameEnd && frame < delays.size - 1) {
                frame++
                frameEnd += delays[frame]
            }
            out[s] = frame
        }
        return out
    }

    private fun distinctRuns(order: IntArray): Int {
        var n = 1
        for (i in 1 until order.size) if (order[i] != order[i - 1]) n++
        return n
    }
}
