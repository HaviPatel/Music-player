package com.havi.musiclink.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.AppIconGradientBottom
import com.havi.musiclink.ui.theme.AppIconGradientTop
import com.havi.musiclink.ui.theme.AppleShapes

/**
 * The Music Link app icon as iOS would draw it: squircle mask, Apple Music gradient, white glyph.
 * Mirrors the adaptive launcher icon (`mipmap/ic_launcher`).
 */
@Composable
fun AppIconImage(size: Dp, modifier: Modifier = Modifier, contentDescription: String? = null) {
    val shape = AppleShapes.appIcon(size)
    Box(
        modifier
            .size(size)
            .shadow(
                elevation = size * 0.1f,
                shape = shape,
                // No clip: the squircle is filled (anti-aliased) by background(); path clips aren't AA < API 33.
                clip = false,
                ambientColor = AppIconGradientBottom.copy(alpha = 0.5f),
                spotColor = AppIconGradientBottom.copy(alpha = 0.5f),
            )
            .background(Brush.verticalGradient(listOf(AppIconGradientTop, AppIconGradientBottom)), shape),
        contentAlignment = Alignment.Center,
    ) {
        // The glyph is authored on the 108 dp adaptive-icon canvas, of which a launcher shows the
        // central 72 dp — so draw it at 1.5× the icon size, centred.
        Image(
            painter = rememberVectorPainter(Symbols.AppGlyph),
            contentDescription = contentDescription,
            colorFilter = ColorFilter.tint(Color.White),
            modifier = Modifier.requiredSize(size * 1.5f),
        )
    }
}
