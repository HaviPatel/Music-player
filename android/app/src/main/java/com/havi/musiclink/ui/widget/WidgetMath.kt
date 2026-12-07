package com.havi.musiclink.ui.widget

import java.util.Locale
import kotlin.math.sqrt

/** A widget's size in dp. */
internal data class SizeDp(val width: Float, val height: Float)

/** [android.widget.Chronometer] bases (in `SystemClock.elapsedRealtime()` time) for the two clocks. */
internal data class ChronometerBases(val elapsedBase: Long, val remainingBase: Long)

/**
 * The pure maths and formatting behind the home-screen widgets: no Android types, so it runs in
 * JVM unit tests (WidgetMathTest).
 */
internal object WidgetMath {

    /** `WallpaperColors.HINT_SUPPORTS_DARK_TEXT` (API 27), mirrored to keep this file JVM-pure. */
    const val HINT_SUPPORTS_DARK_TEXT = 1

    /**
     * Without colour hints (Android 8.1–11), a wallpaper whose main colour is at least this bright
     * (relative luminance, 0–1) gets dark content.
     */
    const val LIGHT_WALLPAPER_LUMINANCE = 0.6f

    /** ProgressBar max; the layouts declare the same. */
    const val PROGRESS_MAX = 1000

    /** U+2212 MINUS SIGN, which lines up with the digits (Apple uses it for remaining time). */
    const val MINUS = "−"

    // Prism (4x2) geometry, matching widget_prism.xml.
    const val PRISM_PADDING_DP = 16f
    const val PRISM_GAP_DP = 16f
    /** Narrowest the text/controls column may get: the controls row needs 48 + 62 + 48 dp. */
    const val PRISM_SIDE_MIN_DP = 160f
    const val PRISM_COVER_MIN_DP = 72f
    const val PRISM_COVER_MAX_DP = 220f
    /** 18 dp corners on the design's 152 dp cover; scaled with the cover. */
    const val PRISM_COVER_RADIUS_RATIO = 18f / 152f

    // Droplet (4x1) geometry, matching widget_droplet.xml.
    const val DROPLET_PADDING_DP = 10f
    const val DROPLET_COVER_MIN_DP = 44f
    const val DROPLET_COVER_MAX_DP = 56f
    /** The tallest control: the 48 dp capsule plus its 2 dp shadow margin on both sides. */
    const val DROPLET_CONTROL_DP = 52f
    /** 14 dp corners on the design's 56 dp cover. */
    const val DROPLET_COVER_RADIUS_RATIO = 14f / 56f

    // ---------------------------------------------------------------------------------------
    // Time
    // ---------------------------------------------------------------------------------------

    /**
     * "01:24" or "1:02:03": the same shape [android.widget.Chronometer] uses (it formats with
     * `DateUtils.formatElapsedTime`), so the static text shown while paused doesn't change shape
     * when playback resumes and the live clocks take over.
     */
    fun formatElapsed(totalSeconds: Long, locale: Locale = Locale.getDefault()): String {
        val seconds = totalSeconds.coerceAtLeast(0)
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val secs = seconds % 60
        return if (hours > 0) {
            String.format(locale, "%d:%02d:%02d", hours, minutes, secs)
        } else {
            String.format(locale, "%02d:%02d", minutes, secs)
        }
    }

    /** Elapsed time, truncated to whole seconds like a counting-up Chronometer. */
    fun elapsedText(positionMs: Long, locale: Locale = Locale.getDefault()): String =
        formatElapsed(positionMs.coerceAtLeast(0) / 1000, locale)

    /** "−01:58": remaining time, truncated like a counting-down Chronometer. */
    fun remainingText(positionMs: Long, durationMs: Long, locale: Locale = Locale.getDefault()): String =
        MINUS + formatElapsed(remainingMs(positionMs, durationMs) / 1000, locale)

    fun remainingMs(positionMs: Long, durationMs: Long): Long =
        (durationMs - positionMs.coerceAtLeast(0)).coerceAtLeast(0)

