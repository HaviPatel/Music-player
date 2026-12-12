package com.havi.musiclink.core.protocol

/** §18 COVER_MOTION: how a part of the cover moves. */
enum class MotionRule(val wire: Int, val word: String) {
    /** Turns round the patch's centre (wheels, records): speed = turns/s × 10. */
    SPIN(1, "spin"),

    /** Slides sideways, wrapping inside the patch (road lines): speed = px/s. */
    SCROLL(2, "scroll"),

    /** Licks upwards and shimmers inside the mask (fire): amount = px × 10. */
    FLICKER(3, "flicker"),

    /** Each patch dims and brightens on its own (windows, stars): speed = twinkles/s × 10. */
    TWINKLE(4, "twinkle"),

    /** Flashes on and off (a beacon): speed = blinks/s × 10. */
    BLINK(5, "blink"),

    /** Sideways wave, stronger lower down, bright pixels glint (water): amount = px × 10. */
    RIPPLE(6, "ripple"),

    /** Slow sideways drift (clouds, smoke): amount = px × 10. */
    DRIFT(7, "drift"),

    /** Bends from a still bottom (trees, grass): amount = px × 10 at the top. */
    SWAY(8, "sway"),

    /** Brightness swells (a glow, neon): speed = swells/s × 10. */
    PULSE(9, "pulse");

    companion object {
        fun ofWord(word: String): MotionRule? = entries.firstOrNull { it.word == word.trim().lowercase() }
    }
}

/**
 * A box of the cover ([x], [y], [w] × [h] in the cover's own pixels) and which of its pixels move:
 * [runs] alternate out, in, out, … row by row over the box, starting with "out"; empty = all of it.
 */
class MotionPatch(val x: Int, val y: Int, val w: Int, val h: Int, val runs: IntArray = IntArray(0)) {
    /** Bytes on the wire. */
    val size: Int get() = 6 + runs.size

    companion object {
        /** The patch for the pixels of [mask] (row-major, [stride] wide) that are set inside the box. */
        fun of(mask: BooleanArray, stride: Int, x: Int, y: Int, w: Int, h: Int): MotionPatch {
            val runs = ArrayList<Int>()
            var cur = false
            var n = 0
            var all = true
            for (yy in y until y + h) for (xx in x until x + w) {
                val v = mask[yy * stride + xx]
                if (!v) all = false
                if (v == cur) {
                    n++
                } else {
                    runs.add(n)
                    cur = v
                    n = 1
                }
            }
            if (all) return MotionPatch(x, y, w, h)
            if (cur) runs.add(n) // (a last "out" run is implied)
            val split = ArrayList<Int>(runs.size)
            for (r in runs) { // over 255: split with 0-length runs of the other kind
                var left = r
                while (left > 255) {
                    split.add(255)
                    split.add(0)
                    left -= 255
                }
                split.add(left)
            }
            return MotionPatch(x, y, w, h, split.toIntArray())
        }
    }
}

/** A part of the cover: its [rule], `speed` / `amount` as §18 scales them (0 = the rule's usual), and its patches. */
class MotionRegion(val rule: MotionRule, val speed: Int, val amount: Int, val patches: List<MotionPatch>) {
    val size: Int get() = 4 + patches.sumOf { it.size }
}

object CoverMotionFrames {
    const val MAX_REGIONS = 8
    const val MAX_PATCHES = 160
    private const val HEADER = 11

    /**
     * The COVER_MOTION frame, made to fit [Protocol.MAX_FRAME_BYTES] and the §18.1 limits: patches
     * come off the biggest part until it fits. No regions (or none left): "keep the cover still".
     */
    fun encode(trackId: Long, artCrc: Long, size: Int, regions: List<MotionRegion>): ByteArray {
        val parts = regions.filter { it.patches.isNotEmpty() }.take(MAX_REGIONS)
            .map { it.patches.toMutableList() to it }.toMutableList()
        fun patchCount() = parts.sumOf { it.first.size }
        fun bytes() = HEADER + parts.sumOf { (ps, _) -> 4 + ps.sumOf { it.size } }
        while (parts.isNotEmpty() && (bytes() > Protocol.MAX_FRAME_BYTES || patchCount() > MAX_PATCHES)) {
            val big = parts.maxBy { (ps, _) -> ps.sumOf { it.size } }
            big.first.removeAt(big.first.lastIndex)
            parts.removeAll { it.first.isEmpty() }
        }
        val fitted = parts.map { (ps, r) -> MotionRegion(r.rule, r.speed, r.amount, ps) }
        return PhoneFrames.coverMotion(trackId, artCrc, size, fitted)
    }
}
