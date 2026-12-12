package com.havi.musiclink.ui.widget

import com.havi.musiclink.core.model.DisplayMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A rectangle in dp. */
internal data class BoxDp(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerY: Float get() = (top + bottom) / 2f
}

/** Where the lens is (in slots: 0 = Lyrics, 1 = Eyes, 2 = Album) and how fast it moves. */
internal data class LensState(val position: Float, val velocity: Float = 0f)

/** The mode widget's panel, track and lens geometry at one widget size, in dp. */
internal data class ModeGeometry(
    val width: Float,
    val height: Float,
    val panel: BoxDp,
    val panelRadius: Float,
    val track: BoxDp,
    val trackRadius: Float,
    /** One third of the track: each mode's slot. */
    val slot: Float,
    val lensWidth: Float,
    val lensHeight: Float,
    val lensRadius: Float,
)

/**
 * The pure maths of the "Display Mode" widget (the approved render, mode-widget/design-render.html):
 * its geometry, which slot each mode sits in, and the lens's spring. No Android types, so it runs
 * in JVM unit tests (ModeWidgetMathTest).
 */
internal object ModeWidgetMath {

    /** Left to right, as the render has them. Album is the now playing (cover) screen. */
    val ORDER: List<DisplayMode> = listOf(DisplayMode.LYRICS, DisplayMode.EYES, DisplayMode.NOW_PLAYING)

    const val SLOTS = 3

    /** v1.9 two-mode displays (INFO features2 bit3): only Album and Picture, in two halves. */
    val TWO_ORDER: List<DisplayMode> = listOf(DisplayMode.NOW_PLAYING, DisplayMode.PICTURE)

    fun orderFor(twoModes: Boolean): List<DisplayMode> = if (twoModes) TWO_ORDER else ORDER

    /** The render's widget: 180 × 84 dp, two icons wide on a Pixel medium grid. */
    const val DESIGN_WIDTH_DP = 180f
    const val DESIGN_HEIGHT_DP = 84f

    /** `.pnl` padding and corners, `.trk` corners, the lens's 3 dp gap to the track. */
    const val PANEL_PADDING_DP = 8f
    const val PANEL_RADIUS_DP = 28f
    const val TRACK_RADIUS_DP = 22f
    const val LENS_GAP_DP = 3f

    /** Room inside the bitmap for the panel's small shadow. */
    const val EDGE_SIDE_DP = 1.5f
    const val EDGE_TOP_DP = 1f
    const val EDGE_BOTTOM_DP = 2.5f

    /** Icon 21 dp, a 3 dp gap, an 8 dp label (line height 1.1). */
    const val ICON_DP = 21f
    const val ICON_GAP_DP = 3f
    const val LABEL_DP = 8f
    const val LABEL_LINE = 1.1f

    // The render's spring, per 60 Hz frame (`tick()`): v += (t − x) × 0.11; v ×= 0.74; x += v.
    const val SPRING_PULL = 0.11f
    const val SPRING_DAMPING = 0.74f
    /** At full speed the lens is 32 % wider and 14 % flatter (`draw()`); full speed = 0.18 slot a frame. */
    const val STRETCH_X = 0.32f
    const val STRETCH_Y = 0.14f
    const val FULL_SPEED = 0.18f

    /** Sim steps per frame sent to the launcher (60 Hz sim, ~30 fps on screen). */
    const val STEPS_PER_FRAME = 2
    const val MAX_FRAMES = 16
    /** Close enough to call it landed: the last frames are sub-pixel wiggles. */
    const val LANDED = 0.03f

    fun slotOf(mode: DisplayMode, order: List<DisplayMode> = ORDER): Int = order.indexOf(mode).coerceAtLeast(0)

    fun modeAt(slot: Int, order: List<DisplayMode> = ORDER): DisplayMode = order[slot.coerceIn(0, order.size - 1)]

    /**
     * The bitmap's size for a widget cell of [cell]: the full width, and the render's height
     * ratio (84 / 180) when the cell is taller than that, so a tall cell doesn't get a blob.
     */
    fun bitmapSizeDp(cell: SizeDp): SizeDp {
        val width = max(cell.width, 96f)
        val height = min(max(cell.height, 48f), width * DESIGN_HEIGHT_DP / DESIGN_WIDTH_DP)
        return SizeDp(width, height)
    }

