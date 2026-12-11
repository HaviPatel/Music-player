package com.havi.musiclink.ui.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring

/**
 * Motion tokens modelled on UIKit/SwiftUI springs.
 *
 * SwiftUI describes springs by *response* (period) and *damping fraction*; Compose by stiffness
 * and damping ratio. For unit mass: `stiffness = (2π / response)²`.
 */
object AppleMotion {
    /** Scale applied to pressed buttons and tappable cards. */
    const val PressedScale = 0.96f

    /** UINavigationController push/pop: critically damped, ~0.35 s response. */
    fun <T> navigation(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 320f)

    /** SwiftUI `.snappy`: quick with a hint of overshoot. */
    fun <T> snappy(): SpringSpec<T> = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)

    /** SwiftUI `.smooth`: no overshoot. */
    fun <T> smooth(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow)

    /** Gentle, slightly bouncy spring (Apple Music artwork grow/shrink). */
    fun <T> bouncy(): SpringSpec<T> = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessLow)

    /** Press feedback: fast in, so a tap always registers visually. */
    fun <T> press(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = Spring.StiffnessHigh)
}
