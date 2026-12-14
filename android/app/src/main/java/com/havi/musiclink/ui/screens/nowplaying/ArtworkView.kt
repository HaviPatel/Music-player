package com.havi.musiclink.ui.screens.nowplaying

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.havi.musiclink.core.art.PhoneCoverMotion
import com.havi.musiclink.ui.components.SymbolIcon
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.AppleMotion
import com.havi.musiclink.ui.theme.AppleShapes

@Immutable
private data class ArtworkFrame(val trackKey: Any?, val image: ImageBitmap?, val motion: PhoneCoverMotion? = null)

/** Artwork scale while paused — Apple Music's signature "shrink back" when you pause. */
private const val PausedScale = 0.8f

/**
 * The large album artwork: 10 dp corners and a big soft shadow. Grows to full size while
 * playing and springs back to 80 % when paused; crossfades when the track (or its late-arriving
 * artwork) changes.
 */
@Composable
fun ArtworkView(
    artwork: Bitmap?,
    trackKey: Any?,
    isPlaying: Boolean,
    size: Dp,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    val scale by animateFloatAsState(
        targetValue = if (isPlaying) 1f else PausedScale,
        animationSpec = AppleMotion.bouncy(),
        label = "artworkScale",
    )
    val elevation by animateDpAsState(
        targetValue = if (isPlaying) 30.dp else 12.dp,
        animationSpec = AppleMotion.bouncy(),
        label = "artworkShadow",
    )
    val image = remember(artwork) { artwork?.takeUnless { it.isRecycled }?.asImageBitmap() }
    // Moving Covers: the parts the AI picked move on this very image (not a late or older cover).
    // (the same image, or the same song when the player swapped in an equal image)
    val motion = LocalPhoneCoverMotion.current?.takeIf { m ->
        artwork != null && (m.source === artwork || (trackKey as? TrackKey)?.trackId() == m.trackId)
    }
    val outline = LocalShowMovingParts.current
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
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                shadowElevation = elevation.toPx()
                shape = AppleShapes.largeArtwork
                clip = true
                ambientShadowColor = Color.Black
                spotShadowColor = Color.Black
            }
            .then(semantics),
    ) {
        Crossfade(
            targetState = ArtworkFrame(trackKey, image, motion),
            animationSpec = tween(durationMillis = 450),
            modifier = Modifier.fillMaxSize(),
            label = "artworkCrossfade",
        ) { frame ->
            val moving = frame.motion
            if (moving != null) {
                MovingCoverImage(moving, animate = isPlaying, modifier = Modifier.fillMaxSize(), outline = outline)
            } else if (frame.image != null) {
                Image(
                    bitmap = frame.image,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.High,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                ArtworkPlaceholder()
            }
        }
    }
}

/** Apple Music's grey placeholder with a music note. */
@Composable
fun ArtworkPlaceholder(modifier: Modifier = Modifier) {
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(Brush.linearGradient(listOf(Color(0xFF545458), Color(0xFF2C2C2E)))),
        contentAlignment = Alignment.Center,
    ) {
        SymbolIcon(
            symbol = Symbols.MusicNote,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.35f),
            size = maxWidth * 0.36f,
        )
    }
}

private fun TrackKey.trackId(): String = PhoneCoverMotion.trackIdOf(packageName, title, artist, album)