    /** The lyrics timing row under the glass (widget_mode_timing.xml: 40 dp + 4 dp gap). */
    const val TIMING_ROW_DP = 44f

    /**
     * True when a widget of [cell] has room under the glass for the lyrics timing row: stretched
     * to two rows. The approved 2x1 glass stays exactly as it was.
     */
    fun hasTimingRow(cell: SizeDp): Boolean = cell.height - TIMING_ROW_DP >= MIN_GLASS_WITH_TIMING_DP

    /** The glass keeps at least this much height when the timing row joins it (one row is ~70-100 dp). */
    const val MIN_GLASS_WITH_TIMING_DP = 68f

    /** The glass's room when the timing row takes the bottom [TIMING_ROW_DP]. */
    fun glassCell(cell: SizeDp, timingRow: Boolean): SizeDp =
        if (timingRow) SizeDp(cell.width, cell.height - TIMING_ROW_DP) else cell

    fun geometry(size: SizeDp, slots: Int = SLOTS): ModeGeometry {
        val panel = BoxDp(EDGE_SIDE_DP, EDGE_TOP_DP, size.width - EDGE_SIDE_DP, size.height - EDGE_BOTTOM_DP)
        // A short widget squeezes the padding a little rather than the icons.
        val padding = min(PANEL_PADDING_DP, max(4f, (panel.height - 52f) / 2f))
        val track = BoxDp(panel.left + padding, panel.top + padding, panel.right - padding, panel.bottom - padding)
        val slot = track.width / slots
        val lensWidth = max(8f, slot - 2 * LENS_GAP_DP)
        val lensHeight = max(8f, track.height - 2 * LENS_GAP_DP)
        return ModeGeometry(
            width = size.width,
            height = size.height,
            panel = panel,
            panelRadius = min(PANEL_RADIUS_DP, panel.height / 2f),
            track = track,
            trackRadius = min(TRACK_RADIUS_DP, track.height / 2f),
            slot = slot,
            lensWidth = lensWidth,
            lensHeight = lensHeight,
            lensRadius = min(TRACK_RADIUS_DP, min(lensWidth, lensHeight) / 2f),
        )
    }

    /** Horizontal and vertical stretch at [velocity] (slots per 60 Hz frame). */
    fun stretch(velocity: Float): Pair<Float, Float> {
        val k = min(abs(velocity) / FULL_SPEED, 1f)
        return (1f + STRETCH_X * k) to (1f - STRETCH_Y * k)
    }

    /**
     * The lens's box for [state]. It may overshoot its slot (the spring's bounce) but never leaves
     * the track's rounded ends.
     */
    fun lensBox(g: ModeGeometry, state: LensState): BoxDp {
        val (sx, sy) = stretch(state.velocity)
        val w = g.lensWidth * sx
        val h = g.lensHeight * sy
        val minCenter = g.track.left + LENS_GAP_DP + w / 2f
        val maxCenter = g.track.right - LENS_GAP_DP - w / 2f
        val center = (g.track.left + (state.position + 0.5f) * g.slot).coerceIn(minCenter, max(minCenter, maxCenter))
        val top = g.track.centerY - h / 2f
        return BoxDp(center - w / 2f, top, center + w / 2f, top + h)
    }

    /** One 60 Hz step of the spring towards [target]. */
    fun step(state: LensState, target: Float): LensState {
        var v = state.velocity + (target - state.position) * SPRING_PULL
        v *= SPRING_DAMPING
        return LensState(state.position + v, v)
    }

    fun landed(state: LensState, target: Float): Boolean =
        abs(target - state.position) < LANDED && abs(state.velocity) < LANDED

    /**
     * The frames of a slide from [from] to slot [target]: every [STEPS_PER_FRAME]th spring step,
     * until it has landed (the caller then draws the settled lens) or [MAX_FRAMES].
     */
    fun slide(from: LensState, target: Int): List<LensState> {
        val goal = target.toFloat()
        val frames = ArrayList<LensState>(MAX_FRAMES)
        var state = from
        while (frames.size < MAX_FRAMES) {
            repeat(STEPS_PER_FRAME) { state = step(state, goal) }
            if (landed(state, goal)) break
            frames.add(state)
        }
        return frames
    }
}
