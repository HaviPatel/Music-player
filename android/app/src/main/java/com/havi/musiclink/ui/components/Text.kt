package com.havi.musiclink.ui.components

import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.havi.musiclink.ui.theme.AppleTheme

/** Text in the Apple type ramp. Defaults to `body` in `label` colour. */
@Composable
fun AppleText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = AppleTheme.typography.body,
    color: Color = AppleTheme.colors.label,
    textAlign: TextAlign = TextAlign.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    softWrap: Boolean = true,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = style.merge(TextStyle(color = color, textAlign = textAlign)),
        onTextLayout = onTextLayout,
        overflow = overflow,
        softWrap = softWrap,
        maxLines = maxLines,
    )
}

/** [AppleText] for styled (multi-colour) strings. */
@Composable
fun AppleText(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    style: TextStyle = AppleTheme.typography.body,
    color: Color = AppleTheme.colors.label,
    textAlign: TextAlign = TextAlign.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = style.merge(TextStyle(color = color, textAlign = textAlign)),
        overflow = overflow,
        maxLines = maxLines,
    )
}

/**
 * Single-line text that scrolls like Apple Music's now-playing title when it doesn't fit,
 * with soft fades at the edges. Short text stays still and unfaded.
 */
@Composable
fun MarqueeText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = AppleTheme.typography.body,
    color: Color = AppleTheme.colors.label,
) {
    var containerWidth by remember { mutableIntStateOf(0) }
    var textWidth by remember(text) { mutableIntStateOf(0) }
    val overflowing = containerWidth in 1 until textWidth

    val fade = if (overflowing) {
        Modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val leading = 6.dp.toPx() / size.width
                val trailing = 1f - 24.dp.toPx() / size.width
                drawRect(
                    brush = Brush.horizontalGradient(
                        0f to Color.Transparent,
                        leading to Color.Black,
                        trailing to Color.Black,
                        1f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
    } else {
        Modifier
    }

    Box(modifier.onSizeChanged { containerWidth = it.width }.then(fade)) {
        AppleText(
            text = text,
            style = style,
            color = color,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            onTextLayout = { textWidth = it.size.width },
            modifier = Modifier.basicMarquee(
                iterations = Int.MAX_VALUE,
                initialDelayMillis = 2_500,
                repeatDelayMillis = 2_500,
                spacing = MarqueeSpacing(36.dp),
                velocity = 28.dp,
            ),
        )
    }
}
