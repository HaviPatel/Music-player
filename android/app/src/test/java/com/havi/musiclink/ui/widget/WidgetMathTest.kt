package com.havi.musiclink.ui.widget

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetMathTest {

    private val us = Locale.US

    // ---- time --------------------------------------------------------------------------------

    @Test
    fun elapsedMatchesChronometerShape() {
        assertEquals("00:00", WidgetMath.formatElapsed(0, us))
        assertEquals("00:07", WidgetMath.formatElapsed(7, us))
        assertEquals("01:24", WidgetMath.formatElapsed(84, us))
        assertEquals("59:59", WidgetMath.formatElapsed(3_599, us))
        assertEquals("1:00:00", WidgetMath.formatElapsed(3_600, us))
        assertEquals("1:02:03", WidgetMath.formatElapsed(3_723, us))
        assertEquals("00:00", WidgetMath.formatElapsed(-5, us))
    }

    @Test
    fun elapsedAndRemainingTruncateLikeChronometers() {
        // 1:24.9 into a 3:22.3 track: 84 s elapsed, 117.4 s → 117 s left.
        assertEquals("01:24", WidgetMath.elapsedText(84_900, us))
        assertEquals("−01:57", WidgetMath.remainingText(84_900, 202_300, us))
        assertEquals("−00:00", WidgetMath.remainingText(250_000, 202_300, us))
        assertEquals("00:00", WidgetMath.elapsedText(-300, us))
    }

    @Test
    fun chronometerBasesShowPositionAndTimeLeft() {
        val now = 1_000_000L
        val bases = WidgetMath.chronometerBases(now, positionMs = 84_000, durationMs = 202_000)
        // Counting up shows now − base; counting down shows base − now.
        assertEquals(84_000L, now - bases.elapsedBase)
        assertEquals(118_000L, bases.remainingBase - now)
        // Five seconds later both have moved by five seconds.
        val later = now + 5_000
        assertEquals(89_000L, later - bases.elapsedBase)
        assertEquals(113_000L, bases.remainingBase - later)
        // Past the end, the countdown base doesn't go behind "now".
        val ended = WidgetMath.chronometerBases(now, positionMs = 210_000, durationMs = 202_000)
        assertEquals(now, ended.remainingBase)
    }

    @Test
    fun clocksRunOnlyWhilePlayingAKnownLengthTrack() {
        assertTrue(WidgetMath.clocksRun(isPlaying = true, positionMs = 10_000, durationMs = 200_000))
        assertFalse(WidgetMath.clocksRun(isPlaying = false, positionMs = 10_000, durationMs = 200_000))
        assertFalse(WidgetMath.clocksRun(isPlaying = true, positionMs = 10_000, durationMs = 0))
        assertFalse(WidgetMath.clocksRun(isPlaying = true, positionMs = 200_000, durationMs = 200_000))
    }

    // ---- progress ----------------------------------------------------------------------------

    @Test
    fun progressIsPerMilleAndClamped() {
        assertEquals(0, WidgetMath.progress(0, 200_000))
        assertEquals(420, WidgetMath.progress(84_000, 200_000))
        assertEquals(1000, WidgetMath.progress(200_000, 200_000))
        assertEquals(1000, WidgetMath.progress(260_000, 200_000))
        assertEquals(0, WidgetMath.progress(-1_000, 200_000))
        assertEquals(0, WidgetMath.progress(84_000, 0))
        assertEquals(0, WidgetMath.progress(84_000, -1))
        // Long tracks don't overflow.
        assertEquals(500, WidgetMath.progress(18_000_000_000L, 36_000_000_000L))
    }

    // ---- light / dark content ---------------------------------------------------------------

    @Test
    fun hintsDecideWhenAvailable() {
        assertTrue(WidgetMath.prefersDarkContent(WidgetMath.HINT_SUPPORTS_DARK_TEXT, null))
        // HINT_SUPPORTS_DARK_THEME (2) and HINT_FROM_BITMAP (4) alone don't mean dark text.
        assertFalse(WidgetMath.prefersDarkContent(2 or 4, null))
        assertTrue(WidgetMath.prefersDarkContent(1 or 4, null))
        // Hints win over a bright main colour.
        assertFalse(WidgetMath.prefersDarkContent(0, 0.95f))
    }

    @Test
    fun luminanceDecidesWithoutHints() {
        assertTrue(WidgetMath.prefersDarkContent(null, 0.9f))
        assertTrue(WidgetMath.prefersDarkContent(null, WidgetMath.LIGHT_WALLPAPER_LUMINANCE))
        assertFalse(WidgetMath.prefersDarkContent(null, 0.3f))
        assertFalse(WidgetMath.prefersDarkContent(null, null))
    }

    // ---- sizes -------------------------------------------------------------------------------

    @Test
    fun widgetSizeFollowsOrientation() {
        val fallback = SizeDp(360f, 184f)
        assertEquals(SizeDp(320f, 200f), WidgetMath.widgetSizeDp(320, 150, 420, 200, portrait = true, fallback = fallback))
        assertEquals(SizeDp(420f, 150f), WidgetMath.widgetSizeDp(320, 150, 420, 200, portrait = false, fallback = fallback))
        assertEquals(fallback, WidgetMath.widgetSizeDp(0, 0, 0, 0, portrait = true, fallback = fallback))
        assertEquals(SizeDp(320f, 184f), WidgetMath.widgetSizeDp(320, 0, 420, 0, portrait = true, fallback = fallback))
    }

    @Test
    fun prismCoverScalesWithHeightAndRespectsTheColumn() {
        // The design: 420 × 184 → 152 dp.
        assertEquals(152f, WidgetMath.prismCoverDp(420f, 184f), 0.001f)
        // Taller → bigger, as long as the text column keeps 160 dp.
        assertEquals(188f, WidgetMath.prismCoverDp(420f, 220f), 0.001f)
        assertEquals(212f, WidgetMath.prismCoverDp(420f, 300f), 0.001f)
        // Narrow → limited by width.
        assertEquals(112f, WidgetMath.prismCoverDp(320f, 184f), 0.001f)
        // Clamped at both ends.
        assertEquals(WidgetMath.PRISM_COVER_MIN_DP, WidgetMath.prismCoverDp(250f, 100f), 0.001f)
        assertEquals(WidgetMath.PRISM_COVER_MAX_DP, WidgetMath.prismCoverDp(800f, 600f), 0.001f)
    }

    @Test
    fun dropletKeepsTheDesignPill() {
        assertEquals(56f, WidgetMath.dropletCoverDp(76f), 0.001f)
        assertEquals(56f, WidgetMath.dropletCoverDp(110f), 0.001f) // a tall cell doesn't fatten the pill
        assertEquals(50f, WidgetMath.dropletCoverDp(70f), 0.001f)
        assertEquals(WidgetMath.DROPLET_COVER_MIN_DP, WidgetMath.dropletCoverDp(40f), 0.001f)
        assertEquals(76f, WidgetMath.dropletPillHeightDp(56f), 0.001f)
        // The controls (52 dp with the capsule's margin) set a floor.
        assertEquals(72f, WidgetMath.dropletPillHeightDp(48f), 0.001f)
    }

    @Test
    fun centeredTop() {
        assertEquals(16f, WidgetMath.centeredTopDp(184f, 16f, 152f), 0.001f)
        assertEquals(30f, WidgetMath.centeredTopDp(212f, 16f, 152f), 0.001f)
        assertEquals(10f, WidgetMath.centeredTopDp(76f, 10f, 56f), 0.001f)
        assertEquals(12f, WidgetMath.centeredTopDp(72f, 10f, 48f), 0.001f)
        // Never above the padding.
        assertEquals(16f, WidgetMath.centeredTopDp(100f, 16f, 152f), 0.001f)
    }

    // ---- text size and detail ----------------------------------------------------------------

    @Test
    fun fontScaleIsCapped() {
        assertEquals(1f, WidgetMath.cappedFontScale(1f), 0f)
        assertEquals(0.85f, WidgetMath.cappedFontScale(0.85f), 0f)
        assertEquals(WidgetMath.MAX_FONT_SCALE, WidgetMath.cappedFontScale(2f), 0f)
        assertEquals(1f, WidgetMath.cappedFontScale(0f), 0f)
        assertEquals(1f, WidgetMath.cappedFontScale(Float.NaN), 0f)
    }

    @Test
    fun prismDropsClocksThenArtistWhenShort() {
        // The default 4x2 (184 dp → 152 dp column) fits everything, even at the capped text size.
        assertEquals(WidgetMath.PrismDetail.FULL, WidgetMath.prismDetail(152f, 1f))
        assertEquals(WidgetMath.PrismDetail.FULL, WidgetMath.prismDetail(152f, WidgetMath.MAX_FONT_SCALE))
        assertEquals(WidgetMath.PrismDetail.NO_TIMES, WidgetMath.prismDetail(120f, 1f))
        assertEquals(WidgetMath.PrismDetail.MINIMAL, WidgetMath.prismDetail(100f, 1f))
        // Bigger text needs more room for the same detail.
        assertEquals(WidgetMath.PrismDetail.NO_TIMES, WidgetMath.prismDetail(130f, WidgetMath.MAX_FONT_SCALE))
    }

    // ---- bitmaps -----------------------------------------------------------------------------

    @Test
    fun bitmapBudget() {
        // 1.5 × 1080 × 2340 × 4 bytes.
        assertEquals(15_163_200L, WidgetMath.bitmapBudgetBytes(1080, 2340))
    }

    @Test
    fun glassShrinksOnlyWhenOverBudget() {
        val budget = WidgetMath.bitmapBudgetBytes(1080, 2340)
        assertEquals(1f, WidgetMath.glassScale(1260, 552, otherBytes = 1_000_000, budgetBytes = budget), 0f)
        // A huge glass is scaled so that it fits 80 % of the budget with the rest.
        val scale = WidgetMath.glassScale(4000, 3000, otherBytes = 1_000_000, budgetBytes = budget)
        assertTrue(scale < 1f)
        val glassBytes = (4000 * scale).toLong() * (3000 * scale).toLong() * 4
        assertTrue(glassBytes + 1_000_000 <= budget * 0.8 + 1)
        // Never below a quarter.
        assertEquals(0.25f, WidgetMath.glassScale(4000, 3000, otherBytes = budget, budgetBytes = budget), 0f)
    }

    @Test
    fun halvingSteps() {
        assertEquals(2, WidgetMath.halvingSteps(3000, 456)) // 3000 → 1500 → 750, then 750 → 456
        assertEquals(0, WidgetMath.halvingSteps(600, 456))
        assertEquals(1, WidgetMath.halvingSteps(912, 456))
        assertEquals(0, WidgetMath.halvingSteps(300, 456)) // upscale: no halving
        assertEquals(0, WidgetMath.halvingSteps(300, 0))
    }

    // ---- text --------------------------------------------------------------------------------

    @Test
    fun playerMark() {
        val apple = "com.apple.android.music"
        assertEquals("Music", WidgetMath.playerMark(apple, "Apple Music", apple, "Music"))
        assertEquals("Spotify", WidgetMath.playerMark("com.spotify.music", "Spotify", apple, "Music"))
        assertEquals("Music", WidgetMath.playerMark("com.example.player", "  ", apple, "Music"))
        assertEquals("Music", WidgetMath.playerMark(null, null, apple, "Music"))
    }
}
