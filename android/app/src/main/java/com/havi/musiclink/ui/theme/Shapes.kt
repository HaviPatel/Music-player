package com.havi.musiclink.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * A rounded rectangle with Apple's *continuous* corners (`.continuous` / "squircle"): the
 * curvature ramps up smoothly from the straight edge instead of jumping onto a circular arc.
 *
 * Geometry follows Figma's published corner-smoothing construction; a smoothing of 0.6 matches
 * iOS. Every corner is cubic → circular arc → cubic, all tangent-continuous.
 *
 * Use it for *filled* surfaces (drawn anti-aliased). Clipping to a generic path is not
 * anti-aliased below API 33, so clip-heavy surfaces use [RoundedCornerShape] (see [AppleShapes]).
 */
@Immutable
class ContinuousRoundedRectangleShape(
    private val cornerRadius: Dp,
    private val smoothing: Float = 0.6f,
) : Shape {

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val radius = with(density) { cornerRadius.toPx() }
        if (radius <= 0f || size.width <= 0f || size.height <= 0f) {
            return Outline.Rectangle(Rect(Offset.Zero, size))
        }
        return Outline.Generic(continuousRoundedRectPath(size, radius, smoothing))
    }

    override fun equals(other: Any?): Boolean =
        other is ContinuousRoundedRectangleShape &&
            other.cornerRadius == cornerRadius &&
            other.smoothing == smoothing

    override fun hashCode(): Int = 31 * cornerRadius.hashCode() + smoothing.hashCode()

    override fun toString(): String = "ContinuousRoundedRectangleShape($cornerRadius, $smoothing)"
}

private fun Float.deg2rad(): Float = this * (Math.PI.toFloat() / 180f)

/** Builds the continuous-corner outline; see [ContinuousRoundedRectangleShape]. */
internal fun continuousRoundedRectPath(size: Size, cornerRadius: Float, cornerSmoothing: Float): Path {
    val w = size.width
    val h = size.height
    val budget = min(w, h) / 2f
    val radius = min(cornerRadius, budget)

    // Corner parameters (identical for all four corners).
    val smoothing = cornerSmoothing.coerceIn(0f, (budget / radius - 1f).coerceAtLeast(0f))
    val p = min((1f + smoothing) * radius, budget)
    val arcMeasure = 90f * (1f - smoothing)
    val arcSectionLength = sin((arcMeasure / 2f).deg2rad()) * radius * sqrt(2f)
    val angleAlpha = (90f - arcMeasure) / 2f
    val p3ToP4 = radius * tan((angleAlpha / 2f).deg2rad())
    val angleBeta = 45f * smoothing
    val c = p3ToP4 * cos(angleBeta.deg2rad())
    val d = c * tan(angleBeta.deg2rad())
    val b = (p - arcSectionLength - c - d) / 3f
    val a = 2f * b

    val path = Path()

    // Each corner is described in a local frame: `along` runs backwards from the corner along the
    // incoming edge, `inward` points into the shape. (ox, oy) is the corner point itself.
    fun corner(
        ox: Float, oy: Float,
        ux: Float, uy: Float, // incoming edge direction
        vx: Float, vy: Float, // inward direction
        arcMidAngle: Float,
        first: Boolean,
    ) {
        fun x(along: Float, inward: Float) = ox - ux * along + vx * inward
        fun y(along: Float, inward: Float) = oy - uy * along + vy * inward

        if (first) path.moveTo(x(p, 0f), y(p, 0f)) else path.lineTo(x(p, 0f), y(p, 0f))
        path.cubicTo(
            x(p - a, 0f), y(p - a, 0f),
            x(p - a - b, 0f), y(p - a - b, 0f),
            x(p - a - b - c, d), y(p - a - b - c, d),
        )
        if (arcMeasure > 0f) {
            val center = Offset(x(radius, radius), y(radius, radius))
            path.arcTo(
                rect = Rect(center = center, radius = radius),
                startAngleDegrees = arcMidAngle - arcMeasure / 2f,
                sweepAngleDegrees = arcMeasure,
                forceMoveTo = false,
            )
        }
        path.cubicTo(
            x(0f, p - a - b), y(0f, p - a - b),
            x(0f, p - a), y(0f, p - a),
            x(0f, p), y(0f, p),
        )
    }

    corner(w, 0f, 1f, 0f, 0f, 1f, -45f, first = true) // top-right
    corner(w, h, 0f, 1f, -1f, 0f, 45f, first = false) // bottom-right
    corner(0f, h, -1f, 0f, 0f, -1f, 135f, first = false) // bottom-left
    corner(0f, 0f, 0f, -1f, 1f, 0f, 225f, first = false) // top-left
    path.close()
    return path
}

/**
 * Apple's corner radii, as shapes.
 *
 * Shapes that are used to *clip* content (sections, cards, alerts, artwork) are circular round
 * rects: below API 33 Android clips arbitrary paths without anti-aliasing, and at these radii the
 * continuous curve is visually indistinguishable. Surfaces that are only *filled* (icon tiles,
 * the app icon) use [ContinuousRoundedRectangleShape], where the squircle is clearly visible.
 */
object AppleShapes {
    /** Inset-grouped table sections (iOS 17/18 Settings). */
    val groupedSection: Shape = RoundedCornerShape(10.dp)

    /** Cards and callouts. */
    val card: Shape = RoundedCornerShape(14.dp)

    /** Large album artwork. */
    val largeArtwork: Shape = RoundedCornerShape(10.dp)

    /** Small artwork thumbnails. */
    val smallArtwork: Shape = RoundedCornerShape(6.dp)

    /** 29 dp Settings-style icon tiles (fill only). */
    val iconTile: Shape = ContinuousRoundedRectangleShape(7.dp)

    /** UIAlertController. */
    val alert: Shape = RoundedCornerShape(14.dp)

    /** Card-style sheets (top corners only). */
    val sheet: Shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)

    /** Pills and capsule buttons. */
    val capsule: Shape = RoundedCornerShape(percent = 50)

    /** Full-width primary buttons on iOS 17/18 welcome and setup screens (50 dp tall). */
    val largeButton: Shape = RoundedCornerShape(14.dp)

    /** iOS app-icon mask for an icon of [size] (corner radius ≈ 22.37 % of the side; fill only). */
    fun appIcon(size: Dp): Shape = ContinuousRoundedRectangleShape(size * 0.2237f)
}
