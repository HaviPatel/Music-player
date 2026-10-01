package com.havi.musiclink.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/**
 * Shared state between a backdrop *source* (the scrolling content) and *frosted glass* surfaces
 * drawn above it (navigation bar, tab bar, alerts) — iOS's `UIVisualEffectView`.
 *
 * The source records its drawing into a [GraphicsLayer]; each glass surface re-draws the part of
 * that layer that lies beneath it through a blur `RenderEffect`. This needs API 31+; below that
 * [isSupported] is false and glass surfaces fall back to an opaque material, like iOS's
 * "Reduce Transparency".
 */
@Stable
class BackdropState internal constructor(internal val layer: GraphicsLayer?) {
    internal var sourceCoordinates: LayoutCoordinates? = null

    val isSupported: Boolean get() = layer != null
}

@Composable
fun rememberBackdropState(): BackdropState {
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !LocalInspectionMode.current
    val layer = if (supported) rememberGraphicsLayer() else null
    return remember(layer) { BackdropState(layer) }
}

/**
 * Marks this element as the backdrop for [state]. Must not contain the glass surfaces that
 * sample it (they are siblings drawn on top).
 */
fun Modifier.backdropSource(state: BackdropState): Modifier {
    val layer = state.layer ?: return this
    return this
        .onPlaced { state.sourceCoordinates = it }
        .drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
        }
}

/**
 * A translucent, blurred material that shows the [state]'s source content beneath it.
 *
 * The backdrop is re-sampled whenever this surface redraws. Moving this surface *with its own
 * graphics-layer transform* (e.g. an alert scaling in) does not redraw it, so pass a new
 * [redrawKey] once such an animation settles to re-align the blur.
 *
 * @param tint material tint laid over the blur (e.g. `AppleColors.barMaterial`).
 * @param fallback opaque material used when live blur is unavailable.
 */
@Composable
fun FrostedGlass(
    state: BackdropState?,
    tint: Color,
    fallback: Color,
    modifier: Modifier = Modifier,
    blurRadius: Dp = 28.dp,
    redrawKey: Any? = null,
) {
    val source = state?.layer
    if (state == null || source == null) {
        Box(modifier.background(fallback))
        return
    }
    val blurLayer = rememberGraphicsLayer()
    val radiusPx = with(LocalDensity.current) { blurRadius.toPx() }
    val holder = remember { GlassHolder() }
    Box(
        modifier
            .onPlaced { holder.coordinates = it }
            .drawBehind {
                // Captured on purpose: a new key yields a new draw lambda, which forces a redraw.
                holder.redrawKey = redrawKey
                if (holder.appliedRadius != radiusPx) {
                    blurLayer.renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)
                    holder.appliedRadius = radiusPx
                }
                val own = holder.coordinates
                val sourceCoordinates = state.sourceCoordinates
                val offset = if (own != null && sourceCoordinates != null &&
                    own.isAttached && sourceCoordinates.isAttached
                ) {
                    own.localPositionOf(sourceCoordinates, Offset.Zero)
                } else {
                    Offset.Zero
                }
                // Sample a margin around the surface so the blur has real pixels at its edges.
                val margin = ceil(radiusPx * 2f)
                val recordSize = IntSize(
                    (size.width + margin * 2f).toInt(),
                    (size.height + margin * 2f).toInt(),
                )
                blurLayer.record(recordSize) {
                    translate(offset.x + margin, offset.y + margin) { drawLayer(source) }
                }
                clipRect {
                    translate(-margin, -margin) { drawLayer(blurLayer) }
                }
                drawRect(tint)
            },
    )
}

/** Non-observable per-surface bookkeeping (read only while drawing). */
private class GlassHolder {
    var coordinates: LayoutCoordinates? = null
    var appliedRadius = -1f
    var redrawKey: Any? = null
}
