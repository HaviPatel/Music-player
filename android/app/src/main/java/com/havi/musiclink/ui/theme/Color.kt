package com.havi.musiclink.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * iOS 17/18 semantic system colors (UIKit names), resolved for one appearance.
 *
 * Values follow Apple's Human Interface Guidelines color tables; translucent labels and fills keep
 * their alpha so they blend over any background exactly like UIKit's dynamic colors do.
 */
@Immutable
data class AppleColors(
    val isDark: Boolean,
    // Backgrounds
    val systemBackground: Color,
    val secondarySystemBackground: Color,
    val tertiarySystemBackground: Color,
    val systemGroupedBackground: Color,
    val secondarySystemGroupedBackground: Color,
    val tertiarySystemGroupedBackground: Color,
    // Labels
    val label: Color,
    val secondaryLabel: Color,
    val tertiaryLabel: Color,
    val quaternaryLabel: Color,
    // Separators
    val separator: Color,
    val opaqueSeparator: Color,
    // Fills
    val systemFill: Color,
    val secondarySystemFill: Color,
    val tertiarySystemFill: Color,
    val quaternarySystemFill: Color,
    // Tints
    val systemBlue: Color,
    val systemGreen: Color,
    val systemRed: Color,
    val systemOrange: Color,
    val systemYellow: Color,
    val systemPink: Color,
    val systemPurple: Color,
    val systemIndigo: Color,
    val systemTeal: Color,
    val systemGray: Color,
    val systemGray2: Color,
    val systemGray3: Color,
    val systemGray4: Color,
    val systemGray5: Color,
    val systemGray6: Color,
    /** Apple Music's signature pink-red. */
    val accent: Color,
    /**
     * The app's tint (UIView.tintColor): every non-destructive interactive text or glyph —
     * buttons, back button, action rows, checkmarks, alert buttons, ⓘ. Like Apple Music, it's
     * the accent rather than system blue.
     */
    val tint: Color,
    // Component colors
    /** UISwitch track when off. */
    val switchTrackOff: Color,
    /** UITableViewCell highlighted background. */
    val rowHighlight: Color,
    /** Bar "chrome" material tint laid over a live backdrop blur. */
    val barMaterial: Color,
    /** Bar material when no backdrop blur is available (API < 31), like "Reduce Transparency". */
    val barMaterialOpaque: Color,
    /** UIAlertController material tint over a live backdrop blur. */
    val alertMaterial: Color,
    /** UIAlertController background when no backdrop blur is available. */
    val alertMaterialOpaque: Color,
    /** Dimming view behind alerts. */
    val alertScrim: Color,
)

val LightAppleColors = AppleColors(
    isDark = false,
    systemBackground = Color(0xFFFFFFFF),
    secondarySystemBackground = Color(0xFFF2F2F7),
    tertiarySystemBackground = Color(0xFFFFFFFF),
    systemGroupedBackground = Color(0xFFF2F2F7),
    secondarySystemGroupedBackground = Color(0xFFFFFFFF),
    tertiarySystemGroupedBackground = Color(0xFFF2F2F7),
    label = Color(0xFF000000),
    secondaryLabel = Color(0x993C3C43),
    tertiaryLabel = Color(0x4D3C3C43),
    quaternaryLabel = Color(0x2E3C3C43),
    separator = Color(0x4A3C3C43),
    opaqueSeparator = Color(0xFFC6C6C8),
    systemFill = Color(0x33787880),
    secondarySystemFill = Color(0x29787880),
    tertiarySystemFill = Color(0x1F767680),
    quaternarySystemFill = Color(0x14747480),
    systemBlue = Color(0xFF007AFF),
    systemGreen = Color(0xFF34C759),
    systemRed = Color(0xFFFF3B30),
    systemOrange = Color(0xFFFF9500),
    systemYellow = Color(0xFFFFCC00),
    systemPink = Color(0xFFFF2D55),
    systemPurple = Color(0xFFAF52DE),
    systemIndigo = Color(0xFF5856D6),
    systemTeal = Color(0xFF30B0C7),
    systemGray = Color(0xFF8E8E93),
    systemGray2 = Color(0xFFAEAEB2),
    systemGray3 = Color(0xFFC7C7CC),
    systemGray4 = Color(0xFFD1D1D6),
    systemGray5 = Color(0xFFE5E5EA),
    systemGray6 = Color(0xFFF2F2F7),
    accent = Color(0xFFFA2D48),
    tint = Color(0xFFFA2D48),
    switchTrackOff = Color(0xFFE9E9EA),
    rowHighlight = Color(0xFFD1D1D6),
    barMaterial = Color(0xC7F9F9F9),
    barMaterialOpaque = Color(0xF7F9F9F9),
    alertMaterial = Color(0xCCF2F2F2),
    alertMaterialOpaque = Color(0xFFF2F2F2),
    alertScrim = Color(0x33000000),
)

val DarkAppleColors = AppleColors(
    isDark = true,
    systemBackground = Color(0xFF000000),
    secondarySystemBackground = Color(0xFF1C1C1E),
    tertiarySystemBackground = Color(0xFF2C2C2E),
    systemGroupedBackground = Color(0xFF000000),
    secondarySystemGroupedBackground = Color(0xFF1C1C1E),
    tertiarySystemGroupedBackground = Color(0xFF2C2C2E),
    label = Color(0xFFFFFFFF),
    secondaryLabel = Color(0x99EBEBF5),
    tertiaryLabel = Color(0x4DEBEBF5),
    quaternaryLabel = Color(0x29EBEBF5),
    separator = Color(0x99545458),
    opaqueSeparator = Color(0xFF38383A),
    systemFill = Color(0x5C787880),
    secondarySystemFill = Color(0x52787880),
    tertiarySystemFill = Color(0x3D767680),
    quaternarySystemFill = Color(0x2E747480),
    systemBlue = Color(0xFF0A84FF),
    systemGreen = Color(0xFF30D158),
    systemRed = Color(0xFFFF453A),
    systemOrange = Color(0xFFFF9F0A),
    systemYellow = Color(0xFFFFD60A),
    systemPink = Color(0xFFFF375F),
    systemPurple = Color(0xFFBF5AF2),
    systemIndigo = Color(0xFF5E5CE6),
    systemTeal = Color(0xFF40C8E0),
    systemGray = Color(0xFF8E8E93),
    systemGray2 = Color(0xFF636366),
    systemGray3 = Color(0xFF48484A),
    systemGray4 = Color(0xFF3A3A3C),
    systemGray5 = Color(0xFF2C2C2E),
    systemGray6 = Color(0xFF1C1C1E),
    accent = Color(0xFFFC3C44),
    tint = Color(0xFFFC3C44),
    switchTrackOff = Color(0xFF39393D),
    rowHighlight = Color(0xFF3A3A3C),
    barMaterial = Color(0xBF161616),
    barMaterialOpaque = Color(0xF5161616),
    alertMaterial = Color(0xC7262626),
    alertMaterialOpaque = Color(0xFF262626),
    alertScrim = Color(0x73000000),
)

/** Apple Music app-icon gradient (top → bottom). */
val AppIconGradientTop = Color(0xFFFB5C74)
val AppIconGradientBottom = Color(0xFFFA233B)

internal val LocalAppleColors = staticCompositionLocalOf { LightAppleColors }
