package com.havi.musiclink.ui.widget

import com.havi.musiclink.core.model.DisplayMode
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeWidgetMathTest {

    @Test
    fun modesSitLeftToRightAsInTheRender() {
        assertEquals(0, ModeWidgetMath.slotOf(DisplayMode.LYRICS))
        assertEquals(1, ModeWidgetMath.slotOf(DisplayMode.EYES))
        assertEquals(2, ModeWidgetMath.slotOf(DisplayMode.NOW_PLAYING))
        for (slot in 0 until ModeWidgetMath.SLOTS) assertEquals(slot, ModeWidgetMath.slotOf(ModeWidgetMath.modeAt(slot)))
    }

    @Test
    fun aTwoModeDisplayShowsAlbumThenPicture() {
        val two = ModeWidgetMath.orderFor(twoModes = true)
        assertEquals(listOf(DisplayMode.NOW_PLAYING, DisplayMode.PICTURE), two)
        assertEquals(ModeWidgetMath.ORDER, ModeWidgetMath.orderFor(twoModes = false))
        assertEquals(1, ModeWidgetMath.slotOf(DisplayMode.PICTURE, two))
        for (slot in two.indices) assertEquals(slot, ModeWidgetMath.slotOf(ModeWidgetMath.modeAt(slot, two), two))
        // Two buttons share the track: each slot is half of it.
        val g = ModeWidgetMath.geometry(SizeDp(180f, 84f), two.size)
        assertEquals(g.track.width / 2f, g.slot, 0.01f)
    }

    @Test
    fun theLyricsTimingRowOnlyJoinsATwoRowWidget() {
        // The approved 2x1 glass never gives up room for it.
        assertFalse(ModeWidgetMath.hasTimingRow(SizeDp(180f, 84f)))
        assertFalse(ModeWidgetMath.hasTimingRow(SizeDp(250f, 100f)))
        assertTrue(ModeWidgetMath.hasTimingRow(SizeDp(180f, 160f)))
        val glass = ModeWidgetMath.glassCell(SizeDp(180f, 160f), timingRow = true)
        assertEquals(160f - ModeWidgetMath.TIMING_ROW_DP, glass.height, 0.01f)
        assertEquals(SizeDp(180f, 84f), ModeWidgetMath.glassCell(SizeDp(180f, 84f), timingRow = false))
    }

    @Test
    fun aTallCellKeepsTheRendersProportions() {
        val size = ModeWidgetMath.bitmapSizeDp(SizeDp(180f, 120f))
        assertEquals(180f, size.width, 0.01f)
        assertEquals(84f, size.height, 0.01f)
        // A short, wide cell keeps its own height.
        assertEquals(70f, ModeWidgetMath.bitmapSizeDp(SizeDp(200f, 70f)).height, 0.01f)
    }

    @Test
    fun theDesignSizeMatchesTheRender() {
        val g = ModeWidgetMath.geometry(SizeDp(180f, 84f))
        assertEquals(8f, g.track.left - g.panel.left, 0.01f)
        assertEquals(28f, g.panelRadius, 0.01f)
        assertEquals(22f, g.trackRadius, 0.01f)
        assertEquals(g.track.width / 3f, g.slot, 0.01f)
        assertEquals(g.slot - 6f, g.lensWidth, 0.01f)
        // Icon + gap + label fit inside the lens.
        val column = ModeWidgetMath.ICON_DP + ModeWidgetMath.ICON_GAP_DP + ModeWidgetMath.LABEL_DP * ModeWidgetMath.LABEL_LINE
        assertTrue(column < g.lensHeight - 8f)
    }

    @Test
    fun aRestingLensIsCentredOnItsSlot() {
        val g = ModeWidgetMath.geometry(SizeDp(180f, 84f))
        for (slot in 0 until 3) {
            val box = ModeWidgetMath.lensBox(g, LensState(slot.toFloat()))
            val slotCenter = g.track.left + (slot + 0.5f) * g.slot
            assertEquals(slotCenter, (box.left + box.right) / 2f, 0.01f)
            assertEquals(g.lensWidth, box.width, 0.01f)
            assertEquals(g.lensHeight, box.height, 0.01f)
        }
    }

    @Test
    fun aMovingLensStretchesAndStaysInTheTrack() {
        val g = ModeWidgetMath.geometry(SizeDp(180f, 84f))
        val fast = ModeWidgetMath.lensBox(g, LensState(2.3f, velocity = 0.5f))
        assertEquals(g.lensWidth * 1.32f, fast.width, 0.01f)
        assertEquals(g.lensHeight * 0.86f, fast.height, 0.01f)
        assertTrue(fast.right <= g.track.right - ModeWidgetMath.LENS_GAP_DP + 0.01f)
        val back = ModeWidgetMath.lensBox(g, LensState(-0.4f, velocity = -0.5f))
        assertTrue(back.left >= g.track.left + ModeWidgetMath.LENS_GAP_DP - 0.01f)
    }

    @Test
    fun aSlideOvershootsAndLands() {
        val frames = ModeWidgetMath.slide(LensState(0f), 1)
        assertTrue(frames.size in 6..ModeWidgetMath.MAX_FRAMES)
        // Moves towards the target, overshoots a little (the bounce), never runs away.
        assertTrue(frames.first().position > 0f)
        assertTrue(frames.any { it.position > 1.05f })
        assertTrue(frames.all { it.position < 1.3f })
        // Fastest in the middle: the lens is stretched widest there.
        assertTrue(frames.any { ModeWidgetMath.stretch(it.velocity).first > 1.25f })
        // A slide to where the lens already is has no frames.
        assertTrue(ModeWidgetMath.slide(LensState(2f), 2).isEmpty())
    }

    @Test
    fun aSlideCanStartMidFlight() {
        val frames = ModeWidgetMath.slide(LensState(0.6f, velocity = 0.15f), 0)
        val last = frames.last()
        assertTrue(abs(last.position) < 0.3f)
    }
}
