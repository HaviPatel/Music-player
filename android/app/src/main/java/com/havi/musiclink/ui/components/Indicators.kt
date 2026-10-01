package com.havi.musiclink.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme

/** iOS Settings-style 29 dp rounded-square tile with a white glyph. */
@Composable
fun IconTile(
    symbol: ImageVector,
    background: Color,
    modifier: Modifier = Modifier,
    size: Dp = 29.dp,
    glyphSize: Dp = size * 0.62f,
    glyphColor: Color = Color.White,
) {
    Box(
        modifier
            .size(size)
            .background(background, AppleShapes.iconTile),
        contentAlignment = Alignment.Center,
    ) {
        SymbolIcon(symbol = symbol, contentDescription = null, tint = glyphColor, size = glyphSize)
    }
}

/** Number of lit bars (0–4) for a BLE RSSI reading, like the iOS cellular indicator. */
fun signalBarsFor(rssi: Int): Int = when {
    rssi >= -60 -> 4
    rssi >= -70 -> 3
    rssi >= -80 -> 2
    rssi >= -90 -> 1
    else -> 0
}

/** Four ascending signal bars. */
@Composable
fun SignalBars(
    bars: Int,
    modifier: Modifier = Modifier,
    activeColor: Color = AppleTheme.colors.label,
    inactiveColor: Color = AppleTheme.colors.quaternaryLabel,
    contentDescription: String? = null,
) {
    Canvas(
        modifier
            .size(width = 17.dp, height = 11.dp)
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription },
    ) {
        val count = 4
        val gap = 1.5.dp.toPx()
        val barWidth = (size.width - gap * (count - 1)) / count
        val radius = CornerRadius(barWidth / 3f)
        for (index in 0 until count) {
            val barHeight = size.height * (0.35f + 0.65f * index / (count - 1))
            drawRoundRect(
                color = if (index < bars) activeColor else inactiveColor,
                topLeft = Offset(index * (barWidth + gap), size.height - barHeight),
                size = Size(barWidth, barHeight),
                cornerRadius = radius,
            )
        }
    }
}

/**
 * Capsule status chip (dot / spinner + label), e.g. the device chip on Now Playing.
 * Tappable when [onClick] is provided — the visual stays 30 dp tall but the touch target is
 * at least 44 dp. Resizes smoothly when its label changes.
 */
@Composable
fun StatusPill(
    text: String,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    containerColor: Color = AppleTheme.colors.tertiarySystemFill,
    contentColor: Color = AppleTheme.colors.label,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = animatePressScale(interaction)
    val touchTarget = if (onClick != null) {
        Modifier
            .heightIn(min = 44.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClickLabel = onClickLabel,
                role = Role.Button,
                onClick = onClick,
            )
    } else {
        Modifier
    }
    Box(modifier.then(touchTarget), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .heightIn(min = 30.dp)
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                }
                .clip(AppleShapes.capsule)
                .background(containerColor)
                .animateContentSize()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leading?.invoke()
            AppleText(
                text = text,
                style = AppleTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}
