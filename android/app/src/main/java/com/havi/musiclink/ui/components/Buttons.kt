package com.havi.musiclink.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.AppleShapes
import com.havi.musiclink.ui.theme.AppleTheme
import com.havi.musiclink.ui.theme.LocalAppHaptics

/**
 * The large filled button used for primary actions ("Continue", "Done"), 50 dp tall. Capsule by
 * default; full-width setup buttons pass [AppleShapes.largeButton] (iOS 17/18 welcome screens).
 * Disabled buttons turn grey like UIKit's `.filled` configuration.
 */
@Composable
fun FilledCapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = AppleShapes.capsule,
    containerColor: Color = AppleTheme.colors.tint,
    contentColor: Color = Color.White,
) {
    val colors = AppleTheme.colors
    val haptics = LocalAppHaptics.current
    val interaction = remember { MutableInteractionSource() }
    val scale = animatePressScale(interaction)
    val pressed by interaction.collectIsPressedAsState()
    val background by animateColorAsState(
        targetValue = if (enabled) containerColor else colors.tertiarySystemFill,
        label = "filledButtonBackground",
    )
    val foreground by animateColorAsState(
        targetValue = if (enabled) contentColor else colors.tertiaryLabel,
        label = "filledButtonForeground",
    )
    Box(
        modifier
            .heightIn(min = 50.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .clip(shape)
            .background(background)
            .drawWithContent {
                drawContent()
                if (pressed) drawRect(Color.Black.copy(alpha = 0.12f))
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
            ) {
                haptics.tap()
                onClick()
            }
            .padding(horizontal = 24.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        AppleText(text = text, style = AppleTheme.typography.headline, color = foreground, maxLines = 1)
    }
}

/**
 * A tinted capsule (`.tinted` button configuration): translucent tint background with tinted
 * label, optionally with a leading symbol.
 */
@Composable
fun TintedCapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    symbol: ImageVector? = null,
    enabled: Boolean = true,
    tint: Color = AppleTheme.colors.tint,
    containerColor: Color = tint.copy(alpha = 0.15f),
) {
    val haptics = LocalAppHaptics.current
    val interaction = remember { MutableInteractionSource() }
    val scale = animatePressScale(interaction)
    val pressAlpha = animatePressAlpha(interaction, pressedAlpha = 0.6f)
    Row(
        modifier
            .heightIn(min = 44.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                alpha = if (enabled) pressAlpha.value else 0.4f
            }
            .clip(AppleShapes.capsule)
            .background(containerColor)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
            ) {
                haptics.tap()
                onClick()
            }
            .padding(horizontal = 20.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (symbol != null) SymbolIcon(symbol = symbol, contentDescription = null, tint = tint, size = 17.dp)
        AppleText(
            text = text,
            style = AppleTheme.typography.subheadline.copy(fontWeight = FontWeight.SemiBold),
            color = tint,
            maxLines = 1,
        )
    }
}

/** UIKit `.plain` text button: tinted label that dims while pressed. ≥ 44 dp touch target. */
@Composable
fun PlainTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = AppleTheme.colors.tint,
    style: TextStyle = AppleTheme.typography.body,
) {
    val colors = AppleTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressAlpha = animatePressAlpha(interaction)
    Box(
        modifier
            .heightIn(min = 44.dp)
            .widthIn(min = 44.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .graphicsLayer { alpha = pressAlpha.value }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        AppleText(text = text, style = style, color = if (enabled) color else colors.tertiaryLabel, maxLines = 1)
    }
}

/** Navigation-bar back button: `‹ Previous Title` in the tint colour. */
@Composable
fun BarBackButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = AppleTheme.colors.tint,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressAlpha = animatePressAlpha(interaction)
    Row(
        modifier
            .heightIn(min = 44.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .graphicsLayer { alpha = pressAlpha.value }
            .padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SymbolIcon(
            symbol = Symbols.ChevronLeft,
            // no title next to it: TalkBack still needs a name for the button
            contentDescription = if (title.isEmpty()) stringResource(com.havi.musiclink.R.string.common_back) else null,
            tint = tint,
            size = 24.dp,
            modifier = Modifier.offset(x = (-2).dp),
        )
        AppleText(text = title, style = AppleTheme.typography.body, color = tint, maxLines = 1)
    }
}

/** A symbol-only button (e.g. the ⓘ accessory) with a 44 dp touch target. */
@Composable
fun SymbolButton(
    symbol: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = AppleTheme.colors.tint,
    symbolSize: Dp = 22.dp,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressAlpha = animatePressAlpha(interaction)
    Box(
        modifier
            .size(44.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .graphicsLayer { alpha = if (enabled) pressAlpha.value else 0.35f },
        contentAlignment = Alignment.Center,
    ) {
        SymbolIcon(symbol = symbol, contentDescription = contentDescription, tint = tint, size = symbolSize)
    }
}

/** Small status dot (connection indicators). */
@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    Box(modifier.size(size).clip(AppleShapes.capsule).background(color))
}
