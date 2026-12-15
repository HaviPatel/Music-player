package com.havi.musiclink.ui.screens.nowplaying

import android.graphics.Bitmap
import android.os.Build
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
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.havi.musiclink.ui.LocalMusicLink
import com.havi.musiclink.ui.components.SymbolIcon
import com.havi.musiclink.ui.icons.Symbols
import com.havi.musiclink.ui.theme.AppleMotion
import com.havi.musiclink.ui.theme.AppleShapes

@Immutable
private data class ArtworkFrame(val trackKey: Any?, val image: ImageBitmap?)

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
    // 3D covers (Android 13+, Settings ▸ This Phone ▸ 3D Covers): depth maps are worked out only while
    // a cover is on screen with the app in front.
    val musicLink = LocalMusicLink.current
    val live by musicLink.liveCover.collectAsStateWithLifecycle()
    if (artwork != null && live.enabled) {
        LifecycleResumeEffect(Unit) {
            musicLink.setLiveCoverVisible(true)
            onPauseOrDispose { musicLink.setLiveCoverVisible(false) }
        }
    }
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
            targetState = ArtworkFrame(trackKey, image),
            animationSpec = tween(durationMillis = 450),
            modifier = Modifier.fillMaxSize(),
            label = "artworkCrossfade",
        ) { frame ->
            if (frame.image != null) {
                val plain: @Composable () -> Unit = {
                    Image(
                        bitmap = frame.image,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.High,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && live.enabled) {
                    val bitmap = remember(frame.image) { frame.image.asAndroidBitmap() }
                    LiveCoverImage(
                        image = bitmap,
                        // (the map is for the current cover only)
                        depth = live.depth.takeIf { live.artwork != null && live.artwork === artwork && frame.image === image },
                        bpm = live.bpm,
                        isPlaying = isPlaying,
                        positionMs = { musicLink.nowPlaying.value?.livePositionMs() ?: 0L },
                        modifier = Modifier.fillMaxSize(),
                        fallback = plain,
                    )
                } else {
                    plain()
                }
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
