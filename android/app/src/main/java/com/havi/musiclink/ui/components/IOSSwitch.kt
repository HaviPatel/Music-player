package com.havi.musiclink.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.LocalAppHaptics
import kotlin.math.roundToInt

private val TrackWidth = 51.dp
private val TrackHeight = 31.dp
private val KnobInset = 2.dp
private val KnobDiameter = 27.dp
private val KnobStretch = 7.dp

/**
 * UISwitch: 51 × 31 dp green track, white knob with a soft shadow. The knob slides on a spring
 * and stretches while pressed, exactly like iOS. The touch target is 44 dp tall.
 *
 * With [onCheckedChange] = null the switch is a pure visual with no semantics: a [SwitchRow]
 * owns the toggle (so TalkBack announces "Title, switch, on") and passes its
 * [interactionSource] here so pressing anywhere on the row still stretches the knob.
 */
@Composable
fun IOSSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onColor: Color = AppleTheme.colors.systemGreen,
    interactionSource: MutableInteractionSource? = null,
) {
    val colors = AppleTheme.colors
    val haptics = LocalAppHaptics.current
    val ownInteraction = remember { MutableInteractionSource() }
    val interaction = interactionSource ?: ownInteraction
    val pressed by interaction.collectIsPressedAsState()
    val progress by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 520f),
        label = "switchProgress",
    )
    val stretch by animateFloatAsState(
        targetValue = if (pressed && enabled) 1f else 0f,
        animationSpec = spring(dampingRatio = 1f, stiffness = 900f),
        label = "switchStretch",
    )
    val trackOff = colors.switchTrackOff

    val toggle = if (onCheckedChange != null) {
        Modifier.toggleable(
            value = checked,
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = { value ->
                haptics.toggle(value)
                onCheckedChange(value)
            },
        )
    } else {
        Modifier.clearAndSetSemantics { }
    }

    Box(
        modifier
            .size(width = TrackWidth, height = 44.dp)
            .then(toggle)
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = TrackWidth, height = TrackHeight)
                .drawBehind {
                    drawRoundRect(
                        color = lerp(trackOff, onColor, progress),
                        cornerRadius = CornerRadius(size.height / 2f),
                    )
                },
        ) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .layout { measurable, _ ->
                        val inset = KnobInset.roundToPx()
                        val height = KnobDiameter.roundToPx()
                        val width = (KnobDiameter + KnobStretch * stretch).roundToPx()
                        val placeable = measurable.measure(Constraints.fixed(width, height))
                        val travel = TrackWidth.roundToPx() - 2 * inset - width
                        layout(TrackWidth.roundToPx(), TrackHeight.roundToPx()) {
                            placeable.place(
                                x = inset + lerp(0f, travel.toFloat(), progress).roundToInt(),
                                y = (TrackHeight.roundToPx() - height) / 2,
                            )
                        }
                    }
                    .shadow(
                        elevation = 3.dp,
                        shape = AppleShapes.capsule,
                        ambientColor = Color.Black.copy(alpha = 0.35f),
                        spotColor = Color.Black.copy(alpha = 0.35f),
                    )
                    .background(Color.White, AppleShapes.capsule),
            )
        }
    }
}
