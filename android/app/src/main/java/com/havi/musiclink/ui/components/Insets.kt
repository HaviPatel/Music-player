package com.havi.musiclink.ui.components

import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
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

/**
 * iOS 15+ scroll-edge appearance for the tab bar: the bar is transparent (no material, no
 * hairline) while the visible page is scrolled to its end, and frosted while content continues
 * beneath it. The page on top reports; pages that don't report (Now Playing) get the material.
 */
@Stable
class TabBarScrollEdge {
    private var owner: Any? = null

    /** True when content extends beneath the tab bar (or nobody has reported). */
    var contentBeneath by mutableStateOf(true)
        private set

    fun report(token: Any, beneath: Boolean) {
        owner = token
        contentBeneath = beneath
    }

    fun release(token: Any) {
        if (owner === token) {
            owner = null
            contentBeneath = true
        }
    }
}

val LocalTabBarScrollEdge = staticCompositionLocalOf<TabBarScrollEdge?> { null }
