package com.havi.musiclink.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import com.havi.musiclink.ui.theme.AppleMotion

/**
 * Animated scale for a pressed control: shrinks immediately on touch-down and springs back on
 * release. Read the value inside `graphicsLayer {}` so only the layer is invalidated.
 */
@Composable
fun animatePressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = AppleMotion.PressedScale,
): State<Float> {
    val pressed by interactionSource.collectIsPressedAsState()
    return animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = if (pressed) AppleMotion.press<Float>() else AppleMotion.snappy<Float>(),
        label = "pressScale",
    )
}

/**
 * Animated opacity for UIKit-style highlighted text buttons: dims instantly on touch-down and
 * fades back on release.
 */
@Composable
fun animatePressAlpha(
    interactionSource: InteractionSource,
    pressedAlpha: Float = 0.3f,
): State<Float> {
    val pressed by interactionSource.collectIsPressedAsState()
    return animateFloatAsState(
        targetValue = if (pressed) pressedAlpha else 1f,
        animationSpec = tween<Float>(durationMillis = if (pressed) 0 else 220),
        label = "pressAlpha",
    )
}
