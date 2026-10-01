package com.havi.musiclink.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * UIScrollView-style rubber banding: dragging past an edge stretches the content with growing
 * resistance, and releasing (or flinging into an edge) springs it back.
 *
 * Uses the differential form of UIKit's rubber-band curve `f(x) = (1 − 1 / (x·c/d + 1))·d`
 * (`c = 0.55`, `d` = viewport size): each finger delta moves the content by `delta · c · (1 − |f|/d)²`.
 */
@Stable
class BounceOverscrollEffect : OverscrollEffect {

    private var offset by mutableStateOf(Offset.Zero)

    /** Viewport size along each axis, captured during measurement (not observable state). */
    private var viewportWidth = 1f
    private var viewportHeight = 1f

    /** Current rubber-band displacement in px; positive y = content pulled down. */
    val overscrollOffset: Offset get() = offset

    override val isInProgress: Boolean get() = offset != Offset.Zero

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset,
    ): Offset {
        // 1. Dragging back towards the content first relaxes an existing stretch.
        val relaxX = relax(delta.x, offset.x, viewportWidth)
        val relaxY = relax(delta.y, offset.y, viewportHeight)
        if (relaxX.second != offset.x || relaxY.second != offset.y) {
            offset = Offset(relaxX.second, relaxY.second)
        }
        val consumedByRelax = Offset(relaxX.first, relaxY.first)

        // 2. Whatever is left scrolls the container.
        val leftForScroll = delta - consumedByRelax
        val consumedByScroll = performScroll(leftForScroll)
        val overflow = leftForScroll - consumedByScroll

        // 3. A drag that runs past the edge stretches the content. Flings are handled in
        //    applyToFling so momentum turns into a bounce rather than a stretch.
        if (source == NestedScrollSource.UserInput && (overflow.x != 0f || overflow.y != 0f)) {
            offset = Offset(
                stretch(overflow.x, offset.x, viewportWidth),
                stretch(overflow.y, offset.y, viewportHeight),
            )
            return delta
        }
        return consumedByRelax + consumedByScroll
    }

    override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
        if (isInProgress) {
            // Released while stretched: spring back, carrying the release velocity.
            springBack(velocity)
            return
        }
        val consumed = performFling(velocity)
        val remaining = velocity - consumed
        // Momentum that hits an edge mid-fling bounces off it.
        if (abs(remaining.x) > MinBounceVelocity || abs(remaining.y) > MinBounceVelocity) {
            springBack(
                Velocity(
                    remaining.x.coerceIn(-MaxBounceVelocity, MaxBounceVelocity),
                    remaining.y.coerceIn(-MaxBounceVelocity, MaxBounceVelocity),
                ),
            )
        }
    }

    private suspend fun springBack(velocity: Velocity) {
        val vertical = offset.y != 0f || (offset.x == 0f && abs(velocity.y) >= abs(velocity.x))
        if (vertical) {
            animate(offset.y, 0f, velocity.y, BounceSpring) { value, _ -> offset = Offset(0f, value) }
        } else {
            animate(offset.x, 0f, velocity.x, BounceSpring) { value, _ -> offset = Offset(value, 0f) }
        }
        offset = Offset.Zero
    }

    override val node: DelegatableNode = object : Modifier.Node(), LayoutModifierNode {
        override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
            val placeable = measurable.measure(constraints)
            viewportWidth = placeable.width.coerceAtLeast(1).toFloat()
            viewportHeight = placeable.height.coerceAtLeast(1).toFloat()
            return layout(placeable.width, placeable.height) {
                val current = offset
                placeable.placeRelativeWithLayer(current.x.roundToInt(), current.y.roundToInt())
            }
        }
    }

    private companion object {
        const val RubberBandCoefficient = 0.55f
        const val MinBounceVelocity = 120f
        const val MaxBounceVelocity = 5000f
        val BounceSpring = spring<Float>(dampingRatio = 1f, stiffness = 230f)

        /** Resistance at displacement [current] for a viewport of size [dimension]. */
        fun resistance(current: Float, dimension: Float): Float {
            val remaining = (1f - abs(current) / dimension).coerceIn(0f, 1f)
            return RubberBandCoefficient * remaining * remaining
        }

        /** Returns the new displacement after stretching by finger [delta]. */
        fun stretch(delta: Float, current: Float, dimension: Float): Float {
            if (delta == 0f) return current
            return current + delta * resistance(current, dimension)
        }

        /**
         * Relaxes a stretch when the finger moves back towards the content.
         * Returns (finger delta consumed, new displacement).
         */
        fun relax(delta: Float, current: Float, dimension: Float): Pair<Float, Float> {
            if (current == 0f || delta == 0f || sign(delta) == sign(current)) return 0f to current
            val factor = resistance(current, dimension).coerceAtLeast(0.05f)
            val moved = delta * factor
            return if (abs(moved) >= abs(current)) {
                // Fully relaxed; only the finger distance needed to get back to 0 is consumed.
                (-current / factor) to 0f
            } else {
                delta to current + moved
            }
        }
    }
}

/** Installs [BounceOverscrollEffect] for every scroll container (see `MusicLinkTheme`). */
object BounceOverscrollFactory : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect = BounceOverscrollEffect()

    override fun hashCode(): Int = System.identityHashCode(this)

    override fun equals(other: Any?): Boolean = other === this
}
