package com.havi.musiclink.ui.components

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * Sets the status- and navigation-bar icon colour for the screen currently on top.
 * [lightIcons] = white icons (for dark/immersive screens such as Now Playing).
 * Call it once, from the root, with the appearance of whatever is visible.
 */
@Composable
fun SystemBarsAppearance(lightIcons: Boolean) {
    val activity = LocalActivity.current ?: return
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        val controller = WindowCompat.getInsetsController(activity.window, view)
        if (controller.isAppearanceLightStatusBars == lightIcons) {
            controller.isAppearanceLightStatusBars = !lightIcons
        }
        if (controller.isAppearanceLightNavigationBars == lightIcons) {
            controller.isAppearanceLightNavigationBars = !lightIcons
        }
    }
}
