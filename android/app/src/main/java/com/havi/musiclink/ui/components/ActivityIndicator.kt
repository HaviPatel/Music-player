package com.havi.musiclink.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.havi.musiclink.ui.theme.AppleTheme

private const val SpokeCount = 8

/**
 * UIActivityIndicatorView (iOS 13+ style): 8 thick rounded spokes whose highlight steps around
 * the circle (stepwise, not a smooth rotation), with older spokes fading out.
 */
@Composable
fun IOSActivityIndicator(
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    color: Color = AppleTheme.colors.secondaryLabel,
    contentDescription: String? = null,
) {
    val transition = rememberInfiniteTransition(label = "activityIndicator")
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = SpokeCount.toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "activityIndicatorPhase",
    )
    Canvas(
        modifier
            .size(size)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
                if (contentDescription != null) this.contentDescription = contentDescription
            },
    ) {
        val head = phase.value.toInt() % SpokeCount
        val radius = this.size.minDimension / 2f
        val spokeWidth = radius * 0.27f
        val innerRadius = radius * 0.42f
        val outerRadius = radius - spokeWidth / 2f
        for (index in 0 until SpokeCount) {
            val age = (head - index + SpokeCount) % SpokeCount
            val opacity = 1f - (age.toFloat() / SpokeCount) * 0.78f
            rotate(degrees = index * (360f / SpokeCount)) {
                drawLine(
                    color = color.copy(alpha = color.alpha * opacity),
                    start = Offset(center.x, center.y - innerRadius),
                    end = Offset(center.x, center.y - outerRadius),
                    strokeWidth = spokeWidth,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}
