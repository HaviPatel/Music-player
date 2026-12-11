package com.havi.musiclink.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/**
 * Makes an overlay (bar, footer, sheet body) opaque to touches: taps and drags that land on it
 * but not on one of its controls no longer reach the content scrolling underneath. A pointer
 * input node puts this element in the hit path, so siblings below it are never hit.
 */
fun Modifier.interceptTouches(): Modifier = pointerInput(Unit) {}

/** Bar titles, tab labels and similar chrome stop growing at this text scale, as on iOS. */
const val ChromeMaxFontScale = 1.2f

/**
 * Caps the user's font scale for [content]. iOS keeps navigation-bar titles and tab-bar labels
 * near their default size at large accessibility text sizes (the bars can't grow); body content
 * keeps scaling normally.
 */
@Composable
fun CappedFontScale(maxScale: Float = ChromeMaxFontScale, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val capped = remember(density, maxScale) {
        if (density.fontScale <= maxScale) density else Density(density.density, maxScale)
    }
    CompositionLocalProvider(LocalDensity provides capped, content = content)
}
