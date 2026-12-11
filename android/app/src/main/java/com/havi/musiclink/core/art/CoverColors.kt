package com.havi.musiclink.core.art

import com.havi.musiclink.core.protocol.CoverColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// Pure Kotlin (no android.*): unit-tested on the JVM. CoverColorsAndroid.kt feeds it a bitmap.

/**
 * The colours for the display's eyes and lyrics (v1.5 §13), picked from the cover the way
 * Android's Palette picks its "Vibrant" swatch: boil the (shrunk) art down to 16 colours (median
 * cut), score them for saturation, mid lightness and how common they are, then brighten the winner
 * so it glows on a black screen. The second colour is the best one of another hue (or the main one,
 * darker). A cover without real colour (black and white) gives [CoverColors.NONE].
 */
object CoverColorPicker {
    /** [argb]: pixels of a small copy of the cover (64 × 64 is plenty). */
    fun pick(argb: IntArray): CoverColors {
        val swatches = quantize(argb, 16)
        if (swatches.isEmpty()) return CoverColors.NONE
        val top = swatches.maxOf { it.count }.toDouble()
        fun score(s: Swatch, targetL: Double, lo: Double, hi: Double): Double {
            if (s.s < 0.35 || s.l < lo || s.l > hi) return -1.0
            return 0.24 * (1 - abs(s.s - 1)) + 0.52 * (1 - abs(s.l - targetL)) + 0.24 * s.count / top
        }
        var main: Swatch? = null
        for ((target, lo, hi) in listOf(Triple(0.5, 0.3, 0.7), Triple(0.74, 0.55, 1.0), Triple(0.26, 0.0, 0.45))) {
            main = swatches.filter { score(it, target, lo, hi) >= 0 }.maxByOrNull { score(it, target, lo, hi) }
            if (main != null) break // vibrant, else light vibrant, else dark vibrant
        }
        val m = main ?: return CoverColors.NONE
        // the second: another hue, vivid (not a near-black background), common enough
        val other = swatches.filter { it.s >= 0.3 && it.l in 0.2..0.92 && hueDistance(it.h, m.h) >= 25.0 / 360 }
        val second = other.maxByOrNull { 0.5 * it.s + 0.3 * (1 - abs(it.l - 0.5)) + 0.2 * it.count / top } ?: m
        return CoverColors(glow(m.rgb, 0.52, 0.70, 0.36), glow(second.rgb, 0.42, 0.62, 0.22), true)
    }

    /** A colour brightened to glow on black: saturated, mid-to-light, never dim (deep blues get lighter). */
    fun glow(rgb: Int, lo: Double, hi: Double, minLuminance: Double): Int {
        val hls = rgbToHls(rgb)
        val h = hls[0]
        var l = hls[1].coerceIn(lo, hi)
        val s = max(hls[2], 0.62)
        var out = hlsToRgb(h, l, s)
        while (luminance(out) < minLuminance && l < 0.8) {
            l += 0.02
            out = hlsToRgb(h, l, s)
        }
        return (round255(out[0]) shl 16) or (round255(out[1]) shl 8) or round255(out[2])
    }

    internal class Swatch(val rgb: Int, val count: Int) {
        private val hls = rgbToHls(rgb)
        val h = hls[0]
        val l = hls[1]
        val s = hls[2]
    }

    /** Median cut: split the box with the widest channel at its median until there are [n]. */
    internal fun quantize(argb: IntArray, n: Int): List<Swatch> {
        val px = argb.filter { (it ushr 24) >= 128 }.map { it and 0xFFFFFF }.toIntArray()
        if (px.isEmpty()) return emptyList()
        val boxes = ArrayList<IntArray>()
        boxes += px
        while (boxes.size < n) {
            var best = -1
            var bestRange = 0
            for ((i, b) in boxes.withIndex()) {
                if (b.size < 2) continue
                val r = widest(b).second
                if (r > bestRange) {
                    bestRange = r
                    best = i
                }
            }
            if (best < 0) break
            val b = boxes.removeAt(best)
            val ch = widest(b).first
            val sorted = b.sortedBy { (it shr (16 - 8 * ch)) and 0xFF }
            val mid = sorted.size / 2
            boxes += sorted.subList(0, mid).toIntArray()
            boxes += sorted.subList(mid, sorted.size).toIntArray()
        }
        return boxes.filter { it.isNotEmpty() }.map { b ->
            var r = 0L
            var g = 0L
            var bl = 0L
            for (c in b) {
                r += c shr 16 and 0xFF
                g += c shr 8 and 0xFF
                bl += c and 0xFF
            }
            Swatch(((r / b.size).toInt() shl 16) or ((g / b.size).toInt() shl 8) or (bl / b.size).toInt(), b.size)
        }
    }

    /** (channel 0 = red, 1 = green, 2 = blue, its range) of the widest channel in a box. */
    private fun widest(b: IntArray): Pair<Int, Int> {
        val lo = intArrayOf(255, 255, 255)
        val hi = intArrayOf(0, 0, 0)
        for (c in b) {
            for (k in 0..2) {
                val v = (c shr (16 - 8 * k)) and 0xFF
                lo[k] = min(lo[k], v)
                hi[k] = max(hi[k], v)
            }
        }
        val ranges = IntArray(3) { hi[it] - lo[it] }
        val ch = ranges.indices.maxBy { ranges[it] }
        return ch to ranges[ch]
    }

    private fun hueDistance(a: Double, b: Double) = min(abs(a - b), 1 - abs(a - b))
    private fun luminance(rgb: DoubleArray) = 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2]
    private fun round255(v: Double) = (v * 255).let { Math.round(it).toInt() }.coerceIn(0, 255)

    /** [h, l, s] in 0..1, like Python's colorsys. */
    internal fun rgbToHls(rgb: Int): DoubleArray {
        val r = (rgb shr 16 and 0xFF) / 255.0
        val g = (rgb shr 8 and 0xFF) / 255.0
        val b = (rgb and 0xFF) / 255.0
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val l = (mx + mn) / 2
        if (mx == mn) return doubleArrayOf(0.0, l, 0.0)
        val d = mx - mn
        val s = if (l <= 0.5) d / (mx + mn) else d / (2 - mx - mn)
        val rc = (mx - r) / d
        val gc = (mx - g) / d
        val bc = (mx - b) / d
        var h = when (mx) {
            r -> bc - gc
            g -> 2 + rc - bc
            else -> 4 + gc - rc
        }
        h = (h / 6).mod(1.0)
        return doubleArrayOf(h, l, s)
    }

    internal fun hlsToRgb(h: Double, l: Double, s: Double): DoubleArray {
        if (s == 0.0) return doubleArrayOf(l, l, l)
        val m2 = if (l <= 0.5) l * (1 + s) else l + s - l * s
        val m1 = 2 * l - m2
        fun v(hue: Double): Double {
            val x = hue.mod(1.0)
            return when {
                x < 1.0 / 6 -> m1 + (m2 - m1) * x * 6
                x < 0.5 -> m2
                x < 2.0 / 3 -> m1 + (m2 - m1) * (2.0 / 3 - x) * 6
                else -> m1
            }
        }
        return doubleArrayOf(v(h + 1.0 / 3), v(h), v(h - 1.0 / 3))
    }
}
