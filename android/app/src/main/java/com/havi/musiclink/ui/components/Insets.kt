package com.havi.musiclink.ui.components

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** UINavigationBar content height (below the status bar). */
val NavigationBarHeight = 44.dp

/** UITabBar content height (above the home indicator / navigation bar). */
val TabBarHeight = 49.dp

/**
 * Height of the chrome overlaying the bottom of the content (tab bar + system navigation bar).
 * Scrolling screens pad their content by this so the last rows can scroll clear of the bar,
 * while still scrolling *underneath* it for the frosted-glass effect.
 */
val LocalBottomBarInset = compositionLocalOf<Dp> { 0.dp }
