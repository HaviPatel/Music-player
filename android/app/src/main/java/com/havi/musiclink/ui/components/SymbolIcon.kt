package com.havi.musiclink.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.havi.musiclink.ui.theme.AppleTheme

/**
 * Draws one of [com.havi.musiclink.ui.icons.Symbols] tinted with [tint], like an SF Symbol in a
 * `UIImageView`. Pass a [contentDescription] for meaningful icons, `null` for decorative ones.
 */
@Composable
fun SymbolIcon(
    symbol: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = AppleTheme.colors.label,
    size: Dp = 22.dp,
) {
    val painter = rememberVectorPainter(symbol)
    val semantics = if (contentDescription != null) {
        Modifier.semantics {
            this.contentDescription = contentDescription
            role = Role.Image
        }
    } else {
        Modifier
    }
    Box(
        modifier
            .size(size)
            .then(semantics)
            .paint(painter = painter, contentScale = ContentScale.Fit, colorFilter = ColorFilter.tint(tint)),
    )
}
