package com.havi.musiclink.core.art

import com.havi.musiclink.core.protocol.MotionPatch
import com.havi.musiclink.core.protocol.MotionRegion
import com.havi.musiclink.core.protocol.MotionRule
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Plain JVM (no android.*): tests feed it pixel arrays.

/**
 * Living covers (PROTOCOL §18): from "what moves where" (the vision model's answer, or [fallback])
 * to the exact pixels that move. Nothing is drawn: the display moves the cover's own pixels.
 *
 * The model only gives rough boxes, so each part is tightened here by what it is: a wheel is the
 * circle in its box, fire is its warm bright pixels, lights are small bright spots, clouds and trees
 * are their box less any lettering on top of them.
 */
object CoverMotion {

    /** One thing that moves: [rule], its box in cover pixels ([x0], [y0] inclusive to [x1], [y1] exclusive). */
    data class Part(
        val rule: MotionRule,
        val x0: Int,
        val y0: Int,
        val x1: Int,
        val y1: Int,
        /** §18 speed (0 = the rule's usual). */
        val speed: Int = 0,
        /** §18 amount (0 = the rule's usual). */
        val amount: Int = 0,
        /** What it is, for the log ("front wheel"). */
        val what: String = "",
        /**
         * A box that must stay still (a person standing in rippling water, a statue): every moving
         * part leaves it, plus [STILL_MARGIN] px round it. [rule] means nothing then.
         */
        val still: Boolean = false,
    )

    /** Usual speed / amount per rule, in §18 units, when the model gives none. */
    fun usualSpeed(rule: MotionRule): Int = when (rule) {
        MotionRule.SPIN -> 16 // 1.6 turns/s
        MotionRule.SCROLL -> -38 // px/s, towards the left (the scene moves past)
        MotionRule.TWINKLE -> 7
        MotionRule.BLINK -> 10
        MotionRule.PULSE -> 6
        else -> 0
    }

    fun usualAmount(rule: MotionRule): Int = when (rule) {
        MotionRule.FLICKER -> 32 // 3.2 px
        MotionRule.RIPPLE -> 22
        MotionRule.DRIFT -> 50
        MotionRule.SWAY -> 30
        else -> 0
    }

    /**
     * The moving pixels of [parts] on the cover [argb] ([n] × [n], 0xAARRGGBB). Parts of one rule
     * become one region; lights, beacons, clouds and glows get a patch per separate spot.
     */
    fun regions(argb: IntArray, n: Int, parts: List<Part>): List<MotionRegion> {
        require(argb.size >= n * n) { "need $n × $n pixels" }
        val luma = IntArray(n * n) { lumaOf(argb[it]) }
        val byRule = LinkedHashMap<MotionRule, MutableList<Pair<Part, BooleanArray>>>()
        val taken = BooleanArray(n * n)
        for (raw in parts) { // still boxes first: no moving part may take their pixels
            if (!raw.still) continue
            val p = clip(raw.copy(x0 = raw.x0 - STILL_MARGIN, y0 = raw.y0 - STILL_MARGIN, x1 = raw.x1 + STILL_MARGIN, y1 = raw.y1 + STILL_MARGIN), n) ?: continue
            for (y in p.y0 until p.y1) for (x in p.x0 until p.x1) taken[y * n + x] = true
        }
        for (raw in parts) {
            if (raw.still) continue
            val p = clip(raw, n) ?: continue
            val mask = maskFor(p, argb, luma, n)
            for (i in mask.indices) { // a pixel moves one way only: the first part wins
                if (mask[i] && taken[i]) mask[i] = false
                if (mask[i]) taken[i] = true
            }
            if (mask.any { it }) byRule.getOrPut(p.rule) { mutableListOf() }.add(p to mask)
        }
        return byRule.map { (rule, list) ->
            val perSpot = rule in PER_SPOT
            val patches = ArrayList<MotionPatch>()
            for ((_, mask) in list) {
                if (perSpot) {
                    for (spot in spots(mask, n)) patches.add(MotionPatch.of(mask, n, spot[0], spot[1], spot[2] - spot[0], spot[3] - spot[1]))
                } else {
                    val b = bounds(mask, n) ?: continue
                    patches.add(MotionPatch.of(mask, n, b[0], b[1], b[2] - b[0], b[3] - b[1]))
                }
            }
            val first = list.first().first
            MotionRegion(
                rule,
                speed = if (first.speed != 0) first.speed else usualSpeed(rule),
                amount = if (first.amount != 0) first.amount else usualAmount(rule),
                patches = patches,
            )
        }.filter { it.patches.isNotEmpty() }
    }

