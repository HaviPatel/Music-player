package com.havi.musiclink.ui.screens.nowplaying

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.havi.musiclink.R
import com.havi.musiclink.core.art.LiveCoverBeat

/**
 * A 3D cover (Now Playing, Android 13+): [image] drawn through res/raw/live_cover.agsl, drifting
 * slowly with nearer parts ([depth], lighter = nearer) moving further, and a small zoom on the
 * beat ([bpm] at [positionMs]). Until [depth] arrives it drifts flat, then the depth fades in. Time
 * stands still while the music is paused or the app isn't in front (no frames are drawn then). If
 * the shader can't be made on this phone, [fallback] (the plain cover) is shown instead.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
internal fun LiveCoverImage(
    image: Bitmap,
    depth: Bitmap?,
    bpm: Double,
    isPlaying: Boolean,
    positionMs: () -> Long,
    modifier: Modifier = Modifier,
    fallback: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val shader = remember { LiveCoverShader.create(context) }
    if (shader == null) {
        fallback()
        return
    }
    // The map stays with this cover's frame while it crossfades out (the next cover has its own).
    val held = remember(image) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(depth) { if (depth != null) held.value = depth }
    val shownDepth = depth ?: held.value
    val depthBitmap = shownDepth ?: LiveCoverShader.flatDepth
    val coverShader = remember(image) { LiveCoverShader.sampler(image) }
    val depthShader = remember(depthBitmap) { LiveCoverShader.sampler(depthBitmap) }
    val depthMix = remember(image) { Animatable(if (shownDepth != null) 1f else 0f) }
    LaunchedEffect(image, shownDepth != null) {
        if (shownDepth != null) depthMix.animateTo(1f, tween(DEPTH_FADE_MS, easing = FastOutSlowInEasing))
    }

    var time by remember { mutableFloatStateOf(START_TIME) }
    var beat by remember { mutableFloatStateOf(0f) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val running = isPlaying && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val currentBpm by rememberUpdatedState(bpm)
    val currentPosition by rememberUpdatedState(positionMs)
    LaunchedEffect(running) {
        if (!running) {
            beat = 0f
            return@LaunchedEffect
        }
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                val dt = (now - last) / 1e9f
                if (dt >= FRAME_SECONDS) { // (~30 a second is plenty for a slow drift)
                    time += dt.coerceAtMost(0.1f)
                    beat = LiveCoverBeat.pulse(currentPosition(), currentBpm, time.toDouble())
                    last = now
                }
            }
        }
    }

    Spacer(
        modifier.drawWithCache {
            val crop = cropOf(image.width, image.height)
            onDrawBehind {
                shader.setFloatUniform("uSize", size.width, size.height)
                shader.setFloatUniform("uCoverSize", image.width.toFloat(), image.height.toFloat())
                shader.setFloatUniform("uDepthSize", depthBitmap.width.toFloat(), depthBitmap.height.toFloat())
                shader.setFloatUniform("uCrop", crop[0], crop[1], crop[2], crop[3])
                shader.setFloatUniform("uTime", time)
                shader.setFloatUniform("uBeat", beat)
                shader.setFloatUniform("uDepthMix", depthMix.value)
                shader.setInputShader("uCover", coverShader)
                shader.setInputShader("uDepth", depthShader)
                drawRect(ShaderBrush(shader))
            }
        },
    )
}

/** The centred square of a [w] x [h] cover (as ContentScale.Crop shows it), as x, y, width, height in 0..1. */
internal fun cropOf(w: Int, h: Int): FloatArray = when {
    w <= 0 || h <= 0 || w == h -> floatArrayOf(0f, 0f, 1f, 1f)
    w > h -> floatArrayOf((w - h) / 2f / w, 0f, h.toFloat() / w, 1f)
    else -> floatArrayOf(0f, (h - w) / 2f / h, 1f, w.toFloat() / h)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object LiveCoverShader {
    @Volatile
    private var source: String? = null

    /** Grey everywhere: a flat cover until the real map arrives. */
    val flatDepth: Bitmap by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF808080.toInt()) } }

    /** A new shader from res/raw/live_cover.agsl; null if this phone can't build it. */
    fun create(context: Context): RuntimeShader? = try {
        val src = source ?: context.resources.openRawResource(R.raw.live_cover).bufferedReader().use { it.readText() }.also { source = it }
        RuntimeShader(src)
    } catch (e: IllegalArgumentException) {
        null // (the shader didn't compile on this phone)
    } catch (e: Resources.NotFoundException) {
        null
    }

    fun sampler(bitmap: Bitmap): BitmapShader =
        BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
}

/** Where the drift starts (a calm, off-centre spot on its path). */
private const val START_TIME = 3f
private const val FRAME_SECONDS = 1f / 32
private const val DEPTH_FADE_MS = 800
