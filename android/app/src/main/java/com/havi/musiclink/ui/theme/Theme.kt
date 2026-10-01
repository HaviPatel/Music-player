package com.havi.musiclink.ui.theme

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import com.havi.musiclink.ui.components.BounceOverscrollFactory

/** Entry point to the design system: `AppleTheme.colors.label`, `AppleTheme.typography.body`. */
object AppleTheme {
    val colors: AppleColors
        @Composable @ReadOnlyComposable get() = LocalAppleColors.current

    val typography: AppleTypography
        @Composable @ReadOnlyComposable get() = LocalAppleTypography.current
}

/**
 * Root theme. Follows the system appearance, installs the iOS rubber-band overscroll for every
 * scroll container, and tints text selection with the system blue.
 */
@Composable
fun MusicLinkTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkAppleColors else LightAppleColors
    val selectionColors = remember(colors) {
        TextSelectionColors(handleColor = colors.systemBlue, backgroundColor = colors.systemBlue.copy(alpha = 0.3f))
    }
    CompositionLocalProvider(
        LocalAppleColors provides colors,
        LocalAppleTypography provides DefaultAppleTypography,
        LocalTextSelectionColors provides selectionColors,
        LocalOverscrollFactory provides BounceOverscrollFactory,
        content = content,
    )
}

/**
 * Forces the dark appearance for a subtree regardless of the system setting — used by the
 * immersive Now Playing screen, which is always dark (like Apple Music's full-screen player).
 */
@Composable
fun DarkAppearance(enabled: Boolean = true, content: @Composable () -> Unit) {
    val colors = if (enabled) DarkAppleColors else LocalAppleColors.current
    CompositionLocalProvider(LocalAppleColors provides colors, content = content)
}