    /**
     * Without the model: only the safe case, a dark cover with many small bright spots (a night
     * city's windows, stars), which twinkle. Anything else stays still.
     */
    fun fallback(argb: IntArray, n: Int): List<Part> {
        val luma = IntArray(n * n) { lumaOf(argb[it]) }
        val sorted = luma.copyOf().also { it.sort() }
        val median = sorted[sorted.size / 2]
        if (median > 70) return emptyList() // not a dark cover
        val bright = BooleanArray(n * n) { luma[it] > max(median + 70, 120) }
        val spots = spots(bright, n).filter { s -> (s[2] - s[0]) * (s[3] - s[1]) <= SMALL_SPOT }
        if (spots.size < 8) return emptyList()
        return listOf(Part(MotionRule.TWINKLE, 0, 0, n, n, what = "small lights"))
    }

    private val PER_SPOT = setOf(MotionRule.TWINKLE, MotionRule.BLINK, MotionRule.DRIFT, MotionRule.PULSE)
    /** Ripple keeps this far (px) from anything standing in the water, so its wobble never reaches it. */
    private const val RIPPLE_MARGIN = 4
    /** Px kept still round a still box, so a wobble next to it never pulls its edge. */
    const val STILL_MARGIN = 4
    private const val SMALL_SPOT = 64 // px of a spot's box: windows, stars
    private const val MAX_SPOT = 900 // bigger bright areas aren't lights

    private fun clip(p: Part, n: Int): Part? {
        val x0 = p.x0.coerceIn(0, n)
        val y0 = p.y0.coerceIn(0, n)
        val x1 = p.x1.coerceIn(0, n)
        val y1 = p.y1.coerceIn(0, n)
        if (x1 - x0 < 2 || y1 - y0 < 2) return null
        return p.copy(x0 = x0, y0 = y0, x1 = x1, y1 = y1)
    }

    private fun maskFor(p: Part, argb: IntArray, luma: IntArray, n: Int): BooleanArray {
        val m = BooleanArray(n * n)
        val w = p.x1 - p.x0
        val h = p.y1 - p.y0
        fun inBox(f: (Int, Int, Int) -> Boolean) {
            for (y in p.y0 until p.y1) for (x in p.x0 until p.x1) {
                val i = y * n + x
                if (f(x, y, i)) m[i] = true
            }
        }
        val med = median(luma, n, p)
        when (p.rule) {
            MotionRule.SPIN -> { // the circle in the middle of the box
                val r = min(w, h) / 2.0
                val cx = (p.x0 + p.x1) / 2.0
                val cy = (p.y0 + p.y1) / 2.0
                inBox { x, y, _ -> sq(x + 0.5 - cx) + sq(y + 0.5 - cy) <= r * r }
            }
            MotionRule.SCROLL -> { // the whole band, but only the rows the markings are on
                val rows = (p.y0 until p.y1).filter { y -> (p.x0 until p.x1).count { x -> abs(luma[y * n + x] - med) > 40 } >= 2 }
                if (rows.isEmpty()) return m
                for (y in rows.first()..rows.last()) for (x in p.x0 until p.x1) m[y * n + x] = true
            }
            MotionRule.FLICKER -> { // warm and bright: fire
                inBox { _, _, i ->
                    val c = argb[i]
                    val r = c shr 16 and 0xFF
                    val g = c shr 8 and 0xFF
                    val b = c and 0xFF
                    r >= 150 && r >= g && g >= b - 10 && r - b >= 60
                }
                grow(m, n, p, 1)
            }
            MotionRule.TWINKLE, MotionRule.BLINK -> { // small bright spots
                inBox { _, _, i -> luma[i] > max(med + 60, 110) }
                dropBig(m, n)
                if (p.rule == MotionRule.BLINK) keepBrightest(m, luma, n)
                grow(m, n, p, 1)
            }
            MotionRule.PULSE -> {
                inBox { _, _, i -> luma[i] > med + 30 }
                grow(m, n, p, 1)
            }
            MotionRule.RIPPLE -> { // the water, less what stands in it (a person, a post) and a margin round it
                inBox { _, _, _ -> true }
                dropLettering(m, luma, n, p, ring = RIPPLE_MARGIN)
            }
            MotionRule.DRIFT, MotionRule.SWAY -> { // the box, less lettering on top of it
                inBox { _, _, _ -> true }
                dropLettering(m, luma, n, p)
            }
        }
        return m
    }

