package com.havi.musiclink.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.LocalAppHaptics

private val SliderKnob = 28.dp
private val SliderTrack = 4.dp

/**
 * UISlider: a 4 dp capsule track (tint on the left, grey on the right) with a 28 dp white knob.
 * Dragging horizontally moves the knob with the finger and reports every change through
 * [onValueChange]; a vertical drag is left to the scrolling list around it. Ticks at both ends.
 *
 * @param stateText spoken value for accessibility, e.g. "70 %".
 */
@Composable
fun IOSSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    contentDescription: String,
    stateText: String,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    enabled: Boolean = true,
    onValueChangeFinished: () -> Unit = {},
) {
    val colors = AppleTheme.colors
    val haptics = LocalAppHaptics.current
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    // While dragging, the knob follows the finger even if the reported value lags behind.
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val fraction = dragFraction ?: ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestOnFinished by rememberUpdatedState(onValueChangeFinished)
    val trackOff = colors.systemFill
    val tint = if (enabled) colors.tint else colors.systemGray3

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(44.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .semantics {
                this.contentDescription = contentDescription
                stateDescription = stateText
                progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(valueRange.start, valueRange.endInclusive), valueRange)
                if (enabled) {
                    setProgress { target ->
                        latestOnChange(target.coerceIn(valueRange.start, valueRange.endInclusive))
                        latestOnFinished()
                        true
                    }
                } else {
                    disabled()
                }
            }
            .pointerInput(enabled, valueRange) {
                if (!enabled) return@pointerInput
                val knob = SliderKnob.toPx()
                fun fractionAt(x: Float): Float =
                    ((x - knob / 2f) / (size.width - knob).coerceAtLeast(1f)).coerceIn(0f, 1f)
                fun report(newFraction: Float) {
                    val previous = dragFraction
                    if (previous != null && previous != newFraction && (newFraction == 0f || newFraction == 1f)) {
                        haptics.tick()
                    }
                    dragFraction = newFraction
                    latestOnChange(valueRange.start + newFraction * span)
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                    if (start != null) {
                        report(fractionAt(start.position.x))
                        try {
                            horizontalDrag(start.id) { change ->
                                report(fractionAt(change.position.x))
                                change.consume()
                            }
                        } finally {
                            // also when the gesture is cancelled (enabled/range changed mid-drag),
                            // or the knob would stay where the finger was
                            dragFraction = null
                        }
                        latestOnFinished()
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val travel = maxWidth - SliderKnob
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(SliderKnob),
        ) {
            val knob = SliderKnob.toPx()
            val track = SliderTrack.toPx()
            val top = (size.height - track) / 2f
            val radius = CornerRadius(track / 2f)
            val x = knob / 2f + (size.width - knob) * fraction
            drawRoundRect(trackOff, Offset(knob / 2f, top), Size(size.width - knob, track), radius)
            drawRoundRect(tint, Offset(knob / 2f, top), Size(x - knob / 2f, track), radius)
        }
        Box(
            Modifier
                .offset(x = travel * fraction)
                .width(SliderKnob)
                .height(SliderKnob)
                .shadow(elevation = 3.dp, shape = AppleShapes.capsule, ambientColor = Color.Black.copy(alpha = 0.3f), spotColor = Color.Black.copy(alpha = 0.3f))
                .background(Color.White, AppleShapes.capsule),
        )
    }
}

/**
 * UISegmentedControl: a grey capsule-ish track with a raised white "thumb" that slides to the
 * selected segment on a spring. 32 dp tall; segments share the width equally.
 */
@Composable
fun IOSSegmentedControl(
    segments: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    reselect: Boolean = false,
) {
    val colors = AppleTheme.colors
    val haptics = LocalAppHaptics.current
    val position by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 600f),
        label = "segmentThumb",
    )
    val thumbColor = if (colors.isDark) Color(0xFF636366) else Color.White
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(32.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .clip(RoundedCornerShape(9.dp))
            .background(colors.tertiarySystemFill),
    ) {
        val count = segments.size.coerceAtLeast(1)
        val segmentWidth = maxWidth / count
        Box(
            Modifier
                .offset(x = segmentWidth * position)
                .width(segmentWidth)
                .fillMaxHeight()
                .padding(2.dp)
                .shadow(elevation = 2.dp, shape = RoundedCornerShape(7.dp))
                .background(thumbColor, RoundedCornerShape(7.dp)),
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight().selectableGroup()) {
            segments.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .selectable(
                            selected = selected,
                            enabled = enabled,
                            role = Role.Tab,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {
                                if (!selected) {
                                    haptics.selection()
                                    onSelect(index)
                                } else if (reselect) {
                                    onSelect(index)
                                }
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    CappedFontScale {
                        AppleText(
                            text = label,
                            style = AppleTheme.typography.footnote.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = colors.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                    }
                }
            }
        }
    }
}