    /**
     * Bases that make two Chronometers show [positionMs] (counting up) and the time left (counting
     * down) at [nowElapsedRealtime], and keep ticking on their own afterwards.
     */
    fun chronometerBases(nowElapsedRealtime: Long, positionMs: Long, durationMs: Long): ChronometerBases =
        ChronometerBases(
            elapsedBase = nowElapsedRealtime - positionMs.coerceAtLeast(0),
            remainingBase = nowElapsedRealtime + remainingMs(positionMs, durationMs),
        )

    /** Live clocks only make sense while playing a track of known length that hasn't ended. */
    fun clocksRun(isPlaying: Boolean, positionMs: Long, durationMs: Long): Boolean =
        isPlaying && durationMs > 0 && positionMs < durationMs

    // ---------------------------------------------------------------------------------------
    // Progress
    // ---------------------------------------------------------------------------------------

    /** Progress on a 0..[PROGRESS_MAX] scale; 0 when the length is unknown. */
    fun progress(positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0) return 0
        val clamped = positionMs.coerceIn(0, durationMs)
        return (clamped * PROGRESS_MAX / durationMs).toInt()
    }

    // ---------------------------------------------------------------------------------------
    // Light or dark content
    // ---------------------------------------------------------------------------------------

    /**
     * Dark text and glyphs on light wallpapers, like Apple's widgets. [colorHints] are
     * `WallpaperColors.getColorHints()` (Android 12+); without them, the wallpaper's main colour
     * decides. No information at all: white content (it has a shadow, so it reads everywhere).
     */
    fun prefersDarkContent(colorHints: Int?, primaryLuminance: Float?): Boolean = when {
        colorHints != null -> colorHints and HINT_SUPPORTS_DARK_TEXT != 0
        primaryLuminance != null -> primaryLuminance >= LIGHT_WALLPAPER_LUMINANCE
        else -> false
    }

    // ---------------------------------------------------------------------------------------
    // Sizes
    // ---------------------------------------------------------------------------------------

    /**
     * The widget's current size from AppWidgetManager options: in portrait the width is the
     * minimum and the height the maximum, in landscape the other way round. Missing values (0)
     * fall back to [fallback].
     */
    fun widgetSizeDp(
        minWidth: Int,
        minHeight: Int,
        maxWidth: Int,
        maxHeight: Int,
        portrait: Boolean,
        fallback: SizeDp,
    ): SizeDp {
        val width = if (portrait) minWidth else maxWidth
        val height = if (portrait) maxHeight else minHeight
        return SizeDp(
            width = if (width > 0) width.toFloat() else fallback.width,
            height = if (height > 0) height.toFloat() else fallback.height,
        )
    }

    /**
     * Prism's cover: as tall as the widget allows (152 dp at the default 4x2), but never so wide
     * that the text and controls column gets narrower than [PRISM_SIDE_MIN_DP].
     */
    fun prismCoverDp(widthDp: Float, heightDp: Float): Float {
        val byHeight = heightDp - 2 * PRISM_PADDING_DP
        val byWidth = widthDp - 2 * PRISM_PADDING_DP - PRISM_GAP_DP - PRISM_SIDE_MIN_DP
        return minOf(byHeight, byWidth).coerceIn(PRISM_COVER_MIN_DP, PRISM_COVER_MAX_DP)
    }

    /** Droplet's cover: 56 dp (the design's 76 dp pill), smaller only in a short cell. */
    fun dropletCoverDp(heightDp: Float): Float =
        (heightDp - 2 * DROPLET_PADDING_DP).coerceIn(DROPLET_COVER_MIN_DP, DROPLET_COVER_MAX_DP)

    /** The pill's height: its tallest item plus the padding above and below. */
    fun dropletPillHeightDp(coverDp: Float): Float =
        maxOf(coverDp, DROPLET_CONTROL_DP) + 2 * DROPLET_PADDING_DP

    /** Top of a [childDp]-tall item centred in a box of [boxDp] with [paddingDp] above and below. */
    fun centeredTopDp(boxDp: Float, paddingDp: Float, childDp: Float): Float =
        paddingDp + ((boxDp - 2 * paddingDp - childDp) / 2f).coerceAtLeast(0f)

    // ---------------------------------------------------------------------------------------
    // Text size and what fits
    // ---------------------------------------------------------------------------------------

    /**
     * Widget text follows the system font size up to this factor (iOS widgets also cap
     * Dynamic Type): beyond it the fixed-height glass can't hold the layout.
     */
    const val MAX_FONT_SCALE = 1.3f

    /** Inter's line height (ascent + descent) per unit of text size, with font padding off. */
    const val INTER_LINE_HEIGHT = 1.21f

    fun cappedFontScale(systemFontScale: Float): Float =
        if (systemFontScale.isNaN() || systemFontScale <= 0f) 1f else minOf(systemFontScale, MAX_FONT_SCALE)

    /** How much of Prism's text column fits: everything, everything but the clocks, or just the essentials. */
    enum class PrismDetail { FULL, NO_TIMES, MINIMAL }

    /**
     * Picks [PrismDetail] for a text column [columnHeightDp] tall (widget height minus padding)
     * at [fontScale] (already capped). Heights mirror widget_prism.xml.
     */
    fun prismDetail(columnHeightDp: Float, fontScale: Float): PrismDetail {
        val line = INTER_LINE_HEIGHT * fontScale
        val title = 6f + 20f * line
        val artist = 3f + 14f * line
        val progressLine = 4f
        val times = 6f + 10.5f * line
        val controls = 8f + 48f
        return when {
            title + artist + progressLine + times + controls <= columnHeightDp -> PrismDetail.FULL
            title + artist + progressLine + controls <= columnHeightDp -> PrismDetail.NO_TIMES
            else -> PrismDetail.MINIMAL
        }
    }

    // ---------------------------------------------------------------------------------------
    // Bitmaps
    // ---------------------------------------------------------------------------------------

    /**
     * What one widget update may carry in bitmaps: AppWidgetManager allows 1.5 × the screen's
     * pixel count × 4 bytes per RemoteViews.
     */
    fun bitmapBudgetBytes(screenWidthPx: Int, screenHeightPx: Int): Long =
        (screenWidthPx.toLong() * screenHeightPx * 4L * 3L) / 2L

    /**
     * Linear scale (0.25–1) at which to draw the glass so it and [otherBytes] (cover, capsule)
     * stay within 80 % of [budgetBytes]. The ImageView stretches it back to full size.
     */
    fun glassScale(widthPx: Int, heightPx: Int, otherBytes: Long, budgetBytes: Long): Float {
        val glassBytes = widthPx.toLong() * heightPx * 4L
        if (glassBytes <= 0) return 1f
        val available = budgetBytes * 0.8 - otherBytes
        if (glassBytes <= available) return 1f
        if (available <= 0) return 0.25f
        return sqrt(available / glassBytes).toFloat().coerceIn(0.25f, 1f)
    }

    /**
     * How many times to halve a [sourcePx] image before the final resize to [targetPx]: halving
     * with filtering first keeps a large cover from aliasing (bilinear only looks at 2×2 pixels).
     */
    fun halvingSteps(sourcePx: Int, targetPx: Int): Int {
        if (targetPx <= 0) return 0
        var size = sourcePx
        var steps = 0
        while (size / 2 >= targetPx) {
            size /= 2
            steps++
        }
        return steps
    }

    // ---------------------------------------------------------------------------------------
    // Text
    // ---------------------------------------------------------------------------------------

    /** The small mark top-right: "Music" for Apple Music (as on iOS), else the player's name. */
    fun playerMark(packageName: String?, appLabel: String?, appleMusicPackage: String, appleMusicMark: String): String =
        when {
            packageName == null || packageName == appleMusicPackage -> appleMusicMark
            !appLabel.isNullOrBlank() -> appLabel
            else -> appleMusicMark
        }
}
