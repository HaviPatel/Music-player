package com.havi.musiclink.ui.screens.nowplaying

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.havi.musiclink.R
import com.havi.musiclink.core.model.MediaActions
import com.havi.musiclink.core.model.MediaCommand
import com.havi.musiclink.ui.components.SymbolIcon
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.LocalAppHaptics

/**
 * ⏮ ⏯ ⏭ in large white glyphs. Pressing shows Apple Music's circular highlight and shrinks the
 * glyph; play ↔ pause swaps with a crossfade + scale. Buttons the player doesn't currently
 * support are dimmed and disabled.
 */
@Composable
fun TransportControls(
    isPlaying: Boolean,
    actions: MediaActions,
    onCommand: (MediaCommand) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val buttonSize = if (compact) 64.dp else 84.dp
    val skipGlyph = if (compact) 30.dp else 38.dp
    val playGlyph = if (compact) 40.dp else 48.dp
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TransportButton(
            contentDescription = stringResource(R.string.nowplaying_previous),
            enabled = actions.previous,
            size = buttonSize,
            onClick = { onCommand(MediaCommand.PREVIOUS) },
        ) {
            TransportGlyph(Symbols.BackwardFill, size = skipGlyph)
        }
        TransportButton(
            contentDescription = stringResource(if (isPlaying) R.string.nowplaying_pause else R.string.nowplaying_play),
            enabled = if (isPlaying) actions.pause else actions.play,
            size = buttonSize,
            onClick = { onCommand(if (isPlaying) MediaCommand.PAUSE else MediaCommand.PLAY) },
        ) {
            AnimatedContent(
                targetState = isPlaying,
                transitionSpec = {
                    (fadeIn(tween(durationMillis = 160)) + scaleIn(spring(dampingRatio = 0.7f, stiffness = 900f), initialScale = 0.5f))
                        .togetherWith(fadeOut(tween(durationMillis = 110)) + scaleOut(tween(durationMillis = 110), targetScale = 0.5f))
                        .using(SizeTransform(clip = false))
                },
                contentAlignment = Alignment.Center,
                label = "playPause",
            ) { playing ->
                TransportGlyph(if (playing) Symbols.PauseFill else Symbols.PlayFill, size = playGlyph)
            }
        }
        TransportButton(
            contentDescription = stringResource(R.string.nowplaying_next),
            enabled = actions.next,
            size = buttonSize,
            onClick = { onCommand(MediaCommand.NEXT) },
        ) {
            TransportGlyph(Symbols.ForwardFill, size = skipGlyph)
        }
    }
}

@Composable
private fun TransportGlyph(symbol: ImageVector, size: Dp) {
    SymbolIcon(symbol = symbol, contentDescription = null, tint = Color.White, size = size)
}

@Composable
private fun TransportButton(
    contentDescription: String,
    enabled: Boolean,
    size: Dp,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val haptics = LocalAppHaptics.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val highlight by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = if (pressed) tween<Float>(durationMillis = 70) else tween<Float>(durationMillis = 320),
        label = "transportHighlight",
    )
    val glyphScale by animateFloatAsState(
        targetValue = if (pressed) 0.84f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = if (pressed) 1_500f else 500f),
        label = "transportScale",
    )
    Box(
        Modifier
            .size(size)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
            ) {
                haptics.tap()
                onClick()
            }
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(size - 6.dp)
                .graphicsLayer {
                    alpha = highlight
                    val grow = 0.75f + 0.25f * highlight
                    scaleX = grow
                    scaleY = grow
                }
                .background(Color.White.copy(alpha = 0.16f), CircleShape),
        )
        Box(
            Modifier.graphicsLayer {
                scaleX = glyphScale
                scaleY = glyphScale
                alpha = if (enabled) 1f else 0.35f
            },
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}
