package com.havi.musiclink.core.art

import java.util.zip.CRC32
import kotlin.math.roundToInt

// Pure Kotlin (no android.*): unit-tested on the JVM; tools/depth-covers runs it with the real model.

/**
 * 3D covers on the phone (Now Playing): the numbers around the depth model (Depth Anything V2 Small,
 * DepthEstimator). The model sees the cover at [INPUT] x [INPUT], gives back how near each spot is,
 * and [finish] turns that into a [SIZE] x [SIZE] map (255 = nearest) that the cover shader
 * (LiveCoverShader) pushes nearer parts further with: smoothed, so edges stretch gently instead of
 * tearing, with the foreground grown a little so it moves as one piece.
 */
object DepthMap {
    /** The model's input side: a multiple of 14 (its patch size), small enough for ~0.1-0.5 s on a phone. */
    const val INPUT = 266

    /** The saved map's side. */
    const val SIZE = 256

    /** ImageNet colours, as the model was trained (preprocessor_config.json). */
    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /** [argb] ([side] x [side], row by row) as the model's input: 1 x 3 x side x side, normalised. */
    fun input(argb: IntArray, side: Int = INPUT): FloatArray {
        require(argb.size == side * side) { "need $side x $side pixels" }
        val plane = side * side
        val out = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val c = argb[i]
            out[i] = ((c shr 16 and 0xFF) / 255f - MEAN[0]) / STD[0]
            out[plane + i] = ((c shr 8 and 0xFF) / 255f - MEAN[1]) / STD[1]
            out[2 * plane + i] = ((c and 0xFF) / 255f - MEAN[2]) / STD[2]
        }
        return out
    }

    /**
     * The model's answer ([w] x [h], larger = nearer, any scale) as a [SIZE] x [SIZE] map, 0..255:
     * stretched between its 2nd and 98th percentile (a few odd spots don't flatten the rest), the
     * foreground grown by [GROW] px and softened over [BLUR] px. All one value (no depth found), or
     * mostly broken numbers → 128s; a few broken numbers (NaN, infinite) count as far.
     */
    fun finish(raw: FloatArray, w: Int, h: Int): ByteArray {
        require(raw.size == w * h && w > 1 && h > 1) { "bad depth size" }
        val flat = ByteArray(SIZE * SIZE) { 128.toByte() }
        val sorted = raw.filter { it.isFinite() }.toFloatArray().also { it.sort() }
        if (sorted.size * 2 < raw.size) return flat
        val lo = sorted[(sorted.size * 2) / 100]
        val hi = sorted[(sorted.size * 98) / 100]
        if (!(hi - lo > 1e-6f)) return flat
        fun at(i: Int): Float = raw[i].let { if (it.isFinite()) it else lo }
        // resample to SIZE x SIZE (bilinear), 0..1
        val map = FloatArray(SIZE * SIZE)
        for (y in 0 until SIZE) {
            val fy = (y + 0.5f) * h / SIZE - 0.5f
            val y0 = fy.toInt().coerceIn(0, h - 1)
            val y1 = (y0 + 1).coerceAtMost(h - 1)
            val ty = (fy - y0).coerceIn(0f, 1f)
            for (x in 0 until SIZE) {
                val fx = (x + 0.5f) * w / SIZE - 0.5f
                val x0 = fx.toInt().coerceIn(0, w - 1)
                val x1 = (x0 + 1).coerceAtMost(w - 1)
                val tx = (fx - x0).coerceIn(0f, 1f)
                val top = at(y0 * w + x0) * (1 - tx) + at(y0 * w + x1) * tx
                val bottom = at(y1 * w + x0) * (1 - tx) + at(y1 * w + x1) * tx
                map[y * SIZE + x] = (((top * (1 - ty) + bottom * ty) - lo) / (hi - lo)).coerceIn(0f, 1f)
            }
        }
        val grown = boxPass(map, GROW, max = true)
        val soft = boxPass(boxPass(grown, BLUR, max = false), BLUR, max = false)
        return ByteArray(SIZE * SIZE) { (soft[it] * 255f).roundToInt().coerceIn(0, 255).toByte() }
    }

    /** A separable square filter of radius [r]: the largest value (grow) or the average (blur). */
    private fun boxPass(src: FloatArray, r: Int, max: Boolean): FloatArray {
        if (r <= 0) return src
        val tmp = FloatArray(src.size)
        val out = FloatArray(src.size)
        for (pass in 0..1) {
            val from = if (pass == 0) src else tmp
            val to = if (pass == 0) tmp else out
            for (a in 0 until SIZE) {
                for (b in 0 until SIZE) {
                    var acc = 0f
                    var n = 0
                    for (k in -r..r) {
                        val c = (b + k).coerceIn(0, SIZE - 1)
                        val v = if (pass == 0) from[a * SIZE + c] else from[c * SIZE + a]
                        if (max) acc = maxOf(acc, v) else acc += v
                        n++
                    }
                    val value = if (max) acc else acc / n
                    if (pass == 0) to[a * SIZE + b] = value else to[b * SIZE + a] = value
                }
            }
        }
        return out
    }

    /** The cover's key for the saved map: a CRC of a small copy of it ([argb], any size), as 8 hex digits. */
    fun key(argb: IntArray): String {
        val crc = CRC32()
        val bytes = ByteArray(argb.size * 3)
        for ((i, c) in argb.withIndex()) {
            // (the top bits only: re-encoded copies of the same cover still match)
            bytes[i * 3] = (c shr 16 and 0xF0).toByte()
            bytes[i * 3 + 1] = (c shr 8 and 0xF0).toByte()
            bytes[i * 3 + 2] = (c and 0xF0).toByte()
        }
        crc.update(bytes)
        return "%08x".format(crc.value)
    }

    /** Side of the small copy [key] is made from. */
    const val KEY_SIDE = 32
    private const val GROW = 2
    private const val BLUR = 3
}
