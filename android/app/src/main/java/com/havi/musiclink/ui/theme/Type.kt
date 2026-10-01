package com.havi.musiclink.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import com.havi.musiclink.R

/**
 * Inter — the closest open-source (SIL OFL 1.1) relative of SF Pro. Static cuts bundled in
 * `res/font`; the license ships at `assets/licenses/Inter-OFL.txt`.
 */
val InterFontFamily = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

/**
 * The iOS Dynamic Type ramp at the default ("Large") content size.
 *
 * Sizes, weights and line heights are Apple's (1 pt ≈ 1 sp). Tracking is adapted to Inter:
 * Apple's tracking table is tuned for SF Pro's own optical sizes (SF Display is drawn much
 * tighter than SF Text, hence its *positive* tracking at large sizes). Inter is a single
 * text-optimised cut, so we use Inter's published "dynamic metrics" instead
 * (`tracking = -0.0223 + 0.185·e^(-0.1745·size)` em), which lands on the same optical density:
 *
 * | Style       | iOS (SF Pro)             | Here (Inter)  |
 * |-------------|--------------------------|---------------|
 * | largeTitle  | 34/41 bold, +0.37        | −0.74         |
 * | title1      | 28/34 bold, +0.36        | −0.59         |
 * | title2      | 22/28 bold, +0.35        | −0.40         |
 * | title3      | 20/25 semibold, +0.38    | −0.33         |
 * | headline    | 17/22 semibold, −0.43    | −0.22         |
 * | body        | 17/22 regular, −0.43     | −0.22         |
 * | callout     | 16/21 regular, −0.31     | −0.18         |
 * | subheadline | 15/20 regular, −0.23     | −0.13         |
 * | footnote    | 13/18 regular, −0.08     | −0.04         |
 * | caption1    | 12/16 regular, 0         | 0             |
 * | caption2    | 11/13 regular, +0.07     | +0.05         |
 */
@Immutable
data class AppleTypography(
    val largeTitle: TextStyle,
    val title1: TextStyle,
    val title2: TextStyle,
    val title3: TextStyle,
    val headline: TextStyle,
    val body: TextStyle,
    val callout: TextStyle,
    val subheadline: TextStyle,
    val footnote: TextStyle,
    val caption1: TextStyle,
    val caption2: TextStyle,
    /** Monospaced caption used by the diagnostics log. */
    val monoCaption: TextStyle,
)

/** Centre glyphs inside the line box like UIKit does (no extra space above the first line). */
private val AppleLineHeightStyle = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None,
)

private fun appleStyle(size: Float, lineHeight: Float, tracking: Float, weight: FontWeight) = TextStyle(
    fontFamily = InterFontFamily,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = lineHeight.sp,
    letterSpacing = tracking.sp,
    lineHeightStyle = AppleLineHeightStyle,
)

val DefaultAppleTypography = AppleTypography(
    largeTitle = appleStyle(34f, 41f, -0.74f, FontWeight.Bold),
    title1 = appleStyle(28f, 34f, -0.59f, FontWeight.Bold),
    title2 = appleStyle(22f, 28f, -0.40f, FontWeight.Bold),
    title3 = appleStyle(20f, 25f, -0.33f, FontWeight.SemiBold),
    headline = appleStyle(17f, 22f, -0.22f, FontWeight.SemiBold),
    body = appleStyle(17f, 22f, -0.22f, FontWeight.Normal),
    callout = appleStyle(16f, 21f, -0.18f, FontWeight.Normal),
    subheadline = appleStyle(15f, 20f, -0.13f, FontWeight.Normal),
    footnote = appleStyle(13f, 18f, -0.04f, FontWeight.Normal),
    caption1 = appleStyle(12f, 16f, 0f, FontWeight.Normal),
    caption2 = appleStyle(11f, 13f, 0.05f, FontWeight.Normal),
    monoCaption = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        lineHeightStyle = AppleLineHeightStyle,
    ),
)

/** OpenType feature string for tabular (fixed-width) digits, e.g. for timers. */
const val TabularNumbers = "tnum"

internal val LocalAppleTypography = staticCompositionLocalOf { DefaultAppleTypography }
