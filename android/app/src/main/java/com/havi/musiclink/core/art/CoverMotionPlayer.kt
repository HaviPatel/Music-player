package com.havi.musiclink.core.art

import com.havi.musiclink.core.protocol.MotionPatch
import com.havi.musiclink.core.protocol.MotionRegion
import com.havi.musiclink.core.protocol.MotionRule

// Plain JVM (no android.*): tests feed it pixel arrays.

/**
 * Living covers on the phone: the same rules as the display's CoverMotion.h (PROTOCOL §18), on the
 * cover's own ARGB pixels. Nothing new is drawn: every moving pixel is one of the cover's, taken from
 * elsewhere in its part, or the same pixel a little brighter or darker.
 *
 * [base] is the still cover, [n] × [n]; [regions] are in the same pixels (as [CoverMotion.regions]
 * made them). [render] writes one frame into an [n] × [n] buffer.
 */
class CoverMotionPlayer(private val base: IntArray, val n: Int, regions: List<MotionRegion>) {

    private class Part(val rule: MotionRule, val speed: Int, val amount: Int, val patches: List<Patch>)

    private class Patch(val x: Int, val y: Int, val w: Int, val h: Int, val mask: BooleanArray, val hash: Int)

    private val parts: List<Part>

    /** Number of patches that move (0: nothing to do). */
    val patches: Int

    init {
        require(base.size >= n * n) { "need $n × $n pixels" }
        var count = 0
        parts = regions.mapNotNull { r ->
            val ps = r.patches.mapNotNull { p ->
                val x0 = p.x.coerceIn(0, n)
                val y0 = p.y.coerceIn(0, n)
                val w = minOf(p.w, n - x0)
                val h = minOf(p.h, n - y0)
                if (w <= 0 || h <= 0) return@mapNotNull null
                val mask = maskOf(p, w, h)
                if (mask.none { it }) return@mapNotNull null
                Patch(x0, y0, w, h, mask, ((count++ * 151 + 89) xor (x0 * 7 + y0 * 13)) and 0xFF)
            }
            if (ps.isEmpty()) null else Part(r.rule, r.speed, r.amount, ps)
        }
        patches = count
    }

    /** One frame at [tMs] into [out] ([n] × [n] ARGB). */
    fun render(tMs: Long, out: IntArray) {
        System.arraycopy(base, 0, out, 0, n * n)
        for (part in parts) {
            val q = params(part, tMs)
            for (p in part.patches) renderPatch(part, p, q, tMs, out)
        }
    }

    private class Params(var a: Int = 0, var b: Int = 0, var c: Int = 0, var f: Int = 256)

    private fun speedOr(p: Part, d: Int) = if (p.speed != 0) p.speed else d

    private fun params(p: Part, t: Long): Params {
        val q = Params()
        when (p.rule) {
            MotionRule.SPIN -> {
                val a = turns(t, speedOr(p, 10))
                q.a = sinU(64 - a)
                q.b = sinU(-a)
            }
            MotionRule.SCROLL -> q.a = (t * speedOr(p, 20) / 1000).toInt()
            MotionRule.BLINK -> q.f = if ((turns(t, speedOr(p, 10)) and 255) < 64) 320 else 115
            MotionRule.PULSE -> q.f = 256 + sinU(turns(t, speedOr(p, 10))) * 40 / 16384
            MotionRule.DRIFT -> q.a = sinU(turns(t, speedOr(p, 2))) * p.amount / (10 * 16384)
            MotionRule.RIPPLE, MotionRule.SWAY -> q.a = turns(t, speedOr(p, 5))
            MotionRule.FLICKER -> {
                val s = speedOr(p, 10)
                q.a = turns(t, 18 * s / 10)
                q.b = turns(t, 12 * s / 10)
                q.c = turns(t, 14 * s / 10)
                q.f = turns(t, 21 * s / 10)
            }
            MotionRule.TWINKLE -> Unit
        }
        return q
    }

    private fun inMask(p: Patch, x: Int, y: Int): Boolean =
        x >= p.x && y >= p.y && x < p.x + p.w && y < p.y + p.h && p.mask[(y - p.y) * p.w + (x - p.x)]

    private fun basePx(x: Int, y: Int): Int = base[y.coerceIn(0, n - 1) * n + x.coerceIn(0, n - 1)]