    /** Pixels far brighter or darker than the box (text on a cloud) and a 1 px ring round them. */
    private fun dropLettering(m: BooleanArray, luma: IntArray, n: Int, p: Part, ring: Int = 1) {
        val vals = ArrayList<Int>()
        for (y in p.y0 until p.y1) for (x in p.x0 until p.x1) if (m[y * n + x]) vals.add(luma[y * n + x])
        if (vals.size < 16) return
        vals.sort()
        val med = vals[vals.size / 2]
        val mad = vals.map { abs(it - med) }.sorted()[vals.size / 2]
        val lim = max(50, 4 * mad)
        val odd = ArrayList<Int>()
        for (y in p.y0 until p.y1) for (x in p.x0 until p.x1) if (abs(luma[y * n + x] - med) > lim) odd.add(y * n + x)
        for (i in odd) {
            val ox = i % n
            val oy = i / n
            for (yy in max(0, oy - ring)..min(n - 1, oy + ring)) for (xx in max(0, ox - ring)..min(n - 1, ox + ring)) m[yy * n + xx] = false
        }
    }

    /** Takes out bright areas too big to be a light. */
    private fun dropBig(m: BooleanArray, n: Int) {
        for (s in spotsWithPixels(m, n)) if (s.size > MAX_SPOT) for (i in s) m[i] = false
    }

    /** Keeps only the brightest spot (one beacon). */
    private fun keepBrightest(m: BooleanArray, luma: IntArray, n: Int) {
        val all = spotsWithPixels(m, n)
        val best = all.maxByOrNull { s -> s.sumOf { luma[it] } } ?: return
        for (s in all) if (s !== best) for (i in s) m[i] = false
    }

    /** Grows the mask by [r] px, inside the part's box. */
    private fun grow(m: BooleanArray, n: Int, p: Part, r: Int) {
        val src = m.copyOf()
        for (y in p.y0 until p.y1) for (x in p.x0 until p.x1) {
            if (src[y * n + x]) continue
            var near = false
            for (yy in max(p.y0, y - r)..min(p.y1 - 1, y + r)) {
                for (xx in max(p.x0, x - r)..min(p.x1 - 1, x + r)) if (src[yy * n + xx]) near = true
            }
            if (near) m[y * n + x] = true
        }
    }

    /** Boxes ([x0, y0, x1, y1]) of the separate spots of [m] (4-connected). */
    fun spots(m: BooleanArray, n: Int): List<IntArray> = spotsWithPixels(m, n).map { s ->
        var x0 = n
        var y0 = n
        var x1 = 0
        var y1 = 0
        for (i in s) {
            x0 = min(x0, i % n)
            y0 = min(y0, i / n)
            x1 = max(x1, i % n + 1)
            y1 = max(y1, i / n + 1)
        }
        intArrayOf(x0, y0, x1, y1)
    }

    private fun spotsWithPixels(m: BooleanArray, n: Int): List<IntArray> {
        val seen = BooleanArray(m.size)
        val out = ArrayList<IntArray>()
        val stack = IntArray(m.size)
        for (start in m.indices) {
            if (!m[start] || seen[start]) continue
            var top = 0
            stack[top++] = start
            seen[start] = true
            val pts = ArrayList<Int>()
            while (top > 0) {
                val i = stack[--top]
                pts.add(i)
                val x = i % n
                val y = i / n
                if (x > 0 && m[i - 1] && !seen[i - 1]) { seen[i - 1] = true; stack[top++] = i - 1 }
                if (x < n - 1 && m[i + 1] && !seen[i + 1]) { seen[i + 1] = true; stack[top++] = i + 1 }
                if (y > 0 && m[i - n] && !seen[i - n]) { seen[i - n] = true; stack[top++] = i - n }
                if (y < n - 1 && m[i + n] && !seen[i + n]) { seen[i + n] = true; stack[top++] = i + n }
            }
            out.add(pts.toIntArray())
        }
        return out
    }

    private fun bounds(m: BooleanArray, n: Int): IntArray? {
        var x0 = n
        var y0 = n
        var x1 = 0
        var y1 = 0
        for (i in m.indices) if (m[i]) {
            x0 = min(x0, i % n)
            y0 = min(y0, i / n)
            x1 = max(x1, i % n + 1)
            y1 = max(y1, i / n + 1)
        }
        return if (x1 > x0) intArrayOf(x0, y0, x1, y1) else null
    }

    private fun median(luma: IntArray, n: Int, p: Part): Int {
        val v = IntArray((p.x1 - p.x0) * (p.y1 - p.y0))
        var k = 0
        for (y in p.y0 until p.y1) for (x in p.x0 until p.x1) v[k++] = luma[y * n + x]
        v.sort()
        return v[v.size / 2]
    }

    fun lumaOf(c: Int): Int = ((c shr 16 and 0xFF) * 2 + (c shr 8 and 0xFF) * 5 + (c and 0xFF)) shr 3

    private fun sq(v: Double) = v * v

    /** Cover pixels from the model's 0–1000 box. */
    fun scaleBox(v: Int, n: Int): Int = (v.coerceIn(0, 1000) * n / 1000.0).roundToInt()
}
