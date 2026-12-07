package com.havi.musiclink.ui.screens.nowplaying

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.sqrt

/** Two colours lifted from the artwork to tint the ambient background. */
@Immutable
data class AmbientPalette(val top: Color, val bottom: Color)

@Immutable
private data class AmbientSource(
    val key: Any?,
    val ready: Boolean,
    val image: ImageBitmap? = null,
    val palette: AmbientPalette? = null,
)

private val PendingSource = AmbientSource(key = null, ready = false)

/** Apple Music-red backdrop used when a track has no artwork. */
private val FallbackGradient = listOf(Color(0xFFA51D36), Color(0xFF4E0D1A), Color(0xFF140408))

/**
 * Apple Music's full-screen-player backdrop: the artwork, massively blurred and slowly swirling,
 * tinted with its own palette and darkened for legibility. Crossfades between tracks.
 *
 * The blur works on every API level: the artwork is downscaled to a 24 px thumbnail and
 * box-blurred on the CPU, then upscaled with bilinear filtering (already a smooth wash of
 * colour); on API 31+ a RenderEffect blur on each *static* layer removes the remaining
 * interpolation artefacts — the layers are then only rotated, so the blur result is cached
 * rather than recomputed every frame. Results are cached per track, so coming back to Now Playing
 * shows the backdrop immediately instead of fading in from black.
 *
 * @param animate swirl the layers (only while music plays, like Apple Music; never when the
 *   user has turned animations off).
 */
@Composable
fun AmbientBackground(
    artwork: Bitmap?,
    trackKey: Any?,
    animate: Boolean,
    modifier: Modifier = Modifier,
) {
    val source by produceState(initialValue = cachedAmbientSource(artwork, trackKey), artwork, trackKey) {
        value = if (artwork == null) {
            AmbientSource(key = trackKey, ready = true)
        } else {
            val cacheKey = AmbientCacheKey.of(trackKey, artwork)
            AmbientCache.get(cacheKey) ?: withContext(Dispatchers.Default) {
                buildAmbientSource(trackKey, artwork)
            }.also { AmbientCache.put(cacheKey, it) }
        }
    }
    Box(modifier.fillMaxSize().background(Color.Black)) {
        AnimatedContent(
            targetState = source,
            transitionSpec = {
                if (!initialState.ready) {
                    // Nothing was shown yet: appear at once rather than fading in from black.
                    ContentTransform(EnterTransition.None, ExitTransition.None, sizeTransform = null)
                } else {
                    // Fade the new backdrop in over the old one, which stays opaque underneath
                    // (a symmetric crossfade would dip towards black halfway through).
                    ContentTransform(
                        targetContentEnter = fadeIn(tween(durationMillis = 900)),
                        initialContentExit = fadeOut(snap(delayMillis = 900)),
                        sizeTransform = null,
                    )
                }
            },
            modifier = Modifier.fillMaxSize(),
            label = "ambientBackground",
        ) { current ->
            when {
                !current.ready -> Box(Modifier.fillMaxSize())
                current.image != null -> AmbientArtwork(current.image, current.palette, animate)
                else -> Box(Modifier.fillMaxSize().background(Brush.verticalGradient(FallbackGradient)))
            }
        }
        // Keeps white text legible on bright artwork; heavier at the bottom where the controls sit.
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.12f),
                        0.45f to Color.Black.copy(alpha = 0.22f),
                        1f to Color.Black.copy(alpha = 0.55f),
                    ),
                ),
        )
    }
}

/** One swirl revolution takes this long. */
private const val SwirlPeriodSeconds = 60f

/** The swirl moves a fraction of a degree per frame; ~30 fps is plenty and halves the work. */
private const val SwirlFrameMillis = 33L

@Composable
private fun AmbientArtwork(image: ImageBitmap, palette: AmbientPalette?, animate: Boolean) {
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        // "Remove animations" (animator duration scale 0): keep the backdrop still rather than
        // letting every frame jump.
        if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        // withFrameNanos suspends while the app is stopped, so this costs nothing in the background.
        var previous = withFrameNanos { it }
        while (true) {
            delay(SwirlFrameMillis)
            // switched to "Remove animations" while playing: stop here too
            if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
            val now = withFrameNanos { it }
            phase += (now - previous) / 1_000_000_000f / SwirlPeriodSeconds
            previous = now
        }
    }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .clipToBounds(),
        contentAlignment = Alignment.Center,
    ) {
        // Square layers big enough to cover the screen at any rotation.
        val cover = sqrt(maxWidth.value * maxWidth.value + maxHeight.value * maxHeight.value).dp
        // Order matters: the rotating layer wraps a blurred layer whose content never changes,
        // so the blur is rendered once and cached.
        Image(
            bitmap = image,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            filterQuality = FilterQuality.Low,
            modifier = Modifier
                .requiredSize(cover)
                .graphicsLayer { rotationZ = phase * 360f }
                .blur(radius = 24.dp, edgeTreatment = BlurredEdgeTreatment.Rectangle),
        )
        Image(
            bitmap = image,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            filterQuality = FilterQuality.Low,
            modifier = Modifier
                .requiredSize(cover * 0.85f)
                .graphicsLayer {
                    rotationZ = 140f - phase * 250f
                    scaleX = -1f
                    alpha = 0.6f
                }
                .blur(radius = 24.dp, edgeTreatment = BlurredEdgeTreatment.Rectangle),
        )
        if (palette != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(palette.top.copy(alpha = 0.30f), palette.bottom.copy(alpha = 0.55f)),
                        ),
                    ),
            )
        }
    }
}