    private fun renderPatch(part: Part, p: Patch, q: Params, t: Long, out: IntArray) {
        val rule = part.rule
        var f = q.f
        if (rule == MotionRule.TWINKLE) {
            val u = turns(t, speedOr(part, 10) * (154 + p.hash) / 256) + p.hash * 40
            val w = sinU(u)
            val inner = 192 + w / 256
            val g = if (w > -9830) inner else inner / 4
            f = 128 + g / 2
        }
        val cx2 = 2 * p.x + p.w
        val cy2 = 2 * p.y + p.h
        val amt = part.amount
        for (y in p.y until p.y + p.h) {
            var rowDx = 0
            when (rule) {
                MotionRule.RIPPLE -> {
                    val k = 102 + 154 * (y - p.y) / (if (p.h > 1) p.h - 1 else 1)
                    rowDx = (sinU(y * 22 - q.a).toLong() * amt * k / (16384L * 10 * 256)).toInt()
                }
                MotionRule.SWAY -> {
                    val k = 256 * (p.y + p.h - 1 - y) / (if (p.h > 1) p.h - 1 else 1)
                    rowDx = (sinU(q.a).toLong() * amt * k / (16384L * 10 * 256)).toInt()
                }
                MotionRule.DRIFT -> rowDx = q.a
                else -> Unit
            }
            for (x in p.x until p.x + p.w) {
                if (!p.mask[(y - p.y) * p.w + (x - p.x)]) continue
                var px = base[y * n + x]
                var sx = x
                var sy = y
                var pf = f
                when (rule) {
                    MotionRule.SPIN -> {
                        val dx2 = 2 * x + 1 - cx2
                        val dy2 = 2 * y + 1 - cy2
                        sx = (cx2 + ((dx2 * q.a - dy2 * q.b) shr 14)) shr 1
                        sy = (cy2 + ((dx2 * q.b + dy2 * q.a) shr 14)) shr 1
                    }
                    MotionRule.SCROLL -> {
                        var o = (x - p.x - q.a) % p.w
                        if (o < 0) o += p.w
                        sx = p.x + o
                    }
                    MotionRule.FLICKER -> {
                        val nz = (sinU(x * 14 + q.a) + sinU(x * 5 - q.b + y * 8)) / 2
                        sy = y + (nz + 16384) * amt / (32768 * 10)
                        sx = x + sinU(y * 16 + q.c) * 12 / (16384 * 10)
                        pf = 236 + (sinU(q.f + x * 2) + 16384) * 41 / 32768
                        if (!inMask(p, sx, sy)) {
                            sx = x
                            sy = y
                        }
                    }
                    MotionRule.RIPPLE -> {
                        sx = x + rowDx
                        if (!inMask(p, sx, sy)) sx = x // (never pull in what stands in the water)
                        val l = (px shr 16 and 0xFF) * 2 + (px shr 8 and 0xFF) + (px and 0xFF) * 2 // 0..1275
                        if (l > 816) pf = 205 + (sinU(x * 28 + y * 53 + q.a * 2) + 16384) * 90 / 32768
                    }
                    MotionRule.DRIFT, MotionRule.SWAY -> {
                        sx = x - rowDx
                        if (!inMask(p, sx, sy)) sx = x
                    }
                    else -> Unit
                }
                if (sx != x || sy != y) px = basePx(sx, sy)
                out[y * n + x] = bright(px, pf)
            }
        }
    }

    /** The patch's pixels that move, [w] × [h] (the runs alternate out, in, … starting with out). */
    private fun maskOf(p: MotionPatch, w: Int, h: Int): BooleanArray {
        val m = BooleanArray(w * h)
        if (p.runs.isEmpty()) return m.also { it.fill(true) }
        var i = 0
        var inRun = false
        val total = p.w * p.h
        for (r in p.runs) {
            if (inRun) {
                for (k in i until minOf(i + r, total)) {
                    val xx = k % p.w
                    val yy = k / p.w
                    if (xx < w && yy < h) m[yy * w + xx] = true
                }
            }
            i += r
            inRun = !inRun
        }
        return m
    }

    companion object {
        private val Q = intArrayOf(
            0, 402, 804, 1205, 1606, 2006, 2404, 2801, 3196, 3590, 3981, 4370, 4756,
            5139, 5520, 5897, 6270, 6639, 7005, 7366, 7723, 8076, 8423, 8765, 9102, 9434,
            9760, 10080, 10394, 10702, 11003, 11297, 11585, 11866, 12140, 12406, 12665, 12916, 13160,
            13395, 13623, 13842, 14053, 14256, 14449, 14635, 14811, 14978, 15137, 15286, 15426, 15557,
            15679, 15791, 15893, 15986, 16069, 16143, 16207, 16261, 16305, 16340, 16364, 16379, 16384,
        )

        /** sin of [u] in 256ths of a turn, ×16384 (the display's table). */
        fun sinU(u: Int): Int {
            val v = u and 255
            return when {
                v < 64 -> Q[v]
                v < 128 -> Q[128 - v]
                v < 192 -> -Q[v - 128]
                else -> -Q[256 - v]
            }
        }

        /** 256ths of a turn after [tMs] at [tenths] turns per second ×10. */
        fun turns(tMs: Long, tenths: Int): Int = ((tMs * tenths * 256 / 10000) and 0xFFFFFF).toInt()

        fun bright(c: Int, f: Int): Int {
            if (f == 256) return c
            val r = minOf(255, (c shr 16 and 0xFF) * f shr 8)
            val g = minOf(255, (c shr 8 and 0xFF) * f shr 8)
            val b = minOf(255, (c and 0xFF) * f shr 8)
            return (c and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }
    }
}