/** Identity of one artwork bitmap for one track (bitmaps are compared by identity, not pixels). */
private data class AmbientCacheKey(
    val trackKey: Any?,
    val artworkIdentity: Int,
    val generation: Int,
    val width: Int,
    val height: Int,
) {
    companion object {
        fun of(trackKey: Any?, artwork: Bitmap) = AmbientCacheKey(
            trackKey = trackKey,
            artworkIdentity = System.identityHashCode(artwork),
            generation = artwork.generationId,
            width = artwork.width,
            height = artwork.height,
        )
    }
}

/** Recent ambient backdrops (a 24 px thumbnail and two colours each — tiny). Thread-safe. */
private object AmbientCache {
    private val entries = LruCache<AmbientCacheKey, AmbientSource>(8)

    fun get(key: AmbientCacheKey): AmbientSource? = entries.get(key)

    fun put(key: AmbientCacheKey, source: AmbientSource) {
        entries.put(key, source)
    }
}

/** What to show on the very first frame: the cached backdrop if this track was seen before. */
private fun cachedAmbientSource(artwork: Bitmap?, trackKey: Any?): AmbientSource = when {
    artwork == null -> AmbientSource(key = trackKey, ready = true)
    else -> AmbientCache.get(AmbientCacheKey.of(trackKey, artwork)) ?: PendingSource
}

private const val ThumbnailSize = 24

/** Runs off the main thread: palette extraction plus the blurred thumbnail. */
private fun buildAmbientSource(key: Any?, artwork: Bitmap): AmbientSource {
    if (artwork.isRecycled) return AmbientSource(key = key, ready = true)
    // Hardware bitmaps can't be read back or drawn into a software canvas.
    val readable = if (artwork.config == Bitmap.Config.HARDWARE) {
        artwork.copy(Bitmap.Config.ARGB_8888, false) ?: return AmbientSource(key = key, ready = true)
    } else {
        artwork
    }
    return try {
        val palette = Palette.from(readable).maximumColorCount(16).generate()
        val thumbnail = blurredThumbnail(readable)
        AmbientSource(
            key = key,
            ready = true,
            image = thumbnail.asImageBitmap(),
            palette = palette.toAmbientPalette(),
        )
    } finally {
        if (readable !== artwork) readable.recycle()
    }
}

private fun Palette.toAmbientPalette(): AmbientPalette? {
    val top = (vibrantSwatch ?: dominantSwatch ?: mutedSwatch)?.rgb ?: return null
    val bottom = (darkMutedSwatch ?: darkVibrantSwatch ?: dominantSwatch)?.rgb ?: top
    return AmbientPalette(top = Color(top), bottom = Color(bottom))
}

/** Halve repeatedly (true area averaging), shrink to [ThumbnailSize], then box-blur 3×. */
private fun blurredThumbnail(source: Bitmap): Bitmap {
    var current = source
    while (current.width > ThumbnailSize * 4 || current.height > ThumbnailSize * 4) {
        val next = Bitmap.createScaledBitmap(current, max(1, current.width / 2), max(1, current.height / 2), true)
        if (current !== source) current.recycle()
        current = next
    }
    val thumbnail = Bitmap.createScaledBitmap(current, ThumbnailSize, ThumbnailSize, true)
    if (current !== source && current !== thumbnail) current.recycle()
    val blurred = boxBlur(thumbnail, radius = 2, passes = 3)
    if (thumbnail !== source) thumbnail.recycle()
    return blurred
}

private fun boxBlur(bitmap: Bitmap, radius: Int, passes: Int): Bitmap {
    val width = bitmap.width
    val height = bitmap.height
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    val scratch = IntArray(pixels.size)
    repeat(passes) {
        blurPass(pixels, scratch, width, height, radius, horizontal = true)
        blurPass(scratch, pixels, width, height, radius, horizontal = false)
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

private fun blurPass(input: IntArray, output: IntArray, width: Int, height: Int, radius: Int, horizontal: Boolean) {
    for (y in 0 until height) {
        for (x in 0 until width) {
            var a = 0
            var r = 0
            var g = 0
            var b = 0
            var count = 0
            for (k in -radius..radius) {
                val sx = if (horizontal) (x + k).coerceIn(0, width - 1) else x
                val sy = if (horizontal) y else (y + k).coerceIn(0, height - 1)
                val color = input[sy * width + sx]
                a += color ushr 24
                r += (color shr 16) and 0xFF
                g += (color shr 8) and 0xFF
                b += color and 0xFF
                count++
            }
            output[y * width + x] = ((a / count) shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
        }
    }
}
